package com.dot.gigaime;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.text.TextUtils;

/** Clipboard access for the IME's main-thread UI. */
final class ClipboardOffer {
    private final ClipboardManager clipboard;
    private final Runnable onChanged;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Listener listener;

    ClipboardOffer(Context context, Runnable onChanged) {
        clipboard = context.getSystemService(ClipboardManager.class);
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

    CharSequence text() {
        if (clipboard == null) return null;
        try {
            // Avoid fetching ineligible clip data, and recheck in case the clip changed.
            if (!allowsPlainText(clipboard.getPrimaryClipDescription())) return null;
            ClipData clip = clipboard.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0 || !allowsPlainText(clip.getDescription())) return null;
            CharSequence value = clip.getItemAt(0).getText();
            return TextUtils.isEmpty(value) ? null : value.toString();
        } catch (SecurityException unavailable) {
            return null;
        }
    }

    private static boolean allowsPlainText(ClipDescription description) {
        if (description == null || !description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN)) return false;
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
