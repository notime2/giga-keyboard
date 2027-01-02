package com.dot.gigaime;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.CRC32;

/** One Russian context computation shared by the strip, completions and swipe. */
final class RussianContinuationModel {
    private static final int MAGIC = 0x314e5247; // GRN1, little endian
    private static final int LIMIT = 20, VOCAB = 43132, SHORTLIST = 48;
    private static final int HEADER = 16, WEIGHT_BYTES = 63656352, MAX_SIZE = WEIGHT_BYTES + 2_000_000;
    private final ByteBuffer weights;
    private final PieceIndex pieces;
    private final byte[] fingerprint = new byte[16];
    private final char[] alphabet = new char[256], rows;
    private final long[] merges;
    private final String[] words;
    private volatile TypingModel verified;

    private static native int scratchBytes();
    private static native boolean run(ByteBuffer weights, ByteBuffer scratch, int[] tokens, int start, float[] logits);
    private static native boolean extend(ByteBuffer weights, ByteBuffer scratch, int start, int[] first,
                                         byte[] boundaries, int[] requests, float[] costs);

    /** Stream reader for host tools. Android maps the uncompressed asset directly from the APK. */
    static RussianContinuationModel read(InputStream source) throws IOException {
        return read(source, null);
    }

    static RussianContinuationModel read(InputStream source, InputStream index) throws IOException {
        DataInputStream in = new DataInputStream(source);
        byte[] header = new byte[HEADER];
        in.readFully(header);
        ByteBuffer h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        int size = h.getInt(4);
        if (h.getInt(0) != MAGIC || size < WEIGHT_BYTES || size > MAX_SIZE) throw new IOException("Bad GRN1 header");
        ByteBuffer file = ByteBuffer.allocateDirect(HEADER + size);
        file.put(header);
        byte[] buffer = new byte[65536];
        while (file.hasRemaining()) {
            int n = Math.min(file.remaining(), buffer.length);
            in.readFully(buffer, 0, n);
            file.put(buffer, 0, n);
        }
        if (in.read() != -1) throw new IOException("Trailing GRN1 data");
        ((Buffer) file).flip();
        return fromBuffer(file, index);
    }

    static RussianContinuationModel fromBuffer(ByteBuffer data) throws IOException {
        return fromBuffer(data, null);
    }

    static RussianContinuationModel fromBuffer(ByteBuffer data, InputStream index) throws IOException {
        if (!data.isDirect() || data.remaining() < HEADER) throw new IOException("Expected a mapped GRN1 file");
        ByteBuffer b = data.slice().order(ByteOrder.LITTLE_ENDIAN);
        int magic = b.getInt(), length = b.getInt(), checksum = b.getInt(), metadata = b.getInt();
        if (magic != MAGIC || length != b.remaining() || length > MAX_SIZE ||
            metadata < 32 || metadata % 16 != 0 || length - metadata != WEIGHT_BYTES) {
            throw new IOException("Invalid GRN1 layout");
        }
        CRC32 crc = new CRC32();
        crc.update(b.duplicate());
        if ((int) crc.getValue() != checksum) throw new IOException("Damaged Russian continuation model");
        try {
            System.loadLibrary("giga-next");
            return new RussianContinuationModel(b, metadata, checksum, index);
        } catch (LinkageError | java.nio.BufferUnderflowException e) {
            throw new IOException("Cannot load Russian continuation model", e);
        }
    }

