package com.dot.gigaime;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import static com.dot.gigaime.TypingSmoke.require;

final class GestureModelTest {
    static void run(Path dicts, Path typing) throws IOException {
        byte[] bytes = Files.readAllBytes(typing.resolve("gesture.bin"));
        GestureModel classic = GestureModel.read(new ByteArrayInputStream(bytes));
        byte[] corrupt = bytes.clone();
        corrupt[corrupt.length / 2] ^= 1;
        for (byte[] bad : List.of(corrupt, new byte[0], new byte[bytes.length], Arrays.copyOf(bytes, bytes.length - 1),
                Arrays.copyOf(bytes, bytes.length + 1))) {
            try {
                GestureModel.read(new ByteArrayInputStream(bad));
                throw new AssertionError("Invalid gesture model accepted");
            } catch (IOException expected) {}
        }
        GestureModel model = GestureModel.fromPath(typing);
        require(classic.russian == null && model.russian != null, "optional Russian network and legacy reader");
        byte[] ruBytes = Files.readAllBytes(typing.resolve("ru.swipe"));
        byte[] changed = ruBytes.clone();
        changed[changed.length / 2] ^= 0x40;
        for (byte[] bad : List.of(new byte[0], bytes, changed, Arrays.copyOf(ruBytes, ruBytes.length - 1),
                Arrays.copyOf(ruBytes, ruBytes.length + 1))) {
            try {
                classic.withRussian(new ByteArrayInputStream(bad));
                throw new AssertionError("Invalid Russian swipe extension accepted");
            } catch (IOException expected) {}
            require(classic.russian == null, "failed extension must not damage the fallback");
        }
        for (boolean ru : new boolean[]{true, false}) {
            String lang = ru ? "ru" : "en";
            Map<Character, SwipeDecoder.Point> keys = TypingSmoke.geometry(ru);
            WordTable words = SwipeDecoder.mergedTable(Files.newBufferedReader(dicts.resolve(lang + ".txt")),
                Files.newBufferedReader(dicts.resolve(lang + "-aosp.txt")),
                Files.newBufferedReader(dicts.resolve(lang + "-modern.txt")), ru);
            SwipeDecoder decoder = new SwipeDecoder(words, keys, model);
            TypingModel language = TypingSmoke.loadTypingModel(typing, ru);
            TrigramModel tri = TrigramModel.fromPath(typing.resolve(lang + ".hxtr"));
            String swear = ru ? "пиздец" : "fuck";
            List<SwipeDecoder.Point> exact = TypingSmoke.trace(swear, keys, false);
            TypingModel unfiltered = language.withoutProfanityFilter();
            SwipeDecoder.Result allowed = decoder.rankWithContext(exact, WordTable.EMPTY, WordTable.EMPTY,
                unfiltered, tri, -1, -1);
            require(allowed.stripWords.length > 0 && swear.equals(allowed.stripWords[0]),
                "ordinary built-in swipe when filter disabled " + Arrays.toString(allowed.stripWords));
            SwipeDecoder.Result hidden = decoder.rankWithContext(exact, WordTable.EMPTY, WordTable.EMPTY,
                language, tri, -1, -1);
            require(!Arrays.asList(hidden.stripWords).contains(swear) && !Arrays.asList(hidden.runnerUps).contains(swear),
                "re-enabling filter protects the strip and repair candidates of a warm decoder");
            SwipeDecoder.Result imported = decoder.rankWithContext(exact, WordTable.ofStrings(Set.of(swear)),
                WordTable.EMPTY, language, tri, -1, -1);
            require(!Arrays.asList(imported.stripWords).contains(swear) && !Arrays.asList(imported.runnerUps).contains(swear),
                "dictionary imports must not bypass the switch");
            if (ru) testRussian(keys, model, decoder, language, tri);
            else {
                require(RussianSwipeModel.Layout.create(keys) == null, "no Russian features on QWERTY");
                SwipeDecoder old = new SwipeDecoder(words, keys, classic);
                for (String word : List.of("ready", "morning", "people", "beautiful", "birthday")) {
                    List<SwipeDecoder.Point> pts = TypingSmoke.trace(word, keys, true);
                    SwipeDecoder.Result a = old.rankWithContext(pts, WordTable.EMPTY, WordTable.EMPTY, language, tri, -1, -1);
                    SwipeDecoder.Result b = decoder.rankWithContext(pts, WordTable.EMPTY, WordTable.EMPTY, language, tri, -1, -1);
                    require(Arrays.equals(a.stripWords, b.stripWords) && Arrays.equals(a.runnerUps, b.runnerUps)
                        && Arrays.equals(a.runnerUpDeltas, b.runnerUpDeltas), "English swipe result unchanged");
                }
            }
            // Fast turns, an imprecise lift and changing keyboard heights. Keep the
            // app layout (including ъ), even when public recordings use other rows.
            for (float height : new float[]{.84f, 1.21f}) {
                Map<Character, SwipeDecoder.Point> layout = new HashMap<>();
                keys.forEach((c, p) -> layout.put(c, new SwipeDecoder.Point(p.x, 3f + height * p.y)));
                SwipeDecoder scaled = new SwipeDecoder(words, layout, model);
                for (String word : ru ? List.of("объект", "подъезд", "клавиатура", "сегодня", "здравствуйте")
                                      : List.of("tomorrow", "keyboard", "recognition", "question", "people")) {
                    List<SwipeDecoder.Point> trace = TypingSmoke.trace(word, layout, true);
                    SwipeDecoder.Point end = trace.get(trace.size() - 1);
                    trace.add(new SwipeDecoder.Point(end.x + .26f, end.y + .05f));
                    trace.add(new SwipeDecoder.Point(end.x + .47f, end.y + .08f));
                    SwipeDecoder.Result r = scaled.rankWithContext(trace, WordTable.EMPTY, WordTable.EMPTY,
                        language, tri, -1, -1);
                    require(Arrays.asList(r.stripWords).contains(word), "recover near lift: " + word);
                    require(new HashSet<>(Arrays.asList(r.stripWords)).size() == r.stripWords.length,
                        "unique words after reranking");
                    for (int j = 0; j < r.runnerUps.length; j++) {
                        require(!r.runnerUps[j].equals(r.stripWords[0]) && Float.isFinite(r.runnerUpDeltas[j])
                            && r.runnerUpDeltas[j] >= 0, "valid secondary costs");
                    }
                }
            }
            SwipeDecoder.Point p = keys.get(ru ? 'р' : 'h');
            require(decoder.decode(Arrays.asList(p, p, p, p, p, p)) == null, "a stationary touch is not a swipe");
            require(decoder.decode(Arrays.asList(p, new SwipeDecoder.Point(Float.NaN, 0), p)) == null,
                "invalid samples cannot win a match");
            require(decoder.decode(Arrays.asList(new SwipeDecoder.Point(-3, -3), p)) == null,
                "start outside the keyboard");
            for (String word : ru ? List.of("привет", "домой", "спасибо", "завтра", "что-то", "клавиатура")
                                  : List.of("hello", "people", "thanks", "tomorrow", "keyboard", "because")) {
                List<SwipeDecoder.Point> trace = TypingSmoke.trace(word.replace("-", ""), keys, true);
                List<SwipeDecoder.Point> repeated = new ArrayList<>();
                for (SwipeDecoder.Point point : trace) { repeated.add(point); repeated.add(point); }
                String[] strip = decoder.rank(trace);
                require(strip.length > 0 && word.equals(strip[0]), "precise swipe " + word + " " + Arrays.toString(strip));
                require(Arrays.equals(strip, decoder.rank(repeated)), "stable on duplicate samples");
                require(Arrays.equals(strip, decoder.rank(trace)), "deterministic repeated decode");
            }
            String manual = ru ? "фдя" : "zxqyx";
            require(decoder.rank(TypingSmoke.trace(manual, keys, false), Set.of(manual))[0].equals(manual),
                "gesture scoring preserves manual words");
        }
        System.out.println("Gesture model: Russian inference, fallback, private vocabulary, filters, EN parity and invalid gestures passed");
    }

