package com.dot.gigaime;

import java.util.Arrays;
import java.util.Set;
import java.util.function.ObjIntConsumer;

/** Immutable compact open-addressed map from normalized words to positive integer weights. */
final class WordTable {
    static final WordTable EMPTY = new WordTable(new String[0], new int[0], 0);

    final String[] keys;
    final int[] weights;
    private final int size;
    private volatile String[] sorted;

    // Only used on the suggestion worker for imported/manual tables. A replacement
    // table gets a fresh index, so removals never leak back into completions.
    void forPrefix(String prefix, ObjIntConsumer<String> consumer) {
        String[] index = sorted;
        if (index == null) {
            index = new String[size];
            int i = 0;
            for (String word : keys) if (word != null) index[i++] = word;
            Arrays.sort(index);
            sorted = index;
        }
        int start = Arrays.binarySearch(index, prefix);
        if (start < 0) start = -start - 1;
        for (int i = start; i < index.length && index[i].startsWith(prefix); i++) {
            consumer.accept(index[i], weightOf(index[i]));
        }
    }

    private WordTable(String[] keys, int[] weights, int size) {
        this.keys = keys;
        this.weights = weights;
        this.size = size;
    }

    static int mix(int h) {
        h ^= h >>> 16;
        h *= 0x85ebca6b;
        h ^= h >>> 13;
        h *= 0xc2b2ae35;
        return h ^ (h >>> 16);
    }

    int size() { return size; }
    boolean isEmpty() { return size == 0; }
    boolean contains(String word) { return weightOf(word) > 0; }

    int weightOf(String word) {
        if (word == null || size == 0) return 0;
        int mask = keys.length - 1;
        int slot = mix(word.hashCode()) & mask;
        while (true) {
            String k = keys[slot];
            if (k == null) return 0;
            if (k.equals(word)) return weights[slot];
            slot = (slot + 1) & mask;
        }
    }

    WordTable withMax(String word, int weight) {
        int existing = weightOf(word);
        if (existing >= weight) return this;
        Builder b = new Builder(size + (existing == 0 ? 1 : 0));
        b.putAll(this);
        b.putMax(word, weight);
        return b.build();
    }

    static WordTable ofStrings(Set<String> words) {
        if (words == null || words.isEmpty()) return EMPTY;
        Builder b = new Builder(words.size());
        for (String w : words) b.putMax(w, WordLexicon.MANUAL_WEIGHT);
        return b.build();
    }

    @Override public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof WordTable)) return false;
        WordTable other = (WordTable) obj;
        if (size != other.size) return false;
        for (int i = 0; i < keys.length; i++) {
            String k = keys[i];
            if (k != null && other.weightOf(k) != weights[i]) return false;
        }
        return true;
    }

    @Override public int hashCode() {
        int h = 0;
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] != null) h += keys[i].hashCode() ^ weights[i];
        }
        return h;
    }

    static final class Builder {
        private String[] keys;
        private int[] weights;
        private int size;
        private int threshold;
        private boolean built;

        Builder() { this(16); }

        Builder(int expectedSize) {
            int cap = 16;
            long minCap = expectedSize <= 0 ? 16L : ((long) expectedSize * 10L + 6L) / 7L;
            while (cap < minCap && cap < (1 << 29)) cap <<= 1;
            keys = new String[cap];
            weights = new int[cap];
            threshold = (int) ((long) cap * 7L / 10L);
        }

        int size() { return size; }

        void putMax(String word, int weight) {
            if (word == null || weight <= 0) return;
            if (built) {
                keys = Arrays.copyOf(keys, keys.length);
                weights = Arrays.copyOf(weights, weights.length);
                built = false;
            }
            int mask = keys.length - 1;
            int slot = mix(word.hashCode()) & mask;
            while (true) {
                String k = keys[slot];
                if (k == null) {
                    keys[slot] = word;
                    weights[slot] = weight;
                    size++;
                    if (size > threshold) grow();
                    return;
                }
                if (k.equals(word)) {
                    if (weight > weights[slot]) weights[slot] = weight;
                    return;
                }
                slot = (slot + 1) & mask;
            }
        }

        void putAll(WordTable table) {
            if (table == null || table.isEmpty()) return;
            for (int i = 0; i < table.keys.length; i++) {
                String k = table.keys[i];
                if (k != null) putMax(k, table.weights[i]);
            }
        }

        private void grow() {
            int newCap = keys.length << 1;
            String[] nextKeys = new String[newCap];
            int[] nextWeights = new int[newCap];
            int mask = newCap - 1;
            for (int i = 0; i < keys.length; i++) {
                String k = keys[i];
                if (k == null) continue;
                int slot = mix(k.hashCode()) & mask;
                while (nextKeys[slot] != null) slot = (slot + 1) & mask;
                nextKeys[slot] = k;
                nextWeights[slot] = weights[i];
            }
            keys = nextKeys;
            weights = nextWeights;
            threshold = (int) ((long) newCap * 7L / 10L);
        }

        WordTable build() {
            if (size == 0) return EMPTY;
            built = true;
            return new WordTable(keys, weights, size);
        }
    }
}
