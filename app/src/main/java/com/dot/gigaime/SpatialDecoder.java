package com.dot.gigaime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java-11 spatial touch decoder with Gaussian key scoring, 48-wide beam search,
 * personal-lexicon search, missed-space splitting, space-bar mistap merging, H1 valid-literal
 * relaxation, and AdaptiveTouch baseline confirmation.
 * Zero android.* dependencies; thread-safe.
 */
public final class SpatialDecoder {
    public static final int BEAM_WIDTH = 48;
    public static final int MAX_EDITS = 1;
    public static final int TOP_SPATIAL = 5;

    public static final double MAX_TAP_COST = 10.0;
    public static final double EDIT_COST = 7.0;
    public static final double TRANSPOSITION_COST = 5.0;
    public static final double DEFAULT_MISSED_SPACE_COST = 5.5;
    public static final double DEFAULT_MERGE_REACH = 8.0;

    public static final double LM_WEIGHT_RU = 1.25;
    public static final double LM_WEIGHT_EN = 1.5;

    public static final double UNKNOWN_MARGIN = 2.0;
    public static final double VALID_MARGIN = 7.0;
    public static final double H1_VALID_MARGIN = 5.5;
    public static final double H1_MIN_LM_GAIN = 3.0;
    public static final double H1_MAX_SPATIAL_DISADVANTAGE = 1.5;
    public static final double NON_CENTER_TAP_COST = 0.35;

    private static final double JOIN_INSERT_COST_EN = 0.4;
    private static final double JOIN_INSERT_COST_RU = 1.4;
    private static final double VALID_ONLY_UNI_COST = 12.5;
    private static final double BEAM_PRUNE_SLACK = 12.0;
    private static final double BASE_CHAR_TIE_PENALTY = 0.05;

    public static final class KeyPoint {
        public final double x;
        public final double y;

        public KeyPoint(double x, double y) {
            this.x = x;
            this.y = y;
        }
    }

    public static final class KeyRect {
        public final double left;
        public final double top;
        public final double right;
        public final double bottom;

        public KeyRect(double left, double top, double right, double bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        public double centreX() { return 0.5 * (left + right); }
        public double centreY() { return 0.5 * (top + bottom); }
        public double width() { return right - left; }
        public double height() { return bottom - top; }
    }

    public static final class KeyGrid {
        public final Map<Character, KeyPoint> centres;
        public final double pitchX;
        public final double pitchY;
        public final KeyRect space;
        public final double bottomY;
        public final double spreadX;
        public final double verticalSpread;
        public final double missedSpaceCost;

        public KeyGrid(Map<Character, KeyPoint> centres, double pitchX, double pitchY,
                       KeyRect space, double bottomY) {
            this(centres, pitchX, pitchY, space, bottomY, DEFAULT_MISSED_SPACE_COST);
        }

        public KeyGrid(Map<Character, KeyPoint> centres, double pitchX, double pitchY,
                       KeyRect space, double bottomY, double missedSpaceCost) {
            if (pitchX <= 0.0 || pitchY <= 0.0) {
                throw new IllegalArgumentException("KeyGrid pitches must be positive");
            }
            Map<Character, KeyPoint> normalized = new HashMap<>();
            if (centres != null) {
                for (Map.Entry<Character, KeyPoint> e : centres.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        normalized.put(Character.toLowerCase(e.getKey().charValue()), e.getValue());
                    }
                }
            }
            this.centres = Collections.unmodifiableMap(normalized);
            this.pitchX = pitchX;
            this.pitchY = pitchY;
            this.space = space;
            this.bottomY = bottomY;
            this.spreadX = pitchX * 0.29;
            this.verticalSpread = 0.26 * Math.max(pitchY, pitchX * (56.0 / 39.5));
            this.missedSpaceCost = missedSpaceCost > 0.0 ? missedSpaceCost : DEFAULT_MISSED_SPACE_COST;
        }
    }

    public static final class Tap {
        public final double[] cost;
        public final int[] choices;
        public final boolean belowLetters;
        public final double missedSpaceCost;
        public final double spaceCost;
        public final double barCost;
        public final int explicitCode;

        public Tap(double[] cost, int[] choices, boolean belowLetters,
                   double missedSpaceCost, double spaceCost, double barCost) {
            this(cost, choices, belowLetters, missedSpaceCost, spaceCost, barCost, 0);
        }

        public Tap(double[] cost, int[] choices, boolean belowLetters,
                   double missedSpaceCost, double spaceCost, double barCost, int explicitCode) {
            this.cost = cost;
            this.choices = choices;
            this.belowLetters = belowLetters;
            this.missedSpaceCost = missedSpaceCost;
            this.spaceCost = spaceCost;
            this.barCost = barCost;
            this.explicitCode = explicitCode;
        }

        public double costOf(int code) {
            return (code >= 1 && code < cost.length) ? cost[code] : Double.POSITIVE_INFINITY;
        }
    }

    public static final class ScoredCandidate {
        public final String word;
        public final int wordIdx;
        public final double spatialCost;
        public final double lmCost;
        public final double totalCost;
        public final int edits;
        public final boolean isSplit;
        public final boolean fromPersonal;

        public ScoredCandidate(String word, int wordIdx, double spatialCost, double lmCost,
                               double totalCost, int edits, boolean isSplit, boolean fromPersonal) {
            this.word = word;
            this.wordIdx = wordIdx;
            this.spatialCost = spatialCost;
            this.lmCost = lmCost;
            this.totalCost = totalCost;
            this.edits = edits;
            this.isSplit = isSplit;
            this.fromPersonal = fromPersonal;
        }
    }

    public static final class Decision {
        public final String replacement;
        public final boolean literalKnown;
        public final double literalTotal;
        public final double margin;
        public final List<ScoredCandidate> candidates;

