package com.dot.gigaime;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/** Public recordings. W = isolated word, C = previous prompt only, S = new independent session. */
public final class HumanSwipeBench {
    private static final double SCALE = 10.0 / 1080;
    private static final String[] ROWS = {"qwertyuiop", "asdfghjkl", "zxcvbnm"};

    private static final class Board {
        final SwipeDecoder decoder;
        final TouchPlane plane;

        Board(float aspect, WordTable words, GestureModel neural, Map<Character, SwipeDecoder.Point> coords) {
            Map<Character, TouchPlane.Rect> caps = new LinkedHashMap<>();
            Map<Character, SwipeDecoder.Point> centers = new HashMap<>();
            for (Map.Entry<Character, SwipeDecoder.Point> e : coords.entrySet()) {
                float x = e.getValue().x * 10, y = e.getValue().y * aspect * 10;
                centers.put(e.getKey(), new SwipeDecoder.Point(x, y));
                // The original normalized centers determine key pitch. Cap
                // widths and heights are inset slightly from each cell edge.
                caps.put(e.getKey(), new TouchPlane.Rect(x / SCALE - 51, y / SCALE - aspect * 164,
                    x / SCALE + 51, y / SCALE + aspect * 164));
            }
            decoder = new SwipeDecoder(words, centers, neural);
            plane = TouchPlane.fromRows("en-portrait-1080", ROWS, caps);
        }
    }

    private static final class Replay {
        final Random feedback = new Random(451);
        AdaptiveSwipeModel spatial;
        AdaptiveSwipeLabels labels;
        int sessions, inSession, active, topOne, topThree, fixed, broke;
        int better, worse, net;

        void finishSession() {
            if (net > 0) better++;
            if (net < 0) worse++;
        }

        void start() {
            finishSession();
            sessions++;
            inSession = net = 0;
            spatial = new AdaptiveSwipeModel();
            labels = new AdaptiveSwipeLabels(spatial);
        }

        void score(Board board, List<SwipeDecoder.Point> raw, String left, String expected, String[] original,
                   TypingModel model, TrigramModel trigrams, int p2, int p1, ContextModel.Query query) {
            long now = ++inSession * 900L;
            if (left.isEmpty()) {
                labels.onFieldChange(false);
                spatial.startSession();
            }
            labels.onGeometryChange(board.plane.geometryKey);
            if (spatial.isActive(board.plane)) active++;
            List<SwipeDecoder.Point> path = spatial.rectifyTrace(board.plane, SCALE, raw);
            String[] strip = path == raw ? original : board.decoder.rankWithContext(path, WordTable.EMPTY,
                WordTable.EMPTY, model, trigrams, p2, p1, null, query).stripWords;
            int rank = Arrays.asList(strip).indexOf(expected);
            boolean correct = original.length > 0 && original[0].equals(expected);
            if (rank == 0) topOne++;
            if (rank >= 0) topThree++;
            if (rank == 0 && !correct) { fixed++; net++; }
            if (rank != 0 && correct) { broke++; net--; }

            // Same feedback assumptions as SwipeAdaptiveBench. The target is
            // used only after both predictions. Never pass an unseen word to
            // the labeler. Consecutive commits confirm the previous stroke.
            double choice = feedback.nextDouble();
            if (rank == 0 || (rank > 0 && choice < .80) || (rank < 0 && strip.length > 0 && choice < .15)) {
                labels.onSwipeCommitted(board.plane, SCALE, raw, strip[0], now);
                if (rank > 0) labels.onAlternativePicked(board.plane, strip[rank], now + 250);
            } else labels.onBackspace();
        }

        void report(int total) {
            finishSession();
            System.out.printf(Locale.ROOT,
                "Simulated feedback, %d sessions (%d better, %d worse), active %d/%d, fixed %d, broke %d%n",
                sessions, better, worse, active, total, fixed, broke);
            System.out.printf(Locale.ROOT, "Adaptive EN: top-1 %d/%d (%.2f%%), top-3 %d/%d (%.2f%%)%n",
                topOne, total, 100.0 * topOne / total, topThree, total, 100.0 * topThree / total);
        }
    }

