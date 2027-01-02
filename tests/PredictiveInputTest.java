package com.dot.gigaime;

import java.io.*;
import java.nio.file.*;
import java.util.*;

import static com.dot.gigaime.TypingSmoke.require;

/** Real typing assets, synthetic input only. */
final class PredictiveInputTest {
    static void run(Path dicts, Path typing) throws IOException {
        testPhrases();
        NextWordLexicon next;
        try (InputStream input = Files.newInputStream(dicts.resolve("next-words.bin"))) {
            next = NextWordLexicon.read(input);
        }
        for (boolean ru : new boolean[]{true, false}) {
            String lang = ru ? "ru" : "en";
            WordTable words = SwipeDecoder.mergedTable(Files.newBufferedReader(dicts.resolve(lang + ".txt")),
                Files.newBufferedReader(dicts.resolve(lang + "-aosp.txt")),
                Files.newBufferedReader(dicts.resolve(lang + "-modern.txt")), ru);
            TypingModel model = TypingSmoke.loadTypingModel(typing, ru);
            TrigramModel tri = TrigramModel.fromPath(typing.resolve(lang + ".hxtr"));
            WordPredictor predictor = new WordPredictor(model, tri);
            ContextModel network;
            byte[] binary = Files.readAllBytes(typing.resolve(lang + ".context"));
            network = ContextModel.read(new ByteArrayInputStream(binary), ru);
            binary[binary.length - 1] ^= 1;
            try {
                ContextModel.read(new ByteArrayInputStream(binary), ru);
                throw new AssertionError("corrupt context model accepted");
            } catch (IOException expected) {}
            NextWordLexicon enhanced;
            try (InputStream input = Files.newInputStream(dicts.resolve("next-words.bin"))) {
                enhanced = NextWordLexicon.read(input, ru ? network : null, ru ? null : network);
            }
            require(network.matches(model), "context embeddings use the rebuilt " + lang + " IDs");
            testAfterSpace(dicts, typing, ru, network, model, tri, words, enhanced);
            testSharedRussianContext(dicts, typing, ru, network, model, tri, words, enhanced);
            testProfanityFilter(ru, model, tri, words, enhanced, next);
            String prefix = ru ? "рож" : "mes";
            String context = ru ? "с днём " : "send a text ";
            String target = ru ? "рождения" : "message";
            List<String> completion = predictor.complete(prefix, context, next, null,
                words, WordTable.EMPTY, WordTable.EMPTY);
            require(!completion.isEmpty() && completion.get(0).equals(target), lang + " context completion " + completion);
            require(completion.size() <= 3 && new HashSet<>(completion).size() == completion.size(), "unique short strip");
            for (String word : completion) require(word.startsWith(prefix) && word.length() > prefix.length()
                && !model.isBlocked(word), "completions must extend the prefix");
            List<String> fromNetwork = predictor.complete(prefix, context, enhanced, null,
                words, WordTable.EMPTY, WordTable.EMPTY);
            require(fromNetwork.get(0).equals(target), lang + " network preserves collocations");
            String[] atStart = enhanced.predict("", 0, true, ru, null, model, tri, words);
            String finish = context + "test. ";
            require(Arrays.equals(atStart, enhanced.predict(finish, finish.length(), true, ru, null, model,
                tri, words)), "sentence boundary discards prior neural history");
            require(enhanced.predict("42 ", 3, true, ru, null, model, tri, words) == null, "numeric boundary");
            String title = ru ? "Клавиат" : "Keyboar";
            require(predictor.complete(title, "", null, null, words, WordTable.EMPTY, WordTable.EMPTY)
                .contains(ru ? "Клавиатура" : "Keyboard"), "case and missing continuation table");
            for (String technical : List.of("https://", "hey @", "99", "www.", "object_", "#")) {
                require(predictor.complete(prefix, technical, next, null, words, WordTable.EMPTY, WordTable.EMPTY)
                    .isEmpty(), "technical context: " + technical);
            }
            for (String invalid : List.of("", "x", "р", "a1", "heL", "WWW", "аb", "пр-", ru ? "hel" : "при")) {
                require(predictor.complete(invalid, "", next, null, words, WordTable.EMPTY, WordTable.EMPTY)
                    .isEmpty(), "unsafe prefix: " + invalid);
            }
            String invented = ru ? "фдяшник" : "zxqkeyboard";
            String shortPrefix = invented.substring(0, 3);
            WordTable custom = WordTable.ofStrings(Set.of(invented));
            require(predictor.complete(shortPrefix, "", next, null, words, custom, custom)
                .equals(List.of(invented)), "explicit dictionary, duplicate in base and overlay");
            require(!predictor.complete(shortPrefix, "", next, null, words, WordTable.EMPTY, WordTable.EMPTY)
                .contains(invented), "no stale custom completions after deletion");
            String learned = ru ? "мелодию" : "medallion";
            String prior = ru ? "скинь мне" : "give me";
            WordProfile profile = new WordProfile();
            for (int n = 0; n < 3; n++) profile.learn(learned, prior, null, WordProfile.TYPED);
            require(predictor.complete(learned.substring(0, 2), prior + " ", next, profile,
                words, WordTable.EMPTY, WordTable.EMPTY).get(0).equals(learned), "personal phrase completes first");
            String[] expect = next.following(context, context.length(), true, ru);
            require(Arrays.asList(expect).contains(target), "the base table is intact");
            String email = "test@example.com ";
            require(predictor.complete("exa", "test@", next, profile, words, custom, custom).isEmpty(),
                "no completions inside an email");
            require(next.following(email, email.length() - 1, true, ru) == null, "no next word inside a token");
            if (!ru) {
                WordTable blocked = WordTable.ofStrings(Set.of("asshole"));
                require(!predictor.complete("assh", "", next, profile, words, blocked, blocked).contains("asshole"),
                    "no blocked completions even from imported words");
                profile.learn("asshole", "hello", null, 2);
                profile.learn("asshole", "hello", null, 2);
                String[] following = next.following("hello ", 6, true, false, profile, model, words, blocked);
                require(following != null && !Arrays.asList(following).contains("asshole"),
                    "no blocked predictions in any position");
            }
        }
        System.out.println("Predictive input: contextual RU/EN completions, dictionary, casing, profanity on/off and learning passed");
    }

