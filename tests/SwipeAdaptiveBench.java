package com.dot.gigaime;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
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
import java.util.zip.GZIPInputStream;

/**
 * Offline held-out benchmark and closed-loop simulator for {@link AdaptiveSwipeModel} and
 * {@link AdaptiveSwipeLabels} across realistic swipe distortions, ablations, and grip switches.
 */
public final class SwipeAdaptiveBench {

    private interface Distortion {
        /** Returns user displacement {@code [oxPitch, oyPitch]} at normalized board coordinates {@code (u, v) in [-1, 1]^2}. */
        double[] offsetPitch(double u, double v);
        String name();
    }

    private static final Distortion CLEAN = new Distortion() {
        @Override public double[] offsetPitch(double u, double v) { return new double[]{0.0, 0.0}; }
        @Override public String name() { return "clean"; }
    };

    private static final Distortion PARALLAX = new Distortion() {
        @Override public double[] offsetPitch(double u, double v) { return new double[]{0.10, 0.26}; }
        @Override public String name() { return "parallax"; }
    };

    private static final Distortion RIGHT_THUMB_ARC = new Distortion() {
        @Override public double[] offsetPitch(double u, double v) {
            double ox = 0.06 - 0.17 * u - 0.05 * v + 0.04 * (u * u - 0.33);
            double oy = 0.16 - 0.09 * u - 0.07 * v - 0.05 * u * v;
            return new double[]{ox, oy};
        }
        @Override public String name() { return "right_thumb_arc"; }
    };

    private static final Distortion LEFT_THUMB_ARC = new Distortion() {
        @Override public double[] offsetPitch(double u, double v) {
            double ox = -0.06 - 0.17 * u + 0.05 * v - 0.04 * (u * u - 0.33);
            double oy = 0.16 + 0.09 * u - 0.07 * v + 0.05 * u * v;
            return new double[]{ox, oy};
        }
        @Override public String name() { return "left_thumb_arc"; }
    };

    private static final Distortion HEAVY_ONE_HAND = new Distortion() {
        @Override public double[] offsetPitch(double u, double v) {
            double ox = 0.12 - 0.22 * u - 0.06 * v + 0.05 * (u * u - 0.33);
            double oy = 0.24 - 0.11 * u - 0.08 * v - 0.05 * u * v;
            return new double[]{ox, oy};
        }
        @Override public String name() { return "heavy_one_hand"; }
    };

    private static final Distortion TWO_HAND_TAP_BIAS = new Distortion() {
        @Override public double[] offsetPitch(double u, double v) {
            // Symmetric two-thumb inward bias + vertical parallax.
            double ox = u < 0.0 ? 0.15 : -0.15;
            double oy = 0.20 + 0.04 * v;
            return new double[]{ox, oy};
        }
        @Override public String name() { return "two_hand_tap"; }
    };

    private static final class SimBoard {
        final boolean russian;
        final double boardW = 1080.0;
        final double coordScale = 10.0 / boardW;
        final TouchPlane plane;
        final Map<Character, SwipeDecoder.Point> swipeCenters = new HashMap<>();
        final double midX, midY, halfW, halfH;

        SimBoard(boolean russian) {
            this.russian = russian;
            String[] rows = russian
                ? new String[]{"йцукенгшщзхъ", "фывапролджэ", "ячсмитьбю"}
                : new String[]{"qwertyuiop", "asdfghjkl", "zxcvbnm"};
            double keyH = 128.0;
            double margin = 6.0;
            double rowStep = keyH + 2 * margin;
            Map<Character, TouchPlane.Rect> capMap = new LinkedHashMap<>();
            double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
            double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
            for (int r = 0; r < 3; r++) {
                double totalUnits = rows[r].length() + (r == 2 ? 2.6 : 0.0);
                double kw = boardW / totalUnits;
                double rowStart = r == 2 ? 1.3 * kw : 0.0;
                double top = margin + r * rowStep;
                double bottom = top + keyH;
                double cy = 0.5 * (top + bottom);
                for (int i = 0; i < rows[r].length(); i++) {
                    char ch = rows[r].charAt(i);
                    double left = rowStart + i * kw + 2.0;
                    double right = rowStart + (i + 1) * kw - 2.0;
                    double cx = 0.5 * (left + right);
                    capMap.put(ch, new TouchPlane.Rect(left, top, right, bottom));
                    swipeCenters.put(ch, new SwipeDecoder.Point((float) (cx * coordScale), (float) (cy * coordScale)));
                    if (cx < minX) minX = cx;
                    if (cx > maxX) maxX = cx;
                    if (cy < minY) minY = cy;
                    if (cy > maxY) maxY = cy;
                }
            }
            this.plane = TouchPlane.fromRows(russian ? "ru-portrait-1080" : "en-portrait-1080", rows, capMap);
            this.midX = 0.5 * (minX + maxX);
            this.midY = 0.5 * (minY + maxY);
            this.halfW = 0.5 * (maxX - minX);
            this.halfH = 0.5 * (maxY - minY);
        }

        double[] distortPixel(double px, double py, Distortion dist) {
            double u = (px - midX) / halfW;
            double v = (py - midY) / halfH;
            double[] o = dist.offsetPitch(u, v);
            return new double[]{px + o[0] * plane.pitchX, py + o[1] * plane.pitchY};
        }

        Map<Character, SwipeDecoder.Point> distortedSwipeCenters(Distortion dist) {
            Map<Character, SwipeDecoder.Point> out = new HashMap<>();
            for (int i = 0; i < plane.count(); i++) {
                char ch = plane.letters[i];
                double[] d = distortPixel(plane.caps[i].centerX(), plane.caps[i].centerY(), dist);
                out.put(ch, new SwipeDecoder.Point((float) (d[0] * coordScale), (float) (d[1] * coordScale)));
            }
            return out;
        }
    }

    private static final class WordItem {
        final String word;
        final int prev2Idx;
        final int prev1Idx;
        final int sessionIdx;

