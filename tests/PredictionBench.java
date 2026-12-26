package com.dot.gigaime;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.GZIPInputStream;

/** Replay the same text through the shipped table and through the complete predictor.
 * The old table may have seen the typing-gate corpora. Supply an independent TSV to
 * benchmark distribution shift. Prints only aggregate metrics, never sentence contents.
 */
public final class PredictionBench {
    private static final class Hits {
        int n, one, strip, shown;

        void add(String target, String[] choices, int limit) {
            n++;
            if (choices == null || choices.length == 0) return;
            shown++;
            for (int i = 0; i < Math.min(choices.length, limit); i++) {
                if (fold(choices[i]).equals(target)) {
                    if (i == 0) one++;
                    strip++;
                    break;
                }
            }
        }

        void print(String label) {
            if (n == 0) return;
            System.out.printf(Locale.ROOT, "  %-22s n=%d top-1 %d (%.2f%%), strip %d (%.2f%%), shown %.2f%%%n",
                label, n, one, one * 100.0 / n, strip, strip * 100.0 / n, shown * 100.0 / n);
        }
    }

    private static String fold(String token) {
        return token.toLowerCase(Locale.ROOT).replace('ё', 'е').replace('\u2019', '\'');
    }

    // A controlled frequency experiment, not an estimate of accuracy for any real user.
    // Includes competing prefixes, e.g. созвон, согласование, сотрудники.
    private static void replayPreferences(boolean ru, WordTable table, WordPredictor predictor,
                                          NextWordLexicon next, TypingModel model, ContextModel context) throws IOException {
        String[] vocabulary = ru ? new String[]{
            "созвон", "переговоры", "согласование", "андроид", "распознавание", "поставщик", "релиза",
            "приложение", "команда", "договор", "платеж", "скачивание", "интерфейс", "сотрудники",
            "ссылка", "сегодня", "описание", "файл", "отправлю", "обсудим"
        } : new String[]{
            "keyboard", "preview", "android", "deployment", "document", "payment", "profile", "application",
            "calculator", "pipeline", "interface", "discussion", "tomorrow", "confirmation", "notification",
            "requirements", "update", "transfer", "delivery", "platform"
        };
        WordProfile profile = new WordProfile(() -> 1000);
        for (int repeat = 0; repeat <= 3; repeat++) {
            if (ru) profile.bindRussian(model, context);
            Hits visible = new Hits();
            for (String word : vocabulary) {
                String prefix = word.substring(0, 2);
                List<String> options = predictor.complete(prefix, "", next, profile, table, WordTable.EMPTY, WordTable.EMPTY);
                visible.add(fold(word), options.toArray(new String[0]), table.contains(prefix) ? 3 : 2);
            }
            visible.print((ru ? "ru" : "en") + " profile after " + repeat);
            for (String word : vocabulary) if (table.contains(word)) profile.learn(word, null, null, WordProfile.TYPED);
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            WordProfile[] pair = {new WordProfile(), new WordProfile()};
            pair[ru ? 0 : 1] = profile;
            WordProfile.writeProfiles(new DataOutputStream(data), pair);
            profile = WordProfile.readProfiles(new DataInputStream(new ByteArrayInputStream(data.toByteArray())),
                () -> 1000)[ru ? 0 : 1];
        }
    }

    // Chronological replay. A word becomes eligible only once the next
    // letter confirms it. Never show the reference to the model before scoring.
    private static final class Replay {
        final WordProfile profile = new WordProfile(() -> 1000);
        final Hits next = new Hits(), two = new Hits(), three = new Hits();
        final Hits[] cold = {new Hits(), new Hits(), new Hits()};
        final Hits[] personal = {new Hits(), new Hits(), new Hits()};
        String pending, previous;
        int end;

        void clearContext() {
            pending = previous = null;
            end = -1;
        }

        void confirm(String text, int start) {
            if (pending == null || start != end + 1 || text.charAt(end) != ' ') {
                clearContext();
                return;
            }
            profile.learn(pending, previous, null, WordProfile.TYPED);
            previous = previous == null ? pending : previous.substring(previous.lastIndexOf(' ') + 1) + " " + pending;
        }

        void stage(String word, int position, String left, boolean ru, TypingModel model, WordTable table) {
            String lower = WordLexicon.normalize(word, ru);
            if (lower == null || TokenPolicy.shouldSkipToken(word, left) || model.isBlocked(lower)
                    || !table.contains(lower)) {
                clearContext();
                return;
            }
            pending = lower;
            end = position;
        }

        void print() {
            next.print("personal next");
            two.print("personal prefix 2");
            three.print("personal prefix 3");
            String[] bins = {"new", "seen once", "repeated"};
            for (int i = 0; i < bins.length; i++) {
                cold[i].print("2 off " + bins[i]);
                personal[i].print("2 on " + bins[i]);
            }
        }
    }

