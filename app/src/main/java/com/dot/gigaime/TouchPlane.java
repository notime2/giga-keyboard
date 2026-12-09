package com.dot.gigaime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Immutable pure-Java representation of a keyboard's letter-key geometry.
 *
 * <p>Keys are stored in deterministic row-major, left-to-right order so slot indices remain
 * stable across runs for the same {@link #geometryKey}. Contains zero {@code android.*}
 * dependencies so the adaptive-touch core compiles and tests on host JVM.
 */
public final class TouchPlane {
    /** Lightweight pure-Java rectangle in keyboard-local coordinates. */
    public static final class Rect {
        public final double left;
        public final double top;
        public final double right;
        public final double bottom;

        public Rect(double left, double top, double right, double bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        public double width() { return right - left; }
        public double height() { return bottom - top; }
        public double centerX() { return 0.5 * (left + right); }
        public double centerY() { return 0.5 * (top + bottom); }
        public boolean isEmpty() { return right <= left || bottom <= top; }

        public boolean contains(double x, double y) {
            return x >= left && x <= right && y >= top && y <= bottom;
        }
    }

    private static final long FNV_OFFSET_BASIS = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;
    private static final double STACKED_MAX_DX_PITCH = 0.85;
    private static final double NEIGHBOR_MAX_DIST_PITCH = 1.48;
    private static final int LOOKUP_TABLE_SIZE = 1106; // covers ASCII and Cyrillic including 'ё' (U+0451)

    public final long geometryKey;
    public final char[] letters;
    public final Rect[] caps;
    public final Rect[] cells;
    public final int[] rows;
    public final int rowCount;
    public final double pitchX;
    public final double pitchY;

    private final int[] rowStarts;
    private final int[] rowEnds;
    private final int[] horizLeft;
    private final int[] horizRight;
    private final int[] vertUpper;
    private final int[] vertLower;
    private final int[] charToSlot;

    /**
     * Constructs a TouchPlane from explicit keycaps and touch cells.
     *
     * @param signature opaque layout/size/orientation signature (included in {@link #geometryKey})
     * @param letters   letter assigned to each key (normalized to lowercase)
     * @param caps      visual keycap rectangles
     * @param cells     hit-cell rectangles (or {@code null} to derive automatically from {@code caps})
     * @param rows      row index for each key (arbitrary ascending integers; normalized to 0..rowCount-1)
     */
    public TouchPlane(String signature, char[] letters, Rect[] caps, Rect[] cells, int[] rows) {
        if (letters == null || caps == null || rows == null) {
            throw new IllegalArgumentException("letters, caps, and rows must be non-null");
        }
        int n = letters.length;
        if (caps.length != n || rows.length != n || (cells != null && cells.length != n)) {
            throw new IllegalArgumentException("array lengths must match");
        }

        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            if (caps[i] == null) {
                throw new IllegalArgumentException("null cap at index " + i);
            }
            if (cells != null && cells[i] == null) {
                throw new IllegalArgumentException("null cell at index " + i);
            }
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> {
            int cmp = Integer.compare(rows[a], rows[b]);
            if (cmp != 0) return cmp;
            cmp = Double.compare(caps[a].centerX(), caps[b].centerX());
            if (cmp != 0) return cmp;
            return Character.compare(Character.toLowerCase(letters[a]), Character.toLowerCase(letters[b]));
        });

        this.letters = new char[n];
        this.caps = new Rect[n];
        this.rows = new int[n];
        Rect[] sortedCells = cells != null ? new Rect[n] : null;

        int rCount = 0;
        int prevRawRow = 0;
        for (int i = 0; i < n; i++) {
            int src = order[i];
            this.letters[i] = Character.toLowerCase(letters[src]);
            this.caps[i] = caps[src];
            if (sortedCells != null) sortedCells[i] = cells[src];
            int rawRow = rows[src];
            if (i == 0) {
                rCount = 1;
                prevRawRow = rawRow;
            } else if (rawRow != prevRawRow) {
                rCount++;
                prevRawRow = rawRow;
            }
            this.rows[i] = rCount - 1;
        }
        this.rowCount = rCount;

        this.rowStarts = new int[rCount];
        this.rowEnds = new int[rCount];
        for (int r = 0, pos = 0; r < rCount; r++) {
            rowStarts[r] = pos;
            while (pos < n && this.rows[pos] == r) pos++;
            rowEnds[r] = pos;
        }

        this.pitchX = computePitchX(this.caps, this.rowStarts, this.rowEnds, rCount);
        this.pitchY = computePitchY(this.caps, this.rowStarts, this.rowEnds, rCount, this.pitchX);
        this.cells = sortedCells != null
            ? sortedCells
            : deriveCells(this.caps, this.rowStarts, this.rowEnds, rCount, this.pitchX, this.pitchY);

        int hCount = 0;
        for (int r = 0; r < rCount; r++) {
            int len = rowEnds[r] - rowStarts[r];
            if (len > 1) hCount += len - 1;
        }
        this.horizLeft = new int[hCount];
        this.horizRight = new int[hCount];
        int hPos = 0;
        for (int r = 0; r < rCount; r++) {
            for (int i = rowStarts[r]; i + 1 < rowEnds[r]; i++) {
                this.horizLeft[hPos] = i;
                this.horizRight[hPos] = i + 1;
                hPos++;
            }
        }

        // Stacked neighbor pairs stored in ascending row order (0->1, 1->2, ...).
        List<Integer> vU = new ArrayList<>();
        List<Integer> vD = new ArrayList<>();
        double maxStackedDx = STACKED_MAX_DX_PITCH * this.pitchX;
        for (int r = 0; r + 1 < rCount; r++) {
            for (int u = rowStarts[r]; u < rowEnds[r]; u++) {
                double ux = this.caps[u].centerX();
                for (int d = rowStarts[r + 1]; d < rowEnds[r + 1]; d++) {
                    if (Math.abs(ux - this.caps[d].centerX()) <= maxStackedDx) {
                        vU.add(u);
                        vD.add(d);
                    }
                }
            }
        }
        int vCount = vU.size();
        this.vertUpper = new int[vCount];
        this.vertLower = new int[vCount];
        for (int i = 0; i < vCount; i++) {
            this.vertUpper[i] = vU.get(i);
            this.vertLower[i] = vD.get(i);
        }

        this.charToSlot = new int[LOOKUP_TABLE_SIZE];
        Arrays.fill(this.charToSlot, -1);
        for (int i = 0; i < n; i++) {
            char ch = this.letters[i];
            if (ch < LOOKUP_TABLE_SIZE && this.charToSlot[ch] < 0) {
                this.charToSlot[ch] = i;
            }
        }

        this.geometryKey = computeGeometryKey(signature, this.letters, this.rows);
    }

    /** Builds a TouchPlane from keycap bounds, deriving contiguous hit cells automatically. */
    public static TouchPlane fromCaps(String signature, char[] letters, Rect[] caps, int[] rows) {
        return new TouchPlane(signature, letters, caps, null, rows);
    }

    /**
     * Convenience builder from row strings (e.g., RU 12-11-9 or EN 10-9-7) and keycap map.
     * Characters missing from {@code capByChar} are skipped.
     */
    public static TouchPlane fromRows(String signature, String[] rowStrings, Map<Character, Rect> capByChar) {
        if (rowStrings == null || capByChar == null) {
            throw new IllegalArgumentException("rowStrings and capByChar must be non-null");
        }
        int total = 0;
        for (String row : rowStrings) {
            if (row == null) continue;
            for (int i = 0; i < row.length(); i++) {
                char raw = row.charAt(i);
                char lc = Character.toLowerCase(raw);
                Rect cap = capByChar.get(lc);
                if (cap == null && lc != raw) cap = capByChar.get(raw);
                if (cap != null) total++;
            }
        }
        char[] letters = new char[total];
        Rect[] caps = new Rect[total];
        int[] rows = new int[total];
        int idx = 0;
        for (int r = 0; r < rowStrings.length; r++) {
            String row = rowStrings[r];
            if (row == null) continue;
            for (int i = 0; i < row.length(); i++) {
                char raw = row.charAt(i);
                char lc = Character.toLowerCase(raw);
                Rect cap = capByChar.get(lc);
                if (cap == null && lc != raw) cap = capByChar.get(raw);
                if (cap != null) {
                    letters[idx] = lc;
                    caps[idx] = cap;
                    rows[idx] = r;
                    idx++;
                }
            }
        }
        return new TouchPlane(signature, letters, caps, null, rows);
    }

    public int count() { return letters.length; }

    public int rowStart(int row) { return rowStarts[row]; }
    public int rowEnd(int row) { return rowEnds[row]; }

    public int horizPairCount() { return horizLeft.length; }
    public int horizLeft(int pairIndex) { return horizLeft[pairIndex]; }
    public int horizRight(int pairIndex) { return horizRight[pairIndex]; }

    public int stackedPairCount() { return vertUpper.length; }
    public int stackedUpper(int pairIndex) { return vertUpper[pairIndex]; }
    public int stackedLower(int pairIndex) { return vertLower[pairIndex]; }

    /**
     * Returns the slot index for {@code ch} (case-insensitive), or {@code -1} if absent.
     * On Russian layouts without a dedicated {@code ё} key, {@code ё} maps to {@code е}.
     */
    public int slotOf(char ch) {
        char lc = Character.toLowerCase(ch);
        int slot = exactSlotOf(lc);
        if (slot >= 0) return slot;
        if (lc == '\u0451') {
            return exactSlotOf('\u0435');
        }
        return -1;
    }

    /** Returns the slot index for the exact lowercase character (without {@code ё -> е} fallback). */
    public int exactSlotOf(char ch) {
        char lc = Character.toLowerCase(ch);
        if (lc < LOOKUP_TABLE_SIZE) return charToSlot[lc];
        for (int i = 0; i < letters.length; i++) {
            if (letters[i] == lc) return i;
        }
        return -1;
    }

    /**
     * Returns whether two distinct slots are physical neighbor keys on the keyboard
     * (adjacent on the same row, or stacked/diagonally adjacent on neighboring rows).
     */
    public boolean areNeighbors(int slotA, int slotB) {
        int n = letters.length;
        if (slotA < 0 || slotA >= n || slotB < 0 || slotB >= n || slotA == slotB) return false;
        int rowDiff = Math.abs(rows[slotA] - rows[slotB]);
        if (rowDiff > 1) return false;
        if (rowDiff == 0 && Math.abs(slotA - slotB) == 1) return true;
        double dx = (caps[slotA].centerX() - caps[slotB].centerX()) / pitchX;
        double dy = (caps[slotA].centerY() - caps[slotB].centerY()) / pitchY;
        return Math.hypot(dx, dy) <= NEIGHBOR_MAX_DIST_PITCH;
    }

    /** Returns the slot whose cell contains {@code (x, y)}, or nearest keycap center within pitch. */
    public int nearestSlot(double x, double y) {
        for (int i = 0; i < cells.length; i++) {
            if (cells[i].contains(x, y)) return i;
        }
        int best = -1;
        double bestDist2 = Double.POSITIVE_INFINITY;
        for (int i = 0; i < caps.length; i++) {
            double dx = (x - caps[i].centerX()) / pitchX;
            double dy = (y - caps[i].centerY()) / pitchY;
            double d2 = dx * dx + dy * dy;
            if (d2 < bestDist2) {
                bestDist2 = d2;
                best = i;
            }
        }
        return bestDist2 <= 1.0 ? best : -1;
    }

    /**
     * Computes FNV-1a 64-bit geometry key from signature, ordered letters, and row indices.
     * Guaranteed non-zero so {@code 0L} uniquely marks an empty model context slot.
     */
    public static long computeGeometryKey(String signature, char[] letters, int[] rows) {
        long h = FNV_OFFSET_BASIS;
        if (signature != null) {
            for (int i = 0; i < signature.length(); i++) {
                h = fnvChar(h, signature.charAt(i));
            }
        }
        h = fnvByte(h, 0xFF);
        int n = letters.length;
        for (int i = 0; i < n; i++) {
            h = fnvChar(h, letters[i]);
            h = fnvByte(h, rows[i] & 0xFF);
        }
        return h == 0L ? 1L : h;
    }

    private static long fnvByte(long hash, int b) {
        hash ^= (b & 0xFFL);
        return hash * FNV_PRIME;
    }

    private static long fnvChar(long hash, char c) {
        hash = fnvByte(hash, c & 0xFF);
        return fnvByte(hash, (c >>> 8) & 0xFF);
    }

    /**
     * Computes horizontal pitch as the minimum positive per-row median center spacing.
     * On mixed-width rows (RU 12-11-9, EN 10-9-7), this equals the densest letter row's
     * key pitch (1u), ensuring every adjacent pair has stock spacing >= 1.0 * pitchX.
     */
    private static double computePitchX(Rect[] caps, int[] rowStarts, int[] rowEnds, int rowCount) {
        double minRowMedian = Double.POSITIVE_INFINITY;
        for (int r = 0; r < rowCount; r++) {
            int start = rowStarts[r];
            int end = rowEnds[r];
            int count = end - start;
            if (count < 2) continue;
            double[] diffs = new double[count - 1];
            int valid = 0;
            for (int i = start; i + 1 < end; i++) {
                double dx = caps[i + 1].centerX() - caps[i].centerX();
                if (dx > 0.0 && Double.isFinite(dx)) {
                    diffs[valid++] = dx;
                }
            }
            if (valid > 0) {
                double med = median(diffs, valid);
                if (med < minRowMedian) minRowMedian = med;
            }
        }
        if (Double.isFinite(minRowMedian) && minRowMedian > 0.0) {
            return minRowMedian;
        }
        double[] widths = new double[caps.length];
        int valid = 0;
        for (Rect cap : caps) {
            double w = cap.width();
            if (w > 0.0 && Double.isFinite(w)) widths[valid++] = w;
        }
        return valid > 0 ? median(widths, valid) : 1.0;
    }

    /** Computes vertical pitch as the minimum positive adjacent-row center-Y distance. */
    private static double computePitchY(Rect[] caps, int[] rowStarts, int[] rowEnds, int rowCount, double fallbackX) {
        if (rowCount >= 2) {
            double[] rowCenters = new double[rowCount];
            for (int r = 0; r < rowCount; r++) {
                int len = rowEnds[r] - rowStarts[r];
                double[] ys = new double[len];
                for (int i = 0; i < len; i++) {
                    ys[i] = caps[rowStarts[r] + i].centerY();
                }
                rowCenters[r] = median(ys, len);
            }
            double minDy = Double.POSITIVE_INFINITY;
            for (int r = 0; r + 1 < rowCount; r++) {
                double dy = rowCenters[r + 1] - rowCenters[r];
                if (dy > 0.0 && Double.isFinite(dy) && dy < minDy) {
                    minDy = dy;
                }
            }
            if (Double.isFinite(minDy) && minDy > 0.0) {
                return minDy;
            }
        }
        double[] heights = new double[caps.length];
        int valid = 0;
        for (Rect cap : caps) {
            double h = cap.height();
            if (h > 0.0 && Double.isFinite(h)) heights[valid++] = h;
        }
        return valid > 0 ? median(heights, valid) : fallbackX;
    }

    private static Rect[] deriveCells(Rect[] caps, int[] rowStarts, int[] rowEnds, int rowCount,
                                      double pitchX, double pitchY) {
        int n = caps.length;
        Rect[] result = new Rect[n];
        if (n == 0) return result;

        double[] rowTop = new double[rowCount];
        double[] rowBottom = new double[rowCount];
        for (int r = 0; r < rowCount; r++) {
            double minT = Double.POSITIVE_INFINITY;
            double maxB = Double.NEGATIVE_INFINITY;
            for (int i = rowStarts[r]; i < rowEnds[r]; i++) {
                if (caps[i].top < minT) minT = caps[i].top;
                if (caps[i].bottom > maxB) maxB = caps[i].bottom;
            }
            rowTop[r] = minT;
            rowBottom[r] = maxB;
        }

        for (int r = 0; r < rowCount; r++) {
            int start = rowStarts[r];
            int end = rowEnds[r];
            double cellTop = r > 0
                ? 0.5 * (rowBottom[r - 1] + rowTop[r])
                : rowTop[r] - Math.max(0.0, 0.5 * (pitchY - (rowBottom[r] - rowTop[r])));
            double cellBottom = r + 1 < rowCount
                ? 0.5 * (rowBottom[r] + rowTop[r + 1])
                : rowBottom[r] + Math.max(0.0, 0.5 * (pitchY - (rowBottom[r] - rowTop[r])));
            for (int i = start; i < end; i++) {
                double padX = Math.max(0.0, 0.5 * (pitchX - caps[i].width()));
                double cellLeft = i > start
                    ? 0.5 * (caps[i - 1].right + caps[i].left)
                    : caps[i].left - padX;
                double cellRight = i + 1 < end
                    ? 0.5 * (caps[i].right + caps[i + 1].left)
                    : caps[i].right + padX;
                result[i] = new Rect(cellLeft, cellTop, cellRight, cellBottom);
            }
        }
        return result;
    }

    private static double median(double[] values, int len) {
        Arrays.sort(values, 0, len);
        int mid = len >>> 1;
        return (len & 1) == 1 ? values[mid] : 0.5 * (values[mid - 1] + values[mid]);
    }
}