        WordItem(String word, int prev2Idx, int prev1Idx, int sessionIdx) {
            this.word = word;
            this.prev2Idx = prev2Idx;
            this.prev1Idx = prev1Idx;
            this.sessionIdx = sessionIdx;
        }
    }

    /**
     * Synthesizes a realistic human swipe trace with systematic spatial distortion,
     * per-key aiming jitter, interior corner-cutting, and lift-off momentum drift.
     */
    private static List<SwipeDecoder.Point> synthHumanSwipe(String word, SimBoard kb,
                                                            Distortion dist, Random rng) {
        List<double[]> waypoints = new ArrayList<>();
        int prevSlot = -1;
        for (int i = 0; i < word.length(); i++) {
            int slot = kb.plane.slotOf(word.charAt(i));
            if (slot < 0 || slot == prevSlot) continue;
            prevSlot = slot;
            double cx = kb.plane.caps[slot].centerX();
            double cy = kb.plane.caps[slot].centerY();
            double[] d = kb.distortPixel(cx, cy, dist);
            waypoints.add(d);
        }
        int m = waypoints.size();
        if (m < 2) return new ArrayList<>();

        // Apply per-waypoint aiming jitter (start tightest, end slightly noisier, interior moderate).
        double[] wx = new double[m];
        double[] wy = new double[m];
        for (int i = 0; i < m; i++) {
            double sig = (i == 0) ? 0.14 : (i == m - 1 ? 0.17 : 0.18);
            wx[i] = waypoints.get(i)[0] + rng.nextGaussian() * sig * kb.plane.pitchX;
            wy[i] = waypoints.get(i)[1] + rng.nextGaussian() * sig * kb.plane.pitchY;
        }

        // Apply realistic interior corner cutting (finger smooths sharp turns toward neighbor chord).
        double[] sx = Arrays.copyOf(wx, m);
        double[] sy = Arrays.copyOf(wy, m);
        for (int i = 1; i < m - 1; i++) {
            double cut = 0.10 + rng.nextDouble() * 0.12; // 10..22% chord shortcut
            double midX = 0.5 * (wx[i - 1] + wx[i + 1]);
            double midY = 0.5 * (wy[i - 1] + wy[i + 1]);
            sx[i] = wx[i] + cut * (midX - wx[i]);
            sy[i] = wy[i] + cut * (midY - wy[i]);
        }

        // Apply mild lift-off momentum along incoming final segment vector (0..0.14 pitch).
        double ldx = sx[m - 1] - sx[m - 2];
        double ldy = sy[m - 1] - sy[m - 2];
        double lnorm = Math.hypot(ldx, ldy);
        if (lnorm > 1e-3) {
            double drift = rng.nextDouble() * 0.14 * kb.plane.pitchX;
            sx[m - 1] += (ldx / lnorm) * drift;
            sy[m - 1] += (ldy / lnorm) * drift;
        }

        ArrayList<SwipeDecoder.Point> trace = new ArrayList<>(m * 6);
        trace.add(new SwipeDecoder.Point((float) (sx[0] * kb.coordScale), (float) (sy[0] * kb.coordScale)));
        for (int i = 1; i < m; i++) {
            int steps = 6;
            for (int k = 1; k <= steps; k++) {
                double t = k / (double) steps;
                double x = sx[i - 1] * (1.0 - t) + sx[i] * t;
                double y = sy[i - 1] * (1.0 - t) + sy[i] * t;
                if (k < steps) {
                    x += rng.nextGaussian() * 0.04 * kb.plane.pitchX;
                    y += rng.nextGaussian() * 0.04 * kb.plane.pitchY;
                }
                trace.add(new SwipeDecoder.Point((float) (x * kb.coordScale), (float) (y * kb.coordScale)));
            }
        }
        return trace;
    }

    /** Trains a simulated two-hand tap {@link AdaptiveTouchModel} for cross-grip mismatch ablation. */
    private static AdaptiveTouchModel trainTwoHandTapModel(SimBoard kb, List<WordItem> items, Random rng) {
        AdaptiveTouchModel tapModel = new AdaptiveTouchModel();
        for (int s = 0; s < 3; s++) {
            tapModel.startSession();
            for (int i = s * 40; i < Math.min(items.size(), (s + 1) * 40); i++) {
                String w = items.get(i).word;
                for (int k = 0; k < w.length(); k++) {
                    int slot = kb.plane.slotOf(w.charAt(k));
                    if (slot < 0) continue;
                    double[] d = kb.distortPixel(kb.plane.caps[slot].centerX(), kb.plane.caps[slot].centerY(), TWO_HAND_TAP_BIAS);
                    double tx = d[0] + rng.nextGaussian() * 0.16 * kb.plane.pitchX;
                    double ty = d[1] + rng.nextGaussian() * 0.16 * kb.plane.pitchY;
                    tapModel.recordTap(kb.plane, slot, tx, ty);
                }
            }
        }
        tapModel.flushPromotion(kb.plane);
        return tapModel;
    }

    /** Naive trace rectification using per-key offsets from a tap {@link AdaptiveTouchModel}. */
    private static List<SwipeDecoder.Point> rectifyWithTapModel(SimBoard kb, AdaptiveTouchModel tapModel,
                                                                List<SwipeDecoder.Point> rawTrace) {
        int n = kb.plane.count();
        double[] ox = new double[n];
        double[] oy = new double[n];
        if (!tapModel.currentOffsets(kb.plane, ox, oy)) return rawTrace;
        double[] ux = new double[n];
        double[] uy = new double[n];
        for (int i = 0; i < n; i++) {
            ux[i] = kb.plane.caps[i].centerX() + ox[i] * kb.plane.pitchX;
            uy[i] = kb.plane.caps[i].centerY() + oy[i] * kb.plane.pitchY;
        }
        double invPx = 1.0 / kb.plane.pitchX, invPy = 1.0 / kb.plane.pitchY;
        double inv2h2 = 1.0 / (2.0 * 1.0 * 1.0);
        ArrayList<SwipeDecoder.Point> out = new ArrayList<>(rawTrace.size());
        for (SwipeDecoder.Point p : rawTrace) {
            double px = p.x / kb.coordScale;
            double py = p.y / kb.coordScale;
            double nx = 0.0, ny = 0.0, den = 1e-6;
            for (int i = 0; i < n; i++) {
                double dx = (px - ux[i]) * invPx;
                double dy = (py - uy[i]) * invPy;
                double w = Math.exp(-(dx * dx + dy * dy) * inv2h2);
                nx += w * ox[i];
                ny += w * oy[i];
                den += w;
            }
            out.add(new SwipeDecoder.Point(
                (float) ((px - (nx / den) * kb.plane.pitchX) * kb.coordScale),
                (float) ((py - (ny / den) * kb.plane.pitchY) * kb.coordScale)));
        }
        return out;
    }

