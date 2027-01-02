package com.dot.gigaime;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.ObjIntConsumer;
import java.util.function.Predicate;

final class SwipeDecoder {
    static final class Point {
        final float x, y;
        final int elapsedMs; // time since finger down, or -1 for untimed paths and key centers
        Point(float x, float y) { this(x, y, -1); }
        Point(float x, float y, int elapsedMs) { this.x = x; this.y = y; this.elapsedMs = elapsedMs; }
        float sq(Point other) { float dx = x - other.x, dy = y - other.y; return dx * dx + dy * dy; }
    }

    static final class Entry {
        final String word;
        final int count;
        Entry(String word, int count) { this.word = word; this.count = count; }
    }

    static final class Result {
        static final Result EMPTY = new Result(new String[0], new String[0], new float[0]);
        final String[] stripWords;
        final String[] runnerUps;
        final float[] runnerUpDeltas;

        Result(String[] stripWords, String[] runnerUps, float[] runnerUpDeltas) {
            this.stripWords = stripWords;
            this.runnerUps = runnerUps;
            this.runnerUpDeltas = runnerUpDeltas;
        }
    }

    private static final int STEPS = 20;
    private static final float MAX_PRIMARY_SCORE = .95f;
    static final float STRIP_MARGIN = .48f;
    private static final float ANCHOR_WEIGHT = .39f;
    private static final float RU_EXTRA_FREQUENCY_WEIGHT = 3f;
    private static final float PERSONAL_WINDOW = .045f;
    private static final float CONTEXT_LM_SCALE = 0.035f;
    private static final double CONTEXT_GAIN_MIN = -1.0;
    private static final double CONTEXT_GAIN_MAX = 6.0;

    private static final class KeyGeometry {
        final int keyCount;
        final boolean russian;
        final float[] keyX, keyY, keyDist;
        final int[] charToKey = new int[1106];

        KeyGeometry(Map<Character, Point> keys) {
            Arrays.fill(charToKey, -1);
            List<Character> chars = new ArrayList<>(keys.keySet());
            Collections.sort(chars);
            keyCount = chars.size();
            keyX = new float[keyCount];
            keyY = new float[keyCount];
            for (int i = 0; i < keyCount; i++) {
                char ch = chars.get(i);
                Point p = keys.get(ch);
                keyX[i] = p.x;
                keyY[i] = p.y;
                if (ch < charToKey.length) charToKey[ch] = i;
            }
            russian = keys.containsKey('е');
            if (russian && charToKey['ё'] < 0) charToKey['ё'] = charToKey['е'];
            keyDist = new float[keyCount * keyCount];
            for (int i = 0; i < keyCount; i++) {
                for (int j = 0; j < keyCount; j++) {
                    float dx = keyX[i] - keyX[j], dy = keyY[i] - keyY[j];
                    keyDist[i * keyCount + j] = (float) Math.sqrt(dx * dx + dy * dy);
                }
            }
        }
    }

    private static final class BucketIndex {
        final KeyGeometry geom;
        final String[] words;
        final float[] freqBonus, pathLen;
        final byte[] pathKeys;
        final int[] pathOffsets, bucketStart;

        private BucketIndex(KeyGeometry geom, String[] words, float[] freqBonus, float[] pathLen,
                            byte[] pathKeys, int[] pathOffsets, int[] bucketStart) {
            this.geom = geom;
            this.words = words;
            this.freqBonus = freqBonus;
            this.pathLen = pathLen;
            this.pathKeys = pathKeys;
            this.pathOffsets = pathOffsets;
            this.bucketStart = bucketStart;
        }

        private static final class Builder {
            final KeyGeometry geom;
            String[] words;
            float[] freqBonus, pathLen;
            int[] pathOffsets, bucketStart;
            byte[] pathKeys;
            int[] tempKeys = new int[64];
            int n, pPos;

            Builder(KeyGeometry geom, int capacity) {
                this.geom = geom;
                int cap = Math.max(16, capacity);
                words = new String[cap];
                freqBonus = new float[cap];
                pathLen = new float[cap];
                pathOffsets = new int[cap + 1];
                pathKeys = new byte[Math.max(64, cap * 8)];
                bucketStart = new int[geom.keyCount * geom.keyCount + 1];
            }

            boolean add(String word, int count) {
                if (geom.keyCount == 0 || word == null) return false;
                int wlen = word.length(), m = 0;
                int[] charToKey = geom.charToKey;
                float[] keyX = geom.keyX, keyY = geom.keyY;
                for (int i = 0; i < wlen; i++) {
                    char c = word.charAt(i);
                    // A Russian hyphen belongs to the spelling, not to the path on the letter keys.
                    if (geom.russian && c == '-' && internalHyphen(word, i, wlen)) continue;
                    int k = c < charToKey.length ? charToKey[c] : -1;
                    if (k < 0) return false;
                    if (m == 0) {
                        tempKeys[m++] = k;
                    } else {
                        int prev = tempKeys[m - 1];
                        float dx = keyX[prev] - keyX[k], dy = keyY[prev] - keyY[k];
                        if (dx * dx + dy * dy > .0001f) {
                            if (m == tempKeys.length) tempKeys = Arrays.copyOf(tempKeys, m * 2);
                            tempKeys[m++] = k;
                        }
                    }
                }
                if (m < 2) return false;
                if (n == words.length) {
                    int nextCap = words.length * 2;
                    words = Arrays.copyOf(words, nextCap);
                    freqBonus = Arrays.copyOf(freqBonus, nextCap);
                    pathLen = Arrays.copyOf(pathLen, nextCap);
                    pathOffsets = Arrays.copyOf(pathOffsets, nextCap + 1);
                }
                if (pPos + m > pathKeys.length) {
                    pathKeys = Arrays.copyOf(pathKeys, Math.max(pathKeys.length * 2, pPos + m));
                }
                int kc = geom.keyCount;
                float[] keyDist = geom.keyDist;
                float len = 0;
                for (int i = 0; i < m; i++) {
                    pathKeys[pPos + i] = (byte) tempKeys[i];
                    if (i > 0) len += keyDist[tempKeys[i - 1] * kc + tempKeys[i]];
                }
                words[n] = word;
                freqBonus[n] = frequencyBonus(count);
                pathLen[n] = len;
                pathOffsets[n] = pPos;
                pPos += m;
                pathOffsets[n + 1] = pPos;
                int bucket = tempKeys[0] * kc + tempKeys[m - 1];
                ++bucketStart[bucket];
                n++;
                return true;
            }

