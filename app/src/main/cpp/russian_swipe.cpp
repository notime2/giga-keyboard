// Gesture encoder for the Russian letter board. No editor text, language model
// state or user profile is needed. The input is one resampled path in key units.
#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <memory>
#include <new>
#if defined(__aarch64__)
#include <arm_neon.h>
#endif

namespace {
constexpr int Steps = 48;
constexpr int Frames = Steps / 2;
constexpr int Features = 56;
constexpr int Width = 96;
constexpr int Head = 32;
constexpr int Letters = 33; // blank and а..я, with ё sharing е
constexpr int Blocks = 4;
constexpr int Stem = 64;
constexpr int Padded = 80; // two frames of 33 logits, padded for SIMD
constexpr int WordLimit = 7;
constexpr int Positions = 16;
constexpr int MaxRows = WordLimit * Positions;
constexpr int OutputSize = Steps * Letters + Frames * Width;
constexpr int EncoderFloats = 3 * Features * Stem + Stem + 2 * Stem * Width + Frames * Width
    + Blocks * (2 * Width + 8 * Width * Width) + Width + Padded * Width + Letters;

constexpr int DecoderFloats = (Letters + Positions) * Width
    + 2 * (3 * Width + 12 * Width * Width) + Width + 48 * Width;
constexpr int Floats = EncoderFloats + DecoderFloats;

struct Scratch {
    float features[(Steps + 2) * Features]{};
    float local[Steps * Stem];
    float state[Frames * Width];
    float temp[Frames * Width];
    float keys[Frames * Width * 3];
    float hidden[Frames * Width * 2];
    float scores[Steps * Letters];
};

// Weights are stored in consecutive panels of sixteen columns. A four-row
// tile lets the CPU reuse each panel at neighboring points of the gesture.
template<int Rows, int In, int Out, int Stride = In>
void project(float* dst, const float* src, const float*& weights, bool residual = false, int rows = Rows) {
    static_assert(Rows % 4 == 0 && Out % 16 == 0);
    for (int j = 0; j < Out; j += 16) {
        for (int i = 0; i < rows; i += 4) {
            const float* x = src + i * Stride;
            float* y = dst + i * Out + j;
#if defined(__aarch64__)
            float32x4_t a[4][4];
            for (int r = 0; r < 4; ++r)
                for (int c = 0; c < 4; ++c)
                    a[r][c] = residual ? vld1q_f32(y + r * Out + 4 * c) : vdupq_n_f32(0.f);
            for (int k = 0; k < In; ++k) {
                float32x4_t w[4];
                for (int c = 0; c < 4; ++c) w[c] = vld1q_f32(weights + k * 16 + c * 4);
                for (int r = 0; r < 4; ++r)
                    for (int c = 0; c < 4; ++c)
                        a[r][c] = vfmaq_n_f32(a[r][c], w[c], x[r * Stride + k]);
            }
            for (int r = 0; r < 4; ++r)
                for (int c = 0; c < 4; ++c) vst1q_f32(y + r * Out + c * 4, a[r][c]);
#else
            for (int r = 0; r < 4; ++r) {
                float* row = y + r * Out;
                if (!residual) std::fill(row, row + 16, 0.f);
                for (int k = 0; k < In; ++k)
                    for (int c = 0; c < 16; ++c) row[c] += x[r * Stride + k] * weights[16 * k + c];
            }
#endif
        }
        weights += In * 16;
    }
}

void normalize(float* dst, const float* src, const float*& weights, int rows, int cols) {
    for (int i = 0; i < rows; ++i) {
        float sum = 0.f;
        for (int j = 0; j < cols; ++j) sum += src[j] * src[j];
        float inv = 1.f / std::sqrt(sum / cols + .00001f);
        for (int j = 0; j < cols; ++j) dst[j] = src[j] * inv * weights[j];
        src += cols;
        dst += cols;
    }
    weights += cols;
}

void silu(float* values, int n) {
    for (int j = 0; j < n; ++j) values[j] /= 1.f + std::exp(-values[j]);
}

float dot(const float* a, const float* b) {
#if defined(__aarch64__)
    float32x4_t total = vdupq_n_f32(0.f);
    for (int k = 0; k < Head; k += 4) total = vfmaq_f32(total, vld1q_f32(a + k), vld1q_f32(b + k));
    return vaddvq_f32(total);
#else
    float total = 0.f;
    for (int k = 0; k < Head; ++k) total += a[k] * b[k];
    return total;
#endif
}

// The same attention kernel serves the whole path and a prefix of one word.
void attend(float* dst, const float* query, const float* context, int count, int stride, int valueOffset) {
    for (int h = 0; h < Width; h += Head) {
        float p[Frames];
        float peak = -1.e30f;
        for (int j = 0; j < count; ++j) {
            p[j] = dot(query + h, context + j * stride + h) * .1767766953f;
            peak = std::max(peak, p[j]);
        }
        float sum = 0;
        for (int j = 0; j < count; ++j) sum += (p[j] = std::exp(p[j] - peak));
        float* y = dst + h;
        std::fill(y, y + Head, 0.f);
        for (int j = 0; j < count; ++j) {
            const float* v = context + j * stride + valueOffset + h;
            float scale = p[j] / sum;
            for (int k = 0; k < Head; ++k) y[k] += scale * v[k];
        }
    }
}

struct Motion { float dx, dy, length, dt; };
void features(float* dst, const float* samples, bool timed) {
    Motion moves[Steps + 1]{};
    float length = 0.f;
    for (int i = 1; i < Steps; ++i) {
        const float* p = samples + 3 * i;
        float x = p[0] - p[-3], y = p[1] - p[-2], distance = std::sqrt(x*x + y*y);
        moves[i] = {x, y, distance, std::max(0.f, p[2] - p[-1])};
        length += distance;
    }
    float rate = (Steps - 1) / std::max(.1f, length);
    float duration = std::max(.025f, samples[Steps * 3 - 1]);
    constexpr char16_t keys[] = u"йцукенгшщзхфывапролджэячсмитьбюъ";
    for (int i = 0; i < Steps; ++i) {
        const Motion& a = moves[i];
        const Motion& b = moves[i + 1];
        const float* sample = samples + i * 3;
        float* f = dst + i * Features;
        f[0] = sample[0] * .2f;
        f[1] = sample[1];
        f[2] = 2 * a.dx; f[3] = 2 * a.dy;
        f[4] = 2 * b.dx; f[5] = 2 * b.dy;
        f[6] = a.length * 2; f[7] = a.length * rate;
        f[8] = 2.f * i / (Steps - 1) - 1.f;
        f[9] = length * .05f;
        f[10] = a.dx / std::max(.05f, a.length); f[11] = a.dy / std::max(.05f, a.length);
        f[12] = b.dx / std::max(.05f, b.length); f[13] = b.dy / std::max(.05f, b.length);
        f[14] = b.length * rate;
        f[15] = f[10] * f[12] + f[11] * f[13];
        for (int k = 0; k < 32; ++k) {
            float x = k < 22 ? k % 11 - 5.f : k == 31 ? 6.f : (k - 26) * (7.63f / 8);
            float y = k < 11 ? -1.f : k >= 22 && k != 31 ? 1.f : 0.f;
            float dx = sample[0] - x, dy = sample[1] - y;
            f[16 + (keys[k] - u'а')] = 2.f * std::exp(-1.6f * (dx*dx + dy*dy));
        }
        if (timed) {
            float prev = (i ? a : b).dt, next = (i + 1 < Steps ? b : a).dt;
            f[48] = sample[2] / duration;
            f[49] = prev * 50; f[50] = next * 50; f[51] = (duration - sample[2]) * 2;
            f[52] = duration;
            f[53] = prev * (Steps - 1) / duration; f[54] = next * (Steps - 1) / duration;
            f[55] = 1;
            for (int j = 48; j < 56; ++j) f[j] = std::clamp(f[j], 0.f, 5.f);
        }
    }
}

bool forward(Scratch& s, const float* w, const float* path, bool timed) {
    const float* first = w;
    features(s.features + Features, path, timed);
    project<Steps, 3 * Features, Stem, Features>(s.local, s.features, w);
    normalize(s.local, s.local, w, Steps, Stem);
    silu(s.local, Steps * Stem);
    project<Frames, Stem * 2, Width>(s.state, s.local, w);
    for (int i = 0; i < Frames * Width; ++i) s.state[i] += *w++;
    for (int i = 0; i < Blocks; ++i) {
        normalize(s.temp, s.state, w, Frames, Width);
        project<Frames, Width, Width * 3>(s.keys, s.temp, w);
        for (int t = 0; t < Frames; ++t) {
            attend(s.temp + t * Width, s.keys + t * 3 * Width + Width, s.keys, Frames, 3 * Width, 2 * Width);
        }
        project<Frames, Width, Width>(s.state, s.temp, w, true);
        normalize(s.temp, s.state, w, Frames, Width);
        project<Frames, Width, Width * 2>(s.hidden, s.temp, w);
        silu(s.hidden, Frames * Width * 2);
        project<Frames, Width * 2, Width>(s.state, s.hidden, w, true);
    }
    normalize(s.state, s.state, w, Frames, Width);
    project<Frames, Width, Padded>(s.temp, s.state, w);
    for (int i = 0; i < Steps; ++i) {
        const float* src = s.temp + (i / 2) * Padded + (i % 2) * Letters;
        for (int j = 0; j < Letters; ++j) {
            float value = src[j] + w[j];
            if (!std::isfinite(value)) return false;
            s.scores[i * Letters + j] = value;
        }
    }
    return w + Letters == first + EncoderFloats;
}
// Evaluate just the competing paths. The encoder has already run, so only
// the compact letter decoder is repeated. Rows are packed across candidates.
struct Spelling {
    float state[Frames * Width];
    float cross[Frames * Width * 2];
    float text[MaxRows * Width];
    float temp[MaxRows * Width];
    float keys[MaxRows * Width * 3];
    float hidden[MaxRows * Width * 2];
    float scores[MaxRows * 48];
};

bool spell(Spelling& s, const float* w, const jbyte* paths, int count, float* results) {
    const float* begin = w;
    const float* embedding = w;
    const float* position = embedding + Letters * Width;
    w = position + Positions * Width;
    int offset[WordLimit + 1]{};
    for (int i = 0; i < count; ++i) {
        const jbyte* word = paths + Positions * i;
        int n = word[0];
        if (n < 1 || n >= Positions) return false;
        offset[i + 1] = offset[i] + n + 1;
        for (int j = 0; j <= n; ++j) {
            int id = j == 0 ? 0 : word[j];
            if (id < 0 || id >= Letters) return false;
            for (int k = 0; k < Width; ++k)
                s.text[(offset[i] + j) * Width + k] = embedding[id * Width + k] + position[j * Width + k];
        }
    }
    int rows = (offset[count] + 3) & ~3;
    std::fill(s.text + offset[count] * Width, s.text + rows * Width, 0.f);
    for (int layer = 0; layer < 2; ++layer) {
        normalize(s.temp, s.text, w, rows, Width);
        project<MaxRows, Width, Width * 3>(s.keys, s.temp, w, false, rows);
        for (int i = 0; i < count; ++i) {
            for (int j = offset[i]; j < offset[i + 1]; ++j) {
                attend(s.temp + j * Width, s.keys + j * 3 * Width + Width,
                       s.keys + offset[i] * 3 * Width, j - offset[i] + 1, 3 * Width, 2 * Width);
            }
        }
        project<MaxRows, Width, Width>(s.text, s.temp, w, true, rows);
        normalize(s.temp, s.text, w, rows, Width);
        project<MaxRows, Width, Width>(s.keys, s.temp, w, false, rows);
        project<Frames, Width, Width * 2>(s.cross, s.state, w);
        for (int j = 0; j < offset[count]; ++j)
            attend(s.temp + j * Width, s.keys + j * Width, s.cross, Frames, Width * 2, Width);
        project<MaxRows, Width, Width>(s.text, s.temp, w, true, rows);
        normalize(s.temp, s.text, w, rows, Width);
        project<MaxRows, Width, Width * 2>(s.hidden, s.temp, w, false, rows);
        silu(s.hidden, rows * Width * 2);
        project<MaxRows, Width * 2, Width>(s.text, s.hidden, w, true, rows);
    }
    normalize(s.temp, s.text, w, rows, Width);
    project<MaxRows, Width, 48>(s.scores, s.temp, w, false, rows);
    for (int i = 0; i < count; ++i) {
        float loss = 0;
        for (int j = offset[i]; j < offset[i + 1]; ++j) {
            const float* logits = s.scores + 48 * j;
            int id = j + 1 == offset[i + 1] ? 0 : paths[i * Positions + j - offset[i] + 1];
            float peak = *std::max_element(logits, logits + Letters);
            float sum = 0;
            for (int k = 0; k < Letters; ++k) sum += std::exp(logits[k] - peak);
            loss += std::log(sum) + (peak - logits[id]);
        }
        if (!std::isfinite(loss)) return false;
        results[i] = loss;
    }
    return w == begin + DecoderFloats;
}
} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_dot_gigaime_RussianSwipeModel_weightBytes(JNIEnv*, jclass) {
    return Floats * sizeof(float);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dot_gigaime_RussianSwipeModel_run(JNIEnv* env, jclass, jobject weights,
                                           jfloatArray path, jboolean timed, jfloatArray output) {
    if (!weights || !path || !output || env->GetDirectBufferCapacity(weights) != Floats * sizeof(float)
        || env->GetArrayLength(path) != Steps * 3 || env->GetArrayLength(output) != OutputSize) return JNI_FALSE;
    const auto* w = static_cast<const float*>(env->GetDirectBufferAddress(weights));
    if (!w || (reinterpret_cast<uintptr_t>(w) & 3)) return JNI_FALSE;
    float samples[Steps * 3];
    env->GetFloatArrayRegion(path, 0, Steps * 3, samples);
    if (env->ExceptionCheck()) return JNI_FALSE;
    // Keep the scratch space local to one invocation. A dictionary worker and
    // the UI may use the same immutable weights at the same time.
    std::unique_ptr<Scratch> s(new (std::nothrow) Scratch);
    if (!s || !forward(*s, w, samples, timed)) return JNI_FALSE;
    env->SetFloatArrayRegion(output, 0, Steps * Letters, s->scores);
    if (env->ExceptionCheck()) return JNI_FALSE;
    env->SetFloatArrayRegion(output, Steps * Letters, Frames * Width, s->state);
    return env->ExceptionCheck() ? JNI_FALSE : JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dot_gigaime_RussianSwipeModel_score(JNIEnv* env, jclass, jobject weights,
                                            jfloatArray encoded, jbyteArray paths, jfloatArray costs) {
    if (!weights || !encoded || !paths || !costs || env->GetDirectBufferCapacity(weights) != Floats * sizeof(float)
        || env->GetArrayLength(encoded) != OutputSize) return JNI_FALSE;
    int count = env->GetArrayLength(costs);
    if (count < 1 || count > WordLimit || env->GetArrayLength(paths) != count * Positions) return JNI_FALSE;
    const auto* w = static_cast<const float*>(env->GetDirectBufferAddress(weights));
    if (!w || (reinterpret_cast<uintptr_t>(w) & 3)) return JNI_FALSE;
    std::unique_ptr<Spelling> s(new (std::nothrow) Spelling);
    if (!s) return JNI_FALSE;
    jbyte words[WordLimit * Positions];
    env->GetByteArrayRegion(paths, 0, count * Positions, words);
    if (env->ExceptionCheck()) return JNI_FALSE;
    env->GetFloatArrayRegion(encoded, Steps * Letters, Frames * Width, s->state);
    if (env->ExceptionCheck()) return JNI_FALSE;
    float loss[WordLimit];
    if (!spell(*s, w + EncoderFloats, words, count, loss)) return JNI_FALSE;
    env->SetFloatArrayRegion(costs, 0, count, loss);
    return env->ExceptionCheck() ? JNI_FALSE : JNI_TRUE;
}

// Accelerated spatial branch of GestureModel. Keep the Java accumulation
// order and separate multiplication and addition for identical scores.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_dot_gigaime_GestureModel_convolveRussian(JNIEnv* env, jclass, jobject packed,
                                                  jfloatArray input, jfloatArray output) {
    constexpr int Channels = 32, Inputs = 16, Outputs = 6;
    constexpr int spacing[] = {1, 1, 2, 4, 8, 1};
    constexpr int count = Channels * (Inputs * 3 + 1) + 5 * Channels * (Channels * 3 + 1) + Outputs * (Channels + 1);
    if (!packed || env->GetDirectBufferCapacity(packed) != count * sizeof(float) || !input || !output
        || env->GetArrayLength(input) < Steps * Inputs || env->GetArrayLength(output) < Steps * Outputs) return JNI_FALSE;
    const auto* w = static_cast<const float*>(env->GetDirectBufferAddress(packed));
    if (!w || (reinterpret_cast<uintptr_t>(w) & 3)) return JNI_FALSE;
    float a[Steps * Channels], b[Steps * Channels];
    float* src = a;
    float* dst = b;
    env->GetFloatArrayRegion(input, 0, Steps * Inputs, src);
    if (env->ExceptionCheck()) return JNI_FALSE;
    int width = Inputs;
    for (int d : spacing) {
        for (int t = 0; t < Steps; ++t) {
            float* values = dst + t * Channels;
            std::copy(w, w + Channels, values);
            for (int kernel = 0; kernel < 3; ++kernel) {
                int row = t + (kernel - 1) * d;
                if (row < 0 || row >= Steps) continue;
                for (int k = 0; k < width; ++k) {
                    const float* scale = w + (1 + kernel * width + k) * Channels;
                    float x = src[row * width + k];
                    for (int j = 0; j < Channels; ++j) values[j] += scale[j] * x;
                }
            }
            for (int j = 0; j < Channels; ++j) values[j] = std::max(0.f, values[j]);
        }
        w += (1 + 3 * width) * Channels;
        width = Channels;
        std::swap(src, dst);
    }
    for (int t = 0; t < Steps; ++t) {
        for (int i = 0; i < Outputs; ++i) {
            float value = w[Outputs * Channels + i];
            for (int k = 0; k < Channels; ++k) value += src[t * Channels + k] * w[i * Channels + k];
            dst[t * Outputs + i] = value;
        }
    }
    env->SetFloatArrayRegion(output, 0, Steps * Outputs, dst);
    return env->ExceptionCheck() ? JNI_FALSE : JNI_TRUE;
}
