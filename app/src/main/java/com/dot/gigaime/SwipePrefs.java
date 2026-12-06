package com.dot.gigaime;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;

final class SwipePrefs {
    private static final String STORE = "keyboard_options";
    private static final String SWIPE = "glide_typing";
    static final String NEXT_WORD_SUGGESTIONS = "next_word_suggestions";
    private static final String DELETE_WORDS = "delete_words";
    private static final String NUMBER_ROW = "number_row";
    private static final String LETTER_SYMBOLS = "letter_symbols";
    private static final String PROMINENT_LETTER_SYMBOLS = "prominent_letter_symbols";
    private static final String LEGACY_KEYBOARD_HEIGHT = "keyboard_height";
    private static final String KEYBOARD_HEIGHT_DP = "keyboard_height_dp";
    static final String THEME_MODE = "theme_mode";
    static final int MIN_KEY_HEIGHT_DP = 35, NORMAL_KEY_HEIGHT_DP = 43, MAX_KEY_HEIGHT_DP = 51;
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences(STORE,0); }
    static boolean enabled(Context c) { return prefs(c).getBoolean(SWIPE,true); }
    static void enabled(Context c, boolean value) { prefs(c).edit().putBoolean(SWIPE,value).apply(); }
    static boolean nextWordSuggestions(Context c) {
        SharedPreferences options = prefs(c);
        if (options.contains(NEXT_WORD_SUGGESTIONS))
            return options.getBoolean(NEXT_WORD_SUGGESTIONS, false);
        // Legacy installs without a saved choice used to have suggestions enabled.
        boolean enabled = wasUpdated(c);
        options.edit().putBoolean(NEXT_WORD_SUGGESTIONS, enabled).apply();
        return enabled;
    }

    private static boolean wasUpdated(Context c) {
        try {
            PackageInfo installed = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            // A new profile can install an existing package after its last update.
            return installed.lastUpdateTime > installed.firstInstallTime;
        } catch (PackageManager.NameNotFoundException unavailable) {
            return false;
        }
    }

    static void nextWordSuggestions(Context c, boolean value) { prefs(c).edit().putBoolean(NEXT_WORD_SUGGESTIONS,value).apply(); }
    static boolean deleteWords(Context c) { return prefs(c).getBoolean(DELETE_WORDS,false); }
    static void deleteWords(Context c, boolean value) { prefs(c).edit().putBoolean(DELETE_WORDS,value).apply(); }
    static boolean numberRow(Context c) { return prefs(c).getBoolean(NUMBER_ROW,false); }
    static void numberRow(Context c, boolean value) { prefs(c).edit().putBoolean(NUMBER_ROW,value).apply(); }
    static boolean letterSymbols(Context c) { return prefs(c).getBoolean(LETTER_SYMBOLS,true); }
    static void letterSymbols(Context c, boolean value) { prefs(c).edit().putBoolean(LETTER_SYMBOLS,value).apply(); }
    static boolean prominentLetterSymbols(Context c) { return prefs(c).getBoolean(PROMINENT_LETTER_SYMBOLS,false); }
    static void prominentLetterSymbols(Context c, boolean value) { prefs(c).edit().putBoolean(PROMINENT_LETTER_SYMBOLS,value).apply(); }
    static int keyboardHeightDp(Context c) {
        SharedPreferences options = prefs(c);
        int height = options.getInt(KEYBOARD_HEIGHT_DP, 0);
        if (height != 0) return height;
        // Existing installs stored a preset index: 0 (low), 1 (normal), 2 (high).
        int preset = options.getInt(LEGACY_KEYBOARD_HEIGHT, 1);
        return NORMAL_KEY_HEIGHT_DP + (preset - 1) * (NORMAL_KEY_HEIGHT_DP - MIN_KEY_HEIGHT_DP);
    }
    static void keyboardHeightDp(Context c, int height) {
        if (height != keyboardHeightDp(c)) prefs(c).edit().putInt(KEYBOARD_HEIGHT_DP, height).apply();
    }
    static int themeMode(Context c) {
        return ThemePalette.normalizeMode(prefs(c).getInt(THEME_MODE, ThemePalette.SYSTEM));
    }
    static void themeMode(Context c, int mode) {
        int normalized = ThemePalette.normalizeMode(mode);
        if (normalized != themeMode(c)) prefs(c).edit().putInt(THEME_MODE, normalized).apply();
    }
    static ThemePalette theme(Context c) {
        int uiMode = c.getResources().getConfiguration().uiMode;
        boolean night = (uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        return ThemePalette.resolve(themeMode(c), night);
    }
}
