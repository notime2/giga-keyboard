package com.dot.gigaime;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

/** Russian letter probabilities from one gesture. Never reads the editor or stores a trajectory. */
final class RussianSwipeModel {
    private static final int MAGIC = 0x47525332; // GRS2
    private static final int BLOCK = 32;
    private static final int STEPS = 48;
    private static final int OUTPUTS = 33;
    private static final int ENCODED = STEPS * OUTPUTS + 24 * 96;
    private static final int POSITIONS = 16;
    private final ByteBuffer weights;
    private final long[] frequencies;
    final WordTable extra;

    private static native int weightBytes();
    private static native boolean run(ByteBuffer weights, float[] samples, boolean timed, float[] logits);
    private static native boolean score(ByteBuffer weights, float[] encoded, byte[] paths, float[] costs);

    static RussianSwipeModel read(InputStream source) throws IOException {
        DataInputStream in = new DataInputStream(source);
        if (in.readInt() != MAGIC) throw new IOException("Unknown Russian swipe model");
        int length = in.readInt(), checksum = in.readInt();
        int network = in.readInt(), counts = in.readInt(), words = in.readInt();
        if (length < 1 || length > 6 * 1024 * 1024 || network <= 0 || counts < 0 || counts > WordLexicon.CAP
                || words < 0 || words > 8192 || network + 8L * counts + 4L * words > length) {
            throw new IOException("Invalid Russian swipe header");
        }
        byte[] payload = new byte[length];
        in.readFully(payload);
        CRC32 crc = new CRC32();
        crc.update(payload);
        if (in.read() != -1 || (int) crc.getValue() != checksum) throw new IOException("Damaged Russian swipe model");
        try {
            System.loadLibrary("giga-next");
            int blocks = (weightBytes() / Float.BYTES + BLOCK - 1) / BLOCK;
            if (ByteOrder.nativeOrder() != ByteOrder.LITTLE_ENDIAN || network != blocks * (BLOCK + Float.BYTES))
                throw new IOException("Incompatible swipe network");
        } catch (LinkageError unavailable) {
            throw new IOException("Russian swipe engine unavailable", unavailable);
        }
        return new RussianSwipeModel(payload, network, counts, words);
    }

