package com.dot.gigaime;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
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

    private static final class Copy {
        final String text;
        final long timestamp;

        Copy(String text, long timestamp) {
            this.text = text;
            this.timestamp = timestamp;
        }
    }

    // Also called when a field opens, in case the IME process was not running at copy time.
    boolean capture() {
        Copy clip = read();
        if (clip == null) return false;
        store.capture(clip.text, clip.timestamp);
        return clip.timestamp != pastedTimestamp;
    }

    boolean paste(Predicate<String> insert) {
        Copy clip = read();
        if (clip == null || clip.timestamp == pastedTimestamp || !insert.test(clip.text)) return false;
        markPasted(clip.timestamp);
        return true;
    }

    void pastedFromHistory(Collection<String> items) {
        Copy clip = read();
        if (clip != null && items.contains(clip.text)) markPasted(clip.timestamp);
    }

    private void markPasted(long timestamp) {
        pastedTimestamp = timestamp;
        state.edit().putLong("pasted_timestamp", pastedTimestamp).apply();
    }

    private Copy read() {
        if (!available() || clipboard == null) return null;
        try {
            if (!allowsText(clipboard.getPrimaryClipDescription())) return null;
            ClipData clip = clipboard.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0 || !allowsText(clip.getDescription())) return null;
            String text = clipText(clip);
            return text == null ? null : new Copy(text, clip.getDescription().getTimestamp());
        } catch (SecurityException unavailable) {
            return null;
        }
    }

    private static String clipText(ClipData clip) {
        ClipData.Item item = clip.getItemAt(0);
        CharSequence text = item.getText();
        if (!TextUtils.isEmpty(text) && hasTextType(clip.getDescription())) return text.toString();

        // Read the address itself. coerceToText could open a content provider or serialize an Intent.
        Uri uri = item.getUri();
        if (uri == null) {
            if (TextUtils.isEmpty(text)) return null;
            uri = Uri.parse(text.toString().trim());
        }
        String scheme = uri.getScheme();
        if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) return null;
        if (TextUtils.isEmpty(uri.getHost())) return null;
        String address = uri.toString();
        // A URI list can also contain file or content entries. Never paste the whole list as one URL.
        if (address.indexOf('\n') >= 0 || address.indexOf('\r') >= 0) return null;
        return address;
    }

    private static boolean hasTextType(ClipDescription description) {
        return description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN)
            || description.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML);
    }

    private boolean allowsText(ClipDescription description) {
        if (description == null || description.getTimestamp() <= Math.max(since, blockedThrough)
                || (!hasTextType(description) && !description.hasMimeType(ClipDescription.MIMETYPE_TEXT_URILIST)))
            return false;
        PersistableBundle extras = description.getExtras();
        // This constant inlines the same key used with SDKs older than 33.
        return extras == null || !extras.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE);
    }
}
