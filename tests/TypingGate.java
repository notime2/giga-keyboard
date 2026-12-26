package com.dot.gigaime;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.zip.GZIPInputStream;

/**
 * Held-out typing quality gate and ablation benchmark for GigaKeyboard (RU + EN).
 *
 * <p>Evaluates:
 * <ol>
 *   <li>All curated cases in {@code tests/typing-gate/critical-cases.json}</li>
 *   <li>Clean center-tap false-change rate on 2,000 held-out RU + 2,000 EN Tatoeba sentences</li>
 *   <li>Realistic noisy mobile typing WER reduction (Stage 1 bigrams-only vs Stage 2 trigrams + retroactive t-1)</li>
 *   <li>Per-word decode latency p50 / p95 / p99</li>
 *   <li>SwipeDecoder top-1 accuracy with vs without TypingModel + TrigramModel context</li>
 * </ol>
 */
public final class TypingGate {

    private static final class SimKeyboard {
        final boolean russian;
        final double pitchX, pitchY;
        final Map<Character, double[]> centers = new LinkedHashMap<>();
        final SpatialDecoder.KeyGrid grid;
        final Map<Character, SwipeDecoder.Point> swipeCenters = new HashMap<>();

        SimKeyboard(boolean russian) {
            this.russian = russian;
            String[] rows = russian
                ? new String[]{"йцукенгшщзхъ", "фывапролджэ", "ячсмитьбю"}
                : new String[]{"qwertyuiop", "asdfghjkl", "zxcvbnm"};
            double boardW = 1080.0;
            double keyH = 128.0;
            double margin = 6.0;
            double rowStep = keyH + 2 * margin;
            double[] rowStarts = new double[3];
            double[] keyWidths = new double[3];
            for (int r = 0; r < 3; r++) {
                double totalUnits = rows[r].length() + (r == 2 ? 2.6 : 0.0);
                keyWidths[r] = boardW / totalUnits;
                rowStarts[r] = r == 2 ? 1.3 * keyWidths[r] : 0.0;
            }
            this.pitchX = keyWidths[1];
            this.pitchY = rowStep;
            HashMap<Character, SpatialDecoder.KeyPoint> gridMap = new HashMap<>();
            double maxY = 0.0;
            for (int r = 0; r < 3; r++) {
                double cy = margin + r * rowStep + keyH * 0.5;
                if (cy + keyH * 0.5 > maxY) maxY = cy + keyH * 0.5;
                String row = rows[r];
                for (int i = 0; i < row.length(); i++) {
                    char ch = row.charAt(i);
                    double cx = rowStarts[r] + (i + 0.5) * keyWidths[r];
                    centers.put(ch, new double[]{cx, cy});
                    gridMap.put(ch, new SpatialDecoder.KeyPoint(cx, cy));
                    swipeCenters.put(ch, new SwipeDecoder.Point((float) (cx * 10.0 / boardW), (float) (cy * 10.0 / boardW)));
                }
            }
            double spaceTop = margin + 3 * rowStep;
            double spaceBottom = spaceTop + keyH;
            SpatialDecoder.KeyRect spaceRect = new SpatialDecoder.KeyRect(
                boardW * 0.28, spaceTop, boardW * 0.68, spaceBottom);
            this.grid = new SpatialDecoder.KeyGrid(gridMap, pitchX, pitchY, spaceRect, maxY);
        }

        double[] centerOf(char c) {
            char low = Character.toLowerCase(c);
            if (low == 'ё') low = 'е';
            return centers.get(low);
        }

        char nearestKey(double x, double y) {
            char best = 0;
            double bestD2 = Double.POSITIVE_INFINITY;
            for (Map.Entry<Character, double[]> e : centers.entrySet()) {
                double dx = (x - e.getValue()[0]) / pitchX;
                double dy = (y - e.getValue()[1]) / pitchY;
                double d2 = dx * dx + dy * dy;
                if (d2 < bestD2) {
                    bestD2 = d2;
                    best = e.getKey();
                }
            }
            return best;
        }