    private RussianContinuationModel(ByteBuffer file, int metadata, int checksum, InputStream index) throws IOException {
        ByteBuffer b = file.slice().order(ByteOrder.LITTLE_ENDIAN);
        ((Buffer) b).limit(metadata);
        b.get(fingerprint);
        pieces = index == null ? null : new PieceIndex(index, fingerprint, checksum);
        int vocab = b.getInt(), outputs = b.getInt();
        if (vocab != VOCAB || outputs < SHORTLIST || outputs > VOCAB) throw new IOException("Wrong GRN1 vocabulary");
        words = new String[outputs];
        int tokens = b.getInt(), pairs = b.getInt();
        if (tokens != 50257 || pairs != 43060) throw new IOException("Invalid Russian tokenizer");
        for (int i = 0; i < alphabet.length; ++i) {
            alphabet[i] = b.getChar();
            if (alphabet[i] >= tokens) throw new IOException("Invalid initial byte");
        }
        rows = new char[tokens];
        for (int i = 0; i < tokens; ++i) {
            rows[i] = b.getChar();
            if (rows[i] != 65535 && rows[i] >= VOCAB) throw new IOException("Invalid embedding row");
        }
        merges = new long[pairs];
        for (int i = 0; i < pairs; ++i) {
            int a = b.getChar(), c = b.getChar(), target = b.getChar();
            if (target >= tokens || a >= target || c >= target || rows[target] == 65535)
                throw new IOException("Invalid merge");
            merges[i] = ((long) a << 32) | ((long) c << 16) | target;
        }
        Arrays.sort(merges);
        for (int i = 0; i < words.length; ++i) {
            byte[] encoded = new byte[b.get() & 255];
            b.get(encoded);
            words[i] = new String(encoded, StandardCharsets.UTF_8);
            if (words[i].isEmpty()) throw new IOException("Empty continuation");
        }
        if (b.remaining() > 15) throw new IOException("Unexpected GRN1 metadata");
        ((Buffer) file).position(HEADER + metadata);
        weights = file.slice().asReadOnlyBuffer();
    }

    /** First and second token rows and their remaining word costs in HXTM order. */
    private static final class PieceIndex {
        final char[] first, second;
        final byte[] share, remaining;
        final byte[] boundaries = new byte[VOCAB];
        final char[] used;
        final int[] heads = new int[VOCAB];
        final int[] siblings;

        PieceIndex(InputStream stream, byte[] vocabulary, int modelChecksum) throws IOException {
            DataInputStream in = new DataInputStream(stream);
            int magic = in.readInt(), length = Integer.reverseBytes(in.readInt());
            int checksum = Integer.reverseBytes(in.readInt());
            if (magic != 0x47525031 || length < 27 || length > 2_000_000) throw new IOException("Invalid GRP1 header");
            byte[] data = new byte[length];
            in.readFully(data);
            CRC32 crc = new CRC32();
            crc.update(data);
            if (in.read() != -1 || (int) crc.getValue() != checksum) throw new IOException("Damaged piece index");
            ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            byte[] fingerprint = new byte[16];
            b.get(fingerprint);
            if (!Arrays.equals(fingerprint, vocabulary) || b.getInt() != modelChecksum)
                throw new IOException("Mismatched piece index");
            int size = b.getInt();
            if (size <= 0 || size > 200000 || b.remaining() != size * 6 + VOCAB)
                throw new IOException("Invalid word count");
            first = new char[size];
            second = new char[size];
            share = new byte[size];
            remaining = new byte[size];
            Arrays.fill(heads, -1);
            siblings = new int[size];
            int n = 0;
            for (int i = 0; i < size; i++) {
                char id = b.getChar();
                if (id >= VOCAB) throw new IOException("Invalid token row");
                first[i] = id;
                if (heads[id] < 0) n++;
                siblings[i] = heads[id];
                heads[id] = i;
            }
            for (int i = 0; i < size; i++) {
                second[i] = b.getChar();
                if (second[i] != 65535 && second[i] >= VOCAB) throw new IOException("Invalid second token");
            }
            b.get(share).get(remaining).get(boundaries);
            used = new char[n];
            int pos = 0;
            for (int id = 0; id < heads.length; id++) if (heads[id] >= 0) used[pos++] = (char) id;
        }
    }

    boolean canScoreWords(TypingModel model) {
        return pieces != null && matches(model) && pieces.first.length == model.wordCount();
    }

    boolean matches(TypingModel model) {
        if (model == null || !model.isRussian()) return false;
        if (model == verified) return true;
        if (!Arrays.equals(fingerprint, model.sha256Prefix16())) return false;
        verified = model;
        return true;
    }

    // The byte-pair merge rank is the ID of the new token. Only Russian
    // letters and the punctuation admitted by NextWordLexicon reach this path.
    private int merge(int a, int b) {
        long key = ((long) a << 32) | ((long) b << 16);
        int pos = -1 - Arrays.binarySearch(merges, key);
        if (pos >= 0 && pos < merges.length && (merges[pos] >>> 16) == (key >>> 16)) {
            return (int) merges[pos] & 65535;
        }
        return Integer.MAX_VALUE;
    }