    private static void testProfanityFilter(boolean ru, TypingModel filtered, TrigramModel tri,
                                            WordTable words, NextWordLexicon next, NextWordLexicon table) throws IOException {
        String word = ru ? "пиздец" : "fuck";
        String prefix = ru ? "пизд" : "fuc";
        String context = ru ? "какой" : "please";
        WordTable empty = WordTable.EMPTY;
        WordProfile profile = new WordProfile();
        for (int i = 0; i < 3; i++) profile.learn(word, context, null, WordProfile.TYPED);
        TypingModel open = filtered.withoutProfanityFilter();
        require(filtered.isBlocked(word) && !open.isBlocked(word) && tri.matches(open),
            "switching filters must preserve the original model and its trigram IDs");
        for (String common : ru ? List.of("хуй", "блять", "пиздец", "заебись", "долбоёб", "еблан", "дохуя")
                                : List.of("fuck", "fucked", "shit", "asshole")) {
            int id = open.indexOf(common);
            require(id >= 0 && filtered.indexOf(common) == id && filtered.isBlocked(id) && !open.isBlocked(id),
                "ordinary vocabulary entry in both modes " + common);
            require(open.frequencyCost(id) == filtered.frequencyCost(id) && words.weightOf(common) > 1,
                "switch changes visibility only " + common);
        }
        if (ru) {
            require(words.weightOf("заебись") >= 198 && words.weightOf("долбоёб") >= 145
                    && words.weightOf("еблан") >= 96, "retain attested weights beyond the 32k and 50k cuts");
        }
        String lead = ru ? "всё всегда " : "give a ";
        String ending = ru ? "заебись" : "fuck";
        for (TypingModel model : List.of(filtered, open, filtered)) {
            String[] row = table.following(lead, lead.length(), true, ru, null, model, words);
            require((row != null && Arrays.asList(row).contains(ending)) == (model == open),
                "table-only output obeys current filter without mutating its cached row");
        }
        if (!ru) {
            String[] original = next.following("give a ", 7, true, false, null, filtered, words);
            String[] restored = next.following("give a ", 7, true, false, null, open, words);
            require(original != null && !Arrays.asList(original).contains(word)
                    && restored != null && Arrays.asList(restored).contains(word),
                "ordinary next words, without a personal profile");
        }
        for (TypingModel model : List.of(filtered, open, filtered)) {
            boolean allow = model == open;
            WordPredictor predictor = new WordPredictor(model, tri);
            List<String> options = predictor.complete(prefix, "", next, null, words, empty, empty);
            require(options.contains(word) == allow, "ordinary completions without learning " + options);
            String title = Character.toUpperCase(prefix.charAt(0)) + prefix.substring(1);
            require(predictor.complete(title, "", next, null, words, empty, empty)
                .contains(Character.toUpperCase(word.charAt(0)) + word.substring(1)) == allow, "initial capital");
            require(predictor.complete(prefix, "https://", next, profile, words, empty, empty).isEmpty(),
                "technical guard independent of profanity");
            String[] row = next.following(context + " ", context.length() + 1, true, ru, profile, model, words);
            require((row != null && Arrays.asList(row).contains(word)) == allow, "learned phrase honors current switch");
            AutocorrectEngine engine = new AutocorrectEngine();
            if (ru) engine.setRussianModel(model, tri); else engine.setEnglishModel(model, tri);
            List<SpatialDecoder.Tap> taps = TypingSmoke.centerTaps(word, TypingSmoke.buildGrid(ru), engine, ru, false);
            require(!engine.suggest(word, taps, "", ru, false).willReplaceOnSpace, "preserve explicit typing");
            String typo = word.substring(0, word.length() - 2) + word.charAt(word.length() - 1);
            taps = TypingSmoke.centerTaps(typo, TypingSmoke.buildGrid(ru), engine, ru, false);
            require(engine.suggest(typo, taps, "", ru, false).suggestions.contains(word) == allow,
                "correction suggestions respect the same switch");
        }
        String sample = "*\tswear\t" + word + "\n*\tother\tteam\nen\tswear\tonlyen\n*\tlegacy\n";
        TypingModel.NeverSuggest rules = TypingModel.NeverSuggest.fromBuffer(
            java.nio.charset.StandardCharsets.UTF_8.encode(sample), ru ? "ru" : "en");
        TypingModel switched = filtered.withTables(null, null, rules, null).withoutProfanityFilter();
        require(!switched.isBlocked(word) && switched.isBlocked("team") && switched.isBlocked("legacy"),
            "the switch only lifts rules tagged as swear");
        require(rules.isBlocked("onlyen") != ru, "language-specific exclusions");
    }

