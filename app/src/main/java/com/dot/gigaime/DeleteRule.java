package com.dot.gigaime;

/** How many UTF-16 units one "delete word" repeat removes before the cursor. Pure logic, JVM-tested. */
final class DeleteRule {
    private static boolean space(char c) { return Character.isWhitespace(c) || Character.isSpaceChar(c); }
    static int wordUnits(CharSequence before) {
        int n = before.length(), i = n;
        while (i > 0 && space(before.charAt(i - 1))) i--;
        if (i == 0) return n;
        int cp = Character.codePointBefore(before, i);
        if (!Character.isLetterOrDigit(cp)) return n - i + Character.charCount(cp);
        while (i > 0) {
            int p = Character.codePointBefore(before, i);
            if (!Character.isLetterOrDigit(p) && p != '\'' && p != '-') break;
            i -= Character.charCount(p);
        }
        return n - i;
    }
    private DeleteRule() {}
}
