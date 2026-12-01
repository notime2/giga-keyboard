package com.dot.gigaime;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.Set;

final class DictionaryBackup {
    static final String HEADER = "GigaKeyboard dictionary 1", END = "end";
    private static final int MAX_LINE = WordLexicon.MAX + 16;
    final WordTable ru, en;

    DictionaryBackup(WordTable ru, WordTable en) {
        this.ru = ru;
        this.en = en;
    }

    DictionaryBackup(Set<String> ru, Set<String> en) {
        this(WordTable.ofStrings(ru), WordTable.ofStrings(en));
    }

    static DictionaryBackup read(InputStream input) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8), 32768);
        StringBuilder row = new StringBuilder(MAX_LINE);
        if (!HEADER.equals(readLine(reader, row))) throw new IOException();
        WordTable.Builder ru = new WordTable.Builder(), en = new WordTable.Builder();
        long maxLines = 4L * WordLexicon.CAP;
        for (long i = 0; i <= maxLines; i++) {
            String line = readLine(reader, row);
            // The end marker prevents a partially written export from looking complete.
            if (END.equals(line) && reader.read() == -1) return new DictionaryBackup(ru.build(), en.build());
            if (line == null || line.length() < 3 || line.charAt(2) != '\t') throw new IOException();
            boolean russian = line.startsWith("ru");
            if (!russian && !line.startsWith("en")) throw new IOException();
            int tab = line.indexOf('\t', 3);
            String rawWord;
            int weight;
            if (tab < 0) {
                rawWord = line.substring(3);
                weight = WordLexicon.MANUAL_WEIGHT;
            } else {
                if (line.indexOf('\t', tab + 1) >= 0) throw new IOException();
                rawWord = line.substring(3, tab);
                weight = parseWeight(line, tab + 1);
            }
            String word = WordLexicon.normalize(rawWord, russian);
            if (word == null) throw new IOException();
            WordTable.Builder words = russian ? ru : en;
            words.putMax(word, weight);
            if (words.size() > WordLexicon.CAP) throw new IOException();
        }
        throw new IOException();
    }

    private static int parseWeight(String line, int start) throws IOException {
        int len = line.length();
        if (start >= len) throw new IOException();
        long value = 0;
        for (int i = start; i < len; i++) {
            char c = line.charAt(i);
            if (c < '0' || c > '9') throw new IOException();
            value = value * 10 + (c - '0');
            if (value > WordLexicon.MAX_WEIGHT) throw new IOException();
        }
        if (value < 1) throw new IOException();
        return (int) value;
    }

    // Bound a record before allocating its string, even for files without line breaks.
    private static String readLine(BufferedReader reader, StringBuilder row) throws IOException {
        row.setLength(0);
        int c;
        while ((c = reader.read()) != -1 && c != '\n') {
            if (row.length() == MAX_LINE) throw new IOException();
            row.append((char) c);
        }
        int n = row.length();
        if (c == -1 && n == 0) return null;
        if (n > 0 && row.charAt(n - 1) == '\r') row.setLength(n - 1);
        return row.toString();
    }

    void write(OutputStream output) throws IOException {
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8), 32768);
        writer.write(HEADER);
        writer.write('\n');
        writeWords(writer, "ru\t", ru);
        writeWords(writer, "en\t", en);
        writer.write(END);
        writer.write('\n');
        writer.flush();
    }

    private static void writeWords(BufferedWriter writer, String prefix, WordTable words) throws IOException {
        String[] keys = words.keys;
        int[] weights = words.weights;
        for (int i = 0; i < keys.length; i++) {
            String word = keys[i];
            if (word == null) continue;
            writer.write(prefix);
            writer.write(word);
            int w = weights[i];
            if (w != WordLexicon.MANUAL_WEIGHT) {
                writer.write('\t');
                writer.write(Integer.toString(w));
            }
            writer.write('\n');
        }
    }

    DictionaryBackup merge(DictionaryBackup incoming) {
        WordTable mergedRu = union(ru, incoming.ru);
        if (mergedRu == null) return null;
        WordTable mergedEn = union(en, incoming.en);
        if (mergedEn == null) return null;
        return new DictionaryBackup(mergedRu, mergedEn);
    }

    private static WordTable union(WordTable current, WordTable incoming) {
        if (incoming.isEmpty()) return current;
        boolean unchanged = true;
        String[] inKeys = incoming.keys;
        int[] inWeights = incoming.weights;
        for (int i = 0; i < inKeys.length; i++) {
            String k = inKeys[i];
            if (k != null && current.weightOf(k) < inWeights[i]) {
                unchanged = false;
                break;
            }
        }
        if (unchanged) return current;
        int hint = Math.min(current.size() + incoming.size(), WordLexicon.CAP);
        WordTable.Builder merged = new WordTable.Builder(hint);
        merged.putAll(current);
        for (int i = 0; i < inKeys.length; i++) {
            String k = inKeys[i];
            if (k == null) continue;
            merged.putMax(k, inWeights[i]);
            if (merged.size() > WordLexicon.CAP) return null;
        }
        return merged.build();
    }
}
