package com.dot.gigaime;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Privacy-preserving adaptive geometry model for glide/swipe typing (pure Java, zero
 * {@code android.*} imports).
 *
 * <p>Retains the original endpoint model as the first {@link #BINARY_SIZE} bytes. Confirmed
 * Russian paths can also train a small input layer for the gesture encoder. The extension
 * stores aggregate statistics separately from the original endpoint model.
 *
 * <p>Architecture:
 * <ol>
 *   <li><b>Two-level spatial field:</b> a 6-parameter Ridge-regularized 2D affine field
 *       {@code (a0, ax, ay, b0, bx, by)} captures global parallax, one-handed reach compression,
 *       and thumb tilt across all keys (including rare/non-boundary letters such as {@code ы, ъ, ь, щ}),
 *       while empirical-Bayes per-key residuals refine non-linear thumb-arc curvature.</li>
 *   <li><b>Exact safety barrier:</b> projects quantized per-key offsets through the same exact
 *       non-iterative PAVA + 2-sweep DAG barrier as {@link AdaptiveTouchModel}, enforcing
 *       {@code |ox| <= 0.30}, {@code |oy| <= 0.38}, horizontal center gap {@code >= 0.75} pitch,
 *       and vertical center gap {@code >= 0.70} pitch.</li>
 *   <li><b>Zero-rebuild trace rectification:</b> {@link #rectifyTrace} inversely un-warps incoming
 *       swipe points back into stock keyboard space (closed-form 2x2 affine inverse + smooth RBF
 *       residual fixed-point inversion), requiring zero {@link SwipeDecoder} index rebuilds.</li>
 *   <li><b>Rolling log-likelihood gate + dual grip regimes:</b> activates only when eligible
 *       ({@code >= 60} anchors across {@code >= 2} sessions or {@code >= 120} in one session,
 *       RMS {@code >= 0.075} pitch) AND the 48-anchor rolling log-likelihood gain over stock
 *       exceeds {@link #GATE_ON_GAIN}. Falls back to stock and learns a second grip regime on
 *       grip mismatch.</li>
 * </ol>
 */
public final class AdaptiveSwipeModel {
    /** Ablation mode controlling the spatial field parameterization. */
    public enum Mode {
        /** 2D Ridge affine base + empirical-Bayes per-key residuals (default). */
        TWO_LEVEL,
        /** 6-parameter 2D Ridge affine field only (no per-key residuals). */
        AFFINE_ONLY,
        /** Constant global shift + per-key residuals (no affine scale/tilt). */
        PER_KEY_ONLY
    }

    public static final int SLOTS = 40;
    public static final int MAX_CONTEXTS = 4;
    public static final int MAX_REGIMES = 2;
    public static final int BINS = 4;
    public static final int BIN_ROTATE_ANCHORS = 160;
    public static final int PROMOTE_INTERVAL = 16;
    public static final int MIN_ACTIVE_ANCHORS = 60;
    public static final int MIN_SINGLE_SESSION_ANCHORS = 120;
    public static final int MIN_ACTIVE_SESSIONS = 2;
    public static final double MIN_RMS_OFFSET = 0.075;
    public static final int GATE_WINDOW = 48;
    public static final double GATE_ON_GAIN = 2.0;
    public static final double GATE_OFF_GAIN = 0.5;
    private static final double MISMATCH_PRIOR = 6.0;
    private static final double MISMATCH_THRESHOLD = 3.8;

    public static final double START_ANCHOR_WEIGHT = 1.0;
    public static final double END_ANCHOR_WEIGHT = 0.65;

    public static final double MAX_OFFSET_X = 0.30;
    public static final double MAX_OFFSET_Y = 0.38;
    public static final double MIN_HORIZ_GAP = 0.75;
    public static final double MIN_VERT_GAP = 0.70;

    public static final double FULL_WEIGHT_DIST = 0.55;
    public static final double MAX_ANCHOR_DIST = 0.85;
    public static final double QUANT_SCALE = 256.0;

    private static final int MAX_QUANT_X = 76;      // 76 / 256 = 0.296875 <= 0.30
    private static final int MAX_QUANT_Y = 97;      // 97 / 256 = 0.37890625 <= 0.38
    private static final int MAX_HORIZ_DIFF_Q = 64; // 64 / 256 = 0.25 == 1.0 - 0.75
    private static final int MAX_VERT_DIFF_Q = 76;  // 76 / 256 = 0.296875 <= 0.30

    private static final double MAX_AFFINE_A0 = 0.26;
    private static final double MAX_AFFINE_B0 = 0.34;
    private static final double MAX_AFFINE_AX = 0.22;
    private static final double MAX_AFFINE_AY = 0.18;
    private static final double MAX_AFFINE_BX = 0.18;
    private static final double MAX_AFFINE_BY = 0.22;

    private static final double AFFINE_KEY_CAP = 10.0;
    private static final double RIDGE_INTERCEPT = 8.0;
    private static final double RIDGE_SLOPE = 14.0;
    private static final double PRIOR_KEY = 10.0;
    private static final double PRIOR_GLOBAL = 10.0;
    private static final int MIN_AFFINE_KEYS = 6;
    private static final double MIN_KEY_WEIGHT = 1.0;

    private static final double SIGMA_X = 0.35;
    private static final double SIGMA_Y = 0.40;
    private static final double INV_VAR_X = 1.0 / (SIGMA_X * SIGMA_X);
    private static final double INV_VAR_Y = 1.0 / (SIGMA_Y * SIGMA_Y);

    private static final double RBF_SIGMA_PITCH = 0.90;
    private static final double INV_TWO_RBF_VAR = 1.0 / (2.0 * RBF_SIGMA_PITCH * RBF_SIGMA_PITCH);
    private static final double RBF_BG_WEIGHT = 0.05;

    private static final int MAGIC = 0x47415357; // "GASW"
    private static final byte FORMAT_VERSION = 1;
    private static final int HEADER_BYTES = 16;
    private static final int AFFINE_BYTES = 6;
    private static final int CONTEXT_HEADER_BYTES = 28 + AFFINE_BYTES + 2; // 36 bytes (aligned)
    private static final int CONTEXT_BYTES = CONTEXT_HEADER_BYTES + SLOTS * 2 + SLOTS * BINS * 4;
    private static final int FOOTER_BYTES = 4;
    /** Fixed binary size in bytes (3044 bytes for 40 slots x 4 contexts x 4 rotating bins). */
    public static final int BINARY_SIZE = HEADER_BYTES + MAX_CONTEXTS * CONTEXT_BYTES + FOOTER_BYTES;

    private static final int FLAG_PROMOTED = 1;
    private static final int FLAG_ACTIVE = 2;
    private static final int FLAG_SUBSTANTIAL = 4;
    private static final int ALL_FLAGS = FLAG_PROMOTED | FLAG_ACTIVE | FLAG_SUBSTANTIAL;

    private static final class BoardBox {
        final double midX, midY, halfW, halfH;
        BoardBox(double midX, double midY, double halfW, double halfH) {
            this.midX = midX;
            this.midY = midY;
            this.halfW = halfW;
            this.halfH = halfH;
        }
    }

    private static final class ContextState {
        long geometryKey;
        byte regime;
        boolean promoted;
        boolean active;
        boolean hasSubstantialOffset;
        int activeBin;
        int lruOrder;
        int totalAnchors;
        int sessions;
        int activeBinAnchors;
        int anchorsSincePromotion;

        // RAM-only session guard (never persisted).
        int lastSessionId = -1;

        // Quantized 2D affine parameters (1/256 pitch units).
        byte affA0, affAx, affAy;
        byte affB0, affBx, affBy;

        // Quantized barrier-enforced per-key total offsets (1/256 pitch units).
        final byte[] frozenOx = new byte[SLOTS];
        final byte[] frozenOy = new byte[SLOTS];

        // Flattened [slot * BINS + bin] rotating accumulators: W, sum(w^2), sum(w*dx), sum(w*dy).
        final double[] binW = new double[SLOTS * BINS];
        final double[] binW2 = new double[SLOTS * BINS];
        final double[] binWx = new double[SLOTS * BINS];
        final double[] binWy = new double[SLOTS * BINS];

        void clear() {
            geometryKey = 0L;
            regime = 0;
            promoted = false;
            active = false;
            hasSubstantialOffset = false;
            activeBin = 0;
            lruOrder = 0;
            totalAnchors = 0;
            sessions = 0;
            activeBinAnchors = 0;
            anchorsSincePromotion = 0;
            lastSessionId = -1;
            affA0 = affAx = affAy = 0;
            affB0 = affBx = affBy = 0;
            Arrays.fill(frozenOx, (byte) 0);
            Arrays.fill(frozenOy, (byte) 0);
            Arrays.fill(binW, 0.0);
            Arrays.fill(binW2, 0.0);
            Arrays.fill(binWx, 0.0);
            Arrays.fill(binWy, 0.0);
        }

        void clearBin(int b) {
            for (int s = 0; s < SLOTS; s++) {
                int idx = s * BINS + b;
                binW[idx] = 0.0;
                binW2[idx] = 0.0;
                binWx[idx] = 0.0;
                binWy[idx] = 0.0;
            }
        }

        boolean isEligible() {
            return geometryKey != 0L
                && promoted
                && hasSubstantialOffset
                && ((totalAnchors >= MIN_ACTIVE_ANCHORS && sessions >= MIN_ACTIVE_SESSIONS)
                    || totalAnchors >= MIN_SINGLE_SESSION_ANCHORS);
        }

        byte flags() {
            int f = 0;
            if (promoted) f |= FLAG_PROMOTED;
            if (active) f |= FLAG_ACTIVE;
            if (hasSubstantialOffset) f |= FLAG_SUBSTANTIAL;
            return (byte) f;
        }
    }

    /** RAM-only 48-anchor (24-swipe) weighted log-likelihood gate ring buffer per geometry. */
    private static final class GateRing {
        long geometryKey;
        int lruOrder;
        int count;
        int head;
        final int[] slot = new int[GATE_WINDOW];
        final byte[] half = new byte[GATE_WINDOW]; // -1 left half (u < 0), +1 right half (u >= 0)
        final double[] dx = new double[GATE_WINDOW];
        final double[] dy = new double[GATE_WINDOW];
        final double[] weight = new double[GATE_WINDOW];

        void reset(long key, int order) {
            this.geometryKey = key;
            this.lruOrder = order;
            this.count = 0;
            this.head = 0;
        }

        void add(int s, byte uHalf, double anchorDx, double anchorDy, double w) {
            slot[head] = s;
            half[head] = uHalf;
            dx[head] = anchorDx;
            dy[head] = anchorDy;
            weight[head] = w;
            head = (head + 1) % GATE_WINDOW;
            if (count < GATE_WINDOW) count++;
        }

        double deltaLogLikelihood(ContextState ctx) {
            double total = 0.0;
            for (int i = 0; i < count; i++) {
                int s = slot[i];
                if (s < 0 || s >= SLOTS) continue;
                double ox = ctx.frozenOx[s] / QUANT_SCALE;
                double oy = ctx.frozenOy[s] / QUANT_SCALE;
                double d0 = dx[i] * dx[i] * INV_VAR_X + dy[i] * dy[i] * INV_VAR_Y;
                double rx = dx[i] - ox;
                double ry = dy[i] - oy;
                double d1 = rx * rx * INV_VAR_X + ry * ry * INV_VAR_Y;
                total += 0.5 * weight[i] * (d0 - d1);
            }
            return total;
        }

        /**
         * Measures systematic directional residual left unexplained by {@code ctx} across left/right
         * board halves (detects grip switches such as Right-Thumb <-> Left-Thumb even when both
         * grips share vertical parallax and still beat stock).
         */
        double residualMismatch(ContextState ctx) {
            double wL = 0.0, rxL = 0.0, ryL = 0.0;
            double wR = 0.0, rxR = 0.0, ryR = 0.0;
            for (int i = 0; i < count; i++) {
                int s = slot[i];
                if (s < 0 || s >= SLOTS) continue;
                double w = weight[i];
                double rx = dx[i] - (ctx.frozenOx[s] / QUANT_SCALE);
                double ry = dy[i] - (ctx.frozenOy[s] / QUANT_SCALE);
                if (half[i] < 0) {
                    wL += w; rxL += w * rx; ryL += w * ry;
                } else {
                    wR += w; rxR += w * rx; ryR += w * ry;
                }
            }
            double mismatch = 0.0;
            if (wL > 1.0) {
                double mx = rxL / wL, my = ryL / wL;
                double eff = (wL * wL) / (wL + MISMATCH_PRIOR);
                mismatch += 0.5 * eff * (mx * mx * INV_VAR_X + my * my * INV_VAR_Y);
            }
            if (wR > 1.0) {
                double mx = rxR / wR, my = ryR / wR;
                double eff = (wR * wR) / (wR + MISMATCH_PRIOR);
                mismatch += 0.5 * eff * (mx * mx * INV_VAR_X + my * my * INV_VAR_Y);
            }
            return mismatch;
        }
    }

    private final Mode mode;
    private final ContextState[] contexts = new ContextState[MAX_CONTEXTS];
    private final GateRing[] rings = new GateRing[MAX_CONTEXTS];
    private int lruClock;
    private int sessionId = 1;
    private boolean dirty;
    private final RussianSwipeAdapter adapter = new RussianSwipeAdapter();

    public AdaptiveSwipeModel() {
        this(Mode.TWO_LEVEL);
    }

    public AdaptiveSwipeModel(Mode mode) {
        this.mode = mode == null ? Mode.TWO_LEVEL : mode;
        for (int i = 0; i < MAX_CONTEXTS; i++) {
            contexts[i] = new ContextState();
            rings[i] = new GateRing();
        }
    }

    public Mode mode() { return mode; }

    /** Marks the start of a new typing session (e.g., on input-view start). */
    public synchronized void startSession() {
        sessionId++;
        if (sessionId == -1) sessionId = 1;
    }

    /** Clears all learned contexts and RAM gate rings. */
    public synchronized void reset() {
        adapter.reset();
        for (int i = 0; i < MAX_CONTEXTS; i++) {
            contexts[i].clear();
            rings[i].reset(0L, 0);
        }
        lruClock = 0;
        sessionId = 1;
        dirty = true;
    }

    public synchronized boolean isDirty() { return dirty; }
    public synchronized void clearDirty() { dirty = false; }

    /** Distance-based outlier weight: 1.0 within 0.55 pitch, linear to 0.0 at 0.85 pitch. */
    public static double anchorWeight(double dx, double dy) {
        if (!Double.isFinite(dx) || !Double.isFinite(dy)) return 0.0;
        double dist = Math.hypot(dx, dy);
        if (dist <= FULL_WEIGHT_DIST) return 1.0;
        if (dist >= MAX_ANCHOR_DIST) return 0.0;
        return (MAX_ANCHOR_DIST - dist) / (MAX_ANCHOR_DIST - FULL_WEIGHT_DIST);
    }

    /**
     * Records one labeled swipe anchor for {@code letter} at swipe coordinates {@code (swipeX, swipeY)}.
     *
     * @param coordScale scale factor mapping {@code plane} units to swipe coordinates (e.g. {@code 10.0 / boardWidth})
     */
    public synchronized boolean recordAnchor(TouchPlane plane, double coordScale, char letter,
                                             double swipeX, double swipeY, double weightScale) {
        if (plane == null || !(coordScale > 0.0) || !Double.isFinite(coordScale)) return false;
        int slot = plane.slotOf(letter);
        if (slot < 0) return false;
        return recordAnchorPixel(plane, slot, swipeX / coordScale, swipeY / coordScale, weightScale);
    }

    /**
     * Records both start and end anchors for a confirmed swipe word in swipe coordinates.
     *
     * @return {@code true} if at least one anchor fell within {@link #MAX_ANCHOR_DIST} and was recorded
     */
    public synchronized boolean recordSwipeAnchors(TouchPlane plane, double coordScale,
                                                   char firstLetter, double startX, double startY,
                                                   char lastLetter, double endX, double endY) {
        boolean a = recordAnchor(plane, coordScale, firstLetter, startX, startY, START_ANCHOR_WEIGHT);
        boolean b = recordAnchor(plane, coordScale, lastLetter, endX, endY, END_ANCHOR_WEIGHT);
        return a || b;
    }

    private boolean recordAnchorPixel(TouchPlane plane, int slot, double px, double py, double weightScale) {
        if (slot < 0 || slot >= SLOTS || slot >= plane.count()) return false;
        if (!Double.isFinite(px) || !Double.isFinite(py) || !Double.isFinite(weightScale) || weightScale <= 0.0) {
            return false;
        }
        double cx = plane.caps[slot].centerX();
        double cy = plane.caps[slot].centerY();
        double dx = (px - cx) / plane.pitchX;
        double dy = (py - cy) / plane.pitchY;
        double baseW = anchorWeight(dx, dy);
        if (baseW <= 0.0) return false;
        double w = baseW * Math.min(1.0, weightScale);

        long geo = plane.geometryKey;
        GateRing ring = getOrCreateRing(geo);
        BoardBox box = computeBoardBox(plane, Math.min(plane.count(), SLOTS));
        byte uHalf = cx < box.midX ? (byte) -1 : (byte) 1;
        ring.add(slot, uHalf, dx, dy, w);

        ContextState target = selectLearningContext(geo, ring);
        target.lruOrder = ++lruClock;

        if (target.lastSessionId != sessionId) {
            target.lastSessionId = sessionId;
            if (target.sessions < Integer.MAX_VALUE) target.sessions++;
        }

        if (target.activeBinAnchors >= BIN_ROTATE_ANCHORS) {
            target.activeBin = (target.activeBin + 1) % BINS;
            target.activeBinAnchors = 0;
            target.clearBin(target.activeBin);
        }

        int idx = slot * BINS + target.activeBin;
        target.binW[idx] += w;
        target.binW2[idx] += w * w;
        target.binWx[idx] += w * dx;
        target.binWy[idx] += w * dy;

        if (target.totalAnchors < Integer.MAX_VALUE) target.totalAnchors++;
        target.activeBinAnchors++;
        target.anchorsSincePromotion++;
        dirty = true;

        boolean enoughToPromote = (target.totalAnchors >= MIN_ACTIVE_ANCHORS && target.sessions >= MIN_ACTIVE_SESSIONS)
            || target.totalAnchors >= MIN_SINGLE_SESSION_ANCHORS;
        if (enoughToPromote) {
            if (!target.promoted || target.anchorsSincePromotion >= PROMOTE_INTERVAL) {
                promote(plane, target);
            }
        }
        updateActivationFlags(geo, ring);
        return true;
    }

    /** Forces promotion and gate re-evaluation if pending anchors exist for {@code plane}. */
    public synchronized void flushPromotion(TouchPlane plane) {
        if (plane == null) return;
        long geo = plane.geometryKey;
        for (int r = 0; r < MAX_REGIMES; r++) {
            ContextState ctx = findContext(geo, r);
            if (ctx != null
                    && ((ctx.totalAnchors >= MIN_ACTIVE_ANCHORS && ctx.sessions >= MIN_ACTIVE_SESSIONS)
                        || ctx.totalAnchors >= MIN_SINGLE_SESSION_ANCHORS)
                    && (!ctx.promoted || ctx.anchorsSincePromotion > 0)) {
                promote(plane, ctx);
                dirty = true;
            }
        }
        GateRing ring = findRing(geo);
        updateActivationFlags(geo, ring);
    }

    /** Returns {@code true} if personalized swipe rectification is currently active for {@code plane}. */
    public synchronized boolean isActive(TouchPlane plane) {
        if (confirmedPaths(plane) >= RussianSwipeAdapter.MIN_PATHS) return usesPathCalibration(plane);
        return plane != null && selectActiveContext(plane.geometryKey) != null;
    }

    synchronized boolean observePath(TouchPlane plane, RussianSwipeAdapter.Sample sample, String picked) {
        if (mode != Mode.TWO_LEVEL || !adapter.observe(plane, sample, picked)) return false;
        dirty = true;
        return true;
    }

    synchronized int confirmedPaths(TouchPlane plane) {
        return plane == null ? 0 : adapter.count(plane.geometryKey);
    }

    synchronized boolean usesPathCalibration(TouchPlane plane) {
        return plane != null && adapter.active(plane.geometryKey);
    }

    /** Returns active grip regime ({@code 0} or {@code 1}), or {@code -1} when using stock geometry. */
    public synchronized int activeRegime(TouchPlane plane) {
        if (plane == null) return -1;
        if (confirmedPaths(plane) >= RussianSwipeAdapter.MIN_PATHS) return usesPathCalibration(plane) ? 0 : -1;
        ContextState ctx = selectActiveContext(plane.geometryKey);
        return ctx == null ? -1 : ctx.regime;
    }

    /** Privacy-preserving aggregate status snapshot for Settings UI (no words, keys, or timestamps). */
    public static final class Summary {
        public static final int STATE_EMPTY = 0;
        public static final int STATE_COLLECTING = 1;
        public static final int STATE_ACTIVE = 2;
        public static final int STATE_STOCK_CLEAN = 3;
        public static final int STATE_PAUSED = 4;

        public static final Summary EMPTY = new Summary(STATE_EMPTY, 0, 0, -1, 0);

        public final int state;
        public final int swipes;
        public final int sessions;
        public final int regime;
        public final int rmsPercent;
        final boolean russianPath;

        public Summary(int state, int swipes, int sessions, int regime, int rmsPercent) {
            this(state, swipes, sessions, regime, rmsPercent, false);
        }

        Summary(int state, int swipes, int sessions, int regime, int rmsPercent, boolean russianPath) {
            this.state = state;
            this.swipes = swipes;
            this.sessions = sessions;
            this.regime = regime;
            this.rmsPercent = rmsPercent;
            this.russianPath = russianPath;
        }

        public boolean hasData() { return state != STATE_EMPTY; }
    }

    /** Returns an anonymous status summary for {@code preferredGeometryKey} (or best stored context). */
    public synchronized Summary summary(long preferredGeometryKey) {
        Summary preferred = preferredGeometryKey != 0L ? summarizeScope(preferredGeometryKey) : Summary.EMPTY;
        Summary learned = adapter.summary(preferredGeometryKey);
        if (learned != null && !(preferred.state == Summary.STATE_ACTIVE
                && learned.swipes < RussianSwipeAdapter.MIN_PATHS)) return learned;
        if (preferred.hasData()) return preferred;
        Summary any = adapter.summary(0);
        return any != null ? any : summarizeScope(0L);
    }

    public synchronized Summary summary() {
        return summary(0L);
    }

    private Summary summarizeScope(long filterGeo) {
        ContextState bestActive = null;
        ContextState bestPaused = null;
        ContextState bestClean = null;
        ContextState bestCollecting = null;
        for (int i = 0; i < MAX_CONTEXTS; i++) {
            ContextState ctx = contexts[i];
            if (ctx.geometryKey == 0L || ctx.totalAnchors <= 0) continue;
            if (filterGeo != 0L && ctx.geometryKey != filterGeo) continue;
            if (ctx.isEligible() && ctx.active) {
                if (bestActive == null || ctx.lruOrder > bestActive.lruOrder) bestActive = ctx;
            } else if (ctx.isEligible()) {
                if (bestPaused == null || ctx.lruOrder > bestPaused.lruOrder) bestPaused = ctx;
            } else if (ctx.promoted && !ctx.hasSubstantialOffset) {
                if (bestClean == null || ctx.lruOrder > bestClean.lruOrder) bestClean = ctx;
            } else {
                if (bestCollecting == null || ctx.totalAnchors > bestCollecting.totalAnchors
                        || (ctx.totalAnchors == bestCollecting.totalAnchors && ctx.lruOrder > bestCollecting.lruOrder)) {
                    bestCollecting = ctx;
                }
            }
        }
        if (bestActive != null) {
            return new Summary(Summary.STATE_ACTIVE, anchorsToSwipes(bestActive.totalAnchors),
                bestActive.sessions, bestActive.regime, computeRmsPercent(bestActive));
        }
        if (bestPaused != null) {
            return new Summary(Summary.STATE_PAUSED, anchorsToSwipes(bestPaused.totalAnchors),
                bestPaused.sessions, bestPaused.regime, computeRmsPercent(bestPaused));
        }
        if (bestClean != null) {
            return new Summary(Summary.STATE_STOCK_CLEAN, anchorsToSwipes(bestClean.totalAnchors),
                bestClean.sessions, bestClean.regime, computeRmsPercent(bestClean));
        }
        if (bestCollecting != null) {
            return new Summary(Summary.STATE_COLLECTING, anchorsToSwipes(bestCollecting.totalAnchors),
                bestCollecting.sessions, bestCollecting.regime, 0);
        }
        return Summary.EMPTY;
    }

    private static int anchorsToSwipes(int totalAnchors) {
        if (totalAnchors <= 0) return 0;
        return totalAnchors == 1 ? 1 : (totalAnchors / 2);
    }

    private static int computeRmsPercent(ContextState ctx) {
        double sumSq = 0.0;
        int count = 0;
        for (int s = 0; s < SLOTS; s++) {
            double w = 0.0;
            int base = s * BINS;
            for (int b = 0; b < BINS; b++) w += ctx.binW[base + b];
            if (w > 0.0 || ctx.frozenOx[s] != 0 || ctx.frozenOy[s] != 0) {
                double ox = ctx.frozenOx[s] / QUANT_SCALE;
                double oy = ctx.frozenOy[s] / QUANT_SCALE;
                sumSq += ox * ox + oy * oy;
                count++;
            }
        }
        return count > 0 ? (int) Math.round(Math.sqrt(sumSq / count) * 100.0) : 0;
    }

    /** Returns accumulated anchor count for the active (or primary) context of {@code plane}. */
    public synchronized int anchorCount(TouchPlane plane) {
        if (plane == null) return 0;
        ContextState ctx = selectActiveContext(plane.geometryKey);
        if (ctx == null) ctx = findContext(plane.geometryKey, 0);
        return ctx == null ? 0 : ctx.totalAnchors;
    }

    /** Copies active quantized offsets (in pitch units) into {@code outOx}/{@code outOy}. */
    public synchronized boolean currentOffsets(TouchPlane plane, double[] outOx, double[] outOy) {
        if (plane == null) return false;
        int n = plane.count();
        ContextState active = selectActiveContext(plane.geometryKey);
        if (active == null) {
            Arrays.fill(outOx, 0, n, 0.0);
            Arrays.fill(outOy, 0, n, 0.0);
            return false;
        }
        for (int i = 0; i < n; i++) {
            outOx[i] = i < SLOTS ? (active.frozenOx[i] / QUANT_SCALE) : 0.0;
            outOy[i] = i < SLOTS ? (active.frozenOy[i] / QUANT_SCALE) : 0.0;
        }
        return true;
    }

    /**
     * Inversely rectifies an incoming raw swipe trace from personalized user space back into
     * stock {@link SwipeDecoder} space without rebuilding {@code SwipeDecoder}'s lexicon index.
     *
     * <p>Returns {@code rawTrace} directly (zero allocation) when personalization is inactive.
     *
     * @param plane      keyboard geometry plane
     * @param coordScale scale mapping {@code plane} coordinates to swipe trace coordinates
     * @param rawTrace   observed raw swipe points in swipe coordinate space
     */
    public synchronized List<SwipeDecoder.Point> rectifyTrace(TouchPlane plane, double coordScale,
                                                              List<SwipeDecoder.Point> rawTrace) {
        if (plane == null || rawTrace == null || rawTrace.isEmpty()
                || !(coordScale > 0.0) || !Double.isFinite(coordScale)) {
            return rawTrace;
        }
        // Never apply both fields to the same stroke.
        List<SwipeDecoder.Point> calibrated = adapter.adjust(plane, coordScale, rawTrace);
        if (calibrated != null) return calibrated;
        ContextState active = selectActiveContext(plane.geometryKey);
        if (active == null) return rawTrace;

        int n = Math.min(plane.count(), SLOTS);
        if (n == 0) return rawTrace;

        BoardBox box = computeBoardBox(plane, n);
        double pitchX = plane.pitchX;
        double pitchY = plane.pitchY;

        double a0 = active.affA0 / QUANT_SCALE;
        double ax = active.affAx / QUANT_SCALE;
        double ay = active.affAy / QUANT_SCALE;
        double b0 = active.affB0 / QUANT_SCALE;
        double bx = active.affBx / QUANT_SCALE;
        double by = active.affBy / QUANT_SCALE;

        // Exact 2x2 inverse of normalized forward affine map:
        //   u_user = u_s + (a0 + ax*u_s + ay*v_s) * (pitchX / halfW)
        //   v_user = v_s + (b0 + bx*u_s + by*v_s) * (pitchY / halfH)
        double sx = pitchX / box.halfW;
        double sy = pitchY / box.halfH;
        double m00 = 1.0 + ax * sx;
        double m01 = ay * sx;
        double m10 = bx * sy;
        double m11 = 1.0 + by * sy;
        double det = m00 * m11 - m01 * m10;
        if (!(det > 0.25)) {
            // Defensive guard; unreachable under clamped affine bounds.
            return rawTrace;
        }
        double invDet = 1.0 / det;
        double inv00 = m11 * invDet;
        double inv01 = -m01 * invDet;
        double inv10 = -m10 * invDet;
        double inv11 = m00 * invDet;

        // Precompute per-key residuals relative to the affine base field.
        double[] cx = new double[n];
        double[] cy = new double[n];
        double[] resOx = new double[n];
        double[] resOy = new double[n];
        boolean hasResiduals = false;
        for (int s = 0; s < n; s++) {
            double kcx = plane.caps[s].centerX();
            double kcy = plane.caps[s].centerY();
            cx[s] = kcx;
            cy[s] = kcy;
            double u = (kcx - box.midX) / box.halfW;
            double v = (kcy - box.midY) / box.halfH;
            double rx = (active.frozenOx[s] / QUANT_SCALE) - (a0 + ax * u + ay * v);
            double ry = (active.frozenOy[s] / QUANT_SCALE) - (b0 + bx * u + by * v);
            resOx[s] = rx;
            resOy[s] = ry;
            if (Math.abs(rx) > 1e-4 || Math.abs(ry) > 1e-4) hasResiduals = true;
        }

        double maxDispX = (MAX_OFFSET_X + 0.04) * pitchX;
        double maxDispY = (MAX_OFFSET_Y + 0.04) * pitchY;
        double invPitchX = 1.0 / pitchX;
        double invPitchY = 1.0 / pitchY;
        double invScale = 1.0 / coordScale;

        int pts = rawTrace.size();
        ArrayList<SwipeDecoder.Point> out = new ArrayList<>(pts);
        for (int p = 0; p < pts; p++) {
            SwipeDecoder.Point pt = rawTrace.get(p);
            double px = pt.x * invScale;
            double py = pt.y * invScale;

            // Step 1: exact 2x2 affine inverse (zero boundary bias).
            double ru = (px - box.midX) / box.halfW - a0 * sx;
            double rv = (py - box.midY) / box.halfH - b0 * sy;
            double uAff = inv00 * ru + inv01 * rv;
            double vAff = inv10 * ru + inv11 * rv;
            double xAff = box.midX + uAff * box.halfW;
            double yAff = box.midY + vAff * box.halfH;

            double xRect = xAff;
            double yRect = yAff;

            // Step 2: 2-pass fixed-point local RBF residual inversion.
            if (hasResiduals) {
                double rx1 = evalRbfResidual(xAff, yAff, cx, cy, resOx, n, invPitchX, invPitchY);
                double ry1 = evalRbfResidual(xAff, yAff, cx, cy, resOy, n, invPitchX, invPitchY);
                double x1 = xAff - rx1 * pitchX;
                double y1 = yAff - ry1 * pitchY;
                double rx2 = evalRbfResidual(x1, y1, cx, cy, resOx, n, invPitchX, invPitchY);
                double ry2 = evalRbfResidual(x1, y1, cx, cy, resOy, n, invPitchX, invPitchY);
                xRect = xAff - rx2 * pitchX;
                yRect = yAff - ry2 * pitchY;
            }

            // Hard safety rail on total displacement.
            double dispX = clamp(xRect - px, -maxDispX, maxDispX);
            double dispY = clamp(yRect - py, -maxDispY, maxDispY);
            out.add(new SwipeDecoder.Point(
                (float) ((px + dispX) * coordScale),
                (float) ((py + dispY) * coordScale), pt.elapsedMs
            ));
        }
        return out;
    }

    private static double evalRbfResidual(double x, double y, double[] cx, double[] cy,
                                          double[] res, int n, double invPitchX, double invPitchY) {
        double num = 0.0;
        double den = RBF_BG_WEIGHT;
        for (int i = 0; i < n; i++) {
            double dx = (x - cx[i]) * invPitchX;
            double dy = (y - cy[i]) * invPitchY;
            double d2 = dx * dx + dy * dy;
            if (d2 > 12.0) continue; // exp(-12 / 1.62) < 6e-4
            double w = Math.exp(-d2 * INV_TWO_RBF_VAR);
            num += w * res[i];
            den += w;
        }
        return num / den;
    }

    /** Encodes full model state into a fixed-size ({@link #BINARY_SIZE}-byte) binary blob with CRC-32. */
    public synchronized byte[] encode() {
        byte[] out = new byte[BINARY_SIZE];
        ByteBuffer buf = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(MAGIC);
        buf.put(FORMAT_VERSION);
        buf.put((byte) SLOTS);
        buf.put((byte) MAX_CONTEXTS);
        buf.put((byte) BINS);
        buf.putInt(lruClock);
        buf.putInt(mode.ordinal());

        for (int c = 0; c < MAX_CONTEXTS; c++) {
            ContextState ctx = contexts[c];
            buf.putLong(ctx.geometryKey);
            buf.put(ctx.regime);
            buf.put(ctx.flags());
            buf.put((byte) ctx.activeBin);
            buf.put((byte) 0);
            buf.putInt(ctx.lruOrder);
            buf.putInt(ctx.totalAnchors);
            buf.putInt(ctx.sessions);
            buf.putShort((short) clampInt(ctx.activeBinAnchors, 0, 65535));
            buf.putShort((short) clampInt(ctx.anchorsSincePromotion, 0, 65535));
            buf.put(ctx.affA0);
            buf.put(ctx.affAx);
            buf.put(ctx.affAy);
            buf.put(ctx.affB0);
            buf.put(ctx.affBx);
            buf.put(ctx.affBy);
            buf.putShort((short) 0);
            buf.put(ctx.frozenOx);
            buf.put(ctx.frozenOy);
            for (int s = 0; s < SLOTS; s++) {
                for (int b = 0; b < BINS; b++) {
                    int idx = s * BINS + b;
                    double w = ctx.binW[idx];
                    if (w > 0.0 && Double.isFinite(w)) {
                        double ratio = clamp(ctx.binW2[idx] / w, 0.0, 1.0);
                        int ratioQ = clampInt((int) Math.round(ratio * 255.0), 1, 255);
                        buf.put(encodeWeight8(w));
                        buf.put((byte) ratioQ);
                        buf.put(encodeMean8(ctx.binWx[idx] / w));
                        buf.put(encodeMean8(ctx.binWy[idx] / w));
                    } else {
                        buf.put((byte) 0);
                        buf.put((byte) 0);
                        buf.put((byte) 0);
                        buf.put((byte) 0);
                    }
                }
            }
        }

        CRC32 crc = new CRC32();
        crc.update(out, 0, BINARY_SIZE - FOOTER_BYTES);
        buf.putInt((int) crc.getValue());
        return out;
    }

    /** Decodes a persisted binary blob, returning {@code null} on format/CRC/bounds error. */
    public static AdaptiveSwipeModel decode(byte[] data) {
        if (data == null || data.length != BINARY_SIZE) return null;
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
        int storedCrc = buf.getInt(BINARY_SIZE - FOOTER_BYTES);
        CRC32 crc = new CRC32();
        crc.update(data, 0, BINARY_SIZE - FOOTER_BYTES);
        if ((int) crc.getValue() != storedCrc) return null;

        if (buf.getInt() != MAGIC) return null;
        if (buf.get() != FORMAT_VERSION) return null;
        if ((buf.get() & 0xFF) != SLOTS) return null;
        if ((buf.get() & 0xFF) != MAX_CONTEXTS) return null;
        if ((buf.get() & 0xFF) != BINS) return null;

        int lru = buf.getInt();
        int modeOrd = buf.getInt();
        Mode[] modes = Mode.values();
        if (modeOrd < 0 || modeOrd >= modes.length) return null;

        AdaptiveSwipeModel model = new AdaptiveSwipeModel(modes[modeOrd]);
        model.lruClock = lru;

        for (int c = 0; c < MAX_CONTEXTS; c++) {
            ContextState ctx = model.contexts[c];
            ctx.geometryKey = buf.getLong();
            ctx.regime = buf.get();
            int flags = buf.get() & 0xFF;
            int activeBin = buf.get() & 0xFF;
            buf.get(); // pad
            ctx.lruOrder = buf.getInt();
            ctx.totalAnchors = buf.getInt();
            ctx.sessions = buf.getInt();
            ctx.activeBinAnchors = buf.getShort() & 0xFFFF;
            ctx.anchorsSincePromotion = buf.getShort() & 0xFFFF;
            ctx.affA0 = buf.get();
            ctx.affAx = buf.get();
            ctx.affAy = buf.get();
            ctx.affB0 = buf.get();
            ctx.affBx = buf.get();
            ctx.affBy = buf.get();
            buf.getShort(); // pad

            if ((flags & ~ALL_FLAGS) != 0) return null;
            if (activeBin >= BINS) return null;
            if (ctx.totalAnchors < 0 || ctx.sessions < 0) return null;
            if (ctx.geometryKey != 0L && (ctx.regime < 0 || ctx.regime >= MAX_REGIMES)) return null;

            ctx.activeBin = activeBin;
            ctx.promoted = (flags & FLAG_PROMOTED) != 0;
            ctx.active = (flags & FLAG_ACTIVE) != 0;
            ctx.hasSubstantialOffset = (flags & FLAG_SUBSTANTIAL) != 0;
            ctx.lastSessionId = -1;

            buf.get(ctx.frozenOx);
            buf.get(ctx.frozenOy);
            for (int s = 0; s < SLOTS; s++) {
                if (ctx.frozenOx[s] < -MAX_QUANT_X || ctx.frozenOx[s] > MAX_QUANT_X) return null;
                if (ctx.frozenOy[s] < -MAX_QUANT_Y || ctx.frozenOy[s] > MAX_QUANT_Y) return null;
            }
            for (int s = 0; s < SLOTS; s++) {
                for (int b = 0; b < BINS; b++) {
                    int idx = s * BINS + b;
                    int wCode = buf.get() & 0xFF;
                    int ratioQ = buf.get() & 0xFF;
                    byte mxCode = buf.get();
                    byte myCode = buf.get();
                    double w = decodeWeight8(wCode);
                    if (w > 0.0) {
                        double ratio = ratioQ == 0 ? 1.0 : (ratioQ / 255.0);
                        ctx.binW[idx] = w;
                        ctx.binW2[idx] = w * ratio;
                        ctx.binWx[idx] = w * decodeMean8(mxCode);
                        ctx.binWy[idx] = w * decodeMean8(myCode);
                    }
                }
            }
        }
        model.dirty = false;
        return model;
    }

    public static AdaptiveSwipeModel decodeOrEmpty(byte[] data) {
        AdaptiveSwipeModel decoded = decode(data);
        return decoded != null ? decoded : new AdaptiveSwipeModel();
    }

    synchronized byte[] storedBytes() { return adapter.append(encode()); }

    static AdaptiveSwipeModel fromStorage(byte[] data) {
        if (data.length < BINARY_SIZE) return new AdaptiveSwipeModel();
        AdaptiveSwipeModel m = decode(Arrays.copyOf(data, BINARY_SIZE));
        if (m == null) return new AdaptiveSwipeModel();
        m.adapter.restore(data, BINARY_SIZE);
        return m;
    }

    // ---- Two-level Ridge affine + empirical Bayes promotion & barrier quantization ----

    private void promote(TouchPlane plane, ContextState ctx) {
        int n = Math.min(plane.count(), SLOTS);
        BoardBox box = computeBoardBox(plane, n);

        double[] slotW = new double[n];
        double[] slotW2 = new double[n];
        double[] slotWx = new double[n];
        double[] slotWy = new double[n];
        double[] uSlot = new double[n];
        double[] vSlot = new double[n];

        int keysObserved = 0;
        double globalW = 0.0, globalWx = 0.0, globalWy = 0.0;
        double totalW = 0.0;

        // 3x3 symmetric normal matrix for [1, u, v].
        double m00 = RIDGE_INTERCEPT, m01 = 0.0, m02 = 0.0;
        double m11 = RIDGE_SLOPE, m12 = 0.0, m22 = RIDGE_SLOPE;
        double rhsX0 = 0.0, rhsX1 = 0.0, rhsX2 = 0.0;
        double rhsY0 = 0.0, rhsY1 = 0.0, rhsY2 = 0.0;

        for (int s = 0; s < n; s++) {
            double w = 0.0, w2 = 0.0, wx = 0.0, wy = 0.0;
            int base = s * BINS;
            for (int b = 0; b < BINS; b++) {
                w += ctx.binW[base + b];
                w2 += ctx.binW2[base + b];
                wx += ctx.binWx[base + b];
                wy += ctx.binWy[base + b];
            }
            slotW[s] = w;
            slotW2[s] = w2;
            slotWx[s] = wx;
            slotWy[s] = wy;
            totalW += w;

            double u = (plane.caps[s].centerX() - box.midX) / box.halfW;
            double v = (plane.caps[s].centerY() - box.midY) / box.halfH;
            uSlot[s] = u;
            vSlot[s] = v;

            if (w >= MIN_KEY_WEIGHT) {
                keysObserved++;
                double cap = Math.min(w, AFFINE_KEY_CAP);
                double mx = wx / w;
                double my = wy / w;
                globalW += cap;
                globalWx += cap * mx;
                globalWy += cap * my;

                m00 += cap;
                m01 += cap * u;
                m02 += cap * v;
                m11 += cap * u * u;
                m12 += cap * u * v;
                m22 += cap * v * v;

                rhsX0 += cap * mx;
                rhsX1 += cap * u * mx;
                rhsX2 += cap * v * mx;
                rhsY0 += cap * my;
                rhsY1 += cap * u * my;
                rhsY2 += cap * v * my;
            }
        }

        double a0 = 0.0, ax = 0.0, ay = 0.0;
        double b0 = 0.0, bx = 0.0, by = 0.0;
        if (mode == Mode.PER_KEY_ONLY) {
            if (keysObserved >= MIN_AFFINE_KEYS && globalW > 0.0) {
                double gShrink = globalW / (globalW + PRIOR_GLOBAL);
                a0 = clamp(gShrink * (globalWx / globalW), -MAX_AFFINE_A0, MAX_AFFINE_A0);
                b0 = clamp(gShrink * (globalWy / globalW), -MAX_AFFINE_B0, MAX_AFFINE_B0);
            }
        } else if (keysObserved >= MIN_AFFINE_KEYS) {
            double[] px = solveSym3x3(m00, m01, m02, m11, m12, m22, rhsX0, rhsX1, rhsX2);
            double[] py = solveSym3x3(m00, m01, m02, m11, m12, m22, rhsY0, rhsY1, rhsY2);
            if (px != null && py != null) {
                a0 = clampFinite(px[0], -MAX_AFFINE_A0, MAX_AFFINE_A0);
                ax = clampFinite(px[1], -MAX_AFFINE_AX, MAX_AFFINE_AX);
                ay = clampFinite(px[2], -MAX_AFFINE_AY, MAX_AFFINE_AY);
                b0 = clampFinite(py[0], -MAX_AFFINE_B0, MAX_AFFINE_B0);
                bx = clampFinite(py[1], -MAX_AFFINE_BX, MAX_AFFINE_BX);
                by = clampFinite(py[2], -MAX_AFFINE_BY, MAX_AFFINE_BY);
            }
        }

        // Quantize affine parameters first so residuals are consistent with persisted affine params.
        ctx.affA0 = quantByte(a0, MAX_AFFINE_A0);
        ctx.affAx = quantByte(ax, MAX_AFFINE_AX);
        ctx.affAy = quantByte(ay, MAX_AFFINE_AY);
        ctx.affB0 = quantByte(b0, MAX_AFFINE_B0);
        ctx.affBx = quantByte(bx, MAX_AFFINE_BX);
        ctx.affBy = quantByte(by, MAX_AFFINE_BY);

        double qa0 = ctx.affA0 / QUANT_SCALE;
        double qax = ctx.affAx / QUANT_SCALE;
        double qay = ctx.affAy / QUANT_SCALE;
        double qb0 = ctx.affB0 / QUANT_SCALE;
        double qbx = ctx.affBx / QUANT_SCALE;
        double qby = ctx.affBy / QUANT_SCALE;

        double[] rawOx = new double[n];
        double[] rawOy = new double[n];
        for (int s = 0; s < n; s++) {
            double priorX = qa0 + qax * uSlot[s] + qay * vSlot[s];
            double priorY = qb0 + qbx * uSlot[s] + qby * vSlot[s];
            if (mode == Mode.AFFINE_ONLY) {
                rawOx[s] = priorX;
                rawOy[s] = priorY;
            } else if (slotW[s] > 0.0 && slotW2[s] > 0.0) {
                double nEff = (slotW[s] * slotW[s]) / slotW2[s];
                double alpha = nEff / (nEff + PRIOR_KEY);
                double meanX = slotWx[s] / slotW[s];
                double meanY = slotWy[s] / slotW[s];
                rawOx[s] = priorX + alpha * (meanX - priorX);
                rawOy[s] = priorY + alpha * (meanY - priorY);
            } else {
                rawOx[s] = priorX;
                rawOy[s] = priorY;
            }
        }

        Arrays.fill(ctx.frozenOx, (byte) 0);
        Arrays.fill(ctx.frozenOy, (byte) 0);
        quantizeHorizontal(plane, rawOx, ctx.frozenOx, n);
        quantizeVertical(plane, rawOy, ctx.frozenOy, n);

        double rmsNum = 0.0;
        double rmsDen = 0.0;
        if (totalW > 0.0) {
            for (int s = 0; s < n; s++) {
                double ox = ctx.frozenOx[s] / QUANT_SCALE;
                double oy = ctx.frozenOy[s] / QUANT_SCALE;
                // Blend observed-key weight with uniform board coverage so edge-only distortion counts.
                double w = slotW[s] + 1.0;
                rmsNum += w * (ox * ox + oy * oy);
                rmsDen += w;
            }
        }
        double rms = rmsDen > 0.0 ? Math.sqrt(rmsNum / rmsDen) : 0.0;
        ctx.hasSubstantialOffset = rms >= MIN_RMS_OFFSET;
        ctx.promoted = true;
        ctx.anchorsSincePromotion = 0;
    }

    private static double[] solveSym3x3(double a00, double a01, double a02,
                                        double a11, double a12, double a22,
                                        double b0, double b1, double b2) {
        double c00 = a11 * a22 - a12 * a12;
        double c01 = a02 * a12 - a01 * a22;
        double c02 = a01 * a12 - a02 * a11;
        double det = a00 * c00 + a01 * c01 + a02 * c02;
        if (!(det > 1e-12) || !Double.isFinite(det)) return null;

        double c11 = a00 * a22 - a02 * a02;
        double c12 = a01 * a02 - a00 * a12;
        double c22 = a00 * a11 - a01 * a01;
        double inv = 1.0 / det;
        return new double[]{
            (c00 * b0 + c01 * b1 + c02 * b2) * inv,
            (c01 * b0 + c11 * b1 + c12 * b2) * inv,
            (c02 * b0 + c12 * b1 + c22 * b2) * inv
        };
    }

    private static BoardBox computeBoardBox(TouchPlane plane, int n) {
        double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            double x = plane.caps[i].centerX();
            double y = plane.caps[i].centerY();
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
        }
        double midX = 0.5 * (minX + maxX);
        double midY = 0.5 * (minY + maxY);
        double halfW = Math.max(plane.pitchX, 0.5 * (maxX - minX));
        double halfH = Math.max(plane.pitchY, 0.5 * (maxY - minY));
        return new BoardBox(midX, midY, halfW, halfH);
    }

    private static byte quantByte(double v, double maxAbs) {
        int lim = Math.min(127, (int) Math.floor(maxAbs * QUANT_SCALE));
        int q = (int) Math.round(clampFinite(v, -maxAbs, maxAbs) * QUANT_SCALE);
        return (byte) clampInt(q, -lim, lim);
    }

    private static void quantizeHorizontal(TouchPlane plane, double[] rawOx, byte[] outQx, int n) {
        for (int r = 0; r < plane.rowCount; r++) {
            int start = plane.rowStart(r);
            int end = Math.min(plane.rowEnd(r), n);
            int m = end - start;
            if (m <= 0) continue;

            double[] yQ = new double[m];
            int[] sQ = new int[m];
            for (int k = 0; k < m; k++) {
                yQ[k] = clampFinite(rawOx[start + k] * QUANT_SCALE, -MAX_QUANT_X, MAX_QUANT_X);
                if (k > 0) {
                    int dQ = Math.min(MAX_HORIZ_DIFF_Q,
                        (int) Math.floor(maxHorizDiff(plane, start + k - 1, start + k) * QUANT_SCALE));
                    sQ[k] = sQ[k - 1] + Math.max(0, dQ);
                }
            }
            int[] bStart = new int[m];
            int[] bEnd = new int[m];
            double[] bSum = new double[m];
            int top = 0;
            for (int k = 0; k < m; k++) {
                bStart[top] = k;
                bEnd[top] = k;
                bSum[top] = yQ[k] + sQ[k];
                top++;
                while (top >= 2) {
                    int a = top - 2;
                    int b = top - 1;
                    double meanA = bSum[a] / (bEnd[a] - bStart[a] + 1);
                    double meanB = bSum[b] / (bEnd[b] - bStart[b] + 1);
                    if (meanA > meanB) {
                        bEnd[a] = bEnd[b];
                        bSum[a] += bSum[b];
                        top--;
                    } else {
                        break;
                    }
                }
            }
            for (int bi = 0; bi < top; bi++) {
                int a = bStart[bi];
                int b = bEnd[bi];
                int zq = (int) Math.round(bSum[bi] / (b - a + 1));
                for (int k = a; k <= b; k++) {
                    outQx[start + k] = (byte) clampInt(zq - sQ[k], -MAX_QUANT_X, MAX_QUANT_X);
                }
            }
        }
    }

    private static void quantizeVertical(TouchPlane plane, double[] rawOy, byte[] outQy, int n) {
        int rCount = plane.rowCount;
        int[] dVQ = new int[Math.max(0, rCount - 1)];
        Arrays.fill(dVQ, MAX_VERT_DIFF_Q);
        int edgeCount = plane.stackedPairCount();
        for (int e = 0; e < edgeCount; e++) {
            int u = plane.stackedUpper(e);
            int d = plane.stackedLower(e);
            if (u >= n || d >= n) continue;
            int r = plane.rows[u];
            if (r >= 0 && r < dVQ.length) {
                int edgeQ = Math.max(0, (int) Math.floor(maxVertDiff(plane, u, d) * QUANT_SCALE));
                if (edgeQ < dVQ[r]) dVQ[r] = edgeQ;
            }
        }
        int[] rowS = new int[Math.max(1, rCount)];
        for (int r = 0; r < dVQ.length; r++) {
            rowS[r + 1] = rowS[r] + dVQ[r];
        }

        double[] yQ = new double[n];
        double[] hiQ = new double[n];
        double[] loQ = new double[n];
        for (int i = 0; i < n; i++) {
            double c = clampFinite(rawOy[i] * QUANT_SCALE, -MAX_QUANT_Y, MAX_QUANT_Y);
            yQ[i] = c;
            hiQ[i] = c;
            loQ[i] = c;
        }
        for (int e = 0; e < edgeCount; e++) {
            int u = plane.stackedUpper(e);
            int d = plane.stackedLower(e);
            if (u >= n || d >= n) continue;
            int dV = dVQ[plane.rows[u]];
            double dSafe = dV > 0 ? dV - 1e-9 : 0.0;
            double minD = hiQ[u] - dSafe;
            if (hiQ[d] < minD) hiQ[d] = minD;
        }
        for (int e = edgeCount - 1; e >= 0; e--) {
            int u = plane.stackedUpper(e);
            int d = plane.stackedLower(e);
            if (u >= n || d >= n) continue;
            int dV = dVQ[plane.rows[u]];
            double dSafe = dV > 0 ? dV - 1e-9 : 0.0;
            double maxU = loQ[d] + dSafe;
            if (loQ[u] > maxU) loQ[u] = maxU;
        }
        for (int i = 0; i < n; i++) {
            double val = (loQ[i] == hiQ[i]) ? yQ[i] : 0.5 * (loQ[i] + hiQ[i]);
            int rs = rowS[plane.rows[i]];
            int zq = (int) Math.round(val + rs);
            outQy[i] = (byte) clampInt(zq - rs, -MAX_QUANT_Y, MAX_QUANT_Y);
        }
    }

    private static double maxHorizDiff(TouchPlane plane, int leftSlot, int rightSlot) {
        double baseDx = (plane.caps[rightSlot].centerX() - plane.caps[leftSlot].centerX()) / plane.pitchX;
        return Math.max(0.0, Math.min(1.0 - MIN_HORIZ_GAP, baseDx - MIN_HORIZ_GAP));
    }

    private static double maxVertDiff(TouchPlane plane, int upperSlot, int lowerSlot) {
        double baseDy = (plane.caps[lowerSlot].centerY() - plane.caps[upperSlot].centerY()) / plane.pitchY;
        return Math.max(0.0, Math.min(1.0 - MIN_VERT_GAP, baseDy - MIN_VERT_GAP));
    }

    // ---- Dual grip-regime routing and rolling gate ----

    private ContextState selectLearningContext(long geo, GateRing ring) {
        ContextState r0 = findContext(geo, 0);
        if (r0 == null) return allocateContext(geo, (byte) 0);
        if (!r0.isEligible()) return r0;

        if (ring == null || ring.count < GATE_WINDOW) {
            ContextState r1 = findContext(geo, 1);
            if (r1 != null && r1.isEligible() && r1.active && !r0.active) return r1;
            return r0;
        }
        double ll0 = ring.deltaLogLikelihood(r0);
        double mis0 = ring.residualMismatch(r0);
        ContextState r1 = findContext(geo, 1);
        boolean e1 = r1 != null && r1.isEligible();
        double ll1 = e1 ? ring.deltaLogLikelihood(r1) : Double.NEGATIVE_INFINITY;
        double mis1 = e1 ? ring.residualMismatch(r1) : Double.POSITIVE_INFINITY;

        if (e1) {
            if (ll1 > GATE_OFF_GAIN && ll1 > ll0) return r1;
            if (ll0 > GATE_OFF_GAIN && ll0 >= ll1) return r0;
            // Neither beats stock cleanly; route to the less-mismatched regime.
            return mis1 < mis0 ? r1 : r0;
        }
        // Regime 1 not yet eligible: keep updating Regime 0 only if it explains the ring without systematic mismatch.
        if (ll0 > GATE_OFF_GAIN && mis0 <= MISMATCH_THRESHOLD) return r0;
        // Regime 0 failed gate or shows strong directional mismatch (e.g., Right->Left hand switch): train Regime 1.
        return r1 != null ? r1 : allocateContext(geo, (byte) 1);
    }

    private void updateActivationFlags(long geo, GateRing ring) {
        ContextState r0 = findContext(geo, 0);
        ContextState r1 = findContext(geo, 1);
        boolean e0 = r0 != null && r0.isEligible();
        boolean e1 = r1 != null && r1.isEligible();
        if (!e0 && !e1) {
            if (r0 != null) r0.active = false;
            if (r1 != null) r1.active = false;
            return;
        }
        if (ring != null && ring.count >= GATE_WINDOW) {
            double ll0 = e0 ? ring.deltaLogLikelihood(r0) : Double.NEGATIVE_INFINITY;
            double ll1 = e1 ? ring.deltaLogLikelihood(r1) : Double.NEGATIVE_INFINITY;
            double thr0 = (r0 != null && r0.active) ? GATE_OFF_GAIN : GATE_ON_GAIN;
            double thr1 = (r1 != null && r1.active) ? GATE_OFF_GAIN : GATE_ON_GAIN;
            boolean ok0 = e0 && ll0 > thr0;
            boolean ok1 = e1 && ll1 > thr1;
            boolean pick0 = ok0 && (!ok1 || ll0 >= ll1);
            boolean pick1 = !pick0 && ok1;
            if (r0 != null) r0.active = pick0;
            if (r1 != null) r1.active = pick1;
        } else {
            if (r0 != null && !e0) r0.active = false;
            if (r1 != null && !e1) r1.active = false;
            if (r0 != null && r1 != null && r0.active && r1.active) {
                if (r0.lruOrder >= r1.lruOrder) r1.active = false;
                else r0.active = false;
            }
        }
    }

    private ContextState selectActiveContext(long geo) {
        ContextState r0 = findContext(geo, 0);
        ContextState r1 = findContext(geo, 1);
        boolean e0 = r0 != null && r0.isEligible();
        boolean e1 = r1 != null && r1.isEligible();
        if (!e0 && !e1) return null;

        GateRing ring = findRing(geo);
        if (ring != null && ring.count >= GATE_WINDOW) {
            double ll0 = e0 ? ring.deltaLogLikelihood(r0) : Double.NEGATIVE_INFINITY;
            double ll1 = e1 ? ring.deltaLogLikelihood(r1) : Double.NEGATIVE_INFINITY;
            double thr0 = (r0 != null && r0.active) ? GATE_OFF_GAIN : GATE_ON_GAIN;
            double thr1 = (r1 != null && r1.active) ? GATE_OFF_GAIN : GATE_ON_GAIN;
            boolean ok0 = e0 && ll0 > thr0;
            boolean ok1 = e1 && ll1 > thr1;
            if (ok0 && (!ok1 || ll0 >= ll1)) return r0;
            if (ok1) return r1;
            return null;
        }
        if (e0 && r0.active && !(e1 && r1.active && r1.lruOrder > r0.lruOrder)) return r0;
        if (e1 && r1.active) return r1;
        return null;
    }

    private ContextState findContext(long geo, int regime) {
        for (int i = 0; i < MAX_CONTEXTS; i++) {
            ContextState ctx = contexts[i];
            if (ctx.geometryKey == geo && ctx.regime == regime) return ctx;
        }
        return null;
    }

    private ContextState allocateContext(long geo, byte regime) {
        for (int i = 0; i < MAX_CONTEXTS; i++) {
            if (contexts[i].geometryKey == 0L) {
                contexts[i].clear();
                contexts[i].geometryKey = geo;
                contexts[i].regime = regime;
                contexts[i].lruOrder = ++lruClock;
                return contexts[i];
            }
        }
        int victim = -1;
        for (int i = 0; i < MAX_CONTEXTS; i++) {
            if (contexts[i].geometryKey == geo) continue;
            if (victim < 0 || contexts[i].lruOrder < contexts[victim].lruOrder) victim = i;
        }
        if (victim < 0) {
            victim = 0;
            for (int i = 1; i < MAX_CONTEXTS; i++) {
                if (contexts[i].lruOrder < contexts[victim].lruOrder) victim = i;
            }
        }
        ContextState chosen = contexts[victim];
        chosen.clear();
        chosen.geometryKey = geo;
        chosen.regime = regime;
        chosen.lruOrder = ++lruClock;
        return chosen;
    }

    private GateRing findRing(long geo) {
        for (int i = 0; i < MAX_CONTEXTS; i++) {
            if (rings[i].geometryKey == geo) return rings[i];
        }
        return null;
    }

    private GateRing getOrCreateRing(long geo) {
        int empty = -1;
        int oldest = 0;
        for (int i = 0; i < MAX_CONTEXTS; i++) {
            if (rings[i].geometryKey == geo) {
                rings[i].lruOrder = ++lruClock;
                return rings[i];
            }
            if (rings[i].geometryKey == 0L && empty < 0) empty = i;
            if (rings[i].lruOrder < rings[oldest].lruOrder) oldest = i;
        }
        int target = empty >= 0 ? empty : oldest;
        rings[target].reset(geo, ++lruClock);
        return rings[target];
    }

    // ---- Compact 8-bit encodings ----

    private static byte encodeWeight8(double w) {
        if (!(w > 0.0) || !Double.isFinite(w)) return 0;
        if (w < 0.0625) {
            int mant = (int) Math.round(w * 256.0);
            if (mant <= 0) return 0;
            if (mant >= 16) return (byte) 0x10;
            return (byte) mant;
        }
        if (w >= 1984.0) return (byte) 0xFF;
        int exp = 1;
        double scaled = w * 256.0;
        while (scaled >= 32.0 && exp < 15) {
            scaled *= 0.5;
            exp++;
        }
        int mant = (int) Math.round(scaled) - 16;
        if (mant < 0) mant = 0;
        if (mant >= 16) {
            if (exp < 15) { exp++; mant = 0; }
            else { mant = 15; }
        }
        return (byte) ((exp << 4) | mant);
    }

    private static double decodeWeight8(int code) {
        int u = code & 0xFF;
        if (u == 0) return 0.0;
        int exp = u >>> 4;
        int mant = u & 0x0F;
        if (exp == 0) return mant / 256.0;
        return Math.scalb(16.0 + mant, exp - 9);
    }

    private static byte encodeMean8(double mean) {
        double clamped = clamp(mean, -MAX_ANCHOR_DIST, MAX_ANCHOR_DIST);
        int q = (int) Math.round(clamped * (127.0 / MAX_ANCHOR_DIST));
        return (byte) clampInt(q, -127, 127);
    }

    private static double decodeMean8(byte code) {
        int q = clampInt(code, -127, 127);
        return q * (MAX_ANCHOR_DIST / 127.0);
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static double clampFinite(double v, double lo, double hi) {
        if (Double.isNaN(v)) return 0.0;
        return clamp(v, lo, hi);
    }

    private static int clampInt(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
