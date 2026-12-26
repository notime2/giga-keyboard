// Inference for the Russian after-space model only. The caller owns both the
// read-only mapped weights and the short-lived scratch space for one editor.
#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <new>
#if defined(__aarch64__)
#include <arm_neon.h>
#if defined(__linux__)
#include <sys/auxv.h>
#endif
#endif

namespace {
constexpr int Width = 768, Layers = 12, Heads = 12, Head = Width / Heads;
constexpr int Limit = 20, Vocab = 43132, Outputs = 18850, Block = 64;
constexpr int Padded = (Outputs + 3) & ~3;
constexpr int Branches = 4;

struct Input {
    float scale;
    int8_t values[Block];
};

// Four output rows share each 64-column block. Each pair of signed
// 4-bit values multiplies two different lanes of the same input vector.
struct Weights {
    uint16_t scale[4];
    int8_t values[128];
};
static_assert(sizeof(Weights) == 136);

// Different libm tanh/exp implementations round differently. Rounding a
// single activation across an int8 boundary can reorder close predictions.
// Reduce to [-ln(2)/2, ln(2)/2] before approximating exp with a polynomial.
float expBounded(float x) {
    x = std::clamp(x, -20.f, 20.f);
    int k = static_cast<int>(std::nearbyint(x * 1.44269504f));
    float r = x - static_cast<float>(k) * .69314718056f;
    float p = 1.f / 5040.f;
    p = 1.f / 720.f + p * r;
    p = 1.f / 120.f + p * r;
    p = 1.f / 24.f + p * r;
    p = 1.f / 6.f + p * r;
    p = .5f + p * r;
    p = 1.f + p * r;
    uint32_t bits = static_cast<uint32_t>(127 + k) << 23;
    float power;
    std::memcpy(&power, &bits, sizeof power);
    return power * (1.f + p * r);
}

float scale16(uint16_t h) {
    // All block scales are non-negative binary16 values.
    int exponent = h >> 10;
    if (!exponent) return static_cast<float>(h) * 0x1p-24f;
    uint32_t bits = static_cast<uint32_t>(h + 0x1c000) << 13;
    float f;
    std::memcpy(&f, &bits, sizeof f);
    return f;
}

int weightAt(const Weights& w, int lane, int i) {
    int index = (i / 8) * 16 + lane * 4 + i % 4;
    int v = w.values[index];
    return (i & 4) ? v >> 4 : ((v & 15) ^ 8) - 8;
}

#if defined(__aarch64__)
bool supportsDot() {
#if defined(__linux__)
    return (getauxval(AT_HWCAP) & (1UL << 20)) != 0; // ASIMDDP
#elif defined(__APPLE__) || defined(__ARM_FEATURE_DOTPROD)
    return true;
#else
    return false;
#endif
}

template<int Batch>
__attribute__((target("dotprod"), noinline))
void dot(float* out, const Input* x, const Weights* w, int rows, int groups) {
    for (int row = 0; row < rows; row += 4) {
        float32x4_t sum[Batch];
        for (auto& s : sum) s = vdupq_n_f32(0.f);
        for (int k = 0; k < groups; ++k) {
            const Weights& g = *w++;
            int32x4_t acc[Batch];
            for (auto& a : acc) a = vdupq_n_s32(0);
            for (int i = 0; i < 4; ++i) {
                int8x16_t a = vld1q_s8(g.values + 32 * i);
                int8x16_t c = vld1q_s8(g.values + 32 * i + 16);
                int8x16_t lo = vshrq_n_s8(vshlq_n_s8(a, 4), 4);
                int8x16_t hi = vshrq_n_s8(a, 4);
                int8x16_t lo2 = vshrq_n_s8(vshlq_n_s8(c, 4), 4);
                int8x16_t hi2 = vshrq_n_s8(c, 4);
                for (int b = 0; b < Batch; ++b) {
                    int8x16_t in = vld1q_s8(x[b * groups + k].values + 16 * i);
                    acc[b] = vdotq_laneq_s32(acc[b], lo, in, 0);
                    acc[b] = vdotq_laneq_s32(acc[b], hi, in, 1);
                    acc[b] = vdotq_laneq_s32(acc[b], lo2, in, 2);
                    acc[b] = vdotq_laneq_s32(acc[b], hi2, in, 3);
                }
            }
            float32x4_t scales = vcvt_f32_f16(vreinterpret_f16_u16(vld1_u16(g.scale)));
            for (int b = 0; b < Batch; ++b) {
                auto s = vmulq_n_f32(scales, x[b * groups + k].scale);
                sum[b] = vfmaq_f32(sum[b], vcvtq_f32_s32(acc[b]), s);
            }
        }
        for (int b = 0; b < Batch; ++b) vst1q_f32(out + b * rows + row, sum[b]);
    }
}
#endif

void multiply(float* out, const Input* x, const Weights* w, int rows, int groups, int count) {
#if defined(__aarch64__)
    static const bool fast = supportsDot();
    if (fast) {
        using Kernel = void (*)(float*, const Input*, const Weights*, int, int);
        static const Kernel kernels[] = {dot<1>, dot<2>, dot<3>, dot<4>, dot<5>, dot<6>, dot<7>, dot<8>};
        for (int i = 0; i < count; i += 8)
            kernels[std::min(count - i, 8) - 1](out + i * rows, x + i * groups, w, rows, groups);
        return;
    }
#endif
    // Portable path for desktop checks and CPUs without dot-product instructions.
    for (int r = 0; r < rows; ++r) {
        float sums[Limit] = {};
        for (int g = 0; g < groups; ++g) {
            const auto& block = w[r / 4 * groups + g];
            float s = scale16(block.scale[r % 4]);
            int8_t bytes[Block];
            for (int j = 0; j < Block; ++j) bytes[j] = weightAt(block, r % 4, j);
            for (int i = 0; i < count; ++i) {
                const Input& a = x[i * groups + g];
                int32_t dot = 0;
                for (int j = 0; j < Block; ++j) dot += bytes[j] * a.values[j];
                // Match the single rounding step of vfmaq_f32 above.
                sums[i] = std::fma(static_cast<float>(dot), a.scale * s, sums[i]);
            }
        }
        for (int i = 0; i < count; ++i) out[i * rows + r] = sums[i];
    }
}

struct Workspace {
    float kv[Layers][Limit][2 * Width];
    float hidden[Limit * Width], tmp[Limit * Width], qkv[Limit * 3 * Width];
    float wide[Limit * 4 * Width], scores[Branches * Vocab];
    Input input[Limit * 4 * Width / Block];
};

struct Cursor {
    const uint8_t* pos;
    const uint8_t* end;
    template<class T> const T* read(int n) {
        size_t bytes = sizeof(T) * n;
        if (bytes > static_cast<size_t>(end - pos)) return nullptr;
        const auto* start = reinterpret_cast<const T*>(pos);
        pos += bytes;
        return start;
    }
};

bool quantize(Input* dst, const float* src, const float* scale, const uint16_t* perm, int dim, int count) {
    if (perm) for (int i = 0; i < dim; ++i) if (perm[i] >= dim) return false;
    for (int b = 0; b < count; ++b, src += dim) {
        for (int col = 0; col < dim; col += Block, ++dst) {
            float values[Block], peak = 1.e-10f;
            for (int j = 0; j < Block; ++j) {
                int i = perm ? perm[col + j] : col + j;
                values[j] = src[i] * scale[i];
                peak = std::max(peak, std::abs(values[j]));
            }
            dst->scale = peak / 127.f;
            float q = 127.f / peak;
            for (int j = 0; j < Block; ++j) dst->values[j] = static_cast<int8_t>(std::nearbyint(values[j] * q));
        }
    }
    return true;
}

bool linear(Cursor& c, Workspace& work, const float* src, float* dst, int dim, int rows, int count) {
    auto scale = c.read<float>(dim);
    auto perm = c.read<uint16_t>(dim);
    auto bias = c.read<float>(rows);
    auto weights = c.read<Weights>(rows / 4 * (dim / Block));
    if (!scale || !perm || !bias || !weights || !quantize(work.input, src, scale, perm, dim, count)) return false;
    multiply(dst, work.input, weights, rows, dim / Block, count);
    for (int i = 0; i < count; ++i)
        for (int j = 0; j < rows; ++j) dst[i * rows + j] += bias[j];
    return true;
}

bool normalize(Cursor& c, const float* src, float* dst, int count) {
    auto scale = c.read<float>(Width);
    auto bias = c.read<float>(Width);
    if (!scale || !bias) return false;
    for (int i = 0; i < count; ++i, src += Width, dst += Width) {
        float sum = 0.f;
        for (int j = 0; j < Width; ++j) sum += src[j];
        float mean = sum / Width, variance = 0.f;
        for (int j = 0; j < Width; ++j) variance += (src[j] - mean) * (src[j] - mean);
        float inv = 1.f / std::sqrt(variance / Width + 1.e-5f);
        for (int j = 0; j < Width; ++j) dst[j] = (src[j] - mean) * inv * scale[j] + bias[j];
    }
    return true;
}

void attend(Workspace& w, int layer, int start, int count, bool alternatives) {
    for (int i = 0; i < count; ++i) {
        // Independent continuations see the same cached prefix and themselves.
        // The extra slot is outside the cached prefix and is overwritten on use.
        int position = alternatives ? start : start + i;
        float* q = w.qkv + i * 3 * Width;
        std::memcpy(w.kv[layer][position], q + Width, 2 * Width * sizeof(float));
        for (int h = 0; h < Width; h += Head) {
            float scores[Limit], peak = -1.e30f, total = 0.f;
            for (int t = 0; t <= position; ++t) {
                const float* key = w.kv[layer][t] + h;
                float val = 0.f;
                for (int j = 0; j < Head; ++j) val += key[j] * q[h + j];
                scores[t] = val * .125f;
                peak = std::max(peak, scores[t]);
            }
            for (int t = 0; t <= position; ++t) {
                scores[t] = expBounded(scores[t] - peak);
                total += scores[t];
            }
            float* dst = w.tmp + i * Width + h;
            std::fill_n(dst, Head, 0.f);
            for (int t = 0; t <= position; ++t) {
                const float* value = w.kv[layer][t] + Width + h;
                float p = scores[t] / total;
                for (int j = 0; j < Head; ++j) dst[j] += p * value[j];
            }
        }
    }
}

bool forward(Cursor c, Workspace& w, const int32_t* tokens, int start, int count, int outputs, bool alternatives) {
    auto scale = c.read<float>(Width);
    auto pos = c.read<float>(Limit * Width);
    auto emb = c.read<Weights>(Vocab / 4 * (Width / Block));
    if (!scale || !pos || !emb) return false;
    for (int t = 0; t < count; ++t) {
        int id = tokens[t];
        int position = alternatives ? start : start + t;
        if (id < 0 || id >= Vocab) return false;
        for (int i = 0; i < Width; i += Block) {
            const auto& g = emb[id / 4 * (Width / Block) + i / Block];
            float k = scale16(g.scale[id % 4]);
            for (int j = i; j < i + Block; ++j)
                w.hidden[t * Width + j] = weightAt(g, id % 4, j - i) * k * scale[j] + pos[position * Width + j];
        }
    }
    for (int l = 0; l < Layers; ++l) {
        if (!normalize(c, w.hidden, w.tmp, count) ||
            !linear(c, w, w.tmp, w.qkv, Width, Width * 3, count)) return false;
        attend(w, l, start, count, alternatives);
        if (!linear(c, w, w.tmp, w.wide, Width, Width, count)) return false;
        for (int i = 0; i < count * Width; ++i) w.hidden[i] += w.wide[i];
        if (!normalize(c, w.hidden, w.tmp, count) ||
            !linear(c, w, w.tmp, w.wide, Width, Width * 4, count)) return false;
        for (int i = 0; i < count * Width * 4; ++i) {
            float x = w.wide[i];
            w.wide[i] = x / (1.f + expBounded(-1.59576912f * x * (1.f + .044715f * x * x)));
        }
        if (!linear(c, w, w.wide, w.tmp, Width * 4, Width, count)) return false;
        for (int i = 0; i < count * Width; ++i) w.hidden[i] += w.tmp[i];
    }
    int rows = alternatives ? count : 1;
    if (!normalize(c, w.hidden + (count - rows) * Width, w.tmp, rows) || c.pos != c.end) return false;
    quantize(w.input, w.tmp, scale, nullptr, Width, rows);
    // The same last hidden state serves the strip, prefix search and swipe.
    // Keep the original first rows and optionally score the remaining pieces.
    multiply(w.scores, w.input, emb, outputs == Outputs ? Padded : Vocab, Width / Block, rows);
    return true;
}

bool buffersValid(JNIEnv* env, jobject file, jobject scratch) {
    auto* data = env->GetDirectBufferAddress(file);
    auto* memory = env->GetDirectBufferAddress(scratch);
    auto size = env->GetDirectBufferCapacity(file);
    return data && memory && size > 0 && size <= 80'000'000 &&
        env->GetDirectBufferCapacity(scratch) >= static_cast<jlong>(sizeof(Workspace)) &&
        reinterpret_cast<uintptr_t>(memory) % alignof(Workspace) == 0 &&
        reinterpret_cast<uintptr_t>(data) % alignof(float) == 0;
}
} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_dot_gigaime_RussianContinuationModel_scratchBytes(JNIEnv*, jclass) {
    return static_cast<jint>(sizeof(Workspace));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dot_gigaime_RussianContinuationModel_run(JNIEnv* env, jclass, jobject file, jobject scratch,
                                                jintArray tokens, jint start, jfloatArray scores) {
    auto* data = static_cast<const uint8_t*>(env->GetDirectBufferAddress(file));
    auto* memory = env->GetDirectBufferAddress(scratch);
    int length = env->GetArrayLength(tokens);
    int outputs = env->GetArrayLength(scores);
    if (!buffersValid(env, file, scratch) || start < 0 || start >= length || length > Limit ||
        (outputs != Outputs && outputs != Vocab)) return JNI_FALSE;
    jint ids[Limit];
    env->GetIntArrayRegion(tokens, 0, length, ids);
    if (env->ExceptionCheck()) return JNI_FALSE;
    auto* w = start == 0 ? new (memory) Workspace : std::launder(static_cast<Workspace*>(memory));
    Cursor cursor{data, data + env->GetDirectBufferCapacity(file)};
    if (!forward(cursor, *w, ids + start, start, length - start, outputs, false)) return JNI_FALSE;
    env->SetFloatArrayRegion(scores, 0, outputs, w->scores);
    return JNI_TRUE;
}

// Evaluate up to four competing first pieces in one pass. Return only the
// second-piece costs requested by the narrowed prefix, never generated text.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_dot_gigaime_RussianContinuationModel_extend(JNIEnv* env, jclass, jobject file, jobject scratch,
        jint start, jintArray first, jbyteArray boundaries, jintArray requests, jfloatArray result) {
    int count = env->GetArrayLength(first);
    int n = env->GetArrayLength(requests);
    if (!buffersValid(env, file, scratch) || count < 1 || count > Branches || start < 1 || start >= Limit ||
        env->GetArrayLength(boundaries) != Vocab || n < 1 || n > 160000 || env->GetArrayLength(result) != n)
        return JNI_FALSE;
    auto* data = static_cast<const uint8_t*>(env->GetDirectBufferAddress(file));
    auto* w = std::launder(static_cast<Workspace*>(env->GetDirectBufferAddress(scratch)));
    jint ids[Branches];
    env->GetIntArrayRegion(first, 0, count, ids);
    if (env->ExceptionCheck()) return JNI_FALSE;
    Cursor cursor{data, data + env->GetDirectBufferCapacity(file)};
    if (!forward(cursor, *w, ids, start, count, Vocab, true)) return JNI_FALSE;

    // At a complete word we need the total probability of ending the word,
    // not the probability of one particular following letter.
    auto* mask = env->GetByteArrayElements(boundaries, nullptr);
    if (!mask) return JNI_FALSE;
    float norm[Branches], end[Branches];
    for (int i = 0; i < count; ++i) {
        const float* row = w->scores + i * Vocab;
        float peak = *std::max_element(row, row + Vocab);
        double all = 0, stop = 0;
        for (int j = 0; j < Vocab; ++j) {
            float p = expBounded(row[j] - peak);
            all += p;
            if (mask[j]) stop += p;
        }
        norm[i] = peak + static_cast<float>(std::log(all));
        end[i] = static_cast<float>(std::log(all / std::max(stop, 1.e-20)));
    }
    env->ReleaseByteArrayElements(boundaries, mask, JNI_ABORT);
    auto* lookup = env->GetIntArrayElements(requests, nullptr);
    if (!lookup) return JNI_FALSE;
    // Work in the existing activation buffer. No additional per-key model copies.
    static_assert(Limit * Width * 4 >= 32768);
    for (int startRow = 0; startRow < n; startRow += 32768) {
        int size = std::min(n - startRow, 32768);
        for (int i = 0; i < size; ++i) {
            uint32_t key = static_cast<uint32_t>(lookup[startRow + i]);
            int row = key >> 16, piece = key & 65535;
            float cost = -1.f;
            if (row < count && piece == 65535) cost = end[row];
            else if (row < count && piece < Vocab) cost = norm[row] - w->scores[row * Vocab + piece];
            w->wide[i] = cost;
        }
        env->SetFloatArrayRegion(result, startRow, size, w->wide);
        if (env->ExceptionCheck()) break;
    }
    env->ReleaseIntArrayElements(requests, lookup, JNI_ABORT);
    return !env->ExceptionCheck();
}
