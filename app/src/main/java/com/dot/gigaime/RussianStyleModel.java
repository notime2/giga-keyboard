package com.dot.gigaime;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.zip.CRC32;

/**
 * An additive Russian output layer. The base encoder and ruGPT scores are shared
 * and immutable. One private, online-learned matrix belongs to each word profile.
 */
final class RussianStyleModel {
    static final int MIN_WORDS = 4;
    private static final int MAGIC = 0x47535431; // GST1
    private static final int DIM = 32, INPUTS = 32;
    private final float[] first, hidden, output;
    private final int width;
    private final float bound;

    static RussianStyleModel read(InputStream source, byte[] vocabulary) throws IOException {
        DataInputStream in = new DataInputStream(source);
        if (in.readInt() != MAGIC) throw new IOException("Unknown style weights");
        int size = in.readInt(), expected = in.readInt();
        if (size < 24 || size > 32768) throw new IOException("Invalid style model size");
        byte[] raw = new byte[size];
        in.readFully(raw);
        CRC32 crc = new CRC32();
        crc.update(raw);
        if (in.read() != -1 || (int) crc.getValue() != expected) throw new IOException("Damaged style model");
        ByteBuffer b = ByteBuffer.wrap(raw);
        byte[] id = new byte[16];
        b.get(id);
        if (!Arrays.equals(id, vocabulary)) throw new IOException("Wrong style vocabulary");
        return new RussianStyleModel(b);
    }

    private RussianStyleModel(ByteBuffer b) throws IOException {
        width = b.getInt();
        bound = b.getFloat();
        if (width < 4 || width > 64 || !(bound > 0 && bound <= 6)
                || b.remaining() != Float.BYTES * width * (INPUTS + width + 3)) {
            throw new IOException("Invalid style layer");
        }
        first = readWeights(b, width * (INPUTS + 1));
        hidden = readWeights(b, width * (width + 1));
        output = readWeights(b, width);
    }

    private static float[] readWeights(ByteBuffer b, int n) throws IOException {
        float[] result = new float[n];
        for (int i = 0; i < n; i++) {
            result[i] = b.getFloat();
            if (!(Math.abs(result[i]) < 100)) throw new IOException("Invalid style coefficient");
        }
        return result;
    }

    private static void layer(float[] input, float[] weights, float[] dst) {
        int p = 0;
        for (int i = 0; i < dst.length; ++i) {
            float sum = weights[p++];
            for (float v : input) sum += weights[p++] * v;
            dst[i] = sum / (1f + (float) Math.exp(-sum));
        }
    }

    private float score(float[] x, float[] u, float[] v) {
        layer(x, first, u);
        layer(u, hidden, v);
        float total = 0;
        for (int j = 0; j < width; ++j) total += output[j] * v[j];
        return total;
    }

    /**
     * Online delta rule in the context model's learned word space. Predict the next
     * embedding, then update toward the confirmed word. Only the aggregate projection
     * and running mean are persisted. The short topic estimate is session-local.
     */
    static final class State {
        private static final int LIFE_DAYS = 270;
        static final int BYTES = 16 + Float.BYTES * (DIM + DIM * DIM);
        final float[] mean = new float[DIM], recent = new float[DIM], weights = new float[DIM * DIM];
        private int count, lastDay;
        private float repetition = .1f;

        int count(int day) {
            return lastDay > day + 1 || day - lastDay >= LIFE_DAYS ? 0 : count;
        }

        void observe(ContextModel context, int id, int previous, int day, float repeated) {
            if (id < 0) return;
            if (count > 0 && count(day) == 0) {
                count = 0;
                repetition = .1f;
                Arrays.fill(mean, 0);
                Arrays.fill(weights, 0);
            }
            float[] target = new float[DIM], input = new float[DIM];
            context.wordVector(id, target);
            if (previous >= 0) {
                context.wordVector(previous, input);
                for (int i = 0; i < DIM; ++i) input[i] -= mean[i];
            }
            int age = count == 0 ? 0 : Math.max(0, day - lastDay);
            float decay = .995f * (float) Math.pow(.5, age / 30.);
            count = Math.min(1_000_000, count + 1);
            repetition += .018f * (repeated - repetition);
            float rate = 1f / Math.min(90, count);
            for (int i = 0; i < DIM; ++i) {
                float residual = target[i] - mean[i];
                if (previous >= 0 || age > 0) {
                    int offset = i * DIM;
                    float prediction = 0;
                    for (int j = 0; j < DIM; ++j) prediction += weights[offset+j] * input[j];
                    float error = .35f * (residual - prediction);
                    for (int j = 0; j < DIM; ++j) {
                        int k = offset + j;
                        weights[k] = weights[k] * decay + error * input[j];
                    }
                }
                if (age > 0) recent[i] = mean[i];
                mean[i] += rate * residual;
                recent[i] += Math.max(.15f, rate) * (target[i] - recent[i]);
            }
            lastDay = day;
        }

        byte[] encode() {
            ByteBuffer b = ByteBuffer.allocate(BYTES);
            b.putInt(count).putInt(lastDay).putFloat(repetition);
            for (float x : mean) b.putFloat(x);
            for (float x : weights) b.putFloat(x);
            CRC32 crc = new CRC32();
            crc.update(b.array(), 0, b.position());
            b.putInt((int) crc.getValue());
            return b.array();
        }