    private static void testSharedRussianContext(Path dicts, Path typing, boolean ru, ContextModel network,
                                                TypingModel model, TrigramModel tri, WordTable words,
                                                NextWordLexicon original) throws IOException {
        RussianContinuationModel transformer;
        try (InputStream weights = Files.newInputStream(typing.resolve("ru.next"));
             InputStream pieces = Files.newInputStream(typing.resolve("ru.pieces"))) {
            transformer = RussianContinuationModel.read(weights, pieces);
        }
        NextWordLexicon full;
        try (InputStream in = Files.newInputStream(dicts.resolve("next-words.bin"))) {
            full = NextWordLexicon.read(in, ru ? network : null, ru ? null : network, transformer);
        }
        WordPredictor predictor = new WordPredictor(model, tri);
        if (!ru) {
            String en = "send a text ";
            require(full.russianScores(en, model) == null, "never use the Russian vocabulary for English");
            require(Arrays.equals(original.predict(en, en.length(), true, false, null, model, tri, words),
                full.predict(en, en.length(), true, false, null, model, tri, words)), "unchanged English continuation");
            for (String part : List.of("me", "mes", "tex")) {
                require(predictor.complete(part, en, original, null, words, WordTable.EMPTY, WordTable.EMPTY)
                    .equals(predictor.complete(part, en, full, null, words, WordTable.EMPTY, WordTable.EMPTY)),
                    "unchanged English completion");
            }
            return;
        }
        for (String invalid : List.of("", "идёт", "привет! ", "текст\n", "текст 42 ", "send a text ", "foo@site.org ")) {
            require(full.russianScores(invalid, model) == null, "blank, technical or foreign history must not leak");
        }
        String context = "до скорой ";
        RussianContinuationModel.Scores first = full.russianScores(context, model);
        require(first != null && full.russianScores("До скорой ", model) == first, "reusable Russian prediction");
        ContextModel.Query query = full.swipeContext(context, true, model);
        require(query != null && query.russian == first, "swipe uses the same prediction as completions");
        require(original.swipeContext(context, true, model).russian == null, "old-model fallback");
        int id = model.indexOf("встречи");
        float meeting = first.wordCost(id);
        require(Float.isFinite(meeting) && meeting < first.wordCost(model.indexOf("программирование")),
            "distinguish a likely completion from an unrelated word");
        for (String word : List.of("клавиатура", "программирование", "достопримечательности", "соответствующего")) {
            require(Float.isFinite(first.wordCost(model.indexOf(word))), "score words beyond the displayed suggestions");
        }
        for (String part : List.of("вс", "вст", "Вс", "Вст")) {
            List<String> options = predictor.complete(part, context, full, null, words, WordTable.EMPTY, WordTable.EMPTY);
            require(!options.isEmpty() && options.get(0).equalsIgnoreCase("встречи"), "arrival or farewell, not a generic prefix");
            for (String word : options) require(word.startsWith(part) && word.length() > part.length(),
                "neural choices must preserve the literal prefix");
            require(full.russianScores(context, model) == first, "typing another letter does not rerun the context");
        }
        String next = "на следующей ";
        full.predict(next, next.length(), true, true, null, model, tri, words);
        require(full.russianScores(next, model) != first && first.wordCost(id) == meeting,
            "new worker requests cannot mutate a published score snapshot");
        require(full.russianScores(context, model).wordCost(id) == meeting, "rebuilding the same phrase is deterministic");
        WordProfile profile = new WordProfile();
        for (int i = 0; i < 3; i++) profile.learn("встречу", "до скорой", null, WordProfile.TYPED);
        require(predictor.complete("вст", context, full, profile, words, WordTable.EMPTY, WordTable.EMPTY)
            .get(0).equals("встречу"), "a confirmed personal phrase outranks the general model");
        for (String part : List.of("в", "123", "www.", "AB", "при-")) {
            require(predictor.complete(part, context, full, null, words, WordTable.EMPTY, WordTable.EMPTY).isEmpty(),
                "do not bypass prefix policy");
        }
        Map<Character, SwipeDecoder.Point> keys = TypingSmoke.geometry(true);
        SwipeDecoder decoder = new SwipeDecoder(SwipeDecoder.withTypingVocabulary(words, model), keys,
            GestureModel.fromPath(typing));
        List<SwipeDecoder.Point> stroke = TypingSmoke.trace("привет", keys, false);
        SwipeDecoder.Result strong = decoder.rankWithContext(stroke, WordTable.EMPTY, WordTable.EMPTY, model, tri,
            model.indexOf("до"), model.indexOf("скорой"), null, query);
        require("привет".equals(strong.stripWords[0]), "a strong mismatched trace must not turn into the predicted word");
        require(decoder.rankWithContext(List.of(keys.get('в')), WordTable.EMPTY, WordTable.EMPTY, model, tri,
            -1, -1, null, query).stripWords.length == 0, "prediction cannot manufacture a gesture");
        require(full.swipeContext("", true, model) == null, "no invented context on the first swipe");
        byte[] pieces = Files.readAllBytes(typing.resolve("ru.pieces"));
        pieces[pieces.length - 1] ^= 1;
        try (InputStream weights = Files.newInputStream(typing.resolve("ru.next"))) {
            RussianContinuationModel.read(weights, new ByteArrayInputStream(pieces));
            throw new AssertionError("corrupt token mapping accepted");
        } catch (IOException expected) {}
    }

