package com.dot.gigaime;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.CRC32;

/**
 * Personal input layer for the Russian gesture encoder. A frozen nonlinear basis maps a
 * position and its phase within the stroke to a small hidden vector. Two learned rows
 * predict horizontal and vertical displacement. Only aggregate normal equations survive.
 * Access is serialized by the owning AdaptiveSwipeModel.
 */
final class RussianSwipeAdapter {
    static final int MIN_PATHS = 10;
    private static final int H = 16, LIMIT = 4;
    private static final int MAGIC = 0x47534131; // GSA1
    private static final int RECORD = 8 + 4 * (4 + H * (H + 1) / 2 + 2 * H);
    static final int MAX_BYTES = 12 + LIMIT * RECORD;
    private static final double[] PRIOR = {2, 6, 6, 18, 24, 20, 3, 15, 12, 4, 20, 14, 9, 9, 9, 9};
    private final Head[] heads = new Head[LIMIT];

    private static double clip(double x, double limit) {
        return Math.max(-limit, Math.min(limit, x));
    }

    private static void hidden(double[] h, double x, double y, double t) {
        // Position within the board, horizontal reach, stage of the swipe,
        // curved middle, then separate directions of approach and departure.
        double u = clip(x * .2, 1.15), v = clip(y, 1.15);
        h[0] = 1;
        h[1] = u;
        h[2] = v;
        h[3] = u * v;
        h[4] = Math.tanh(5 * u) - u;
        h[5] = Math.abs(u) - .5;
        h[6] = t;
        h[7] = t * u;
        h[8] = t * v;
        h[9] = Math.exp(-2.8 * t * t) - .30;
        h[10] = Math.tanh(3 * t) - t;
        h[11] = h[9] * u;
        Arrays.fill(h, 12, H, 0);
    }

    private static double dot(double[] a, double[] b) {
        double sum = 0;
        for (int i = 0; i < H; i++) sum += a[i] * b[i];
        return sum;
    }

    private static final class Layout {
        final double middleX, middleY, unitX, unitY;
        Layout(TouchPlane plane, double scale) {
            double left = Double.POSITIVE_INFINITY, right = Double.NEGATIVE_INFINITY;
            double top = Double.POSITIVE_INFINITY, bottom = Double.NEGATIVE_INFINITY;
            for (TouchPlane.Rect cap : plane.caps) {
                left = Math.min(left, cap.centerX()); right = Math.max(right, cap.centerX());
                top = Math.min(top, cap.centerY()); bottom = Math.max(bottom, cap.centerY());
            }
            unitX = scale * plane.pitchX;
            unitY = scale * plane.pitchY;
            middleX = (left + right) * .5 * scale;
            middleY = (top + bottom) * .5 * scale;
        }
    }

    /** At most one bounded input, held with the existing pending confirmation. */
    static final class Sample {
        final float[] x, y;
        final int[] slots;
        private Sample(int n, int[] slots) {
            x = new float[n]; y = new float[n];
            this.slots = slots;
        }

        static Sample capture(TouchPlane plane, double scale, List<SwipeDecoder.Point> raw, String lower) {
            if (plane.slotOf('й') < 0 || raw.size() < 5 || raw.size() > 1024 || !Double.isFinite(scale)) return null;
            int[] slots = letters(plane, lower);
            if (slots == null) return null;
            Layout layout = new Layout(plane, scale);
            int n = Math.min(64, raw.size());
            Sample sample = new Sample(n, slots);
            for (int i = 0; i < n; ++i) {
                SwipeDecoder.Point p = raw.get((i * (raw.size() - 1) + (n - 1) / 2) / (n - 1));
                sample.x[i] = (float) ((p.x - layout.middleX) / layout.unitX);
                sample.y[i] = (float) ((p.y - layout.middleY) / layout.unitY);
                if (!(Math.abs(sample.x[i]) < 9 && Math.abs(sample.y[i]) < 5)) return null;
            }
            return sample;
        }

        static int[] letters(TouchPlane plane, String word) {
            if (word.length() > WordLexicon.MAX) return null;
            int[] out = new int[word.length()];
            int n = 0;
            for (int i = 0; i < word.length(); i++) {
                char c = word.charAt(i);
                if (c == '-') continue;
                int s = plane.slotOf(c == 'ё' ? 'е' : c);
                if (s < 0) return null;
                if (n == 0 || out[n - 1] != s) out[n++] = s;
            }
            return n < 2 || n > 18 ? null : Arrays.copyOf(out, n);
        }