    private static final class ScenarioStats {
        final String lang;
        final String scenario;
        int totalWords;
        int warmupWords;
        int postWords;
        int stockTop1Post, stockTop3Post;
        int affineTop1Post, affineTop3Post, affineActivePost;
        int perKeyTop1Post, perKeyTop3Post, perKeyActivePost;
        int twoLevelTop1Post, twoLevelTop3Post, twoLevelActivePost;
        int twoLevelTop1All;
        int stockTop1All;
        int tapTransferTop1Post;
        int oracleTop1Post, oracleTop3Post;
        double p50Us, p95Us, p99Us;
        double learnedRmsErrorPitch;
        double stockRmsErrorPitch;

        ScenarioStats(String lang, String scenario) {
            this.lang = lang;
            this.scenario = scenario;
        }

        double pct(int ok, int n) { return 100.0 * ok / Math.max(1, n); }
    }

    private static final class CurvePoint {
        final int endWord;
        final String phase;
        final double stockAcc;
        final double adaptiveAcc;
        final double oracleAcc;
        final int dominantRegime;
        final double activeRate;

        CurvePoint(int endWord, String phase, double stockAcc, double adaptiveAcc,
                   double oracleAcc, int dominantRegime, double activeRate) {
            this.endWord = endWord;
            this.phase = phase;
            this.stockAcc = stockAcc;
            this.adaptiveAcc = adaptiveAcc;
            this.oracleAcc = oracleAcc;
            this.dominantRegime = dominantRegime;
            this.activeRate = activeRate;
        }
    }

    private static String norm(String w, boolean ru) {
        String low = w.toLowerCase(Locale.ROOT);
        return ru ? low.replace('ё', 'е') : low;
    }

    private static boolean matches(String got, String target, boolean ru) {
        return got != null && !got.isEmpty() && norm(got, ru).equals(norm(target, ru));
    }

    private static int findInStrip(String[] strip, String target, boolean ru) {
        for (int i = 0; i < strip.length; i++) {
            if (matches(strip[i], target, ru)) return i;
        }
        return -1;
    }

    /** Applies realistic closed-loop user behavior (no oracle labels; 15% careless false confirmations). */
    private static void applyClosedLoopFeedback(SimBoard kb, AdaptiveSwipeLabels labels,
                                                List<SwipeDecoder.Point> rawTrace,
                                                String[] strip, String target, boolean ru,
                                                long nowMs, Random fbRng) {
        if (strip == null || strip.length == 0) {
            labels.onBackspace();
            return;
        }
        int hit = findInStrip(strip, target, ru);
        if (hit == 0) {
            // Correct top-1: user keeps it and continues to next word (delayed confirmation).
            labels.onSwipeCommitted(kb.plane, kb.coordScale, rawTrace, strip[0], nowMs);
        } else if (hit > 0) {
            // Correct word is in top-2/3 strip: 80% user taps chip, 20% deletes and skips.
            if (fbRng.nextDouble() < 0.80) {
                labels.onSwipeCommitted(kb.plane, kb.coordScale, rawTrace, strip[0], nowMs);
                labels.onAlternativePicked(kb.plane, strip[hit], nowMs + 250L);
            } else {
                labels.onBackspace();
            }
        } else {
            // Completely wrong decode: 85% user deletes it; 15% carelessly leaves wrong word (drift stress!).
            if (fbRng.nextDouble() < 0.85) {
                labels.onBackspace();
            } else {
                labels.onSwipeCommitted(kb.plane, kb.coordScale, rawTrace, strip[0], nowMs);
            }
        }
    }

