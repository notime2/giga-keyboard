package com.dot.gigaime;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static com.dot.gigaime.TypingSmoke.require;

/** Separate the learned motion from the user's choice of word. */
final class PersonalAdaptationTest {
    private static final double SCALE = 10.0 / 1080;

    static void run(TouchPlane ru, TouchPlane en, Path dictionaries, Path typing) throws Exception {
        motion(ru, en);
        language(dictionaries, typing);
        System.out.println("Personal adaptation: trajectory, feedback guards, Russian style, aging, storage and migration passed");
    }

    // Same vertical displacement in the middle, opposite horizontal errors at the ends.
    private static List<SwipeDecoder.Point> path(TouchPlane kb, String word, double d) {
        List<SwipeDecoder.Point> points = new ArrayList<>();
        for (int step = 0; step <= 60; step++) {
            double t = step / 60.0, u = (word.length() - 1) * t;
            int i = Math.min(word.length() - 2, (int) u);
            TouchPlane.Rect a = kb.caps[kb.slotOf(word.charAt(i))];
            TouchPlane.Rect b = kb.caps[kb.slotOf(word.charAt(i + 1))];
            double x = a.centerX() + (b.centerX() - a.centerX()) * (u - i);
            double y = a.centerY() + (b.centerY() - a.centerY()) * (u - i);
            x += d * (2 * t - 1) * kb.pitchX;
            y += d * Math.sin(Math.PI * t) * kb.pitchY;
            points.add(new SwipeDecoder.Point((float) (x * SCALE), (float) (y * SCALE), 9 * step));
        }
        return points;
    }

    private static void motion(TouchPlane ru, TouchPlane en) {
        AdaptiveSwipeModel m = new AdaptiveSwipeModel();
        AdaptiveSwipeLabels labels = new AdaptiveSwipeLabels(m);
        List<SwipeDecoder.Point> p = path(ru, "сон", .24);
        require(m.rectifyTrace(ru, SCALE, p) == p, "cold adapter is neutral");
        long time = 0;
        for (int i = 0; i < 7; ++i) {
            time += 40000;
            labels.onFieldChange(i == 0);
            labels.onSwipeCommitted(ru, SCALE, p, "сон", time);
            if (i == 1) labels.onBackspace();
            if (i == 2) labels.onCursorMove();
            if (i == 3) labels.onGeometryChange(en.geometryKey);
            if (i == 4) labels.onRetroactiveMutation();
            if (i == 5) labels.onFieldChange(false);
            labels.confirmPending(ru, time + (i == 6 ? 31000 : 100));
        }
        require(m.confirmedPaths(ru) == 0, "discard stale or sensitive motion");
        labels.onSwipeCommitted(en, SCALE, path(en, "cat", .23), "cat", time + 10);
        labels.confirmPending(en, time + 100);
        require(m.confirmedPaths(en) == 0 && m.confirmedPaths(ru) == 0, "Russian motion never borrows English labels");
        String[] train = {"дом", "кот", "мир", "сыр", "лес", "вес", "ход", "рот"};
        for (int i = 0; i < 96; i++) {
            if (i % 16 == 0) m.startSession();
            String word = train[i % train.length];
            time += 1000;
            labels.onSwipeCommitted(ru, SCALE, path(ru, word, .24), word, time);
            require(m.confirmedPaths(ru) == i, "a tentative insertion cannot teach itself");
            labels.confirmPending(ru, time + 100);
            labels.confirmPending(ru, time + 120);
        }
        require(m.confirmedPaths(ru) == 96 && m.usesPathCalibration(ru), "one update per confirmed Russian gesture");
        List<SwipeDecoder.Point> adjusted = m.rectifyTrace(ru, SCALE, p);
        require(adjusted.size() == p.size() && adjusted.get(0).x > p.get(0).x + .04f
            && adjusted.get(60).x < p.get(60).x - .04f, "opposite endpoint biases survive averaging");
        require(adjusted.get(30).y < p.get(30).y - .055f, "transfer an interior correction to an unseen word");
        for (int i = 0; i < adjusted.size(); i++) {
            SwipeDecoder.Point a = adjusted.get(i), b = p.get(i);
            require(a.elapsedMs == b.elapsedMs && Math.abs(a.x - b.x) < .6f && Math.abs(a.y - b.y) < .8f,
                "bounded correction preserves time");
        }
        byte[] classic = m.encode(), combined = m.storedBytes();
        AdaptiveSwipeModel upgraded = AdaptiveSwipeModel.fromStorage(classic);
        require(upgraded.confirmedPaths(ru) == 0 && upgraded.anchorCount(ru) == m.anchorCount(ru),
            "0.8.32 gesture data survives an update");
        require(combined.length < 32768, "bounded motion profile");
        AdaptiveSwipeModel loaded = AdaptiveSwipeModel.fromStorage(combined);
        List<SwipeDecoder.Point> again = loaded.rectifyTrace(ru, SCALE, p);
        require(loaded.confirmedPaths(ru) == 96 && Math.abs(again.get(30).y - adjusted.get(30).y) < .002f,
            "same calibration after restart");
        combined[combined.length - 1] ^= 2;
        AdaptiveSwipeModel damaged = AdaptiveSwipeModel.fromStorage(combined);
        require(damaged.confirmedPaths(ru) == 0 && damaged.anchorCount(ru) == m.anchorCount(ru),
            "bad extension does not destroy old anchors");
        loaded.reset();
        require(loaded.confirmedPaths(ru) == 0 && loaded.rectifyTrace(ru, SCALE, p) == p,
            "motion reset removes learned weights");
    }

