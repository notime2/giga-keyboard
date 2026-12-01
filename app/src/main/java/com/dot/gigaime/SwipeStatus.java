package com.dot.gigaime;

/** Ephemeral diagnostic. Never retain field contents, words, app names or coordinates. */
final class SwipeStatus {
    static boolean debug;
    static void trace(String msg) { if(debug) android.util.Log.i("GigaSwipe",msg); }
    private static volatile String last = "Пока нет попыток. Выберите ГигаКлавиатуру и проведите по буквам.";
    private SwipeStatus() {}
    static String get() { return last; }
    static void set(String value) { last=value; trace(value); }
}