    private static ScenarioStats runStaticScenario(boolean ru, String scenarioName, Distortion dist,
                                                   SimBoard kb, WordTable table, SwipeDecoder stockDec,
                                                   TypingModel tm, TrigramModel tri,
                                                   List<WordItem> items, AdaptiveTouchModel tapTransferModel,
                                                   long seed) {
        ScenarioStats st = new ScenarioStats(ru ? "RU" : "EN", scenarioName);
        int warmup = 100;
        st.warmupWords = warmup;
        st.totalWords = items.size();
        st.postWords = Math.max(0, items.size() - warmup);

        SwipeDecoder oracleDec = new SwipeDecoder(table, kb.distortedSwipeCenters(dist), gesture);

        AdaptiveSwipeModel affineModel = new AdaptiveSwipeModel(AdaptiveSwipeModel.Mode.AFFINE_ONLY);
        AdaptiveSwipeLabels affineLabels = new AdaptiveSwipeLabels(affineModel);

        AdaptiveSwipeModel perKeyModel = new AdaptiveSwipeModel(AdaptiveSwipeModel.Mode.PER_KEY_ONLY);
        AdaptiveSwipeLabels perKeyLabels = new AdaptiveSwipeLabels(perKeyModel);

        AdaptiveSwipeModel twoLevelModel = new AdaptiveSwipeModel(AdaptiveSwipeModel.Mode.TWO_LEVEL);
        AdaptiveSwipeLabels twoLevelLabels = new AdaptiveSwipeLabels(twoLevelModel);

        Random traceRng = new Random(seed);
        Random fbAff = new Random(seed + 101L);
        Random fbPk = new Random(seed + 202L);
        Random fbTwo = new Random(seed + 303L);

        long[] latNs = new long[items.size()];
        int latCount = 0;
        int lastSession = -1;
        long nowMs = 10_000L;

        for (int i = 0; i < items.size(); i++) {
            WordItem item = items.get(i);
            if (item.sessionIdx != lastSession) {
                lastSession = item.sessionIdx;
                affineModel.startSession();
                perKeyModel.startSession();
                twoLevelModel.startSession();
                nowMs += 40_000L;
            } else {
                nowMs += 900L;
            }

            List<SwipeDecoder.Point> rawTrace = synthHumanSwipe(item.word, kb, dist, traceRng);
            if (rawTrace.size() < 2) continue;
            boolean post = i >= warmup;

            // 1. Stock
            SwipeDecoder.Result rStock = stockDec.rankWithContext(
                rawTrace, WordTable.EMPTY, WordTable.EMPTY, tm, tri, item.prev2Idx, item.prev1Idx);
            int hStock = findInStrip(rStock.stripWords, item.word, ru);
            if (hStock == 0) st.stockTop1All++;
            if (post) {
                if (hStock == 0) st.stockTop1Post++;
                if (hStock >= 0) st.stockTop3Post++;
            }

            // 2. Oracle rebuilt geometry
            SwipeDecoder.Result rOracle = oracleDec.rankWithContext(
                rawTrace, WordTable.EMPTY, WordTable.EMPTY, tm, tri, item.prev2Idx, item.prev1Idx);
            int hOracle = findInStrip(rOracle.stripWords, item.word, ru);
            if (post) {
                if (hOracle == 0) st.oracleTop1Post++;
                if (hOracle >= 0) st.oracleTop3Post++;
            }

            // 3. Cross-grip 2H tap transfer (optional)
            if (tapTransferModel != null && post) {
                List<SwipeDecoder.Point> tapRect = rectifyWithTapModel(kb, tapTransferModel, rawTrace);
                SwipeDecoder.Result rTap = stockDec.rankWithContext(
                    tapRect, WordTable.EMPTY, WordTable.EMPTY, tm, tri, item.prev2Idx, item.prev1Idx);
                if (findInStrip(rTap.stripWords, item.word, ru) == 0) st.tapTransferTop1Post++;
            }

            // 4. Affine-only adaptive
            boolean affAct = affineModel.isActive(kb.plane);
            List<SwipeDecoder.Point> tAff = affineModel.rectifyTrace(kb.plane, kb.coordScale, rawTrace);
            SwipeDecoder.Result rAff = stockDec.rankWithContext(
                tAff, WordTable.EMPTY, WordTable.EMPTY, tm, tri, item.prev2Idx, item.prev1Idx);
            int hAff = findInStrip(rAff.stripWords, item.word, ru);
            if (post) {
                if (affAct) st.affineActivePost++;
                if (hAff == 0) st.affineTop1Post++;
                if (hAff >= 0) st.affineTop3Post++;
            }
            applyClosedLoopFeedback(kb, affineLabels, rawTrace, rAff.stripWords, item.word, ru, nowMs, fbAff);

            // 5. Per-key-only adaptive
            boolean pkAct = perKeyModel.isActive(kb.plane);
            List<SwipeDecoder.Point> tPk = perKeyModel.rectifyTrace(kb.plane, kb.coordScale, rawTrace);
            SwipeDecoder.Result rPk = stockDec.rankWithContext(
                tPk, WordTable.EMPTY, WordTable.EMPTY, tm, tri, item.prev2Idx, item.prev1Idx);
            int hPk = findInStrip(rPk.stripWords, item.word, ru);
            if (post) {
                if (pkAct) st.perKeyActivePost++;
                if (hPk == 0) st.perKeyTop1Post++;
                if (hPk >= 0) st.perKeyTop3Post++;
            }
            applyClosedLoopFeedback(kb, perKeyLabels, rawTrace, rPk.stripWords, item.word, ru, nowMs, fbPk);

            // 6. Two-level (Affine + Per-key residuals) + latency
            boolean twoAct = twoLevelModel.isActive(kb.plane);
            long t0 = System.nanoTime();
            List<SwipeDecoder.Point> tTwo = twoLevelModel.rectifyTrace(kb.plane, kb.coordScale, rawTrace);
            long dt = System.nanoTime() - t0;
            if (post && twoAct && latCount < latNs.length) latNs[latCount++] = dt;

            SwipeDecoder.Result rTwo = stockDec.rankWithContext(
                tTwo, WordTable.EMPTY, WordTable.EMPTY, tm, tri, item.prev2Idx, item.prev1Idx);
            int hTwo = findInStrip(rTwo.stripWords, item.word, ru);
            if (hTwo == 0) st.twoLevelTop1All++;
            if (post) {
                if (twoAct) st.twoLevelActivePost++;
                if (hTwo == 0) st.twoLevelTop1Post++;
                if (hTwo >= 0) st.twoLevelTop3Post++;
            }
            applyClosedLoopFeedback(kb, twoLevelLabels, rawTrace, rTwo.stripWords, item.word, ru, nowMs, fbTwo);
        }

        if (latCount > 0) {
            Arrays.sort(latNs, 0, latCount);
            st.p50Us = latNs[latCount / 2] / 1e3;
            st.p95Us = latNs[(int) (latCount * 0.95)] / 1e3;
            st.p99Us = latNs[(int) (latCount * 0.99)] / 1e3;
        }

        // Measure final field RMS error across ALL keys (including rare/non-boundary keys!).
        int nKeys = kb.plane.count();
        double[] learnedOx = new double[nKeys];
        double[] learnedOy = new double[nKeys];
        twoLevelModel.currentOffsets(kb.plane, learnedOx, learnedOy);
        double stockErr2 = 0.0, learnedErr2 = 0.0;
        for (int s = 0; s < nKeys; s++) {
            double u = (kb.plane.caps[s].centerX() - kb.midX) / kb.halfW;
            double v = (kb.plane.caps[s].centerY() - kb.midY) / kb.halfH;
            double[] gt = dist.offsetPitch(u, v);
            stockErr2 += gt[0] * gt[0] + gt[1] * gt[1];
            double ex = learnedOx[s] - gt[0];
            double ey = learnedOy[s] - gt[1];
            learnedErr2 += ex * ex + ey * ey;
        }
        st.stockRmsErrorPitch = Math.sqrt(stockErr2 / nKeys);
        st.learnedRmsErrorPitch = Math.sqrt(learnedErr2 / nKeys);
        return st;
    }

