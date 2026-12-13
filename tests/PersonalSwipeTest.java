package com.dot.gigaime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.dot.gigaime.TypingSmoke.require;

final class PersonalSwipeTest {
    private static SwipeDecoder.Result rank(SwipeDecoder decoder, List<SwipeDecoder.Point> trace,
                                            WordProfile profile) {
        return decoder.rankWithContext(trace, WordTable.EMPTY, WordTable.EMPTY, null, null, -1, -1, profile);
    }

    static void run(Path dictsDir, Path typingDir) throws IOException {
        WordTable table = SwipeDecoder.mergedTable(Files.newBufferedReader(dictsDir.resolve("ru.txt")),
            Files.newBufferedReader(dictsDir.resolve("ru-aosp.txt")),
            Files.newBufferedReader(dictsDir.resolve("ru-modern.txt")), true);
        Map<Character, SwipeDecoder.Point> keys = TypingSmoke.geometry(true);
        SwipeDecoder ru = new SwipeDecoder(table, keys);
        TypingModel model = TypingSmoke.loadTypingModel(typingDir, true);
        TrigramModel tri = TrigramModel.fromPath(typingDir.resolve("ru.hxtr"));
        List<SwipeDecoder.Point> trace = TypingSmoke.trace("бал", keys, false);
        WordProfile profile = new WordProfile();
        SwipeDecoder.Result original = ru.rankWithContext(trace, WordTable.EMPTY, WordTable.EMPTY,
            model, tri, -1, -1);
        SwipeDecoder.Result fresh = ru.rankWithContext(trace, WordTable.EMPTY, WordTable.EMPTY,
            model, tri, -1, -1, profile);
        require("бал".equals(original.stripWords[0]) && "балл".equals(original.stripWords[1])
            && Arrays.equals(original.stripWords, fresh.stripWords)
            && Arrays.equals(original.runnerUps, fresh.runnerUps)
            && Arrays.equals(original.runnerUpDeltas, fresh.runnerUpDeltas), "empty profile preserves swipe results");
        for (int i = 0; i < 4; i++) profile.learn("балл", null, "бал", 4);
        SwipeDecoder.Result picked = ru.rankWithContext(trace, WordTable.EMPTY, WordTable.EMPTY,
            model, tri, -1, -1, profile);
        require("балл".equals(picked.stripWords[0])
            && Set.of(original.stripWords).equals(Set.of(picked.stripWords)), "personal choice only reorders admitted words");
        require("бал".equals(picked.runnerUps[0]) && picked.runnerUpDeltas[0] == 0f
            && !Arrays.asList(picked.runnerUps).contains("балл")
            && picked.runnerUps.length == original.runnerUps.length, "retro candidates follow the new primary");
        require("бал".equals(ru.rankWithContext(trace, WordTable.EMPTY, WordTable.EMPTY,
            model, tri, -1, model.indexOf("выпускной"), profile).stripWords[0]), "keep выпускной бал");
        for (int i = 0; i < 4; i++) profile.learn("бал", null, "балл", 4);
        require("бал".equals(rank(ru, trace, profile).stripWords[0]), "correcting back undoes preference");
        require("балл".equals(ru.rankWithContext(trace, WordTable.EMPTY, WordTable.EMPTY,
            model, tri, -1, model.indexOf("проходной"), profile).stripWords[0]), "keep проходной балл");
        checkEnglish();
        System.out.println("Personal swipe ranking: RU/EN ambiguity, reversal, context, geometry and thresholds passed");
    }

    private static void checkEnglish() {
        // A straight track of length 4. A parallel shift d makes the geometric cost 1.78*d*d.
        Map<Character, SwipeDecoder.Point> keys = Map.of('c', new SwipeDecoder.Point(0, 0),
            'a', new SwipeDecoder.Point(2, 0), 't', new SwipeDecoder.Point(4, 0),
            'r', new SwipeDecoder.Point(4, .4f));
        SwipeDecoder en = new SwipeDecoder(List.of(new SwipeDecoder.Entry("cat", 2000),
            new SwipeDecoder.Entry("catt", 600)), keys);
        WordProfile profile = new WordProfile();
        for (int i = 0; i < 8; i++) profile.learn("catt", null, "cat", 4);
        List<SwipeDecoder.Point> precise = List.of(keys.get('c'), keys.get('t'));
        require("cat".equals(rank(en, precise, null).stripWords[0])
            && "catt".equals(rank(en, precise, profile).stripWords[0]), "same English path switches when learned");
        List<SwipeDecoder.Point> borderline = List.of(new SwipeDecoder.Point(0, .76f), new SwipeDecoder.Point(4, .76f));
        require(Arrays.equals(rank(en, borderline, profile).stripWords, new String[]{"cat", "catt"}),
            "an alternative exceeding the primary cutoff cannot be inserted first");
        require(rank(en, List.of(new SwipeDecoder.Point(0, .77f), new SwipeDecoder.Point(4, .77f)), profile)
            .stripWords.length == 0, "personalization cannot rescue a rejected trace");

        // The large built-in frequency of car almost offsets its distinctly worse geometry.
        SwipeDecoder distinct = new SwipeDecoder(List.of(new SwipeDecoder.Entry("cat", 20),
            new SwipeDecoder.Entry("car", 10000)), keys);
        WordProfile common = new WordProfile();
        for (int i = 0; i < 100; i++) common.learn("car", null, "cat", 4);
        SwipeDecoder.Result baseline = rank(distinct, precise, null);
        require("cat".equals(baseline.stripWords[0]) && baseline.runnerUpDeltas[0] < common.swipeBonus("cat", "car")
            && "cat".equals(rank(distinct, precise, common).stripWords[0]), "precise geometry beats a strong profile");
    }
}