            BucketIndex build() {
                if (n == 0) return null;
                // Store all words with the same initial and final keys next to
                // one another, including their paths. Decoding can then scan
                // contiguous slices without following a chain across the heap.
                for (int i = 1; i < bucketStart.length; ++i) bucketStart[i] += bucketStart[i - 1];
                int[] order = new int[n];
                for (int i = n - 1; i >= 0; --i) {
                    int first = pathKeys[pathOffsets[i]] & 255;
                    int last = pathKeys[pathOffsets[i + 1] - 1] & 255;
                    order[--bucketStart[first * geom.keyCount + last]] = i;
                }
                BucketIndex index = new BucketIndex(geom, new String[n], new float[n], new float[n],
                    new byte[pPos], new int[n + 1], bucketStart);
                int pos = 0;
                for (int i = 0; i < n; ++i) {
                    int source = order[i];
                    index.words[i] = words[source];
                    index.freqBonus[i] = freqBonus[source];
                    index.pathLen[i] = pathLen[source];
                    int from = pathOffsets[source], count = pathOffsets[source + 1] - from;
                    System.arraycopy(pathKeys, from, index.pathKeys, pos, count);
                    pos += count;
                    index.pathOffsets[i + 1] = pos;
                }
                return index;
            }
        }

        static BucketIndex fromEntries(KeyGeometry geom, List<Entry> entries, WordTable.Builder acceptedWeights) {
            Builder b = new Builder(geom, entries.size());
            for (int i = 0, sz = entries.size(); i < sz; i++) {
                Entry e = entries.get(i);
                if (b.add(e.word, e.count) && e.count > 0) acceptedWeights.putMax(e.word, e.count);
            }
            return b.build();
        }

        static BucketIndex fromTable(KeyGeometry geom, WordTable source, WordTable skipIfBetter) {
            return fromTable(geom, source, skipIfBetter, WordTable.EMPTY);
        }

        static BucketIndex fromTable(KeyGeometry geom, WordTable source, WordTable skipIfBetter, WordTable extra) {
            if (source == null || source.isEmpty() || geom.keyCount == 0) return null;
            Builder b = new Builder(geom, source.size() + extra.size());
            String[] keys = source.keys;
            int[] weights = source.weights;
            for (int i = 0; i < keys.length; i++) {
                String w = keys[i];
                if (w == null) continue;
                int weight = weights[i];
                if (skipIfBetter != null && skipIfBetter.weightOf(w) >= weight) continue;
                b.add(w, weight);
            }
            for (int i = 0; i < extra.keys.length; ++i) {
                String word = extra.keys[i];
                if (word != null && !source.contains(word)) b.add(word, extra.weights[i]);
            }
            return b.build();
        }

        void resampleWord(int idx, float[] outShape) {
            int start = pathOffsets[idx], end = pathOffsets[idx + 1], m = end - start;
            float[] keyX = geom.keyX, keyY = geom.keyY, keyDist = geom.keyDist;
            int kc = geom.keyCount;
            int k0 = pathKeys[start] & 0xFF, kLast = pathKeys[end - 1] & 0xFF;
            outShape[0] = keyX[k0];
            outShape[1] = keyY[k0];
            outShape[(STEPS - 1) * 2] = keyX[kLast];
            outShape[(STEPS - 1) * 2 + 1] = keyY[kLast];
            float totalLen = pathLen[idx];
            int seg = 1;
            float prefix = 0;
            int ka = k0, kb = pathKeys[start + 1] & 0xFF;
            float d = keyDist[ka * kc + kb];
            for (int i = 1; i < STEPS - 1; i++) {
                float target = totalLen * i / (STEPS - 1);
                while (seg < m - 1 && (prefix + d < target || d == 0)) {
                    prefix += d;
                    seg++;
                    ka = kb;
                    kb = pathKeys[start + seg] & 0xFF;
                    d = keyDist[ka * kc + kb];
                }
                float f = d == 0 ? 0 : Math.max(0, Math.min(1, (target - prefix) / d));
                outShape[i * 2] = keyX[ka] + (keyX[kb] - keyX[ka]) * f;
                outShape[i * 2 + 1] = keyY[ka] + (keyY[kb] - keyY[ka]) * f;
            }
        }
    }

    private static final class CustomSnapshot {
        final WordTable base, added;
        final BucketIndex baseIndex, addedIndex;
        CustomSnapshot(WordTable base, BucketIndex baseIndex, WordTable added, BucketIndex addedIndex) {
            this.base = base;
            this.baseIndex = baseIndex;
            this.added = added;
            this.addedIndex = addedIndex;
        }
    }

    private final KeyGeometry geom;
    private final BucketIndex baseIndex;
    private final GestureModel gesture;
    private final PrefixBeam search;
    private final GestureModel.Layout layout;
    private final RussianSwipeModel.Layout russianLayout;
    private final WordTable builtInWeights;
    private final Predicate<String> fallbackFilter;
    private volatile CustomSnapshot custom = new CustomSnapshot(WordTable.EMPTY, null, WordTable.EMPTY, null);
    private Set<String> cachedSet;
    private WordTable cachedSetTable = WordTable.EMPTY;

    SwipeDecoder(List<Entry> entries, Map<Character, Point> keys) {
        this.geom = new KeyGeometry(keys);
        this.gesture = null;
        this.search = null;
        this.layout = null;
        this.russianLayout = null;
        this.fallbackFilter = null;
        WordTable.Builder wb = new WordTable.Builder(entries.size());
        this.baseIndex = BucketIndex.fromEntries(geom, entries, wb);
        this.builtInWeights = wb.build();
    }

    SwipeDecoder(WordTable builtIn, Map<Character, Point> keys) {
        this(builtIn, keys, null);
    }

    SwipeDecoder(WordTable builtIn, Map<Character, Point> keys, GestureModel gesture) {
        this(builtIn, keys, gesture, null);
    }

    SwipeDecoder(WordTable builtIn, Map<Character, Point> keys, GestureModel gesture, Predicate<String> fallbackFilter) {
        this.geom = new KeyGeometry(keys);
        this.fallbackFilter = fallbackFilter;
        this.gesture = gesture;
        this.layout = gesture == null ? null : new GestureModel.Layout(geom.keyX, geom.keyY, geom.russian);
        this.russianLayout = gesture != null && gesture.russian != null && geom.russian
            ? RussianSwipeModel.Layout.create(keys) : null;
        this.builtInWeights = builtIn == null ? WordTable.EMPTY : builtIn;
        this.baseIndex = BucketIndex.fromTable(geom, this.builtInWeights, null,
            russianLayout == null ? WordTable.EMPTY : gesture.russian.extra);
        this.search = baseIndex == null || gesture == null ? null
            : new PrefixBeam(geom.keyCount, baseIndex.pathKeys, baseIndex.pathOffsets);
    }

    boolean isPrepared(WordTable customBase, WordTable customAdded) {
        WordTable base = customBase == null ? WordTable.EMPTY : customBase;
        WordTable added = customAdded == null ? WordTable.EMPTY : customAdded;
        CustomSnapshot s = custom;
        return s.base == base && (s.added == added || added.size() <= 64);
    }

    CustomSnapshot prepare(WordTable customBase, WordTable customAdded) {
        WordTable base = customBase == null ? WordTable.EMPTY : customBase;
        WordTable added = customAdded == null ? WordTable.EMPTY : customAdded;
        CustomSnapshot s = custom;
        if (s.base == base && s.added == added) return s;
        synchronized (this) {
            s = custom;
            if (s.base == base && s.added == added) return s;
            BucketIndex bi = s.base == base ? s.baseIndex
                : BucketIndex.fromTable(geom, base, builtInWeights);
            BucketIndex ai = s.added == added ? s.addedIndex
                : BucketIndex.fromTable(geom, added, builtInWeights);
            s = new CustomSnapshot(base, bi, added, ai);
            custom = s;
            return s;
        }
    }