    private static void language(Path dictionaries, Path typing) throws Exception {
        TypingModel tm = TypingSmoke.loadTypingModel(typing, true);
        TrigramModel tri = TrigramModel.fromPath(typing.resolve("ru.hxtr"));
        ContextModel small;
        try (InputStream in = Files.newInputStream(typing.resolve("ru.context"))) {
            small = ContextModel.read(in, true);
        }
        byte[] params = Files.readAllBytes(typing.resolve("ru.style"));
        small.loadStyle(new ByteArrayInputStream(params));
        params[params.length - 1] ^= 4;
        try {
            small.loadStyle(new ByteArrayInputStream(params));
            throw new AssertionError("corrupt adapter accepted");
        } catch (IOException expected) {}
        NextWordLexicon next;
        try (InputStream rows = Files.newInputStream(dictionaries.resolve("next-words.bin"));
             InputStream weights = Files.newInputStream(typing.resolve("ru.next"));
             InputStream pieces = Files.newInputStream(typing.resolve("ru.pieces"))) {
            next = NextWordLexicon.read(rows, small, null, RussianContinuationModel.read(weights, pieces));
        }
        WordTable table = WordTable.ofStrings(Set.of("созвон", "совещание", "задачу", "проект", "обсудим", "завтра"));
        WordPredictor predictor = new WordPredictor(tm, tri);
        int[] day = {2000};
        WordProfile ru = new WordProfile(() -> day[0]), en = new WordProfile(() -> day[0]);
        ru.bindRussian(tm, small);
        en.bindRussian(TypingSmoke.loadTypingModel(typing, false), small);
        String left = "завтра ";
        List<String> cold = predictor.complete("со", left, next, null, table, WordTable.EMPTY, WordTable.EMPTY);
        require(cold.equals(predictor.complete("со", left, next, ru, table, WordTable.EMPTY, WordTable.EMPTY)),
            "empty personalization preserves general ranking");
        ru.learn("созвон", "завтра", null, WordProfile.PICKED);
        require(ru.completions("со", table) == null, "one weighted choice cannot unlock a new completion");
        for (int i = 0; i < 12; i++) {
            ru.learn("завтра", null, null, 1);
            ru.learn("обсудим", "завтра", null, 1);
            ru.learn("проект", "завтра обсудим", null, 1);
            ru.learn("созвон", "завтра", null, 1);
            en.learn("meeting", "the", null, 1);
        }
        require(ru.styleCount() > 20 && en.styleCount() == 0, "train only the matching Russian neural layer");
        require("созвон".equals(predictor.complete("со", left, next, ru, table, WordTable.EMPTY, WordTable.EMPTY).get(0)),
            "personal completion");
        require(cold.equals(predictor.complete("со", left, next, null, table, WordTable.EMPTY, WordTable.EMPTY)),
            "same shared network with adaptation paused");
        String phrase = "завтра обсудим ";
        String[] learned = next.predict(phrase, phrase.length(), true, true, ru, tm, tri, table);
        require("проект".equals(learned[0]), "personal phrase");
        ru.accept("должн", "должны");
        require(ru.correctionStrength("должн", "должны") == 0, "one pick is provisional");
        ru.accept("должн", "должны");
        require(ru.correctionStrength("Должн", "должны") > 0 && ru.correctionStrength("должн", "должен") == 0,
            "learn the actual correction pair, not a global preference");
        ru.reject("должн", "должны");
        require(ru.correctionStrength("должн", "должны") == 0, "an undo cancels positive correction evidence");
        en.reject("abc", "def");
        en.reject("abc", "def");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(0x47575031);
        ru.write(out);
        en.write(out);
        WordProfile[] legacy = WordProfile.readProfiles(input(bytes), () -> day[0]);
        require(legacy[0].affinity("проект") > 0 && legacy[1].suppressed("abc", "def"), "legacy profile migration");
        bytes.reset();
        WordProfile.writeProfiles(out, new WordProfile[]{ru, en});
        require(!bytes.toString(StandardCharsets.UTF_8).contains("созвон") && bytes.size() < 300000,
            "store bounded counters and neural weights without words");
        WordProfile[] restored = WordProfile.readProfiles(input(bytes), () -> day[0]);
        restored[0].bindRussian(tm, small);
        require(restored[0].styleCount() == ru.styleCount() && restored[1].suppressed("abc", "def"),
            "restore style without disturbing English");
        day[0] += 300;
        require(WordProfile.readProfiles(input(bytes), () -> day[0])[0].styleCount() == 0, "forget abandoned style");
    }

    private static DataInputStream input(ByteArrayOutputStream out) {
        return new DataInputStream(new ByteArrayInputStream(out.toByteArray()));
    }
}
