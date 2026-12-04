package com.dot.gigaime;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

final class NextWordLexicon {
    static final int CONTEXT = 64;
    private final Map<String,String[]> russian = new HashMap<>(), english = new HashMap<>();

    static NextWordLexicon read(Reader source) throws IOException {
        NextWordLexicon lexicon = new NextWordLexicon();
        BufferedReader rows = new BufferedReader(source);
        for (String line; (line = rows.readLine()) != null;) {
            if (line.startsWith("#")) continue;
            int tab = line.indexOf('\t', 3);
            Map<String,String[]> language = line.startsWith("ru\t") ? lexicon.russian : lexicon.english;
            language.put(line.substring(3, tab), line.substring(tab+1).split("\t"));
        }
        return lexicon;
    }

    static boolean whitespace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c);
    }

    // Returns the asset's ranked row, not any text from the editor.
    String[] following(CharSequence text, int cursor, boolean ru) {
        int end = cursor;
        while (end > 0 && whitespace(text.charAt(end-1))) end--;
        if (end == cursor || end == 0) return null;
        int start = end;
        while (start > 0 && Character.isLetter(text.charAt(start-1))) start--;
        if (start == end || end-start > WordLexicon.MAX || (start == 0 && cursor >= CONTEXT)) return null;
        if (start > 0) {
            char boundary = text.charAt(start-1);
            int type = Character.getType(boundary);
            if (Character.isLetterOrDigit(boundary) || Character.isSurrogate(boundary) || boundary == '_'
                || type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK
                || type == Character.ENCLOSING_MARK) return null;
            if ((boundary == '-' || boundary == '\u2011' || boundary == '\'' || boundary == '\u2019')
                && (start == 1 ? cursor >= CONTEXT : Character.isLetterOrDigit(text.charAt(start-2)))) return null;
        }
        String key = text.subSequence(start, end).toString().toLowerCase(Locale.ROOT);
        return (ru ? russian : english).get(key);
    }
}
