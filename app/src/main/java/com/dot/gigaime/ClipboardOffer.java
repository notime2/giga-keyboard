package com.dot.gigaime;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.text.TextUtils;
import java.util.function.Predicate;

/** Clipboard access for the IME's main-thread UI. */
final class ClipboardOffer {
    private final ClipboardManager clipboard;
    private static final String PASTED_TIMESTAMP = "pasted_timestamp";
    private final SharedPreferences state;
    private long pastedTimestamp;
    private final Runnable onChanged;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Listener listener;

    ClipboardOffer(Context context, Runnable onChanged) {
        clipboard = context.getSystemService(ClipboardManager.class);
        state = context.getSharedPreferences("clipboard_offer", Context.MODE_PRIVATE);
        pastedTimestamp = state.getLong(PASTED_TIMESTAMP, -1L);
        this.onChanged = onChanged;
    }

    void setListening(boolean enabled) {
        if (clipboard == null || enabled == (listener != null)) return;
        if (enabled) {
            Listener attached = new Listener();
            clipboard.addPrimaryClipChangedListener(attached);
            listener = attached;
        } else {
            Listener detached = listener;
            listener = null;
            clipboard.removePrimaryClipChangedListener(detached);
            main.removeCallbacks(detached);
        }
    }

    boolean hasText() {
        return offeredClip() != null;
    }

    boolean paste(Predicate<String> insert) {
        ClipData clip = offeredClip();
        if (clip == null || !insert.test(clip.getItemAt(0).getText().toString())) return false;
        pastedTimestamp = clip.getDescription().getTimestamp();
        state.edit().putLong(PASTED_TIMESTAMP, pastedTimestamp).apply();
        return true;
    }

    private ClipData offeredClip() {
        if (clipboard == null) return null;
        try {
            // Avoid fetching ineligible clip data, and recheck in case the clip changed.
            if (!allowsText(clipboard.getPrimaryClipDescription())) return null;
            ClipData clip = clipboard.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0 || !allowsText(clip.getDescription())) return null;
            return TextUtils.isEmpty(clip.getItemAt(0).getText()) ? null : clip;
        } catch (SecurityException unavailable) {
            return null;
        }
    }

    private boolean allowsText(ClipDescription description) {
        // HTML clips can carry a plain-text fallback without advertising text/plain.
        if (description == null || description.getTimestamp() == pastedTimestamp
                || (!description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN)
                && !description.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML))) return false;
        PersistableBundle extras = description.getExtras();
        // This constant inlines the same key used with SDKs older than 33.
        return extras == null || !extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE);
    }

    private final class Listener implements ClipboardManager.OnPrimaryClipChangedListener, Runnable {
        @Override public void onPrimaryClipChanged() { main.post(this); }

        @Override public void run() {
            if (listener == this) onChanged.run();
        }
    }
}
