package com.dot.gigaime;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.zip.CRC32;

/** Quantized six-token language model. Vocabulary is restricted to existing continuation words. */
final class ContextModel {
    static final int HISTORY = 6;
    private static final int MAGIC = 0x47435832; // GCX2
    private static final int WORDS = 32768, SUFFIXES = 4096, OUTPUTS = 2048;
    private static final int DIM = 48, HIDDEN = 192, PROJECT = 64, AUX = 32;
    private final WordTable outputIds;
    private final byte[] fingerprint = new byte[16];
    private final char[] tokenIds;
    private volatile TypingModel verifiedModel;
    private final String[] words = new String[OUTPUTS + 1];
    private final Matrix embeddings, hidden, refine, projection, classifier, query, lexical;
    private RussianStyleModel style;

    static ContextModel read(InputStream source, boolean ru) throws IOException {
        DataInputStream in = new DataInputStream(source);
        if (in.readInt() != MAGIC || in.readUnsignedShort() != (ru ? 0x7275 : 0x656e)) {
            throw new IOException("Wrong language or context model version");
        }
        int size = in.readInt(), checksum = in.readInt();
        if (size <= 0 || size > 5_000_000) throw new IOException("Bad context model length");
        byte[] bytes = new byte[size];
        in.readFully(bytes);
        CRC32 crc = new CRC32();
        crc.update(bytes);
        if (in.read() != -1 || (int) crc.getValue() != checksum) throw new IOException("Damaged context model");
        return new ContextModel(new DataInputStream(new ByteArrayInputStream(bytes)), ru);
    }

    private ContextModel(DataInputStream in, boolean ru) throws IOException {
        in.readFully(fingerprint);
        int n = in.readInt();
        if (n <= 0 || n > WordLexicon.CAP) throw new IOException("Invalid vocabulary length");
        tokenIds = new char[n];
        for (int i = 0; i < n; i++) {
            tokenIds[i] = in.readChar();
            if (tokenIds[i] < 3 || tokenIds[i] >= 3 + WORDS + SUFFIXES)
                throw new IOException("Invalid context code");
        }
        WordTable.Builder output = new WordTable.Builder(OUTPUTS);
        for (int i = 1; i <= OUTPUTS; i++) {
            String word = readWord(in);
            if (word.isEmpty()) throw new IOException("Empty output word");
            output.putMax(word, i);
            if (!ru && (word.equals("i") || word.startsWith("i'"))) word = "I" + word.substring(1);
            words[i] = word;
        }
        outputIds = output.build();
        embeddings = new Matrix(in, WORDS + SUFFIXES + 3, DIM, false);
        hidden = new Matrix(in, HIDDEN, DIM * HISTORY, true);
        refine = new Matrix(in, HIDDEN, HIDDEN, true);
        projection = new Matrix(in, PROJECT, HIDDEN, true);
        classifier = new Matrix(in, OUTPUTS + 1, PROJECT, true);
        query = new Matrix(in, AUX, HIDDEN, true);
        lexical = new Matrix(in, WORDS + SUFFIXES + 3, AUX, false);
        if (in.read() != -1) throw new IOException("Trailing context model data");
    }

    private static String readWord(DataInputStream in) throws IOException {
        byte[] encoded = new byte[in.readUnsignedByte()];
        in.readFully(encoded);
        return new String(encoded, StandardCharsets.UTF_8);
    }

    private static final class Matrix {
        final byte[] values;
        final float[] scale, bias;
        final int width;

        Matrix(DataInputStream in, int rows, int width, boolean withBias) throws IOException {
            this.width = width;
            scale = new float[rows];
            for (int i = 0; i < rows; i++) {
                scale[i] = in.readFloat();
                if (!(scale[i] > 0) || !Float.isFinite(scale[i])) throw new IOException("Invalid matrix scale");
            }
            values = new byte[rows * width];
            in.readFully(values);
            bias = withBias ? new float[rows] : null;
            if (withBias) for (int i = 0; i < rows; i++) {
                bias[i] = in.readFloat();
                if (!Float.isFinite(bias[i])) throw new IOException("Invalid matrix bias");
            }
        }

