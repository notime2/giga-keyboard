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

final class SwipeDecoder {
    static final class Point {
        final float x, y;
        Point(float x, float y) { this.x = x; this.y = y; }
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
            if (russian) charToKey['ё'] = charToKey['е'];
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
        final int[] pathOffsets, bucketHead, nextInBucket;

        private BucketIndex(KeyGeometry geom, String[] words, float[] freqBonus, float[] pathLen,
                            byte[] pathKeys, int[] pathOffsets, int[] bucketHead, int[] nextInBucket) {
            this.geom = geom;
            this.words = words;
            this.freqBonus = freqBonus;
            this.pathLen = pathLen;
            this.pathKeys = pathKeys;
            this.pathOffsets = pathOffsets;
            this.bucketHead = bucketHead;
            this.nextInBucket = nextInBucket;
        }

        private static final class Builder {
            final KeyGeometry geom;
            String[] words;
            float[] freqBonus, pathLen;
            int[] pathOffsets, bucketHead, nextInBucket;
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
                nextInBucket = new int[cap];
                pathKeys = new byte[Math.max(64, cap * 8)];
                bucketHead = new int[geom.keyCount * geom.keyCount];
                Arrays.fill(bucketHead, -1);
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
                    nextInBucket = Arrays.copyOf(nextInBucket, nextCap);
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
                nextInBucket[n] = bucketHead[bucket];
                bucketHead[bucket] = n;
                n++;
                return true;
            }