    private static void testRussian(Map<Character, SwipeDecoder.Point> keys, GestureModel model, SwipeDecoder decoder,
                                    TypingModel tm, TrigramModel tri) throws IOException {
        RussianSwipeModel.Layout layout = RussianSwipeModel.Layout.create(keys);
        require(layout != null, "Russian screen layout");
        Map<Character, SwipeDecoder.Point> partial = new HashMap<>(keys);
        partial.remove('ю');
        require(RussianSwipeModel.Layout.create(partial) == null, "incomplete layout uses the geometric path");
        List<SwipeDecoder.Point> pts = TypingSmoke.trace("воскресенье", keys, true);
        float[] output = model.russian.evaluate(layout, pts);
        require(output != null && output.length >= 48 * 33, "native Russian swipe model ran without previous text");
        for (float v : output) require(Float.isFinite(v), "finite Russian activations");
        float[] copy = output.clone();
        float[] other = model.russian.evaluate(layout, TypingSmoke.trace("работает", keys, true));
        require(other != null && !Arrays.equals(other, output) && Arrays.equals(copy, output),
            "independent overlapping swipe results");
        List<SwipeDecoder.Point> twice = new ArrayList<>();
        for (SwipeDecoder.Point p : pts) { twice.add(p); twice.add(p); }
        require(Arrays.equals(copy, model.russian.evaluate(layout, twice)), "duplicate position samples carry no extra evidence");
        List<SwipeDecoder.Point> timed = new ArrayList<>();
        for (int i = 0; i < pts.size(); ++i) {
            SwipeDecoder.Point p = pts.get(i);
            timed.add(new SwipeDecoder.Point(p.x, p.y, i * 12));
        }
        float[] withTiming = model.russian.evaluate(layout, timed);
        require(withTiming != null && !Arrays.equals(copy, withTiming), "timed gestures use movement speed");
        SwipeDecoder.Point last = pts.get(pts.size() - 1);
        timed.set(timed.size() - 1, new SwipeDecoder.Point(last.x, last.y, 0));
        require(Arrays.equals(copy, model.russian.evaluate(layout, timed)), "invalid timing falls back to coordinates alone");
        require(model.russian.evaluate(layout, Collections.nCopies(10, pts.get(0))) == null, "no motion, no word");
        twice.add(new SwipeDecoder.Point(Float.NaN, 0));
        require(model.russian.evaluate(layout, twice) == null, "discard nonfinite coordinates before native inference");

        for (String word : List.of("ясненько", "сфоткай", "пожалуйста", "подъезд")) {
            List<SwipeDecoder.Point> stroke = TypingSmoke.trace(word, keys, false);
            SwipeDecoder.Result r = decoder.rankWithContext(stroke, WordTable.EMPTY, WordTable.EMPTY, tm, tri, -1, -1);
            require(r.stripWords.length > 0 && word.equals(r.stripWords[0]),
                "Russian swipe without context " + word + " " + Arrays.toString(r.stripWords));
        }
        java.nio.ByteBuffer list = java.nio.charset.StandardCharsets.UTF_8.encode("ru\tсфоткай\n");
        TypingModel filtered = tm.withTables(null, null, TypingModel.NeverSuggest.fromBuffer(list, "ru"), null);
        SwipeDecoder.Result safe = decoder.rankWithContext(TypingSmoke.trace("сфоткай", keys, false),
            WordTable.EMPTY, WordTable.EMPTY, filtered, tri, -1, -1);
        require(!Arrays.asList(safe.stripWords).contains("сфоткай") && !Arrays.asList(safe.runnerUps).contains("сфоткай"),
            "extra words obey the application blocklist");
        String personal = "фдясэл";
        SwipeDecoder.Result manual = decoder.rankWithContext(TypingSmoke.trace(personal, keys, false),
            WordTable.EMPTY, WordTable.ofStrings(Set.of(personal)), tm, tri, -1, -1);
        require(manual.stripWords.length > 0 && personal.equals(manual.stripWords[0]), "preserve a precise personal swipe");
    }
}