    int[] encode(List<String> phrase) {
        if (phrase == null || phrase.isEmpty()) return null;
        int[] tokens = new int[NextWordLexicon.CONTEXT * 3 + 4];
        int n = 0;
        for (String token : phrase) {
            boolean space = n > 0 && Character.isLetter(token.charAt(0));
            if (token.equals("-") || token.equals("\u2013") || token.equals("\u2014")) {
                token = "\u2014";
                space = true;
            }
            byte[] bytes = token.getBytes(StandardCharsets.UTF_8);
            if (n + bytes.length + 1 > tokens.length) return null;
            int first = n;
            if (space) tokens[n++] = alphabet[' '];
            for (byte v : bytes) tokens[n++] = alphabet[v & 255];
            while (n > first + 1) {
                int best = Integer.MAX_VALUE, at = -1;
                for (int j = first; j + 1 < n; ++j) {
                    int rank = merge(tokens[j], tokens[j + 1]);
                    if (rank < best) {
                        best = rank;
                        at = j;
                    }
                }
                if (at < 0) break;
                int a = tokens[at], b = tokens[at + 1], end = at;
                for (int j = at; j < n; j++) {
                    if (j + 1 < n && tokens[j] == a && tokens[j + 1] == b) {
                        tokens[end++] = best;
                        ++j;
                    } else tokens[end++] = tokens[j];
                }
                n = end;
            }
        }
        int[] result = new int[Math.min(LIMIT, n)];
        for (int i = 0; i < result.length; ++i) {
            int row = rows[tokens[n - result.length + i]];
            if (row >= VOCAB) return null;
            result[i] = row;
        }
        return result;
    }

    /** One editor. Workers serialize access to the native cache. UI lookups never wait. */
    final class Session {
        private ByteBuffer scratch;
        private int[] previous;
        private volatile Scores result;
        private Refinement refined;

        Scores cached(int[] tokens) {
            Scores current = result;
            return current != null && Arrays.equals(tokens, current.tokens) ? current : null;
        }

        // A tentative key press can warm this range, but never shows a
        // candidate or records a choice. On release the caller revalidates
        // the editor text and the range before using the result.
        void preparePair(TypingModel model, char a, char b) {
            Scores current = result;
            if (current == null || !canScoreWords(model)) return;
            int x = model.code(Character.toLowerCase(a)), y = model.code(Character.toLowerCase(b));
            if (x == 0 || y == 0) return;
            long first = model.narrow(0, model.wordCount(), 0, x);
            long second = model.narrow((int) (first >>> 32), (int) first, 1, y);
            refine(current, model, (int) (second >>> 32), (int) second);
        }

        synchronized Scores evaluate(int[] tokens) {
            if (tokens == null || tokens.length == 0) return null;
            if (Arrays.equals(previous, tokens)) return result;
            if (scratch == null) scratch = ByteBuffer.allocateDirect(scratchBytes());
            int same = 0;
            while (previous != null && same < previous.length && same + 1 < tokens.length
                    && previous[same] == tokens[same]) same++;
            previous = null;
            refined = null;
            // This array belongs to one immutable response. A worker can start
            // a new calculation while a swipe still uses the previous scores.
            float[] logits = new float[pieces == null ? words.length : VOCAB];
            if (!run(weights, scratch, tokens, same, logits)) return null;
            Scores next = select(logits, this, tokens);
            if (next != null) {
                previous = tokens;
                result = next;
            }
            return next;
        }

        // Prefix search only, on a worker. For a third or later letter we can
        // reuse the conditional predictions for the original two-letter range.
        synchronized Refinement refine(Scores source, TypingModel model, int lo, int hi) {
            if (result != source || previous == null || previous.length >= LIMIT || pieces == null || hi - lo < 2)
                return null;
            if (refined != null && refined.start == lo && refined.costs.length == hi - lo) return refined;
            int[] first = new int[4];
            float[] best = new float[first.length];
            float whole = Float.POSITIVE_INFINITY;
            int n = 0;
            for (int i = lo; i < hi; i++) {
                if (model.length(i) <= 2 || model.isBlocked(i)) continue;
                if (pieces.second[i] == 65535) {
                    whole = Math.min(whole, source.wordCost(i));
                    continue;
                }
                int token = pieces.first[i];
                // Prefer a likely group with at least one plausible whole word.
                float cost = source.wordCost(i) - .55f * source.share(i);
                int at = 0;
                while (at < n && first[at] != token) at++;
                if (at < n && best[at] <= cost) continue;
                if (at == n) {
                    if (n < first.length) n++;
                    else {
                        at--;
                        if (cost >= best[at]) continue;
                    }
                }
                while (at > 0 && best[at - 1] > cost) {
                    first[at] = first[at - 1];
                    best[at] = best[at - 1];
                    at--;
                }
                first[at] = token;
                best[at] = cost;
            }
            // Avoid another pass for a very unlikely stem, especially when a
            // complete word already explains this prefix with high confidence.
            float cutoff = Math.min(12f, whole + 4f);
            while (n > 0 && best[n - 1] > cutoff) n--;
            if (n == 0) return null;
            int[] requests = new int[hi - lo];
            for (int i = lo; i < hi; ++i) {
                int j = 0;
                while (j < n && first[j] != pieces.first[i]) ++j;
                requests[i - lo] = j == n ? -1 : (j << 16) | pieces.second[i];
            }
            float[] costs = new float[hi - lo];
            if (!extend(weights, scratch, previous.length, Arrays.copyOf(first, n), pieces.boundaries, requests, costs))
                return null;
            refined = new Refinement(lo, costs);
            return refined;
        }
    }

