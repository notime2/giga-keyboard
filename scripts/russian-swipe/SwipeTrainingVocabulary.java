package com.dot.gigaime;

import java.io.BufferedWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Identify words that are already allowed by the keyboard's independent dictionaries. */
public final class SwipeTrainingVocabulary {
    public static void main(String[] args) throws Exception {
        Path typing = Path.of("app/src/main/assets/typing");
        Path d = typing.resolveSibling("dictionaries");
        var blocked = TypingModel.NeverSuggest.fromPath(typing.resolve("never-suggest.tsv"), "ru");
        TypingModel model = TypingModel.fromPath(typing.resolve("ru.hextm")).withTables(null, null, blocked, null);
        WordTable table = SwipeDecoder.mergedTable(Files.newBufferedReader(d.resolve("ru.txt")),
            Files.newBufferedReader(d.resolve("ru-aosp.txt")), Files.newBufferedReader(d.resolve("ru-modern.txt")), true);
        table = SwipeDecoder.withTypingVocabulary(table, model);
        CompactValidWords valid = CompactValidWords.fromPath(typing.resolve("ru.validb"));
        Set<String> spoken = new HashSet<>();
        for (String line : Files.readAllLines(d.resolve("ru.txt"))) {
            spoken.add(line.split(" ")[0].toLowerCase(Locale.ROOT));
        }
        Set<String> have = new HashSet<>();
        try (BufferedWriter output = Files.newBufferedWriter(Path.of(args[1]))) {
            for (String word : table.keys) {
                if (word == null || blocked.isBlocked(word)) continue;
                String folded = word.replace('ё', 'е');
                if (have.add(folded)) output.write(folded + "\tswipe\n");
            }
            for (String line : Files.readAllLines(Path.of(args[0]))) {
                String word = line.substring(0, line.indexOf('\t'));
                if (have.contains(word) || blocked.isBlocked(word) || WordLexicon.normalize(word, true) == null) continue;
                String source = model.indexOf(word) >= 0 ? "typing" : spoken.contains(word) ? "spoken"
                    : valid.contains(word) ? "valid" : "other";
                output.write(word + "\t" + source + "\n");
            }
        }
    }
}