        float[] apply(float[] input, boolean relu) {
            float[] out = new float[scale.length];
            int pos = 0;
            for (int row = 0; row < out.length; row++) {
                float sum = 0;
                for (int j = 0; j < width; j++) sum += values[pos++] * input[j];
                float value = sum * scale[row] + bias[row];
                out[row] = relu ? Math.max(value, 0) : value;
            }
            return out;
        }
    }

    boolean matches(TypingModel model) {
        if (model == null || tokenIds.length != model.wordCount()) return false;
        if (verifiedModel == model) return true;
        if (!Arrays.equals(fingerprint, model.sha256Prefix16())) return false;
        verifiedModel = model;
        return true;
    }

    // Called on the dictionary worker, before publishing the context model.
    void loadStyle(InputStream input) throws IOException {
        style = RussianStyleModel.read(input, fingerprint);
    }

    RussianStyleModel style() { return style; }

    // The per-row quantization scale cancels in a unit-length projection.
    void wordVector(int index, float[] out) {
        if (index < 0 || index >= tokenIds.length) {
            Arrays.fill(out, 0f);
            return;
        }
        int offset = tokenIds[index] * AUX;
        float norm = 0;
        for (int i = 0; i < AUX; ++i) {
            out[i] = lexical.values[offset + i];
            norm += out[i] * out[i];
        }
        float inv = 1f / (float) Math.sqrt(Math.max(.00001f, norm));
        for (int i = 0; i < AUX; ++i) out[i] *= inv;
    }

    private int wordId(String token, TypingModel model) {
        int id;
        if (token.equals(",")) id = 1;
        else if (token.equals(":") || token.equals("\u2014")) id = 2;
        else {
            int index = model.indexOf(token);
            id = index < 0 ? 0 : tokenIds[index];
            if (id == 0) {
                // A rare word can still tell us about agreement via its ending.
                int hash = 0;
                for (int i = Math.max(0, token.length() - 3); i < token.length(); i++) {
                    hash = hash * 37 + token.charAt(i);
                }
                id = 3 + WORDS + hash % SUFFIXES;
            }
        }
        return id;
    }

    void push(int[] history, String token, TypingModel model) {
        int id = wordId(token, model);
        System.arraycopy(history, 1, history, 0, HISTORY - 1);
        history[HISTORY - 1] = id;
    }

    private float[] encode(int[] history) {
        float[] input = new float[HISTORY * DIM];
        for (int t = 0; t < HISTORY; t++) {
            int id = history[t];
            for (int j = 0; j < DIM; j++) {
                input[t * DIM + j] = embeddings.values[id * DIM + j] * embeddings.scale[id];
            }
        }
        float[] h = hidden.apply(input, true);
        float[] residual = refine.apply(h, true);
        for (int i = 0; i < h.length; i++) h[i] += residual[i];
        return h;
    }

    /** A single history projection shared by all candidates of this request. */
    final class Query {
        private final float[] vector;
        final RussianContinuationModel.Scores russian;

        private Query(float[] hidden, RussianContinuationModel.Scores russian) {
            vector = query.apply(hidden, false);
            this.russian = russian;
        }

        // In-batch negatives follow the unigram distribution. This estimates
        // the extra evidence from context, separate from a word's popularity.
        float lift(int wordIndex) {
            int id = tokenIds[wordIndex];
            float total = 0;
            int offset = id * AUX;
            for (int i = 0; i < AUX; i++) total += lexical.values[offset + i] * vector[i];
            return total * lexical.scale[id];
        }
    }

    Query prefixQuery(int[] history) {
        return prefixQuery(history, null);
    }

    Query prefixQuery(int[] history, RussianContinuationModel.Scores russian) {
        return new Query(encode(history), russian);
    }