    static final class Refinement {
        private final int start;
        private final float[] costs;

        Refinement(int start, float[] costs) {
            this.start = start;
            this.costs = costs;
        }

        float second(int id) { return costs[id - start]; }
    }

    static final class Scores {
        final String[] words = new String[SHORTLIST];
        final float[] probabilities = new float[SHORTLIST];
        final int[] swipeIds;
        private final PieceIndex pieces;
        private final float[] logits;
        private final float normalizer;
        private final Session session;
        private final int[] tokens;

        Scores(PieceIndex pieces, float[] logits, Session session, int[] tokens) {
            this.pieces = pieces;
            this.session = session;
            this.tokens = tokens;
            this.logits = pieces == null ? null : logits;
            if (pieces == null) {
                normalizer = 0;
                swipeIds = null;
                return;
            }
            float peak = Float.NEGATIVE_INFINITY;
            for (char id : pieces.used) peak = Math.max(peak, logits[id]);
            double total = 0.;
            for (char id : pieces.used) total += Math.exp(logits[id] - peak);
            normalizer = (float) (peak + Math.log(total));
            // Only descend into groups with enough mass for a complete word.
            // Build this list on the context worker, never on finger release.
            int[] ids = new int[256];
            int count = 0;
            for (char key : pieces.used) {
                if (normalizer - logits[key] > 9.2f) continue;
                for (int id = pieces.heads[key]; id >= 0; id = pieces.siblings[id]) {
                    if (wordCost(id) > 9.2f) continue;
                    if (count == ids.length) ids = Arrays.copyOf(ids, count * 2);
                    ids[count++] = id;
                }
            }
            swipeIds = Arrays.copyOf(ids, count);
        }

        float wordCost(int id) {
            if (pieces == null || id < 0 || id >= pieces.first.length) return Float.POSITIVE_INFINITY;
            return normalizer - logits[pieces.first[id]] + share(id);
        }

        private float share(int id) { return (pieces.share[id] & 255) * .125f; }

        boolean split(int id) { return pieces.second[id] != 65535; }

        Refinement refine(TypingModel model, int lo, int hi) {
            return session.refine(this, model, lo, hi);
        }

        double completionCost(int id, int length, double unigram, double language, double lift, Refinement refined) {
            float second = refined == null ? -1 : refined.second(id);
            double cost = wordCost(id);
            if (second >= 0) cost += second - share(id) + (pieces.remaining[id] & 255) * .125;
            // The complete word has stronger evidence than a shared beginning.
            // The lexical head helps resolve the latter's inflections.
            if (!split(id)) return .86 * cost + .05 * unigram + .08 * language - .17 * lift - .02 * length;
            if (second >= 0) return .85 * cost + .10 * unigram + .09 * language - .25 * lift - 1.15;
            return .68 * cost + .09 * unigram + .17 * language - .51 * lift + .06 * length;
        }

