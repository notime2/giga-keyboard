package com.dot.gigaime;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Layout-independent temporal convolutions trained by scripts/train-gesture.py.
 * Each sample predicts a tilted ellipse over the actual key centers and a blank
 * (moving between letters). The decoder still owns the vocabulary and context.
 */
final class GestureModel {
    private static final int SHARED = 0x47475332, PAIRED = 0x47475333; // GGS2 / GGS3
    private static final int STEPS = 48, WIDTH = 32, FEATURES = 16, OUTPUTS = 6;
    private static final int[] DILATION = {1, 1, 2, 4, 8, 1};
    private static final int PARAMETERS = WIDTH * (FEATURES * 3 + 1)
        + (DILATION.length - 1) * WIDTH * (WIDTH * 3 + 1) + OUTPUTS * (WIDTH + 1);
    private final float[] weights;
    private final ByteBuffer spatial;
    private static native boolean convolveRussian(ByteBuffer packed, float[] features, float[] output);

    final RussianSwipeModel russian;

    private final byte[] russianPrior;
    private volatile TypingModel verified;

    private GestureModel(float[] weights, byte[] russianPrior, RussianSwipeModel russian) {
        this.weights = weights;
        this.russianPrior = russianPrior;
        this.russian = russian;
        spatial = russian == null ? null : packSpatial(weights);
    }

    // Same coefficients as the portable path, transposed once on the loading
    // worker to evaluate the output channels in parallel on ARM.
    private static ByteBuffer packSpatial(float[] weights) {
        ByteBuffer data = ByteBuffer.allocateDirect(PARAMETERS * Float.BYTES).order(java.nio.ByteOrder.nativeOrder());
        java.nio.FloatBuffer dst = data.asFloatBuffer();
        int offset = 0;
        for (int layer = 0; layer < DILATION.length; ++layer) {
            int taps = (layer == 0 ? FEATURES : WIDTH) * 3;
            dst.put(weights, offset + taps * WIDTH, WIDTH);
            for (int k = 0; k < taps; ++k)
                for (int j = 0; j < WIDTH; ++j) dst.put(weights[offset + j * taps + k]);
            offset += (taps + 1) * WIDTH;
        }
        dst.put(weights, offset, PARAMETERS - offset);
        return data;
    }

    GestureModel withRussian(InputStream input) throws IOException {
        return new GestureModel(weights, russianPrior, RussianSwipeModel.read(input));
    }

    // Benchmark entry point. Missing weights must fail the benchmark rather
    // than silently measuring the legacy decoder.
    static GestureModel fromPath(Path directory) throws IOException {
        try (InputStream base = Files.newInputStream(directory.resolve("gesture.bin"));
             InputStream extension = Files.newInputStream(directory.resolve("ru.swipe"))) {
            return read(base).withRussian(extension);
        }
    }

    // Only the aggregate frequency of existing words can break a near tie.
    // The fingerprint prevents a refreshed dictionary from reusing stale ids.
    float russianBonus(TypingModel model, int id) {
        if (model == null || !model.isRussian() || id < 0 || id >= model.wordCount()
                || russianPrior.length != 16 + model.wordCount())
            return 0;
        if (verified != model) {
            byte[] fingerprint = model.sha256Prefix16();
            for (int i = 0; i < 16; i++) if (fingerprint[i] != russianPrior[i]) return 0;
            verified = model;
        }
        return (russianPrior[16 + id] & 255) * (.009f / 63);
    }

    static GestureModel read(InputStream source) throws IOException {
        DataInputStream in = new DataInputStream(source);
        int format = in.readInt();
        if (format != SHARED && format != PAIRED) throw new IOException("Unknown gesture model");
        int checksum = in.readInt();
        int count = format == PAIRED ? 2 * PARAMETERS : PARAMETERS;
        int size = format == PAIRED ? in.readInt() : 0;
        if (size != 0 && (size <= 16 || size > WordLexicon.CAP + 16))
            throw new IOException("Invalid gesture vocabulary");
        byte[] prior = new byte[size];
        byte[] bytes = new byte[count * 4];
        in.readFully(bytes);
        in.readFully(prior);
        CRC32 crc = new CRC32();
        crc.update(bytes);
        crc.update(prior);
        if (in.read() != -1 || (int) crc.getValue() != checksum) throw new IOException("Damaged gesture model");
        float[] weights = new float[count];
        ByteBuffer.wrap(bytes).asFloatBuffer().get(weights);
        for (float value : weights) if (!Float.isFinite(value)) throw new IOException("Invalid gesture weights");
        return new GestureModel(weights, prior, null);
    }

