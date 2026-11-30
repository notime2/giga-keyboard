package com.dot.gigaime;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Collections;
import java.util.Set;

final class PersonalDictionary {
    static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("personal_dictionary", Context.MODE_PRIVATE);
    }

    static String key(boolean ru) { return ru ? "ru" : "en"; }

    // Treat the returned preference value as a read-only snapshot; all writes replace it.
    static Set<String> words(SharedPreferences prefs, boolean ru) {
        return prefs.getStringSet(key(ru), Collections.emptySet());
    }

    static DictionaryBackup snapshot(SharedPreferences prefs) {
        return new DictionaryBackup(words(prefs, true), words(prefs, false));
    }

    static int merge(SharedPreferences prefs, DictionaryBackup incoming) {
        DictionaryBackup old = snapshot(prefs);
        DictionaryBackup merged = old.merge(incoming);
        if (merged == null) return -1;
        int added = merged.ru.size() - old.ru.size() + merged.en.size() - old.en.size();
        if (added > 0) {
            SharedPreferences.Editor edit = prefs.edit();
            if (merged.ru != old.ru) edit.putStringSet(key(true), merged.ru);
            if (merged.en != old.en) edit.putStringSet(key(false), merged.en);
            edit.apply();
        }
        return added;
    }

    static void clear(SharedPreferences prefs) {
        prefs.edit().remove(key(true)).remove(key(false)).apply();
    }
}