    private synchronized WordTable tableForSet(Set<String> words) {
        if (words == null || words.isEmpty()) return WordTable.EMPTY;
        if (cachedSet != words) {
            cachedSetTable = WordTable.ofStrings(words);
            cachedSet = words;
        }
        return cachedSetTable;
    }

    static List<Entry> read(Reader source, boolean russian, int limit) throws IOException {
        List<Entry> entries = new ArrayList<>();
        readInto(source, russian, limit, false, (word, count) -> entries.add(new Entry(word, count)));
        return entries;
    }

    static List<Entry> merged(Reader conversations, Reader general, boolean russian) throws IOException {
        return merged(conversations, general, null, russian);
    }

    static List<Entry> merged(Reader conversations, Reader general, Reader modern, boolean russian) throws IOException {
        Map<String, Entry> result = new LinkedHashMap<>();
        mergeInto(conversations, general, modern, russian, (word, count) -> {
            Entry prev = result.get(word);
            if (prev == null || count > prev.count) result.put(word, new Entry(word, count));
        });
        return new ArrayList<>(result.values());
    }

    static WordTable mergedTable(Reader conversations, Reader general, boolean russian) throws IOException {
        return mergedTable(conversations, general, null, russian);
    }

    static WordTable mergedTable(Reader conversations, Reader general, Reader modern, boolean russian) throws IOException {
        WordTable.Builder out = new WordTable.Builder(131072);
        mergeInto(conversations, general, modern, russian, out::putMax);
        return out.build();
    }

    // The local typing dictionary also contains inflections and longer
    // technical terms absent from the swipe sources. Only admit full words.
    // Preserve all existing weights and leave short, ambiguous forms alone.
    static WordTable withTypingVocabulary(WordTable original, TypingModel model) {
        if (model == null || original.isEmpty()) return original;
        WordTable.Builder words = new WordTable.Builder(original.size() + model.wordCount() / 4);
        words.putAll(original);
        boolean ru = model.isRussian();
        for (int id = 0; id < model.wordCount() && words.size() < WordLexicon.CAP; id++) {
            if (model.length(id) < 6) continue;
            String word = model.text(id);
            // Both settings share the swipe index. Filter switchable entries at ranking time.
            if (model.isBlocked(id) && model.neverSuggest().isBlocked(word, false)) continue;
            if (original.contains(word) || WordLexicon.normalize(word, ru) == null) continue;
            int weight = (int) Math.round(Math.exp(Math.min(7, 16 - model.unigramCost(id))));
            words.putMax(word, Math.max(1, weight));
        }
        return words.build();
    }

    private static void mergeInto(Reader conversations, Reader general, Reader modern,
                                  boolean russian, ObjIntConsumer<String> out) throws IOException {
        // Keep the existing 32k plain words. Some compounds (e.g. зачем-то) occur later in ru.txt.
        readInto(conversations, russian, 32000, russian, out);
        readInto(general, russian, WordLexicon.CAP, false, out);
        if (modern != null) readInto(modern, russian, WordLexicon.CAP, false, out);
    }

    private static boolean internalHyphen(String word, int i, int length) {
        return i > 0 && i + 1 < length && word.charAt(i - 1) != '-';
    }

    private static boolean subtitleArtifact(String word) {
        // Stutters and stretched vowels such as ч-что and да-а have the same path as ordinary words.
        if (word.charAt(word.length() - 2) == '-'
                || (word.charAt(1) == '-' && word.charAt(0) == word.charAt(2))) return true;
        switch (word) {
            case "как-будто": case "потому-что": case "что-ли": case "что-бы": case "как-бы":
            case "конце-концов": case "всего-лишь": case "по-крайней": case "все-равно":
            case "друг-друга": case "только-что": case "по-поводу": case "по-правде":
            case "вобще-то": case "ообще-то": case "кое-то": case "то-нибудь":
                return true;
            default:
                return false;
        }
    }

    private static void readInto(Reader source, boolean russian, int limit, boolean extraCompounds,
                                 ObjIntConsumer<String> out) throws IOException {
        int accepted = 0;
        try (BufferedReader br = new BufferedReader(source, 32768)) {
            String line;
            while ((accepted < limit || extraCompounds) && (line = br.readLine()) != null) {
                if (accepted >= limit && line.indexOf('-') < 0) continue;
                int split = line.lastIndexOf(' ');
                if (split < 2 || split > WordLexicon.MAX) continue;
                boolean upper = false, valid = true, compound = false;
                for (int i = 0; i < split; i++) {
                    char c = line.charAt(i);
                    if (russian ? ((c >= 'а' && c <= 'я') || c == 'ё') : (c >= 'a' && c <= 'z')) continue;
                    if (russian ? ((c >= 'А' && c <= 'Я') || c == 'Ё') : (c >= 'A' && c <= 'Z')) { upper = true; continue; }
                    if (russian && c == '-' && internalHyphen(line, i, split)) { compound = true; continue; }
                    valid = false; break;
                }
                if (!valid) continue;
                int count = parsePositiveInt(line, split + 1);
                if (count <= 0) continue;
                String word = line.substring(0, split);
                if (upper) word = word.toLowerCase(Locale.ROOT);
                if (compound && extraCompounds && subtitleArtifact(word)) continue;
                out.accept(word, count);
                if (!compound || !extraCompounds) accepted++;
            }
        }
    }

    private static int parsePositiveInt(String line, int start) {
        int end = line.length();
        while (start < end && line.charAt(start) <= ' ') start++;
        while (end > start && line.charAt(end - 1) <= ' ') end--;
        if (start >= end) return -1;
        long value = 0;
        for (int i = start; i < end; i++) {
            char c = line.charAt(i);
            if (c < '0' || c > '9') return -1;
            value = value * 10 + (c - '0');
            if (value > Integer.MAX_VALUE) return Integer.MAX_VALUE;
        }
        return (int) value;
    }

    private static final class Match {
        final BucketIndex index;
        final int idx;
        final float approximate, anchor, lengthPenalty, frequency, straight;
        // Filtered entries stay out of both the ranked list and the strip.
        float score = Float.POSITIVE_INFINITY;
        float contextAdj, geometry, spellingAdjustment;
        boolean additional;
        Match(BucketIndex index, int idx, float approximate, float anchor, float lengthPenalty, float frequency, float straight) {
            this.straight = straight;
            this.index = index;
            this.idx = idx;
            this.approximate = approximate;
            this.anchor = anchor;
            this.lengthPenalty = lengthPenalty;
            this.frequency = frequency;
        }

        String word() { return index.words[idx]; }

