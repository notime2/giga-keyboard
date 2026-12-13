package com.dot.gigaime;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;

// Reads next-words.bin from scripts/prepare-next-words.py. Tokens and history mirror
// events() in that script; tests/next-words-cases.tsv keeps the two in step.
final class NextWordLexicon {
    static final int CONTEXT = 64;
    private static final int MAGIC = 0x474E5732;
    private static final String START = "<s>", OTHER = "<x>";
    private static final Pattern RU = Pattern.compile("[а-яё]+(?:-[а-яё]+)*"), EN = Pattern.compile("[a-z]+(?:'[a-z]+)*");
    private Table russian, english;

    private static final class Table {
        final String[] vocab;
        final int[] pairs;
        final String[][] pairRows;
        final long[] triples;
        final String[][] tripleRows;

        Table(DataInputStream in) throws IOException {
            vocab = new String[varint(in)];
            for (int i = 0; i < vocab.length; i++) {
                byte[] b = new byte[varint(in)];
                in.readFully(b);
                vocab[i] = new String(b, StandardCharsets.UTF_8);
            }
            pairs = new int[varint(in)];
            pairRows = new String[pairs.length][];
            for (int i = 0, last = -1; i < pairs.length; i++) {
                last = pairs[i] = last + 1 + varint(in);
                pairRows[i] = row(in);
            }
            triples = new long[varint(in)];
            tripleRows = new String[triples.length][];
            long last = -1;
            for (int i = 0; i < triples.length; i++) {
                last = triples[i] = last + 1 + varlong(in);
                tripleRows[i] = row(in);
            }
        }

        private String[] row(DataInputStream in) throws IOException {
            String[] words = new String[varint(in)];
            for (int i = 0; i < words.length; i++) words[i] = vocab[varint(in)];
            return words;
        }

        String[] following(String before, String last) {
            int b = Arrays.binarySearch(vocab, last);
            if (b < 0) return null;
            int a = before == null ? -1 : Arrays.binarySearch(vocab, before);
            if (a >= 0) {
                int i = Arrays.binarySearch(triples, (long) a * vocab.length + b);
                if (i >= 0) return tripleRows[i];
            }
            int i = Arrays.binarySearch(pairs, b);
            return i >= 0 ? pairRows[i] : null;
        }
    }

    static NextWordLexicon read(InputStream source) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(source));
        if (in.readInt() != MAGIC) throw new IOException("Unknown next-word table");
        NextWordLexicon lexicon = new NextWordLexicon();
        for (int n = in.readUnsignedByte(); n > 0; n--) {
            byte[] code = new byte[2];
            in.readFully(code);
            Table table = new Table(in);
            if (code[0] == 'r' && code[1] == 'u') lexicon.russian = table;
            else lexicon.english = table;
        }
        return lexicon;
    }

    private static long varlong(DataInputStream in) throws IOException {
        long value = 0;
        for (int shift = 0;; shift += 7) {
            int b = in.readUnsignedByte();
            value |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return value;
            if (shift > 56) throw new IOException("Bad next-word table");
        }
    }

    private static int varint(DataInputStream in) throws IOException {
        long value = varlong(in);
        if (value > Integer.MAX_VALUE) throw new IOException("Bad next-word table");
        return (int) value;
    }

    static boolean whitespace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    private static boolean join(char c) {
        return c == '-' || c == '\'' || c == '\u2019';
    }

    private static String boundary(char c) {
        switch (c) {
            case '.': case '!': case '?': case '\u2026': return START;
            case ',': case ';': return ",";
            case ':': return ":";
            case '\u2014': case '\u2013': case '-': return "\u2014";
            case '"': case '\'': case '\u00ab': case '\u00bb': case '\u201c': case '\u201d': case '\u201e':
            case '(': case ')': case '[': case ']': return null;
            default: return OTHER;
        }
    }

    private static boolean newline(CharSequence text, int from, int to) {
        for (int i = from; i < to; i++) if (text.charAt(i) == '\n') return true;
        return false;
    }

    // Returns the asset's ranked row, not any text from the editor. The cursor must follow
    // whitespace, or sit at the start of the field. fieldStart: text[0] is the field start.
    String[] following(CharSequence text, int cursor, boolean fieldStart, boolean ru) {
        return following(text, cursor, fieldStart, ru, null, null, WordTable.EMPTY);
    }

    String[] following(CharSequence text, int cursor, boolean fieldStart, boolean ru,
                       WordProfile profile, TypingModel model, WordTable... words) {
        Table table = ru ? russian : english;
        if (table == null || cursor < 0 || cursor > text.length()) return null;
        if (cursor == 0 ? !fieldStart : !whitespace(text.charAt(cursor - 1))) return null;
        Pattern valid = ru ? RU : EN;
        String last = fieldStart ? START : OTHER, before = null;
        boolean word = false;
        int i = 0, end = 0;
        while (true) {
            while (i < cursor && whitespace(text.charAt(i))) i++;
            if (newline(text, end, i) && !START.equals(last)) {
                before = last; last = START; word = false;
            }
            if (i >= cursor) break;
            int s = i;
            char c = text.charAt(i);
            if (Character.isLetter(c)) {
                i++;
                while (true) {
                    while (i < cursor && Character.isLetter(text.charAt(i))) i++;
                    if (i + 1 < cursor && join(text.charAt(i)) && Character.isLetter(text.charAt(i + 1))) i++;
                    else break;
                }
            } else if (Character.isDigit(c)) {
                while (i < cursor && Character.isDigit(text.charAt(i))) i++;
            } else i++;
            end = i;
            if (s == 0 && !fieldStart) continue;
            String token = text.subSequence(s, i).toString();
            String low = token.toLowerCase(Locale.ROOT).replace('\u2019', '\'');
            String next;
            if (valid.matcher(low).matches()) {
                next = low;
                word = true;
            } else {
                word = false;
                next = token.length() == 1 ? boundary(c) : OTHER;
                if (next == null) continue;
            }
            before = last;
            last = next;
        }
        boolean point = START.equals(last) || word
            || (",".equals(last) || ":".equals(last) || "\u2014".equals(last));
        if (!point || OTHER.equals(last)) return null;
        String[] base = table.following(OTHER.equals(before) ? null : before, last);
        if (!word || profile == null) return base;
        String context = before != null && valid.matcher(before).matches() ? before + " " + last : last;
        String[] result = profile.predict(context, base, words);
        if (result != base && model.isBlocked(result[0])) return base;
        return result;
    }
}
