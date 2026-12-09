package com.dot.gigaime;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.CRC32;

/**
 * Privacy-preserving per-key touch offset model (pure Java, zero {@code android.*} imports).
 *
 * <p>Persists only a fixed-size ({@link #BINARY_SIZE}-byte) binary blob containing anonymous
 * slot-level running sums across rotating bins and quantized frozen key-center offsets —
 * never words, characters, or wall-clock timestamps.
 *
 * <p>Safety invariants:
 * <ul>
 *   <li>Exact non-iterative {@link #separate(TouchPlane, double[], double[])} barrier enforcing
 *       {@code |ox| <= 0.32}, {@code |oy| <= 0.40}, same-row horizontal center gap {@code >= 0.75}
 *       pitch, and stacked adjacent-row vertical center gap {@code >= 0.70} pitch while leaving
 *       already-valid offsets bit-for-bit unchanged.</li>
 *   <li>Activates only after {@code >= 150} labeled taps across {@code >= 2} sessions with
 *       RMS offset {@code >= 0.08} pitch AND positive 32-tap log-likelihood gain over stock
 *       centers; otherwise falls back to stock centers and learns a second grip regime.</li>
 * </ul>
 */
public final class AdaptiveTouchModel {
    public static final int SLOTS = 40;
    public static final int MAX_CONTEXTS = 4;
    public static final int MAX_REGIMES = 2;
    public static final int BINS = 4;
    public static final int BIN_ROTATE_TAPS = 200;
    public static final int PROMOTE_INTERVAL = 25;
    public static final int MIN_ACTIVE_TAPS = 150;
    public static final int MIN_ACTIVE_SESSIONS = 2;
    public static final double MIN_RMS_OFFSET = 0.08;
    public static final int GATE_WINDOW = 32;

    public static final double MAX_OFFSET_X = 0.32;
    public static final double MAX_OFFSET_Y = 0.40;
    public static final double MIN_HORIZ_GAP = 0.75;
    public static final double MIN_VERT_GAP = 0.70;

    public static final double FULL_WEIGHT_DIST = 0.55;
    public static final double MAX_TAP_DIST = 0.85;
    public static final double QUANT_SCALE = 256.0;

    private static final int MAX_QUANT_X = 81;      // 81 / 256 = 0.31640625 <= 0.32
    private static final int MAX_QUANT_Y = 102;     // 102 / 256 = 0.3984375 <= 0.40
    private static final int MAX_HORIZ_DIFF_Q = 64; // 64 / 256 = 0.25 == 1.0 - 0.75
    private static final int MAX_VERT_DIFF_Q = 76;  // 76 / 256 = 0.296875 <= 0.30

    private static final double PRIOR_KEY = 8.0;
    private static final double PRIOR_GLOBAL = 12.0;
    private static final double GLOBAL_KEY_CAP = 12.0;
    private static final int MIN_GLOBAL_KEYS = 6;
    private static final double MIN_GLOBAL_KEY_W = 2.0;

    private static final double SIGMA_X = 0.35;
    private static final double SIGMA_Y = 0.42;
    private static final double INV_VAR_X = 1.0 / (SIGMA_X * SIGMA_X);
    private static final double INV_VAR_Y = 1.0 / (SIGMA_Y * SIGMA_Y);

    private static final int MAGIC = 0x4741544D; // "GATM"
    private static final byte FORMAT_VERSION = 1;
    private static final int HEADER_BYTES = 16;
    private static final int CONTEXT_HEADER_BYTES = 28;
    private static final int CONTEXT_BYTES = CONTEXT_HEADER_BYTES + SLOTS * 2 + SLOTS * BINS * 4;
    private static final int FOOTER_BYTES = 4;
    /** Fixed binary size in bytes (3012 bytes for 40 slots x 4 contexts x 4 rotating bins). */
    public static final int BINARY_SIZE = HEADER_BYTES + MAX_CONTEXTS * CONTEXT_BYTES + FOOTER_BYTES;