    private float[] probabilities(float[] h) {
        float[] logits = classifier.apply(projection.apply(h, false), false);
        float max = logits[0];
        for (float value : logits) max = Math.max(value, max);
        double total = 0;
        for (int i = 0; i < logits.length; i++) {
            logits[i] = (float) Math.exp(logits[i] - max);
            total += logits[i];
        }
        for (int i = 0; i < logits.length; i++) logits[i] /= total;
        return logits;
    }

    // The short table has rare collocations missing from the neural vocabulary.
    // Keep their rank as a prior. Class 0 is all other words and is never displayed.
    String[] following(int[] history, String before, String last, String[] base, boolean triple,
                       TypingModel model, TrigramModel trigrams, WordProfile profile) {
        float[] encoded = encode(history);
        float[] probability = probabilities(encoded);
        Query projection = new Query(encoded, null);
        String[] result = new String[3];
        float[] scores = new float[3];
        int prev = model.indexOf(last);
        int prev2 = prev < 0 ? -1 : model.indexOf(before);
        // Prefer a specific two-word collocation to a generic one-word fallback.
        // At the start of a sentence there is little evidence for reordering.
        float prior;
        if (history[HISTORY - 2] == 0) prior = .24f;
        else if (model.isRussian()) prior = triple ? .075f : .012f;
        else prior = triple ? .16f : .04f;
        if (base != null) {
            for (int i = 0; i < Math.min(base.length, 3); i++) {
                String word = base[i];
                int id = outputIds.weightOf(word.toLowerCase(Locale.ROOT));
                float score = prior / (1 + i * 1.5f);
                if (id > 0) {
                    score += probability[id];
                    probability[id] = 0;
                }
                float combined = contextualScore(word, score, model, trigrams, prev2, prev, projection, profile);
                insert(result, scores, word, combined);
            }
        }
        // Re-evaluate only a handful of likely continuations with the full language scores.
        int[] best = new int[6];
        probability[0] = .0035f;
        for (int i = 1; i < words.length; i++) {
            if (probability[i] <= probability[best[best.length - 1]] || words[i].equalsIgnoreCase(last)) continue;
            int j = best.length - 1;
            while (j > 0 && probability[i] > probability[best[j - 1]]) {
                best[j] = best[j - 1];
                j--;
            }
            best[j] = i;
        }
        for (int id : best) {
            if (id == 0) break;
            float score = contextualScore(words[id], probability[id], model, trigrams, prev2, prev, projection, profile);
            insert(result, scores, words[id], score);
        }
        if (result[0] == null) return null;
        return result[2] == null ? Arrays.copyOf(result, result[1] == null ? 1 : 2) : result;
    }

    private static float contextualScore(String word, float score, TypingModel model, TrigramModel trigrams,
                                         int prev2, int prev, Query projection, WordProfile profile) {
        String lower = word.toLowerCase(Locale.ROOT);
        if (model.isBlocked(lower)) return 0f;
        int idx = model.indexOf(lower);
        // The classifier estimates the next word. The lexical head adds
        // evidence for words unusually likely in this particular context.
        double uni = idx < 0 ? 16 : model.unigramCost(idx);
        double bonus = idx < 0 ? 0 : .22 * Math.max(-3, Math.min(4, projection.lift(idx)));
        if (idx >= 0 && prev >= 0) {
            double cost = model.languageCost(prev2, prev, idx, trigrams);
            score += .60f * (float) Math.exp(-cost);
            if (model.isRussian()) bonus += .10 * Math.max(-1, Math.min(5, uni - cost));
        }
        if (profile != null) bonus += .50 * profile.predictionBoost(lower, uni);
        return score * (float) Math.exp(bonus);
    }

    private static void insert(String[] words, float[] scores, String word, float score) {
        int i = words.length - 1;
        if (score <= scores[i]) return;
        while (i > 0 && score > scores[i - 1]) {
            scores[i] = scores[i - 1];
            words[i] = words[i - 1];
            i--;
        }
        words[i] = word;
        scores[i] = score;
    }
}