    private static List<CurvePoint> runGripSwitchScenario(boolean ru, SimBoard kb, WordTable table,
                                                          SwipeDecoder stockDec, TypingModel tm, TrigramModel tri,
                                                          List<WordItem> items, long seed) {
        int total = Math.min(1600, items.size());
        SwipeDecoder oracleRight = new SwipeDecoder(table, kb.distortedSwipeCenters(RIGHT_THUMB_ARC), gesture);
        SwipeDecoder oracleLeft = new SwipeDecoder(table, kb.distortedSwipeCenters(LEFT_THUMB_ARC), gesture);

        AdaptiveSwipeModel model = new AdaptiveSwipeModel(AdaptiveSwipeModel.Mode.TWO_LEVEL);
        AdaptiveSwipeLabels labels = new AdaptiveSwipeLabels(model);

        Random traceRng = new Random(seed);
        Random fbRng = new Random(seed + 777L);

        int window = 50;
        int wStock = 0, wAdapt = 0, wOracle = 0, wCount = 0, wActive = 0;
        int[] regVotes = new int[3]; // index 0->-1, 1->0, 2->1
        List<CurvePoint> curve = new ArrayList<>();

        int lastSession = -1;
        long nowMs = 10_000L;

        for (int i = 0; i < total; i++) {
            WordItem item = items.get(i);
            if (item.sessionIdx != lastSession) {
                lastSession = item.sessionIdx;
                model.startSession();
                nowMs += 40_000L;
            } else {
                nowMs += 900L;
            }

            Distortion dist;
            SwipeDecoder oracleDec;
            String phase;
            if (i < 600) {
                dist = RIGHT_THUMB_ARC;
                oracleDec = oracleRight;
                phase = "right_1";
            } else if (i < 1200) {
                dist = LEFT_THUMB_ARC;
                oracleDec = oracleLeft;
                phase = "left_switch";
            } else {
                dist = RIGHT_THUMB_ARC;
                oracleDec = oracleRight;
                phase = "right_return";
            }

            List<SwipeDecoder.Point> rawTrace = synthHumanSwipe(item.word, kb, dist, traceRng);
            if (rawTrace.size() < 2) continue;

            SwipeDecoder.Result rStock = stockDec.rankWithContext(
                rawTrace, WordTable.EMPTY, WordTable.EMPTY, tm, tri, item.prev2Idx, item.prev1Idx);
            SwipeDecoder.Result rOracle = oracleDec.rankWithContext(
                rawTrace, WordTable.EMPTY, WordTable.EMPTY, tm, tri, item.prev2Idx, item.prev1Idx);

            int reg = model.activeRegime(kb.plane);
            regVotes[reg + 1]++;
            if (reg >= 0) wActive++;

            List<SwipeDecoder.Point> tAdapt = model.rectifyTrace(kb.plane, kb.coordScale, rawTrace);
            SwipeDecoder.Result rAdapt = stockDec.rankWithContext(
                tAdapt, WordTable.EMPTY, WordTable.EMPTY, tm, tri, item.prev2Idx, item.prev1Idx);

            if (findInStrip(rStock.stripWords, item.word, ru) == 0) wStock++;
            if (findInStrip(rOracle.stripWords, item.word, ru) == 0) wOracle++;
            if (findInStrip(rAdapt.stripWords, item.word, ru) == 0) wAdapt++;
            wCount++;

            applyClosedLoopFeedback(kb, labels, rawTrace, rAdapt.stripWords, item.word, ru, nowMs, fbRng);

            if ((i + 1) % window == 0 || i == total - 1) {
                int domReg = -1;
                if (regVotes[1] >= regVotes[0] && regVotes[1] >= regVotes[2]) domReg = 0;
                else if (regVotes[2] >= regVotes[0] && regVotes[2] > regVotes[1]) domReg = 1;
                curve.add(new CurvePoint(
                    i + 1, phase,
                    100.0 * wStock / Math.max(1, wCount),
                    100.0 * wAdapt / Math.max(1, wCount),
                    100.0 * wOracle / Math.max(1, wCount),
                    domReg,
                    100.0 * wActive / Math.max(1, wCount)));
                wStock = wAdapt = wOracle = wCount = wActive = 0;
                Arrays.fill(regVotes, 0);
            }
        }
        return curve;
    }

