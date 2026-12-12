package com.dot.gigaime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

/** Oldest copy first internally. A pin has an independent lifetime. */
final class ClipboardHistory {
    static final int LIMIT = 20, DEFAULT_HOURS = 2;
    static final int[] PERIODS = {1, 2, 6, 24, 0};
    final LinkedHashMap<String, Long> copies = new LinkedHashMap<>();
    final ArrayList<String> pinned = new ArrayList<>();
    int hours = DEFAULT_HOURS;
    long lastCopy;

    ClipboardHistory() {}

    ClipboardHistory(ClipboardHistory source) {
        copies.putAll(source.copies);
        pinned.addAll(source.pinned);
        hours = source.hours;
        lastCopy = source.lastCopy;
    }

    static int validHours(int value) {
        for (int period : PERIODS) if (period == value) return period;
        return DEFAULT_HOURS;
    }

    boolean copy(String text, long time) {
        // Keep the high-water mark across deletion/expiry, even when Android still holds that clip.
        if (time <= lastCopy || text.isEmpty()) return false;
        lastCopy = time;
        copies.remove(text);
        copies.put(text, time);
        if (copies.size() > LIMIT) copies.remove(copies.keySet().iterator().next());
        return true;
    }

    List<String> recent() {
        ArrayList<String> result = new ArrayList<>(copies.keySet());
        Collections.reverse(result);
        return result;
    }

    boolean contains(String text) { return copies.containsKey(text) || pinned.contains(text); }

    void togglePin(String text) {
        if (!pinned.remove(text) && copies.containsKey(text)) pinned.add(0, text);
    }

    void remove(String text) {
        copies.remove(text);
        pinned.remove(text);
    }

    void clearRecent() { copies.clear(); }

    long nextExpiry() {
        return hours == 0 || copies.isEmpty() ? Long.MAX_VALUE
            : copies.values().iterator().next() + hours * 3_600_000L;
    }

    boolean expire(long now) {
        if (hours == 0) return false;
        long cutoff = now - hours * 3_600_000L;
        return copies.values().removeIf(t -> t <= cutoff);
    }

    void retain(int period, long now) {
        expire(now);
        hours = validHours(period);
        expire(now);
    }
}