        boolean samePath(Match other) {
            int from = index.pathOffsets[idx], to = index.pathOffsets[idx + 1];
            int start = other.index.pathOffsets[other.idx];
            if (to - from != other.index.pathOffsets[other.idx + 1] - start) return false;
            while (from < to) if (index.pathKeys[from++] != other.index.pathKeys[start++]) return false;
            return true;
        }

        float endDistance(Point last) {
            int key = index.pathKeys[index.pathOffsets[idx + 1] - 1] & 255;
            float dx = index.geom.keyX[key] - last.x, dy = index.geom.keyY[key] - last.y;
            return dx * dx + dy * dy;
        }
    }

    String decode(List<Point> trace) {
        String[] ranked = rank(trace);
        return ranked.length == 0 ? null : ranked[0];
    }

    String[] rank(List<Point> trace) {
        return rank(trace, WordTable.EMPTY, WordTable.EMPTY);
    }

    String[] rank(List<Point> trace, Set<String> wordsInDictionary) {
        if (wordsInDictionary == null || wordsInDictionary.isEmpty()) {
            return rank(trace, WordTable.EMPTY, WordTable.EMPTY);
        }
        return rank(trace, WordTable.EMPTY, tableForSet(wordsInDictionary));
    }

    String[] rank(List<Point> trace, WordTable customBase, WordTable customAdded) {
        return rankWithContext(trace, customBase, customAdded, null, null, -1, -1).stripWords;
    }

    Result rankWithContext(List<Point> trace, WordTable customBase, WordTable customAdded,
                           TypingModel model, TrigramModel trigrams, int prev2Idx, int prev1Idx) {
        return rankWithContext(trace, customBase, customAdded, model, trigrams, prev2Idx, prev1Idx, null);
    }

    Result rankWithContext(List<Point> trace, WordTable customBase, WordTable customAdded,
                           TypingModel model, TrigramModel trigrams, int prev2Idx, int prev1Idx,
                           WordProfile profile) {
        return rankWithContext(trace, customBase, customAdded, model, trigrams, prev2Idx, prev1Idx, profile, null);
    }

