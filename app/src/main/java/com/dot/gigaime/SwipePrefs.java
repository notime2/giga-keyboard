package com.dot.gigaime;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;

final class SwipePrefs {
    private static final String STORE = "keyboard_options";
    private static final String MIC_LEFT = "mic_left";
    private static final String MIC_HIGHLIGHT = "mic_highlight";
    private static final String MIC_SOFT = "mic_soft";
    private static final String SWIPE = "glide_typing";
    private static final String SPACE_SWIPE_LANGUAGE = "space_swipe_language";
    static final String NEXT_WORD_SUGGESTIONS = "next_word_suggestions";
    static final String PROFANITY_FILTER = "profanity_filter";
    static final String WORD_PERSONALIZATION = "word_personalization";
    static final String CLIPBOARD_SINCE = "clipboard_enabled_since";
    static final String CLIPBOARD_HOURS = "clipboard_hours";
    static final String AUTOCORRECT = "autocorrect";
    static final String AUTO_YO = "auto_yo";
    static final String RETROACTIVE_REPAIR = "retroactive_repair";
    static final String ADAPTIVE_TOUCH = "adaptive_touch";
    static final String ADAPTIVE_SWIPE = "adaptive_swipe";
    static final String ADAPTIVE_TOUCH_RESET_GEN = "adaptive_touch_reset_gen";
    private static final String DELETE_WORDS = "delete_words";
    private static final String SWIPE_DELETE_WORD = "swipe_delete_word";
    private static final String NUMBER_ROW = "number_row";
    private static final String LETTER_SYMBOLS = "letter_symbols";
    private static final String PROMINENT_LETTER_SYMBOLS = "prominent_letter_symbols";
    private static final String KEY_PREVIEW = "key_preview";
    private static final String LEGACY_KEYBOARD_HEIGHT = "keyboard_height";
    private static final String KEYBOARD_HEIGHT_DP = "keyboard_height_dp";
    static final String THEME_MODE = "theme_mode";
    static final String MECHANICAL_KEY_VIBRATION = "key_vibration_mechanical";
    static final String SYSTEM_KEY_VIBRATION = "key_vibration_system";
    static final int MIN_KEY_HEIGHT_DP = 35, NORMAL_KEY_HEIGHT_DP = 43, MAX_KEY_HEIGHT_DP = 51;
    static final PressDuration KEY_VIBRATION = new PressDuration("key_vibration", 1, 100, 1, 10);
    static final PressDuration SYMBOL_HOLD = new PressDuration("symbol_hold", 100, 1000, 10, 300);

    // Keep the last slider position when the user switches back to the default behavior.
    static final class PressDuration {
        private final String enabledKey, millisKey;
        final int minMs, maxMs, stepMs;
        private final int initialMs;

        private PressDuration(String key, int minMs, int maxMs, int stepMs, int initialMs) {
            enabledKey = key;
            millisKey = key + "_ms";
            this.minMs = minMs;
            this.maxMs = maxMs;
            this.stepMs = stepMs;
            this.initialMs = initialMs;
        }