    /** Normalize to pitches of the current keyboard. No Android coordinates enter the model. */
    static final class Layout {
        final float midX, midY, pitchX, pitchY;
        final float[] x, y;

        final boolean russian;

        Layout(float[] keyX, float[] keyY, boolean russian) {
            this.russian = russian;
            float top = Float.MAX_VALUE, bottom = -Float.MAX_VALUE;
            for (float v : keyY) {
                top = Math.min(top, v);
                bottom = Math.max(bottom, v);
            }
            int count = 0;
            float left = Float.MAX_VALUE, right = -Float.MAX_VALUE;
            for (int i = 0; i < keyY.length; i++) {
                if (keyY[i] > top + .1f) continue;
                count++;
                left = Math.min(left, keyX[i]);
                right = Math.max(right, keyX[i]);
            }
            midX = (right + left) * .5f;
            midY = (bottom + top) * .5f;
            pitchX = (right - left) / Math.max(1, count - 1);
            pitchY = (bottom - top) * .5f;
            x = new float[keyX.length];
            y = new float[keyY.length];
            if (usable()) for (int i = 0; i < x.length; i++) {
                x[i] = (keyX[i] - midX) / pitchX;
                y[i] = (keyY[i] - midY) / pitchY;
            }
        }

        boolean usable() { return x.length >= 26 && pitchX > .1f && pitchY > .1f; }
    }

    /** One decode, never shared between the warm path and the dictionary worker. */
    static final class Evidence {
        final long[] reachable;
        final float[] keyCost;
        final double[] odds;
        private final double normalizer;
        private final double[] total = new double[WordLexicon.MAX + 1];
        private final double[] letter = new double[WordLexicon.MAX + 1];

        Evidence(double[] odds, double normalizer, long[] reachable, float[] keyCost) {
            this.reachable = reachable;
            this.keyCost = keyCost;
            this.odds = odds;
            this.normalizer = normalizer;
        }

        // CTC forward recurrence, divided by the product of blank probabilities.
        // Adjacent identical keys were already collapsed by the gesture index.
        float cost(byte[] path, int from, int to) {
            int length = to - from;
            if (length > WordLexicon.MAX) return Float.POSITIVE_INFINITY;
            Arrays.fill(total, 1, length + 1, 0);
            Arrays.fill(letter, 1, length + 1, 0);
            total[0] = 1;
            for (int t = 0; t < STEPS; t++) {
                for (int i = Math.min(t + 1, length); i >= 1; i--) {
                    int key = path[from + i - 1] & 255;
                    letter[i] = (letter[i] + total[i - 1]) * odds[key * STEPS + t];
                    total[i] += letter[i];
                }
            }
            return (float) Math.max(0, normalizer - Math.log(Math.max(1e-250, total[length])));
        }
    }

    Evidence evaluate(Layout layout, List<SwipeDecoder.Point> trace) {
        if (!layout.usable() || trace.size() < 5) return null;
        int n = trace.size();
        float[] x = new float[n], y = new float[n], axis = new float[n];
        // Preserve more of the recorded point density on the tighter RU
        // layout. This keeps a slow turn distinct from a quick pass.
        float sampleWeight = layout.russian ? .27f : .10f;
        int last = -1;
        for (int i = 0; i < n; i++) {
            SwipeDecoder.Point p = trace.get(i);
            float px = (p.x - layout.midX) / layout.pitchX, py = (p.y - layout.midY) / layout.pitchY;
            if (last >= 0) {
                float distance = distance(px - x[last], py - y[last]);
                if (distance < .045f) continue;
                axis[last + 1] = axis[last] + distance + sampleWeight;
            }
            x[++last] = px;
            y[last] = py;
        }
        if (last < 4) return null;
        float[] px = new float[STEPS], py = new float[STEPS];
        int j = 1;
        for (int t = 0; t < STEPS; t++) {
            float at = axis[last] * t / (STEPS - 1);
            while (j < last && axis[j] < at) j++;
            float f = (at - axis[j - 1]) / (axis[j] - axis[j - 1]);
            px[t] = x[j - 1] + f * (x[j] - x[j - 1]);
            py[t] = y[j - 1] + f * (y[j] - y[j - 1]);
        }
        float[] a = new float[STEPS * WIDTH], b = new float[STEPS * WIDTH];
        float length = 0;
        for (int t = 0; t < STEPS; t++) {
            int i = t * FEATURES, prev = Math.max(0, t - 1), next = Math.min(STEPS - 1, t + 1);
            a[i] = px[t] * .2f;
            a[i + 1] = py[t];
            a[i + 2] = 2 * (px[t] - px[prev]);
            a[i + 3] = 2 * (py[t] - py[prev]);
            a[i + 4] = 2 * (px[next] - px[t]);
            a[i + 5] = 2 * (py[next] - py[t]);
            a[i + 6] = distance(a[i + 2], a[i + 3]);
            length += a[i + 6] * .5f;
            a[i + 8] = 2f * t / (STEPS - 1) - 1f;
        }
        if (!(length >= .1f && length < 100f)) return null;
        for (int i = 0; i < STEPS * FEATURES; i += FEATURES) {
            a[i + 7] = a[i + 6] * (.5f * (STEPS - 1) / length);
            a[i + 9] = length * .05f;
            float prior = Math.max(.10f, a[i + 6]);
            float following = distance(a[i + 4], a[i + 5]);
            a[i + 10] = a[i + 2] / prior;
            a[i + 11] = a[i + 3] / prior;
            a[i + 12] = a[i + 4] / Math.max(.10f, following);
            a[i + 13] = a[i + 5] / Math.max(.10f, following);
            a[i + 14] = following * (.5f * (STEPS - 1) / length);
            a[i + 15] = a[i + 10] * a[i + 12] + a[i + 11] * a[i + 13];
        }
        if (layout.russian && spatial != null && convolveRussian(spatial, a, b)) {
            return emissions(layout, px, py, b);
        }
        // The original paired file stores Russian first and English second.
        int offset = !layout.russian && weights.length > PARAMETERS ? PARAMETERS : 0;
        int inputs = FEATURES;
        for (int dilation : DILATION) {
            offset = convolve(a, b, offset, inputs, WIDTH, dilation);
            inputs = WIDTH;
            float[] swap = a; a = b; b = swap;
        }
        convolve(a, b, offset, WIDTH, OUTPUTS, 0);
        return emissions(layout, px, py, b);
    }

