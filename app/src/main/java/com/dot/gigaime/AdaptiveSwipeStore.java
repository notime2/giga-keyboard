package com.dot.gigaime;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntSupplier;

/**
 * Atomic, race-free Android persistence wrapper for {@link AdaptiveSwipeModel}.
 *
 * <p>Persists the bounded binary profile to {@code filesDir/adaptive-swipe.bin} on a single
 * background daemon executor via temp-file + {@code fsync} + atomic rename. Shares the caller's
 * {@code resetGeneration} (e.g., from {@code SwipePrefs}) so a reset triggered from
 * {@code SetupActivity} can never be undone by an in-flight background save.
 */
public final class AdaptiveSwipeStore {
    public static final String FILE_NAME = "adaptive-swipe.bin";
    private static final String TMP_NAME = "adaptive-swipe.bin.tmp";

    public interface LoadCallback {
        void onLoaded(AdaptiveSwipeModel model);
    }

    private static final Object IO_LOCK = new Object();
    private static final Object STATE_LOCK = new Object();
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "adaptive-swipe-io");
        t.setDaemon(true);
        return t;
    });

    private static long clearEpoch;
    private static long writeSeq;
    private static int minAllowedResetGen = Integer.MIN_VALUE;
    private static volatile AdaptiveSwipeModel.Summary latestSummary;

    private AdaptiveSwipeStore() {}

    public static AdaptiveSwipeModel.Summary cachedSummary() {
        return latestSummary;
    }

    public static void publishSummary(AdaptiveSwipeModel model, long preferredGeometryKey) {
        latestSummary = model == null ? AdaptiveSwipeModel.Summary.EMPTY : model.summary(preferredGeometryKey);
    }

    public static File file(Context context) {
        return new File(context.getApplicationContext().getFilesDir(), FILE_NAME);
    }

    private static File tmpFile(Context app) {
        return new File(app.getFilesDir(), TMP_NAME);
    }

    public static boolean exists(Context context) {
        return context != null && file(context).isFile();
    }

    /** Loads the persisted model synchronously, returning an empty model on missing/corrupt data. */
    public static AdaptiveSwipeModel load(Context context) {
        if (context == null) return new AdaptiveSwipeModel();
        Context app = context.getApplicationContext();
        synchronized (IO_LOCK) {
            File bin = file(app);
            long bytes = bin.length();
            if (!bin.isFile() || bytes < AdaptiveSwipeModel.BINARY_SIZE
                    || bytes > AdaptiveSwipeModel.BINARY_SIZE + RussianSwipeAdapter.MAX_BYTES) {
                return new AdaptiveSwipeModel();
            }
            byte[] data = new byte[(int) bytes];
            try (FileInputStream in = new FileInputStream(bin)) {
                int offset = 0;
                while (offset < data.length) {
                    int n = in.read(data, offset, data.length - offset);
                    if (n < 0) return new AdaptiveSwipeModel();
                    offset += n;
                }
                if (in.read() != -1) return new AdaptiveSwipeModel();
            } catch (IOException ignored) {
                return new AdaptiveSwipeModel();
            }
            AdaptiveSwipeModel loaded = AdaptiveSwipeModel.fromStorage(data);
            if (latestSummary == null) latestSummary = loaded.summary();
            return loaded;
        }
    }

    /** Loads the persisted model on the background IO daemon thread. */
    public static void loadAsync(Context context, LoadCallback callback) {
        if (context == null || callback == null) return;
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            AdaptiveSwipeModel loaded = load(app);
            if (latestSummary == null) latestSummary = loaded.summary();
            callback.onLoaded(loaded);
        });
    }

    /** Snapshots {@code model} immediately and persists it asynchronously on the daemon IO thread. */
    public static void save(Context context, AdaptiveSwipeModel model,
                            int resetGeneration, IntSupplier currentResetGeneration) {
        if (context == null || model == null) return;
        Context app = context.getApplicationContext();
        final long expectedClearEpoch;
        final long mySeq;
        synchronized (STATE_LOCK) {
            if (resetGeneration < minAllowedResetGen) return;
            expectedClearEpoch = clearEpoch;
            mySeq = ++writeSeq;
        }
        final byte[] blob = model.storedBytes();
        model.clearDirty();
        IO.execute(() -> writeIfCurrent(app, blob, resetGeneration, expectedClearEpoch, mySeq, currentResetGeneration));
    }

    /** Advances {@code minAllowedResetGen}, cancels in-flight writes, and deletes {@code adaptive-swipe.bin}. */
    public static void clear(Context context, int newResetGeneration) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        synchronized (STATE_LOCK) {
            clearEpoch++;
            writeSeq++;
            if (newResetGeneration > minAllowedResetGen) {
                minAllowedResetGen = newResetGeneration;
            }
        }
        latestSummary = AdaptiveSwipeModel.Summary.EMPTY;
        IO.execute(() -> deleteFiles(app));
    }

    private static boolean isWriteAllowed(int resetGeneration, long expectedClearEpoch,
                                          long mySeq, IntSupplier currentResetGeneration) {
        synchronized (STATE_LOCK) {
            if (clearEpoch != expectedClearEpoch) return false;
            if (writeSeq != mySeq) return false;
            if (resetGeneration < minAllowedResetGen) return false;
        }
        return currentResetGeneration == null || currentResetGeneration.getAsInt() == resetGeneration;
    }

    private static void writeIfCurrent(Context app, byte[] blob, int resetGeneration,
                                       long expectedClearEpoch, long mySeq,
                                       IntSupplier currentResetGeneration) {
        if (!isWriteAllowed(resetGeneration, expectedClearEpoch, mySeq, currentResetGeneration)) {
            return;
        }
        synchronized (IO_LOCK) {
            if (!isWriteAllowed(resetGeneration, expectedClearEpoch, mySeq, currentResetGeneration)) {
                return;
            }
            File tmp = tmpFile(app);
            File target = file(app);
            try {
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(blob);
                    out.flush();
                    out.getFD().sync();
                }
                if (!isWriteAllowed(resetGeneration, expectedClearEpoch, mySeq, currentResetGeneration)) {
                    tmp.delete();
                    return;
                }
                try {
                    Files.move(tmp.toPath(), target.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException fallback) {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException ignored) {
                tmp.delete();
            }
        }
    }

    private static void deleteFiles(Context app) {
        synchronized (IO_LOCK) {
            file(app).delete();
            tmpFile(app).delete();
        }
    }
}
