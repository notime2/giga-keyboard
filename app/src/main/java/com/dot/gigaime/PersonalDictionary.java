package com.dot.gigaime;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

final class PersonalDictionary {
    interface Listener {
        void onDictionaryChanged();
    }

    static final class LangLexicon {
        static final LangLexicon EMPTY = new LangLexicon(WordTable.EMPTY, WordTable.EMPTY);
        final WordTable base, added;

        LangLexicon(WordTable base, WordTable added) {
            this.base = base;
            this.added = added;
        }

        int size() { return base.size() + added.size(); }
        boolean isEmpty() { return size() == 0; }
        boolean contains(String word) { return added.contains(word) || base.contains(word); }

        LangLexicon withAdded(String word, int weight) {
            return new LangLexicon(base, added.withMax(word, weight));
        }

        WordTable flatten() {
            if (added.isEmpty()) return base;
            if (base.isEmpty()) return added;
            WordTable.Builder b = new WordTable.Builder(size());
            b.putAll(base);
            b.putAll(added);
            return b.build();
        }
    }

    private static final class State {
        static final State EMPTY = new State(LangLexicon.EMPTY, LangLexicon.EMPTY);
        final LangLexicon ru, en;
        State(LangLexicon ru, LangLexicon en) { this.ru = ru; this.en = en; }
    }

