package com.dot.gigaime;

import java.util.Arrays;

/**
 * Bounded CTC prefix search. The sorted path index acts as a trie without
 * allocating an object for every syllable of the dictionary. A prefix is the
 * half-open interval of matching word ids at a particular depth.
 *
 * Only proposes additional words. SwipeDecoder re-evaluates each full path
 * with the original probabilities before mixing geometry and language scores.
 */
final class PrefixBeam {
    private static final int KEYS = 9;
    private static final double EXTENSION = 5.25;
    private final int keyCount;
    private final int[] order, starts;
    private final byte[] paths;

    PrefixBeam(int keyCount, byte[] paths, int[] starts) {
        this.keyCount = keyCount;
        this.starts = starts;
        this.paths = paths;
        int n = starts.length - 1;
        order = new int[n];
        for (int i = 0; i < n; i++) order[i] = i;
        sort(0, n, 0, new int[n], new int[WordLexicon.MAX][keyCount + 2]);
    }

    private int key(int id, int depth) {
        int position = starts[id] + depth;
        return position >= starts[id + 1] ? -1 : paths[position] & 255;
    }

    // Stable radix sort at dictionary preparation time. End-of-word sorts
    // before every key, keeping all spellings with the same path together.
    private void sort(int lo, int hi, int depth, int[] tmp, int[][] levels) {
        if (hi - lo < 2 || depth >= WordLexicon.MAX) return;
        int[] offsets = levels[depth];
        Arrays.fill(offsets, 0);
        for (int i = lo; i < hi; i++) offsets[key(order[i], depth) + 2]++;
        offsets[0] = lo;
        for (int i = 1; i < offsets.length; i++) offsets[i] += offsets[i - 1];
        for (int i = lo; i < hi; i++) {
            int id = order[i];
            tmp[offsets[key(id, depth) + 1]++] = id;
        }
        System.arraycopy(tmp, lo, order, lo, hi - lo);
        for (int i = 0; i < keyCount; i++) {
            if (offsets[i + 1] - offsets[i] > 1)
                sort(offsets[i], offsets[i + 1], depth + 1, tmp, levels);
        }
    }