        void direction(double[] h, boolean start) {
            double dx = 0, dy = 0, length = 0;
            int origin = start ? 0 : x.length - 1;
            for (int step = 1; step <= x.length / 2 && length < 1.; step++) {
                int point = start ? step : origin - step;
                dx = x[point] - x[origin];
                dy = y[point] - y[origin];
                length = Math.hypot(dx, dy);
            }
            int offset = start ? 12 : 14;
            h[offset] = dx / Math.max(.4, length);
            h[offset + 1] = dy / Math.max(.4, length);
        }

        // Match letters in order. A turn is far more informative than briefly
        // passing a centre on the way to a different key.
        int[] align(double[] cx, double[] cy) {
            int m = cx.length, n = x.length;
            int[] at = new int[m];
            at[m - 1] = n - 1;
            if (m == 2) return at;
            int[] back = new int[m * n];
            double[] prev = new double[n], cur = new double[n], turns = new double[n];
            for (int j = 1; j < n - 1; j++) {
                int a = j - 1, b = j + 1;
                while (a > 0 && Math.hypot(x[a]-x[j], y[a]-y[j]) < .48) a--;
                while (b < n - 1 && Math.hypot(x[b]-x[j], y[b]-y[j]) < .48) b++;
                double dx = x[a]-x[j], dy = y[a]-y[j], ex = x[b]-x[j], ey = y[b]-y[j];
                turns[j] = 1 + (dx*ex + dy*ey) / Math.max(.001, Math.hypot(dx,dy)*Math.hypot(ex,ey));
            }
            for (int i = 1; i < m - 1; i++) {
                double best = Double.POSITIVE_INFINITY;
                int arg = 0;
                for (int j = 1; j < n - 1; j++) {
                    if (prev[j] < best) { best = prev[j]; arg = j; }
                    double dx = x[j]-cx[i], dy = y[j]-cy[i];
                    double phase = (double) j / (n - 1) - (double) i / (m - 1);
                    cur[j] = best + Math.min(2., dx*dx + 1.4*dy*dy) + .32*phase*phase - .10*turns[j];
                    back[i*n+j] = arg;
                }
                double[] tmp = prev; prev = cur; cur = tmp;
            }
            int j = 1;
            for (int a = 2; a < n - 1; a++) if (prev[a] < prev[j]) j = a;
            for (int i = m - 2; i > 0; --i) { at[i] = j; j = back[i*n+j]; }
            return at;
        }
    }

    private static final class Head {
        final long geometry;
        final double[][] gram = new double[H][H];
        final double[] targetX = new double[H], targetY = new double[H];
        final double[] wx = new double[H], wy = new double[H];
        int paths;
        double gain, energy, mismatch;

        Head(long geometry) { this.geometry = geometry; }

        boolean active() {
            return paths >= MIN_PATHS && gain > .002 && energy > .0035;
        }

        void decay(double rate) {
            for (int i = 0; i < H; i++) {
                targetX[i] *= rate; targetY[i] *= rate;
                for (int j = 0; j <= i; j++) gram[i][j] *= rate;
            }
        }

        boolean learn(TouchPlane kb, Sample sample, int[] labels, boolean explicit) {
            if (labels == null) return false;
            Layout layout = new Layout(kb, 1);
            int m = labels.length;
            double[] x = new double[m], y = new double[m];
            for (int i = 0; i < m; i++) {
                TouchPlane.Rect cap = kb.caps[labels[i]];
                x[i] = (cap.centerX() - layout.middleX) / layout.unitX;
                y[i] = (cap.centerY() - layout.middleY) / layout.unitY;
            }
            int[] at = sample.align(x, y);
            double[] h = new double[H];
            double improvement = 0, rms = 0, mass = 0;
            for (int i = 0; i < m; ++i) {
                int j = at[i];
                double dx = sample.x[j] - x[i], dy = sample.y[j] - y[i];
                boolean edge = i == 0 || i == m - 1;
                double amount = Math.hypot(dx, dy);
                if (amount > (edge ? 1.1 : .86)) continue;
                if (edge) {
                    // The population model already expects some inward reach
                    // and overshoot. Learn only the residual relative to it.
                    int other = i == 0 ? 1 : m - 2;
                    double a = x[other] - x[i], b = y[other] - y[i];
                    double len = Math.max(.01, Math.hypot(a, b));
                    double u = x[i] * .2;
                    dx -= .9 * (i == 0 ? -.013 - .259*u - .192*a/len : .034 - .305*u - .39*a/len);
                    dy -= .9 * (i == 0 ? -.013 - .16*b/len : -.018 - .32*b/len);
                }
                double weight = (i == 0 ? 1 : edge ? .58 : .68) * (explicit ? 1.5 : 1);
                if (amount > .58) weight *= .58 / amount;
                if (!edge) {
                    if (j == at[i - 1] || j == at[i + 1]) continue;
                    double a = x[i-1]-x[i], b = y[i-1]-y[i], c = x[i+1]-x[i], d = y[i+1]-y[i];
                    double turn = 1 + (a*c + b*d) / Math.max(.01, Math.hypot(a,b) * Math.hypot(c,d));
                    weight *= Math.min(1, .12 + .72 * turn);
                    double a0 = Math.max(.01, Math.hypot(a, b)), a1 = Math.max(.01, Math.hypot(c, d));
                    dx -= .07 * (a / a0 + c / a1);
                    dy -= .06 * (b / a0 + d / a1);
                }
                if (mass == 0) decay(.984);
                double t = 2. * j / (sample.x.length - 1) - 1;
                hidden(h, x[i], y[i], t);
                if (edge) sample.direction(h, i == 0);
                double px = dot(h, wx), py = dot(h, wy);
                double size = px * px + py * py;
                improvement += weight * (2*(px*dx + py*dy) - size);
                rms += weight * size;
                mass += weight;
                for (int p = 0; p < H; ++p) {
                    double w = weight * h[p];
                    targetX[p] += w * dx; targetY[p] += w * dy;
                    for (int q = 0; q <= p; ++q) gram[p][q] += w * h[q];
                }
            }
            if (mass == 0) return false;
            // Each example is graded against the old parameters before updating
            // them. Persistent evidence of a new grip accelerates forgetting.
            double delta = improvement / mass;
            gain += .09 * (delta - gain);
            energy += .09 * (rms / mass - energy);
            mismatch = .85 * mismatch - delta;
            if (paths > 20 && mismatch > .16) {
                decay(.10); gain = 0; mismatch = 0;
            }
            paths = Math.min(1_000_000, paths + 1);
            return fit();
        }

