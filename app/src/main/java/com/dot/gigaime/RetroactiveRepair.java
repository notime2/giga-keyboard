package com.dot.gigaime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java-11 Stage-2 retroactive {@code t-1} word repair engine using left+right bigram/trigram
 * context, calibrated kind-specific gates, undo/suppression state, and editor pre-flight validation.
 * Zero android.* dependencies.
 */
public final class RetroactiveRepair {
    public static final int MAX_CANDIDATES = 6;
    public static final double MAX_SUBSTITUTION_DELTA_TOUCH = 3.6;
    public static final double TRANSPOSITION_DELTA_TOUCH = 3.5;
    public static final double OMISSION_DELTA_TOUCH = 8.0;
    public static final int MIN_TRANSPOSITION_LEN = 4;
    public static final int MIN_OMISSION_LEN = 6;
    public static final int SUPPRESSED_CAPACITY = 16;

    public static final double MIN_RIGHT_GAIN = 1.5;
    public static final double RELAXED_RIGHT_GAIN = 1.0;
    public static final double RELAXED_RIGHT_MIN_TOTAL_LM = 5.5;
    public static final double MIN_LEFT_GAIN = -0.25;

    private static final double MIN_TOTAL_LM_SUBSTITUTION = 3.5;
    private static final double MIN_NET_SUBSTITUTION = 4.5;
    private static final double MIN_TOTAL_LM_TRANSPOSITION = 4.0;
    private static final double MIN_NET_TRANSPOSITION = 4.5;
    private static final double MIN_TOTAL_LM_OMISSION = 6.0;
    private static final double MIN_NET_OMISSION = 5.5;
    private static final double MIN_TOTAL_LM_SWIPE = 3.0;
    private static final double MIN_NET_SWIPE = 3.8;
    private static final double SWIPE_DELTA_SCALE = 8.0;
    private static final double SWIPE_DELTA_CAP = 4.5;

    private RetroactiveRepair() {}

    public static final class Candidate {
        public enum Kind {
            SUBSTITUTION,
            TRANSPOSITION,
            OMISSION,
            SWIPE
        }

        public final String word;
        public final int wordIdx;
        public final Kind kind;
        public final double touchCostDelta;

        public Candidate(String word, int wordIdx, Kind kind, double touchCostDelta) {
            this.word = word;
            this.wordIdx = wordIdx;
            this.kind = kind;
            this.touchCostDelta = touchCostDelta;
        }
    }

    public static final class FinishedWord {
        public final String original;
        public final String lower;
        public final int wordIdx;
        public final int prev2Idx;
        public final int prev1Idx;
        public final String separator;
        public final boolean wasAutoCorrected;
        public final boolean russian;
        public final List<Candidate> candidates;
        public final long selectionEpoch;

