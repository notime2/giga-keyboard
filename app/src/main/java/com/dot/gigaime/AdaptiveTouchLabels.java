package com.dot.gigaime;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;

/**
 * RAM-only delayed confirmation labeler for {@link AdaptiveTouchModel} (pure Java, zero
 * {@code android.*} imports).
 *
 * <p>Buffers at most {@link #MAX_BUFFERED_WORDS} words and expires any buffered taps older than
 * {@link #MAX_AGE_MS} (30 seconds). Cleared immediately on cursor move, field change, geometry/size
 * change, swipe, or protected (password/incognito/no-suggestions) field.
 *
 * <p>Learns ONLY from:
 * <ol>
 *   <li>A valid untouched word confirmed once the next word starts;</li>
 *   <li>A picked suggestion of the exact same length with {@code <= 2} substituted letters;</li>
 *   <li>A word explicitly kept literal over an autocorrection;</li>
 *   <li>A single letter erased and immediately retyped as a physical neighbor key.</li>
 * </ol>
 *
 * <p>Never learns from autocorrections, swipes, long-press hold choices, unknown words, or
 * protected fields.
 */
public final class AdaptiveTouchLabels {
    public static final int MAX_BUFFERED_WORDS = 2;
    public static final long MAX_AGE_MS = 30_000L;
    public static final int MAX_SUGGESTION_SUBSTITUTIONS = 2;
    private static final int MAX_WORD_LENGTH = 48;

    private static final class TapSample {
        final char letter;
        final int slot;
        final double x;
        final double y;
        final boolean eligible;

        TapSample(char letter, int slot, double x, double y, boolean eligible) {
            this.letter = letter;
            this.slot = slot;
            this.x = x;
            this.y = y;
            this.eligible = eligible;
        }
    }

    private static final class BufferedWord {
        final long geometryKey;
        final List<TapSample> taps = new ArrayList<>();
        long lastTapMs;
        boolean edited;
        boolean tainted;
        boolean untouchedValid;
        boolean wasAutocorrected;

        BufferedWord(long geometryKey, long nowMs) {
            this.geometryKey = geometryKey;
            this.lastTapMs = nowMs;
        }

        boolean expired(long nowMs) {
            return nowMs < lastTapMs || (nowMs - lastTapMs) > MAX_AGE_MS;
        }
    }

    private static final class ErasedTap {
        final long geometryKey;
        final int slot;
        final double x;
        final double y;
        final long timeMs;

        ErasedTap(long geometryKey, int slot, double x, double y, long timeMs) {
            this.geometryKey = geometryKey;
            this.slot = slot;
            this.x = x;
            this.y = y;
            this.timeMs = timeMs;
        }

        boolean expired(long nowMs) {
            return nowMs < timeMs || (nowMs - timeMs) > MAX_AGE_MS;
        }
    }

    private final AdaptiveTouchModel model;
    private final Deque<BufferedWord> pending = new ArrayDeque<>(MAX_BUFFERED_WORDS);
    private BufferedWord current;
    private ErasedTap lastErased;
    private int consecutiveBackspaces;
    private long lastGeometryKey;
    private boolean protectedField;

    public AdaptiveTouchLabels(AdaptiveTouchModel model) {
        if (model == null) throw new IllegalArgumentException("model must be non-null");
        this.model = model;
    }

    /** Clears all RAM-buffered taps and pending confirmations immediately. */
    public void clear() {
        pending.clear();
        current = null;
        lastErased = null;
        consecutiveBackspaces = 0;
    }

    public boolean isProtectedField() { return protectedField; }

    /** Enables or disables protected-field suppression (immediately clearing buffers when true). */
    public void setProtectedField(boolean protectedField) {
        this.protectedField = protectedField;
        if (protectedField) clear();
    }

    /** Clears buffered words when cursor selection changes outside ordinary sequential typing. */
    public void onCursorMove() {
        clear();
    }

    /** Clears buffered words on editor/field change and updates protected-field state. */
    public void onFieldChange(boolean protectedField) {
        this.protectedField = protectedField;
        clear();
    }

    /** Clears buffered words whenever keyboard layout, orientation, or size changes. */
    public void onGeometryChange(long geometryKey) {
        if (geometryKey != lastGeometryKey) {
            lastGeometryKey = geometryKey;
            clear();
        }
    }

    /** Clears buffered words on glide/swipe input (swipes are never learned). */
    public void onSwipe() {
        clear();
    }

    /** Number of words currently held in RAM (always {@code <= 2}). */
    public int bufferedWordCount() {
        return pending.size() + (current != null ? 1 : 0);
    }

