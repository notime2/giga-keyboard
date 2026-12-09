package com.dot.gigaime;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Pure-Java reader for HXTR v1 companion trigram models bound to a matching HXTM v3 bigram table.
 * Zero android.* dependencies; immutable and thread-safe.
 */
public final class TrigramModel {
    public static final int MAGIC = 0x52545848; // "HXTR" little-endian
    public static final int VERSION = 1;
    private static final int HEADER_BYTES = 32;

    private final ByteBuffer data;
    private final int pairCount;
    private final int trigramCount;
    private final byte[] hashPrefix;
    private final int triRowsOff;
    private final int triThirdOff;
    private final int triCostsOff;

    private TrigramModel(ByteBuffer buffer) {
        if (buffer == null) {
            throw new IllegalArgumentException("HXTR buffer must not be null");
        }
        ByteBuffer ro = buffer.slice().asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
        int limit = ro.limit();
        if (limit < HEADER_BYTES) {
            throw new IllegalArgumentException("HXTR buffer too small: " + limit);
        }
        int magic = ro.getInt(0);
        if (magic != MAGIC) {
            throw new IllegalArgumentException("Bad HXTR magic: 0x" + Integer.toHexString(magic));
        }
        int version = ro.getInt(4);
        if (version != VERSION) {
            throw new IllegalArgumentException("Unsupported HXTR version: " + version);
        }
        int pc = ro.getInt(8);
        int tc = ro.getInt(12);
        if (pc < 0 || tc < 0) {
            throw new IllegalArgumentException("Invalid HXTR header counts: pairs=" + pc + ", trigrams=" + tc);
        }
        byte[] hash = new byte[16];
        for (int i = 0; i < 16; i++) {
            hash[i] = ro.get(16 + i);
        }

        long rowsL = HEADER_BYTES;
        long thirdL = rowsL + 4L * (pc + 1L);
        long costsL = thirdL + 4L * tc;
        long endL = costsL + tc;
        if (endL != limit) {
            throw new IllegalArgumentException(
                "HXTR size mismatch: expected " + endL + " bytes, got " + limit);
        }

        int rOff = (int) rowsL;
        int tOff = (int) thirdL;
        int cOff = (int) costsL;
        if (ro.getInt(rOff) != 0 || ro.getInt(rOff + pc * 4) != tc) {
            throw new IllegalArgumentException("Invalid HXTR triRows bounds");
        }

        this.data = ro;
        this.pairCount = pc;
        this.trigramCount = tc;
        this.hashPrefix = hash;
        this.triRowsOff = rOff;
        this.triThirdOff = tOff;
        this.triCostsOff = cOff;
    }

    public static TrigramModel fromBuffer(ByteBuffer buffer) {
        return new TrigramModel(buffer);
    }

    public static TrigramModel fromFile(File file) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r");
             FileChannel ch = raf.getChannel()) {
            long size = ch.size();
            if (size > Integer.MAX_VALUE) {
                throw new IOException("HXTR file too large: " + size);
            }
            MappedByteBuffer mapped = ch.map(FileChannel.MapMode.READ_ONLY, 0L, size);
            return fromBuffer(mapped);
        }
    }

    public static TrigramModel fromPath(Path path) throws IOException {
        return fromFile(path.toFile());
    }

    public int pairCount() { return pairCount; }
    public int trigramCount() { return trigramCount; }

    public byte[] hextmHashPrefix() {
        return hashPrefix.clone();
    }

    public boolean matches(TypingModel model, byte[] hextmHashPrefix16) {
        return model != null
            && pairCount == model.pairCount()
            && hextmHashPrefix16 != null
            && hextmHashPrefix16.length == 16
            && Arrays.equals(this.hashPrefix, hextmHashPrefix16);
    }

    public boolean matches(TypingModel model) {
        return model != null && matches(model, model.sha256Prefix16());
    }

    public double trigramCost(TypingModel model, int prev2, int prev1, int word) {
        if (model == null || prev2 < 0 || prev1 < 0 || word < 0 || trigramCount == 0) {
            return -1.0;
        }
        int pairIdx = model.pairIndex(prev2, prev1);
        if (pairIdx < 0 || pairIdx >= pairCount) return -1.0;
        int lo = data.getInt(triRowsOff + pairIdx * 4);
        int hi = data.getInt(triRowsOff + (pairIdx + 1) * 4) - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int v = data.getInt(triThirdOff + mid * 4);
            if (v == word) {
                return (data.get(triCostsOff + mid) & 0xFF) * TypingModel.COST_SCALE;
            }
            if (v < word) lo = mid + 1;
            else hi = mid - 1;
        }
        return -1.0;
    }

    public boolean hasTrigram(TypingModel model, int prev2, int prev1, int word) {
        return trigramCost(model, prev2, prev1, word) >= 0.0;
    }

    public double languageCost(TypingModel model, int prev2, int prev1, int word) {
        return model.languageCost(prev2, prev1, word, this);
    }
}
