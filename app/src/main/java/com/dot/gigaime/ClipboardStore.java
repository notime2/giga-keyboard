package com.dot.gigaime;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;

/** Settings and the IME share main-thread state. Disk writes use independent snapshots. */
final class ClipboardStore {
    private static ClipboardStore instance;
    static ClipboardStore get(Context context) {
        if (instance == null) instance = new ClipboardStore(context.getApplicationContext());
        return instance;
    }

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<Runnable> listeners = new ArrayList<>();
    private final ArrayList<Runnable> pending = new ArrayList<>();
    private final Runnable expiry = this::refresh;
    private SharedPreferences prefs; // IO thread only
    private ClipboardHistory data = new ClipboardHistory();
    private boolean ready;

    private ClipboardStore(Context app) {
        long since = SwipePrefs.clipboardSince(app);
        int hours = SwipePrefs.clipboardHours(app);
        io.execute(() -> {
            prefs = app.getSharedPreferences("clipboard_history", Context.MODE_PRIVATE);
            ClipboardHistory loaded = read();
            main.post(() -> {
                data = loaded;
                ready = true;
                int count = data.copies.size();
                if (since == 0) data.clearRecent();
                else data.copies.values().removeIf(t -> t <= since);
                data.retain(hours, System.currentTimeMillis());
                if (data.copies.size() != count) save();
                for (Runnable action : pending) action.run();
                pending.clear();
                notifyChanged();
            });
        });
    }

    ClipboardHistory history() { return data; }
    void addListener(Runnable listener) { listeners.add(listener); }
    void removeListener(Runnable listener) { listeners.remove(listener); }

    void refresh() {
        if (data.expire(System.currentTimeMillis())) changed();
        else scheduleExpiry();
    }

    void capture(String text, long timestamp) {
        if (!ready) { pending.add(() -> capture(text, timestamp)); return; }
        if (data.copy(text, timestamp)) {
            data.expire(System.currentTimeMillis());
            changed();
        }
    }

    void retain(int hours) {
        if (!ready) { pending.add(() -> retain(hours)); return; }
        data.retain(hours, System.currentTimeMillis());
        changed();
    }

    void clearRecent() {
        if (!ready) { pending.add(this::clearRecent); return; }
        data.clearRecent();
        changed();
    }

    void clearPinned() {
        if (!ready) { pending.add(this::clearPinned); return; }
        data.pinned.clear();
        changed();
    }

    void togglePin(String text) { data.togglePin(text); changed(); }
    void remove(String text) { data.remove(text); changed(); }

    private void changed() {
        save();
        notifyChanged();
    }

    private void scheduleExpiry() {
        main.removeCallbacks(expiry);
        long deadline = data.nextExpiry();
        if (deadline != Long.MAX_VALUE) main.postDelayed(expiry, Math.max(0, deadline - System.currentTimeMillis()));
    }

    private void notifyChanged() {
        scheduleExpiry();
        for (Runnable listener : new ArrayList<>(listeners)) listener.run();
    }

    private ClipboardHistory read() {
        ClipboardHistory h = new ClipboardHistory();
        h.hours = ClipboardHistory.validHours(prefs.getInt("hours", ClipboardHistory.DEFAULT_HOURS));
        try {
            JSONArray pins = new JSONArray(prefs.getString("pinned", "[]"));
            for (int i = 0; i < pins.length(); i++) h.pinned.add(pins.getString(i));
        } catch (JSONException invalid) { h.pinned.clear(); }
        try {
            JSONArray items = new JSONArray(prefs.getString("recent", "[]"));
            for (int i = 0; i < items.length(); i++) {
                JSONArray pair = items.getJSONArray(i);
                h.copy(pair.getString(0), pair.getLong(1));
            }
        } catch (JSONException invalid) { h.clearRecent(); }
        h.lastCopy = Math.max(h.lastCopy, prefs.getLong("last_copy", 0));
        return h;
    }

    private void save() {
        ClipboardHistory snapshot = new ClipboardHistory(data);
        io.execute(() -> {
            JSONArray recent = new JSONArray();
            for (Map.Entry<String, Long> entry : snapshot.copies.entrySet()) {
                recent.put(new JSONArray().put(entry.getKey()).put(entry.getValue()));
            }
            prefs.edit().putString("recent", recent.toString())
                .putString("pinned", new JSONArray(snapshot.pinned).toString())
                .putInt("hours", snapshot.hours).putLong("last_copy", snapshot.lastCopy).commit();
        });
    }
}
