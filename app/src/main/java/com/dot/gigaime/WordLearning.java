package com.dot.gigaime;

import android.os.SystemClock;
import android.view.inputmethod.InputConnection;

/** UI thread. Only link consecutive words entered here, never mine the editor's existing text. */
final class WordLearning {
    private static final long MAX_PAUSE = 30_000L;
    private final WordProfileStore store;
    private Pending pending;
    private String previous;
    private int previousEnd;

    WordLearning(WordProfileStore store) { this.store = store; }

    private static final class Pending {
        final WordProfile profile;
        final String word, ending, rejected, typed;
        final int end;
        int weight;
        final long time = SystemClock.uptimeMillis();

        Pending(WordProfile profile, String word, String ending, int end, int weight, String rejected, String typed) {
            this.profile = profile;
            this.word = word;
            this.ending = ending;
            this.end = end;
            this.weight = weight;
            this.rejected = rejected;
            this.typed = typed;
        }
    }

    void clear() {
        pending = null;
        previous = null;
    }

    void selection(int cursor) {
        if (pending != null && pending.end != cursor) clear();
    }

    // A deliberate tap on the center chip is a pick. It is still provisional
    // until the user continues in the same editor with the word intact.
    void pickPrimary(WordProfile profile, String word, int end) {
        Pending p = pending;
        if (p != null && p.profile == profile && p.end == end && p.weight == 0 && p.word.equals(word))
            p.weight = WordProfile.PICKED;
    }

    // Only the next successfully entered letter/word confirms a choice. Validate
    // both the pending insertion and its continuation (some editors truncate).
    void confirm(WordProfile profile, InputConnection c, String next) {
        Pending p = pending;
        if (p == null) return;
        pending = null;
        String suffix = p.word + p.ending + next;
        int end = p.end + next.length();
        if (previous != null) suffix = previous + " " + suffix;
        if (profile != p.profile
                || SystemClock.uptimeMillis() - p.time > MAX_PAUSE
                || !new EditorEdit.Insertion(suffix, end).canUndo(c)) {
            clear();
            return;
        }
        if (p.typed != null || p.weight > 0) {
            if (p.typed != null) profile.accept(p.typed, p.word);
            if (p.weight > 0) profile.learn(p.word, previous, p.rejected, p.weight);
            store.changed();
        }
        if (" ".equals(p.ending) && !p.word.contains(" ")) {
            previous = previous == null ? p.word : previous.substring(previous.lastIndexOf(' ') + 1) + " " + p.word;
            previousEnd = p.end;
        } else previous = null;
    }

    void stage(WordProfile profile, InputConnection c, String word, String ending, int end,
               int weight, String rejected, String typed) {
        if (profile == null || end < 0) { clear(); return; }
        if (rejected == null) confirm(profile, c, word + ending);
        if (previousEnd != end - word.length() - ending.length()) previous = null;
        pending = new Pending(profile, word, ending, end, weight, rejected, typed);
    }
}