    private static void testAfterSpace(Path dicts, Path typing, boolean ru, ContextModel network, TypingModel model,
                                       TrigramModel tri, WordTable words, NextWordLexicon old) throws IOException {
        byte[] binary = Files.readAllBytes(typing.resolve("ru.next"));
        RussianContinuationModel russian = RussianContinuationModel.read(new ByteArrayInputStream(binary));
        require(russian.matches(model) == ru, "only the matching Russian vocabulary can use the continuation model");
        NextWordLexicon full;
        try (InputStream input = Files.newInputStream(dicts.resolve("next-words.bin"))) {
            full = NextWordLexicon.read(input, ru ? network : null, ru ? null : network, russian);
        }
        for (String text : List.of("", "42 ", "site@example.com ", "текст", "hello everyone ", "send a text ",
                "you and ", "сегодня я ", "мы с вами ", "теперь всё. ", "я думаю, ", "я думаю, что ",
                "недописанное начало я иду домой ")) {
            boolean fieldStart = !text.startsWith("недописанное");
            String[] before = old.predict(text, text.length(), fieldStart, ru, null, model, tri, words);
            String[] after = full.predict(text, text.length(), fieldStart, ru, null, model, tri, words);
            if (!ru || text.isEmpty() || text.endsWith(". ") || before == null && !text.endsWith(" "))
                require(Arrays.equals(before, after), "language, field and sentence boundaries");
            require(Arrays.equals(old.following(text, text.length(), fieldStart, ru),
                full.following(text, text.length(), fieldStart, ru)), "table-only lookup remains unchanged");
            if (after != null) {
                Set<String> seen = new HashSet<>();
                require(after.length > 0 && after.length <= 3, "visible candidates only");
                for (String word : after) {
                    String lower = word.toLowerCase(Locale.ROOT);
                    require(!model.isBlocked(lower) && seen.add(lower.replace('ё', 'е')), "distinct safe suggestions");
                }
            }
        }
        if (!ru) return;
        for (String text : List.of("42 ", "http://example.org ", "пароль42 ", "пример", "hello ")) {
            require(full.predict(text, text.length(), true, true, null, model, tri, words) == null,
                "no predictions on technical, foreign or unfinished input");
        }
        String context = "с днём ";
        String[] day = full.predict(context, context.length(), true, true, null, model, tri, words);
        require(day != null && day[0].equals("рождения"), "a strong collocation survives the wider search");
        for (String prefix : List.of("и всё! ", "текст\n", "42 ", "english ")) {
            String text = prefix + context;
            require(Arrays.equals(day, full.predict(text, text.length(), true, true, null, model, tri, words)),
                "no history across a language or sentence boundary");
        }
        String shortLeft = "ты не мог бы ";
        String[] modal = full.predict(shortLeft, shortLeft.length(), true, true, null, model, tri, words);
        require(modal != null && modal.length == 3, "complete Russian strip at a word boundary");
        String right = shortLeft + "чужой текст";
        require(Arrays.equals(modal, full.predict(right, shortLeft.length(), true, true, null, model, tri, words)),
            "right-hand text cannot help an earlier prediction");
        require(Arrays.equals(full.predict("хвост " + shortLeft, 6 + shortLeft.length(), false, true, null, model, tri, words),
            full.predict("начало " + shortLeft, 7 + shortLeft.length(), false, true, null, model, tri, words)),
            "discard the fragment at the left edge of the editor window");
        WordProfile profile = new WordProfile();
        Set<String> learned = Set.of("адрес", "ссылку", "файл");
        for (String word : learned) for (int i = 0; i < 2; i++) profile.learn(word, "скинь мне", null, WordProfile.TYPED);
        String request = "скинь мне ";
        String[] personal = full.predict(request, request.length(), true, true, profile, model, tri, words);
        require(learned.equals(Set.of(personal)), "all three confirmed choices outrank the general model");
        require(Arrays.equals(modal, full.predict(shortLeft, shortLeft.length(), true, true, null, model, tri, words)),
            "an intervening user-specific query cannot change a general result");
        for (int n : new int[]{0, 12, binary.length - 1, binary.length}) {
            byte[] copy = Arrays.copyOf(binary, n);
            if (n == binary.length) copy[n - 1] ^= 1;
            try {
                RussianContinuationModel.read(new ByteArrayInputStream(copy));
                throw new AssertionError("corrupt or truncated Russian continuation model accepted");
            } catch (IOException expected) {}
        }
    }

