package com.dot.gigaime;

/** One timeline per keyboard. Releasing early keeps the remaining upward velocity. */
final class KeyLiftMotion {
    private static final int RISE_MS = 80, RETURN_MS = 60;
    private long down, up;
    private boolean animate;

    void press(long now, boolean animate) {
        this.animate = animate;
        down = now;
        up = -1;
    }

    void release(long now) { up = now; }

    private float returning(long now) {
        return up < 0 || now <= up ? 0f : Math.min(1f, (now - up) / (float) RETURN_MS);
    }

    // The label is already above the fingertip on the first frame. Ease into
    // the raised position, then accelerate back without moving the key itself.
    float offsetDp(long now) {
        if (!animate) return 0f;
        float remaining = Math.max(0f, 1f - (now - down) / (float) RISE_MS);
        float t = returning(now);
        return 7f * remaining * remaining * remaining + 6f * t * t;
    }

    float opacity(long now) {
        float t = returning(now);
        if (!animate) return t < 1f ? 1f : 0f;
        return 1f - t * t * (3f - 2f * t);
    }

    boolean needsFrame(long now) {
        return up < 0 ? animate && now - down < RISE_MS : now - up < RETURN_MS;
    }
}