    /**
     * Records a direct letter tap.
     *
     * <p>Triggers Rule 4 if a single letter was just erased and immediately retyped as a neighbor
     * key, and triggers Rule 1 confirmation for any untouched valid pending word when starting
     * a new word.
     */
    public void onLetterTap(TouchPlane plane, char letter, double x, double y, long nowMs) {
        if (protectedField || plane == null) {
            clear();
            return;
        }
        if (lastGeometryKey != plane.geometryKey) {
            lastGeometryKey = plane.geometryKey;
            clear();
        }
        enforceCapacityAndExpiry(nowMs);
        consecutiveBackspaces = 0;

        char lc = Character.toLowerCase(letter);
        int slot = plane.slotOf(lc);

        // Rule 4: single letter erased and immediately retyped as a neighbor key.
        if (lastErased != null) {
            ErasedTap erased = lastErased;
            lastErased = null;
            if (!erased.expired(nowMs)
                    && erased.geometryKey == plane.geometryKey
                    && slot >= 0
                    && plane.areNeighbors(erased.slot, slot)) {
                model.recordTap(plane, slot, erased.x, erased.y);
            }
        }

        // Rule 1: starting a new word confirms any valid untouched pending word.
        if (current == null) {
            confirmPendingOnNextWordStart(plane, nowMs);
            current = new BufferedWord(plane.geometryKey, nowMs);
        }

        if (current.taps.size() >= MAX_WORD_LENGTH || slot < 0) {
            current.tainted = true;
        } else {
            current.taps.add(new TapSample(lc, slot, x, y, true));
            current.lastTapMs = nowMs;
        }
        enforceCapacityAndExpiry(nowMs);
    }

    /**
     * Records a long-press hold choice (e.g., {@code ё} from holding {@code е}, or a symbol).
     * Hold choices are never learned; single-letter holds preserve tap alignment without being
     * eligible for learning.
     */
    public void onHoldChoice(TouchPlane plane, String text, long nowMs) {
        if (protectedField || plane == null) {
            clear();
            return;
        }
        if (lastGeometryKey != plane.geometryKey) {
            lastGeometryKey = plane.geometryKey;
            clear();
        }
        enforceCapacityAndExpiry(nowMs);
        lastErased = null;
        consecutiveBackspaces = 0;

        if (text == null || text.length() != 1 || !Character.isLetter(text.charAt(0))) {
            current = null;
            return;
        }
        char lc = Character.toLowerCase(text.charAt(0));
        int slot = plane.slotOf(lc);
        if (current == null) {
            confirmPendingOnNextWordStart(plane, nowMs);
            current = new BufferedWord(plane.geometryKey, nowMs);
        }
        if (current.taps.size() >= MAX_WORD_LENGTH || slot < 0) {
            current.tainted = true;
        } else {
            current.taps.add(new TapSample(lc, slot, 0.0, 0.0, false));
            current.lastTapMs = nowMs;
        }
        enforceCapacityAndExpiry(nowMs);
    }

    /**
     * Handles single backspace deletion.
     *
     * <p>Erasing one eligible letter saves it for potential Rule 4 neighbor-retype learning;
     * a second consecutive backspace clears the saved erased tap. Backspacing when no active
     * word is being composed invalidates pending words (user edited the previous word).
     */
    public void onBackspace(long nowMs) {
        if (protectedField) {
            clear();
            return;
        }
        enforceCapacityAndExpiry(nowMs);

        if (current != null && !current.taps.isEmpty()) {
            TapSample removed = current.taps.remove(current.taps.size() - 1);
            current.edited = true;
            current.lastTapMs = nowMs;
            if (consecutiveBackspaces == 0 && removed.eligible && !current.tainted) {
                lastErased = new ErasedTap(current.geometryKey, removed.slot, removed.x, removed.y, nowMs);
            } else {
                lastErased = null;
            }
            consecutiveBackspaces++;
            if (current.taps.isEmpty()) {
                current = null;
            }
        } else {
            // User backspaced past the word boundary into a previously committed word.
            pending.clear();
            lastErased = null;
            consecutiveBackspaces++;
        }
    }

    /** Handles non-letter key input (digits, punctuation, Enter) outside a word commit. */
    public void onNonLetter(long nowMs) {
        if (protectedField) {
            clear();
            return;
        }
        enforceCapacityAndExpiry(nowMs);
        lastErased = null;
        consecutiveBackspaces = 0;
        current = null;
    }

    /**
     * Finalizes the current composing word at a word boundary (e.g., Space or punctuation).
     *
     * <p>Nothing is learned yet: untouched valid words wait in the delayed confirmation buffer
     * until the next word starts (Rule 1). Autocorrected words are never learned automatically
     * and remain buffered only so an immediate literal override (Rule 3) can recover their taps.
     */
    public void onWordCommitted(TouchPlane plane, String committedWord,
                                boolean knownWord, boolean autocorrected, long nowMs) {
        if (protectedField || plane == null) {
            clear();
            return;
        }
        if (lastGeometryKey != plane.geometryKey) {
            lastGeometryKey = plane.geometryKey;
            clear();
        }
        enforceCapacityAndExpiry(nowMs);
        lastErased = null;
        consecutiveBackspaces = 0;

        if (current == null || current.taps.isEmpty() || current.tainted) {
            current = null;
            return;
        }
        BufferedWord finished = current;
        current = null;
        finished.lastTapMs = nowMs;
        finished.wasAutocorrected = autocorrected;
        finished.untouchedValid = !autocorrected
            && knownWord
            && !finished.edited
            && matchesTappedWord(finished, committedWord);

        pending.addLast(finished);
        enforceCapacityAndExpiry(nowMs);
    }