    private static void runFallbackToCleanCheck(boolean ru, SimBoard kb, SwipeDecoder stockDec,
                                                TypingModel tm, TrigramModel tri,
                                                List<WordItem> items, long seed) {
        AdaptiveSwipeModel model = new AdaptiveSwipeModel(AdaptiveSwipeModel.Mode.TWO_LEVEL);
        AdaptiveSwipeLabels labels = new AdaptiveSwipeLabels(model);
        Random traceRng = new Random(seed);
        Random fbRng = new Random(seed + 13L);
        int lastSession = -1;
        long nowMs = 10_000L;
        int cleanTotal = 0, cleanStock = 0, cleanAdapt = 0, cleanActiveAfter50 = 0, cleanAfter50 = 0;
        int deactivateAt = -1;
        for (int i = 0; i < Math.min(800, items.size()); i++) {
            WordItem item = items.get(i);
            if (item.sessionIdx != lastSession) {
                lastSession = item.sessionIdx;
                model.startSession();
                nowMs += 40_000L;
            } else {
                nowMs += 900L;
            }
            boolean cleanPhase = i >= 400;
            Distortion dist = cleanPhase ? CLEAN : RIGHT_THUMB_ARC;
            List<SwipeDecoder.Point> raw = synthHumanSwipe(item.word, kb, dist, traceRng);
            if (raw.size() < 2) continue;

            boolean act = model.isActive(kb.plane);
            if (cleanPhase && !act && deactivateAt < 0) deactivateAt = i - 400;
            SwipeDecoder.Result rStock = stockDec.rankWithContext(
                raw, WordTable.EMPTY, WordTable.EMPTY, tm, tri, item.prev2Idx, item.prev1Idx);
            List<SwipeDecoder.Point> rect = model.rectifyTrace(kb.plane, kb.coordScale, raw);
            SwipeDecoder.Result rAdapt = stockDec.rankWithContext(
                rect, WordTable.EMPTY, WordTable.EMPTY, tm, tri, item.prev2Idx, item.prev1Idx);

            if (cleanPhase) {
                cleanTotal++;
                if (findInStrip(rStock.stripWords, item.word, ru) == 0) cleanStock++;
                if (findInStrip(rAdapt.stripWords, item.word, ru) == 0) cleanAdapt++;
                if (i >= 450) {
                    cleanAfter50++;
                    if (act) cleanActiveAfter50++;
                }
            }
            applyClosedLoopFeedback(kb, labels, raw, rAdapt.stripWords, item.word, ru, nowMs, fbRng);
        }
        System.out.printf(Locale.ROOT,
            "  [%s] Fallback Right->Clean (400 clean swipes): deactivated after %d swipes | post-50 active=%.1f%% | Stock=%.2f%% vs Adaptive=%.2f%% (%+.2f pp)%n",
            ru ? "RU" : "EN", deactivateAt,
            100.0 * cleanActiveAfter50 / Math.max(1, cleanAfter50),
            100.0 * cleanStock / Math.max(1, cleanTotal),
            100.0 * cleanAdapt / Math.max(1, cleanTotal),
            100.0 * (cleanAdapt - cleanStock) / Math.max(1, cleanTotal));
    }

    private static void verifyModelInvariants(SimBoard ruKb) {
        AdaptiveSwipeModel m = new AdaptiveSwipeModel();
        AdaptiveSwipeLabels labels = new AdaptiveSwipeLabels(m);

        // 1. Protected field must suppress all learning.
        labels.setProtectedField(true);
        List<SwipeDecoder.Point> dummy = Arrays.asList(
            ruKb.swipeCenters.get('п'),
            ruKb.swipeCenters.get('р'),
            ruKb.swipeCenters.get('и'),
            ruKb.swipeCenters.get('в'),
            ruKb.swipeCenters.get('е'),
            ruKb.swipeCenters.get('т'));
        labels.onSwipeCommitted(ruKb.plane, ruKb.coordScale, dummy, "привет", 1000L);
        labels.onSwipeCommitted(ruKb.plane, ruKb.coordScale, dummy, "привет", 2000L);
        if (m.anchorCount(ruKb.plane) != 0) throw new AssertionError("protected field leaked anchors");
        labels.setProtectedField(false);

        // 2. Train extreme offsets and verify barrier + CRC-32 encode/decode roundtrip.
        for (int s = 0; s < 3; s++) {
            m.startSession();
            for (int k = 0; k < ruKb.plane.count(); k++) {
                char ch = ruKb.plane.letters[k];
                double cx = ruKb.plane.caps[k].centerX();
                double cy = ruKb.plane.caps[k].centerY();
                double dir = (k % 2 == 0) ? 0.50 : -0.50;
                double sx = (cx + dir * ruKb.plane.pitchX) * ruKb.coordScale;
                double sy = (cy + 0.52 * ruKb.plane.pitchY) * ruKb.coordScale;
                m.recordAnchor(ruKb.plane, ruKb.coordScale, ch, sx, sy, 1.0);
            }
        }
        m.flushPromotion(ruKb.plane);

        byte[] blob = m.encode();
        if (blob.length != AdaptiveSwipeModel.BINARY_SIZE) {
            throw new AssertionError("unexpected binary size: " + blob.length);
        }
        AdaptiveSwipeModel restored = AdaptiveSwipeModel.decode(blob);
        if (restored == null) throw new AssertionError("decode failed on valid blob");
        if (!Arrays.equals(blob, restored.encode())) {
            throw new AssertionError("encode/decode roundtrip mismatch");
        }
        byte[] corrupt = Arrays.copyOf(blob, blob.length);
        corrupt[42] ^= 0x5A;
        if (AdaptiveSwipeModel.decode(corrupt) != null) {
            throw new AssertionError("corrupt CRC was not rejected");
        }

        // Verify barrier invariants directly on active or promoted offsets.
        double[] ox = new double[ruKb.plane.count()];
        double[] oy = new double[ruKb.plane.count()];
        m.currentOffsets(ruKb.plane, ox, oy);
        for (int i = 0; i < ruKb.plane.count(); i++) {
            if (Math.abs(ox[i]) > AdaptiveSwipeModel.MAX_OFFSET_X + 1e-6) {
                throw new AssertionError("ox bound violated: " + ox[i]);
            }
            if (Math.abs(oy[i]) > AdaptiveSwipeModel.MAX_OFFSET_Y + 1e-6) {
                throw new AssertionError("oy bound violated: " + oy[i]);
            }
        }
        for (int p = 0; p < ruKb.plane.horizPairCount(); p++) {
            int l = ruKb.plane.horizLeft(p), r = ruKb.plane.horizRight(p);
            double gap = (ruKb.plane.caps[r].centerX() - ruKb.plane.caps[l].centerX()) / ruKb.plane.pitchX + (ox[r] - ox[l]);
            if (gap < AdaptiveSwipeModel.MIN_HORIZ_GAP - 1e-6) {
                throw new AssertionError("horizontal gap violated: " + gap);
            }
        }
        for (int p = 0; p < ruKb.plane.stackedPairCount(); p++) {
            int u = ruKb.plane.stackedUpper(p), d = ruKb.plane.stackedLower(p);
            double gap = (ruKb.plane.caps[d].centerY() - ruKb.plane.caps[u].centerY()) / ruKb.plane.pitchY + (oy[d] - oy[u]);
            if (gap < AdaptiveSwipeModel.MIN_VERT_GAP - 1e-6) {
                throw new AssertionError("vertical gap violated: " + gap);
            }
        }
    }