        private boolean fit() {
            // Cholesky solve for the two output rows. No individual trajectory,
            // word or per-example gradient is needed for a future update.
            double[][] l = new double[H][H];
            for (int i = 0; i < H; i++) for (int j = 0; j <= i; j++) {
                double v = gram[i][j] + (i == j ? PRIOR[i] : 0);
                for (int k = 0; k < j; k++) v -= l[i][k] * l[j][k];
                if (j == i && !(v > 0)) return false;
                l[i][j] = i == j ? Math.sqrt(v) : v / l[j][j];
            }
            solve(l, targetX, wx);
            solve(l, targetY, wy);
            return true;
        }

        private static void solve(double[][] l, double[] target, double[] out) {
            for (int i = 0; i < H; ++i) {
                double v = target[i];
                for (int j = 0; j < i; ++j) v -= l[i][j] * out[j];
                out[i] = v / l[i][i];
            }
            for (int i = H - 1; i >= 0; --i) {
                double v = out[i];
                for (int j = i + 1; j < H; ++j) v -= l[j][i] * out[j];
                out[i] = v / l[i][i];
            }
        }
    }

    private Head get(long key) {
        for (Head head : heads) if (head != null && head.geometry == key) return head;
        return null;
    }

    void reset() { Arrays.fill(heads, null); }

    int count(long key) {
        Head head = get(key);
        return head == null ? 0 : head.paths;
    }

    boolean active(long key) {
        Head head = get(key);
        return head != null && head.active();
    }

    AdaptiveSwipeModel.Summary summary(long key) {
        Head h = key == 0 ? heads[0] : get(key);
        if (h == null) return null;
        int state = h.paths < MIN_PATHS ? AdaptiveSwipeModel.Summary.STATE_COLLECTING
            : h.active() ? AdaptiveSwipeModel.Summary.STATE_ACTIVE : AdaptiveSwipeModel.Summary.STATE_STOCK_CLEAN;
        return new AdaptiveSwipeModel.Summary(state, h.paths, 0, -1,
            (int) Math.round(100 * Math.sqrt(h.energy)), true);
    }

    boolean observe(TouchPlane kb, Sample sample, String picked) {
        if (sample == null) return false;
        int[] labels = picked == null ? sample.slots : Sample.letters(kb, picked);
        Head head = get(kb.geometryKey);
        if (head == null) head = new Head(kb.geometryKey);
        if (!head.learn(kb, sample, labels, picked != null)) return false;
        int slot = 0;
        while (slot < LIMIT - 1 && heads[slot] != null && heads[slot] != head) slot++;
        System.arraycopy(heads, 0, heads, 1, slot);
        heads[0] = head;
        return true;
    }