    public static void main(String[] args) throws IOException {
        Path dictionary = Path.of(args[0]);
        Map<Character, SwipeDecoder.Point> normalLayout = new HashMap<>();
        int total = 0, match = 0, top3 = 0, rejected = 0, absent = 0;
        long[] durations = new long[8192];
        WordTable sourceWords = SwipeDecoder.mergedTable(Files.newBufferedReader(dictionary.resolve("en.txt")),
            Files.newBufferedReader(dictionary.resolve("en-aosp.txt")),
            Files.newBufferedReader(dictionary.resolve("en-modern.txt")), false);
        Path typing = dictionary.resolveSibling("typing");
        TypingModel model = TypingModel.fromPath(typing.resolve("en.hextm")).withTables(null, null,
            TypingModel.NeverSuggest.fromPath(typing.resolve("never-suggest.tsv"), "en"), null);
        WordTable table = SwipeDecoder.withTypingVocabulary(sourceWords, model);
        GestureModel gesture;
        try (InputStream source = Files.newInputStream(typing.resolve("gesture.bin"))) {
            gesture = GestureModel.read(source);
        }
        NextWordLexicon next = null;
        TrigramModel trigrams = null;
        int prompts = 0, withContext = 0;
        Replay replay = new Replay();
        Map<Float, Board> byAspect = new HashMap<>();
        try (BufferedReader source = Files.newBufferedReader(Path.of(args[1]))) {
            String line;
            while ((line = source.readLine()) != null) {
                String[] f = line.split("\t");
                if (f[0].equals("K")) {
                    normalLayout.put(f[1].charAt(0), new SwipeDecoder.Point(Float.parseFloat(f[2]), Float.parseFloat(f[3])));
                    continue;
                }
                if (f[0].equals("S")) {
                    if (total > 0 && replay.sessions == 0) throw new IOException("Missing initial session marker");
                    replay.start();
                    continue;
                }
                boolean contextual = f[0].equals("C");
                int first = contextual ? 4 : 3;
                if ((!contextual && !f[0].equals("W")) || (f.length - first) % 2 != 0 || f.length < first + 6)
                    throw new IOException("Invalid FUTO record");
                if (contextual && next == null) {
                    trigrams = TrigramModel.fromPath(typing.resolve("en.hxtr"));
                    try (InputStream sourceTable = Files.newInputStream(dictionary.resolve("next-words.bin"));
                         InputStream net = Files.newInputStream(typing.resolve("en.context"))) {
                        next = NextWordLexicon.read(sourceTable, null, ContextModel.read(net, false));
                    }
                }
                String expected = f[1];
                float aspect = Math.round(Float.parseFloat(f[2]) * 25) / 25f;
                Board board = byAspect.computeIfAbsent(aspect, a -> new Board(a, table, gesture, normalLayout));
                List<SwipeDecoder.Point> trace = new ArrayList<>((f.length - first) / 2);
                for (int i = first; i < f.length; i += 2)
                    trace.add(new SwipeDecoder.Point(Float.parseFloat(f[i]) * 10, Float.parseFloat(f[i + 1]) * aspect * 10));
                long start = System.nanoTime();
                int p2 = -1, p1 = -1;
                ContextModel.Query query = null;
                if (contextual) {
                    prompts++;
                    String[] previous = AutocorrectEngine.extractPreviousTwoWords(f[3], false);
                    p2 = model.indexOf(previous[0]);
                    p1 = model.indexOf(previous[1]);
                    query = next.swipeContext(f[3], false, model);
                    if (query != null) withContext++;
                }
                String[] strip = board.decoder.rankWithContext(trace, WordTable.EMPTY, WordTable.EMPTY,
                    model, trigrams, p2, p1, null, query).stripWords;
                if (total == durations.length) durations = Arrays.copyOf(durations, total * 2);
                durations[total++] = System.nanoTime() - start;
                if (!table.contains(expected)) absent++;
                if (strip.length == 0) rejected++;
                else if (expected.equals(strip[0])) match++;
                if (Arrays.asList(strip).contains(expected)) top3++;
                if (replay.sessions > 0) {
                    if (!contextual) throw new IOException("Session replay requires contextual records");
                    replay.score(board, trace, f[3], expected, strip, model, trigrams, p2, p1, query);
                }
            }
        }
        if (total == 0) throw new IOException("No FUTO traces");
        if (prompts != 0 && prompts != total) throw new IOException("Mixed FUTO protocols");
        if (prompts > 0) System.out.printf(Locale.ROOT,
            "Public prompt replay, nonempty neural histories %d/%d%n", withContext, prompts);
        Arrays.sort(durations, 0, total);
        System.out.printf(Locale.ROOT, "FUTO EN: top-1 %d/%d (%.2f%%), top-3 %d/%d (%.2f%%), no match %d, " +
            "missing %d, p50 %.3f ms, p95 %.3f ms%n", match, total, 100.0 * match / total,
            top3, total, 100.0 * top3 / total, rejected, absent, durations[total / 2] * 1e-6,
            durations[total * 95 / 100] * 1e-6);
        if (replay.sessions > 0) replay.report(total);
    }
}