        // The small table can supply an inflected or multi-piece word that
        // has no individual output in the transformer. Give it more weight
        // when there is just one preceding word.
        String[] rank(NextWordLexicon.History h, TypingModel model, WordProfile profile, WordTable[] tables) {
            RussianStyleModel.Prediction personal = null;
            if (profile != null && tables.length != 0 && h.network != null && profile.styleCount() >= RussianStyleModel.MIN_WORDS) {
                String before = h.before != null && model.indexOf(h.before) >= 0 ? h.before : null;
                personal = profile.prediction(model, before, h.last, 0, h.network.prefixQuery(h.tokens), tables[0]);
            }
            String[] saved = personal == null ? null : profile.pairCandidates(h.last, tables);
            String[] candidates = new String[SHORTLIST + 3 + (saved == null ? 0 : saved.length)];
            String[] keys = new String[candidates.length];
            float[] score = new float[candidates.length];
            float[] strongest = new float[candidates.length];
            int n = 0;
            int extra = h.row == null ? 0 : Math.min(3, h.row.length);
            float prior = h.phrase.size() == 1 ? .14f : .022f;
            for (int i = 0; i < SHORTLIST + extra; ++i) {
                int j = i - SHORTLIST;
                String word = j < 0 ? words[i] : h.row[j].toLowerCase(Locale.ROOT);
                if (model.isBlocked(word)) continue;
                float p = j < 0 ? probabilities[i] : prior * (j == 0 ? 1f : j == 1 ? .43f : .22f);
                if (!(p > 0)) continue;
                String key = word.replace('ё', 'е');
                int at = 0;
                while (at < n && !keys[at].equals(key)) at++;
                if (at == n) keys[n++] = key;
                if (p > strongest[at]) {
                    strongest[at] = p;
                    candidates[at] = word;
                }
                score[at] += p;
            }
            int original = n;
            if (personal != null) {
                for (int i = 0; i < original; i++) {
                    if (candidates[i].length() == 1) score[i] *= .80f;
                    else if (candidates[i].length() >= 4) score[i] *= 1.10f;
                    if (candidates[i].equals(h.last)) score[i] *= .35f;
                    personal.consider(-Math.log(score[i]));
                }
                for (String word : saved) {
                    int id = model.indexOf(word);
                    if (id < 0 || model.isBlocked(id)) continue;
                    String key = word.replace('ё', 'е');
                    int at = 0;
                    while (at < n && !keys[at].equals(key)) at++;
                    if (at < n) continue;
                    double cost = wordCost(id);
                    if (!Double.isFinite(cost) || cost > 20) continue;
                    candidates[n] = word;
                    keys[n] = key;
                    score[n++] = (float) Math.exp(-cost);
                }
            }
            String[] result = new String[Math.min(3, n)];
            float[] best = new float[result.length];
            for (int i = 0; i < n; ++i) {
                String word = candidates[i];
                float p = score[i];
                // In close calls, prefer an option that saves several taps.
                if (personal == null) {
                    if (word.length() == 1) p *= .80f;
                    else if (word.length() >= 4) p *= 1.10f;
                    if (word.equals(h.last)) p *= .35f;
                }
                int at = result.length - 1;
                if (personal != null) {
                    if (p * 405f <= best[at]) continue;
                    p *= (float) Math.exp(personal.lift(word, model.indexOf(word), -Math.log(p), i >= original));
                } else if (profile != null && p * 4.5f > best[at]) {
                    int index = model.indexOf(word);
                    double cost = index < 0 ? 16. : model.unigramCost(index);
                    p *= (float) Math.exp(.50 * profile.predictionBoost(word, cost));
                }
                if (p <= best[at]) continue;
                while (at > 0 && p > best[at - 1]) {
                    result[at] = result[at - 1];
                    best[at] = best[at - 1];
                    --at;
                }
                result[at] = word;
                best[at] = p;
            }
            return n == 0 ? null : result;
        }
    }

    private Scores select(float[] logits, Session session, int[] tokens) {
        int[] best = new int[SHORTLIST];
        int n = 0;
        for (int i = 0; i < words.length; i++) {
            if (n == SHORTLIST && logits[i] <= logits[best[n - 1]]) continue;
            int j = Math.min(n, SHORTLIST - 1);
            while (j > 0 && logits[i] > logits[best[j - 1]]) {
                best[j] = best[j - 1];
                --j;
            }
            best[j] = i;
            if (n < SHORTLIST) ++n;
        }
        float peak = logits[best[0]];
        double total = 0.;
        for (int i = 0; i < words.length; ++i) total += Math.exp(logits[i] - peak);
        if (!Double.isFinite(total) || total < 1.) return null;
        Scores scores = new Scores(pieces, logits, session, tokens);
        for (int i = 0; i < SHORTLIST; i++) {
            scores.words[i] = words[best[i]];
            scores.probabilities[i] = (float) (Math.exp(logits[best[i]] - peak) / total);
        }
        return scores;
    }
}
