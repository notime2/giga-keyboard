package com.dot.gigaime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Pure-Java-11 high-level orchestrator for spatial autocorrection, live strip suggestions,
 * Stage-2 trigram + retroactive {@code t-1} repair, unambiguous-only {@code ё} restoration,
 * context tokenization, and per-session undo suppression.
 * Zero android.* dependencies; thread-safe.
 */
public final class AutocorrectEngine {
    public static final int CONTEXT_WINDOW = 64;
    public static final int MAX_STRIP_SUGGESTIONS = 3;
    // Both are below even the unknown-word edit margin. The bonus only breaks
    // ties between already permitted edits, never changes the margin itself.
    private static final double REPLACEMENT_BONUS = 0.6;
    private static final double SUGGESTION_BONUS = 1.0;
    private static final int AUTO_CAPITAL_MIN_PERCENT = 95;
    private static final int SUPPRESSION_CAPACITY = 32;

    private static final class Slot {
        final TypingModel model;
        final TrigramModel trigrams;
        final SpatialDecoder decoder;

        Slot(TypingModel model, TrigramModel trigrams) {
            this.model = model;
            this.trigrams = (model != null && trigrams != null && trigrams.matches(model)) ? trigrams : null;
            this.decoder = model != null ? new SpatialDecoder(model) : null;
        }
    }

    public static final class SuggestionResult {
        public final List<String> suggestions;
        public final boolean willReplaceOnSpace;
        public final String primaryReplacement;