        public FinishedWord(String original, String lower, int wordIdx, int prev2Idx, int prev1Idx,
                            String separator, boolean wasAutoCorrected, boolean russian,
                            List<Candidate> candidates, long selectionEpoch) {
            this.original = original;
            this.lower = lower;
            this.wordIdx = wordIdx;
            this.prev2Idx = prev2Idx;
            this.prev1Idx = prev1Idx;
            this.separator = separator == null ? "" : separator;
            this.wasAutoCorrected = wasAutoCorrected;
            this.russian = russian;
            this.candidates = candidates == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(candidates));
            this.selectionEpoch = selectionEpoch;
        }
    }

    public static final class UndoUnit {
        public final String originalPrev;
        public final String repairedPrev;
        public final String sep1;
        public final String curWord;
        public final String sep2;
        public final long selectionEpoch;
        public final boolean russian;

        public UndoUnit(String originalPrev, String repairedPrev, String sep1,
                        String curWord, String sep2, long selectionEpoch, boolean russian) {
            this.originalPrev = originalPrev;
            this.repairedPrev = repairedPrev;
            this.sep1 = sep1 == null ? "" : sep1;
            this.curWord = curWord;
            this.sep2 = sep2 == null ? "" : sep2;
            this.selectionEpoch = selectionEpoch;
            this.russian = russian;
        }
    }

    /** Per-session mutable retroactive state with selectionEpoch, liveUndo, and 16-pair suppression ring buffer. */
    public static final class State {
        private long selectionEpoch;
        private FinishedWord lastFinished;
        private UndoUnit liveUndo;
        private final String[] supFrom = new String[SUPPRESSED_CAPACITY];
        private final String[] supTo = new String[SUPPRESSED_CAPACITY];
        private int supHead;
        private int supCount;

        public synchronized long selectionEpoch() { return selectionEpoch; }
        public synchronized long bumpSelectionEpoch() { return ++selectionEpoch; }

        public synchronized FinishedWord lastFinished() { return lastFinished; }
        public synchronized void setLastFinished(FinishedWord fw) { this.lastFinished = fw; }
        public synchronized void clearLastFinished() { this.lastFinished = null; }

        public synchronized UndoUnit liveUndo() { return liveUndo; }
        public synchronized void setLiveUndo(UndoUnit undo) { this.liveUndo = undo; }
        public synchronized void clearLiveUndo() { this.liveUndo = null; }

        public synchronized void suppress(String from, String to) {
            if (from == null || to == null || from.isEmpty() || to.isEmpty()) return;
            String f = from.toLowerCase(Locale.ROOT);
            String t = to.toLowerCase(Locale.ROOT);
            if (isSuppressed(f, t)) return;
            supFrom[supHead] = f;
            supTo[supHead] = t;
            supHead = (supHead + 1) % SUPPRESSED_CAPACITY;
            if (supCount < SUPPRESSED_CAPACITY) supCount++;
        }

        public synchronized boolean isSuppressed(String from, String to) {
            if (from == null || to == null || supCount == 0) return false;
            String f = from.toLowerCase(Locale.ROOT);
            String t = to.toLowerCase(Locale.ROOT);
            for (int i = 0; i < supCount; i++) {
                if (f.equals(supFrom[i]) && t.equals(supTo[i])) return true;
            }
            return false;
        }

        public synchronized int suppressedCount() { return supCount; }

        public synchronized void clearTransient() {
            lastFinished = null;
            liveUndo = null;
        }

        public synchronized void resetAll() {
            selectionEpoch = 0L;
            lastFinished = null;
            liveUndo = null;
            for (int i = 0; i < SUPPRESSED_CAPACITY; i++) {
                supFrom[i] = null;
                supTo[i] = null;
            }
            supHead = 0;
            supCount = 0;
        }
    }

    /**
     * Captures up to 6 runner-up tap candidates for a committed word:
     * boundary-ambiguous substitutions ({@code deltaTouch <= 3.6}),
     * adjacent transpositions ({@code len >= 4}, {@code +3.5}),
     * and single omissions ({@code len >= 5}, {@code 6.5}).
     */
    public static List<Candidate> snapshotTapCandidates(String typed, List<SpatialDecoder.Tap> taps,
                                                        TypingModel model) {
        if (typed == null || taps == null || model == null || model.wordCount() == 0) {
            return Collections.emptyList();
        }
        String lower = typed.toLowerCase(Locale.ROOT);
        int len = lower.length();
        if (len < 2 || taps.size() != len) return Collections.emptyList();

        int[] litCodes = new int[len];
        for (int i = 0; i < len; i++) {
            int c = model.code(lower.charAt(i));
            if (c <= 0) return Collections.emptyList();
            litCodes[i] = c;
        }

        int litIdx = model.indexOf(lower);

        // Precompute narrowed prefix ranges [prefixLo[i], prefixHi[i]) for lower[0..i).
        int[] prefixLo = new int[len + 1];
        int[] prefixHi = new int[len + 1];
        prefixLo[0] = 0;
        prefixHi[0] = model.wordCount();
        for (int i = 0; i < len; i++) {
            if (prefixLo[i] >= prefixHi[i]) {
                prefixLo[i + 1] = 0;
                prefixHi[i + 1] = 0;
            } else {
                long r = model.narrow(prefixLo[i], prefixHi[i], i, litCodes[i]);
                if (r == 0L) {
                    prefixLo[i + 1] = 0;
                    prefixHi[i + 1] = 0;
                } else {
                    prefixLo[i + 1] = (int) (r >>> 32);
                    prefixHi[i + 1] = (int) r;
                }
            }
        }

        Map<Integer, Candidate> found = new HashMap<>();

        // 1. Boundary-ambiguous single-character substitutions (deltaTouch <= 3.6)
        for (int pos = 0; pos < len; pos++) {
            int pLo = prefixLo[pos];
            int pHi = prefixHi[pos];
            if (pLo >= pHi) break;
            SpatialDecoder.Tap tap = taps.get(pos);
            if (tap == null) continue;
            int litCode = litCodes[pos];
            double litCost = tap.costOf(litCode);
            if (!Double.isFinite(litCost)) continue;
            int[] choices = tap.choices;
            for (int ci = 0; ci < choices.length; ci++) {
                int altCode = choices[ci];
                if (altCode == litCode) continue;
                double delta = tap.cost[altCode] - litCost;
                if (delta > MAX_SUBSTITUTION_DELTA_TOUCH) continue;
                double clampedDelta = Math.max(0.0, delta);
                long r = model.narrow(pLo, pHi, pos, altCode);
                if (r == 0L) continue;
                int wIdx = lookupSuffix(model, (int) (r >>> 32), (int) r, pos + 1, litCodes, pos + 1);
                maybePutCandidate(found, wIdx, litIdx, lower, Candidate.Kind.SUBSTITUTION, clampedDelta, model);
            }
        }

        // 2. Adjacent transpositions (len >= 4, deltaTouch = 3.5)
        if (len >= MIN_TRANSPOSITION_LEN) {
            for (int pos = 0; pos < len - 1; pos++) {
                int pLo = prefixLo[pos];
                int pHi = prefixHi[pos];
                if (pLo >= pHi) break;
                int a = litCodes[pos];
                int b = litCodes[pos + 1];
                if (a == b) continue;
                long r1 = model.narrow(pLo, pHi, pos, b);
                if (r1 == 0L) continue;
                long r2 = model.narrow((int) (r1 >>> 32), (int) r1, pos + 1, a);
                if (r2 == 0L) continue;
                int wIdx = lookupSuffix(model, (int) (r2 >>> 32), (int) r2, pos + 2, litCodes, pos + 2);
                maybePutCandidate(found, wIdx, litIdx, lower, Candidate.Kind.TRANSPOSITION,
                    TRANSPOSITION_DELTA_TOUCH, model);
            }
        }

        // 3. Single omissions (len >= 5, deltaTouch = 6.5)
        if (len >= MIN_OMISSION_LEN) {
            for (int pos = 0; pos <= len; pos++) {
                int pLo = prefixLo[pos];
                int pHi = prefixHi[pos];
                if (pLo >= pHi) break;
                int cur = pLo;
                if (cur < pHi && model.length(cur) == pos) cur++;
                while (cur < pHi) {
                    int insCode = model.byteAt(cur, pos);
                    int end = model.upperBoundAtDepth(cur, pHi, pos, insCode);
                    int wIdx = lookupSuffix(model, cur, end, pos + 1, litCodes, pos);
                    maybePutCandidate(found, wIdx, litIdx, lower, Candidate.Kind.OMISSION,
                        OMISSION_DELTA_TOUCH, model);
                    cur = end;
                }
            }
        }

        return rankAndCap(found, model);
    }

    /** Captures up to 6 swipe alternatives from SwipeDecoder runner-ups for retroactive t-1 repair. */
    public static List<Candidate> snapshotSwipeCandidates(String chosen, String[] runnerUps,
                                                          float[] deltaScores, TypingModel model) {
        if (chosen == null || runnerUps == null || runnerUps.length == 0 || model == null) {
            return Collections.emptyList();
        }
        String lowerChosen = chosen.toLowerCase(Locale.ROOT);
        int chosenIdx = model.indexOf(lowerChosen);
        Map<Integer, Candidate> found = new HashMap<>();

        for (int i = 0; i < runnerUps.length; i++) {
            String raw = runnerUps[i];
            if (raw == null || raw.isEmpty()) continue;
            String w = raw.toLowerCase(Locale.ROOT);
            if (w.equals(lowerChosen)) continue;
            int wIdx = model.indexOf(w);
            if (wIdx < 0 || wIdx == chosenIdx) continue;
            double delta;
            if (deltaScores != null && i < deltaScores.length && Float.isFinite(deltaScores[i])) {
                delta = Math.max(0.0, Math.min(SWIPE_DELTA_CAP, deltaScores[i] * SWIPE_DELTA_SCALE));
            } else {
                delta = Math.min(SWIPE_DELTA_CAP, 0.5 + 0.75 * i);
            }
            maybePutCandidate(found, wIdx, chosenIdx, lowerChosen, Candidate.Kind.SWIPE, delta, model);
        }

        return rankAndCap(found, model);
    }

    /**
     * Evaluates whether {@code prevWord} should be retroactively repaired given the newly committed
     * {@code nextWord} using left+right bigram/trigram context.
     */
    public static Candidate chooseCandidate(FinishedWord prevWord, String nextWord,
                                            TypingModel model, TrigramModel trigrams, double lmWeight) {
        return chooseCandidate(prevWord, nextWord, model, trigrams, lmWeight, null);
    }

    public static Candidate chooseCandidate(FinishedWord prevWord, String nextWord,
                                            TypingModel model, TrigramModel trigrams,
                                            double lmWeight, State state) {
        if (prevWord == null || prevWord.wasAutoCorrected || prevWord.candidates.isEmpty()
                || nextWord == null || nextWord.isEmpty() || model == null) {
            return null;
        }
        int litIdx = prevWord.wordIdx;
        if (litIdx < 0) return null;

        String nextLower = nextWord.toLowerCase(Locale.ROOT);
        int nextIdx = model.indexOf(nextLower);
        if (nextIdx < 0) return null;

        int prev2 = prevWord.prev2Idx;
        int prev1 = prevWord.prev1Idx;

        double litLeftLM = model.languageCost(prev2, prev1, litIdx, trigrams);
        double litRightLM = model.languageCost(prev1, litIdx, nextIdx, trigrams);
        boolean hasRightLit = model.hasPair(litIdx, nextIdx)
            || (trigrams != null && prev1 >= 0 && trigrams.hasTrigram(model, prev1, litIdx, nextIdx));

        Candidate best = null;
        double bestNet = Double.NEGATIVE_INFINITY;

        for (int i = 0; i < prevWord.candidates.size(); i++) {
            Candidate cand = prevWord.candidates.get(i);
            if (cand.wordIdx < 0 || cand.wordIdx == litIdx) continue;
            if (model.isBlocked(cand.wordIdx)) continue;
            if (state != null && state.isSuppressed(prevWord.lower, cand.word)) continue;
            // NEVER introduce 'ё' homographs in retroactive repair.
            if (introducesYo(prevWord.lower, cand.word, model)) continue;

            // Explicit right-context bigram requirement.
            if (!model.hasPair(cand.wordIdx, nextIdx)) continue;

            double candLeftLM = model.languageCost(prev2, prev1, cand.wordIdx, trigrams);
            double candRightLM = model.languageCost(prev1, cand.wordIdx, nextIdx, trigrams);
            double leftGain = litLeftLM - candLeftLM;
            double rightGain = litRightLM - candRightLM;
            double totalLM = leftGain + rightGain;

            if (leftGain < MIN_LEFT_GAIN) continue;
            boolean rightOk = (rightGain >= MIN_RIGHT_GAIN)
                || (!hasRightLit && rightGain >= RELAXED_RIGHT_GAIN && totalLM >= RELAXED_RIGHT_MIN_TOTAL_LM);
            if (!rightOk) continue;

            double netScore = lmWeight * totalLM - cand.touchCostDelta;
            if (!passesKindGate(cand.kind, totalLM, netScore)) continue;

            if (netScore > bestNet) {
                bestNet = netScore;
                best = cand;
            }
        }

        return best;
    }

    /** Preserves ALL-CAPS or Title-Case of {@code original} when rendering {@code replacement}. */
    public static String preserveCase(String original, String replacement) {
        if (original == null || original.isEmpty() || replacement == null || replacement.isEmpty()) {
            return replacement;
        }
        int letters = 0;
        int uppers = 0;
        for (int i = 0; i < original.length(); i++) {
            char c = original.charAt(i);
            if (Character.isLetter(c)) {
                letters++;
                if (Character.isUpperCase(c)) uppers++;
            }
        }
        if (letters >= 2 && uppers == letters) {
            return replacement.toUpperCase(Locale.ROOT);
        }
        if (Character.isUpperCase(original.charAt(0))) {
            return Character.toUpperCase(replacement.charAt(0)) + replacement.substring(1);
        }
        return replacement;
    }

    /**
     * Pre-flight editor check before applying a retroactive edit: verifies {@code beforeCursor}
     * still ends with the exact expected {@code prevWord.original + sep1 + curWord + sep2}
     * on a clean leading word boundary.
     */
    public static boolean validatePreFlight(String beforeCursor, FinishedWord prevWord,
                                            String curWord, String sep1, String sep2) {
        if (beforeCursor == null || prevWord == null || curWord == null || sep1 == null || sep2 == null) {
            return false;
        }
        if (prevWord.original == null || prevWord.original.isEmpty() || curWord.isEmpty()) {
            return false;
        }
        String expected = prevWord.original + sep1 + curWord + sep2;
        if (beforeCursor.length() < expected.length()) return false;
        if (!beforeCursor.endsWith(expected)) return false;
        int startIdx = beforeCursor.length() - expected.length();
        if (startIdx > 0) {
            char before = beforeCursor.charAt(startIdx - 1);
            if (Character.isLetterOrDigit(before) || before == '_') return false;
        }
        return true;
    }

    public static int repairSpanLength(FinishedWord prevWord, String curWord, String sep1, String sep2) {
        return prevWord.original.length() + sep1.length() + curWord.length() + sep2.length();
    }

    public static String buildRepairedText(String repairedPrev, String sep1, String curWord, String sep2) {
        return repairedPrev + sep1 + curWord + sep2;
    }

    private static boolean passesKindGate(Candidate.Kind kind, double totalLM, double netScore) {
        switch (kind) {
            case SUBSTITUTION:
                return totalLM >= MIN_TOTAL_LM_SUBSTITUTION && netScore >= MIN_NET_SUBSTITUTION;
            case TRANSPOSITION:
                return totalLM >= MIN_TOTAL_LM_TRANSPOSITION && netScore >= MIN_NET_TRANSPOSITION;
            case OMISSION:
                return totalLM >= MIN_TOTAL_LM_OMISSION && netScore >= MIN_NET_OMISSION;
            case SWIPE:
                return totalLM >= MIN_TOTAL_LM_SWIPE && netScore >= MIN_NET_SWIPE;
            default:
                return false;
        }
    }

    private static int lookupSuffix(TypingModel model, int lo, int hi, int depth,
                                    int[] codes, int fromIdx) {
        int curLo = lo;
        int curHi = hi;
        int curDepth = depth;
        for (int i = fromIdx; i < codes.length; i++) {
            long r = model.narrow(curLo, curHi, curDepth, codes[i]);
            if (r == 0L) return -1;
            curLo = (int) (r >>> 32);
            curHi = (int) r;
            curDepth++;
        }
        return model.exactWord(curLo, curHi, curDepth);
    }

    private static void maybePutCandidate(Map<Integer, Candidate> found, int wIdx, int litIdx,
                                          String typedLower, Candidate.Kind kind,
                                          double deltaTouch, TypingModel model) {
        if (wIdx < 0 || wIdx == litIdx || model.isBlocked(wIdx)) return;
        String candWord = model.text(wIdx);
        if (candWord.equals(typedLower)) return;
        if (introducesYo(typedLower, candWord, model)) return;

        Integer key = Integer.valueOf(wIdx);
        Candidate prev = found.get(key);
        if (prev == null || deltaTouch < prev.touchCostDelta) {
            found.put(key, new Candidate(candWord, wIdx, kind, deltaTouch));
        }
    }

    private static boolean introducesYo(String typedLower, String candLower, TypingModel model) {
        if (!model.isRussian()) return false;
        return candLower.indexOf('ё') >= 0 && typedLower.indexOf('ё') < 0;
    }

    private static List<Candidate> rankAndCap(Map<Integer, Candidate> found, final TypingModel model) {
        if (found.isEmpty()) return Collections.emptyList();
        List<Candidate> list = new ArrayList<>(found.values());
        list.sort(new Comparator<Candidate>() {
            @Override
            public int compare(Candidate a, Candidate b) {
                double sa = a.touchCostDelta + 0.5 * model.unigramCost(a.wordIdx);
                double sb = b.touchCostDelta + 0.5 * model.unigramCost(b.wordIdx);
                int c = Double.compare(sa, sb);
                if (c != 0) return c;
                return Integer.compare(a.wordIdx, b.wordIdx);
            }
        });
        if (list.size() > MAX_CANDIDATES) {
            list = new ArrayList<>(list.subList(0, MAX_CANDIDATES));
        }
        return Collections.unmodifiableList(list);
    }
}