            BucketIndex build() {
                if (n == 0) return null;
                return new BucketIndex(
                    geom,
                    n == words.length ? words : Arrays.copyOf(words, n),
                    n == freqBonus.length ? freqBonus : Arrays.copyOf(freqBonus, n),
                    n == pathLen.length ? pathLen : Arrays.copyOf(pathLen, n),
                    pPos == pathKeys.length ? pathKeys : Arrays.copyOf(pathKeys, pPos),
                    n + 1 == pathOffsets.length ? pathOffsets : Arrays.copyOf(pathOffsets, n + 1),
                    bucketHead,
                    n == nextInBucket.length ? nextInBucket : Arrays.copyOf(nextInBucket, n)
                );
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
            if (source == null || source.isEmpty() || geom.keyCount == 0) return null;
            Builder b = new Builder(geom, source.size());
            String[] keys = source.keys;
            int[] weights = source.weights;
            for (int i = 0; i < keys.length; i++) {
                String w = keys[i];
                if (w == null) continue;
                int weight = weights[i];
                if (skipIfBetter != null && skipIfBetter.weightOf(w) >= weight) continue;
                b.add(w, weight);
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
    private final WordTable builtInWeights;
    private volatile CustomSnapshot custom = new CustomSnapshot(WordTable.EMPTY, null, WordTable.EMPTY, null);
    private Set<String> cachedSet;
    private WordTable cachedSetTable = WordTable.EMPTY;

    SwipeDecoder(List<Entry> entries, Map<Character, Point> keys) {
        this.geom = new KeyGeometry(keys);
        WordTable.Builder wb = new WordTable.Builder(entries.size());
        this.baseIndex = BucketIndex.fromEntries(geom, entries, wb);
        this.builtInWeights = wb.build();
    }

    SwipeDecoder(WordTable builtIn, Map<Character, Point> keys) {
        this.geom = new KeyGeometry(keys);
        this.builtInWeights = builtIn == null ? WordTable.EMPTY : builtIn;
        this.baseIndex = BucketIndex.fromTable(geom, this.builtInWeights, null);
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
        final float approximate, anchor, lengthPenalty, frequency;
        float score, contextAdj;
        Match(BucketIndex index, int idx, float approximate, float anchor, float lengthPenalty, float frequency) {
            this.index = index;
            this.idx = idx;
            this.approximate = approximate;
            this.anchor = anchor;
            this.lengthPenalty = lengthPenalty;
            this.frequency = frequency;
        }

        String word() { return index.words[idx]; }
        float geometryCost() { return score + frequency - contextAdj; }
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
        if (trace.size() < 2 || geom.keyCount == 0) return Result.EMPTY;
        float tracedLength = length(trace);
        if (tracedLength < .52f) return Result.EMPTY;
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
            if (!(a > 2.12f)) validStarts[ns++] = k;
            float dx1 = geom.keyX[k] - last.x, dy1 = geom.keyY[k] - last.y;
            float b = dx1 * dx1 + dy1 * dy1;
            endSq[k] = b;
            if (!(b > 2.12f)) validEnds[ne++] = k;
        }
        if (ns == 0 || ne == 0) return Result.EMPTY;
        final int shortlistSize = 32;
        PriorityQueue<Match> shortlist = new PriorityQueue<>(shortlistSize,
            Comparator.comparingDouble((Match a) -> a.approximate).reversed());
        float[] shape = new float[STEPS * 2];
        CustomSnapshot snap = prepare(customBase, customAdded);
        scanIndex(baseIndex, observed, tracedLength, startSq, endSq, validStarts, ns, validEnds, ne,
            shortlist, shortlistSize, shape);
        scanIndex(snap.baseIndex, observed, tracedLength, startSq, endSq, validStarts, ns, validEnds, ne,
            shortlist, shortlistSize, shape);
        scanIndex(snap.addedIndex, observed, tracedLength, startSq, endSq, validStarts, ns, validEnds, ne,
            shortlist, shortlistSize, shape);

        final int maxSlots = 7; // top 1..3 for strip + up to 6 runner-ups for retroactive repair
        Match[] ranked = new Match[maxSlots];
        int count = 0;
        // Locally align timing/curve shortcuts only for shortlisted candidates, not the whole lexicon.
        float[] prev = new float[STEPS + 1], next = new float[STEPS + 1];
        boolean useContext = model != null && prev1Idx >= 0;
        for (Match m : shortlist) {
            String word = m.word();
            boolean isCustom = m.index != baseIndex;
            if (model != null && !isCustom && model.isBlocked(word)) continue;
            m.index.resampleWord(m.idx, shape);
            float warped = warp(observed, shape, prev, next);
            float straightMean = m.approximate - m.anchor - m.lengthPenalty + m.frequency;
            float contextAdj = 0f;
            if (useContext) {
                int wIdx = model.indexOf(word);
                if (wIdx >= 0) {
                    double uni = model.unigramCost(wIdx);
                    double lm = model.languageCost(prev2Idx, prev1Idx, wIdx, trigrams);
                    double gain = Math.max(CONTEXT_GAIN_MIN, Math.min(CONTEXT_GAIN_MAX, uni - lm));
                    contextAdj = -(float) (CONTEXT_LM_SCALE * gain);
                }
            }
            float total = m.anchor + m.lengthPenalty + .36f * straightMean + .64f * warped - m.frequency + contextAdj;
            if (geom.russian && !isCustom) total += repeatJoinCost(word, trace);
            m.score = total;
            m.contextAdj = contextAdj;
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
        int stripCount = 1;
        float stripLimit = Math.max(MAX_PRIMARY_SCORE, ranked[0].score + .48f);
        while (stripCount < 3 && stripCount < count && ranked[stripCount].score <= stripLimit) stripCount++;

        int runnerCap = 0;
        float runnerLimit = Math.max(1.15f, ranked[0].score + .60f);
        for (int i = 1; i < count && ranked[i].score <= runnerLimit; i++) runnerCap++;
        if (stripCount > 1) promotePrimary(ranked, stripCount, snap, profile);
        String[] stripWords = new String[stripCount];
        for (int i = 0; i < stripCount; i++) stripWords[i] = ranked[i].word();
        String[] runnerUps = new String[runnerCap];
        float[] runnerDeltas = new float[runnerCap];
        for (int i = 0; i < runnerCap; i++) {
            runnerUps[i] = ranked[i + 1].word();
            runnerDeltas[i] = Math.max(0f, ranked[i + 1].score - ranked[0].score);
        }
        return new Result(stripWords, runnerUps, runnerDeltas);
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

    private void promotePrimary(Match[] ranked, int stripCount, CustomSnapshot custom, WordProfile profile) {
        // The extra Russian frequency credit applies only to built-ins. An exact path or
        // strong context caps the credit, even when the alternative is far more common.
        float maxCredit = geom.russian ? Math.max(0f, ranked[0].score + ranked[0].frequency) : 0f;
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
            for (int i = 0; i < stripCount && ranked[i].score < MAX_PRIMARY_SCORE; i++) {
                Match candidate = ranked[i];
                // A close total alone can hide a poor path offset by high dictionary frequency.
                if (candidate == leader || Math.abs(candidate.score - leader.score) > PERSONAL_WINDOW
                        || candidate.geometryCost() - leader.geometryCost() > PERSONAL_WINDOW
                        || candidate.contextAdj - leader.contextAdj > PERSONAL_WINDOW) continue;
                float score = primaryCost(candidate, ranked[0], maxCredit)
                    - profile.swipeBonus(leader.word(), candidate.word());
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

    private static float primaryCost(Match candidate, Match first, float maxCredit) {
        float extra = RU_EXTRA_FREQUENCY_WEIGHT * Math.max(0f, candidate.frequency - first.frequency);
        return candidate.score - Math.min(maxCredit, extra);
    }

    private static void scanIndex(BucketIndex bi, Point[] observed, float tracedLength,
                                  float[] startSq, float[] endSq,
                                  int[] validStarts, int ns, int[] validEnds, int ne,
                                  PriorityQueue<Match> shortlist, int shortlistSize, float[] shape) {
        if (bi == null) return;
        int kc = bi.geom.keyCount;
        int[] bucketHead = bi.bucketHead, nextInBucket = bi.nextInBucket;
        float[] pathLen = bi.pathLen, freqBonus = bi.freqBonus;
        for (int si = 0; si < ns; si++) {
            int sk = validStarts[si];
            float a = startSq[sk];
            int rowBase = sk * kc;
            for (int ei = 0; ei < ne; ei++) {
                int ek = validEnds[ei];
                int idx = bucketHead[rowBase + ek];
                if (idx < 0) continue;
                float anchor = ANCHOR_WEIGHT * (a + endSq[ek]);
                for (; idx >= 0; idx = nextInBucket[idx]) {
                    float tlen = pathLen[idx];
                    float ratio = Math.abs(tracedLength - tlen) / Math.max(1.0f, tlen);
                    if (ratio > .97f) continue;
                    float lengthPenalty = .35f * ratio * ratio;
                    float frequency = freqBonus[idx];
                    float baseScore = anchor + lengthPenalty - frequency;
                    if (shortlist.size() == shortlistSize && baseScore >= shortlist.peek().approximate) continue;
                    bi.resampleWord(idx, shape);
                    float straight = 0;
                    for (int i = 1; i < STEPS - 1; i++) {
                        float dx = shape[i * 2] - observed[i].x, dy = shape[i * 2 + 1] - observed[i].y;
                        straight += dx * dx + dy * dy;
                    }
                    float coarse = baseScore + straight / (STEPS - 2);
                    if (shortlist.size() < shortlistSize || coarse < shortlist.peek().approximate) {
                        if (shortlist.size() == shortlistSize) shortlist.poll();
                        shortlist.add(new Match(bi, idx, coarse, anchor, lengthPenalty, frequency));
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
