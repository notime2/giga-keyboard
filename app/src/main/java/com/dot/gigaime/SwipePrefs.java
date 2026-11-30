package com.dot.gigaime;

import android.content.Context;
import android.content.SharedPreferences;

final class SwipePrefs {
    private static final String STORE = "keyboard_options";
    private static final String SWIPE = "glide_typing";
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences(STORE,0); }
    static boolean enabled(Context c) { return prefs(c).getBoolean(SWIPE,true); }
    static void enabled(Context c, boolean value) { prefs(c).edit().putBoolean(SWIPE,value).apply(); }
}
