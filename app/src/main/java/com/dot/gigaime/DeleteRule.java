package com.dot.gigaime;

import java.text.BreakIterator;
import java.util.Locale;

/** UTF-16 units removed by one swipe or one word-sized repeat before the cursor. */
final class DeleteRule {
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