        List<SpatialDecoder.Tap> centerTaps(String raw, AutocorrectEngine eng, boolean autoYo) {
            List<SpatialDecoder.Tap> taps = new ArrayList<>(raw.length());
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                char low = Character.toLowerCase(c);
                if (low == 'ё') {
                    taps.add(eng.scoreExplicitTap(russian, 'ё'));
                    continue;
                }
                double[] xy = centerOf(low);
                if (xy != null) {
                    taps.add(eng.scoreTap(russian, grid, xy[0], xy[1], autoYo));
                } else {
                    taps.add(eng.scoreExplicitTap(russian, low));
                }
            }
            return taps;
        }
        List<SpatialDecoder.Tap> boundaryTaps(String raw, String expected, AutocorrectEngine eng, boolean autoYo) {
            List<SpatialDecoder.Tap> taps = new ArrayList<>(raw.length());
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                char low = Character.toLowerCase(c);
                double[] xy = centerOf(low);
                if (xy != null && expected.length() == raw.length()
                        && Character.toLowerCase(expected.charAt(i)) != low) {
                    double[] targetXY = centerOf(expected.charAt(i));
                    if (targetXY != null) {
                        // 0.35 of the way toward the neighboring key: still inside `raw[i]` keycap!
                        double tx = xy[0] + 0.35 * (targetXY[0] - xy[0]);
                        double ty = xy[1] + 0.35 * (targetXY[1] - xy[1]);
                        if (nearestKey(tx, ty) != low) {
                            throw new AssertionError("boundary tap crossed key border for " + raw + " -> " + expected);
                        }
                        taps.add(eng.scoreTap(russian, grid, tx, ty, autoYo));
                        continue;
                    }
                }
                taps.add(xy != null ? eng.scoreTap(russian, grid, xy[0], xy[1], autoYo)
                    : eng.scoreExplicitTap(russian, low));
            }
            return taps;
        }
    }

    private static final class CriticalCase {
        String id, lang, category, contextBefore = "", typed = "", contextAfter = "", expected = "";
        boolean autoYo;
        boolean boundaryTap;
    }

    private static TypingModel loadModel(Path dir, boolean ru) throws IOException {
        String lang = ru ? "ru" : "en";
        TypingModel base = TypingModel.fromPath(dir.resolve(lang + ".hextm"));
        CompactValidWords valid = CompactValidWords.fromPath(dir.resolve(lang + ".validb"));
        TypingModel.CapitalsTable caps = TypingModel.CapitalsTable.fromPath(dir.resolve(lang + ".capitals"));
        TypingModel.NeverSuggest never = TypingModel.NeverSuggest.fromPath(dir.resolve("never-suggest.tsv"), lang);
        TypingModel.UnambiguousYo yo = ru ? TypingModel.UnambiguousYo.fromPath(dir.resolve("ru.yo")) : null;
        return base.withTables(valid, caps, never, yo);
    }

    private static List<CriticalCase> loadCriticalCases(Path path) throws IOException {
        List<CriticalCase> out = new ArrayList<>();
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            String t = line.trim();
            if (!t.startsWith("{\"id\"")) continue;
            CriticalCase c = new CriticalCase();
            c.id = extractJsonString(t, "id");
            c.lang = extractJsonString(t, "lang");
            c.category = extractJsonString(t, "category");
            c.contextBefore = extractJsonString(t, "context_before");
            c.typed = extractJsonString(t, "typed");
            c.contextAfter = extractJsonString(t, "context_after");
            c.expected = extractJsonString(t, "expected");
            c.autoYo = t.contains("\"auto_yo\": true");
            c.boundaryTap = t.contains("\"boundary_tap\": true");
            out.add(c);
        }
        return out;
    }

    private static String extractJsonString(String line, String key) {
        String needle = "\"" + key + "\": \"";
        int idx = line.indexOf(needle);
        if (idx < 0) return "";
        int start = idx + needle.length();
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '\\' && i + 1 < line.length()) {
                sb.append(line.charAt(++i));
            } else if (ch == '"') {
                break;
            } else {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static List<String> loadHeldOutSentences(Path gzPath) throws IOException {
        List<String> lines = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new GZIPInputStream(Files.newInputStream(gzPath)), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                int tab = line.indexOf('\t');
                String t = (tab >= 0 ? line.substring(tab + 1) : line).trim();
                if (!t.isEmpty()) lines.add(t);
            }
        }
        return lines;
    }

    private static List<String> tokenizeSentence(String sentence, boolean ru) {
        List<String> out = new ArrayList<>();
        int n = sentence.length();
        int i = 0;
        while (i < n) {
            while (i < n && !isAlpha(sentence.charAt(i), ru)) i++;
            int start = i;
            while (i < n) {
                char ch = sentence.charAt(i);
                if (isAlpha(ch, ru)) { i++; continue; }
                if ((ru && ch == '-') || (!ru && (ch == '\'' || ch == '\u2019'))) {
                    if (i + 1 < n && isAlpha(sentence.charAt(i + 1), ru)) { i++; continue; }
                }
                break;
            }
            if (i > start) {
                String tok = sentence.substring(start, i).replace('\u2019', '\'');
                out.add(tok);
            }
        }
        return out;
    }

    private static boolean isAlpha(char ch, boolean ru) {
        char low = Character.toLowerCase(ch);
        if (ru) return (low >= 'а' && low <= 'я') || low == 'ё';
        return low >= 'a' && low <= 'z';
    }

    private static boolean isAllPlainLetters(String w, boolean ru) {
        if (w.length() < 2) return false;
        for (int i = 0; i < w.length(); i++) {
            char low = Character.toLowerCase(w.charAt(i));
            if (ru) {
                if (!((low >= 'а' && low <= 'я') || low == 'ё' || low == '-')) return false;
            } else {
                if (!((low >= 'a' && low <= 'z') || low == '\'')) return false;
            }
        }
        return true;
    }

    private static final class NoisyInput {
        final String raw;
        final List<SpatialDecoder.Tap> taps;
        NoisyInput(String raw, List<SpatialDecoder.Tap> taps) { this.raw = raw; this.taps = taps; }
    }

    private static NoisyInput synthesizeNoisyWord(String target, SimKeyboard kb, AutocorrectEngine eng,
                                                  Random rng, double sigmaX, double sigmaY) {
        String lower = target.toLowerCase(Locale.ROOT);
        boolean capFirst = Character.isUpperCase(target.charAt(0)) && lower.length() >= 2
            && Character.isLowerCase(target.charAt(1));
        int len = lower.length();

        // Pick occasional structural edit (transposition / omission / insertion) on words len >= 4
        double r = rng.nextDouble();
        List<Character> intended = new ArrayList<>(len + 1);
        for (int i = 0; i < len; i++) {
            char c = lower.charAt(i);
            intended.add(c == 'ё' ? 'е' : c);
        }
        if (len >= 4 && r < 0.015) {
            // Adjacent transposition
            int pos = rng.nextInt(len - 1);
            if (intended.get(pos) != intended.get(pos + 1)) {
                char tmp = intended.get(pos);
                intended.set(pos, intended.get(pos + 1));
                intended.set(pos + 1, tmp);
            }
        } else if (len >= 5 && r < 0.030) {
            // Single omission (not first char)
            int pos = 1 + rng.nextInt(len - 1);
            intended.remove(pos);
        } else if (len >= 4 && r < 0.040) {
            // Single extra adjacent-key insertion
            int pos = 1 + rng.nextInt(len - 1);
            intended.add(pos, intended.get(pos));
        }

        StringBuilder rawSb = new StringBuilder(intended.size());
        List<SpatialDecoder.Tap> taps = new ArrayList<>(intended.size());
        for (int i = 0; i < intended.size(); i++) {
            char ch = intended.get(i);
            double[] xy = kb.centerOf(ch);
            if (xy == null) {
                rawSb.append(ch);
                taps.add(eng.scoreExplicitTap(kb.russian, ch));
                continue;
            }
            double tx = xy[0] + rng.nextGaussian() * sigmaX * kb.pitchX;
            double ty = xy[1] + rng.nextGaussian() * sigmaY * kb.pitchY;
            char landed = kb.nearestKey(tx, ty);
            if (i == 0 && capFirst) landed = Character.toUpperCase(landed);
            rawSb.append(landed);
            taps.add(eng.scoreTap(kb.russian, kb.grid, tx, ty, false));
        }
        return new NoisyInput(rawSb.toString(), taps);
    }

    private static String normalizeForEval(String w, boolean ru) {
        String low = w.toLowerCase(Locale.ROOT);
        return ru ? low.replace('ё', 'е') : low;
    }

    private static void runCriticalCases(List<CriticalCase> cases, AutocorrectEngine eng,
                                         SimKeyboard ruKb, SimKeyboard enKb) {
        int pass = 0, fail = 0;
        Map<String, int[]> byCategory = new LinkedHashMap<>();
        List<String> failures = new ArrayList<>();
        for (CriticalCase c : cases) {
            boolean ru = "ru".equals(c.lang);
            SimKeyboard kb = ru ? ruKb : enKb;
            eng.clearSuppressions();
            eng.state(ru).resetAll();

            String actual;
            if ("context_stage2".equals(c.category) && !c.contextAfter.isEmpty()) {
                // Simulate Stage-1 commit of `typed`, then Stage-2 retroactive check when next word completes.
                List<SpatialDecoder.Tap> taps = c.boundaryTap
                    ? kb.boundaryTaps(c.typed, c.expected, eng, c.autoYo)
                    : kb.centerTaps(c.typed, eng, c.autoYo);
                AutocorrectEngine.BoundaryDecision d1 = eng.decideOnBoundary(
                    c.typed, taps, c.contextBefore, ru, c.autoYo, null);
                if (d1.replacement != null) {
                    actual = d1.replacement;
                } else {
                    TypingModel tm = eng.model(ru);
                    String low = c.typed.toLowerCase(Locale.ROOT);
                    int wIdx = tm.indexOf(low);
                    String[] pTwo = AutocorrectEngine.extractPreviousTwoWords(c.contextBefore, ru);
                    int p2 = pTwo[0] == null ? -1 : tm.indexOf(pTwo[0]);
                    int p1 = pTwo[1] == null ? -1 : tm.indexOf(pTwo[1]);
                    String nextWord = c.contextAfter.trim().split("\\s+")[0];
                    RetroactiveRepair.FinishedWord fw = new RetroactiveRepair.FinishedWord(
                        c.typed, low, wIdx, p2, p1, " ", false, ru, d1.retroCandidates, 0L);
                    String retro = eng.checkRetroactive(fw, nextWord, ru, c.autoYo);
                    actual = retro != null ? retro : c.typed;
                }
            } else {
                List<SpatialDecoder.Tap> taps = kb.centerTaps(c.typed, eng, c.autoYo);
                AutocorrectEngine.BoundaryDecision dec = eng.decideOnBoundary(
                    c.typed, taps, c.contextBefore, ru, c.autoYo, null);
                actual = dec.replacement != null ? dec.replacement : c.typed;
            }

            boolean ok = c.expected.equals(actual);
            int[] stats = byCategory.computeIfAbsent(c.category, k -> new int[2]);
            stats[1]++;
            if (ok) {
                pass++;
                stats[0]++;
            } else {
                fail++;
                failures.add(String.format(Locale.ROOT,
                    "  FAIL [%s] (%s/%s) ctx='%s' typed='%s' after='%s' expected='%s' actual='%s'",
                    c.id, c.lang, c.category, c.contextBefore, c.typed, c.contextAfter, c.expected, actual));
            }
        }
        System.out.printf(Locale.ROOT, "=== CRITICAL CASES: %d / %d passed (%d failed) ===%n",
            pass, pass + fail, fail);
        for (Map.Entry<String, int[]> e : byCategory.entrySet()) {
            System.out.printf(Locale.ROOT, "  %-26s %d / %d%n", e.getKey(), e.getValue()[0], e.getValue()[1]);
        }
        for (String f : failures) System.out.println(f);
        if (fail > 0) throw new AssertionError("Critical cases failed: " + fail);
    }

    private static void runHeldOutEval(boolean ru, List<String> sentences, TypingModel model,
                                       TrigramModel trigrams, SimKeyboard kb) {
        runHeldOutEval(ru, ru ? "RU" : "EN", sentences, model, trigrams, kb);
    }

    private static void runHeldOutEval(boolean ru, String label, List<String> sentences, TypingModel model,
                                       TrigramModel trigrams, SimKeyboard kb) {
        String lang = label;
        AutocorrectEngine stage1 = new AutocorrectEngine();
        AutocorrectEngine stage2 = new AutocorrectEngine();
        if (ru) {
            stage1.setRussianModel(model, null);
            stage2.setRussianModel(model, trigrams);
        } else {
            stage1.setEnglishModel(model, null);
            stage2.setEnglishModel(model, trigrams);
        }

        // 1. Clean center-tap false-change rate
        int cleanWords = 0, cleanFalse1 = 0, cleanFalse2 = 0, cleanRetroFalse = 0;
        List<String> cleanFalseSamples = new ArrayList<>();
        for (String sent : sentences) {
            List<String> words = tokenizeSentence(sent, ru);
            StringBuilder ctx1 = new StringBuilder();
            StringBuilder ctx2 = new StringBuilder();
            RetroactiveRepair.FinishedWord prevFw = null;
            String prevTarget = null;
            stage2.state(ru).resetAll();

            for (String w : words) {
                if (!isAllPlainLetters(w, ru)) {
                    ctx1.append(w).append(' ');
                    ctx2.append(w).append(' ');
                    prevFw = null;
                    continue;
                }
                String normTarget = normalizeForEval(w, ru);
                if (!model.isKnownWord(w.toLowerCase(Locale.ROOT)) && !model.isKnownWord(normTarget)) {
                    ctx1.append(w).append(' ');
                    ctx2.append(w).append(' ');
                    prevFw = null;
                    continue;
                }
                cleanWords++;
                List<SpatialDecoder.Tap> taps = kb.centerTaps(w, stage2, false);
                AutocorrectEngine.BoundaryDecision d1 = stage1.decideOnBoundary(w, taps, ctx1.toString(), ru, false, null);
                String out1 = d1.replacement != null ? d1.replacement : w;
                if (!normalizeForEval(out1, ru).equals(normTarget)) cleanFalse1++;

                AutocorrectEngine.BoundaryDecision d2 = stage2.decideOnBoundary(w, taps, ctx2.toString(), ru, false, null);
                String out2 = d2.replacement != null ? d2.replacement : w;
                if (!normalizeForEval(out2, ru).equals(normTarget)) {
                    cleanFalse2++;
                    if (cleanFalseSamples.size() < 15) {
                        cleanFalseSamples.add(w + " -> " + out2 + " (ctx='" + ctx2.toString().trim() + "')");
                    }
                }
                if (d2.replacement == null && prevFw != null) {
                    String retro = stage2.checkRetroactive(prevFw, out2, ru, false);
                    if (retro != null && !normalizeForEval(retro, ru).equals(normalizeForEval(prevTarget, ru))) {
                        cleanRetroFalse++;
                        if (cleanFalseSamples.size() < 15) {
                            cleanFalseSamples.add("RETRO: " + prevTarget + " -> " + retro + " (before '" + out2 + "')");
                        }
                    }
                }
                if (d2.replacement == null && !d2.retroCandidates.isEmpty()) {
                    String low = out2.toLowerCase(Locale.ROOT);
                    int wIdx = model.indexOf(low);
                    String[] pTwo = AutocorrectEngine.extractPreviousTwoWords(ctx2, ru);
                    int p2 = pTwo[0] == null ? -1 : model.indexOf(pTwo[0]);
                    int p1 = pTwo[1] == null ? -1 : model.indexOf(pTwo[1]);
                    prevFw = new RetroactiveRepair.FinishedWord(out2, low, wIdx, p2, p1, " ", false, ru, d2.retroCandidates, 0L);
                    prevTarget = w;
                } else {
                    prevFw = null;
                    prevTarget = null;
                }
                ctx1.append(out1).append(' ');
                ctx2.append(out2).append(' ');
            }
        }

        // 2. Noisy mobile typing replay (Stage 1 vs Stage 2 + latency)
        Random rng = new Random(ru ? 20260411L : 20260412L);
        double sigmaX = 0.24, sigmaY = 0.22;
        int totalWords = 0, rawErrors = 0, stage1Errors = 0, stage2Errors = 0;
        int retroTotal = 0, retroFixed = 0, retroBroke = 0;
        long[] latenciesNs = new long[30000];
        int latCount = 0;

        for (int si = 0; si < sentences.size(); si++) {
            List<String> words = tokenizeSentence(sentences.get(si), ru);
            StringBuilder ctx1 = new StringBuilder();
            StringBuilder ctx2 = new StringBuilder();
            RetroactiveRepair.FinishedWord prevFw = null;
            String prevTarget = null;
            boolean prevWasErr = false;
            stage2.state(ru).resetAll();

            for (String w : words) {
                if (!isAllPlainLetters(w, ru)) {
                    ctx1.append(w).append(' ');
                    ctx2.append(w).append(' ');
                    prevFw = null;
                    continue;
                }
                String normTarget = normalizeForEval(w, ru);
                if (!model.isKnownWord(w.toLowerCase(Locale.ROOT)) && !model.isKnownWord(normTarget)) {
                    ctx1.append(w).append(' ');
                    ctx2.append(w).append(' ');
                    prevFw = null;
                    continue;
                }
                totalWords++;
                NoisyInput ni = synthesizeNoisyWord(w, kb, stage2, rng, sigmaX, sigmaY);
                boolean isRawErr = !normalizeForEval(ni.raw, ru).equals(normTarget);
                if (isRawErr) rawErrors++;

                AutocorrectEngine.BoundaryDecision d1 = stage1.decideOnBoundary(
                    ni.raw, ni.taps, ctx1.toString(), ru, false, null);
                String out1 = d1.replacement != null ? d1.replacement : ni.raw;
                if (!normalizeForEval(out1, ru).equals(normTarget)) stage1Errors++;

                long t0 = System.nanoTime();
                AutocorrectEngine.BoundaryDecision d2 = stage2.decideOnBoundary(
                    ni.raw, ni.taps, ctx2.toString(), ru, false, null);
                long dt = System.nanoTime() - t0;
                if (si >= 50 && latCount < latenciesNs.length) latenciesNs[latCount++] = dt;

                String out2 = d2.replacement != null ? d2.replacement : ni.raw;
                boolean curErr = !normalizeForEval(out2, ru).equals(normTarget);
                if (curErr) stage2Errors++;

                if (d2.replacement == null && prevFw != null) {
                    String retro = stage2.checkRetroactive(prevFw, out2, ru, false);
                    if (retro != null) {
                        retroTotal++;
                        boolean retroCorrect = normalizeForEval(retro, ru).equals(normalizeForEval(prevTarget, ru));
                        if (prevWasErr && retroCorrect) {
                            retroFixed++;
                            stage2Errors--;
                        } else if (!prevWasErr && !retroCorrect) {
                            retroBroke++;
                            stage2Errors++;
                        }
                    }
                }

                if (d2.replacement == null && !d2.retroCandidates.isEmpty()) {
                    String low = out2.toLowerCase(Locale.ROOT);
                    int wIdx = model.indexOf(low);
                    String[] pTwo = AutocorrectEngine.extractPreviousTwoWords(ctx2, ru);
                    int p2 = pTwo[0] == null ? -1 : model.indexOf(pTwo[0]);
                    int p1 = pTwo[1] == null ? -1 : model.indexOf(pTwo[1]);
                    prevFw = new RetroactiveRepair.FinishedWord(out2, low, wIdx, p2, p1, " ", false, ru, d2.retroCandidates, 0L);
                    prevTarget = w;
                    prevWasErr = curErr;
                } else {
                    prevFw = null;
                    prevTarget = null;
                    prevWasErr = false;
                }
                ctx1.append(out1).append(' ');
                ctx2.append(out2).append(' ');
            }
        }

        Arrays.sort(latenciesNs, 0, latCount);
        double p50Ms = latCount > 0 ? latenciesNs[latCount / 2] / 1e6 : 0.0;
        double p95Ms = latCount > 0 ? latenciesNs[(int) (latCount * 0.95)] / 1e6 : 0.0;
        double p99Ms = latCount > 0 ? latenciesNs[(int) (latCount * 0.99)] / 1e6 : 0.0;

        double cleanFc1 = 100.0 * cleanFalse1 / Math.max(1, cleanWords);
        double cleanFc2 = 100.0 * (cleanFalse2 + cleanRetroFalse) / Math.max(1, cleanWords);
        double rawWer = 100.0 * rawErrors / Math.max(1, totalWords);
        double s1Wer = 100.0 * stage1Errors / Math.max(1, totalWords);
        double s2Wer = 100.0 * stage2Errors / Math.max(1, totalWords);
        double s1Red = 100.0 * (rawErrors - stage1Errors) / Math.max(1, rawErrors);
        double s2Red = 100.0 * (rawErrors - stage2Errors) / Math.max(1, rawErrors);

        System.out.printf(Locale.ROOT, "=== HELD-OUT %s (%d sentences, %d words) ===%n", lang, sentences.size(), totalWords);
        System.out.printf(Locale.ROOT, "  Clean center taps:    Stage1 FC=%.3f%% (%d/%d), Stage2 FC=%.3f%% (%d+%d retro/%d)%n",
            cleanFc1, cleanFalse1, cleanWords, cleanFc2, cleanFalse2, cleanRetroFalse, cleanWords);
        System.out.printf(Locale.ROOT, "  Noisy mobile typing:  Raw WER=%.2f%% (%d/%d)%n", rawWer, rawErrors, totalWords);
        System.out.printf(Locale.ROOT, "    Stage 1 (bigrams):  WER=%.2f%% (%d/%d) -> WER reduction=%.2f%%%n",
            s1Wer, stage1Errors, totalWords, s1Red);
        System.out.printf(Locale.ROOT, "    Stage 2 (tri+retro):WER=%.2f%% (%d/%d) -> WER reduction=%.2f%%%n",
            s2Wer, stage2Errors, totalWords, s2Red);
        System.out.printf(Locale.ROOT, "    Retroactive edits:  total=%d, fixed=%d, broke=%d (precision=%.1f%%)%n",
            retroTotal, retroFixed, retroBroke, 100.0 * retroFixed / Math.max(1, retroTotal));
        System.out.printf(Locale.ROOT, "    Latency (warm):     p50=%.3f ms, p95=%.3f ms, p99=%.3f ms (n=%d)%n",
            p50Ms, p95Ms, p99Ms, latCount);
        if (!cleanFalseSamples.isEmpty()) {
            System.out.println("  Clean false-change samples:");
            for (String s : cleanFalseSamples) System.out.println("    " + s);
        }
        if (cleanFc2 > 0.5) throw new AssertionError(lang + " clean false-change rate > 0.5%: " + cleanFc2);
        if (s2Red < 70.0) throw new AssertionError(lang + " Stage-2 WER reduction < 70%: " + s2Red);
        if (p95Ms > 5.0) throw new AssertionError(lang + " p95 latency > 5.0 ms: " + p95Ms);
    }

    private static List<SwipeDecoder.Point> synthSwipe(String word, Map<Character, SwipeDecoder.Point> keys, Random rng) {
        ArrayList<SwipeDecoder.Point> pts = new ArrayList<>();
        SwipeDecoder.Point last = null;
        for (int k = 0; k < word.length(); k++) {
            char c = Character.toLowerCase(word.charAt(k));
            SwipeDecoder.Point p = keys.get(c == 'ё' ? 'е' : c);
            if (p == null || p == last) continue;
            if (last == null) {
                pts.add(new SwipeDecoder.Point(p.x + (float) (rng.nextGaussian() * 0.16), p.y + (float) (rng.nextGaussian() * 0.16)));
            } else {
                for (int i = 1; i <= 8; i++) {
                    float t = i / 8f;
                    float x = last.x * (1 - t) + p.x * t + (float) (rng.nextGaussian() * 0.16);
                    float y = last.y * (1 - t) + p.y * t + (float) (rng.nextGaussian() * 0.16);
                    pts.add(new SwipeDecoder.Point(x, y));
                }
            }
            last = p;
        }
        return pts;
    }

    private static void runSwipeAblation(boolean ru, Path dictsDir, List<String> sentences,
                                         TypingModel model, TrigramModel trigrams, SimKeyboard kb) throws IOException {
        String lang = ru ? "ru" : "en";
        Path modern = dictsDir.resolve(lang + "-modern.txt");
        WordTable table = SwipeDecoder.mergedTable(
            Files.newBufferedReader(dictsDir.resolve(lang + ".txt"), StandardCharsets.UTF_8),
            Files.newBufferedReader(dictsDir.resolve(lang + "-aosp.txt"), StandardCharsets.UTF_8),
            Files.isRegularFile(modern) ? Files.newBufferedReader(modern, StandardCharsets.UTF_8) : null, ru);
        // Keep the original evaluation stream fixed when expanding the decoder vocabulary.
        SwipeDecoder dec = new SwipeDecoder(SwipeDecoder.withTypingVocabulary(table, model), kb.swipeCenters, gesture);
        Random rng = new Random(ru ? 7771L : 7772L);
        int limit = Math.min(400, sentences.size());
        NextWordLexicon next;
        try (var source = Files.newInputStream(dictsDir.resolveSibling("typing").resolve(lang + ".context"));
             var rows = Files.newInputStream(dictsDir.resolve("next-words.bin"))) {
            ContextModel context = ContextModel.read(source, ru);
            RussianContinuationModel russian = null;
            if (ru) try (var weights = Files.newInputStream(dictsDir.resolveSibling("typing/ru.next"));
                        var index = Files.newInputStream(dictsDir.resolveSibling("typing/ru.pieces"))) {
                russian = RussianContinuationModel.read(weights, index);
            }
            next = NextWordLexicon.read(rows, ru ? context : null, ru ? null : context, russian);
        }
        int total = 0, baseOk = 0, ctxOk = 0, neuralOk = 0;
        for (int si = 0; si < limit; si++) {
            List<String> words = tokenizeSentence(sentences.get(si), ru);
            int prev2 = -1, prev1 = -1;
            String history = "";
            for (String w : words) {
                String low = w.toLowerCase(Locale.ROOT);
                if (low.length() < 3 || !isAllPlainLetters(low, ru) || low.contains("-") || low.contains("'")) {
                    prev2 = -1; prev1 = -1;
                    history = "";
                    continue;
                }
                String left = history;
                history += low + " ";
                history = history.substring(Math.max(0, history.length() - NextWordLexicon.CONTEXT));
                if (!table.contains(low)) {
                    int idx = model.indexOf(low);
                    prev2 = prev1; prev1 = idx;
                    continue;
                }
                List<SwipeDecoder.Point> trace = synthSwipe(low, kb.swipeCenters, rng);
                if (trace.size() < 2) continue;
                total++;
                String[] r0 = dec.rank(trace);
                SwipeDecoder.Result r1 = dec.rankWithContext(trace, WordTable.EMPTY, WordTable.EMPTY, model, trigrams, prev2, prev1);
                ContextModel.Query query = next.swipeContext(left, ru, model);
                SwipeDecoder.Result r2 = query == null ? r1 : dec.rankWithContext(trace, WordTable.EMPTY,
                    WordTable.EMPTY, model, trigrams, prev2, prev1, null, query);
                if (r2.stripWords.length > 0 && normalizeForEval(r2.stripWords[0], ru).equals(normalizeForEval(low, ru)))
                    neuralOk++;
                String w0 = r0.length > 0 ? r0[0] : "";
                String w1 = r1.stripWords.length > 0 ? r1.stripWords[0] : "";
                if (normalizeForEval(w0, ru).equals(normalizeForEval(low, ru))) baseOk++;
                if (normalizeForEval(w1, ru).equals(normalizeForEval(low, ru))) ctxOk++;
                int idx = model.indexOf(low);
                prev2 = prev1;
                prev1 = idx;
            }
        }
        System.out.printf(Locale.ROOT, "=== SWIPE CONTEXT ABLATION %s (%d words) ===%n", lang.toUpperCase(Locale.ROOT), total);
        System.out.printf(Locale.ROOT, "  Baseline top-1: %.2f%% (%d/%d) | With LM context: %.2f%% (%d/%d) | delta=%+.2f pp%n",
            100.0 * baseOk / Math.max(1, total), baseOk, total,
            100.0 * ctxOk / Math.max(1, total), ctxOk, total,
            100.0 * (ctxOk - baseOk) / Math.max(1, total));
        System.out.printf(Locale.ROOT, "  Including neural context: %.2f%% (%d/%d)%n",
            100.0 * neuralOk / Math.max(1, total), neuralOk, total);
    }

    private static void runRecordedRussianSwipes(Path replay, Path dictionaries, TypingModel model,
                                                TrigramModel trigrams) throws IOException {
        Path modern = dictionaries.resolve("ru-modern.txt");
        WordTable table = SwipeDecoder.mergedTable(
            Files.newBufferedReader(dictionaries.resolve("ru.txt"), StandardCharsets.UTF_8),
            Files.newBufferedReader(dictionaries.resolve("ru-aosp.txt"), StandardCharsets.UTF_8),
            Files.isRegularFile(modern) ? Files.newBufferedReader(modern, StandardCharsets.UTF_8) : null, true);
        table = SwipeDecoder.withTypingVocabulary(table, model);
        Map<String, SwipeDecoder> layouts = new HashMap<>();
        int total = 0, first = 0, topThree = 0, rejected = 0;
        try (BufferedReader input = Files.newBufferedReader(replay, StandardCharsets.UTF_8)) {
            String line;
            while ((line = input.readLine()) != null) {
                String[] row = line.split("\t");
                if ("G".equals(row[0])) {
                    Map<Character, SwipeDecoder.Point> centers = new HashMap<>();
                    for (int i = 2; i < row.length; i += 3) {
                        centers.put(row[i].charAt(0), new SwipeDecoder.Point(
                            Float.parseFloat(row[i + 1]), Float.parseFloat(row[i + 2])));
                    }
                    layouts.put(row[1], new SwipeDecoder(table, centers, gesture));
                    continue;
                }
                int stride = "T".equals(row[0]) ? 3 : 2;
                List<SwipeDecoder.Point> trace = new ArrayList<>((row.length - 3) / stride);
                for (int i = 3; i < row.length; i += stride)
                    trace.add(new SwipeDecoder.Point(Float.parseFloat(row[i]), Float.parseFloat(row[i + 1]),
                        stride == 3 ? Integer.parseInt(row[i + 2]) : -1));
                String target = normalizeForEval(row[2], true);
                String[] strip = layouts.get(row[1]).rankWithContext(trace, WordTable.EMPTY, WordTable.EMPTY,
                    model, trigrams, -1, -1).stripWords;
                total++;
                if (strip.length == 0) rejected++;
                for (int rank = 0; rank < strip.length; rank++) {
                    if (target.equals(normalizeForEval(strip[rank], true))) {
                        if (rank == 0) first++;
                        topThree++;
                        break;
                    }
                }
            }
        }
        if (total == 0) throw new IOException("Empty NeuroSwipe validation data");
        System.out.printf(Locale.ROOT,
            "NeuroSwipe RU: top-1 %d/%d (%.2f%%), top-3 %d/%d (%.2f%%), no match %d%n",
            first, total, 100.0 * first / total, topThree, total, 100.0 * topThree / total, rejected);
    }

    private static GestureModel gesture;

    public static void main(String[] args) throws IOException {
        Path typingDir = Path.of(args[0]);
        gesture = GestureModel.fromPath(typingDir);
        Path dictsDir = Path.of(args[1]);
        Path gateDir = Path.of(args[2]);

        TypingModel ruModel = loadModel(typingDir, true);
        TrigramModel ruTri = TrigramModel.fromPath(typingDir.resolve("ru.hxtr"));
        if (!ruTri.matches(ruModel)) throw new AssertionError("ru.hxtr hash mismatch");
        if (args.length == 4) {
            runRecordedRussianSwipes(Path.of(args[3]), dictsDir, ruModel, ruTri);
            return;
        }
        TypingModel enModel = loadModel(typingDir, false);
        TrigramModel enTri = TrigramModel.fromPath(typingDir.resolve("en.hxtr"));

        if (!enTri.matches(enModel)) throw new AssertionError("en.hxtr hash mismatch");

        System.out.printf(Locale.ROOT, "Loaded RU: %d words, %d bigrams, %d trigrams%n",
            ruModel.wordCount(), ruModel.pairCount(), ruTri.trigramCount());
        System.out.printf(Locale.ROOT, "Loaded EN: %d words, %d bigrams, %d trigrams%n",
            enModel.wordCount(), enModel.pairCount(), enTri.trigramCount());

        AutocorrectEngine eng = new AutocorrectEngine();
        eng.setRussianModel(ruModel, ruTri);
        eng.setEnglishModel(enModel, enTri);

        SimKeyboard ruKb = new SimKeyboard(true);
        SimKeyboard enKb = new SimKeyboard(false);

        List<CriticalCase> cases = loadCriticalCases(gateDir.resolve("critical-cases.json"));
        runCriticalCases(cases, eng, ruKb, enKb);

        List<String> ruSent = loadHeldOutSentences(gateDir.resolve("ru-heldout.tsv.gz"));
        List<String> enSent = loadHeldOutSentences(gateDir.resolve("en-heldout.tsv.gz"));
        runHeldOutEval(true, "RU (Tatoeba)", ruSent, ruModel, ruTri, ruKb);
        runHeldOutEval(false, "EN (Tatoeba)", enSent, enModel, enTri, enKb);

        Path ruModPath = gateDir.resolve("ru-modern-heldout.tsv.gz");
        Path enModPath = gateDir.resolve("en-modern-heldout.tsv.gz");
        if (Files.isRegularFile(ruModPath)) {
            runHeldOutEval(true, "RU (Modern 2023-2025)", loadHeldOutSentences(ruModPath), ruModel, ruTri, ruKb);
        }
        if (Files.isRegularFile(enModPath)) {
            runHeldOutEval(false, "EN (Modern 2023-2025)", loadHeldOutSentences(enModPath), enModel, enTri, enKb);
        }

        runSwipeAblation(true, dictsDir, ruSent, ruModel, ruTri, ruKb);
        runSwipeAblation(false, dictsDir, enSent, enModel, enTri, enKb);
    }
}