    /**
     * Rule 2: User picked a suggestion chip. Learns only if {@code pickedWord} has the exact same
     * length as the tapped word and at most {@link #MAX_SUGGESTION_SUBSTITUTIONS} (2) substituted
     * letters.
     *
     * @return {@code true} if at least one tap was recorded into the model
     */
    public boolean onSuggestionPicked(TouchPlane plane, String pickedWord, long nowMs) {
        if (protectedField || plane == null || pickedWord == null || pickedWord.isEmpty()) {
            if (protectedField) clear();
            return false;
        }
        if (lastGeometryKey != plane.geometryKey) {
            lastGeometryKey = plane.geometryKey;
            clear();
            return false;
        }
        enforceCapacityAndExpiry(nowMs);
        lastErased = null;
        consecutiveBackspaces = 0;

        BufferedWord target = takeMostRecentWord();
        if (target == null || target.tainted || target.expired(nowMs) || target.geometryKey != plane.geometryKey) {
            return false;
        }

        String picked = pickedWord.toLowerCase(Locale.ROOT);
        int len = target.taps.size();
        if (picked.length() != len) return false;

        int[] targetSlots = new int[len];
        int substitutions = 0;
        for (int i = 0; i < len; i++) {
            char pc = picked.charAt(i);
            int pSlot = plane.slotOf(pc);
            if (pSlot < 0) return false;
            targetSlots[i] = pSlot;
            TapSample sample = target.taps.get(i);
            if (sample.letter != pc && sample.slot != pSlot) {
                substitutions++;
                if (substitutions > MAX_SUGGESTION_SUBSTITUTIONS) return false;
            }
        }

        boolean learned = false;
        for (int i = 0; i < len; i++) {
            TapSample sample = target.taps.get(i);
            if (sample.eligible) {
                learned |= model.recordTap(plane, targetSlots[i], sample.x, sample.y);
            }
        }
        return learned;
    }

    /**
     * Rule 3: User explicitly kept the literal typed word over an autocorrection.
     *
     * @return {@code true} if at least one tap was recorded into the model
     */
    public boolean onWordKeptLiteral(TouchPlane plane, String literalWord, long nowMs) {
        if (protectedField || plane == null || literalWord == null || literalWord.isEmpty()) {
            if (protectedField) clear();
            return false;
        }
        if (lastGeometryKey != plane.geometryKey) {
            lastGeometryKey = plane.geometryKey;
            clear();
            return false;
        }
        enforceCapacityAndExpiry(nowMs);
        lastErased = null;
        consecutiveBackspaces = 0;

        BufferedWord target = takeMostRecentWord();
        if (target == null || target.tainted || target.expired(nowMs) || target.geometryKey != plane.geometryKey) {
            return false;
        }
        if (!matchesTappedWord(target, literalWord)) return false;
        return emitWord(plane, target);
    }

    // ---- Internal helpers ----

    private BufferedWord takeMostRecentWord() {
        if (current != null && !current.taps.isEmpty()) {
            BufferedWord w = current;
            current = null;
            return w;
        }
        return pending.pollLast();
    }

    private void confirmPendingOnNextWordStart(TouchPlane plane, long nowMs) {
        while (!pending.isEmpty()) {
            BufferedWord w = pending.pollFirst();
            if (w.expired(nowMs) || w.geometryKey != plane.geometryKey) continue;
            if (w.untouchedValid && !w.edited && !w.tainted && !w.wasAutocorrected) {
                emitWord(plane, w);
            }
        }
    }

    private boolean emitWord(TouchPlane plane, BufferedWord word) {
        boolean learned = false;
        for (int i = 0, sz = word.taps.size(); i < sz; i++) {
            TapSample sample = word.taps.get(i);
            if (sample.eligible) {
                learned |= model.recordTap(plane, sample.slot, sample.x, sample.y);
            }
        }
        return learned;
    }

    private void enforceCapacityAndExpiry(long nowMs) {
        while (!pending.isEmpty() && pending.peekFirst().expired(nowMs)) {
            pending.pollFirst();
        }
        while (!pending.isEmpty() && pending.peekLast().expired(nowMs)) {
            pending.pollLast();
        }
        if (current != null && current.expired(nowMs)) {
            current = null;
        }
        if (lastErased != null && lastErased.expired(nowMs)) {
            lastErased = null;
        }
        while (pending.size() + (current != null ? 1 : 0) > MAX_BUFFERED_WORDS) {
            pending.pollFirst();
        }
    }

    private static boolean matchesTappedWord(BufferedWord word, String text) {
        if (text == null || text.length() != word.taps.size()) return false;
        for (int i = 0; i < text.length(); i++) {
            if (Character.toLowerCase(text.charAt(i)) != word.taps.get(i).letter) {
                return false;
            }
        }
        return true;
    }
}