    Result rankWithContext(List<Point> trace, WordTable customBase, WordTable customAdded,
                           TypingModel model, TrigramModel trigrams, int prev2Idx, int prev1Idx,
                           WordProfile profile, ContextModel.Query query) {
        if (trace.size() < 2 || geom.keyCount == 0) return Result.EMPTY;
        float tracedLength = length(trace);
        if (!Float.isFinite(tracedLength) || tracedLength < .52f) return Result.EMPTY;
        GestureModel.Evidence classic = gesture == null ? null : gesture.evaluate(layout, trace);
        GestureModel.Evidence russian = null;
        float[] encoded = null;
        int corners = classic == null ? 0 : cornerStrength(trace);
        if (classic != null && corners < 2 && russianLayout != null && model != null && model.isRussian()) {
            encoded = gesture.russian.evaluate(russianLayout, trace);
            russian = RussianSwipeModel.emissions(encoded, geom.charToKey, classic);
        }
        GestureModel.Evidence evidence = russian == null ? classic : russian;
        // When a corner is crossed between sparse samples, a hard key-visit mask
        // can lose the correct word. Keep the geometric search in that case.
        boolean sharp = russian == null && corners != 0;
        GestureModel.Evidence filter = sharp ? null : evidence;
        Point[] observed = resample(trace, tracedLength);
        Point first = observed[0], last = observed[STEPS - 1];
        int kc = geom.keyCount;
        float[] startSq = new float[kc], endSq = new float[kc];
        int[] validStarts = new int[kc], validEnds = new int[kc];
        int ns = 0, ne = 0;
        for (int k = 0; k < kc; k++) {
            float dx0 = geom.keyX[k] - first.x, dy0 = geom.keyY[k] - first.y;
            float a = dx0 * dx0 + dy0 * dy0;
            startSq[k] = a;
            if (a <= 2.12f) validStarts[ns++] = k;
            float dx1 = geom.keyX[k] - last.x, dy1 = geom.keyY[k] - last.y;
            float b = dx1 * dx1 + dy1 * dy1;
            if (filter != null) b = liftCost(k, trace, b);
            endSq[k] = b;
            if (b <= 2.12f) validEnds[ne++] = k;
        }
        if (ns == 0 || ne == 0) return Result.EMPTY;
        // On a smooth stroke the independent prefix beam supplies candidates
        // beyond this small geometric shortlist, including overshot endings.
        final int shortlistSize = evidence == null ? 32 : filter == null || search == null ? 48 : 20;
        PriorityQueue<Match> shortlist = new PriorityQueue<>(shortlistSize,
            Comparator.comparingDouble((Match a) -> a.approximate).reversed());
        float[] shape = new float[STEPS * 2];
        CustomSnapshot snap = prepare(customBase, customAdded);
        scanIndex(baseIndex, observed, tracedLength, startSq, endSq, validStarts, ns, validEnds, ne,
            shortlist, shortlistSize, shape, filter);
        scanIndex(snap.baseIndex, observed, tracedLength, startSq, endSq, validStarts, ns, validEnds, ne,
            shortlist, shortlistSize, shape, filter);
        scanIndex(snap.addedIndex, observed, tracedLength, startSq, endSq, validStarts, ns, validEnds, ne,
            shortlist, shortlistSize, shape, filter);

        if (filter != null && search != null) {
            // Long Russian words can lose the correct ending after just one
            // uncertain turn. Widen only the search for these longer strokes.
            int width = !geom.russian || tracedLength < 8 ? 64 : tracedLength < 16 ? 128 : 256;
            if (russian != null) {
                addNeuralPaths(shortlist, search.search(classic, 64), observed, shape, tracedLength, startSq, endSq);
            }
            addNeuralPaths(shortlist, search.search(filter, width), observed, shape, tracedLength, startSq, endSq);
            if (geom.russian && model != null && model.isRussian()) {
                int[] extra = query != null && query.russian != null ? query.russian.swipeIds
                    : prev1Idx < 0 && russian == null ? model.commonSwipeIds : null;
                if (extra != null) addLanguagePaths(shortlist, extra, model, observed, shape, tracedLength, startSq, endSq);
            }
        }
        final int maxSlots = 7; // top 1..3 for strip + up to 6 runner-ups for retroactive repair
        Match[] ranked = new Match[maxSlots];
        int count = 0;
        // Locally align timing/curve shortcuts only for shortlisted candidates, not the whole lexicon.
        float[] prev = new float[STEPS + 1], next = new float[STEPS + 1];
        float bestPath = Float.POSITIVE_INFINITY;
        for (Match m : shortlist) {
            m.index.resampleWord(m.idx, shape);
            float warped = warp(observed, shape, prev, next);
            m.geometry = filter == null
                ? m.anchor + m.lengthPenalty + .36f * m.straight + .64f * warped
                : m.anchor + .30f * m.lengthPenalty + .15f * m.straight + .85f * warped;
            if (geom.russian && m.index == baseIndex) m.geometry += repeatJoinCost(m.word(), trace);
            bestPath = Math.min(bestPath, m.geometry);
        }
        // A crisp path through the key centers is stronger evidence than language priors.
        // Fade in the learned score only as the stroke becomes ambiguous.
        float blend = evidence == null ? 0f : Math.min(1f, Math.max(0f, (bestPath - .018f) / .055f));
        for (Match m : shortlist) {
            String word = m.word();
            boolean isCustom = m.index != baseIndex;
            if (model != null ? model.isBlocked(word) : fallbackFilter != null && fallbackFilter.test(word)) continue;
            if (!isCustom && model != null && geom.russian && unsupportedYoVariant(word, model, snap)) continue;
            int wIdx = model != null && (prev1Idx >= 0 || blend > 0) ? model.indexOf(word) : -1;
            double uni = wIdx >= 0 ? model.unigramCost(wIdx) : isCustom ? 10 : 16;
            if (wIdx >= 0 && prev1Idx >= 0) {
                double lm = model.languageCost(prev2Idx, prev1Idx, wIdx, trigrams);
                double gain = Math.max(CONTEXT_GAIN_MIN, Math.min(CONTEXT_GAIN_MAX, uni - lm));
                m.contextAdj = -(float) (CONTEXT_LM_SCALE * gain);
            }
            float total = m.geometry - m.frequency;
            if (blend > 0) {
                float learned = russian == null
                    ? gestureCost(m, evidence, model != null, (float) uni, sharp, wIdx < 0 && !isCustom)
                    : russianCost(m, classic, russian, (float) uni, isCustom);
                float trust = sharp ? (geom.russian ? .65f : .82f) : 1f;
                total += trust * blend * (learned - total);
                if (geom.russian && russian == null && !sharp && !isCustom)
                    total -= blend * gesture.russianBonus(model, wIdx);
                if (query != null && wIdx >= 0) {
                    // Both language estimates use the last words. Interpolate
                    // instead of counting the same collocation twice.
                    float lift = Math.max(-2f, Math.min(5f, query.lift(wIdx)));
                    float weight = blend * (sharp ? .45f : 1f);
                    float combined = geom.russian ? .55f * m.contextAdj - .028f * lift
                                                   : .45f * m.contextAdj - .022f * lift;
                    m.contextAdj += weight * (combined - m.contextAdj);
                    if (geom.russian && query.russian != null) {
                        // Compare against the word's usual popularity. Context
                        // may break a tie, but cannot outweigh an exact trace.
                        // Keep a context-free share for topic changes and for a
                        // preceding word that may itself have been misrecognized.
                        double liftRatio = Math.exp(Math.min(8., uni - query.russian.wordCost(wIdx)));
                        float gain = (float) Math.log(.65 + .35 * liftRatio);
                        m.contextAdj -= weight * (.70f * m.contextAdj + .034f * gain);
                    }
                }
                if (m.additional && (query == null || query.russian == null)) total += .015f;
            }
            total += m.contextAdj;
            m.score = total;
            int duplicate = 0;
            while (duplicate < count && !word.equals(ranked[duplicate].word())) duplicate++;
            if (duplicate < count && total >= ranked[duplicate].score) continue;
            int slot = 0;
            while (slot < count && total >= ranked[slot].score) slot++;
            if (slot == maxSlots) continue;
            // Shift only as far as the replaced duplicate, or drop the last candidate when full.
            int lastSlot = Math.min(duplicate, maxSlots - 1);
            System.arraycopy(ranked, slot, ranked, slot + 1, lastSlot - slot);
            ranked[slot] = m;
            if (duplicate == count && count < maxSlots) count++;
        }
        if (count == 0 || ranked[0].score >= MAX_PRIMARY_SCORE) return Result.EMPTY;
        if (russian != null && blend > 0 && count > 1)
            compareSpellings(ranked, count, encoded, blend);
        int stripCount = 1;
        float stripLimit = Math.max(MAX_PRIMARY_SCORE, ranked[0].score + STRIP_MARGIN);
        while (stripCount < 3 && stripCount < count && ranked[stripCount].score <= stripLimit) stripCount++;

        int runnerCap = 0;
        float runnerLimit = Math.max(1.15f, ranked[0].score + .60f);
        for (int i = 1; i < count && ranked[i].score <= runnerLimit; i++) runnerCap++;
        if (stripCount > 1) {
            String previous = null;
            if (profile != null && model != null && prev1Idx >= 0) {
                previous = model.text(prev1Idx);
                if (prev2Idx >= 0) previous = model.text(prev2Idx) + " " + previous;
            }
            RussianStyleModel.Prediction personal = null;
            if (russian != null && blend > .10f && profile != null && profile.styleCount() >= RussianStyleModel.MIN_WORDS
                    && ranked[1].score - ranked[0].score <= .10f) {
                personal = profile.prediction(model, prev2Idx < 0 ? null : model.text(prev2Idx),
                    prev1Idx < 0 ? null : model.text(prev1Idx), -1, query, builtInWeights);
            }
            promotePrimary(ranked, stripCount, snap, profile, previous, 1f - blend, personal,
                russian != null && blend >= .5f);
        }
        String[] stripWords = new String[stripCount];
        for (int i = 0; i < stripCount; i++) stripWords[i] = ranked[i].word();
        if (stripCount == 3 && ranked[0].samePath(ranked[1]) && ranked[0].samePath(ranked[2])) {
            offerDistinctEnding(stripWords, ranked[0], shortlist, stripLimit, last);
        }
        String[] runnerUps = new String[runnerCap];
        float[] runnerDeltas = new float[runnerCap];
        for (int i = 0; i < runnerCap; i++) {
            runnerUps[i] = ranked[i + 1].word();
            runnerDeltas[i] = Math.max(0f, ranked[i + 1].score - ranked[0].score);
        }
        return new Result(stripWords, runnerUps, runnerDeltas);
    }

    // Repeated letters and е/ё can fill all slots with one physical path.
    // If the user lifted closer to another ending, expose it without changing
    // the primary or the scores kept for retroactive repair.
    private static void offerDistinctEnding(String[] strip, Match primary, Iterable<Match> pool,
                                            float limit, Point last) {
        float primaryDistance = primary.endDistance(last);
        Match choice = null;
        float best = Float.POSITIVE_INFINITY;
        // The seven repair candidates may themselves be dominated by one
        // physical path. All words in this pool have already been scored.
        for (Match candidate : pool) {
            if (!(candidate.score <= limit)) continue;
            float distance = candidate.endDistance(last);
            if (distance >= primaryDistance) continue;
            float cost = candidate.geometry + ANCHOR_WEIGHT * distance;
            if (cost < best || (cost == best && choice != null && candidate.score < choice.score)) {
                choice = candidate;
                best = cost;
            }
        }
        if (choice != null) {
            strip[2] = strip[1];
            strip[1] = choice.word();
        }
    }