    private static void testPhrases() throws IOException {
        int[] day = {2000};
        WordProfile recent = new WordProfile(() -> day[0]);
        WordTable personal = WordTable.ofStrings(Set.of("созвон", "совещание", "сотрудники", "согласование",
            "сопоставление", "соседи", "проект"));
        recent.learn("созвон", null, null, WordProfile.ALTERNATIVE);
        require(recent.completions("со", personal) == null, "one weighted choice cannot impersonate repeats");
        recent.learn("созвон", null, null, WordProfile.TYPED);
        recent.learn("проект", null, null, WordProfile.TYPED);
        recent.learn("проект", null, null, WordProfile.TYPED);
        require("проект".equals(recent.completions("пр", personal)[0]), "two confirmed uses unlock a prefix");
        for (String word : List.of("совещание", "сотрудники", "согласование", "сопоставление", "соседи")) {
            for (int i = 0; i < 3; i++) recent.learn(word, null, null, WordProfile.TYPED);
        }
        require(Arrays.asList(recent.completions("созв", personal)).contains("созвон"),
            "frequent words survive competition under their short prefix");
        require(recent.completions("созв", WordTable.EMPTY) == null, "removed words stop completing");
        String[] exact = recent.completions("совещ", personal);
        require(Arrays.equals(exact, new String[]{"совещание"}), "long prefix excludes unrelated choices");
        day[0] += 240;
        require(recent.completions("созв", personal) == null, "unused completions age out");
        day[0] = 2000;
        WordProfile profile = new WordProfile(() -> day[0]);
        WordTable table = WordTable.ofStrings(Set.of("ссылку", "адрес", "файл", "чай", "кофе"));
        String[] base = {"его", "её", "это"};
        for (int n = 0; n < 2; n++) {
            profile.learn("ссылку", "скинь мне", null, 1);
            profile.learn("файл", "скинь мне", null, 1);
            profile.learn("адрес", "скинь мне", null, 1);
        }
        String[] multi = profile.predict("скинь мне", base, table);
        require(Set.of(multi).equals(Set.of("ссылку", "адрес", "файл")), "three alternating choices must survive");
        require(profile.predict("покажи мне", base, table) == base, "phrase does not leak to other contexts");
        profile.learn("кофе", "хочу", null, WordProfile.ALTERNATIVE);
        require(profile.predict("хочу", null, table) == null, "one explicit choice is one observation");
        profile.learn("кофе", "хочу", null, WordProfile.TYPED);
        require("кофе".equals(profile.predict("я хочу", null, table)[0]), "fallback to an independently learned pair");
        require(profile.swipeBonus("чай", "кофе", "я хочу") > profile.swipeBonus("чай", "кофе", "неси"),
            "ambiguous swipe should benefit from a confirmed phrase");
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        profile.write(new DataOutputStream(data));
        WordProfile restored = WordProfile.read(new DataInputStream(new ByteArrayInputStream(data.toByteArray())),
            () -> day[0]);
        require(Arrays.equals(restored.predict("скинь мне", base, table), multi), "persistent alternatives");
        String[] less = restored.predict("скинь мне", base, WordTable.ofStrings(Set.of("адрес")));
        require(Arrays.equals(less, new String[]{"адрес", "его", "её"}), "removed words leave room for other choices");
        day[0] += 150;
        require(restored.predict("скинь мне", base, table) == base, "stale phrases decay");
    }
}
