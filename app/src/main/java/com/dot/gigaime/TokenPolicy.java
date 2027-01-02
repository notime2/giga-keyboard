package com.dot.gigaime;

import java.util.List;
import java.util.Locale;

/**
 * Pure-Java-11 H1 token skip guards, dead-center Title-Case proper-name protection,
 * and shifted-split detection ({@code laterMary -> later Mary}, {@code потомМаша -> потом Маша}).
 * Zero android.* dependencies.
 */
public final class TokenPolicy {
    public static final double CENTER_TAP_MAX_COST = SpatialDecoder.NON_CENTER_TAP_COST;
    public static final double SHIFTED_SPLIT_MAX_PREFIX_UNI = 10.0;
    public static final int SHIFTED_SPLIT_MIN_CAPITAL_PERCENT = 90;

    private TokenPolicy() {}

    /**
     * Returns {@code true} if the non-whitespace prefix immediately preceding the current token
     * indicates a URL, email, handle, hashtag, path, CLI flag, or attached identifier.
     */
    public static boolean hasTechnicalPrecedingContext(String precedingContext) {
        if (precedingContext == null || precedingContext.isEmpty()) return false;
        int len = precedingContext.length();
        char last = precedingContext.charAt(len - 1);
        if (isWhitespace(last)) return false;

        if (Character.isDigit(last)) return true;
        switch (last) {
            case '@':
            case '#':
            case '/':
            case '\\':
            case '_':
            case ':':
            case '=':
            case '$':
            case '~':
            case '.':
            case '%':
            case '&':
            case '?':
            case '+':
            case '*':
            case '<':
            case '>':
            case '|':
            case '-':
                return true;
            default:
                break;
        }

        int start = len;
        while (start > 0 && !isWhitespace(precedingContext.charAt(start - 1))) {
            start--;
        }
        String attached = precedingContext.substring(start, len).toLowerCase(Locale.ROOT);
        return attached.contains("://")
            || attached.startsWith("www.")
            || attached.indexOf('@') >= 0
            || attached.indexOf('/') >= 0
            || attached.indexOf('\\') >= 0
            || attached.indexOf('_') >= 0;
    }

    /**
     * H1 token skip guard: skips URLs, domains, emails, handles, {@code snake_case},
     * {@code camelCase}, paths, digits, CLI flags, ALL-CAPS ({@code len >= 2}), and mixed case.
     */
    public static boolean shouldSkipToken(String rawWord, String precedingContext) {
        if (rawWord == null || rawWord.isEmpty()) return true;
        if (hasTechnicalPrecedingContext(precedingContext)) return true;

        int len = rawWord.length();
        char first = rawWord.charAt(0);
        if (first == '-' || first == '@' || first == '#' || first == '/'
                || first == '\\' || first == '_' || first == '.') {
            return true;
        }

        String low = rawWord.toLowerCase(Locale.ROOT);
        if (low.startsWith("http://") || low.startsWith("https://")
                || low.startsWith("ftp://") || low.startsWith("www.")) {
            return true;
        }

        int letterCount = 0;
        int upperCount = 0;
        boolean hasInternalUpper = false;

        for (int i = 0; i < len; i++) {
            char c = rawWord.charAt(i);
            if (Character.isDigit(c)) return true;
            if (Character.isLetter(c)) {
                letterCount++;
                if (Character.isUpperCase(c)) {
                    upperCount++;
                    if (i > 0) hasInternalUpper = true;
                }
            } else if (c == '\'' || c == '\u2019' || c == '-') {
                // Only allow a single internal apostrophe or hyphen flanked by letters.
                if (i == 0 || i + 1 >= len
                        || !Character.isLetter(rawWord.charAt(i - 1))
                        || !Character.isLetter(rawWord.charAt(i + 1))) {
                    return true;
                }
            } else {
                // Dots (domains/files), @, /, \, _, :, #, etc.
                return true;
            }
        }

        if (letterCount == 0) return true;
        // Skip ALL-CAPS acronyms (len >= 2)
        if (letterCount >= 2 && upperCount == letterCount) return true;
        // Skip camelCase / PascalCase / mixed case
        if (hasInternalUpper) return true;

        return false;
    }

    /**
     * Returns {@code true} if every tap landed dead-center on its corresponding character in {@code lower},
     * used to protect unknown Title-Case proper names from accidental autocorrection.
     */
    public static boolean isExactCenterTaps(String lower, List<SpatialDecoder.Tap> taps, TypingModel model) {
        if (lower == null || taps == null || model == null
                || lower.isEmpty() || taps.size() != lower.length()) {
            return false;
        }
        for (int i = 0; i < lower.length(); i++) {
            int code = model.code(lower.charAt(i));
            if (code <= 0) return false;
            SpatialDecoder.Tap tap = taps.get(i);
            if (tap == null) return false;
            double c = tap.costOf(code);
            if (c > CENTER_TAP_MAX_COST) return false;
            if (tap.choices.length == 0 || tap.choices[0] != code) return false;
        }
        return true;
    }

    /**
     * Detects a missed space immediately before a capitalized proper noun ({@code laterMary -> later Mary},
     * {@code потомМаша -> потом Маша}) when the prefix is a valid common word ({@code unigram <= 10.0})
     * and the suffix has {@code capitalPercent >= 90} in {@code model}'s capitals table.
     */
    public static String tryShiftedSplit(String rawWord, TypingModel model) {
        if (rawWord == null || model == null || rawWord.length() < 3) return null;
        int len = rawWord.length();
        char c0 = rawWord.charAt(0);
        if (!Character.isLetter(c0)) return null;
        boolean firstUpper = Character.isUpperCase(c0);

        int split = -1;
        for (int i = 1; i < len; i++) {
            char c = rawWord.charAt(i);
            if (!Character.isLetter(c)) return null;
            if (Character.isUpperCase(c)) {
                if (split >= 0) return null; // More than one internal uppercase -> mixed/acronym
                split = i;
            }
        }
        if (split < 1) return null;
        if (firstUpper && split < 2) return null; // Avoid splitting "ABcd" into "A Bcd"
        if (len - split < 2) return null; // Suffix must be at least 2 letters

        String prefixOrig = rawWord.substring(0, split);
        String suffixOrig = rawWord.substring(split);
        String prefixLower = prefixOrig.toLowerCase(Locale.ROOT);
        String suffixLower = suffixOrig.toLowerCase(Locale.ROOT);

        int prefixIdx = model.indexOf(prefixLower);
        if (prefixIdx < 0 || model.isBlocked(prefixIdx) || model.isBlocked(suffixLower)
                || model.unigramCost(prefixIdx) > SHIFTED_SPLIT_MAX_PREFIX_UNI) {
            return null;
        }
        if (model.capitalPercent(suffixLower) < SHIFTED_SPLIT_MIN_CAPITAL_PERCENT) {
            return null;
        }
        return prefixOrig + " " + suffixOrig;
    }

    private static boolean isWhitespace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }
}