    // A single abrupt sample often just means a missed point. Multiple
    // abrupt turns or one strong reversal favor the geometric path instead.
    private static int cornerStrength(List<Point> trace) {
        Point last = trace.get(0);
        float dx = 0, dy = 0, previous = 0;
        int corners = 0;
        for (int i = 1; i < trace.size(); i++) {
            Point p = trace.get(i);
            float x = p.x - last.x, y = p.y - last.y;
            float length = (float) Math.sqrt(x * x + y * y);
            if (length < .01f) continue;
            // min(segment lengths) * (1 - cos(turn)), measured in keyboard units.
            float turn = Math.min(previous, length) - (dx * x + dy * y) / Math.max(previous, length);
            if (turn > .32f || (turn > .20f && ++corners == 2)) return 2;
            previous = length;
            dx = x;
            dy = y;
            last = p;
        }
        return corners;
    }

    // A flick can cross the intended key just before lift-off. Only consider the
    // tail and charge for the remaining travel, so an earlier pass cannot win for free.
    private float liftCost(int key, List<Point> trace, float endDistance) {
        float travel = 0;
        for (int i = trace.size() - 2; i >= 0; i--) {
            Point p = trace.get(i);
            travel += (float) Math.sqrt(p.sq(trace.get(i + 1)));
            if (travel > 2.4f) break;
            float dx = geom.keyX[key] - p.x, dy = geom.keyY[key] - p.y;
            endDistance = Math.min(endDistance, dx * dx + dy * dy + .10f * travel * travel + .02f);
        }
        return endDistance;
    }

    // Both networks score the same sequence of physical keys. The first
    // models positional error, the second recognizes ordered Russian letters.
    // Log compression keeps one missed key from eliminating an entire word.
    private float russianCost(Match match, GestureModel.Evidence classic, GestureModel.Evidence russian,
                              float unigram, boolean customWord) {
        int start = match.index.pathOffsets[match.idx], end = match.index.pathOffsets[match.idx + 1];
        int keys = end - start;
        float ellipse = classic.cost(match.index.pathKeys, start, end);
        float sequence = russian.cost(match.index.pathKeys, start, end);
        float support = customWord ? 5.f : gesture.russian.logFrequency(match.word());
        double spatial = 5 * Math.log1p(ellipse / 5.);
        double letters = 5 * Math.log1p(sequence / 5.);
        double shape = Math.log1p(2 * match.geometry);
        int repeat = match.word().length() - keys;
        double frequency = match.frequency / .011f;
        double cost = .61 * spatial + .74 * letters + 1.50 * shape - 1.34 * keys
            + .45 * repeat - .54 * support - .10 * frequency;
        // The second pass has already learned a word prior. Reduce the
        // overlapping letter and frequency terms if that pass runs.
        double compare = .59 * spatial + .265 * sequence - .17 * letters + shape - 1.29 * keys
            + .74 * repeat - .42 * support - .08 * frequency - .05 * unigram;
        match.spellingAdjustment = (float) (compare - cost);
        return .25f + .035f * (float) cost;
    }

    private void compareSpellings(Match[] ranked, int count, float[] encoded, float blend) {
        if (ranked[1].score - ranked[0].score > .20f) return;
        int n = 0;
        while (n < Math.min(count, 5) && ranked[n].score - ranked[0].score <= .29f) {
            if (ranked[n].index != baseIndex) return;
            ++n;
        }
        String[] choices = new String[n];
        for (int i = 0; i < n; ++i) choices[i] = ranked[i].word();
        float[] costs = gesture.russian.spellingCosts(encoded, choices);
        if (costs == null) return;
        float first = ranked[0].score;
        for (int i = 0; i < n; ++i) {
            Match m = ranked[i];
            double spelling = 2.55 * Math.log1p(costs[i] / 5.) + .02 * costs[i];
            float delta = .035f * blend * (float) (m.spellingAdjustment + spelling);
            m.score += Math.max(-.18f, Math.min(.18f, delta));
        }
        // The spelling pass changes ordering, not the acceptance threshold.
        float offset = ranked[0].score - first;
        for (int i = 0; i < n; ++i) ranked[i].score -= offset;
        for (int i = 1; i < count; ++i) {
            Match m = ranked[i];
            int pos = i;
            while (pos > 0 && m.score < ranked[pos - 1].score) {
                ranked[pos] = ranked[pos - 1];
                --pos;
            }
            ranked[pos] = m;
        }
    }

    private float gestureCost(Match match, GestureModel.Evidence evidence, boolean hasModel, float unigram,
                              boolean sharp, boolean missing) {
        int start = match.index.pathOffsets[match.idx], end = match.index.pathOffsets[match.idx + 1];
        float keys = end - start;
        float ctc = evidence.cost(match.index.pathKeys, start, end);
        float frequency = match.frequency / .011f;
        // A sparse sample can straddle a corner. Preserve the linear geometry
        // score for these paths and when the language model is unavailable.
        if (sharp || !hasModel) {
            float cost = ctc - 3f * keys + (geom.russian ? 16f : 6f) * match.geometry;
            if (!hasModel) cost += 10f - 1.35f * frequency;
            else if (geom.russian) cost += .7f * unigram - 1.2f * frequency;
            else cost += 1.1f * unigram - .35f * frequency;
            return .20f + .026f * cost;
        }

        // Calibrated on separate development strokes. Compress the tail of
        // each cost and account for the per-key cost of longer CTC paths.
        float motion = 8f * (float) Math.log1p(ctc / 8f);
        float path = (float) Math.log1p(2f * match.geometry);
        float length = (float) Math.log(keys);
        // A conversational frequency and a corpus unigram describe
        // different usage. Their contribution changes for rare words.
        float common = Math.max(0, frequency - 7);
        float rare = Math.max(0, unigram - 12);
        float cost = geom.russian
            ? 1.20f * motion + 2.13f * path - 1.11f * keys - 1.15f * length
                - .27f * frequency - .34f * common + .12f * unigram + .14f * rare
            : 1.10f * motion + 2.82f * path - 1.39f * keys - 1.41f * length
                - .27f * Math.min(frequency, 7) + .82f * unigram - .28f * rare;
        // An explicitly saved spelling is legitimate even without a corpus id.
        if (missing) cost += geom.russian ? .40f : .32f;
        return .20f + .035f * cost;
    }

    // Extra path length from jitter on "что" can resemble "что-то". For a repeated ending,
    // check that the trace visited the keys on either side of the hyphen in order (о then т).
    private float repeatJoinCost(String word, List<Point> trace) {
        int join = word.lastIndexOf('-');
        if (join < 0) return 0;
        int tail = word.length() - join - 1;
        if (tail > join || !word.regionMatches(join - tail, word, join + 1, tail)) return 0;
        int left = geom.charToKey[word.charAt(join - 1)];
        int right = geom.charToKey[word.charAt(join + 1)];
        float nearestLeft = Float.POSITIVE_INFINITY, best = Float.POSITIVE_INFINITY;
        for (Point p : trace) {
            float dx = p.x - geom.keyX[right], dy = p.y - geom.keyY[right];
            best = Math.min(best, nearestLeft + dx * dx + dy * dy);
            dx = p.x - geom.keyX[left];
            dy = p.y - geom.keyY[left];
            nearestLeft = Math.min(nearestLeft, dx * dx + dy * dy);
        }
        return ANCHOR_WEIGHT * best;
    }