    private int lower(int lo, int hi, int depth, int target) {
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (key(order[mid], depth) < target) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    // Locate a spelling in the existing path index. Repeated letters, е/ё and
    // hyphens can share a path, so also check the spelling at the terminal.
    int exact(String word, int[] charToKey, String[] words) {
        int lo = 0, hi = order.length, depth = 0, last = -1;
        for (int j = 0; j < word.length(); j++) {
            char c = word.charAt(j);
            if (c == '-') continue;
            int k = c < charToKey.length ? charToKey[c] : -1;
            if (k < 0) return -1;
            if (k == last) continue;
            lo = lower(lo, hi, depth, k);
            if (lo == hi || key(order[lo], depth) != k) return -1;
            hi = lower(lo + 1, hi, depth, k + 1);
            last = k;
            depth++;
        }
        for (int i = lo; i < hi && key(order[i], depth) < 0; i++) {
            if (words[order[i]].equals(word)) return order[i];
        }
        return -1;
    }

    // The total includes blank-ending paths. Only paths still emitting
    // the same key can prolong that key without creating another letter.
    private static final class States {
        final int[] lo, hi, depth, last;
        final double[] sum, emitted;

        States(int size) {
            lo = new int[size];
            hi = new int[size];
            depth = new int[size];
            last = new int[size];
            sum = new double[size];
            emitted = new double[size];
        }

        void set(int i, int start, int end, int length, int key, double total, double emit) {
            lo[i] = start;
            hi[i] = end;
            depth[i] = length;
            last[i] = key;
            sum[i] = total;
            emitted[i] = emit;
        }

        // A prefix has a single parent. Only a prefix already active on the
        // previous frame can be reached twice (stay and extend).
        int slot(int[] lookup, int start, int length) {
            int mask = lookup.length - 1;
            int pos = (start * 31 + length) & mask;
            while (lookup[pos] >= 0) {
                int i = lookup[pos];
                if (lo[i] == start && depth[i] == length) break;
                pos = (pos + 1) & mask;
            }
            return pos;
        }

        int select(int size, double peak, double cutoff, int[] best, States next) {
            int n = 0;
            int width = best.length;
            double threshold = peak * cutoff;
            for (int i = 0; i < size; i++) {
                double score = sum[i];
                if (score < threshold || (n == width && score <= sum[best[n - 1]])) continue;
                int j = Math.min(n, width - 1);
                while (j > 0 && score > sum[best[j - 1]]) {
                    best[j] = best[j - 1];
                    j--;
                }
                best[j] = i;
                if (n < width) n++;
            }
            for (int i = 0; i < n; i++) {
                int j = best[i];
                next.set(i, lo[j], hi[j], depth[j], last[j], sum[j] / peak, emitted[j] / peak);
            }
            return n;
        }
    }

    private int frameKeys(double[] odds, int steps, int t, double[] frame, int[] keys) {
        double peak = 1;
        for (int k = 0; k < keyCount; k++) {
            double p = odds[k * steps + t];
            // p^0.75 keeps a runner-up key alive through a poorly sampled turn.
            frame[k] = Math.sqrt(p * Math.sqrt(p));
            peak = Math.max(peak, frame[k]);
        }
        int n = 0;
        for (int k = 0; k < keyCount; k++) {
            double score = frame[k];
            if (score < peak * .00025) continue;
            int i = n;
            while (i > 0 && score > frame[keys[i - 1]]) {
                if (i < KEYS) keys[i] = keys[i - 1];
                i--;
            }
            if (i < KEYS) {
                keys[i] = k;
                if (n < KEYS) n++;
            }
        }
        return n;
    }

    int[] search(GestureModel.Evidence evidence, int width) {
        // Keep the open-addressing lookup a power of two for masked probing.
        double cutoff = width == 64 ? .00005 : width == 128 ? .000005 : .000002;
        int steps = evidence.odds.length / keyCount;
        States active = new States(width);
        States candidates = new States(width * (KEYS + 1));
        int[] lookup = new int[Integer.highestOneBit(width) * 4], best = new int[width], keys = new int[KEYS];
        double[] frame = new double[keyCount];
        int n = 1;
        active.set(0, 0, order.length, 0, -1, 1, 0);
        for (int t = 0; t < steps; t++) {
            int keyChoices = frameKeys(evidence.odds, steps, t, frame, keys);
            if (keyChoices == 0) {
                Arrays.fill(active.emitted, 0, n, 0);
                continue;
            }
            Arrays.fill(lookup, -1);
            double peak = 0;
            for (int i = 0; i < n; i++) {
                int k = active.last[i];
                double emit = k < 0 ? 0 : active.emitted[i] * frame[k];
                double total = active.sum[i] + emit;
                candidates.set(i, active.lo[i], active.hi[i], active.depth[i], k, total, emit);
                peak = Math.max(peak, total);
                lookup[active.slot(lookup, active.lo[i], active.depth[i])] = i;
            }
            int size = n;
            for (int i = 0; i < n; i++) {
                int lo = active.lo[i], hi = active.hi[i], depth = active.depth[i];
                if (depth >= WordLexicon.MAX) continue;
                for (int j = 0; j < keyChoices; j++) {
                    int k = keys[j];
                    if (k == active.last[i]) continue; // repeated keys are collapsed in the index
                    double mass = active.sum[i] * frame[k] * EXTENSION;
                    if (mass < peak * cutoff) break;
                    int start = lower(lo, hi, depth, k);
                    if (start == hi || key(order[start], depth) != k) continue;
                    int at = lookup[active.slot(lookup, start, depth + 1)];
                    if (at < 0) {
                        int end = lower(start + 1, hi, depth, k + 1);
                        candidates.set(size++, start, end, depth + 1, k, mass, mass);
                        peak = Math.max(peak, mass);
                    } else {
                        candidates.sum[at] += mass;
                        candidates.emitted[at] += mass;
                        peak = Math.max(peak, candidates.sum[at]);
                    }
                }
            }
            n = candidates.select(size, peak, cutoff, best, active);
        }
        int[] ids = new int[width * 2];
        int used = 0;
        for (int i = 0; i < n; i++) {
            for (int j = active.lo[i]; j < active.hi[i] && used < ids.length; j++) {
                int id = order[j];
                if (starts[id + 1] - starts[id] != active.depth[i]) break;
                ids[used++] = id;
            }
        }
        return Arrays.copyOf(ids, used);
    }
}