    public static void main(String[] args) throws IOException {
        boolean ru = args[0].equals("ru");
        String lang = ru ? "ru" : "en";
        Path models = Path.of("app/src/main/assets/typing"), dicts = models.resolveSibling("dictionaries");
        WordTable table = SwipeDecoder.mergedTable(Files.newBufferedReader(dicts.resolve(lang + ".txt")),
            Files.newBufferedReader(dicts.resolve(lang + "-aosp.txt")),
            Files.newBufferedReader(dicts.resolve(lang + "-modern.txt")), ru);
        TypingModel model = TypingModel.fromPath(models.resolve(lang + ".hextm")).withTables(null, null,
            TypingModel.NeverSuggest.fromPath(models.resolve("never-suggest.tsv"), lang), null);
        TrigramModel tri = TrigramModel.fromPath(models.resolve(lang + ".hxtr"));
        table = SwipeDecoder.withTypingVocabulary(table, model);
        WordPredictor predictor = new WordPredictor(model, tri);
        NextWordLexicon base, enhanced;
        ContextModel context;
        try (InputStream a = Files.newInputStream(dicts.resolve("next-words.bin"));
             InputStream b = Files.newInputStream(dicts.resolve("next-words.bin"));
             InputStream c = Files.newInputStream(models.resolve(lang + ".context"))) {
            context = ContextModel.read(c, ru);
            base = NextWordLexicon.read(a);
            RussianContinuationModel russian = null;
            if (ru) try (InputStream input = Files.newInputStream(models.resolve("ru.next"));
                        InputStream index = Files.newInputStream(models.resolve("ru.pieces"));
                        InputStream style = Files.newInputStream(models.resolve("ru.style"))) {
                context.loadStyle(style);
                russian = RussianContinuationModel.read(input, index);
            }
            enhanced = NextWordLexicon.read(b, ru ? context : null, ru ? null : context, russian);
        }
        replayPreferences(ru, table, predictor, enhanced, model, context);
        Pattern pattern = Pattern.compile(ru ? "[а-яёА-ЯЁ]+(?:-[а-яёА-ЯЁ]+)*" : "[a-zA-Z]+(?:['’][a-zA-Z]+)*");
        boolean replay = args.length >= 2 && args[1].equals("--stream");
        for (int file = replay ? 2 : 1; file < args.length; file++) {
            Replay stream = replay ? new Replay() : null;
            if (ru && stream != null) stream.profile.bindRussian(model, context);
            Hits stock = new Hits(), updated = new Hits(), two = new Hits(), three = new Hits();
            int sentences = 0;
            Path path = Path.of(args[file]);
            try (InputStream raw = Files.newInputStream(path);
                 BufferedReader reader = new BufferedReader(new InputStreamReader(
                    args[file].endsWith(".gz") ? new GZIPInputStream(raw) : raw, StandardCharsets.UTF_8))) {
                String line;
                while (sentences < 5000 && (line = reader.readLine()) != null) {
                    sentences++;
                    String text = line.substring(line.indexOf('\t') + 1);
                    if (stream != null) stream.clearContext();
                    Matcher token = pattern.matcher(text);
                    while (token.find()) {
                        int start = token.start();
                        if (start > 0 && !NextWordLexicon.whitespace(text.charAt(start - 1))) continue;
                        String left = text.substring(Math.max(0, start - NextWordLexicon.CONTEXT), start);
                        String word = token.group(), target = fold(word);
                        if (start > 0) {
                            stock.add(target, base.following(left, left.length(), start == left.length(), ru), 3);
                            updated.add(target, enhanced.predict(left, left.length(), start == left.length(), ru, null, model, tri), 3);
                        }
                        if (stream != null) {
                            if (start > 0) {
                                stream.next.add(target, enhanced.predict(left, left.length(), start == left.length(),
                                    ru, stream.profile, model, tri, table), 3);
                            }
                            stream.confirm(text, start);
                            stream.stage(word, token.end(), left, ru, model, table);
                        }
                        if (word.length() < 4) continue;
                        for (int i = 2; i <= 3; i++) {
                            String prefix = word.substring(0, i);
                            List<String> options = predictor.complete(prefix, left, enhanced, null,
                                table, WordTable.EMPTY, WordTable.EMPTY);
                            String key = WordLexicon.normalize(prefix, ru);
                            int visible = key == null || table.contains(key) ? 3 : 2;
                            String[] original = options.toArray(new String[0]);
                            (i == 2 ? two : three).add(target, original, visible);
                            if (stream != null) {
                                String[] learned = predictor.complete(prefix, left, enhanced, stream.profile, table,
                                    WordTable.EMPTY, WordTable.EMPTY).toArray(new String[0]);
                                (i == 2 ? stream.two : stream.three).add(target, learned, visible);
                                if (i == 2) {
                                    float strength = stream.profile.affinity(word);
                                    int bin = strength == 0 ? 0 : strength < .20f ? 1 : 2;
                                    stream.cold[bin].add(target, original, visible);
                                    stream.personal[bin].add(target, learned, visible);
                                }
                            }
                        }
                    }
                }
            }
            System.out.println(lang + " " + path.getFileName() + " (" + sentences + " sentences)");
            stock.print("next: table only");
            updated.print("next: with context");
            two.print("4+ letters, prefix 2");
            three.print("4+ letters, prefix 3");
            if (stream != null) stream.print();
        }
    }
}
