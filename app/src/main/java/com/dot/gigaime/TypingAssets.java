package com.dot.gigaime;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/**
 * Loads binary typing models from {@code assets/typing/} via zero-copy {@code mmap}
 * ({@link AssetManager#openFd}) with a safe stream fallback if an asset is compressed.
 */
final class TypingAssets {
    private static final String DIR = "typing/";

    static final class Bundle {
        final TypingModel model;
        final TrigramModel trigrams;

        Bundle(TypingModel model, TrigramModel trigrams) {
            this.model = model;
            this.trigrams = trigrams;
        }
    }

    private TypingAssets() {}

    static RussianContinuationModel loadRussianNext(AssetManager assets) throws IOException {
        // Avoid copying the large optional weights onto the keyboard's heap.
        // A missing or compressed asset leaves the previous predictor available.
        try (AssetFileDescriptor afd = assets.openFd(DIR + "ru.next");
             FileInputStream stream = afd.createInputStream();
             FileChannel channel = stream.getChannel()) {
            ByteBuffer weights = channel.map(FileChannel.MapMode.READ_ONLY, afd.getStartOffset(), afd.getDeclaredLength());
            try (InputStream index = assets.open(DIR + "ru.pieces")) {
                return RussianContinuationModel.fromBuffer(weights, index);
            } catch (IOException missingIndex) {
                // A stale dictionary link should not disable after-space suggestions.
                return RussianContinuationModel.fromBuffer(weights);
            }
        }
    }

    static TypingModel.NeverSuggest loadFilter(AssetManager assets, boolean russian) {
        try (InputStream in = assets.open(DIR + "never-suggest.tsv")) {
            return TypingModel.NeverSuggest.fromInputStream(in, russian ? "ru" : "en");
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    static Bundle load(Context context, boolean russian) throws IOException {
        AssetManager assets = context.getApplicationContext().getAssets();
        String lang = russian ? "ru" : "en";

        ByteBuffer hextmBuf = mapOrRead(assets, DIR + lang + ".hextm");
        TypingModel base = TypingModel.fromBuffer(hextmBuf);

        CompactValidWords validWords = null;
        try {
            validWords = CompactValidWords.fromBuffer(mapOrRead(assets, DIR + lang + ".validb"));
        } catch (IOException | RuntimeException ignored) {}

        TypingModel.CapitalsTable capitals = null;
        try {
            capitals = TypingModel.CapitalsTable.fromBuffer(mapOrRead(assets, DIR + lang + ".capitals"));
        } catch (IOException | RuntimeException ignored) {}

        TypingModel.NeverSuggest neverSuggest = loadFilter(assets, russian);

        TypingModel.UnambiguousYo unambiguousYo = null;
        if (russian) {
            try {
                unambiguousYo = TypingModel.UnambiguousYo.fromBuffer(mapOrRead(assets, DIR + "ru.yo"));
            } catch (IOException | RuntimeException ignored) {}
        }

        TypingModel model = base.withTables(validWords, capitals, neverSuggest, unambiguousYo);

        TrigramModel trigrams = null;
        try {
            TrigramModel candidate = TrigramModel.fromBuffer(mapOrRead(assets, DIR + lang + ".hxtr"));
            if (candidate.matches(model)) {
                trigrams = candidate;
            }
        } catch (IOException | RuntimeException ignored) {}

        return new Bundle(model, trigrams);
    }

    private static ByteBuffer mapOrRead(AssetManager assets, String path) throws IOException {
        try (AssetFileDescriptor afd = assets.openFd(path);
             FileInputStream fis = afd.createInputStream();
             FileChannel ch = fis.getChannel()) {
            return ch.map(FileChannel.MapMode.READ_ONLY, afd.getStartOffset(), afd.getDeclaredLength());
        } catch (IOException compressedOrUnavailable) {
            try (InputStream in = assets.open(path)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream(65536);
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (n > 0) out.write(buf, 0, n);
                }
                return ByteBuffer.wrap(out.toByteArray()).asReadOnlyBuffer();
            }
        }
    }
}