    private static float frequencyBonus(int count) {
        return Math.min(.20f, .011f * (float) Math.log1p(count));
    }

    // The broad swipe dictionary includes misspellings such as "привёт".
    // Never let one inherit the new prior for the much more common spelling
    // on the same keys. Keep real homographs and explicit dictionary entries.
    private boolean unsupportedYoVariant(String word, TypingModel model, CustomSnapshot custom) {
        if (geom.charToKey['ё'] != geom.charToKey['е'] || word.indexOf('ё') < 0
                || custom.base.contains(word) || custom.added.contains(word)) return false;
        String plain = word.replace('ё', 'е');
        int count = builtInWeights.weightOf(word);
        if (count < 1 || builtInWeights.weightOf(plain) <= 10_000L * count
                || model.indexOf(word) >= 0 || model.indexOf(plain) < 0) return false;
        return model.unambiguousYo() == null || !word.equals(model.unambiguousYo().restore(plain));
    }

    private void promotePrimary(Match[] ranked, int stripCount, CustomSnapshot custom, WordProfile profile,
                                String previous, float legacyWeight, RussianStyleModel.Prediction personal,
                                boolean russianMotion) {
        // The extra Russian frequency credit applies only to built-ins. An exact path or
        // strong context caps the credit, even when the alternative is far more common.
        float maxCredit = geom.russian ? legacyWeight * Math.max(0f, ranked[0].score + ranked[0].frequency) : 0f;
        for (int i = 0; i < stripCount && maxCredit > 0; i++) {
            String word = ranked[i].word();
            if (custom.base.contains(word) || custom.added.contains(word)) maxCredit = 0;
        }
        int winner = 0;
        float best = ranked[0].score;
        for (int i = 1; i < stripCount && ranked[i].score < MAX_PRIMARY_SCORE; i++) {
            float score = primaryCost(ranked[i], ranked[0], maxCredit);
            if (score < best) {
                best = score;
                winner = i;
            }
        }
        if (profile != null) {
            Match leader = ranked[winner];
            // Only already accepted near ties can move. Keep the primary and
            // both alternatives still available to the user and to undo.
            if (personal != null) personal.consider(3.);
            double reference = Double.NaN;
            float affinity = personal == null ? 0 : profile.affinity(leader.word());
            for (int i = 0; i < stripCount && ranked[i].score < MAX_PRIMARY_SCORE; i++) {
                Match candidate = ranked[i];
                if (candidate == leader || candidate.contextAdj - leader.contextAdj > PERSONAL_WINDOW) continue;
                float margin = Math.abs(candidate.score - leader.score);
                float geometry = candidate.geometry - leader.geometry;
                boolean close = margin <= PERSONAL_WINDOW && geometry <= PERSONAL_WINDOW;
                float credit = close ? profile.swipeBonus(leader.word(), candidate.word(), previous) : 0;
                if (personal != null && margin <= .10f && geometry <= 1f
                        && leader.index == baseIndex && candidate.index == baseIndex) {
                    float other = profile.affinity(candidate.word());
                    if (affinity > 0 || other > 0) {
                        if (Double.isNaN(reference)) reference = styleLift(personal, leader, 0);
                        double learned = styleLift(personal, candidate, margin) - reference;
                        double delta = .10 * (other - affinity) + .010 * learned;
                        float scale = (1 - legacyWeight) * (previous == null ? 1f : .83f);
                        float choice = profile.swipeBonus(leader.word(), candidate.word(), previous)
                            - .022f * (other - affinity);
                        credit = scale * (float) Math.max(-.10, Math.min(.10, delta + choice));
                    }
                }
                if (russianMotion && margin < .14f && leader.index == baseIndex && candidate.index == baseIndex) {
                    float picked = profile.explicitPreference(leader.word(), candidate.word());
                    if (picked > 0) {
                        // A correction against a large population prior is stronger
                        // evidence than choosing an already common spelling. Do not
                        // generalize that correction to a clearly different gesture.
                        float population = gesture.russian.logFrequency(leader.word())
                            - gesture.russian.logFrequency(candidate.word());
                        float benefit = .012f + .026f * Math.max(-.5f, Math.min(4f, population))
                            - .065f * Math.max(-.18f, Math.min(.18f, geometry));
                        credit = geometry > .45f ? 0f : Math.max(0, Math.min(.14f,
                            benefit * Math.min(1.25f, 2.25f * picked)));
                    } else if (picked < 0) {
                        credit = Math.min(credit, 0);
                    }
                }
                float score = primaryCost(candidate, ranked[0], maxCredit) - credit;
                if (score < best) {
                    best = score;
                    winner = i;
                }
            }
        }
        if (winner == 0) return;
        // Preserve the original scores and the order of the remaining retroactive candidates.
        Match primary = ranked[winner];
        System.arraycopy(ranked, 0, ranked, 1, winner);
        ranked[0] = primary;
    }

    // The Russian path cost is expressed in .035 units per natural-log
    // probability. The neural head sees the relative evidence for each rival.
    private static double styleLift(RussianStyleModel.Prediction personal, Match match, float margin) {
        String word = match.word();
        return personal.lift(word, personal.model.indexOf(word), 3 + margin / .035, false);
    }

    private static float primaryCost(Match candidate, Match first, float maxCredit) {
        float extra = RU_EXTRA_FREQUENCY_WEIGHT * Math.max(0f, candidate.frequency - first.frequency);
        return candidate.score - Math.min(maxCredit, extra);
    }

    private static float straightCost(BucketIndex index, int idx, float[] shape, Point[] observed) {
        index.resampleWord(idx, shape);
        float sum = 0;
        for (int i = 1; i < STEPS - 1; i++) {
            float dx = shape[i * 2] - observed[i].x, dy = shape[i * 2 + 1] - observed[i].y;
            sum += dx * dx + dy * dy;
        }
        return sum / (STEPS - 2);
    }

    private void addNeuralPaths(PriorityQueue<Match> pool, int[] ids, Point[] observed, float[] shape,
                                float length, float[] startSq, float[] endSq) {
        // PrefixBeam can reach a word even when a corner never entered the
        // key's hard radius. Preserve the geometry of already admitted words.
        nextWord: for (int idx : ids) {
            for (Match m : pool) if (m.index == baseIndex && m.idx == idx) continue nextWord;
            int first = baseIndex.pathKeys[baseIndex.pathOffsets[idx]] & 255;
            int last = baseIndex.pathKeys[baseIndex.pathOffsets[idx + 1] - 1] & 255;
            if (startSq[first] > (russianLayout == null ? 2.8f : 5f)) continue;
            float anchor = ANCHOR_WEIGHT * (startSq[first] + .6f * Math.min(1.6f, endSq[last]));
            float ideal = baseIndex.pathLen[idx];
            float ratio = Math.abs(length - ideal) / Math.max(1f, ideal);
            float straight = straightCost(baseIndex, idx, shape, observed);
            pool.add(new Match(baseIndex, idx, anchor + straight, anchor, .35f * ratio * ratio,
                baseIndex.freqBonus[idx], straight));
        }
    }