        boolean matches(String key) { return enabledKey.equals(key) || millisKey.equals(key); }
        boolean enabled(Context c) { return prefs(c).getBoolean(enabledKey, false); }
        void enabled(Context c, boolean on) { prefs(c).edit().putBoolean(enabledKey, on).apply(); }
        int millis(Context c) {
            return Math.max(minMs, Math.min(maxMs, prefs(c).getInt(millisKey, initialMs)));
        }
        void millis(Context c, int ms) { prefs(c).edit().putInt(millisKey, ms).apply(); }
        int activeMillis(Context c) { return enabled(c) ? millis(c) : 0; }
    }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences(STORE,0); }
    // Either the IME or the settings screen can be the first entry point after installation.
    static void initKeyVibration(Context c) {
        if (!c.getResources().getBoolean(R.bool.default_system_key_vibration)) return;
        SharedPreferences options = prefs(c);
        if (options.contains(KEY_VIBRATION.enabledKey) || options.contains(KEY_VIBRATION.millisKey)
                || options.contains(SYSTEM_KEY_VIBRATION) || options.contains(MECHANICAL_KEY_VIBRATION)) return;
        options.edit().putBoolean(KEY_VIBRATION.enabledKey, true).putBoolean(SYSTEM_KEY_VIBRATION, true).apply();
    }
    static KeyVibration.Mode vibrationMode(Context c) {
        SharedPreferences options = prefs(c);
        if (KeyVibration.supportsMechanicalMode() && options.getBoolean(MECHANICAL_KEY_VIBRATION, false))
            return KeyVibration.Mode.MECHANICAL;
        return options.getBoolean(SYSTEM_KEY_VIBRATION, false) ? KeyVibration.Mode.SYSTEM : KeyVibration.Mode.MANUAL;
    }
    static void vibrationMode(Context c, KeyVibration.Mode mode) {
        // Keep the system setting as a fallback for builds without mechanical feedback.
        prefs(c).edit().putBoolean(SYSTEM_KEY_VIBRATION, mode != KeyVibration.Mode.MANUAL)
            .putBoolean(MECHANICAL_KEY_VIBRATION, mode == KeyVibration.Mode.MECHANICAL).apply();
    }
    static boolean micLeft(Context c) { return prefs(c).getBoolean(MIC_LEFT, false); }
    static void micLeft(Context c, boolean value) { prefs(c).edit().putBoolean(MIC_LEFT, value).apply(); }
    static boolean micHighlight(Context c) { return prefs(c).getBoolean(MIC_HIGHLIGHT, false); }
    static void micHighlight(Context c, boolean value) { prefs(c).edit().putBoolean(MIC_HIGHLIGHT, value).apply(); }
    static boolean micSoft(Context c) { return prefs(c).getBoolean(MIC_SOFT, false); }
    static void micSoft(Context c, boolean value) { prefs(c).edit().putBoolean(MIC_SOFT, value).apply(); }
    static boolean enabled(Context c) { return prefs(c).getBoolean(SWIPE,true); }
    static void enabled(Context c, boolean value) { prefs(c).edit().putBoolean(SWIPE,value).apply(); }
    static boolean spaceSwipeLanguage(Context c) { return prefs(c).getBoolean(SPACE_SWIPE_LANGUAGE, true); }
    static void spaceSwipeLanguage(Context c, boolean value) { prefs(c).edit().putBoolean(SPACE_SWIPE_LANGUAGE, value).apply(); }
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
    static boolean profanityFilter(Context c) { return prefs(c).getBoolean(PROFANITY_FILTER, true); }
    static void profanityFilter(Context c, boolean value) { prefs(c).edit().putBoolean(PROFANITY_FILTER, value).apply(); }
    static boolean wordPersonalization(Context c) { return prefs(c).getBoolean(WORD_PERSONALIZATION, false); }
    static void wordPersonalization(Context c, boolean value) { prefs(c).edit().putBoolean(WORD_PERSONALIZATION, value).apply(); }
    static long clipboardSince(Context c) { return prefs(c).getLong(CLIPBOARD_SINCE, 0); }
    static void clipboardEnabled(Context c, boolean enabled) {
        prefs(c).edit().putLong(CLIPBOARD_SINCE, enabled ? System.currentTimeMillis() : 0).apply();
        if (!enabled) ClipboardStore.get(c).clearRecent();
    }
    static int clipboardHours(Context c) {
        return ClipboardHistory.validHours(prefs(c).getInt(CLIPBOARD_HOURS, ClipboardHistory.DEFAULT_HOURS));
    }
    static void clipboardHours(Context c, int hours) {
        prefs(c).edit().putInt(CLIPBOARD_HOURS, ClipboardHistory.validHours(hours)).apply();
        ClipboardStore.get(c).retain(clipboardHours(c));
    }
    static boolean autocorrect(Context c) { return prefs(c).getBoolean(AUTOCORRECT, false); }
    static void autocorrect(Context c, boolean value) { prefs(c).edit().putBoolean(AUTOCORRECT, value).apply(); }
    static boolean autoYo(Context c) { return prefs(c).getBoolean(AUTO_YO, false); }
    static void autoYo(Context c, boolean value) { prefs(c).edit().putBoolean(AUTO_YO, value).apply(); }
    static boolean retroactiveRepair(Context c) { return prefs(c).getBoolean(RETROACTIVE_REPAIR, true); }
    static void retroactiveRepair(Context c, boolean value) { prefs(c).edit().putBoolean(RETROACTIVE_REPAIR, value).apply(); }
    static boolean adaptiveTouch(Context c) { return prefs(c).getBoolean(ADAPTIVE_TOUCH, false); }
    static void adaptiveTouch(Context c, boolean value) { prefs(c).edit().putBoolean(ADAPTIVE_TOUCH, value).apply(); }
    static boolean adaptiveSwipe(Context c) {
        // Until the first explicit choice, preserve the old opt-in and pause behavior.
        return prefs(c).getBoolean(ADAPTIVE_SWIPE, autocorrect(c) && adaptiveTouch(c));
    }
    static void adaptiveSwipe(Context c, boolean value) {
        prefs(c).edit().putBoolean(ADAPTIVE_SWIPE, value).apply();
    }
    static int adaptiveTouchResetGen(Context c) { return prefs(c).getInt(ADAPTIVE_TOUCH_RESET_GEN, 0); }
    static void bumpAdaptiveTouchReset(Context c) {
        SharedPreferences options = prefs(c);
        options.edit().putInt(ADAPTIVE_TOUCH_RESET_GEN, options.getInt(ADAPTIVE_TOUCH_RESET_GEN, 0) + 1).apply();
    }
    static boolean deleteWords(Context c) { return prefs(c).getBoolean(DELETE_WORDS,false); }
    static void deleteWords(Context c, boolean value) { prefs(c).edit().putBoolean(DELETE_WORDS,value).apply(); }
    static boolean swipeDeleteWord(Context c) { return prefs(c).getBoolean(SWIPE_DELETE_WORD, true); }
    static void swipeDeleteWord(Context c, boolean value) { prefs(c).edit().putBoolean(SWIPE_DELETE_WORD, value).apply(); }
    static boolean numberRow(Context c) { return prefs(c).getBoolean(NUMBER_ROW,false); }
    static void numberRow(Context c, boolean value) { prefs(c).edit().putBoolean(NUMBER_ROW,value).apply(); }
    static boolean letterSymbols(Context c) { return prefs(c).getBoolean(LETTER_SYMBOLS,true); }
    static void letterSymbols(Context c, boolean value) { prefs(c).edit().putBoolean(LETTER_SYMBOLS,value).apply(); }
    static boolean prominentLetterSymbols(Context c) { return prefs(c).getBoolean(PROMINENT_LETTER_SYMBOLS,false); }
    static void prominentLetterSymbols(Context c, boolean value) { prefs(c).edit().putBoolean(PROMINENT_LETTER_SYMBOLS,value).apply(); }
    static boolean keyPreview(Context c) { return prefs(c).getBoolean(KEY_PREVIEW, false); }
    static void keyPreview(Context c, boolean value) { prefs(c).edit().putBoolean(KEY_PREVIEW, value).apply(); }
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