        public SuggestionResult(List<String> suggestions, boolean willReplaceOnSpace, String primaryReplacement) {
            this.suggestions = suggestions == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(suggestions));
            this.willReplaceOnSpace = willReplaceOnSpace;
            this.primaryReplacement = primaryReplacement;
        }
    }

    public static final class BoundaryDecision {
        public final String replacement;
        public final List<String> stripSuggestions;
        public final List<RetroactiveRepair.Candidate> retroCandidates;
        public final boolean usedUnambiguousYo;
        public final boolean baselineConfirmed;

        public BoundaryDecision(String replacement, List<String> stripSuggestions,
                                List<RetroactiveRepair.Candidate> retroCandidates,
                                boolean usedUnambiguousYo) {
            this(replacement, stripSuggestions, retroCandidates, usedUnambiguousYo, replacement != null);
        }

        public BoundaryDecision(String replacement, List<String> stripSuggestions,
                                List<RetroactiveRepair.Candidate> retroCandidates,
                                boolean usedUnambiguousYo, boolean baselineConfirmed) {
            this.replacement = replacement;
            this.stripSuggestions = stripSuggestions == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(stripSuggestions));
            this.retroCandidates = retroCandidates == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(retroCandidates));
            this.usedUnambiguousYo = usedUnambiguousYo;
            this.baselineConfirmed = baselineConfirmed;
        }
    }

    // Both views share the mapped vocabulary and n-grams. Publish them together
    // so a settings change also applies to a language still loading on the worker.
    private static final class Language {
        final Slot filtered, unfiltered;

        Language(TypingModel model, TrigramModel trigrams) {
            filtered = new Slot(model, trigrams);
            TypingModel open = model.withoutProfanityFilter();
            unfiltered = open == model ? filtered : new Slot(open, trigrams);
        }
    }

    private volatile Language ruLanguage, enLanguage;
    private volatile boolean filterProfanity = true;

    private final RetroactiveRepair.State ruState = new RetroactiveRepair.State();
    private final RetroactiveRepair.State enState = new RetroactiveRepair.State();

    private final String[] supFrom = new String[SUPPRESSION_CAPACITY];
    private final String[] supTo = new String[SUPPRESSION_CAPACITY];
    private int supHead;
    private int supCount;

    public AutocorrectEngine() {}

    public AutocorrectEngine(TypingModel ruModel, TrigramModel ruTrigrams,
                             TypingModel enModel, TrigramModel enTrigrams) {
        setRussianModel(ruModel, ruTrigrams);
        setEnglishModel(enModel, enTrigrams);
    }

    public void setRussianModel(TypingModel model, TrigramModel trigrams) {
        ruLanguage = model == null ? null : new Language(model, trigrams);
    }

    public void setEnglishModel(TypingModel model, TrigramModel trigrams) {
        enLanguage = model == null ? null : new Language(model, trigrams);
    }

    void setProfanityFilter(boolean enabled) {
        filterProfanity = enabled;
    }

    TypingModel.NeverSuggest swipeFilter(boolean russian) {
        Language language = russian ? ruLanguage : enLanguage;
        return language == null ? null : language.filtered.model.neverSuggest();
    }

    boolean filterProfanity() { return filterProfanity; }

    private Slot slot(boolean russian) {
        Language language = russian ? ruLanguage : enLanguage;
        if (language == null) return null;
        return filterProfanity ? language.filtered : language.unfiltered;
    }

    public TypingModel model(boolean russian) {
        Slot s = slot(russian);
        return s != null ? s.model : null;
    }

    public TrigramModel trigrams(boolean russian) {
        Slot s = slot(russian);
        return s != null ? s.trigrams : null;
    }

    public SpatialDecoder decoder(boolean russian) {
        Slot s = slot(russian);
        return s != null ? s.decoder : null;
    }

    public boolean isReady(boolean russian) {
        return model(russian) != null;
    }

    public RetroactiveRepair.State state(boolean russian) {
        return russian ? ruState : enState;
    }

    public SpatialDecoder.Tap scoreTap(boolean russian, SpatialDecoder.KeyGrid grid,
                                       double x, double y, boolean allowAutoYo) {
        SpatialDecoder dec = decoder(russian);
        return dec != null ? dec.score(grid, x, y, allowAutoYo) : null;
    }

    public SpatialDecoder.Tap scoreExplicitTap(boolean russian, char c) {
        SpatialDecoder dec = decoder(russian);
        return dec != null ? dec.scoreExplicit(c) : null;
    }

    /** Records a user-rejected correction pair so it is not re-applied during this session. */
    public synchronized void suppress(String typed, String replaced) {
        if (typed == null || replaced == null || typed.isEmpty() || replaced.isEmpty()) return;
        String f = typed.toLowerCase(Locale.ROOT);
        String t = replaced.toLowerCase(Locale.ROOT);
        if (!isSuppressedLocked(f, t)) {
            supFrom[supHead] = f;
            supTo[supHead] = t;
            supHead = (supHead + 1) % SUPPRESSION_CAPACITY;
            if (supCount < SUPPRESSION_CAPACITY) supCount++;
        }
        ruState.suppress(f, t);
        enState.suppress(f, t);
    }

    public synchronized boolean isSuppressed(String typed, String replaced) {
        if (typed == null || replaced == null || supCount == 0) return false;
        return isSuppressedLocked(typed.toLowerCase(Locale.ROOT), replaced.toLowerCase(Locale.ROOT));
    }

    public synchronized void clearSuppressions() {
        for (int i = 0; i < SUPPRESSION_CAPACITY; i++) {
            supFrom[i] = null;
            supTo[i] = null;
        }
        supHead = 0;
        supCount = 0;
    }

    private boolean isSuppressedLocked(String f, String t) {
        for (int i = 0; i < supCount; i++) {
            if (f.equals(supFrom[i]) && t.equals(supTo[i])) return true;
        }
        return false;
    }

    public SuggestionResult suggest(String rawTyped, List<SpatialDecoder.Tap> taps,
                                    String leftContext, boolean russian, boolean autoYo) {
        return suggest(rawTyped, taps, leftContext, russian, null, null, autoYo);
    }

    SuggestionResult suggest(String rawTyped, List<SpatialDecoder.Tap> taps,
                             String leftContext, boolean russian,
                             WordTable personalBase, WordTable personalAdded, boolean autoYo) {
        return suggest(rawTyped, taps, leftContext, russian, personalBase, personalAdded, autoYo, null);
    }

    SuggestionResult suggest(String rawTyped, List<SpatialDecoder.Tap> taps,
                             String leftContext, boolean russian,
                             WordTable personalBase, WordTable personalAdded, boolean autoYo, WordProfile profile) {
        return suggest(rawTyped, taps, leftContext, russian, personalBase, personalAdded, autoYo, null, profile);
    }

    SuggestionResult suggest(String rawTyped, List<SpatialDecoder.Tap> taps, String leftContext,
                             boolean russian, WordTable personalBase, WordTable personalAdded,
                             boolean autoYo, List<SpatialDecoder.Tap> baselineTaps, WordProfile profile) {
        BoundaryDecision decision = decideOnBoundary(rawTyped, taps, leftContext, russian,
            personalBase, personalAdded, autoYo, baselineTaps, profile);
        boolean willReplace = decision.replacement != null && decision.baselineConfirmed;
        return new SuggestionResult(decision.stripSuggestions, willReplace, willReplace ? decision.replacement : null);
    }

    public BoundaryDecision decideOnBoundary(String rawTyped, List<SpatialDecoder.Tap> taps,
                                             String leftContext, boolean russian, boolean autoYo,
                                             List<SpatialDecoder.Tap> baselineTapsForAdaptiveTouch) {
        return decideOnBoundary(rawTyped, taps, leftContext, russian, null, null, autoYo,
            baselineTapsForAdaptiveTouch);
    }

    BoundaryDecision decideOnBoundary(String rawTyped, List<SpatialDecoder.Tap> taps,
                                      String leftContext, boolean russian,
                                      WordTable personalBase, WordTable personalAdded,
                                      boolean autoYo,
                                      List<SpatialDecoder.Tap> baselineTapsForAdaptiveTouch) {
        return decideOnBoundary(rawTyped, taps, leftContext, russian, personalBase, personalAdded,
            autoYo, baselineTapsForAdaptiveTouch, null);
    }

    BoundaryDecision decideOnBoundary(String rawTyped, List<SpatialDecoder.Tap> taps,
                                      String leftContext, boolean russian,
                                      WordTable personalBase, WordTable personalAdded,
                                      boolean autoYo, List<SpatialDecoder.Tap> baselineTapsForAdaptiveTouch,
                                      WordProfile profile) {
        if (rawTyped == null || rawTyped.isEmpty()) {
            return new BoundaryDecision(null, Collections.emptyList(), Collections.emptyList(), false, false);
        }
        Slot slot = slot(russian);
        if (slot == null || slot.model == null) {
            return new BoundaryDecision(null, Collections.emptyList(), Collections.emptyList(), false, false);
        }
        TypingModel model = slot.model;
        TrigramModel trigrams = slot.trigrams;
        SpatialDecoder decoder = slot.decoder;

        // 1. Technical preceding context guard (URLs, emails, handles, flags, paths).
        if (TokenPolicy.hasTechnicalPrecedingContext(leftContext)) {
            return new BoundaryDecision(null, Collections.emptyList(), Collections.emptyList(), false, false);
        }

        // 2. Shifted-split check BEFORE camelCase skip ("laterMary" -> "later Mary", "потомМаша" -> "потом Маша").
        String shiftedSplit = TokenPolicy.tryShiftedSplit(rawTyped, model);
        if (shiftedSplit != null && profile != null && profile.suppressed(rawTyped, shiftedSplit)) {
            return manualChoice(rawTyped, shiftedSplit);
        }
        if (shiftedSplit != null && !isSuppressed(rawTyped, shiftedSplit)) {
            List<String> strip = new ArrayList<>(2);
            strip.add(shiftedSplit);
            strip.add(rawTyped);
            return new BoundaryDecision(shiftedSplit, strip, Collections.emptyList(), false, true);
        }

        // 3. Token policy skip guards (ALL-CAPS, camelCase, digits, domains, etc.).
        if (TokenPolicy.shouldSkipToken(rawTyped, leftContext)) {
            return new BoundaryDecision(null, Collections.emptyList(), Collections.emptyList(), false, false);
        }

        String lower = rawTyped.toLowerCase(Locale.ROOT).replace('\u2019', '\'');
        String[] prevTwo = extractPreviousTwoWords(leftContext, russian);
        int prev2 = prevTwo[0] == null ? -1 : model.indexOf(prevTwo[0]);
        int prev1 = prevTwo[1] == null ? -1 : model.indexOf(prevTwo[1]);
        boolean sentenceStart = isSentenceStart(leftContext);

        // 4. Single-letter tokens: never spatially replace; handle English "i" -> "I" via capitals table.
        if (lower.length() == 1) {
            if (!russian && "i".equals(rawTyped) && model.capitalPercent("i") >= 90) {
                if (profile != null && profile.suppressed("i", "I")) return manualChoice("i", "I");
                if (isSuppressed("i", "I")) {
                    return new BoundaryDecision(null, Collections.emptyList(), Collections.emptyList(), false, false);
                }
                List<String> strip = new ArrayList<>(2);
                strip.add("I");
                strip.add("i");
                return new BoundaryDecision("I", strip, Collections.emptyList(), false, true);
            }
            return new BoundaryDecision(null, Collections.emptyList(), Collections.emptyList(), false, false);
        }

        boolean isTitleCase = Character.isUpperCase(rawTyped.charAt(0))
            && lower.substring(1).equals(rawTyped.substring(1));
        boolean literalKnown = model.isKnownWord(lower)
            || SpatialDecoder.personalContains(personalBase, personalAdded, lower);
        boolean protectProperName = isTitleCase && !sentenceStart
            && taps != null && TokenPolicy.isExactCenterTaps(lower, taps, model);

        // 5. Spatial decoding when tap coordinates are present.
        SpatialDecoder.Decision sd = null;
        if (taps != null && !taps.isEmpty()) {
            sd = decoder.decide(lower, rawTyped, taps, prev2, prev1, trigrams,
                personalBase, personalAdded, autoYo);
        }

        String chosenLower = (sd != null && !protectProperName) ? sd.replacement : null;
        boolean usedUnambiguousYo = false;

        // 6. Enforce unambiguous-only 'ё' policy for Russian.
        if (russian) {
            if (chosenLower != null) {
                chosenLower = sanitizeYoReplacement(chosenLower, lower, taps, model, autoYo);
                if (lower.equals(chosenLower)) {
                    chosenLower = null;
                }
            }
            if (autoYo && !protectProperName) {
                String baseForYo = chosenLower != null ? chosenLower : lower;
                String restored = applyUnambiguousYo(baseForYo, model);
                if (restored != null && !restored.equals(baseForYo)) {
                    chosenLower = restored;
                    usedUnambiguousYo = true;
                }
            } else if (chosenLower != null && chosenLower.indexOf('ё') >= 0 && lower.indexOf('ё') < 0) {
                // Should never happen when autoYo == false, double-guarded.
                chosenLower = chosenLower.replace('ё', 'е');
                if (lower.equals(chosenLower)) chosenLower = null;
            }
        }

        // 7. Apply case preservation and high-confidence .capitals auto-capitalization.
        String replacement = null;
        if (chosenLower != null) {
            replacement = applyCaseAndCapitals(rawTyped, chosenLower, model);
        } else if (!protectProperName && rawTyped.equals(lower) && model.capitalPercent(lower) >= AUTO_CAPITAL_MIN_PERCENT) {
            String capped = Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
            if (!capped.equals(rawTyped)) {
                replacement = capped;
            }
        }

        // 8. A veto on the default edit keeps the literal. Do not silently substitute a runner-up.
        if (replacement != null && profile != null && profile.suppressed(rawTyped, replacement)) {
            return manualChoice(rawTyped, replacement);
        }
        if (replacement != null && (replacement.equals(rawTyped) || isSuppressed(rawTyped, replacement))) {
            replacement = null;
            usedUnambiguousYo = false;
        }

        // 9. Snapshot retroactive t-1 candidates when literal word is kept.
        List<RetroactiveRepair.Candidate> retroCandidates = Collections.emptyList();
        if (replacement == null && literalKnown && taps != null && taps.size() == lower.length()) {
            retroCandidates = RetroactiveRepair.snapshotTapCandidates(lower, taps, model);
        }

        // 10. AdaptiveTouch baseline confirmation check.
        boolean baselineConfirmed = false;
        if (replacement != null) {
            if (baselineTapsForAdaptiveTouch == null || baselineTapsForAdaptiveTouch.isEmpty()) {
                baselineConfirmed = true;
            } else if (chosenLower != null) {
                baselineConfirmed = decoder.replaces(chosenLower, lower, baselineTapsForAdaptiveTouch,
                    prev2, prev1, trigrams, personalBase, personalAdded, autoYo);
                if (!baselineConfirmed && usedUnambiguousYo) {
                    String plainChosen = chosenLower.replace('ё', 'е');
                    if (plainChosen.equals(lower)
                            || decoder.replaces(plainChosen, lower, baselineTapsForAdaptiveTouch,
                                prev2, prev1, trigrams, personalBase, personalAdded, false)) {
                        baselineConfirmed = true;
                    }
                }
            } else {
                // Pure capitalization change (e.g. "i'm" -> "I'm") does not depend on touch offset.
                baselineConfirmed = true;
            }
        }

        // 11. An alternative needs independent approval from the original taps as well.
        if (profile != null && baselineConfirmed && !literalKnown && !usedUnambiguousYo
                && sd != null && chosenLower != null && chosenLower.equals(sd.replacement)) {
            String preferred = preferredAlternative(sd, profile, lower);
            if (preferred != null && baselineTapsForAdaptiveTouch != null && !baselineTapsForAdaptiveTouch.isEmpty()) {
                SpatialDecoder.Decision baseline = decoder.decide(lower, baselineTapsForAdaptiveTouch,
                    prev2, prev1, trigrams, personalBase, personalAdded, autoYo);
                if (!preferred.equals(preferredAlternative(baseline, profile, lower))) preferred = null;
            }
            if (preferred != null && (!russian || (preferred.equals(sanitizeYoReplacement(preferred, lower, taps, model, autoYo))
                    && (!autoYo || applyUnambiguousYo(preferred, model) == null)))) {
                replacement = applyCaseAndCapitals(rawTyped, preferred, model);
                if (isSuppressed(rawTyped, replacement) || profile.suppressed(rawTyped, replacement)) {
                    return manualChoice(rawTyped, replacement);
                }
            }
        }
        List<String> strip = buildStripSuggestions(rawTyped, lower, replacement, sd, model, autoYo, russian, profile);
        return new BoundaryDecision(replacement, strip, retroCandidates, usedUnambiguousYo, baselineConfirmed);
    }

    private static BoundaryDecision manualChoice(String raw, String rejected) {
        List<String> strip = new ArrayList<>(2);
        strip.add(raw);
        strip.add(rejected);
        return new BoundaryDecision(null, strip, Collections.emptyList(), false, false);
    }

    private static String preferredAlternative(SpatialDecoder.Decision decision, WordProfile profile, String typed) {
        if (decision.literalKnown || decision.replacement == null || decision.margin < SpatialDecoder.UNKNOWN_MARGIN
                || decision.candidates.size() < 2) return null;
        SpatialDecoder.ScoredCandidate first = decision.candidates.get(0);
        if (first.isSplit || !first.word.equals(decision.replacement)) return null;
        String preferred = null;
        double best = first.totalCost - REPLACEMENT_BONUS * Math.max(profile.affinity(first.word),
            profile.correctionStrength(typed, first.word));
        for (int i = 1; i < decision.candidates.size(); i++) {
            SpatialDecoder.ScoredCandidate other = decision.candidates.get(i);
            if (other.totalCost - first.totalCost >= REPLACEMENT_BONUS) break;
            if (other.isSplit || other.edits != first.edits || other.word.length() != first.word.length()
                    || other.spatialCost > first.spatialCost + REPLACEMENT_BONUS
                    || decision.literalTotal - other.totalCost < SpatialDecoder.UNKNOWN_MARGIN) continue;
            double cost = other.totalCost - REPLACEMENT_BONUS * Math.max(profile.affinity(other.word),
                profile.correctionStrength(typed, other.word));
            if (cost < best) {
                best = cost;
                preferred = other.word;
            }
        }
        return preferred;
    }

    /**
     * Checks whether the previously committed word {@code prev} should be retroactively repaired
     * after committing {@code curWord}. Returns the case-preserved replacement or {@code null}.
     */
    public String checkRetroactive(RetroactiveRepair.FinishedWord prev, String curWord, boolean russian) {
        return checkRetroactive(prev, curWord, russian, false);
    }

    public String checkRetroactive(RetroactiveRepair.FinishedWord prev, String curWord,
                                   boolean russian, boolean autoYo) {
        Slot slot = slot(russian);
        if (slot == null || slot.model == null || prev == null || curWord == null || curWord.isEmpty()) {
            return null;
        }
        double lmWeight = slot.decoder.lmWeight();
        RetroactiveRepair.Candidate winner = RetroactiveRepair.chooseCandidate(
            prev, curWord, slot.model, slot.trigrams, lmWeight, state(russian));
        if (winner == null) return null;

        String chosenLower = winner.word;
        if (russian && autoYo) {
            String restored = slot.model.restoreUnambiguousYo(chosenLower);
            if (restored != null) chosenLower = restored;
        }
        String cased = RetroactiveRepair.preserveCase(prev.original, chosenLower);
        if (cased.equals(prev.original) || isSuppressed(prev.original, cased)) {
            return null;
        }
        return cased;
    }

    /**
     * Post-processes a lowercase swipe word candidate with unambiguous-only {@code ё} restoration
     * (when {@code russian && applyAutoYo}) and high-confidence {@code .capitals} capitalization
     * (when {@code applyCapitals && !capital && !allCaps}), then applies shift/CapsLock casing.
     */
    public String formatSwipeWord(String word, boolean russian, boolean capital, boolean allCaps,
                                  boolean applyCapitals, boolean applyAutoYo) {
        if (word == null || word.isEmpty()) return word;
        TypingModel model = model(russian);
        String out = word;
        if (russian && applyAutoYo && model != null) {
            String restored = applyUnambiguousYo(out, model);
            if (restored != null && !restored.equals(out) && !isSuppressed(out, restored)) {
                out = restored;
            }
        }
        if (allCaps) {
            return out.toUpperCase(Locale.ROOT);
        }
        if (capital) {
            return Character.toUpperCase(out.charAt(0)) + out.substring(1);
        }
        if (applyCapitals && model != null && model.capitalPercent(out) >= AUTO_CAPITAL_MIN_PERCENT) {
            String capped = Character.toUpperCase(out.charAt(0)) + out.substring(1);
            if (!isSuppressed(out, capped)) return capped;
        }
        return out;
    }

    /** Convenience wrapper for Space-bar mistap merging with suppression and case preservation. */
    String tryMergeOnSpace(String firstRaw, List<SpatialDecoder.Tap> firstTaps,
                           SpatialDecoder.Tap spaceTap, double reach,
                           String secondRaw, List<SpatialDecoder.Tap> secondTaps,
                           String leftContextBeforeFirst, boolean russian,
                           WordTable personalBase, WordTable personalAdded) {
        Slot slot = slot(russian);
        if (slot == null || slot.model == null || firstRaw == null || secondRaw == null) return null;
        if (TokenPolicy.shouldSkipToken(firstRaw, leftContextBeforeFirst)
                || TokenPolicy.shouldSkipToken(secondRaw, "")) {
            return null;
        }
        String firstLow = firstRaw.toLowerCase(Locale.ROOT);
        String secondLow = secondRaw.toLowerCase(Locale.ROOT);
        boolean firstValid = slot.model.isKnownWord(firstLow)
            || SpatialDecoder.personalContains(personalBase, personalAdded, firstLow);
        boolean secondValid = slot.model.isKnownWord(secondLow)
            || SpatialDecoder.personalContains(personalBase, personalAdded, secondLow);
        String[] prevTwo = extractPreviousTwoWords(leftContextBeforeFirst, russian);
        int prev2 = prevTwo[0] == null ? -1 : slot.model.indexOf(prevTwo[0]);
        int prev1 = prevTwo[1] == null ? -1 : slot.model.indexOf(prevTwo[1]);

        String merged = slot.decoder.merge(firstLow, firstTaps, spaceTap, reach,
            secondLow, secondTaps, prev2, prev1, slot.trigrams, firstValid, secondValid);
        if (merged == null) return null;
        String cased = RetroactiveRepair.preserveCase(firstRaw, merged);
        String combinedOriginal = firstRaw + " " + secondRaw;
        return isSuppressed(combinedOriginal, cased) ? null : cased;
    }

    /**
     * Extracts {@code [prev2, prev1]} lowercase words from {@code beforeCursor}, aligned with
     * {@code NextWordLexicon} tokenization (sentence/clause boundaries reset context, transparent
     * quotes/brackets are skipped, Cyrillic hyphens and English apostrophes are preserved).
     */
    public static String[] extractPreviousTwoWords(CharSequence beforeCursor, boolean russian) {
        String[] out = new String[]{null, null};
        if (beforeCursor == null || beforeCursor.length() == 0) return out;

        int len = beforeCursor.length();
        boolean fieldStart = len < CONTEXT_WINDOW;
        String prev2 = null;
        String prev1 = null;
        int i = 0;
        int end = 0;

        while (true) {
            while (i < len && isWhitespace(beforeCursor.charAt(i))) i++;
            if (hasNewline(beforeCursor, end, i)) {
                prev2 = null;
                prev1 = null;
            }
            if (i >= len) break;

            int s = i;
            char c = beforeCursor.charAt(i);
            if (Character.isLetter(c)) {
                i++;
                while (true) {
                    while (i < len && Character.isLetter(beforeCursor.charAt(i))) i++;
                    if (i + 1 < len && isJoinChar(beforeCursor.charAt(i))
                            && Character.isLetter(beforeCursor.charAt(i + 1))) {
                        i++;
                    } else {
                        break;
                    }
                }
            } else if (Character.isDigit(c)) {
                while (i < len && Character.isDigit(beforeCursor.charAt(i))) i++;
            } else {
                i++;
            }
            end = i;

            // Skip potentially truncated leading token when context window did not start at field start.
            if (s == 0 && !fieldStart) continue;

            if (i - s == 1 && isTransparentWrapper(c)) {
                continue;
            }

            String token = beforeCursor.subSequence(s, i).toString();
            String low = token.toLowerCase(Locale.ROOT).replace('\u2019', '\'');
            if (isValidLanguageWord(low, russian)) {
                prev2 = prev1;
                prev1 = low;
            } else {
                prev2 = null;
                prev1 = null;
            }
        }

        out[0] = prev2;
        out[1] = prev1;
        return out;
    }

    /** Returns {@code true} if {@code beforeCursor} is at the start of a field, line, or sentence. */
    public static boolean isSentenceStart(CharSequence beforeCursor) {
        if (beforeCursor == null || beforeCursor.length() == 0) return true;
        int i = beforeCursor.length() - 1;
        while (i >= 0) {
            char c = beforeCursor.charAt(i);
            if (c == '\n') return true;
            if (isWhitespace(c) || isTransparentWrapper(c)) {
                i--;
                continue;
            }
            return c == '.' || c == '!' || c == '?' || c == '\u2026';
        }
        return true;
    }

    private static String sanitizeYoReplacement(String candidate, String typedLower,
                                                List<SpatialDecoder.Tap> taps,
                                                TypingModel model, boolean autoYo) {
        if (candidate.indexOf('ё') < 0 || typedLower.indexOf('ё') >= 0) return candidate;
        int yoCode = model.code('ё');
        if (taps != null && yoCode > 0) {
            for (int i = 0; i < taps.size(); i++) {
                if (taps.get(i).explicitCode == yoCode) return candidate;
            }
        }
        if (!autoYo) return candidate.replace('ё', 'е');

        StringBuilder sb = new StringBuilder(candidate.length());
        int start = 0;
        int len = candidate.length();
        while (start < len) {
            if (start > 0) sb.append(' ');
            int sp = candidate.indexOf(' ', start);
            int end = sp < 0 ? len : sp;
            String tok = candidate.substring(start, end);
            if (tok.indexOf('ё') >= 0) {
                String plain = tok.replace('ё', 'е');
                String unambig = model.restoreUnambiguousYo(plain);
                sb.append((unambig != null && unambig.equals(tok)) ? tok : plain);
            } else {
                sb.append(tok);
            }
            start = end + 1;
        }
        return sb.toString();
    }

    private static String applyUnambiguousYo(String phrase, TypingModel model) {
        if (phrase == null || phrase.indexOf('е') < 0) return null;
        if (phrase.indexOf(' ') < 0) {
            return phrase.indexOf('ё') >= 0 ? null : model.restoreUnambiguousYo(phrase);
        }
        StringBuilder sb = new StringBuilder(phrase.length());
        boolean changed = false;
        int start = 0;
        int len = phrase.length();
        while (start < len) {
            if (start > 0) sb.append(' ');
            int sp = phrase.indexOf(' ', start);
            int end = sp < 0 ? len : sp;
            String tok = phrase.substring(start, end);
            if (tok.indexOf('е') >= 0 && tok.indexOf('ё') < 0) {
                String restored = model.restoreUnambiguousYo(tok);
                if (restored != null && !restored.equals(tok)) {
                    sb.append(restored);
                    changed = true;
                } else {
                    sb.append(tok);
                }
            } else {
                sb.append(tok);
            }
            start = end + 1;
        }
        return changed ? sb.toString() : null;
    }

    private static String applyCaseAndCapitals(String rawTyped, String chosenLower, TypingModel model) {
        if (chosenLower.indexOf(' ') < 0) {
            if (Character.isUpperCase(rawTyped.charAt(0))) {
                return RetroactiveRepair.preserveCase(rawTyped, chosenLower);
            }
            if (model.capitalPercent(chosenLower) >= AUTO_CAPITAL_MIN_PERCENT) {
                return Character.toUpperCase(chosenLower.charAt(0)) + chosenLower.substring(1);
            }
            return chosenLower;
        }

        // Multi-word split: preserve leading case on first token and apply .capitals per token.
        StringBuilder sb = new StringBuilder(chosenLower.length());
        int start = 0;
        int len = chosenLower.length();
        boolean firstWord = true;
        boolean leadUpper = Character.isUpperCase(rawTyped.charAt(0));
        while (start < len) {
            if (!firstWord) sb.append(' ');
            int sp = chosenLower.indexOf(' ', start);
            int end = sp < 0 ? len : sp;
            String tok = chosenLower.substring(start, end);
            boolean cap = (firstWord && leadUpper) || model.capitalPercent(tok) >= AUTO_CAPITAL_MIN_PERCENT;
            if (cap && !tok.isEmpty()) {
                sb.append(Character.toUpperCase(tok.charAt(0))).append(tok.substring(1));
            } else {
                sb.append(tok);
            }
            firstWord = false;
            start = end + 1;
        }
        return sb.toString();
    }

    private static List<String> buildStripSuggestions(String rawTyped, String lower, String replacement,
                                                      SpatialDecoder.Decision sd, TypingModel model,
                                                      boolean autoYo, boolean russian, WordProfile profile) {
        List<String> out = new ArrayList<>(MAX_STRIP_SUGGESTIONS);
        if (replacement != null) {
            addUnique(out, replacement);
            addUnique(out, rawTyped);
        } else {
            addUnique(out, rawTyped);
        }

        if (sd != null) {
            SpatialDecoder.ScoredCandidate left = null;
            for (int i = 0; i < sd.candidates.size() && out.size() < MAX_STRIP_SUGGESTIONS; i++) {
                SpatialDecoder.ScoredCandidate sc = sd.candidates.get(i);
                String w = sc.word;
                if (w.equals(lower)) continue;
                if (sc.wordIdx >= 0 && model.isBlocked(sc.wordIdx)) continue;
                if (russian && autoYo) {
                    String restored = applyUnambiguousYo(w, model);
                    if (restored != null) w = restored;
                } else if (russian && !autoYo && w.indexOf('ё') >= 0 && lower.indexOf('ё') < 0) {
                    continue;
                }
                String cased = applyCaseAndCapitals(rawTyped, w, model);
                addUnique(out, cased);
                // Keep the literal and the promised auto-edit pinned. There can only be
                // two movable slots, both manual options when there is no replacement.
                if (profile != null && replacement == null) {
                    if (out.size() == 2 && left == null) left = sc;
                    if (out.size() == 3 && left != null && !left.isSplit && !sc.isSplit
                            && sc.totalCost - left.totalCost < SUGGESTION_BONUS
                                * (profile.affinity(cased) - profile.affinity(out.get(1)))) {
                        Collections.swap(out, 1, 2);
                    }
                }
            }
        }
        return out;
    }

    private static void addUnique(List<String> list, String value) {
        if (value == null || value.isEmpty() || list.size() >= MAX_STRIP_SUGGESTIONS) return;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).equals(value)) return;
        }
        list.add(value);
    }

    private static boolean isWhitespace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private static boolean isJoinChar(char c) {
        return c == '-' || c == '\'' || c == '\u2019';
    }

    private static boolean isTransparentWrapper(char c) {
        switch (c) {
            case '"':
            case '\'':
            case '\u00ab':
            case '\u00bb':
            case '\u201c':
            case '\u201d':
            case '\u201e':
            case '(':
            case ')':
            case '[':
            case ']':
                return true;
            default:
                return false;
        }
    }

    private static boolean hasNewline(CharSequence text, int from, int to) {
        for (int i = from; i < to; i++) {
            if (text.charAt(i) == '\n') return true;
        }
        return false;
    }

    private static boolean isValidLanguageWord(String low, boolean russian) {
        int len = low.length();
        if (len == 0) return false;
        char join = russian ? '-' : '\'';
        boolean prevJoin = true; // Disallows leading join
        for (int i = 0; i < len; i++) {
            char c = low.charAt(i);
            boolean letter = russian ? ((c >= 'а' && c <= 'я') || c == 'ё') : (c >= 'a' && c <= 'z');
            if (letter) {
                prevJoin = false;
            } else if (c == join && !prevJoin && i + 1 < len) {
                prevJoin = true;
            } else {
                return false;
            }
        }
        return !prevJoin;
    }
}
