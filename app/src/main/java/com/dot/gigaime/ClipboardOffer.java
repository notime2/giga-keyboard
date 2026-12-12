package com.dot.gigaime;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.PersistableBundle;
import android.text.TextUtils;
import java.util.Collection;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Only the enabled IME observes the system clipboard. Private editors suspend observation. */
final class ClipboardOffer {
    private final ClipboardManager clipboard;
    private final ClipboardStore store;
    private final SharedPreferences state;
    private final Consumer<Boolean> onChanged;
    private long since, pastedTimestamp, blockedThrough;
    private boolean restricted;
    private ClipboardManager.OnPrimaryClipChangedListener listener;

    ClipboardOffer(Context context, ClipboardStore store, Consumer<Boolean> onChanged) {
        this.store = store;
        this.onChanged = onChanged;
        clipboard = context.getSystemService(ClipboardManager.class);
        state = context.getSharedPreferences("clipboard_offer", Context.MODE_PRIVATE);
        pastedTimestamp = state.getLong("pasted_timestamp", -1L);
        blockedThrough = state.getLong("blocked_through", 0);
        restricted = state.getBoolean("private_editor", false);
    }

    boolean available() { return since > 0 && !restricted; }

    void configure(long enabledSince, boolean privateEditor) {
        if (since == enabledSince && restricted == privateEditor) return;
        since = enabledSince;
        if (restricted != privateEditor) {
            // Do not import a copy made while observation was suspended, even after an IME restart.
            if (restricted) blockedThrough = System.currentTimeMillis();
            restricted = privateEditor;
            if (since != 0 || state.getBoolean("private_editor", false)) {
                state.edit().putBoolean("private_editor", restricted)
                    .putLong("blocked_through", blockedThrough).apply();
            }
        }
        if (clipboard == null) return;
        if (available() && listener == null) {
            listener = () -> {
                if (available()) onChanged.accept(capture());
            };
            clipboard.addPrimaryClipChangedListener(listener);
        } else if (!available() && listener != null) {
            clipboard.removePrimaryClipChangedListener(listener);
            listener = null;
        }
    }

    void stop() {
        since = 0;
        if (clipboard != null && listener != null) clipboard.removePrimaryClipChangedListener(listener);
        listener = null;
    }

    private static String text(ClipData clip) { return clip.getItemAt(0).getText().toString(); }

    // Also called when a field opens, in case the IME process was not running at copy time.
    boolean capture() {
        ClipData clip = read();
        if (clip == null) return false;
        long time = clip.getDescription().getTimestamp();
        store.capture(text(clip), time);
        return time != pastedTimestamp;
    }

    boolean paste(Predicate<String> insert) {
        ClipData clip = read();
        if (clip == null || clip.getDescription().getTimestamp() == pastedTimestamp
                || !insert.test(text(clip))) return false;
        markPasted(clip);
        return true;
    }

    void pastedFromHistory(Collection<String> items) {
        ClipData clip = read();
        if (clip != null && items.contains(text(clip))) markPasted(clip);
    }

    private void markPasted(ClipData clip) {
        pastedTimestamp = clip.getDescription().getTimestamp();
        state.edit().putLong("pasted_timestamp", pastedTimestamp).apply();
    }

    private ClipData read() {
        if (!available() || clipboard == null) return null;
        try {
            if (!allowsText(clipboard.getPrimaryClipDescription())) return null;
            ClipData clip = clipboard.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0 || !allowsText(clip.getDescription())) return null;
            return TextUtils.isEmpty(clip.getItemAt(0).getText()) ? null : clip;
        } catch (SecurityException unavailable) {
            return null;
        }
    }

    private boolean allowsText(ClipDescription description) {
        if (description == null || description.getTimestamp() <= Math.max(since, blockedThrough)
                || (!description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN)
                && !description.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML))) return false;
        PersistableBundle extras = description.getExtras();
        // This constant inlines the same key used with SDKs older than 33.
        return extras == null || !extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE);
    }
}
