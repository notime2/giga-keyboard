package com.dot.gigaime;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Pure-Java reader for HXVB v1 paged, front-coded, raw-DEFLATE valid-word lexicons.
 * Zero android.* dependencies; thread-safe; never retains decoded pages globally.
 */
public final class CompactValidWords {
    public static final int MAGIC = 0x42565848; // "HXVB" little-endian
    public static final int VERSION = 1;
    private static final int HEADER_BYTES = 24;

    private static final class Scratch {
        byte[] compBuf = new byte[4096];
        byte[] inflBuf = new byte[16384];
        byte[] keyBuf = new byte[256];

        byte[] ensureComp(int needed) {
            if (compBuf.length < needed) {
                compBuf = new byte[Math.max(needed, compBuf.length * 2)];
            }
            return compBuf;
        }

        byte[] ensureInfl(int needed) {
            if (inflBuf.length < needed) {
                inflBuf = new byte[Math.max(needed, inflBuf.length * 2)];
            }
            return inflBuf;
        }

        byte[] growKey(int needed, int keepLen) {
            int next = Math.max(needed, keyBuf.length * 2);
            byte[] grown = new byte[next];
            if (keepLen > 0) {
                System.arraycopy(keyBuf, 0, grown, 0, keepLen);
            }
            keyBuf = grown;
            return grown;
        }
    }

    private final ByteBuffer data;
    private final int wordCount;
    private final int pageCount;
    private final int pageWords;
    private final int restart;
    private final int pageBase;
    private final ThreadLocal<Scratch> scratch = ThreadLocal.withInitial(Scratch::new);

    private CompactValidWords(ByteBuffer buffer) {
        if (buffer == null) {
            throw new IllegalArgumentException("HXVB buffer must not be null");
        }
        ByteBuffer ro = buffer.slice().asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
        int limit = ro.limit();
        if (limit < HEADER_BYTES) {
            throw new IllegalArgumentException("HXVB buffer too small: " + limit);
        }
        int magic = ro.getInt(0);
        if (magic != MAGIC) {
            throw new IllegalArgumentException("Bad HXVB magic: 0x" + Integer.toHexString(magic));
        }
        int version = ro.getInt(4);
        if (version != VERSION) {
            throw new IllegalArgumentException("Unsupported HXVB version: " + version);
        }
        int wc = ro.getInt(8);
        int pc = ro.getInt(12);
        int pw = ro.getInt(16);
        int rs = ro.getInt(20);
        if (wc < 0 || pc < 0 || (pc > 0 && (pw <= 0 || rs <= 0))) {
            throw new IllegalArgumentException("Invalid HXVB header counts");
        }
        long offsetsEnd = HEADER_BYTES + (long) (pc + 1) * 4L;
        if (offsetsEnd > limit) {
            throw new IllegalArgumentException("Truncated HXVB page offset table");
        }
        int base;
        if (pc == 0) {
            base = (int) offsetsEnd;
        } else {
            int firstOff = ro.getInt(HEADER_BYTES);
            int lastOff = ro.getInt(HEADER_BYTES + pc * 4);
            int tableEnd = (int) offsetsEnd;
            if (firstOff == 0 && lastOff == limit - tableEnd) {
                base = tableEnd;
            } else if (firstOff == tableEnd && lastOff == limit) {
                base = 0;
            } else {
                throw new IllegalArgumentException(
                    "Invalid HXVB pageOffsets range: first=" + firstOff + ", last=" + lastOff + ", limit=" + limit);
            }
            int prev = firstOff;
            for (int i = 1; i <= pc; i++) {
                int cur = ro.getInt(HEADER_BYTES + i * 4);
                if (cur < prev || (long) base + (long) cur > limit) {
                    throw new IllegalArgumentException("Non-monotonic or out-of-bounds HXVB pageOffset at " + i);
                }
                prev = cur;
            }
        }
        this.data = ro;
        this.wordCount = wc;
        this.pageCount = pc;
        this.pageWords = pw;
        this.restart = rs;
        this.pageBase = base;
    }

    public static CompactValidWords fromBuffer(ByteBuffer buffer) {
        return new CompactValidWords(buffer);
    }