    List<SwipeDecoder.Point> adjust(TouchPlane kb, double scale, List<SwipeDecoder.Point> raw) {
        Head head = get(kb.geometryKey);
        if (head == null || head.paths < MIN_PATHS) return null;
        if (!head.active() || raw.size() < 5) return raw;
        Layout layout = new Layout(kb, scale);
        double[] h = new double[H];
        int n = raw.size();
        List<SwipeDecoder.Point> result = new ArrayList<>(n);
        double[] ends = new double[4];
        int[] corner = new int[2];
        for (int end = 0; end < 2; ++end) {
            SwipeDecoder.Point from = raw.get(end == 0 ? 0 : n - 1);
            double dx = 0, dy = 0, length = 0;
            int k = 0;
            while (k < n / 2 && length < 1.) {
                ++k;
                SwipeDecoder.Point near = raw.get(end == 0 ? k : n - 1 - k);
                dx = (near.x - from.x) / layout.unitX;
                dy = (near.y - from.y) / layout.unitY;
                length = Math.hypot(dx, dy);
            }
            ends[2*end] = dx / Math.max(.4, length);
            ends[2*end+1] = dy / Math.max(.4, length);
            corner[end] = Math.max(1, k);
        }
        for (int i = 0; i < n; i++) {
            SwipeDecoder.Point p = raw.get(i);
            double u = (p.x-layout.middleX)/layout.unitX, v = (p.y-layout.middleY)/layout.unitY;
            double t = 2. * i / (n - 1) - 1;
            hidden(h, u, v, t);
            int end = i < n / 2 ? 0 : 1;
            double distance = (end == 0 ? i : n - 1 - i) / (double) corner[end];
            double gate = Math.exp(-.33 * distance * distance);
            h[12+2*end] = ends[2*end] * gate;
            h[13+2*end] = ends[2*end+1] * gate;
            // Two bounded inverse steps, preserving the original point times.
            double x = u - clip(dot(h, head.wx), .42), y = v - clip(dot(h, head.wy), .42);
            hidden(h, x, y, t);
            h[12+2*end] = ends[2*end] * gate;
            h[13+2*end] = ends[2*end+1] * gate;
            result.add(new SwipeDecoder.Point((float) (p.x - clip(dot(h, head.wx), .42) * layout.unitX),
                (float) (p.y - clip(dot(h, head.wy), .42) * layout.unitY), p.elapsedMs));
        }
        return result;
    }

    byte[] append(byte[] legacy) {
        int n = 0;
        for (Head head : heads) if (head != null) n++;
        if (n == 0) return legacy;
        ByteBuffer b = ByteBuffer.allocate(legacy.length + 12 + RECORD * n);
        b.put(legacy).putInt(MAGIC).putInt(n);
        for (Head head : heads) if (head != null) {
            b.putLong(head.geometry).putInt(head.paths);
            b.putFloat((float) head.gain).putFloat((float) head.energy).putFloat((float) head.mismatch);
            for (int j = 0; j < H; j++) {
                b.putFloat((float) head.targetX[j]).putFloat((float) head.targetY[j]);
                for (int k = 0; k <= j; k++) b.putFloat((float) head.gram[j][k]);
            }
        }
        CRC32 crc = new CRC32();
        crc.update(b.array(), legacy.length, b.position() - legacy.length);
        b.putInt((int) crc.getValue());
        return b.array();
    }

    void restore(byte[] data, int offset) {
        if (data.length < offset + 12) return;
        ByteBuffer b = ByteBuffer.wrap(data);
        b.position(offset);
        if (b.getInt() != MAGIC) return;
        int n = b.getInt();
        if (n < 1 || n > LIMIT || data.length != offset + 12 + RECORD * n) return;
        CRC32 crc = new CRC32();
        crc.update(data, offset, data.length - offset - 4);
        if ((int) crc.getValue() != b.getInt(data.length - 4)) return;
        Head[] next = new Head[LIMIT];
        for (int i = 0; i < n; ++i) {
            Head head = new Head(b.getLong());
            if (head.geometry == 0) return;
            for (int j = 0; j < i; j++) if (next[j].geometry == head.geometry) return;
            head.paths = b.getInt();
            if (head.paths < 1 || head.paths > 1_000_000) return;
            head.gain = b.getFloat(); head.energy = b.getFloat(); head.mismatch = b.getFloat();
            if (!(Math.abs(head.gain) < 20 && head.energy >= 0 && head.energy < 20 && Math.abs(head.mismatch) < 100)) return;
            for (int j = 0; j < H; ++j) {
                head.targetX[j] = b.getFloat(); head.targetY[j] = b.getFloat();
                if (!(Math.abs(head.targetX[j]) < 10000 && Math.abs(head.targetY[j]) < 10000)) return;
                for (int k = 0; k <= j; k++) {
                    head.gram[j][k] = b.getFloat();
                    if (!(Math.abs(head.gram[j][k]) < 10000)) return;
                }
            }
            if (!head.fit()) return;
            next[i] = head;
        }
        System.arraycopy(next, 0, heads, 0, LIMIT);
    }
}