    private static final int MAGIC = 0x47494744, VERSION = 1, END_MAGIC = 0x454E4421;
    private static final int COMPACT_THRESHOLD = 256;
    private static final Object IO_LOCK = new Object();
    private static final Object MEM_LOCK = new Object();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<>();
    private static final AtomicBoolean LOADING = new AtomicBoolean();
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "personal-dictionary-io");
        t.setDaemon(true);
        return t;
    });

    private static volatile State current;
    private static long generation;
    private static long clearOrMergeGeneration;

    static String key(boolean ru) { return ru ? "ru" : "en"; }

    static void addListener(Listener listener) {
        if (listener != null) LISTENERS.addIfAbsent(listener);
    }

    static void removeListener(Listener listener) {
        LISTENERS.remove(listener);
    }

    private static void notifyListeners() {
        MAIN.post(() -> {
            for (Listener l : LISTENERS) l.onDictionaryChanged();
        });
    }

    private static File binFile(Context app) { return new File(app.getFilesDir(), "personal-dictionary.bin"); }
    private static File tmpFile(Context app) { return new File(app.getFilesDir(), "personal-dictionary.bin.tmp"); }
    private static File walFile(Context app) { return new File(app.getFilesDir(), "personal-dictionary.wal"); }

    private static SharedPreferences legacyPrefs(Context app) {
        return app.getSharedPreferences("personal_dictionary", Context.MODE_PRIVATE);
    }

    private static void clearLegacyPrefs(Context app) {
        legacyPrefs(app).edit().remove(key(true)).remove(key(false)).apply();
    }

    static void warm(Context context) {
        if (current != null) return;
        Context app = context.getApplicationContext();
        if (LOADING.compareAndSet(false, true)) {
            IO.execute(() -> {
                try { ensureLoaded(app); }
                finally { LOADING.set(false); }
            });
        }
    }

    static LangLexicon wordsIfLoaded(boolean ru) {
        State s = current;
        return s == null ? null : (ru ? s.ru : s.en);
    }

    static LangLexicon wordsBlocking(Context context, boolean ru) {
        State s = ensureLoaded(context.getApplicationContext());
        return ru ? s.ru : s.en;
    }

    static boolean isEmptyBlocking(Context context) {
        State s = ensureLoaded(context.getApplicationContext());
        return s.ru.isEmpty() && s.en.isEmpty();
    }

    static DictionaryBackup snapshotBlocking(Context context) {
        Context app = context.getApplicationContext();
        synchronized (IO_LOCK) {
            ensureLoaded(app);
            State s;
            synchronized (MEM_LOCK) { s = current; }
            return new DictionaryBackup(s.ru.flatten(), s.en.flatten());
        }
    }

    static boolean addWord(Context context, boolean ru, String normalized) {
        if (normalized == null) return false;
        Context app = context.getApplicationContext();
        final long gen;
        final boolean compact;
        synchronized (MEM_LOCK) {
            State s = current;
            if (s == null) return false;
            LangLexicon lang = ru ? s.ru : s.en;
            if (lang.contains(normalized) || lang.size() >= WordLexicon.CAP) return false;
            LangLexicon nextLang = lang.withAdded(normalized, WordLexicon.MANUAL_WEIGHT);
            current = ru ? new State(nextLang, s.en) : new State(s.ru, nextLang);
            gen = ++generation;
            compact = nextLang.added.size() >= COMPACT_THRESHOLD;
        }
        notifyListeners();
        IO.execute(() -> persistAddition(app, ru, normalized, gen, compact));
        return true;
    }

    private static void persistAddition(Context app, boolean ru, String word, long gen, boolean compact) {
        synchronized (IO_LOCK) {
            State snap;
            long curGen;
            synchronized (MEM_LOCK) {
                if (gen < clearOrMergeGeneration) return;
                snap = current;
                curGen = generation;
            }
            if (compact && snap != null) {
                WordTable flatRu = snap.ru.flatten(), flatEn = snap.en.flatten();
                if (writeBinarySafe(app, flatRu, flatEn)) {
                    walFile(app).delete();
                    synchronized (MEM_LOCK) {
                        if (generation == curGen) {
                            current = new State(new LangLexicon(flatRu, WordTable.EMPTY),
                                new LangLexicon(flatEn, WordTable.EMPTY));
                            clearOrMergeGeneration = curGen;
                        }
                    }
                    return;
                }
            }
            appendWalSafe(app, ru, word);
        }
    }

    static int mergeBlocking(Context context, DictionaryBackup incoming) throws IOException {
        Context app = context.getApplicationContext();
        synchronized (IO_LOCK) {
            ensureLoaded(app);
            while (true) {
                State old;
                long oldGen;
                synchronized (MEM_LOCK) {
                    old = current;
                    oldGen = generation;
                }
                DictionaryBackup oldBackup = new DictionaryBackup(old.ru.flatten(), old.en.flatten());
                DictionaryBackup merged = oldBackup.merge(incoming);
                if (merged == null) return -1;
                int added = merged.ru.size() - oldBackup.ru.size() + merged.en.size() - oldBackup.en.size();
                boolean changed = merged.ru != oldBackup.ru || merged.en != oldBackup.en;
                if (!changed) return 0;
                writeBinary(app, merged.ru, merged.en);
                walFile(app).delete();
                boolean committed = false;
                synchronized (MEM_LOCK) {
                    if (generation == oldGen) {
                        current = new State(new LangLexicon(merged.ru, WordTable.EMPTY),
                            new LangLexicon(merged.en, WordTable.EMPTY));
                        clearOrMergeGeneration = ++generation;
                        committed = true;
                    }
                }
                if (committed) {
                    notifyListeners();
                    return added;
                }
            }
        }
    }

    static void clear(Context context) {
        Context app = context.getApplicationContext();
        final long gen;
        synchronized (MEM_LOCK) {
            current = State.EMPTY;
            gen = ++generation;
            clearOrMergeGeneration = gen;
        }
        notifyListeners();
        IO.execute(() -> {
            synchronized (IO_LOCK) {
                State snap;
                long snapGen;
                synchronized (MEM_LOCK) {
                    snap = current;
                    snapGen = generation;
                }
                binFile(app).delete();
                tmpFile(app).delete();
                walFile(app).delete();
                clearLegacyPrefs(app);
                if (snapGen != gen && snap != null && (!snap.ru.isEmpty() || !snap.en.isEmpty())) {
                    writeBinarySafe(app, snap.ru.flatten(), snap.en.flatten());
                }
            }
        });
    }

    private static State ensureLoaded(Context app) {
        State s = current;
        if (s != null) return s;
        synchronized (IO_LOCK) {
            s = current;
            if (s != null) return s;
            State loaded = loadFromDisk(app);
            boolean installed = false;
            synchronized (MEM_LOCK) {
                if (current == null) {
                    current = loaded;
                    installed = true;
                }
                s = current;
            }
            if (installed) notifyListeners();
            return s;
        }
    }

    private static State loadFromDisk(Context app) {
        WordTable.Builder ru = new WordTable.Builder();
        WordTable.Builder en = new WordTable.Builder();
        boolean needsCompact = false;
        boolean migratedLegacy = false;
        File bin = binFile(app);
        if (bin.isFile()) {
            try {
                readBinary(bin, ru, en);
            } catch (IOException ignored) {
                ru = new WordTable.Builder();
                en = new WordTable.Builder();
            }
        } else {
            SharedPreferences prefs = legacyPrefs(app);
            Set<String> oldRu = prefs.getStringSet(key(true), Collections.emptySet());
            Set<String> oldEn = prefs.getStringSet(key(false), Collections.emptySet());
            if ((oldRu != null && !oldRu.isEmpty()) || (oldEn != null && !oldEn.isEmpty())) {
                addLegacy(oldRu, true, ru);
                addLegacy(oldEn, false, en);
                migratedLegacy = true;
                needsCompact = true;
            }
        }
        File wal = walFile(app);
        if (wal.isFile()) {
            replayWal(wal, ru, en);
            needsCompact = true;
        }
        WordTable ruTable = ru.build();
        WordTable enTable = en.build();
        if (needsCompact) {
            if (writeBinarySafe(app, ruTable, enTable)) {
                wal.delete();
                if (migratedLegacy) clearLegacyPrefs(app);
            }
        }
        return new State(new LangLexicon(ruTable, WordTable.EMPTY), new LangLexicon(enTable, WordTable.EMPTY));
    }

    private static void addLegacy(Set<String> words, boolean russian, WordTable.Builder target) {
        if (words == null) return;
        for (String w : words) {
            String normalized = WordLexicon.normalize(w, russian);
            if (normalized != null && target.size() < WordLexicon.CAP) {
                target.putMax(normalized, WordLexicon.MANUAL_WEIGHT);
            }
        }
    }

    private static void readBinary(File bin, WordTable.Builder ru, WordTable.Builder en) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(bin), 65536))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION) throw new IOException();
            readTable(in, true, ru);
            readTable(in, false, en);
            if (in.readInt() != END_MAGIC || in.read() != -1) throw new IOException();
        }
    }

    private static void readTable(DataInputStream in, boolean russian, WordTable.Builder target) throws IOException {
        int count = in.readInt();
        if (count < 0 || count > WordLexicon.CAP) throw new IOException();
        byte[] buf = new byte[256];
        for (int i = 0; i < count; i++) {
            int len = in.readUnsignedShort();
            if (len < 2 || len > 160) throw new IOException();
            if (len > buf.length) buf = new byte[len];
            in.readFully(buf, 0, len);
            int weight = in.readInt();
            if (weight < 1 || weight > WordLexicon.MAX_WEIGHT) throw new IOException();
            String word = WordLexicon.normalize(new String(buf, 0, len, StandardCharsets.UTF_8), russian);
            if (word == null) throw new IOException();
            target.putMax(word, weight);
        }
    }

    private static boolean writeBinarySafe(Context app, WordTable ru, WordTable en) {
        try {
            writeBinary(app, ru, en);
            return true;
        } catch (IOException ignored) {
            tmpFile(app).delete();
            return false;
        }
    }

    private static void writeBinary(Context app, WordTable ru, WordTable en) throws IOException {
        File tmp = tmpFile(app), bin = binFile(app);
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp), 65536))) {
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            writeTable(out, ru);
            writeTable(out, en);
            out.writeInt(END_MAGIC);
            out.flush();
        }
        Files.move(tmp.toPath(), bin.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    private static void writeTable(DataOutputStream out, WordTable table) throws IOException {
        out.writeInt(table.size());
        String[] keys = table.keys;
        int[] weights = table.weights;
        for (int i = 0; i < keys.length; i++) {
            String w = keys[i];
            if (w == null) continue;
            byte[] utf8 = w.getBytes(StandardCharsets.UTF_8);
            out.writeShort(utf8.length);
            out.write(utf8);
            out.writeInt(weights[i]);
        }
    }

    private static void appendWalSafe(Context app, boolean ru, String word) {
        try (OutputStreamWriter writer = new OutputStreamWriter(
                new FileOutputStream(walFile(app), true), StandardCharsets.UTF_8)) {
            writer.write(key(ru));
            writer.write('\t');
            writer.write(word);
            writer.write('\n');
            writer.flush();
        } catch (IOException ignored) { }
    }

    private static void replayWal(File wal, WordTable.Builder ru, WordTable.Builder en) {
        int maxLine = WordLexicon.MAX + 8;
        StringBuilder row = new StringBuilder(maxLine);
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(wal), StandardCharsets.UTF_8), 8192)) {
            int c;
            boolean overflow = false;
            while ((c = reader.read()) != -1) {
                if (c == '\n') {
                    if (!overflow && row.length() >= 4 && row.charAt(2) == '\t') {
                        int n = row.length();
                        if (row.charAt(n - 1) == '\r') row.setLength(n - 1);
                        String line = row.toString();
                        boolean russian = line.startsWith("ru");
                        if (russian || line.startsWith("en")) {
                            String word = WordLexicon.normalize(line.substring(3), russian);
                            WordTable.Builder target = russian ? ru : en;
                            if (word != null && target.size() < WordLexicon.CAP) {
                                target.putMax(word, WordLexicon.MANUAL_WEIGHT);
                            }
                        }
                    }
                    row.setLength(0);
                    overflow = false;
                } else if (!overflow) {
                    if (row.length() < maxLine) row.append((char) c);
                    else overflow = true;
                }
            }
        } catch (IOException ignored) { }
    }
}