    private static float distance(float dx, float dy) { return (float) Math.sqrt(dx * dx + dy * dy); }

    private int convolve(float[] a, float[] b, int offset, int inputs, int outputs, int dilation) {
        int kernel = dilation == 0 ? 1 : 3;
        int bias = offset + kernel * inputs * outputs;
        for (int t = 0; t < STEPS; t++) {
            int first = t < dilation ? 1 : 0;
            int last = t + dilation >= STEPS ? kernel - 1 : kernel;
            int start = (t + (first - 1) * dilation) * inputs;
            for (int o = 0; o < outputs; o++) {
                float value = weights[bias + o];
                int w = offset + (o * kernel + first) * inputs;
                for (int k = first, src = start; k < last; k++, src += dilation * inputs) {
                    for (int c = 0; c < inputs; c++) value += a[src + c] * weights[w++];
                }
                b[t * outputs + o] = dilation == 0 ? value : Math.max(0f, value);
            }
        }
        return bias + outputs;
    }

    private static Evidence emissions(Layout layout, float[] x, float[] y, float[] output) {
        double[] odds = new double[layout.x.length * STEPS];
        long[] reachable = new long[layout.x.length];
        float[] best = new float[layout.x.length];
        double normalizer = 0;
        for (int t = 0; t < STEPS; t++) {
            int i = t * OUTPUTS;
            double cx = x[t] + 1.6 * Math.tanh(output[i]);
            double cy = y[t] + 1.6 * Math.tanh(output[i + 1]);
            double sx = .45 + 4.1 / (1 + Math.exp(-output[i + 2]));
            double sy = .45 + 4.1 / (1 + Math.exp(-output[i + 3]));
            double tilt = 1.65 * Math.tanh(output[i + 4]);
            double sum = 1;
            for (int k = 0; k < layout.x.length; k++) {
                double dx = layout.x[k] - x[t], dy = layout.y[k] - y[t];
                if (dx * dx + dy * dy < 1.95) reachable[k] |= 1L << t;
                dx = (layout.x[k] - cx) * sx;
                dy = (layout.y[k] - cy) * sy;
                double logit = output[i + 5] - dx * dx - dy * dy + tilt * dx * dy;
                // Even at maximum confidence the product over 48 steps fits in a double.
                double ratio = logit < -60 ? 0 : Math.exp(Math.min(10, logit));
                odds[k * STEPS + t] = ratio;
                sum += ratio;
            }
            normalizer += Math.log(sum);
            for (int k = 0; k < layout.x.length; k++) {
                best[k] = Math.max(best[k], (float) (odds[k * STEPS + t] / sum));
            }
        }
        // Relative to an ordinary interior key, for the cheap first pass only.
        for (int k = 0; k < best.length; k++) best[k] = (float) -Math.log(Math.max(best[k], 1e-6f)) - 2.7f;
        return new Evidence(odds, normalizer, reachable, best);
    }
}