    private static final int FLAG_PROMOTED = 1;
    private static final int FLAG_ACTIVE = 2;
    private static final int FLAG_SUBSTANTIAL = 4;
    private static final int ALL_FLAGS = FLAG_PROMOTED | FLAG_ACTIVE | FLAG_SUBSTANTIAL;

    private static final class ContextState {
        long geometryKey;
        byte regime;
        boolean promoted;
        boolean active;
        boolean hasSubstantialOffset;
        int activeBin;
        int lruOrder;
        int totalTaps;
        int sessions;
        int activeBinTaps;
        int tapsSincePromotion;

        // RAM-only session guard (never persisted).
        int lastSessionId = -1;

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
            totalTaps = 0;
            sessions = 0;
            activeBinTaps = 0;
            tapsSincePromotion = 0;
            lastSessionId = -1;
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
                && totalTaps >= MIN_ACTIVE_TAPS
                && sessions >= MIN_ACTIVE_SESSIONS;
        }

        byte flags() {
            int f = 0;
            if (promoted) f |= FLAG_PROMOTED;
            if (active) f |= FLAG_ACTIVE;
            if (hasSubstantialOffset) f |= FLAG_SUBSTANTIAL;
            return (byte) f;
        }
    }

    /** RAM-only 32-tap log-likelihood gate ring buffer per geometry. */
    private static final class GateRing {
        long geometryKey;
        int lruOrder;
        int count;
        int head;
        final int[] slot = new int[GATE_WINDOW];
        final double[] dx = new double[GATE_WINDOW];
        final double[] dy = new double[GATE_WINDOW];

        void reset(long key, int order) {
            this.geometryKey = key;
            this.lruOrder = order;
            this.count = 0;
            this.head = 0;
        }

        void add(int s, double tapDx, double tapDy) {
            slot[head] = s;
            dx[head] = tapDx;
            dy[head] = tapDy;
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
                total += 0.5 * (d0 - d1);
            }
            return total;
        }
    }

    private final ContextState[] contexts = new ContextState[MAX_CONTEXTS];
    private final GateRing[] rings = new GateRing[MAX_CONTEXTS];
    private int lruClock;
    private int sessionId = 1;
    private boolean dirty;

    public AdaptiveTouchModel() {
        for (int i = 0; i < MAX_CONTEXTS; i++) {
            contexts[i] = new ContextState();
            rings[i] = new GateRing();
        }
    }

    /** Marks the start of a new typing session (e.g., on input-view start). */
    public synchronized void startSession() {
        sessionId++;
        if (sessionId == -1) sessionId = 1;
    }

    /** Clears all learned contexts and RAM gate rings. */
    public synchronized void reset() {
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

    /**
     * Distance-based tap weight: full weight ({@code 1.0}) within {@code <= 0.55} pitch,
     * linear decay to {@code 0.0} at {@code 0.85} pitch, and ignored ({@code 0.0}) beyond.
     */
    public static double tapWeight(double dx, double dy) {
        if (!Double.isFinite(dx) || !Double.isFinite(dy)) return 0.0;
        double dist = Math.hypot(dx, dy);
        if (dist <= FULL_WEIGHT_DIST) return 1.0;
        if (dist >= MAX_TAP_DIST) return 0.0;
        return (MAX_TAP_DIST - dist) / (MAX_TAP_DIST - FULL_WEIGHT_DIST);
    }

    /** Records a labeled tap for {@code letter} at keyboard coordinates {@code (tapX, tapY)}. */
    public synchronized boolean recordTap(TouchPlane plane, char letter, double tapX, double tapY) {
        if (plane == null) return false;
        int slot = plane.slotOf(letter);
        return slot >= 0 && recordTap(plane, slot, tapX, tapY, 1.0);
    }

    /** Records a labeled tap for key {@code slot} at keyboard coordinates {@code (tapX, tapY)}. */
    public synchronized boolean recordTap(TouchPlane plane, int slot, double tapX, double tapY) {
        return recordTap(plane, slot, tapX, tapY, 1.0);
    }

    /**
     * Records a labeled tap for key {@code slot} with an optional extra weight scale in {@code (0, 1]}.
     *
     * @return {@code true} if the tap fell within {@code 0.85} pitch and was accumulated
     */
    public synchronized boolean recordTap(TouchPlane plane, int slot, double tapX, double tapY, double weightScale) {
        if (plane == null || slot < 0 || slot >= SLOTS || slot >= plane.count()) return false;
        if (!Double.isFinite(tapX) || !Double.isFinite(tapY) || !Double.isFinite(weightScale) || weightScale <= 0.0) {
            return false;
        }
        double cx = plane.caps[slot].centerX();
        double cy = plane.caps[slot].centerY();
        double dx = (tapX - cx) / plane.pitchX;
        double dy = (tapY - cy) / plane.pitchY;
        double baseW = tapWeight(dx, dy);
        if (baseW <= 0.0) return false;
        double w = baseW * Math.min(1.0, weightScale);

        long geo = plane.geometryKey;
        GateRing ring = getOrCreateRing(geo);
        ring.add(slot, dx, dy);

        ContextState target = selectLearningContext(geo, ring);
        target.lruOrder = ++lruClock;

        if (target.lastSessionId != sessionId) {
            target.lastSessionId = sessionId;
            if (target.sessions < Integer.MAX_VALUE) target.sessions++;
        }

        if (target.activeBinTaps >= BIN_ROTATE_TAPS) {
            target.activeBin = (target.activeBin + 1) % BINS;
            target.activeBinTaps = 0;
            target.clearBin(target.activeBin);
        }

        int idx = slot * BINS + target.activeBin;
        target.binW[idx] += w;
        target.binW2[idx] += w * w;
        target.binWx[idx] += w * dx;
        target.binWy[idx] += w * dy;

        if (target.totalTaps < Integer.MAX_VALUE) target.totalTaps++;
        target.activeBinTaps++;
        target.tapsSincePromotion++;
        dirty = true;

        if (target.totalTaps >= MIN_ACTIVE_TAPS && target.sessions >= MIN_ACTIVE_SESSIONS) {
            if (!target.promoted || target.tapsSincePromotion >= PROMOTE_INTERVAL) {
                promote(plane, target);
            }
        }
        updateActivationFlags(geo, ring);
        return true;
    }

    /** Forces promotion and gate re-evaluation if pending taps exist for {@code plane}. */
    public synchronized void flushPromotion(TouchPlane plane) {
        if (plane == null) return;
        long geo = plane.geometryKey;
        for (int r = 0; r < MAX_REGIMES; r++) {
            ContextState ctx = findContext(geo, r);
            if (ctx != null
                    && ctx.totalTaps >= MIN_ACTIVE_TAPS
                    && ctx.sessions >= MIN_ACTIVE_SESSIONS
                    && (!ctx.promoted || ctx.tapsSincePromotion > 0)) {
                promote(plane, ctx);
                dirty = true;
            }
        }
        GateRing ring = findRing(geo);
        updateActivationFlags(geo, ring);
    }

    /** Returns {@code true} if personalized key centers are currently active for {@code plane}. */
    public synchronized boolean isActive(TouchPlane plane) {
        return plane != null && selectActiveContext(plane.geometryKey) != null;
    }

    /** Returns the active grip regime ({@code 0} or {@code 1}), or {@code -1} when using stock centers. */
    public synchronized int activeRegime(TouchPlane plane) {
        if (plane == null) return -1;
        ContextState ctx = selectActiveContext(plane.geometryKey);
        return ctx == null ? -1 : ctx.regime;
    }

    /** Returns total accumulated labeled taps for the active (or primary) context of {@code plane}. */
    public synchronized int tapCount(TouchPlane plane) {
        if (plane == null) return 0;
        ContextState ctx = selectActiveContext(plane.geometryKey);
        if (ctx == null) ctx = findContext(plane.geometryKey, 0);
        return ctx == null ? 0 : ctx.totalTaps;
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
        public final int taps;
        public final int sessions;
        public final int regime;
        public final int rmsPercent;

        public Summary(int state, int taps, int sessions, int regime, int rmsPercent) {
            this.state = state;
            this.taps = taps;
            this.sessions = sessions;
            this.regime = regime;
            this.rmsPercent = rmsPercent;
        }

        public boolean hasData() { return state != STATE_EMPTY; }
    }

    /** Returns an anonymous status summary for {@code preferredGeometryKey} (or best stored context). */
    public synchronized Summary summary(long preferredGeometryKey) {
        Summary preferred = preferredGeometryKey != 0L ? summarizeScope(preferredGeometryKey) : Summary.EMPTY;
        return preferred.hasData() ? preferred : summarizeScope(0L);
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
            if (ctx.geometryKey == 0L || ctx.totalTaps <= 0) continue;
            if (filterGeo != 0L && ctx.geometryKey != filterGeo) continue;
            if (ctx.isEligible() && ctx.active) {
                if (bestActive == null || ctx.lruOrder > bestActive.lruOrder) bestActive = ctx;
            } else if (ctx.isEligible()) {
                if (bestPaused == null || ctx.lruOrder > bestPaused.lruOrder) bestPaused = ctx;
            } else if (ctx.promoted && !ctx.hasSubstantialOffset) {
                if (bestClean == null || ctx.lruOrder > bestClean.lruOrder) bestClean = ctx;
            } else {
                if (bestCollecting == null || ctx.totalTaps > bestCollecting.totalTaps
                        || (ctx.totalTaps == bestCollecting.totalTaps && ctx.lruOrder > bestCollecting.lruOrder)) {
                    bestCollecting = ctx;
                }
            }
        }
        if (bestActive != null) {
            return new Summary(Summary.STATE_ACTIVE, bestActive.totalTaps, bestActive.sessions,
                bestActive.regime, computeRmsPercent(bestActive));
        }
        if (bestPaused != null) {
            return new Summary(Summary.STATE_PAUSED, bestPaused.totalTaps, bestPaused.sessions,
                bestPaused.regime, computeRmsPercent(bestPaused));
        }
        if (bestClean != null) {
            return new Summary(Summary.STATE_STOCK_CLEAN, bestClean.totalTaps, bestClean.sessions,
                bestClean.regime, computeRmsPercent(bestClean));
        }
        if (bestCollecting != null) {
            return new Summary(Summary.STATE_COLLECTING, bestCollecting.totalTaps, bestCollecting.sessions,
                bestCollecting.regime, 0);
        }
        return Summary.EMPTY;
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

    /** Returns session count for the active (or primary) context of {@code plane}. */
    public synchronized int sessionCount(TouchPlane plane) {
        if (plane == null) return 0;
        ContextState ctx = selectActiveContext(plane.geometryKey);
        if (ctx == null) ctx = findContext(plane.geometryKey, 0);
        return ctx == null ? 0 : ctx.sessions;
    }

    /**
     * Writes effective key centers (personalized if active, stock otherwise) into {@code outX}
     * and {@code outY} for slots {@code 0 .. plane.count() - 1}.
     */
    public synchronized void applyOffsets(TouchPlane plane, double[] outX, double[] outY) {
        if (plane == null) return;
        int n = plane.count();
        if (outX == null || outY == null || outX.length < n || outY.length < n) {
            throw new IllegalArgumentException("output arrays must have length >= plane.count()");
        }
        ContextState active = selectActiveContext(plane.geometryKey);
        if (active == null) {
            for (int i = 0; i < n; i++) {
                outX[i] = plane.caps[i].centerX();
                outY[i] = plane.caps[i].centerY();
            }
            return;
        }
        for (int i = 0; i < n; i++) {
            double ox = i < SLOTS ? (active.frozenOx[i] / QUANT_SCALE) : 0.0;
            double oy = i < SLOTS ? (active.frozenOy[i] / QUANT_SCALE) : 0.0;
            outX[i] = plane.caps[i].centerX() + ox * plane.pitchX;
            outY[i] = plane.caps[i].centerY() + oy * plane.pitchY;
        }
    }

    /**
     * Returns a map from each letter in {@code plane} to its effective center {@code [x, y]}
     * (personalized if active, stock otherwise), suitable for {@code SpatialDecoder.KeyGrid}.
     */
    public synchronized Map<Character, double[]> adjustedCenters(TouchPlane plane) {
        if (plane == null) return Collections.emptyMap();
        int n = plane.count();
        double[] xs = new double[n];
        double[] ys = new double[n];
        applyOffsets(plane, xs, ys);
        Map<Character, double[]> result = new LinkedHashMap<>(n * 2);
        for (int i = 0; i < n; i++) {
            result.put(plane.letters[i], new double[]{xs[i], ys[i]});
        }
        return Collections.unmodifiableMap(result);
    }

    /**
     * Copies current normalized offsets in pitch units into {@code outOx}/{@code outOy}
     * (zeros if inactive) and returns whether personalization is active.
     */
    public synchronized boolean currentOffsets(TouchPlane plane, double[] outOx, double[] outOy) {
        if (plane == null) return false;
        int n = plane.count();
        if (outOx == null || outOy == null || outOx.length < n || outOy.length < n) {
            throw new IllegalArgumentException("output arrays must have length >= plane.count()");
        }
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
     * Exact non-iterative barrier enforcing box bounds and inter-key minimum gaps in-place:
     * <ul>
     *   <li>{@code |ox[i]| <= 0.32} pitch, {@code |oy[i]| <= 0.40} pitch</li>
     *   <li>Same-row adjacent horizontal gap {@code >= 0.75} pitch ({@code ox[r] - ox[l] >= -0.25})</li>
     *   <li>Adjacent-row stacked vertical gap {@code >= 0.70} pitch ({@code oy[d] - oy[u] >= -0.30})</li>
     * </ul>
     *
     * <p>Uses exact O(N) Pool-Adjacent-Violators isotonic projection per row for horizontal offsets
     * and exact 2-pass top-down/bottom-up Chebyshev envelope projection over the stacked row DAG for
     * vertical offsets. Offsets that already satisfy all constraints are left bit-for-bit unchanged.
     */
    public static void separate(TouchPlane plane, double[] ox, double[] oy) {
        if (plane == null) return;
        int n = plane.count();
        if (n == 0) return;
        if (ox == null || oy == null || ox.length < n || oy.length < n) {
            throw new IllegalArgumentException("ox and oy must have length >= plane.count()");
        }
        separateHorizontal(plane, ox, MAX_OFFSET_X);
        separateVertical(plane, oy, MAX_OFFSET_Y);
    }

    private static void separateHorizontal(TouchPlane plane, double[] ox, double maxX) {
        for (int r = 0; r < plane.rowCount; r++) {
            int start = plane.rowStart(r);
            int end = plane.rowEnd(r);
            int m = end - start;
            if (m <= 0) continue;

            // Fast path: preserve already-feasible rows bit-for-bit unchanged.
            boolean feasible = true;
            for (int i = start; i < end; i++) {
                double v = ox[i];
                if (!Double.isFinite(v) || v < -maxX || v > maxX) {
                    feasible = false;
                    break;
                }
                if (i > start) {
                    double dH = maxHorizDiff(plane, i - 1, i);
                    if (v - ox[i - 1] < -dH) {
                        feasible = false;
                        break;
                    }
                }
            }
            if (feasible) continue;

            // Exact O(m) PAVA on u[k] = clamp(ox[start+k]) + sum_{j<k} dSafe[j].
            double[] y = new double[m];
            double[] s = new double[m];
            for (int k = 0; k < m; k++) {
                y[k] = clampFinite(ox[start + k], -maxX, maxX);
                if (k > 0) {
                    double dH = maxHorizDiff(plane, start + k - 1, start + k);
                    double dSafe = dH > 1e-9 ? dH - 1e-12 : 0.0;
                    s[k] = s[k - 1] + dSafe;
                }
            }
            int[] bStart = new int[m];
            int[] bEnd = new int[m];
            double[] bSum = new double[m];
            int top = 0;
            for (int k = 0; k < m; k++) {
                bStart[top] = k;
                bEnd[top] = k;
                bSum[top] = y[k] + s[k];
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
                if (a == b) {
                    ox[start + a] = y[a];
                } else {
                    double mean = bSum[bi] / (b - a + 1);
                    for (int k = a; k <= b; k++) {
                        ox[start + k] = clamp(mean - s[k], -maxX, maxX);
                    }
                }
            }
        }
    }

    private static void separateVertical(TouchPlane plane, double[] oy, double maxY) {
        int n = plane.count();
        int edgeCount = plane.stackedPairCount();

        // Fast path: preserve already-feasible vertical offsets bit-for-bit unchanged.
        boolean feasible = true;
        for (int i = 0; i < n; i++) {
            double v = oy[i];
            if (!Double.isFinite(v) || v < -maxY || v > maxY) {
                feasible = false;
                break;
            }
        }
        if (feasible) {
            for (int e = 0; e < edgeCount; e++) {
                int u = plane.stackedUpper(e);
                int d = plane.stackedLower(e);
                double dV = maxVertDiff(plane, u, d);
                if (oy[d] - oy[u] < -dV) {
                    feasible = false;
                    break;
                }
            }
        }
        if (feasible) return;

        // Non-iterative 2-sweep envelope over the row-ordered stacked DAG.
        double[] y = new double[n];
        double[] hi = new double[n];
        double[] lo = new double[n];
        for (int i = 0; i < n; i++) {
            double c = clampFinite(oy[i], -maxY, maxY);
            y[i] = c;
            hi[i] = c;
            lo[i] = c;
        }
        // Top-down pass (0->1, 1->2, ...): minimal feasible upper envelope hi >= y.
        for (int e = 0; e < edgeCount; e++) {
            int u = plane.stackedUpper(e);
            int d = plane.stackedLower(e);
            double dV = maxVertDiff(plane, u, d);
            double dSafe = dV > 1e-9 ? dV - 1e-12 : 0.0;
            double minD = hi[u] - dSafe;
            if (hi[d] < minD) hi[d] = minD;
        }
        // Bottom-up pass (..., 1->2, 0->1): maximal feasible lower envelope lo <= y.
        for (int e = edgeCount - 1; e >= 0; e--) {
            int u = plane.stackedUpper(e);
            int d = plane.stackedLower(e);
            double dV = maxVertDiff(plane, u, d);
            double dSafe = dV > 1e-9 ? dV - 1e-12 : 0.0;
            double maxU = lo[d] + dSafe;
            if (lo[u] > maxU) lo[u] = maxU;
        }
        // Convex midpoint of two feasible vectors is strictly feasible and Chebyshev-optimal.
        for (int i = 0; i < n; i++) {
            oy[i] = (lo[i] == hi[i]) ? y[i] : clamp(0.5 * (lo[i] + hi[i]), -maxY, maxY);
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

    /** Encodes the full model state as a fixed-size ({@link #BINARY_SIZE}-byte) binary blob. */
    public synchronized byte[] encode() {
        byte[] out = new byte[BINARY_SIZE];
        ByteBuffer buf = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(MAGIC);
        buf.put(FORMAT_VERSION);
        buf.put((byte) SLOTS);
        buf.put((byte) MAX_CONTEXTS);
        buf.put((byte) BINS);
        buf.putInt(lruClock);
        buf.putInt(0);

        for (int c = 0; c < MAX_CONTEXTS; c++) {
            ContextState ctx = contexts[c];
            buf.putLong(ctx.geometryKey);
            buf.put(ctx.regime);
            buf.put(ctx.flags());
            buf.put((byte) ctx.activeBin);
            buf.put((byte) 0);
            buf.putInt(ctx.lruOrder);
            buf.putInt(ctx.totalTaps);
            buf.putInt(ctx.sessions);
            buf.putShort((short) clampInt(ctx.activeBinTaps, 0, 65535));
            buf.putShort((short) clampInt(ctx.tapsSincePromotion, 0, 65535));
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

    /**
     * Decodes a persisted binary blob.
     *
     * @return decoded model, or {@code null} if {@code data} is null, wrong size, wrong version,
     *         corrupt (CRC-32 mismatch), or out of bounds
     */
    public static AdaptiveTouchModel decode(byte[] data) {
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

        AdaptiveTouchModel model = new AdaptiveTouchModel();
        model.lruClock = buf.getInt();
        buf.getInt(); // reserved

        for (int c = 0; c < MAX_CONTEXTS; c++) {
            ContextState ctx = model.contexts[c];
            ctx.geometryKey = buf.getLong();
            ctx.regime = buf.get();
            int flags = buf.get() & 0xFF;
            int activeBin = buf.get() & 0xFF;
            buf.get(); // pad
            ctx.lruOrder = buf.getInt();
            ctx.totalTaps = buf.getInt();
            ctx.sessions = buf.getInt();
            ctx.activeBinTaps = buf.getShort() & 0xFFFF;
            ctx.tapsSincePromotion = buf.getShort() & 0xFFFF;

            if ((flags & ~ALL_FLAGS) != 0) return null;
            if (activeBin >= BINS) return null;
            if (ctx.totalTaps < 0 || ctx.sessions < 0) return null;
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

    /** Convenience wrapper returning an empty model if {@code data} is missing or corrupt. */
    public static AdaptiveTouchModel decodeOrEmpty(byte[] data) {
        AdaptiveTouchModel decoded = decode(data);
        return decoded != null ? decoded : new AdaptiveTouchModel();
    }

    // ---- Internal shrinkage, quantized promotion, and grip-regime selection ----

    private void promote(TouchPlane plane, ContextState ctx) {
        int n = Math.min(plane.count(), SLOTS);
        double[] slotW = new double[n];
        double[] slotW2 = new double[n];
        double[] slotWx = new double[n];
        double[] slotWy = new double[n];

        int keysForGlobal = 0;
        double globalWeight = 0.0;
        double globalWx = 0.0;
        double globalWy = 0.0;
        double totalW = 0.0;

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
            if (w >= MIN_GLOBAL_KEY_W) {
                keysForGlobal++;
                double cap = Math.min(w, GLOBAL_KEY_CAP);
                globalWeight += cap;
                globalWx += cap * (wx / w);
                globalWy += cap * (wy / w);
            }
        }

        double gx = 0.0;
        double gy = 0.0;
        if (keysForGlobal >= MIN_GLOBAL_KEYS && globalWeight > 0.0) {
            double gShrink = globalWeight / (globalWeight + PRIOR_GLOBAL);
            gx = gShrink * (globalWx / globalWeight);
            gy = gShrink * (globalWy / globalWeight);
        }

        double[] rawOx = new double[n];
        double[] rawOy = new double[n];
        for (int s = 0; s < n; s++) {
            if (slotW[s] > 0.0 && slotW2[s] > 0.0) {
                double nEff = (slotW[s] * slotW[s]) / slotW2[s];
                double alpha = nEff / (nEff + PRIOR_KEY);
                double meanX = slotWx[s] / slotW[s];
                double meanY = slotWy[s] / slotW[s];
                rawOx[s] = gx + alpha * (meanX - gx);
                rawOy[s] = gy + alpha * (meanY - gy);
            } else {
                rawOx[s] = gx;
                rawOy[s] = gy;
            }
        }

        // Exact barrier-preserving quantization into 1/256 pitch signed bytes.
        Arrays.fill(ctx.frozenOx, (byte) 0);
        Arrays.fill(ctx.frozenOy, (byte) 0);
        quantizeHorizontal(plane, rawOx, ctx.frozenOx, n);
        quantizeVertical(plane, rawOy, ctx.frozenOy, n);

        // Compute tap-weighted RMS magnitude of the promoted frozen offsets.
        double rmsNum = 0.0;
        double rmsDen = 0.0;
        if (totalW > 0.0) {
            for (int s = 0; s < n; s++) {
                if (slotW[s] <= 0.0) continue;
                double ox = ctx.frozenOx[s] / QUANT_SCALE;
                double oy = ctx.frozenOy[s] / QUANT_SCALE;
                rmsNum += slotW[s] * (ox * ox + oy * oy);
                rmsDen += slotW[s];
            }
        } else if (n > 0) {
            for (int s = 0; s < n; s++) {
                double ox = ctx.frozenOx[s] / QUANT_SCALE;
                double oy = ctx.frozenOy[s] / QUANT_SCALE;
                rmsNum += ox * ox + oy * oy;
            }
            rmsDen = n;
        }
        double rms = rmsDen > 0.0 ? Math.sqrt(rmsNum / rmsDen) : 0.0;
        ctx.hasSubstantialOffset = rms >= MIN_RMS_OFFSET;
        ctx.promoted = true;
        ctx.tapsSincePromotion = 0;
    }

    /**
     * Runs horizontal PAVA directly in 1/256-pitch integer quantum space and rounds each
     * pooled block monotonically so quantized bytes strictly satisfy all horizontal barriers.
     */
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

    /**
     * Runs the 2-sweep vertical envelope in 1/256-pitch quantum space and rounds in
     * row-shifted coordinates so quantized bytes strictly satisfy all stacked vertical barriers.
     */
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

    private ContextState selectLearningContext(long geo, GateRing ring) {
        ContextState r0 = findContext(geo, 0);
        if (r0 == null) {
            return allocateContext(geo, (byte) 0);
        }
        if (!r0.isEligible()) {
            return r0;
        }
        if (ring == null || ring.count < GATE_WINDOW) {
            ContextState r1 = findContext(geo, 1);
            if (r1 != null && r1.isEligible() && r1.active && !r0.active) {
                return r1;
            }
            return r0;
        }
        double ll0 = ring.deltaLogLikelihood(r0);
        ContextState r1 = findContext(geo, 1);
        double ll1 = (r1 != null && r1.isEligible()) ? ring.deltaLogLikelihood(r1) : Double.NEGATIVE_INFINITY;
        if (ll0 > 0.0 && ll0 >= ll1) {
            return r0;
        }
        if (r1 != null && r1.isEligible() && ll1 > 0.0) {
            return r1;
        }
        // Regime 0 failed the 32-tap log-likelihood gate against stock centers: learn 2nd grip regime.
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
            boolean pick0 = e0 && ll0 > 0.0 && (!e1 || ll0 >= ll1);
            boolean pick1 = !pick0 && e1 && ll1 > 0.0;
            if (r0 != null) r0.active = pick0;
            if (r1 != null) r1.active = pick1;
        } else {
            // Before 32 new taps arrive in this process, keep only previously-active eligible context.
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
            if (e0 && ll0 > 0.0 && (!e1 || ll0 >= ll1)) return r0;
            if (e1 && ll1 > 0.0) return r1;
            return null;
        }
        // Cold-start persistence continuity: honor persisted active flag until 32 taps arrive.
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
        // Evict LRU context, avoiding eviction of the same geometry's sibling regime.
        int victim = -1;
        for (int i = 0; i < MAX_CONTEXTS; i++) {
            if (contexts[i].geometryKey == geo) continue;
            if (victim < 0 || contexts[i].lruOrder < contexts[victim].lruOrder) {
                victim = i;
            }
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

    // ---- Compact 8-bit encodings for fixed-size binary persistence ----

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
            if (exp < 15) {
                exp++;
                mant = 0;
            } else {
                mant = 15;
            }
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
        double clamped = clamp(mean, -MAX_TAP_DIST, MAX_TAP_DIST);
        int q = (int) Math.round(clamped * (127.0 / MAX_TAP_DIST));
        return (byte) clampInt(q, -127, 127);
    }

    private static double decodeMean8(byte code) {
        int q = clampInt(code, -127, 127);
        return q * (MAX_TAP_DIST / 127.0);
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