    private static List<WordItem> buildWordStream(boolean ru, Path gzPath, WordTable table,
                                                  TypingModel tm, int maxWords) throws IOException {
        List<WordItem> out = new ArrayList<>(maxWords);
        int sessionIdx = 0;
        int wordsInSession = 0;
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new GZIPInputStream(Files.newInputStream(gzPath)), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null && out.size() < maxWords) {
                String t = line.trim();
                if (t.isEmpty()) continue;
                List<String> toks = tokenize(t, ru);
                int prev2 = -1, prev1 = -1;
                for (String raw : toks) {
                    String low = raw.toLowerCase(Locale.ROOT);
                    if (low.length() >= 3 && isPlainSwipeWord(low, ru) && table.contains(low)) {
                        out.add(new WordItem(low, prev2, prev1, sessionIdx));
                        wordsInSession++;
                        if (wordsInSession >= 25) {
                            sessionIdx++;
                            wordsInSession = 0;
                        }
                        if (out.size() >= maxWords) break;
                    }
                    int idx = tm.indexOf(low);
                    if (idx < 0 && ru && low.indexOf('ё') >= 0) idx = tm.indexOf(low.replace('ё', 'е'));
                    prev2 = prev1;
                    prev1 = idx;
                }
            }
        }
        return out;
    }

    private static List<String> tokenize(String s, boolean ru) {
        List<String> out = new ArrayList<>();
        int n = s.length(), i = 0;
        while (i < n) {
            while (i < n && !isAlpha(s.charAt(i), ru)) i++;
            int start = i;
            while (i < n && isAlpha(s.charAt(i), ru)) i++;
            if (i > start) out.add(s.substring(start, i));
        }
        return out;
    }

    private static boolean isAlpha(char c, boolean ru) {
        char l = Character.toLowerCase(c);
        return ru ? ((l >= 'а' && l <= 'я') || l == 'ё') : (l >= 'a' && l <= 'z');
    }

    private static boolean isPlainSwipeWord(String w, boolean ru) {
        if (w.length() < 3) return false;
        char first = w.charAt(0) == 'ё' ? 'е' : w.charAt(0);
        boolean hasDiff = false;
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (!isAlpha(c, ru)) return false;
            if ((c == 'ё' ? 'е' : c) != first) hasDiff = true;
        }
        return hasDiff;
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

    private static void printStats(ScenarioStats s) {
        double stock = s.pct(s.stockTop1Post, s.postWords);
        double aff = s.pct(s.affineTop1Post, s.postWords);
        double pk = s.pct(s.perKeyTop1Post, s.postWords);
        double two = s.pct(s.twoLevelTop1Post, s.postWords);
        double ora = s.pct(s.oracleTop1Post, s.postWords);
        double act = s.pct(s.twoLevelActivePost, s.postWords);
        System.out.printf(Locale.ROOT,
            "  [%s] %-16s (n=%4d post): Stock=%5.2f%% | Affine=%5.2f%% (%+5.2f) | PerKey=%5.2f%% (%+5.2f) | TwoLvl=%5.2f%% (%+5.2f) | Oracle=%5.2f%% | Act=%5.1f%% | RMS %.3f->%.3f | lat p50=%.1fus p95=%.1fus%n",
            s.lang, s.scenario, s.postWords,
            stock,
            aff, aff - stock,
            pk, pk - stock,
            two, two - stock,
            ora, act,
            s.stockRmsErrorPitch, s.learnedRmsErrorPitch,
            s.p50Us, s.p95Us);
        if (s.tapTransferTop1Post > 0) {
            double tt = s.pct(s.tapTransferTop1Post, s.postWords);
            System.out.printf(Locale.ROOT,
                "       -> Naive 2H-Tap->1H-Swipe transfer: %5.2f%% (%+5.2f pp vs Stock, %+5.2f pp vs TwoLvl)%n",
                tt, tt - stock, tt - two);
        }
    }

    private static void writeJsonReport(Path outPath, List<ScenarioStats> allStats,
                                        List<CurvePoint> ruCurve, List<CurvePoint> enCurve) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"scenarios\": [\n");
        for (int i = 0; i < allStats.size(); i++) {
            ScenarioStats s = allStats.get(i);
            sb.append(String.format(Locale.ROOT,
                "    {\"lang\":\"%s\",\"scenario\":\"%s\",\"postWords\":%d,"
                    + "\"stockTop1\":%.3f,\"stockTop3\":%.3f,"
                    + "\"affineTop1\":%.3f,\"perKeyTop1\":%.3f,"
                    + "\"twoLevelTop1\":%.3f,\"twoLevelTop3\":%.3f,\"twoLevelActivePct\":%.2f,"
                    + "\"tapTransferTop1\":%.3f,"
                    + "\"oracleTop1\":%.3f,\"oracleTop3\":%.3f,"
                    + "\"stockRms\":%.4f,\"learnedRms\":%.4f,"
                    + "\"p50Us\":%.2f,\"p95Us\":%.2f,\"p99Us\":%.2f}%s\n",
                s.lang, s.scenario, s.postWords,
                s.pct(s.stockTop1Post, s.postWords), s.pct(s.stockTop3Post, s.postWords),
                s.pct(s.affineTop1Post, s.postWords), s.pct(s.perKeyTop1Post, s.postWords),
                s.pct(s.twoLevelTop1Post, s.postWords), s.pct(s.twoLevelTop3Post, s.postWords),
                s.pct(s.twoLevelActivePost, s.postWords),
                s.tapTransferTop1Post > 0 ? s.pct(s.tapTransferTop1Post, s.postWords) : -1.0,
                s.pct(s.oracleTop1Post, s.postWords), s.pct(s.oracleTop3Post, s.postWords),
                s.stockRmsErrorPitch, s.learnedRmsErrorPitch,
                s.p50Us, s.p95Us, s.p99Us,
                i + 1 < allStats.size() ? "," : ""));
        }
        sb.append("  ],\n  \"gripSwitchRU\": [\n");
        appendCurve(sb, ruCurve);
        sb.append("  ],\n  \"gripSwitchEN\": [\n");
        appendCurve(sb, enCurve);
        sb.append("  ]\n}\n");
        Files.writeString(outPath, sb.toString(), StandardCharsets.UTF_8);
    }

    private static void appendCurve(StringBuilder sb, List<CurvePoint> curve) {
        for (int i = 0; i < curve.size(); i++) {
            CurvePoint c = curve.get(i);
            sb.append(String.format(Locale.ROOT,
                "    {\"word\":%d,\"phase\":\"%s\",\"stock\":%.2f,\"adaptive\":%.2f,\"oracle\":%.2f,\"regime\":%d,\"activePct\":%.1f}%s\n",
                c.endWord, c.phase, c.stockAcc, c.adaptiveAcc, c.oracleAcc, c.dominantRegime, c.activeRate,
                i + 1 < curve.size() ? "," : ""));
        }
    }

    private static GestureModel gesture;

    public static void main(String[] args) throws IOException {
        Path typingDir = Path.of(args[0]);
        gesture = GestureModel.fromPath(typingDir);
        Path dictsDir = Path.of(args[1]);
        Path gateDir = Path.of(args[2]);
        Path jsonOut = args.length > 3 ? Path.of(args[3]) : null;

        SimBoard ruKb = new SimBoard(true);
        SimBoard enKb = new SimBoard(false);
        verifyModelInvariants(ruKb);
        System.out.println("Invariants & CRC-32 serialization: PASS");

        List<ScenarioStats> allStats = new ArrayList<>();
        List<CurvePoint> ruCurve = null, enCurve = null;

        Distortion[] scenarios = new Distortion[]{
            CLEAN, PARALLAX, RIGHT_THUMB_ARC, LEFT_THUMB_ARC, HEAVY_ONE_HAND
        };

        for (boolean ru : new boolean[]{true, false}) {
            String lang = ru ? "ru" : "en";
            SimBoard kb = ru ? ruKb : enKb;
            TypingModel tm = loadModel(typingDir, ru);
            TrigramModel tri = TrigramModel.fromPath(typingDir.resolve(lang + ".hxtr"));
            Path modern = dictsDir.resolve(lang + "-modern.txt");
            WordTable table = SwipeDecoder.mergedTable(
                Files.newBufferedReader(dictsDir.resolve(lang + ".txt"), StandardCharsets.UTF_8),
                Files.newBufferedReader(dictsDir.resolve(lang + "-aosp.txt"), StandardCharsets.UTF_8),
                Files.isRegularFile(modern) ? Files.newBufferedReader(modern, StandardCharsets.UTF_8) : null, ru);
            List<WordItem> items = buildWordStream(ru, gateDir.resolve(lang + "-heldout.tsv.gz"), table, tm, 1600);
            table = SwipeDecoder.withTypingVocabulary(table, tm);
            SwipeDecoder stockDec = new SwipeDecoder(table, kb.swipeCenters, gesture);

            AdaptiveTouchModel twoHandTap = trainTwoHandTapModel(kb, items, new Random(ru ? 551L : 552L));

            System.out.printf(Locale.ROOT, "%n=== ADAPTIVE SWIPE BENCHMARK (%s, %d held-out words, closed-loop + 15%% false-confirm drift) ===%n",
                lang.toUpperCase(Locale.ROOT), items.size());

            for (int si = 0; si < scenarios.length; si++) {
                Distortion d = scenarios[si];
                AdaptiveTouchModel transfer = (d == RIGHT_THUMB_ARC) ? twoHandTap : null;
                ScenarioStats st = runStaticScenario(ru, d.name(), d, kb, table, stockDec, tm, tri,
                    items, transfer, (ru ? 9000L : 19000L) + si * 31L);
                allStats.add(st);
                printStats(st);
            }

            List<CurvePoint> curve = runGripSwitchScenario(ru, kb, table, stockDec, tm, tri, items, ru ? 42001L : 42002L);
            if (ru) ruCurve = curve; else enCurve = curve;

            System.out.printf(Locale.ROOT, "  [%s] Grip Switch (0..600 Right -> 600..1200 Left -> 1200..1600 Right):%n",
                lang.toUpperCase(Locale.ROOT));
            for (CurvePoint cp : curve) {
                if (cp.endWord % 100 == 0 || cp.endWord == 650 || cp.endWord == 700 || cp.endWord == 1250 || cp.endWord == 1300) {
                    System.out.printf(Locale.ROOT,
                        "    word %4d (%-12s): Stock=%5.1f%% | Adaptive=%5.1f%% | Oracle=%5.1f%% | regime=%2d (act=%4.0f%%)%n",
                        cp.endWord, cp.phase, cp.stockAcc, cp.adaptiveAcc, cp.oracleAcc, cp.dominantRegime, cp.activeRate);
                }
            }

            // Fallback-to-clean safety check: 400 Right Thumb -> 400 Clean Desk Swipes
            runFallbackToCleanCheck(ru, kb, stockDec, tm, tri, items, ru ? 52001L : 52002L);
        }

        if (jsonOut != null) {
            writeJsonReport(jsonOut, allStats, ruCurve, enCurve);
            System.out.println("\nWrote JSON report: " + jsonOut);
        }
    }
}
