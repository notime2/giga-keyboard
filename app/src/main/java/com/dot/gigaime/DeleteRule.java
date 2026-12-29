package com.dot.gigaime;

import java.text.BreakIterator;
import java.util.Arrays;
import java.util.Locale;

/** UTF-16 units removed by one swipe or one word-sized repeat before the cursor. */
final class DeleteRule {
    static final int MAX_STEPS = 8;

    // Keep the first swipe threshold. Cross the other dividers a little past
    // their midpoint in either direction so a resting finger won't flicker.
    static int swipeCount(float left, float minimum, float step, int previous) {
        if (left < minimum) return 0;
        int count = Math.max(1, previous);
        while (count < MAX_STEPS && left >= (count + .6f) * step) count++;
        while (count > 1 && left <= (count - .6f) * step) count--;
        return count;
    }

    /** Cumulative UTF-16 lengths. Zero always means the original cursor. */
    static int[] swipeStops(String before, boolean clipped) {
        int[] stops = new int[MAX_STEPS + 1];
        int count = 0;
        while (count < MAX_STEPS && stops[count] < before.length()) {
            int remaining = before.length() - stops[count];
            int units = wordUnits(before.substring(0, remaining));
            if (units == 0 || (clipped && units == remaining)) break;
            stops[count + 1] = stops[count] + units;
            count++;
        }
        return Arrays.copyOf(stops, count + 1);
    }

    private static boolean space(char c) { return Character.isWhitespace(c) || Character.isSpaceChar(c); }
    static int wordUnits(CharSequence before) {
        int n = before.length(), i = n;
        while (i > 0 && space(before.charAt(i - 1))) i--;
        if (i == 0) return n;
        // Step over whole characters so an accent or a joined emoji stays with its base.
        BreakIterator chars = BreakIterator.getCharacterInstance(Locale.ROOT);
        chars.setText(before.toString());
        int start = chars.preceding(i);
        if (!Character.isLetterOrDigit(Character.codePointAt(before, start))) return n - start;
        for (int prev = chars.previous(); prev != BreakIterator.DONE; prev = chars.previous()) {
            int cp = Character.codePointAt(before, prev);
            if (!Character.isLetterOrDigit(cp) && cp != '\'' && cp != '’' && cp != '-') break;
            start = prev;
        }
        return n - start;
    }
    private DeleteRule() {}
}