    public static CompactValidWords fromFile(File file) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r");
             FileChannel ch = raf.getChannel()) {
            long size = ch.size();
            if (size > Integer.MAX_VALUE) {
                throw new IOException("HXVB file too large: " + size);
            }
            MappedByteBuffer mapped = ch.map(FileChannel.MapMode.READ_ONLY, 0L, size);
            return fromBuffer(mapped);
        }
    }

    public static CompactValidWords fromPath(Path path) throws IOException {
        return fromFile(path.toFile());
    }

    public int wordCount() { return wordCount; }
    public int pageCount() { return pageCount; }
    public int pageWords() { return pageWords; }
    public int restart() { return restart; }

    public boolean contains(String word) {
        if (word == null || word.isEmpty() || pageCount == 0) return false;
        byte[] target = word.getBytes(StandardCharsets.UTF_8);

        int lo = 0;
        int hi = pageCount - 1;
        int page = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int pStart = pageBase + data.getInt(HEADER_BYTES + mid * 4);
            int pEnd = pageBase + data.getInt(HEADER_BYTES + (mid + 1) * 4);
            if (pStart + 2 > pEnd) return false;
            int fkLen = data.getShort(pStart) & 0xFFFF;
            if (pStart + 2 + fkLen > pEnd) return false;
            int cmp = compareBufferUnsigned(pStart + 2, fkLen, target);
            if (cmp == 0) return true;
            if (cmp < 0) {
                page = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        if (page < 0) return false;

        int pStart = pageBase + data.getInt(HEADER_BYTES + page * 4);
        int pEnd = pageBase + data.getInt(HEADER_BYTES + (page + 1) * 4);
        int fkLen = data.getShort(pStart) & 0xFFFF;
        int sizeOff = pStart + 2 + fkLen;
        if (sizeOff + 4 > pEnd) return false;
        int inflatedSize = data.getInt(sizeOff);
        int compOff = sizeOff + 4;
        int compLen = pEnd - compOff;
        if (inflatedSize < 4 || compLen < 0) return false;

        Scratch sc = scratch.get();
        byte[] comp = sc.ensureComp(compLen);
        ByteBuffer dup = data.duplicate();
        Buffer dupBuf = dup;
        dupBuf.position(compOff);
        dup.get(comp, 0, compLen);

        byte[] infl = sc.ensureInfl(inflatedSize);
        if (!inflateRaw(comp, compLen, infl, inflatedSize)) {
            return false;
        }

        int count = u16LE(infl, 0);
        int restarts = u16LE(infl, 2);
        if (count == 0) return false;
        int restartTableEnd = 4 + restarts * 2;
        if (restartTableEnd > inflatedSize) return false;

        int pos;
        int endPos;
        if (restarts > 0) {
            int rLo = 0;
            int rHi = restarts - 1;
            int block = -1;
            while (rLo <= rHi) {
                int mid = (rLo + rHi) >>> 1;
                int off = u16LE(infl, 4 + mid * 2);
                if (off + 2 > inflatedSize) return false;
                int sLen = infl[off + 1] & 0xFF;
                if (off + 2 + sLen > inflatedSize) return false;
                int cmp = compareUnsigned(infl, off + 2, sLen, target, 0, target.length);
                if (cmp == 0) return true;
                if (cmp < 0) {
                    block = mid;
                    rLo = mid + 1;
                } else {
                    rHi = mid - 1;
                }
            }
            if (block < 0) return false;
            pos = u16LE(infl, 4 + block * 2);
            endPos = (block + 1 < restarts) ? u16LE(infl, 4 + (block + 1) * 2) : inflatedSize;
            if (pos < restartTableEnd || endPos < pos || endPos > inflatedSize) return false;
        } else {
            pos = 4;
            endPos = inflatedSize;
        }

        byte[] cur = sc.keyBuf;
        int curLen = 0;
        int steps = 0;
        while (pos + 2 <= endPos && steps < count) {
            int prefix = infl[pos] & 0xFF;
            int suffixLen = infl[pos + 1] & 0xFF;
            pos += 2;
            if (pos + suffixLen > endPos || prefix > curLen) return false;
            int nextLen = prefix + suffixLen;
            if (nextLen > cur.length) {
                cur = sc.growKey(nextLen, curLen);
            }
            System.arraycopy(infl, pos, cur, prefix, suffixLen);
            pos += suffixLen;
            curLen = nextLen;
            steps++;
            int cmp = compareUnsigned(cur, 0, curLen, target, 0, target.length);
            if (cmp == 0) return true;
            if (cmp > 0) return false;
        }
        return false;
    }

    private static boolean inflateRaw(byte[] comp, int compLen, byte[] out, int expectedLen) {
        Inflater inflater = new Inflater(true);
        try {
            inflater.setInput(comp, 0, compLen);
            int off = 0;
            while (off < expectedLen && !inflater.finished()) {
                int n = inflater.inflate(out, off, expectedLen - off);
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) {
                        break;
                    }
                } else {
                    off += n;
                }
            }
            return off == expectedLen;
        } catch (DataFormatException e) {
            return false;
        } finally {
            inflater.end();
        }
    }

    private int compareBufferUnsigned(int bufOff, int bufLen, byte[] target) {
        int min = Math.min(bufLen, target.length);
        for (int i = 0; i < min; i++) {
            int ua = data.get(bufOff + i) & 0xFF;
            int ub = target[i] & 0xFF;
            if (ua != ub) return ua - ub;
        }
        return bufLen - target.length;
    }

    private static int compareUnsigned(byte[] a, int aOff, int aLen, byte[] b, int bOff, int bLen) {
        int min = Math.min(aLen, bLen);
        for (int i = 0; i < min; i++) {
            int ua = a[aOff + i] & 0xFF;
            int ub = b[bOff + i] & 0xFF;
            if (ua != ub) return ua - ub;
        }
        return aLen - bLen;
    }

    private static int u16LE(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    @Override
    public String toString() {
        return "CompactValidWords{words=" + wordCount + ", pages=" + pageCount
            + ", pageWords=" + pageWords + ", restart=" + restart + "}";
    }
}
