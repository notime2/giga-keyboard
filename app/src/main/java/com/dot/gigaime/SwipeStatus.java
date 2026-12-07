package com.dot.gigaime;

import android.content.Context;

/** Ephemeral diagnostic. Never retain field contents, words, app names or coordinates. */
final class SwipeStatus {
    static boolean debug;
    static void trace(String msg) { if(debug) android.util.Log.i("GigaSwipe",msg); }
    private static volatile SettingsText last = new SettingsText(R.string.settings_swipe_idle);
    private SwipeStatus() {}
    static String get(Context context) { return last.resolve(context); }
    static void set(Context context, int resource, Object... args) {
        SettingsText message = new SettingsText(resource, args);
        last = message;
        if (debug) trace(message.resolve(context));
    }
}
