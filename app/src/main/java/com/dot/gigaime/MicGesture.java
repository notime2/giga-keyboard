package com.dot.gigaime;

/** Tap = hands-free dictation, hold = push-to-talk. Pure logic, unit-tested on the JVM. */
final class MicGesture {
    enum State { IDLE, RECORDING, DECODING }
    enum Act { NONE, START, STOP, DISCARD }
    static final long HOLD_MS = 350;
    private long startAt = -1;
    private boolean stopOnUp;
    Act down(long timeMs, State state) {
        startAt = -1; stopOnUp = false;
        if (state == State.IDLE) { startAt = timeMs; return Act.START; }
        if (state == State.RECORDING) stopOnUp = true;
        return Act.NONE;
    }
    Act up(long timeMs) {
        if (startAt >= 0) {
            long held = timeMs - startAt; startAt = -1;
            return held >= HOLD_MS ? Act.STOP : Act.NONE;
        }
        if (stopOnUp) { stopOnUp = false; return Act.STOP; }
        return Act.NONE;
    }
    Act cancel() {
        // A cancelled second tap doesn't own the hands-free recording.
        boolean startedHere = startAt >= 0;
        startAt = -1;
        stopOnUp = false;
        return startedHere ? Act.DISCARD : Act.NONE;
    }
}
