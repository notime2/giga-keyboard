package com.dot.gigaime;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
    private final ContextModel ruContext, enContext;
    private final RussianContinuationModel russianNext;
    private final RussianContinuationModel.Session session;

    private NextWordLexicon(ContextModel ruContext, ContextModel enContext, RussianContinuationModel russianNext) {
        this.ruContext = ruContext;
        this.enContext = enContext;
        this.russianNext = russianNext;
        session = russianNext == null ? null : russianNext.new Session();
    }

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

        void lookup(History h) {
            int b = Arrays.binarySearch(vocab, h.last);
            int a = h.before == null ? -1 : Arrays.binarySearch(vocab, h.before);
            int triple = a >= 0 && b >= 0 ? Arrays.binarySearch(triples, (long) a * vocab.length + b) : -1;
            int pair = b >= 0 && triple < 0 ? Arrays.binarySearch(pairs, b) : -1;
            h.row = triple >= 0 ? tripleRows[triple] : pair >= 0 ? pairRows[pair] : null;
            h.triple = triple >= 0;
        }
    }

    static final class History {
        final ContextModel network;
        final int[] tokens;
        final ArrayList<String> phrase;
        String before, last;
        String[] row;
        boolean triple, word;

        History(ContextModel network, boolean capturePhrase) {
            this.network = network;
            tokens = network == null ? null : new int[ContextModel.HISTORY];
            phrase = capturePhrase ? new ArrayList<>() : null;
        }
    }

    static NextWordLexicon read(InputStream source) throws IOException {
        return read(source, null, null);
    }

    static NextWordLexicon read(InputStream source, ContextModel ruContext, ContextModel enContext) throws IOException {
        return read(source, ruContext, enContext, null);
    }

    static NextWordLexicon read(InputStream source, ContextModel ruContext, ContextModel enContext,
                                RussianContinuationModel russianNext) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(source));
        if (in.readInt() != MAGIC) throw new IOException("Unknown next-word table");
        NextWordLexicon lexicon = new NextWordLexicon(ruContext, enContext, russianNext);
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

    // Return only dictionary words. The cursor must follow whitespace or sit at
    // the start of the field. Ignore the first token of a truncated window.
    String[] following(CharSequence text, int cursor, boolean fieldStart, boolean ru) {
        return following(text, cursor, fieldStart, ru, null, null, WordTable.EMPTY);
    }

    String[] following(CharSequence text, int cursor, boolean fieldStart, boolean ru,
                       WordProfile profile, TypingModel model, WordTable... words) {
        return predict(text, cursor, fieldStart, ru, profile, model, null, words);
    }

    String[] predict(CharSequence text, int cursor, boolean fieldStart, boolean ru,
                     WordProfile profile, TypingModel model, TrigramModel trigrams, WordTable... words) {
        boolean rich = ru && russianNext != null && russianNext.matches(model);
        History h = history(text, cursor, fieldStart, ru, model, rich);
        RussianContinuationModel.Scores scores = null;
        if (rich && h != null && !h.phrase.isEmpty()) {
            scores = session.evaluate(russianNext.encode(h.phrase));
        }
        return rank(h, scores, ru, profile, model, trigrams, words);
    }

    String[] rank(History h, RussianContinuationModel.Scores scores, boolean ru, WordProfile profile,
                  TypingModel model, TrigramModel trigrams, WordTable... words) {
        if (h == null) return null;
        String[] base = h.row;
        if (scores != null) {
            base = scores.rank(h, model, h.word ? profile : null, words);
        } else if (h.network != null && h.tokens[ContextModel.HISTORY - 1] != 0) {
            base = h.network.following(h.tokens, h.before, h.last, base, h.triple, model, trigrams, h.word ? profile : null);
        }
        if (!h.word || profile == null || model == null) return base;
        String context = h.before != null && (ru ? RU : EN).matcher(h.before).matches()
            ? h.before + " " + h.last : h.last;
        String[] result = profile.continuations(context, base, model, words);
        if (result == base) return base;
        // A deleted or blocked preference must never take a slot from an eligible word.
        int n = 0;
        for (String candidate : result) {
            if (!model.isBlocked(candidate.toLowerCase(Locale.ROOT))) result[n++] = candidate;
        }
        if (n == result.length) return result;
        if (base != null) for (String candidate : base) {
            if (n == result.length) break;
            boolean found = false;
            for (int j = 0; j < n; j++) if (result[j].equalsIgnoreCase(candidate)) found = true;
            if (!found) result[n++] = candidate;
        }
        return n == 0 ? null : Arrays.copyOf(result, n);
    }

    RussianContinuationModel.Scores russianScores(String left, TypingModel model) {
        if (russianNext == null || !russianNext.canScoreWords(model) || left == null || left.isEmpty()) return null;
        History h = history(left, left.length(), left.length() < CONTEXT, true, model, true);
        return h == null ? null : session.evaluate(russianNext.encode(h.phrase));
    }

    ContextModel.Query swipeContext(String left, boolean ru, TypingModel model) {
        return swipeContext(left, ru, model, ru ? russianScores(left, model) : null);
    }

    ContextModel.Query swipeContext(String left, boolean ru, TypingModel model, RussianContinuationModel.Scores scores) {
        if (model == null || left == null || left.isEmpty()) return null;
        History h = history(left, left.length(), left.length() < CONTEXT, ru, model);
        if (h == null || h.network == null || h.tokens[ContextModel.HISTORY - 1] == 0) return null;
        return h.network.prefixQuery(h.tokens, ru ? scores : null);
    }

    History history(CharSequence text, int cursor, boolean fieldStart, boolean ru, TypingModel model) {
        return history(text, cursor, fieldStart, ru, model, false);
    }

    History history(CharSequence text, int cursor, boolean fieldStart, boolean ru, TypingModel model,
                    boolean capturePhrase) {
        Table table = ru ? russian : english;
        if (table == null || cursor < 0 || cursor > text.length()) return null;
        if (cursor == 0 ? !fieldStart : !whitespace(text.charAt(cursor - 1))) return null;
        ContextModel network = ru ? ruContext : enContext;
        if (network != null && !network.matches(model)) network = null;
        History h = new History(network, capturePhrase);
        int[] history = h.tokens;
        Pattern valid = ru ? RU : EN;
        String last = fieldStart ? START : OTHER, before = null;
        boolean word = false;
        boolean sentenceStart = fieldStart;
        int i = 0, end = 0;
        while (true) {
            while (i < cursor && whitespace(text.charAt(i))) i++;
            if (newline(text, end, i) && !START.equals(last)) {
                before = last; last = START; word = false;
                if (history != null) Arrays.fill(history, 0);
                if (h.phrase != null) h.phrase.clear();
                sentenceStart = true;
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
            if (network != null) {
                if (START.equals(next) || OTHER.equals(next)) Arrays.fill(history, 0);
                else network.push(history, next, model);
            }
            if (h.phrase != null) {
                if (START.equals(next) || OTHER.equals(next)) {
                    h.phrase.clear();
                    sentenceStart = true;
                } else {
                    // A lowercase initial letter often encodes a word suffix.
                    // Normalize only the model input. A clipped window starts
                    // with a continuation, not a new sentence.
                    if (word && h.phrase.isEmpty()) {
                        token = sentenceStart
                            ? Character.toUpperCase(token.charAt(0)) + token.substring(1) : " " + token;
                    }
                    h.phrase.add(token);
                }
            }
            before = last;
            last = next;
        }
        boolean point = START.equals(last) || word
            || (",".equals(last) || ":".equals(last) || "\u2014".equals(last));
        if (!point || OTHER.equals(last)) return null;
        h.before = OTHER.equals(before) ? null : before;
        h.last = last;
        h.word = word;
        table.lookup(h);
        // The same raw row also feeds completions, neural ranking and the
        // table-only fallback. Never modify it in place when the setting changes.
        if (model != null && h.row != null) {
            String[] visible = null;
            int n = 0;
            for (String candidate : h.row) {
                if (model.isBlocked(candidate.toLowerCase(Locale.ROOT))) {
                    if (visible == null) visible = h.row.clone();
                } else {
                    if (visible != null) visible[n] = candidate;
                    n++;
                }
            }
            if (visible != null) h.row = n == 0 ? null : Arrays.copyOf(visible, n);
        }
        return h;
    }
}