        static State decode(byte[] bytes, int day) {
            if (bytes.length != BYTES) return new State();
            CRC32 crc = new CRC32();
            crc.update(bytes, 0, BYTES - 4);
            ByteBuffer b = ByteBuffer.wrap(bytes);
            if ((int) crc.getValue() != b.getInt(BYTES - 4)) return new State();
            State state = new State();
            state.count = b.getInt();
            state.lastDay = b.getInt();
            state.repetition = b.getFloat();
            if (!(state.repetition >= 0 && state.repetition <= 1)) return new State();
            if (state.count <= 0 || state.count > 1_000_000 || state.lastDay < 0 || state.count(day) == 0) return new State();
            for (int i = 0; i < DIM; ++i) {
                float value = b.getFloat();
                if (!(Math.abs(value) <= 1.001f)) return new State();
                state.recent[i] = state.mean[i] = value;
            }
            for (int i = 0; i < state.weights.length; ++i) {
                float value = b.getFloat();
                if (!(Math.abs(value) < 10)) return new State();
                state.weights[i] = value;
            }
            return state;
        }
    }

    // One immutable view of the learned weights per strip. The scratch arrays
    // are owned by this request, not shared between the IME and the worker.
    final class Prediction {
        final WordProfile profile;
        final TypingModel model;
        final ContextModel context;
        final ContextModel.Query query;
        final WordTable vocabulary;
        final WordProfile.History history;
        final int last, day, observations;
        private final float[] mean, topic, prediction = new float[DIM];
        private final float[] features = new float[INPUTS], word = new float[DIM];
        private final float[] a = new float[width], b = new float[width];
        private final float ageFactor, repetition, confidence;
        private final boolean completion;
        private double best = Double.POSITIVE_INFINITY;

        Prediction(WordProfile profile, State state, int day, String previous, String before, int prefix,
                   ContextModel.Query query, WordTable vocabulary) {
            this.profile = profile;
            this.model = profile.styleTyping;
            this.context = profile.styleContext;
            this.history = profile.history(previous, before);
            this.vocabulary = vocabulary;
            this.day = day;
            this.query = query;
            observations = state.count(day);
            int age = Math.max(0, day - state.lastDay);
            ageFactor = (float) Math.pow(.5, age / 30.);
            repetition = Math.min(2, 8 * state.repetition);
            completion = prefix >= 0;
            confidence = Math.min(1, (prefix <= 0 ? .50f : .65f) + .25f * repetition);
            mean = state.mean.clone();
            topic = age == 0 ? state.recent.clone() : mean;
            last = previous == null ? -1 : model.indexOf(previous);
            if (last >= 0) {
                context.wordVector(last, word);
                for (int j = 0; j < DIM; ++j) word[j] -= mean[j];
                for (int i = 0; i < DIM; ++i) {
                    float sum = 0;
                    for (int j = 0; j < DIM; ++j) sum += state.weights[i*DIM+j] * word[j];
                    prediction[i] = sum;
                }
            }
            features[0] = prefix <= 0 ? 1 : 0;
            features[1] = prefix == 3 ? 1 : 0;
            features[6] = previous == null ? 1 : 0;
            features[7] = before == null ? 1 : 0;
            features[10] = Math.min(1.7f, (float) Math.log1p(observations) * .2f);
        }

        void consider(double cost) { best = Math.min(best, cost); }

        double lift(String candidate, int index, double cost, boolean recovered) {
            if (!Double.isFinite(cost)) return 0;
            double prior = index < 0 ? 16 : model.unigramCost(index);
            float[] x = features;
            x[2] = clamp((prior-9) * .25);
            x[3] = Math.min(2, candidate.length() / 6f);
            x[4] = clamp((Math.log1p(vocabulary.weightOf(candidate))-9) * .25);
            x[5] = query == null || index < 0 ? 0 : clamp(query.lift(index) * .33);
            x[8] = (float) Math.min(2, cost * .1);
            x[9] = recovered ? 1 : 0;
            x[27] = index < 0 ? 1 : 0;
            x[28] = index >= 0 && index == last ? 1 : 0;
            x[29] = Double.isFinite(best) ? (float) Math.min(2, (cost - best) * .25) : 0;
            x[30] = (float) Math.min(2, best * .15);
            // Subtract the same head with no personal evidence. A lexical
            // property of the word alone cannot change its rank.
            float baseline = score(x, a, b);
            profile.fillEvidence(candidate, history, day, x);
            context.wordVector(index, word);
            float similarity = 0, local = 0, association = 0;
            for (int i = 0; i < DIM; ++i) {
                float distance = word[i] - mean[i];
                similarity += mean[i] * word[i];
                local += (topic[i] - mean[i]) * distance;
                association += prediction[i] * distance;
            }
            float trust = ageFactor * Math.min(1f, observations / 32f);
            x[24] = 4 * similarity * trust;
            x[25] = 6 * local * trust;
            x[26] = 8 * association * trust;
            x[31] = repetition;
            float personal = score(x, a, b);
            float scale = x[20] > 0 ? 1f : confidence;
            // A common word already has a strong population prior. Leave
            // room for new words, especially without a matching phrase.
            // Swipe has its own term for the population frequency.
            double overlap = completion ? x[13] * Math.max(.30, Math.min(1, (11 - prior) / 5)) : 0;
            double discount = overlap * (x[20] > 0 ? .17 : .34);
            Arrays.fill(x, 11, 27, 0);
            x[31] = 0;
            return scale * bound * Math.tanh((personal - baseline) / bound) - discount;
        }

        private float clamp(double x) { return (float) Math.min(2, Math.max(-2, x)); }
    }
}
