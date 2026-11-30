package com.dot.gigaime;

final class SpaceRule {
    static boolean canPunctuate(CharSequence tail) {
        if (tail == null || tail.length() != 2 || tail.charAt(1) != ' ') return false;
        char last = tail.charAt(0);
        return Character.isLetterOrDigit(last) || ")]}»”’".indexOf(last) >= 0;
    }
}
