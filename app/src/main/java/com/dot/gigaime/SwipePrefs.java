package com.dot.gigaime;

import android.content.Context;
import android.content.SharedPreferences;

final class SwipePrefs {
    private static final String STORE = "keyboard_options";
    private static final String SWIPE = "glide_typing";
    private static final String DELETE_WORDS = "delete_words";
    private static final String NUMBER_ROW = "number_row";
    private static final String LETTER_SYMBOLS = "letter_symbols";
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences(STORE,0); }
    static boolean enabled(Context c) { return prefs(c).getBoolean(SWIPE,true); }
    static void enabled(Context c, boolean value) { prefs(c).edit().putBoolean(SWIPE,value).apply(); }
    static boolean deleteWords(Context c) { return prefs(c).getBoolean(DELETE_WORDS,false); }
    static void deleteWords(Context c, boolean value) { prefs(c).edit().putBoolean(DELETE_WORDS,value).apply(); }
    static boolean numberRow(Context c) { return prefs(c).getBoolean(NUMBER_ROW,false); }
    static void numberRow(Context c, boolean value) { prefs(c).edit().putBoolean(NUMBER_ROW,value).apply(); }
    static boolean letterSymbols(Context c) { return prefs(c).getBoolean(LETTER_SYMBOLS,true); }
    static void letterSymbols(Context c, boolean value) { prefs(c).edit().putBoolean(LETTER_SYMBOLS,value).apply(); }
}