    // Let likely words missed by the geometry/CTC beams compete. They still
    // must exist in the swipe lexicon, start and end near the trace, and pass
    // the same full alignment, language and rejection checks as other paths.
    private void addLanguagePaths(PriorityQueue<Match> pool, int[] ids, TypingModel model,
                                  Point[] observed, float[] shape, float length, float[] startSq, float[] endSq) {
        for (int id : ids) {
            int n = model.length(id);
            if (n < 2 || model.isBlocked(id)) continue;
            char a = model.letterAt(id, 0), b = model.letterAt(id, n - 1);
            if (a >= geom.charToKey.length || b >= geom.charToKey.length) continue;
            int first = geom.charToKey[a], last = geom.charToKey[b];
            if (first < 0 || last < 0 || startSq[first] > 4.5f || endSq[last] > 5f) continue;
            int idx = search.exact(model.text(id), geom.charToKey, baseIndex.words);
            if (idx < 0) continue;
            float ideal = baseIndex.pathLen[idx];
            if (ideal > 2.7f * length + 1 || length > 2.7f * ideal + 1) continue;
            boolean present = false;
            for (Match m : pool) {
                if (m.index == baseIndex && m.idx == idx) { present = true; break; }
            }
            if (present) continue;
            float anchor = ANCHOR_WEIGHT * (startSq[first] + .6f * Math.min(1.6f, endSq[last]));
            float ratio = Math.abs(length - ideal) / Math.max(1f, ideal);
            float straight = straightCost(baseIndex, idx, shape, observed);
            Match m = new Match(baseIndex, idx, anchor + straight, anchor, .35f * ratio * ratio,
                baseIndex.freqBonus[idx], straight);
            m.additional = true;
            pool.add(m);
        }
    }

    private void scanIndex(BucketIndex bi, Point[] observed, float tracedLength,
                                  float[] startSq, float[] endSq,
                                  int[] validStarts, int ns, int[] validEnds, int ne,
                                  PriorityQueue<Match> shortlist, int shortlistSize, float[] shape,
                                  GestureModel.Evidence evidence) {
        if (bi == null) return;
        int kc = bi.geom.keyCount;
        int[] bucketStart = bi.bucketStart;
        float[] pathLen = bi.pathLen, freqBonus = bi.freqBonus;
        for (int si = 0; si < ns; si++) {
            int sk = validStarts[si];
            float a = startSq[sk];
            int rowBase = sk * kc;
            for (int ei = 0; ei < ne; ei++) {
                int ek = validEnds[ei];
                int bucket = rowBase + ek;
                int firstIndex = bucketStart[bucket], endIndex = bucketStart[bucket + 1];
                if (firstIndex == endIndex) continue;
                // Only built-ins have a second search path. Keep the wide
                // start/end window for manually added and imported words.
                if (bi == baseIndex && search != null && evidence != null && (a > .88f || endSq[ek] > .90f))
                    continue;
                float anchor = ANCHOR_WEIGHT * (a + (evidence == null ? 1f : .6f) * endSq[ek]);
                // Reverse traversal preserves the previous tie order.
                for (int idx = endIndex - 1; idx >= firstIndex; --idx) {
                    float tlen = pathLen[idx];
                    float ratio = Math.abs(tracedLength - tlen) / Math.max(1.0f, tlen);
                    if (evidence == null) {
                        if (ratio > .97f) continue;
                    } else if (tlen > 2.2f * tracedLength + 1 || tracedLength > 2.2f * tlen + 1) continue;
                    float lengthPenalty = .35f * ratio * ratio;
                    float frequency = freqBonus[idx];
                    float baseScore = anchor + lengthPenalty - frequency;
                    if (evidence != null) {
                        // Each bit is a time step near a key. Advance to the earliest feasible
                        // visit, discarding out-of-order paths before the expensive resampling.
                        long remaining = -1L;
                        float penalty = 0;
                        for (int i = bi.pathOffsets[idx] + 1; i < bi.pathOffsets[idx + 1] - 1; i++) {
                            int key = bi.pathKeys[i] & 255;
                            long options = remaining & evidence.reachable[key];
                            if (options == 0) { remaining = 0; break; }
                            remaining = -Long.lowestOneBit(options);
                            penalty += evidence.keyCost[key];
                        }
                        if (remaining == 0) continue;
                        baseScore = anchor + .23f * lengthPenalty - 5.2f * frequency + .05f * penalty;
                    }
                    if (shortlist.size() == shortlistSize && baseScore >= shortlist.peek().approximate) continue;
                    float straight = straightCost(bi, idx, shape, observed);
                    float coarse = baseScore + straight;
                    if (shortlist.size() < shortlistSize || coarse < shortlist.peek().approximate) {
                        if (shortlist.size() == shortlistSize) shortlist.poll();
                        shortlist.add(new Match(bi, idx, coarse, anchor, lengthPenalty, frequency, straight));
                    }
                }
            }
        }
    }

    private static float warp(Point[] trace, float[] shape, float[] a, float[] b) {
        final int band = 4;
        Arrays.fill(a, Float.POSITIVE_INFINITY); a[0] = 0;
        for (int i = 1; i <= STEPS; i++) {
            Arrays.fill(b, Float.POSITIVE_INFINITY);
            for (int j = Math.max(1, i - band); j <= Math.min(STEPS, i + band); j++) {
                float dx = trace[i - 1].x - shape[(j - 1) * 2], dy = trace[i - 1].y - shape[(j - 1) * 2 + 1];
                float cost = dx * dx + dy * dy;
                b[j] = cost + Math.min(a[j - 1], Math.min(a[j] + .08f, b[j - 1] + .08f));
            }
            float[] next = a; a = b; b = next;
        }
        return a[STEPS] / STEPS;
    }

    private static float length(List<Point> points) {
        float distance = 0;
        for (int i = 1; i < points.size(); i++)
            distance += (float) Math.sqrt(points.get(i).sq(points.get(i - 1)));
        return distance;
    }

    private static Point[] resample(List<Point> points, float length) {
        Point[] result = new Point[STEPS];
        result[0] = points.get(0); result[STEPS - 1] = points.get(points.size() - 1);
        int segment = 1;
        float prefix = 0;
        float d = (float) Math.sqrt(points.get(0).sq(points.get(1)));
        for (int i = 1; i < STEPS - 1; i++) {
            float target = length * i / (STEPS - 1);
            while (segment < points.size() - 1 && (prefix + d < target || d == 0)) {
                prefix += d;
                segment++;
                d = (float) Math.sqrt(points.get(segment - 1).sq(points.get(segment)));
            }
            Point a = points.get(segment - 1), b = points.get(segment);
            float f = d == 0 ? 0 : Math.max(0, Math.min(1, (target - prefix) / d));
            result[i] = new Point(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f);
        }
        return result;
    }
}
