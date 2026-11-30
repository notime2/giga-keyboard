package com.dot.gigaime;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

final class DictionaryBackup {
    static final String HEADER = "GigaKeyboard dictionary 1", END = "end";
    final Set<String> ru, en;

    DictionaryBackup(Set<String> ru, Set<String> en) {
        this.ru = ru;
        this.en = en;
    }

    static DictionaryBackup read(InputStream input) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        StringBuilder row = new StringBuilder(WordLexicon.MAX + 4);
        if (!HEADER.equals(readLine(reader, row))) throw new IOException();
        Set<String> ru = new HashSet<>(), en = new HashSet<>();
        for (int i = 0; i <= 2 * WordLexicon.CAP; i++) {
            String line = readLine(reader, row);
            // The end marker prevents a partially written export from looking complete.
            if (END.equals(line) && reader.read() == -1) return new DictionaryBackup(ru, en);
            if (line == null || line.length() < 3 || line.charAt(2) != '\t') throw new IOException();
            boolean russian = line.startsWith("ru");
            if (!russian && !line.startsWith("en")) throw new IOException();
            String word = WordLexicon.normalize(line.substring(3), russian);
            if (word == null) throw new IOException();
            Set<String> words = russian ? ru : en;
            if (words.add(word) && words.size() > WordLexicon.CAP) throw new IOException();
        }
        throw new IOException();
    }

    // Bound a record before allocating its string, even for files without line breaks.
    private static String readLine(BufferedReader reader, StringBuilder row) throws IOException {
        row.setLength(0);
        int c;
        while ((c = reader.read()) != -1 && c != '\n') {
            if (row.length() == WordLexicon.MAX + 4) throw new IOException();
            row.append((char) c);
        }
        int n = row.length();
        if (c == -1 && n == 0) return null;
        if (n > 0 && row.charAt(n - 1) == '\r') row.setLength(n - 1);
        return row.toString();
    }

    void write(OutputStream output) throws IOException {
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8));
        writer.write(HEADER);
        writer.write('\n');
        writeWords(writer, "ru\t", ru);
        writeWords(writer, "en\t", en);
        writer.write(END);
        writer.write('\n');
        writer.flush();
    }

    private static void writeWords(BufferedWriter writer, String prefix, Set<String> words) throws IOException {
        for (String word : words) {
            writer.write(prefix);
            writer.write(word);
            writer.write('\n');
        }
    }

    DictionaryBackup merge(DictionaryBackup incoming) {
        Set<String> mergedRu = union(ru, incoming.ru);
        if (mergedRu.size() > WordLexicon.CAP) return null;
        Set<String> mergedEn = union(en, incoming.en);
        if (mergedEn.size() > WordLexicon.CAP) return null;
        return new DictionaryBackup(mergedRu, mergedEn);
    }

    private static Set<String> union(Set<String> current, Set<String> incoming) {
        if (current.containsAll(incoming)) return current;
        Set<String> merged = new HashSet<>(current);
        merged.addAll(incoming);
        return merged;
    }
}
