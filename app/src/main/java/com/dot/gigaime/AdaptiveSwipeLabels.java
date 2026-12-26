package com.dot.gigaime;

import java.util.List;
import java.util.Locale;

/**
 * RAM-only delayed confirmation labeler for {@link AdaptiveSwipeModel} (pure Java, zero
 * {@code android.*} imports).
 *
 * <p>Buffers at most 1 pending swipe in RAM for at most {@link #MAX_AGE_MS} (30 seconds).
 * Cleared immediately on backspace, cursor move, field change, geometry change, undo/retroactive
 * mutation, or protected (password/incognito/no-suggestions) field.
 *
 * <p>Learns ONLY from:
 * <ol>
 *   <li>An untouched committed swipe ({@code length >= 3} letters, trace length {@code >= 1.2} pitch)
 *       confirmed once the next word starts without deletion;</li>
 *   <li>An explicit alternative chip tap from the top strip ({@code length >= 3} letters), using
 *       the original movement paired with the chosen word.</li>
 * </ol>
 */
public final class AdaptiveSwipeLabels {
    public static final long MAX_AGE_MS = 30_000L;
    public static final int MIN_WORD_LENGTH = 3;
    public static final double MIN_TRACE_PITCHES = 1.2;

    private static final class PendingSwipe {
        final long geometryKey;
        final double coordScale;
        final double startX, startY;
        final double endX, endY;
        final char firstLetter, lastLetter;
        final long committedAtMs;
        final RussianSwipeAdapter.Sample sample;

        PendingSwipe(long geometryKey, double coordScale,
                     double startX, double startY, double endX, double endY,
                     char firstLetter, char lastLetter, long committedAtMs, RussianSwipeAdapter.Sample sample) {
            this.geometryKey = geometryKey;
            this.coordScale = coordScale;
            this.startX = startX;
            this.startY = startY;
            this.endX = endX;
            this.endY = endY;
            this.firstLetter = firstLetter;
            this.lastLetter = lastLetter;
            this.committedAtMs = committedAtMs;
            this.sample = sample;
        }

        boolean expired(long nowMs) {
            return nowMs < committedAtMs || (nowMs - committedAtMs) > MAX_AGE_MS;
        }
    }

    private final AdaptiveSwipeModel model;
    private PendingSwipe pending;
    private long lastGeometryKey;
    private boolean protectedField;

    public AdaptiveSwipeLabels(AdaptiveSwipeModel model) {
        if (model == null) throw new IllegalArgumentException("model must be non-null");
        this.model = model;
    }

    public void clear() {
        pending = null;
    }

    public boolean isProtectedField() { return protectedField; }

    public void setProtectedField(boolean protectedField) {
        this.protectedField = protectedField;
        if (protectedField) clear();
    }

    public void onFieldChange(boolean protectedField) {
        this.protectedField = protectedField;
        clear();
    }

    public void onCursorMove() {
        clear();
    }

    public void onBackspace() {
        clear();
    }

    public void onRetroactiveMutation() {
        clear();
    }

    public void onGeometryChange(long geometryKey) {
        if (geometryKey != lastGeometryKey) {
            lastGeometryKey = geometryKey;
            clear();
        }
    }

    public boolean hasPending() { return pending != null; }

    /**
     * Confirms any unexpired pending swipe when the user begins typing a new word (via taps or
     * non-destructive continuation).
     */
    public boolean confirmPending(TouchPlane plane, long nowMs) {
        if (protectedField || plane == null) {
            clear();
            return false;
        }
        PendingSwipe p = pending;
        pending = null;
        if (p == null || p.expired(nowMs) || p.geometryKey != plane.geometryKey) return false;
        boolean learned = model.observePath(plane, p.sample, null);
        return model.recordSwipeAnchors(plane, p.coordScale,
            p.firstLetter, p.startX, p.startY,
            p.lastLetter, p.endX, p.endY) || learned;
    }

    /**
     * Records a newly committed swipe word in the delayed confirmation slot, first confirming
     * the previous untouched swipe (if any and not mutated).
     */
    public boolean onSwipeCommitted(TouchPlane plane, double coordScale,
                                    List<SwipeDecoder.Point> rawTrace,
                                    String committedWord, long nowMs) {
        if (protectedField || plane == null || !(coordScale > 0.0)) {
            clear();
            return false;
        }
        if (lastGeometryKey != plane.geometryKey) {
            lastGeometryKey = plane.geometryKey;
            clear();
        }
        boolean confirmedPrev = confirmPending(plane, nowMs);

        if (rawTrace == null || rawTrace.size() < 2 || committedWord == null) return confirmedPrev;
        String low = committedWord.toLowerCase(Locale.ROOT);
        if (low.length() < MIN_WORD_LENGTH) return confirmedPrev;
        char first = boundary(low.charAt(0));
        char last = boundary(low.charAt(low.length() - 1));
        if (plane.slotOf(first) < 0 || plane.slotOf(last) < 0) return confirmedPrev;

        double traceLenPx = traceLength(rawTrace) / coordScale;
        if (traceLenPx < MIN_TRACE_PITCHES * plane.pitchX) return confirmedPrev;

        SwipeDecoder.Point p0 = rawTrace.get(0);
        SwipeDecoder.Point p1 = rawTrace.get(rawTrace.size() - 1);
        pending = new PendingSwipe(plane.geometryKey, coordScale,
            p0.x, p0.y, p1.x, p1.y, first, last, nowMs,
            RussianSwipeAdapter.Sample.capture(plane, coordScale, rawTrace, low));
        return confirmedPrev;
    }

    /** A deliberate replacement binds the movement to the user's choice. */
    public boolean onAlternativePicked(TouchPlane plane, String pickedWord, long nowMs) {
        if (protectedField || plane == null || pickedWord == null) {
            if (protectedField) clear();
            return false;
        }
        PendingSwipe p = pending;
        pending = null;
        if (p == null || p.expired(nowMs) || p.geometryKey != plane.geometryKey) return false;
        String low = pickedWord.toLowerCase(Locale.ROOT);
        if (low.length() < MIN_WORD_LENGTH) return false;
        char first = boundary(low.charAt(0));
        char last = boundary(low.charAt(low.length() - 1));
        if (plane.slotOf(first) < 0 || plane.slotOf(last) < 0) return false;
        boolean learned = model.observePath(plane, p.sample, low);
        return model.recordSwipeAnchors(plane, p.coordScale,
            first, p.startX, p.startY,
            last, p.endX, p.endY) || learned;
    }

    private static char boundary(char c) { return c == 'ё' ? 'е' : c; }

    private static double traceLength(List<SwipeDecoder.Point> trace) {
        double dist = 0.0;
        for (int i = 1, sz = trace.size(); i < sz; i++) {
            SwipeDecoder.Point a = trace.get(i - 1);
            SwipeDecoder.Point b = trace.get(i);
            dist += Math.hypot(b.x - a.x, b.y - a.y);
        }
        return dist;
    }
}