        public Decision(String replacement, boolean literalKnown, double literalTotal,
                        double margin, List<ScoredCandidate> candidates) {
            this.replacement = replacement;
            this.literalKnown = literalKnown;
            this.literalTotal = literalTotal;
            this.margin = margin;
            this.candidates = candidates == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(candidates));
        }
    }

    private interface LexiconView {
        int size();
        int length(int word);
        int byteAt(int word, int depth);
        long narrow(int lo, int hi, int depth, int code);
        int upperBoundAtDepth(int from, int hi, int depth, int code);
        int exactWord(int lo, int hi, int depth);
        double tieBreakUni(int word);
    }

    private static final class ModelView implements LexiconView {
        final TypingModel m;
        ModelView(TypingModel m) { this.m = m; }
        @Override public int size() { return m.wordCount(); }
        @Override public int length(int word) { return m.length(word); }
        @Override public int byteAt(int word, int depth) { return m.byteAt(word, depth); }
        @Override public long narrow(int lo, int hi, int depth, int code) { return m.narrow(lo, hi, depth, code); }
        @Override public int upperBoundAtDepth(int from, int hi, int depth, int code) {
            return m.upperBoundAtDepth(from, hi, depth, code);
        }
        @Override public int exactWord(int lo, int hi, int depth) { return m.exactWord(lo, hi, depth); }
        @Override public double tieBreakUni(int word) { return m.unigramCost(word); }
    }

    private static final class PersonalLexicon implements LexiconView {
        private static final class EncodedEntry {
            final String word;
            final byte[] codes;
            final double uniCost;
            EncodedEntry(String word, byte[] codes, double uniCost) {
                this.word = word;
                this.codes = codes;
                this.uniCost = uniCost;
            }
        }

        final String[] words;
        final byte[] blob;
        final int[] starts;
        final double[] uniCosts;

        private PersonalLexicon(String[] words, byte[] blob, int[] starts, double[] uniCosts) {
            this.words = words;
            this.blob = blob;
            this.starts = starts;
            this.uniCosts = uniCosts;
        }

        static PersonalLexicon build(TypingModel model, WordTable base, WordTable added) {
            Map<String, Integer> merged = new HashMap<>();
            collectTable(base, merged);
            collectTable(added, merged);
            if (merged.isEmpty()) return null;

            List<EncodedEntry> entries = new ArrayList<>(merged.size());
            int totalBytes = 0;
            for (Map.Entry<String, Integer> e : merged.entrySet()) {
                String w = e.getKey();
                int len = w.length();
                if (len == 0) continue;
                byte[] enc = new byte[len];
                boolean ok = true;
                for (int i = 0; i < len; i++) {
                    int code = model.code(w.charAt(i));
                    if (code <= 0) {
                        ok = false;
                        break;
                    }
                    enc[i] = (byte) code;
                }
                if (!ok) continue;
                entries.add(new EncodedEntry(w, enc, weightToUniCost(e.getValue().intValue())));
                totalBytes += len;
            }
            if (entries.isEmpty()) return null;

            entries.sort(new Comparator<EncodedEntry>() {
                @Override
                public int compare(EncodedEntry a, EncodedEntry b) {
                    int min = Math.min(a.codes.length, b.codes.length);
                    for (int i = 0; i < min; i++) {
                        int ua = a.codes[i] & 0xFF;
                        int ub = b.codes[i] & 0xFF;
                        if (ua != ub) return ua - ub;
                    }
                    return a.codes.length - b.codes.length;
                }
            });

            int n = entries.size();
            String[] words = new String[n];
            int[] starts = new int[n + 1];
            double[] uni = new double[n];
            byte[] blob = new byte[totalBytes];
            int pos = 0;
            for (int i = 0; i < n; i++) {
                EncodedEntry e = entries.get(i);
                words[i] = e.word;
                uni[i] = e.uniCost;
                starts[i] = pos;
                System.arraycopy(e.codes, 0, blob, pos, e.codes.length);
                pos += e.codes.length;
            }
            starts[n] = pos;
            return new PersonalLexicon(words, blob, starts, uni);
        }

        private static void collectTable(WordTable table, Map<String, Integer> out) {
            if (table == null || table.isEmpty()) return;
            String[] keys = table.keys;
            int[] weights = table.weights;
            for (int i = 0; i < keys.length; i++) {
                String k = keys[i];
                if (k == null) continue;
                int w = weights[i];
                Integer prev = out.get(k);
                if (prev == null || w > prev.intValue()) {
                    out.put(k, Integer.valueOf(w));
                }
            }
        }

        static double weightToUniCost(int weight) {
            double v = 11.0 - 0.5 * Math.log1p(Math.max(1, weight));
            return Math.max(4.5, Math.min(11.5, v));
        }

        @Override public int size() { return words.length; }
        @Override public int length(int word) { return starts[word + 1] - starts[word]; }
        @Override public int byteAt(int word, int depth) {
            int s = starts[word];
            int e = starts[word + 1];
            return (depth < 0 || s + depth >= e) ? 0 : (blob[s + depth] & 0xFF);
        }

        @Override public long narrow(int lo, int hi, int depth, int code) {
            if (lo >= hi || code <= 0) return 0L;
            int l = lo;
            int r = hi;
            while (l < r) {
                int mid = (l + r) >>> 1;
                if (byteAt(mid, depth) < code) l = mid + 1;
                else r = mid;
            }
            int nlo = l;
            if (nlo >= hi || byteAt(nlo, depth) != code) return 0L;
            r = hi;
            while (l < r) {
                int mid = (l + r) >>> 1;
                if (byteAt(mid, depth) <= code) l = mid + 1;
                else r = mid;
            }
            return (((long) nlo) << 32) | (l & 0xFFFFFFFFL);
        }

        @Override public int upperBoundAtDepth(int from, int hi, int depth, int code) {
            if (from >= hi || byteAt(from, depth) != code) return from;
            int l = from + 1;
            int r = hi;
            while (l < r) {
                int mid = (l + r) >>> 1;
                if (byteAt(mid, depth) <= code) l = mid + 1;
                else r = mid;
            }
            return l;
        }

        @Override public int exactWord(int lo, int hi, int depth) {
            return (lo < hi && length(lo) == depth) ? lo : -1;
        }

        @Override public double tieBreakUni(int word) { return uniCosts[word]; }
    }

    private static final class PersonalSnapshot {
        final WordTable base;
        final WordTable added;
        final PersonalLexicon lexicon;

        PersonalSnapshot(WordTable base, WordTable added, PersonalLexicon lexicon) {
            this.base = base;
            this.added = added;
            this.lexicon = lexicon;
        }
    }

    private static final class BeamState {
        final int lo;
        final int hi;
        final int depth;
        final int edits;
        final double cost;

        BeamState(int lo, int hi, int depth, int edits, double cost) {
            this.lo = lo;
            this.hi = hi;
            this.depth = depth;
            this.edits = edits;
            this.cost = cost;
        }

        boolean samePrefix(BeamState other) {
            return lo == other.lo && hi == other.hi && depth == other.depth && edits == other.edits;
        }
    }

    private static final class RawHit {
        final int wordIdx;
        final double spatialCost;
        final int edits;
        final double tieUni;
        final boolean fromPersonal;

        RawHit(int wordIdx, double spatialCost, int edits, double tieUni, boolean fromPersonal) {
            this.wordIdx = wordIdx;
            this.spatialCost = spatialCost;
            this.edits = edits;
            this.tieUni = tieUni;
            this.fromPersonal = fromPersonal;
        }
    }

    private static final Comparator<BeamState> BEAM_CMP = new Comparator<BeamState>() {
        @Override
        public int compare(BeamState a, BeamState b) {
            int c = Double.compare(a.cost, b.cost);
            if (c != 0) return c;
            c = Integer.compare(a.edits, b.edits);
            if (c != 0) return c;
            return Integer.compare(a.lo, b.lo);
        }
    };

    private static final Comparator<RawHit> RAW_HIT_CMP = new Comparator<RawHit>() {
        @Override
        public int compare(RawHit a, RawHit b) {
            int c = Double.compare(a.spatialCost, b.spatialCost);
            if (c != 0) return c;
            c = Double.compare(a.tieUni, b.tieUni);
            if (c != 0) return c;
            return Integer.compare(a.wordIdx, b.wordIdx);
        }
    };

    private static final Comparator<ScoredCandidate> SCORED_CMP = new Comparator<ScoredCandidate>() {
        @Override
        public int compare(ScoredCandidate a, ScoredCandidate b) {
            int c = Double.compare(a.totalCost, b.totalCost);
            if (c != 0) return c;
            return Double.compare(a.spatialCost, b.spatialCost);
        }
    };

    private final TypingModel model;
    private final ModelView modelView;
    private final double lmWeight;
    private final double joinInsertCost;
    private volatile PersonalSnapshot personalCache = new PersonalSnapshot(null, null, null);

    public SpatialDecoder(TypingModel model) {
        if (model == null) throw new IllegalArgumentException("TypingModel must not be null");
        this.model = model;
        this.modelView = new ModelView(model);
        this.lmWeight = model.isRussian() ? LM_WEIGHT_RU : LM_WEIGHT_EN;
        this.joinInsertCost = model.isRussian() ? JOIN_INSERT_COST_RU : JOIN_INSERT_COST_EN;
    }

    public TypingModel model() { return model; }
    public double lmWeight() { return lmWeight; }

    public Tap score(KeyGrid grid, double x, double y) {
        return score(grid, x, y, false);
    }

    /**
     * Scores a touch coordinate against {@code grid}.
     * When {@code allowAutoYo} is false, Russian {@code 'ё'} is NOT scored from {@code 'е'}
     * (only explicit popup taps via {@link #scoreExplicit(char)} activate {@code 'ё'}).
     */
    public Tap score(KeyGrid grid, double x, double y, boolean allowAutoYo) {
        int alpha = model.alphabet();
        double[] cost = new double[alpha + 1];
        Arrays.fill(cost, Double.POSITIVE_INFINITY);

        double invSx = 1.0 / grid.spreadX;
        double invSy = 1.0 / grid.verticalSpread;

        for (int c = 1; c <= alpha; c++) {
            char ch = model.character(c);
            KeyPoint p = grid.centres.get(ch);
            if (p != null) {
                double dx = (x - p.x) * invSx;
                double dy = (y - p.y) * invSy;
                cost[c] = 0.5 * (dx * dx + dy * dy);
            }
        }

        // Propagate base key costs to non-physical diacritic keys (respecting allowAutoYo for 'ё').
        for (int c = 1; c <= alpha; c++) {
            if (cost[c] < Double.POSITIVE_INFINITY) continue;
            char ch = model.character(c);
            if (ch == 'ё' && !allowAutoYo) continue;
            int base = model.baseCode(c);
            if (base >= 1 && base <= alpha && base != c && cost[base] <= MAX_TAP_COST) {
                cost[c] = cost[base] + BASE_CHAR_TIE_PENALTY;
            }
        }

        int[] choices = sortedChoices(cost, MAX_TAP_COST);
        boolean belowLetters = y > grid.bottomY;

        double barCost = Double.POSITIVE_INFINITY;
        double spaceCost = Double.POSITIVE_INFINITY;
        if (grid.space != null) {
            double sdx = x < grid.space.left ? grid.space.left - x
                : (x > grid.space.right ? x - grid.space.right : 0.0);
            double sdy = y < grid.space.centreY() ? grid.space.centreY() - y : 0.0;
            double dx = sdx * invSx;
            double dy = sdy * invSy;
            barCost = 0.5 * (dx * dx + dy * dy);
            if (model.isRussian() && !belowLetters) {
                spaceCost = Double.POSITIVE_INFINITY;
            } else if (barCost <= MAX_TAP_COST) {
                spaceCost = belowLetters ? barCost : (barCost + 1.0);
            }
        }

        return new Tap(cost, choices, belowLetters, grid.missedSpaceCost, spaceCost, barCost, 0);
    }

    /** Creates an exact-choice tap (cost 0 for {@code c}, infinity for all other letters). */
    public Tap scoreExplicit(char c) {
        int alpha = model.alphabet();
        double[] cost = new double[alpha + 1];
        Arrays.fill(cost, Double.POSITIVE_INFINITY);
        int code = model.code(Character.toLowerCase(c));
        int[] choices;
        if (code >= 1 && code <= alpha) {
            cost[code] = 0.0;
            choices = new int[]{code};
        } else {
            choices = new int[0];
        }
        return new Tap(cost, choices, false, DEFAULT_MISSED_SPACE_COST,
            Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, code);
    }

    public Decision decide(String typed, List<Tap> taps, int prev2, int prev1,
                           TrigramModel trigrams, boolean allowAutoYo) {
        return decide(typed, typed, taps, prev2, prev1, trigrams, null, null, allowAutoYo);
    }

    Decision decide(String typed, List<Tap> taps, int prev2, int prev1,
                    TrigramModel trigrams, WordTable personalBase, WordTable personalAdded,
                    boolean allowAutoYo) {
        return decide(typed, typed, taps, prev2, prev1, trigrams, personalBase, personalAdded, allowAutoYo);
    }

    Decision decide(String typed, String rawTyped, List<Tap> taps, int prev2, int prev1,
                    TrigramModel trigrams, WordTable personalBase, WordTable personalAdded,
                    boolean allowAutoYo) {
        if (typed == null || typed.isEmpty() || taps == null || taps.isEmpty()) {
            return new Decision(null, false, 0.0, 0.0, Collections.emptyList());
        }
        String lower = typed.toLowerCase(Locale.ROOT);
        String raw = (rawTyped == null || rawTyped.isEmpty()) ? lower : rawTyped;

        int litWordIdx = model.indexOf(lower);
        boolean inPersonal = personalContains(personalBase, personalAdded, lower);
        boolean literalKnown = litWordIdx >= 0 || inPersonal || model.isKnownWord(lower);

        double literalSpatial = literalSpatialCost(lower, taps);
        double literalLM = lmCostForWord(lower, litWordIdx, literalKnown, prev2, prev1, trigrams,
            personalBase, personalAdded);
        double literalTotal = literalSpatial + lmWeight * literalLM;

        // Never spatially replace single-character tokens.
        if (lower.length() < 2) {
            return new Decision(null, literalKnown, literalTotal, 0.0, Collections.emptyList());
        }

        // 1. Beam search on TypingModel + cached PersonalLexicon.
        List<RawHit> modelHits = beamSearch(modelView, taps, 0, taps.size(), MAX_EDITS, joinInsertCost, false);
        PersonalLexicon personal = resolvePersonal(personalBase, personalAdded);
        List<RawHit> personalHits = personal != null
            ? beamSearch(personal, taps, 0, taps.size(), MAX_EDITS, Double.POSITIVE_INFINITY, true)
            : Collections.emptyList();

        List<RawHit> mergedSpatial = new ArrayList<>(modelHits.size() + personalHits.size());
        for (int i = 0; i < modelHits.size(); i++) {
            RawHit h = modelHits.get(i);
            if (model.isBlocked(h.wordIdx) && h.wordIdx != litWordIdx) continue;
            mergedSpatial.add(h);
        }
        for (int i = 0; i < personalHits.size(); i++) {
            RawHit h = personalHits.get(i);
            String pw = personal.words[h.wordIdx];
            if (model.indexOf(pw) >= 0) continue; // Already scored via TypingModel (with bigrams/trigrams)
            if (model.isBlocked(pw) && !pw.equals(lower)) continue;
            mergedSpatial.add(h);
        }
        mergedSpatial.sort(RAW_HIT_CMP);

        // Select top-5 spatial readings (filtering unambiguous-yo compliance) and rescore with LM.
        List<ScoredCandidate> scored = new ArrayList<>(TOP_SPATIAL + 4);
        int taken = 0;
        for (int i = 0; i < mergedSpatial.size() && taken < TOP_SPATIAL; i++) {
            RawHit h = mergedSpatial.get(i);
            String word = h.fromPersonal ? personal.words[h.wordIdx] : model.text(h.wordIdx);
            if (!isAllowedYoCandidate(word, lower, taps, allowAutoYo)) continue;
            int wIdx = h.fromPersonal ? -1 : h.wordIdx;
            double lm = h.fromPersonal
                ? personalBackedOffLM(personal.uniCosts[h.wordIdx], prev2, prev1, trigrams)
                : model.languageCost(prev2, prev1, wIdx, trigrams);
            double total = h.spatialCost + lmWeight * lm;
            scored.add(new ScoredCandidate(word, wIdx, h.spatialCost, lm, total, h.edits, false, h.fromPersonal));
            taken++;
        }

        // 2. Missed-space 2-word split hypotheses (omitted space + mistapped space).
        ScoredCandidate bestSplit = findBestTwoWordSplit(lower, taps, prev2, prev1, trigrams, allowAutoYo);
        if (bestSplit != null) {
            scored.add(bestSplit);
        }

        scored.sort(SCORED_CMP);

        // Pick best non-literal candidate.
        ScoredCandidate best = null;
        for (int i = 0; i < scored.size(); i++) {
            ScoredCandidate sc = scored.get(i);
            if (!sc.word.equals(lower)) {
                best = sc;
                break;
            }
        }

        if (best != null) {
            double margin = literalTotal - best.totalCost;
            double requiredMargin;
            if (!literalKnown) {
                requiredMargin = UNKNOWN_MARGIN;
            } else if (!best.isSplit && qualifiesForH1Relaxation(raw, lower, litWordIdx, literalSpatial, literalLM,
                    best, taps, prev2, prev1, trigrams)) {
                requiredMargin = H1_VALID_MARGIN;
            } else {
                requiredMargin = VALID_MARGIN;
            }
            if (margin >= requiredMargin) {
                return new Decision(best.word, literalKnown, literalTotal, margin, scored);
            }
            // 2b. Unambiguous 1-edit (omission/insertion/transposition) fallback for unknown words of length >= 6
            // whose dictionary match lies in the lower-frequency tail of hextm (where EDIT_COST=7.0 would
            // otherwise prevent auto-correction against oovUnigramCost even with zero ambiguity).
            if (!literalKnown && lower.length() >= 6
                    && qualifiesForUnambiguousLongOovEdit(lower, literalSpatial, best, scored)) {
                return new Decision(best.word, false, literalTotal, margin, scored);
            }
        }

        // 3. Unknown-word unambiguous 1-substitution spelling fallback (e.g., "definately", "seperate", "извените")
        if (!literalKnown && lower.length() >= 5) {
            ScoredCandidate spelling = findSpellingSubstitutionFallback(lower, taps, prev2, prev1, trigrams, allowAutoYo);
            if (spelling != null) {
                List<ScoredCandidate> withSpell = new ArrayList<>(scored.size() + 1);
                withSpell.add(spelling);
                withSpell.addAll(scored);
                return new Decision(spelling.word, false, literalTotal, literalTotal - spelling.totalCost, withSpell);
            }
        }

        // 4. Multi-word run-together fallback ONLY for unknown strings of length >= 5.
        if (!literalKnown && lower.length() >= 5) {
            ScoredCandidate multi = findMultiWordRunTogether(lower, taps, prev2, prev1, trigrams, allowAutoYo);
            if (multi != null) {
                List<ScoredCandidate> withMulti = new ArrayList<>(scored.size() + 1);
                withMulti.add(multi);
                withMulti.addAll(scored);
                return new Decision(multi.word, false, literalTotal, literalTotal - multi.totalCost, withMulti);
            }
        }

        double bestMargin = best != null ? (literalTotal - best.totalCost) : 0.0;
        return new Decision(null, literalKnown, literalTotal, bestMargin, scored);
    }

    /**
     * Checks whether a space bar tap between {@code first} and {@code second} was a mistapped letter
     * or accidental extra space inside a single word.
     *
     * @param reach maximum spatial cost (in nats) for {@code spaceTap} to match a letter key
     *              (pass {@code <= 0} to use {@link #DEFAULT_MERGE_REACH}).
     * @return merged lowercase word, or {@code null} if the two words should remain separate.
     */
    public String merge(String first, List<Tap> firstTaps, Tap spaceTap, double reach,
                        String second, List<Tap> secondTaps, int prev2, int prev1,
                        TrigramModel trigrams, boolean firstValid, boolean secondValid) {
        if (first == null || second == null || first.isEmpty() || second.isEmpty()
                || firstTaps == null || secondTaps == null || spaceTap == null) {
            return null;
        }
        String firstLow = first.toLowerCase(Locale.ROOT);
        String secondLow = second.toLowerCase(Locale.ROOT);
        if (firstTaps.size() != firstLow.length() || secondTaps.size() != secondLow.length()) {
            return null;
        }

        double maxReach = reach > 0.0 ? reach : DEFAULT_MERGE_REACH;
        ScoredCandidate bestMerged = null;

        // Hypothesis 1: spaceTap replaced a letter key within reach.
        int[] reachableChoices = sortedChoices(spaceTap.cost, maxReach);
        if (reachableChoices.length > 0) {
            Tap letterSpaceTap = new Tap(spaceTap.cost, reachableChoices, spaceTap.belowLetters,
                spaceTap.missedSpaceCost, spaceTap.spaceCost, spaceTap.barCost, 0);
            List<Tap> combined = new ArrayList<>(firstTaps.size() + 1 + secondTaps.size());
            combined.addAll(firstTaps);
            combined.add(letterSpaceTap);
            combined.addAll(secondTaps);
            List<RawHit> hits = beamSearch(modelView, combined, 0, combined.size(), 0, joinInsertCost, false);
            for (int i = 0; i < Math.min(hits.size(), TOP_SPATIAL); i++) {
                RawHit h = hits.get(i);
                if (model.isBlocked(h.wordIdx)) continue;
                String w = model.text(h.wordIdx);
                if (model.isRussian() && w.indexOf('ё') >= 0 && firstLow.indexOf('ё') < 0 && secondLow.indexOf('ё') < 0) {
                    continue;
                }
                double lm = model.languageCost(prev2, prev1, h.wordIdx, trigrams);
                double total = h.spatialCost + lmWeight * lm;
                if (bestMerged == null || total < bestMerged.totalCost) {
                    bestMerged = new ScoredCandidate(w, h.wordIdx, h.spatialCost, lm, total, 0, false, false);
                }
            }
        }

        // Hypothesis 2: accidental extra space (no missing letter).
        List<Tap> dropped = new ArrayList<>(firstTaps.size() + secondTaps.size());
        dropped.addAll(firstTaps);
        dropped.addAll(secondTaps);
        List<RawHit> droppedHits = beamSearch(modelView, dropped, 0, dropped.size(), 0, joinInsertCost, false);
        for (int i = 0; i < Math.min(droppedHits.size(), TOP_SPATIAL); i++) {
            RawHit h = droppedHits.get(i);
            if (model.isBlocked(h.wordIdx)) continue;
            String w = model.text(h.wordIdx);
            if (model.isRussian() && w.indexOf('ё') >= 0 && firstLow.indexOf('ё') < 0 && secondLow.indexOf('ё') < 0) {
                continue;
            }
            double spatial = h.spatialCost + EDIT_COST;
            double lm = model.languageCost(prev2, prev1, h.wordIdx, trigrams);
            double total = spatial + lmWeight * lm;
            if (bestMerged == null || total < bestMerged.totalCost) {
                bestMerged = new ScoredCandidate(w, h.wordIdx, spatial, lm, total, 1, false, false);
            }
        }

        if (bestMerged == null) return null;

        int firstIdx = model.indexOf(firstLow);
        int secondIdx = model.indexOf(secondLow);
        double barPenalty = Double.isFinite(spaceTap.barCost) ? spaceTap.barCost : 0.0;
        double sepSpatial = literalSpatialCost(firstLow, firstTaps) + barPenalty
            + literalSpatialCost(secondLow, secondTaps);
        double lm1 = lmCostForWord(firstLow, firstIdx, firstValid, prev2, prev1, trigrams, null, null);
        double lm2 = lmCostForWord(secondLow, secondIdx, secondValid, prev1, firstIdx, trigrams, null, null);
        double separateTotal = sepSpatial + lmWeight * (lm1 + lm2);

        double requiredMargin;
        if (firstValid && secondValid) {
            boolean paired = firstIdx >= 0 && secondIdx >= 0 && model.hasPair(firstIdx, secondIdx);
            requiredMargin = paired ? 9.0 : VALID_MARGIN;
        } else if (firstValid || secondValid) {
            requiredMargin = 3.0;
        } else {
            requiredMargin = UNKNOWN_MARGIN;
        }

        return (separateTotal - bestMerged.totalCost >= requiredMargin) ? bestMerged.word : null;
    }

    /** Baseline confirmation check for AdaptiveTouch (verifies unshifted taps support replacing with candidate). */
    public boolean replaces(String candidate, String typed, List<Tap> baselineTaps,
                            int prev2, int prev1, TrigramModel trigrams) {
        return replaces(candidate, typed, baselineTaps, prev2, prev1, trigrams, null, null, false);
    }

    boolean replaces(String candidate, String typed, List<Tap> baselineTaps,
                     int prev2, int prev1, TrigramModel trigrams,
                     WordTable personalBase, WordTable personalAdded) {
        return replaces(candidate, typed, baselineTaps, prev2, prev1, trigrams,
            personalBase, personalAdded, false);
    }

    boolean replaces(String candidate, String typed, List<Tap> baselineTaps,
                     int prev2, int prev1, TrigramModel trigrams,
                     WordTable personalBase, WordTable personalAdded, boolean allowAutoYo) {
        if (candidate == null || typed == null || baselineTaps == null || baselineTaps.isEmpty()) {
            return false;
        }
        Decision d = decide(typed, typed, baselineTaps, prev2, prev1, trigrams,
            personalBase, personalAdded, allowAutoYo);
        return d.replacement != null && d.replacement.equals(candidate.toLowerCase(Locale.ROOT));
    }

    private boolean qualifiesForH1Relaxation(String rawTyped, String lower, int litWordIdx,
                                             double literalSpatial, double literalLM,
                                             ScoredCandidate cand, List<Tap> taps,
                                             int prev2, int prev1, TrigramModel trigrams) {
        // 1. Lowercase
        if (!rawTyped.equals(lower)) return false;
        // 2. Same-length 1-letter substitution (no edits, model word)
        if (cand.edits != 0 || cand.wordIdx < 0 || cand.word.length() != lower.length()) return false;
        if (taps.size() != lower.length()) return false;

        int diffIdx = -1;
        for (int i = 0; i < lower.length(); i++) {
            if (lower.charAt(i) != cand.word.charAt(i)) {
                if (diffIdx >= 0) return false;
                diffIdx = i;
            }
        }
        if (diffIdx < 0) return false;

        // 3. Non-center tap at the substituted position
        int litCode = model.code(lower.charAt(diffIdx));
        if (litCode <= 0) return false;
        double litTapCost = taps.get(diffIdx).costOf(litCode);
        if (litTapCost < NON_CENTER_TAP_COST) return false;

        // 4. Explicit bigram/trigram backing
        if (prev1 < 0) return false;
        boolean hasBacking = model.hasPair(prev1, cand.wordIdx)
            || (trigrams != null && prev2 >= 0 && trigrams.hasTrigram(model, prev2, prev1, cand.wordIdx));
        if (!hasBacking) return false;

        // 5. >= 3.0 nats LM gain
        double lmGain = literalLM - cand.lmCost;
        if (lmGain < H1_MIN_LM_GAIN) return false;

        // 6. Spatial disadvantage <= 1.5 nats
        double spatialDisadvantage = cand.spatialCost - literalSpatial;
        return spatialDisadvantage <= H1_MAX_SPATIAL_DISADVANTAGE;
    }

    private ScoredCandidate findBestTwoWordSplit(String lower, List<Tap> taps,
                                                 int prev2, int prev1, TrigramModel trigrams,
                                                 boolean allowAutoYo) {
        int n = taps.size();
        if (n < 3) return null;

        List<List<RawHit>> leftByLen = beamSearchAllPrefixes(modelView, taps, joinInsertCost);
        ScoredCandidate best = null;

        // Type A: omitted space between taps[0..k-1] and taps[k..n-1]
        for (int k = 1; k <= n - 1; k++) {
            List<RawHit> lefts = leftByLen.get(k);
            if (lefts.isEmpty()) continue;
            List<RawHit> rights = beamSearch(modelView, taps, k, n, 0, joinInsertCost, false);
            if (rights.isEmpty()) continue;
            double splitPenalty = taps.get(k - 1).missedSpaceCost;
            best = evaluateSplitPairs(lefts, rights, splitPenalty, lower, taps, prev2, prev1,
                trigrams, allowAutoYo, best);
        }

        // Type B: tap[k] was a mistapped spacebar between taps[0..k-1] and taps[k+1..n-1]
        for (int k = 1; k <= n - 2; k++) {
            Tap mid = taps.get(k);
            double spaceTapCost = (model.isRussian() && !mid.belowLetters)
                ? Double.POSITIVE_INFINITY
                : mid.spaceCost;
            if (!Double.isFinite(spaceTapCost)) continue;
            List<RawHit> lefts = leftByLen.get(k);
            if (lefts.isEmpty()) continue;
            List<RawHit> rights = beamSearch(modelView, taps, k + 1, n, 0, joinInsertCost, false);
            if (rights.isEmpty()) continue;
            best = evaluateSplitPairs(lefts, rights, spaceTapCost, lower, taps, prev2, prev1,
                trigrams, allowAutoYo, best);
        }

        return best;
    }

    private ScoredCandidate evaluateSplitPairs(List<RawHit> lefts, List<RawHit> rights,
                                               double splitPenalty, String lower, List<Tap> taps,
                                               int prev2, int prev1, TrigramModel trigrams,
                                               boolean allowAutoYo, ScoredCandidate currentBest) {
        int lLimit = Math.min(lefts.size(), 3);
        int rLimit = Math.min(rights.size(), 3);
        ScoredCandidate best = currentBest;
        for (int li = 0; li < lLimit; li++) {
            RawHit lh = lefts.get(li);
            if (model.isBlocked(lh.wordIdx)) continue;
            int lLen = model.length(lh.wordIdx);
            double lm1 = model.languageCost(prev2, prev1, lh.wordIdx, trigrams);
            for (int ri = 0; ri < rLimit; ri++) {
                RawHit rh = rights.get(ri);
                if (model.isBlocked(rh.wordIdx)) continue;
                int rLen = model.length(rh.wordIdx);
                if (lLen == 1 && rLen == 1) continue;
                double lm2 = model.languageCost(prev1, lh.wordIdx, rh.wordIdx, trigrams);
                double spatial = lh.spatialCost + rh.spatialCost + splitPenalty;
                double lm = lm1 + lm2;
                double total = spatial + lmWeight * lm;
                if (best != null && total >= best.totalCost) continue;
                String combined = model.text(lh.wordIdx) + " " + model.text(rh.wordIdx);
                if (!isAllowedYoCandidate(combined, lower, taps, allowAutoYo)) continue;
                best = new ScoredCandidate(combined, -1, spatial, lm, total, 0, true, false);
            }
        }
        return best;
    }

    /** Exact-character Viterbi segmentation fallback for unknown run-together strings (length >= 5). */
    private ScoredCandidate findMultiWordRunTogether(String lower, List<Tap> taps,
                                                     int prev2, int prev1, TrigramModel trigrams,
                                                     boolean allowAutoYo) {
        int n = lower.length();
        double[] dpScore = new double[n + 1];
        double[] dpLmSum = new double[n + 1];
        int[] dpPrevPos = new int[n + 1];
        int[] dpWordIdx = new int[n + 1];
        int[] dpPrevWordIdx = new int[n + 1];
        int[] dpCount = new int[n + 1];
        int[] dpSingleCount = new int[n + 1];
        int[] dpMaxLen = new int[n + 1];
        Arrays.fill(dpScore, Double.POSITIVE_INFINITY);
        Arrays.fill(dpWordIdx, -1);
        Arrays.fill(dpPrevWordIdx, -1);
        dpScore[0] = 0.0;
        dpWordIdx[0] = prev1;
        dpPrevWordIdx[0] = prev2;

        for (int i = 0; i < n; i++) {
            if (!Double.isFinite(dpScore[i])) continue;
            int lo = 0;
            int hi = model.wordCount();
            for (int j = i; j < n; j++) {
                int c = model.code(lower.charAt(j));
                if (c <= 0) break;
                long range = model.narrow(lo, hi, j - i, c);
                if (range == 0L) break;
                lo = (int) (range >>> 32);
                hi = (int) range;
                int wIdx = model.exactWord(lo, hi, j - i + 1);
                if (wIdx < 0 || model.isBlocked(wIdx)) continue;
                if (model.unigramCost(wIdx) > 11.5) continue;
                int wLen = j - i + 1;
                int nextSingles = dpSingleCount[i] + (wLen == 1 ? 1 : 0);
                if (nextSingles > 1) continue;
                double lm = model.languageCost(dpPrevWordIdx[i], dpWordIdx[i], wIdx, trigrams);
                double nextScore = dpScore[i] + lm + 0.5;
                int end = j + 1;
                if (nextScore < dpScore[end]) {
                    dpScore[end] = nextScore;
                    dpLmSum[end] = dpLmSum[i] + lm;
                    dpPrevPos[end] = i;
                    dpWordIdx[end] = wIdx;
                    dpPrevWordIdx[end] = dpWordIdx[i];
                    dpCount[end] = dpCount[i] + 1;
                    dpSingleCount[end] = nextSingles;
                    dpMaxLen[end] = Math.max(dpMaxLen[i], wLen);
                }
            }
        }

        if (!Double.isFinite(dpScore[n]) || dpCount[n] < 2) return null;
        double avgLm = dpLmSum[n] / dpCount[n];
        if (avgLm > 9.5) return null;
        if (dpMaxLen[n] < 3 && avgLm > 8.5) return null;

        List<String> parts = new ArrayList<>(dpCount[n]);
        int cur = n;
        while (cur > 0) {
            parts.add(model.text(dpWordIdx[cur]));
            cur = dpPrevPos[cur];
        }
        Collections.reverse(parts);
        StringBuilder sb = new StringBuilder(n + parts.size());
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(' ');
            sb.append(parts.get(i));
        }
        String phrase = sb.toString();
        if (!isAllowedYoCandidate(phrase, lower, taps, allowAutoYo)) return null;

        double splitSpatial = (parts.size() - 1) * DEFAULT_MISSED_SPACE_COST;
        double total = splitSpatial + lmWeight * dpLmSum[n];
        return new ScoredCandidate(phrase, -1, splitSpatial, dpLmSum[n], total, 0, true, false);
    }

    /**
     * Checks whether {@code best} is an unambiguous single-edit (omission, insertion, or transposition)
     * match for a long unknown token ({@code len >= 6}), preventing high-tail unigram costs in
     * {@code hextm} from blocking obvious fixes like {@code "нейронкй" -> "нейронкой"}.
     */
    private boolean qualifiesForUnambiguousLongOovEdit(String lower, double literalSpatial,
                                                       ScoredCandidate best,
                                                       List<ScoredCandidate> scored) {
        if (best.isSplit || best.edits != 1) return false;
        if (best.word.length() < 6) return false;
        // Compare spatial delta relative to literalSpatial so realistic off-center human taps across
        // 6+ letters do not inflate the edit penalty (pure 1-char omission/insertion has delta == EDIT_COST).
        if ((best.spatialCost - literalSpatial) > EDIT_COST + 1.5) return false;
        // Preserve leading character (or allow leading adjacent transposition) to avoid wild guesses.
        boolean leadOk = best.word.charAt(0) == lower.charAt(0)
            || (best.word.length() == lower.length()
                && best.word.charAt(0) == lower.charAt(1)
                && best.word.charAt(1) == lower.charAt(0));
        if (!leadOk) return false;
        // Require strict unambiguity against any runner-up non-literal candidate
        // (ignoring pure hyphen/apostrophe spelling variants of the same winner, e.g. вайбкодинг / вайб-кодинг).
        String bestCompact = stripJoins(best.word);
        for (int i = 0; i < scored.size(); i++) {
            ScoredCandidate other = scored.get(i);
            if (other == best || other.word.equals(lower) || other.word.equals(best.word)) continue;
            if (!other.isSplit && stripJoins(other.word).equals(bestCompact)) continue;
            if ((other.totalCost - best.totalCost) < 3.5) return false;
            break;
        }
        return true;
    }

    private static String stripJoins(String s) {
        if (s.indexOf('-') < 0 && s.indexOf('\'') < 0) return s;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '-' && c != '\'') sb.append(c);
        }
        return sb.toString();
    }

    /**
     * Unambiguous single-character spelling-error fallback for unknown words of length >= 5
     * when spatial search found no replacement (handles cognitive typos like "definately" ->
     * "definitely", "seperate" -> "separate", "извените" -> "извините").
     */
    private ScoredCandidate findSpellingSubstitutionFallback(String lower, List<Tap> taps,
                                                             int prev2, int prev1,
                                                             TrigramModel trigrams,
                                                             boolean allowAutoYo) {
        int n = lower.length();
        int[] codes = new int[n];
        for (int i = 0; i < n; i++) {
            int c = model.code(lower.charAt(i));
            if (c <= 0) return null;
            codes[i] = c;
        }
        int[] prefixLo = new int[n + 1];
        int[] prefixHi = new int[n + 1];
        prefixLo[0] = 0;
        prefixHi[0] = model.wordCount();
        for (int i = 0; i < n; i++) {
            if (prefixLo[i] >= prefixHi[i]) {
                prefixLo[i + 1] = 0;
                prefixHi[i + 1] = 0;
            } else {
                long r = model.narrow(prefixLo[i], prefixHi[i], i, codes[i]);
                if (r == 0L) {
                    prefixLo[i + 1] = 0;
                    prefixHi[i + 1] = 0;
                } else {
                    prefixLo[i + 1] = (int) (r >>> 32);
                    prefixHi[i + 1] = (int) r;
                }
            }
        }

        int joinCode = model.joinCode();
        int bestIdx = -1;
        String bestWord = null;
        double bestLm = Double.POSITIVE_INFINITY;
        double secondLm = Double.POSITIVE_INFINITY;

        // Only substitute interior or trailing letters (index >= 1) to avoid wild first-letter guesses.
        for (int pos = 1; pos < n; pos++) {
            int pLo = prefixLo[pos];
            int pHi = prefixHi[pos];
            if (pLo >= pHi) break;
            int scan = pLo;
            if (scan < pHi && model.length(scan) == pos) scan++;
            while (scan < pHi) {
                int altCode = model.byteAt(scan, pos);
                int endScan = model.upperBoundAtDepth(scan, pHi, pos, altCode);
                if (altCode != codes[pos] && altCode != joinCode) {
                    int lo = scan, hi = endScan;
                    boolean ok = true;
                    for (int k = pos + 1; k < n; k++) {
                        long r = model.narrow(lo, hi, k, codes[k]);
                        if (r == 0L) { ok = false; break; }
                        lo = (int) (r >>> 32);
                        hi = (int) r;
                    }
                    if (ok) {
                        int wIdx = model.exactWord(lo, hi, n);
                        if (wIdx >= 0 && !model.isBlocked(wIdx) && wIdx != bestIdx) {
                            String w = model.text(wIdx);
                            if (isAllowedYoCandidate(w, lower, taps, allowAutoYo)) {
                                double lm = model.languageCost(prev2, prev1, wIdx, trigrams);
                                if (lm < bestLm) {
                                    secondLm = bestLm;
                                    bestLm = lm;
                                    bestIdx = wIdx;
                                    bestWord = w;
                                } else if (lm < secondLm) {
                                    secondLm = lm;
                                }
                            }
                        }
                    }
                }
                scan = endScan;
            }
        }

        if (bestIdx < 0 || bestLm > 12.5) return null;
        if (Double.isFinite(secondLm) && (secondLm - bestLm) < 2.0) return null;
        double sp = MAX_TAP_COST;
        return new ScoredCandidate(bestWord, bestIdx, sp, bestLm, sp + lmWeight * bestLm, 1, false, false);
    }

    private List<RawHit> beamSearch(LexiconView lex, List<Tap> taps, int from, int to,
                                    int maxEdits, double joinCost, boolean fromPersonal) {
        int n = to - from;
        if (n <= 0 || lex.size() == 0) return Collections.emptyList();

        ArrayList<BeamState> cur = new ArrayList<>(BEAM_WIDTH);
        ArrayList<BeamState> next = new ArrayList<>(BEAM_WIDTH * 4);
        ArrayList<BeamState> next2 = new ArrayList<>(BEAM_WIDTH * 2);
        cur.add(new BeamState(0, lex.size(), 0, 0, 0.0));

        int joinCode = model.joinCode();
        boolean allowJoin = joinCode > 0 && Double.isFinite(joinCost);

        for (int step = 0; step < n; step++) {
            pruneBeam(cur);
            if (cur.isEmpty()) {
                ArrayList<BeamState> tmp = cur;
                cur = next;
                next = next2;
                next2 = tmp;
                next2.clear();
                continue;
            }
            Tap tap = taps.get(from + step);
            Tap nextTap = (step + 1 < n) ? taps.get(from + step + 1) : null;
            int[] choices = tap.choices;

            for (int si = 0; si < cur.size(); si++) {
                BeamState s = cur.get(si);

                // 1. Standard letter match
                for (int ci = 0; ci < choices.length; ci++) {
                    int c = choices[ci];
                    long r = lex.narrow(s.lo, s.hi, s.depth, c);
                    if (r != 0L) {
                        next.add(new BeamState((int) (r >>> 32), (int) r, s.depth + 1, s.edits,
                            s.cost + tap.cost[c]));
                    }
                }

                // 2. Implicit join character (apostrophe in EN, hyphen in RU)
                if (allowJoin && step > 0) {
                    long jr = lex.narrow(s.lo, s.hi, s.depth, joinCode);
                    if (jr != 0L) {
                        int jLo = (int) (jr >>> 32);
                        int jHi = (int) jr;
                        double jCost = s.cost + joinCost;
                        for (int ci = 0; ci < choices.length; ci++) {
                            int c = choices[ci];
                            long r = lex.narrow(jLo, jHi, s.depth + 1, c);
                            if (r != 0L) {
                                next.add(new BeamState((int) (r >>> 32), (int) r, s.depth + 2, s.edits,
                                    jCost + tap.cost[c]));
                            }
                        }
                    }
                }

                // 3. Single-edit operations (insertion, transposition, omission)
                if (s.edits < maxEdits) {
                    // 3a. Insertion (skip extra tap)
                    if (n >= 3) {
                        next.add(new BeamState(s.lo, s.hi, s.depth, s.edits + 1, s.cost + EDIT_COST));
                    }

                    // 3b. Adjacent transposition (swap step and step + 1)
                    if (nextTap != null && n >= 2) {
                        int[] nextChoices = nextTap.choices;
                        double baseSwapCost = s.cost + TRANSPOSITION_COST;
                        for (int i1 = 0; i1 < nextChoices.length; i1++) {
                            int c1 = nextChoices[i1];
                            long r1 = lex.narrow(s.lo, s.hi, s.depth, c1);
                            if (r1 == 0L) continue;
                            int r1Lo = (int) (r1 >>> 32);
                            int r1Hi = (int) r1;
                            double cost1 = baseSwapCost + nextTap.cost[c1];
                            for (int i2 = 0; i2 < choices.length; i2++) {
                                int c2 = choices[i2];
                                if (c1 == c2) continue;
                                long r2 = lex.narrow(r1Lo, r1Hi, s.depth + 1, c2);
                                if (r2 != 0L) {
                                    next2.add(new BeamState((int) (r2 >>> 32), (int) r2, s.depth + 2,
                                        s.edits + 1, cost1 + tap.cost[c2]));
                                }
                            }
                        }
                    }

                    // 3c. Omission (insert one skipped letter before current tap)
                    if (n >= 3) {
                        int pos = s.lo;
                        if (pos < s.hi && lex.length(pos) == s.depth) pos++;
                        double omBaseCost = s.cost + EDIT_COST;
                        while (pos < s.hi) {
                            int omCode = lex.byteAt(pos, s.depth);
                            int endPos = lex.upperBoundAtDepth(pos, s.hi, s.depth, omCode);
                            if (omCode != joinCode) {
                                for (int ci = 0; ci < choices.length; ci++) {
                                    int c = choices[ci];
                                    long r = lex.narrow(pos, endPos, s.depth + 1, c);
                                    if (r != 0L) {
                                        next.add(new BeamState((int) (r >>> 32), (int) r, s.depth + 2,
                                            s.edits + 1, omBaseCost + tap.cost[c]));
                                    }
                                }
                            }
                            pos = endPos;
                        }
                    }
                }
            }

            cur.clear();
            ArrayList<BeamState> tmp = cur;
            cur = next;
            next = next2;
            next2 = tmp;
        }

        pruneBeam(cur);
        if (cur.isEmpty()) return Collections.emptyList();

        Map<Integer, RawHit> bestByWord = new HashMap<>();
        for (int si = 0; si < cur.size(); si++) {
            BeamState s = cur.get(si);
            int w = lex.exactWord(s.lo, s.hi, s.depth);
            if (w >= 0 && !(n >= 2 && s.depth < 2)) {
                recordHit(bestByWord, w, s.cost, s.edits, lex.tieBreakUni(w), fromPersonal);
            }
            // Trailing omission (skipped final letter)
            if (s.edits < maxEdits && n >= 3) {
                int pos = s.lo;
                if (pos < s.hi && lex.length(pos) == s.depth) pos++;
                double omCost = s.cost + EDIT_COST;
                while (pos < s.hi) {
                    int omCode = lex.byteAt(pos, s.depth);
                    int endPos = lex.upperBoundAtDepth(pos, s.hi, s.depth, omCode);
                    if (omCode != joinCode && lex.length(pos) == s.depth + 1) {
                        recordHit(bestByWord, pos, omCost, s.edits + 1, lex.tieBreakUni(pos), fromPersonal);
                    }
                    pos = endPos;
                }
            }
        }

        if (bestByWord.isEmpty()) return Collections.emptyList();
        List<RawHit> hits = new ArrayList<>(bestByWord.values());
        hits.sort(RAW_HIT_CMP);
        return hits;
    }

    /** Single edits=0 forward pass returning top completed words at each prefix length 1..n-1. */
    private List<List<RawHit>> beamSearchAllPrefixes(LexiconView lex, List<Tap> taps, double joinCost) {
        int n = taps.size();
        List<List<RawHit>> result = new ArrayList<>(n);
        for (int i = 0; i < n; i++) result.add(Collections.emptyList());
        if (n < 2 || lex.size() == 0) return result;

        ArrayList<BeamState> cur = new ArrayList<>(BEAM_WIDTH);
        ArrayList<BeamState> next = new ArrayList<>(BEAM_WIDTH * 4);
        cur.add(new BeamState(0, lex.size(), 0, 0, 0.0));

        int joinCode = model.joinCode();
        boolean allowJoin = joinCode > 0 && Double.isFinite(joinCost);

        for (int step = 0; step < n - 1; step++) {
            pruneBeam(cur);
            if (cur.isEmpty()) break;
            Tap tap = taps.get(step);
            int[] choices = tap.choices;

            for (int si = 0; si < cur.size(); si++) {
                BeamState s = cur.get(si);
                for (int ci = 0; ci < choices.length; ci++) {
                    int c = choices[ci];
                    long r = lex.narrow(s.lo, s.hi, s.depth, c);
                    if (r != 0L) {
                        next.add(new BeamState((int) (r >>> 32), (int) r, s.depth + 1, 0,
                            s.cost + tap.cost[c]));
                    }
                }
                if (allowJoin && step > 0) {
                    long jr = lex.narrow(s.lo, s.hi, s.depth, joinCode);
                    if (jr != 0L) {
                        int jLo = (int) (jr >>> 32);
                        int jHi = (int) jr;
                        double jCost = s.cost + joinCost;
                        for (int ci = 0; ci < choices.length; ci++) {
                            int c = choices[ci];
                            long r = lex.narrow(jLo, jHi, s.depth + 1, c);
                            if (r != 0L) {
                                next.add(new BeamState((int) (r >>> 32), (int) r, s.depth + 2, 0,
                                    jCost + tap.cost[c]));
                            }
                        }
                    }
                }
            }

            cur.clear();
            ArrayList<BeamState> tmp = cur;
            cur = next;
            next = tmp;

            pruneBeam(cur);
            if (cur.isEmpty()) break;

            Map<Integer, RawHit> prefixHits = null;
            for (int si = 0; si < cur.size(); si++) {
                BeamState s = cur.get(si);
                int w = lex.exactWord(s.lo, s.hi, s.depth);
                if (w >= 0) {
                    if (prefixHits == null) prefixHits = new HashMap<>();
                    recordHit(prefixHits, w, s.cost, 0, lex.tieBreakUni(w), false);
                }
            }
            if (prefixHits != null) {
                List<RawHit> list = new ArrayList<>(prefixHits.values());
                list.sort(RAW_HIT_CMP);
                result.set(step + 1, list);
            }
        }
        return result;
    }

    private static void recordHit(Map<Integer, RawHit> map, int wordIdx, double spatialCost,
                                  int edits, double tieUni, boolean fromPersonal) {
        Integer key = Integer.valueOf(wordIdx);
        RawHit prev = map.get(key);
        if (prev == null || spatialCost < prev.spatialCost
                || (spatialCost == prev.spatialCost && edits < prev.edits)) {
            map.put(key, new RawHit(wordIdx, spatialCost, edits, tieUni, fromPersonal));
        }
    }

    private static void pruneBeam(ArrayList<BeamState> beam) {
        int size = beam.size();
        if (size <= 1) return;
        beam.sort(BEAM_CMP);
        double cutoff = beam.get(0).cost + BEAM_PRUNE_SLACK;
        int kept = 0;
        for (int i = 0; i < size && kept < BEAM_WIDTH; i++) {
            BeamState cand = beam.get(i);
            if (cand.cost > cutoff) break;
            boolean dup = false;
            for (int j = 0; j < kept; j++) {
                if (beam.get(j).samePrefix(cand)) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                beam.set(kept++, cand);
            }
        }
        if (kept < size) {
            beam.subList(kept, size).clear();
        }
    }

    private boolean isAllowedYoCandidate(String candWord, String typedLower, List<Tap> taps,
                                         boolean allowAutoYo) {
        if (!model.isRussian() || candWord.indexOf('ё') < 0) return true;
        if (typedLower.indexOf('ё') >= 0) return true;
        int yoCode = model.code('ё');
        if (yoCode > 0) {
            for (int i = 0; i < taps.size(); i++) {
                if (taps.get(i).explicitCode == yoCode) return true;
            }
        }
        if (!allowAutoYo) return false;
        // Enforce unambiguous 'ё' only via ru.yo — never auto-convert homographs (все/всё, небо/нёбо, сел/сёл).
        int start = 0;
        int len = candWord.length();
        while (start < len) {
            int sp = candWord.indexOf(' ', start);
            int end = sp < 0 ? len : sp;
            String tok = candWord.substring(start, end);
            if (tok.indexOf('ё') >= 0) {
                String plain = tok.replace('ё', 'е');
                String unambig = model.restoreUnambiguousYo(plain);
                if (unambig == null || !unambig.equals(tok)) {
                    return false;
                }
            }
            start = end + 1;
        }
        return true;
    }

    private double literalSpatialCost(String lower, List<Tap> taps) {
        if (taps == null || taps.size() != lower.length()) return 0.0;
        double sum = 0.0;
        for (int i = 0; i < lower.length(); i++) {
            int code = model.code(lower.charAt(i));
            if (code <= 0) continue;
            double c = taps.get(i).costOf(code);
            if (Double.isFinite(c)) {
                sum += c;
            }
        }
        return sum;
    }

    private double lmCostForWord(String lower, int wordIdx, boolean known,
                                 int prev2, int prev1, TrigramModel trigrams,
                                 WordTable personalBase, WordTable personalAdded) {
        if (wordIdx >= 0) {
            return model.languageCost(prev2, prev1, wordIdx, trigrams);
        }
        int personalWeight = personalWeightOf(personalBase, personalAdded, lower);
        if (personalWeight > 0) {
            return personalBackedOffLM(PersonalLexicon.weightToUniCost(personalWeight), prev2, prev1, trigrams);
        }
        double uni = known ? VALID_ONLY_UNI_COST : model.oovUnigramCost();
        return personalBackedOffLM(uni, prev2, prev1, trigrams);
    }

    private static double personalBackedOffLM(double uniCost, int prev2, int prev1, TrigramModel trigrams) {
        double c = uniCost;
        if (prev1 >= 0) {
            c += TypingModel.BACKOFF_PENALTY;
            if (trigrams != null && prev2 >= 0) {
                c += TypingModel.BACKOFF_PENALTY;
            }
        }
        return c;
    }

    private PersonalLexicon resolvePersonal(WordTable base, WordTable added) {
        WordTable b = (base == null || base.isEmpty()) ? null : base;
        WordTable a = (added == null || added.isEmpty()) ? null : added;
        if (b == null && a == null) return null;
        PersonalSnapshot snap = personalCache;
        if (snap.base == b && snap.added == a) {
            return snap.lexicon;
        }
        synchronized (this) {
            snap = personalCache;
            if (snap.base == b && snap.added == a) {
                return snap.lexicon;
            }
            PersonalLexicon lex = PersonalLexicon.build(model, b, a);
            personalCache = new PersonalSnapshot(b, a, lex);
            return lex;
        }
    }

    static boolean personalContains(WordTable base, WordTable added, String lower) {
        return (base != null && base.contains(lower)) || (added != null && added.contains(lower));
    }

    private static int personalWeightOf(WordTable base, WordTable added, String lower) {
        int w1 = base != null ? base.weightOf(lower) : 0;
        int w2 = added != null ? added.weightOf(lower) : 0;
        return Math.max(w1, w2);
    }

    private static int[] sortedChoices(double[] cost, double maxCost) {
        int count = 0;
        for (int c = 1; c < cost.length; c++) {
            if (cost[c] <= maxCost) count++;
        }
        if (count == 0) return new int[0];
        int[] out = new int[count];
        int k = 0;
        for (int c = 1; c < cost.length; c++) {
            if (cost[c] <= maxCost) out[k++] = c;
        }
        // Insertion sort (count is small, typically <= 12)
        for (int i = 1; i < count; i++) {
            int key = out[i];
            double keyCost = cost[key];
            int j = i - 1;
            while (j >= 0 && (cost[out[j]] > keyCost || (cost[out[j]] == keyCost && out[j] > key))) {
                out[j + 1] = out[j];
                j--;
            }
            out[j + 1] = key;
        }
        return out;
    }
}
