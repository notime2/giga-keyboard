package com.dot.gigaime;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Main-thread owner shared by Settings and the IME. All file operations are serialized. */
final class WordProfileStore {
    private static final int MAGIC = 0x47575031;
    private static WordProfileStore instance;
    private final AtomicFile file;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Runnable save = this::flush;
    private WordProfile[] profiles;
    private boolean loading, dirty;
    private int generation;
    Runnable onChange;

    static WordProfileStore get(Context context) {
        if (instance == null) instance = new WordProfileStore(context);
        return instance;
    }

    private WordProfileStore(Context context) {
        file = new AtomicFile(new File(context.getNoBackupFilesDir(), "word-profile.bin"));
    }

    WordProfile profile(boolean ru) { return profiles == null ? null : profiles[ru ? 0 : 1]; }

    void warm() {
        if (profiles != null || loading) return;
        loading = true;
        int ticket = generation;
        io.execute(() -> {
            WordProfile[] loaded = read();
            main.post(() -> {
                if (ticket != generation) return;
                profiles = loaded;
                loading = false;
                if (onChange != null) onChange.run();
            });
        });
    }

    private WordProfile[] read() {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(file.openRead()))) {
            if (in.readInt() != MAGIC) throw new IOException("Unknown profile");
            WordProfile ru = WordProfile.read(in, WordProfile::day);
            WordProfile en = WordProfile.read(in, WordProfile::day);
            if (in.read() != -1) throw new IOException("Trailing data");
            return new WordProfile[]{ru, en};
        } catch (IOException ignored) {
            return new WordProfile[]{new WordProfile(), new WordProfile()};
        }
    }

    void changed() {
        if (!dirty) main.postDelayed(save, 2000);
        dirty = true;
    }

    void flush() {
        if (!dirty) return;
        main.removeCallbacks(save);
        dirty = false;
        WordProfile[] current = profiles;
        io.execute(() -> {
            FileOutputStream stream = null;
            try {
                stream = file.startWrite();
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(stream));
                out.writeInt(MAGIC);
                for (WordProfile profile : current) profile.write(out);
                out.flush();
                file.finishWrite(stream);
            } catch (IOException ignored) {
                if (stream != null) file.failWrite(stream);
            }
        });
    }

    static void reset(Context context, Consumer<Boolean> completion) {
        WordProfileStore store = get(context);
        // Drop queued saves and stale load callbacks. Deletion follows any in-flight save.
        store.main.removeCallbacks(store.save);
        int ticket = ++store.generation;
        store.dirty = false;
        store.loading = true;
        store.profiles = null;
        if (store.onChange != null) store.onChange.run();
        store.io.execute(() -> {
            store.file.delete();
            File base = store.file.getBaseFile();
            boolean deleted = !base.exists() && !new File(base + ".bak").exists()
                && !new File(base + ".new").exists();
            WordProfile[] empty = {new WordProfile(), new WordProfile()};
            store.main.post(() -> {
                if (ticket != store.generation) return;
                store.profiles = empty;
                store.loading = false;
                if (store.onChange != null) store.onChange.run();
                completion.accept(deleted);
            });
        });
    }
}