    private RussianSwipeModel(byte[] payload, int network, int counts, int words) throws IOException {
        weights = ByteBuffer.allocateDirect(weightBytes()).order(ByteOrder.LITTLE_ENDIAN);
        FloatBuffer output = weights.asFloatBuffer();
        ByteBuffer packed = ByteBuffer.wrap(payload, 0, network).order(ByteOrder.LITTLE_ENDIAN);
        float[] block = new float[BLOCK];
        while (output.hasRemaining()) {
            float scale = packed.getFloat();
            if (!(scale > 0 && scale < 1.f)) throw new IOException("Invalid Russian swipe scale");
            for (int j = 0; j < BLOCK; ++j) block[j] = packed.get() * scale;
            output.put(block, 0, Math.min(BLOCK, output.remaining()));
        }
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload, network, payload.length - network));
        frequencies = new long[counts];
        for (int i = 0; i < counts; ++i) {
            long value = in.readLong();
            if ((value & 255) == 0 || (i > 0 && (value & ~255L) <= (frequencies[i - 1] & ~255L)))
                throw new IOException("Invalid Russian swipe frequencies");
            frequencies[i] = value;
        }
        WordTable.Builder builder = new WordTable.Builder(words);
        for (int i = 0; i < words; ++i) {
            String word = in.readUTF();
            int frequency = in.readUnsignedShort();
            if (frequency == 0 || !word.equals(WordLexicon.normalize(word, true)))
                throw new IOException("Invalid supplementary word");
            builder.putMax(word, frequency);
        }
        if (in.read() != -1 || builder.size() != words) throw new IOException("Invalid Russian swipe vocabulary");
        extra = builder.build();
    }

    // Only the aggregate log count of an existing spelling, quantized in .05
    // steps. Signatures are checked for collisions at export. Never query this
    // table for a user's custom spelling.
    float logFrequency(String word) {
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < word.length(); ++i) {
            char c = word.charAt(i);
            h = (h ^ (c == 'ё' ? 'е' : c)) * 0x100000001b3L;
        }
        long key = h & ~255L;
        int at = ~Arrays.binarySearch(frequencies, key);
        if (at >= frequencies.length || (frequencies[at] & ~255L) != key) return 0;
        return (frequencies[at] & 255) * .05f;
    }

    /** Normalize each row separately. In particular, ъ is a twelfth key on
     * our top row, while many training keyboards only have eleven. */
    static final class Layout {
        private final float[] left = new float[3];
        private final float[] scale = new float[3];
        private float top, pitch;

        static Layout create(Map<Character, SwipeDecoder.Point> keys) {
            Layout result = new Layout();
            for (int row = 0; row < 3; ++row) {
                SwipeDecoder.Point a = keys.get("йфя".charAt(row));
                SwipeDecoder.Point b = keys.get("хэю".charAt(row));
                if (a == null || b == null || !(b.x - a.x > .1f)) return null;
                if (row == 0) result.top = a.y;
                if (row == 2) result.pitch = (a.y - result.top) * .5f;
                result.left[row] = a.x;
                result.scale[row] = (row == 2 ? 7.63f : 10f) / (b.x - a.x);
            }
            return result.pitch > .1f ? result : null;
        }

        private float horizontal(float x, int row) {
            return (x - left[row]) * scale[row] - (row == 2 ? 3.815f : 5f);
        }

        float position(float x, float row) {
            int from = row > 1 ? 1 : 0;
            float a = horizontal(x, from);
            return a + (row - from) * (horizontal(x, from + 1) - a);
        }
    }

    float[] evaluate(Layout layout, List<SwipeDecoder.Point> trace) {
        int n = trace.size();
        if (layout == null || n < 5 || n > 1024) return null;
        float[] x = new float[n], y = new float[n], axis = new float[n], seconds = new float[n];
        int last = -1;
        int origin = trace.get(0).elapsedMs;
        boolean timed = origin >= 0;
        int previous = origin;
        for (SwipeDecoder.Point p : trace) {
            float row = (p.y - layout.top) / layout.pitch;
            float px = layout.position(p.x, row), py = row - 1;
            if (!(Math.abs(px) < 12 && Math.abs(py) < 6)) return null;
            if (p.elapsedMs < previous || p.elapsedMs - origin > 8000) timed = false;
            previous = p.elapsedMs;
            if (last >= 0) {
                float dx = px - x[last], dy = py - y[last];
                float distance = (float) Math.sqrt(dx * dx + dy * dy);
                if (distance < .045f) continue;
                // Preserve local point density in addition to travelled distance.
                axis[last + 1] = axis[last] + distance + .32f;
            }
            x[++last] = px;
            y[last] = py;
            seconds[last] = (p.elapsedMs - origin) * .001f;
        }
        if (last < 3 || axis[last] > 170) return null;
        timed &= seconds[last] >= .025f;
        float[] path = new float[3 * STEPS];
        int j = 1;
        for (int i = 0; i < STEPS; ++i) {
            float at = axis[last] * i / (STEPS - 1);
            while (j < last && axis[j] < at) ++j;
            float f = (at - axis[j - 1]) / (axis[j] - axis[j - 1]);
            path[3 * i] = x[j - 1] + f * (x[j] - x[j - 1]);
            path[3 * i + 1] = y[j - 1] + f * (y[j] - y[j - 1]);
            if (timed) path[3 * i + 2] = seconds[j - 1] + f * (seconds[j] - seconds[j - 1]);
        }
        float[] logits = new float[ENCODED];
        return run(weights, path, timed, logits) ? logits : null;
    }

    // Each candidate supplies its own preceding letters. Nothing comes from
    // text before the cursor. The encoder features belong to this gesture only.
    float[] spellingCosts(float[] encoded, String[] choices) {
        byte[] paths = new byte[choices.length * POSITIONS];
        for (int i = 0; i < choices.length; ++i) {
            int base = i * POSITIONS;
            String word = choices[i];
            int count = 0;
            for (int p = 0; p < word.length(); ++p) {
                char ch = word.charAt(p);
                if (ch == '-') continue;
                int id = (ch == 'ё' ? 'е' : ch) - 'а' + 1;
                if (id < 1 || id > 32) return null;
                if (count > 0 && paths[base + count] == id) continue;
                if (++count == POSITIONS) return null;
                paths[base + count] = (byte) id;
            }
            paths[base] = (byte) count;
        }
        float[] costs = new float[choices.length];
        return score(weights, encoded, paths, costs) ? costs : null;
    }

    // Convert alphabet logits into odds in the active decoder's key order.
    // The existing beam and forward recurrence work in units of blank mass.
    static GestureModel.Evidence emissions(float[] logits, int[] keyIndex, GestureModel.Evidence old) {
        if (logits == null || old == null) return null;
        int n = old.reachable.length;
        double[] odds = new double[n * STEPS];
        float[] best = new float[n];
        double normalizer = 0;
        for (int t = 0; t < STEPS; ++t) {
            int base = t * OUTPUTS;
            double sum = 1;
            for (int k = 1; k < OUTPUTS; ++k) {
                int key = keyIndex['а' - 1 + k];
                if (key < 0) continue;
                double log = logits[base + k] - logits[base];
                double value = log < -60 ? 0 : Math.exp(Math.min(10, log));
                odds[key * STEPS + t] = value;
                sum += value;
            }
            int yo = keyIndex['ё'], e = keyIndex['е'];
            if (yo >= 0 && e >= 0 && yo != e) {
                double value = .02 * odds[e * STEPS + t];
                odds[yo * STEPS + t] = value;
                sum += value;
            }
            normalizer += Math.log(sum);
            for (int k = 0; k < n; ++k) best[k] = Math.max(best[k], (float) (odds[k * STEPS + t] / sum));
        }
        for (int k = 0; k < n; ++k) best[k] = (float) -Math.log(Math.max(best[k], 1e-6f)) - 2.7f;
        return new GestureModel.Evidence(odds, normalizer, old.reachable, best);
    }
}
