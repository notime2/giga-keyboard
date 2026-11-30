package com.dot.gigaime;

final class ShiftLatch {
    private static final long DOUBLE_TAP_MS = 360;
    private long lastTap = -1;
    private boolean locked;
    private Boolean oneShot;

    void tap(long time, boolean upperNow) {
        if (lastTap >= 0 && time >= lastTap && time - lastTap <= DOUBLE_TAP_MS) {
            locked = !locked;
            oneShot = null;
            lastTap = -1;
        } else {
            lastTap = time;
            if (!locked) oneShot = !upperNow;
        }
    }
    boolean locked() { return locked; }
    boolean upper(boolean autoCaps) { return locked || (oneShot != null ? oneShot : autoCaps); }
    void typed() { lastTap = -1; oneShot = null; }
    void breakTapSequence() { lastTap = -1; }
}
