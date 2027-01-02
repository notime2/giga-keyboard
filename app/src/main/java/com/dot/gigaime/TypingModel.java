package com.dot.gigaime;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java reader for HXTM v3 binary typing models (lexicon + unigrams + bigrams)
 * plus optional attached CompactValidWords, CapitalsTable, NeverSuggest, and UnambiguousYo tables.
 * Zero android.* dependencies; immutable and thread-safe.
 */
public final class TypingModel {
    public static final int MAGIC = 0x4D545848; // "HXTM" little-endian
    public static final int VERSION = 3;
    public static final double COST_SCALE = 0.125;
    public static final double BACKOFF_PENALTY = 0.92;
    private static final int HEADER_BYTES = 28;
    private static final int BMP_FAST_LIMIT = 1280; // covers ASCII + full Cyrillic U+0400..U+04FF

    /** Sorted UTF-8 {@code word\tpercent\n} table binary-searched directly in its ByteBuffer. */
    public static final class CapitalsTable {
        private final ByteBuffer data;

        private CapitalsTable(ByteBuffer buffer) {
            this.data = sliceUtf8NoBom(buffer);
        }

        public static CapitalsTable fromBuffer(ByteBuffer buffer) {
            return new CapitalsTable(buffer);
        }

        public static CapitalsTable fromBytes(byte[] bytes) {
            return new CapitalsTable(ByteBuffer.wrap(bytes == null ? new byte[0] : bytes));
        }

        public static CapitalsTable fromFile(File file) throws IOException {
            return new CapitalsTable(mapFile(file));
        }

        public static CapitalsTable fromPath(Path path) throws IOException {
            return fromFile(path.toFile());
        }

        public int capitalPercent(String lower) {
            if (lower == null || lower.isEmpty() || data.limit() == 0) return 0;
            byte[] keyBytes = lower.getBytes(StandardCharsets.UTF_8);
            long span = findTsvValueSpan(data, keyBytes);
            if (span < 0L) return 0;
            int start = (int) (span >>> 32);
            int end = (int) span;
            int val = 0;
            boolean any = false;
            for (int i = start; i < end; i++) {
                int b = data.get(i) & 0xFF;
                if (b >= '0' && b <= '9') {
                    val = val * 10 + (b - '0');
                    if (val > 100) val = 100;
                    any = true;
                } else if (b != ' ') {
                    break;
                }
            }
            return any ? val : 0;
        }
    }

    /** Language-filtered blocklist parsed from {@code never-suggest.tsv} (supports lang\tkind\tword, lang\tword, or word). */
    public static final class NeverSuggest {
        private final Set<String> words;
        private final Set<String> profanity;

        private NeverSuggest(Set<String> words) {
            this(words, Collections.emptySet());
        }

        private NeverSuggest(Set<String> words, Set<String> profanity) {
            this.words = Collections.unmodifiableSet(words);
            this.profanity = Collections.unmodifiableSet(profanity);
        }

        public static NeverSuggest of(Set<String> words) {
            Set<String> copy = new HashSet<>();
            if (words != null) {
                for (String w : words) {
                    if (w != null && !w.isEmpty()) {
                        copy.add(w.toLowerCase(Locale.ROOT));
                    }
                }
            }
            return new NeverSuggest(copy);
        }

        public static NeverSuggest fromInputStream(InputStream in, String language) throws IOException {
            String lang = language == null ? "" : language.toLowerCase(Locale.ROOT);
            Set<String> set = new HashSet<>();
            Set<String> swear = new HashSet<>();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                boolean first = true;
                while ((line = br.readLine()) != null) {
                    if (first) {
                        first = false;
                        if (!line.isEmpty() && line.charAt(0) == '\uFEFF') {
                            line = line.substring(1);
                        }
                    }
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.charAt(0) == '#') continue;
                    int tab = trimmed.indexOf('\t');
                    String word;
                    boolean optional = false;
                    if (tab >= 0) {
                        String col0 = trimmed.substring(0, tab).trim().toLowerCase(Locale.ROOT);
                        if ("*".equals(col0) || "ru".equals(col0) || "en".equals(col0)
                                || (!lang.isEmpty() && col0.length() == 2)) {
                            if (!"*".equals(col0) && !lang.isEmpty() && !lang.equals(col0)) continue;
                            int tab2 = trimmed.indexOf('\t', tab + 1);
                            if (tab2 >= 0) {
                                optional = "swear".equals(trimmed.substring(tab + 1, tab2).trim());
                                int tab3 = trimmed.indexOf('\t', tab2 + 1);
                                word = (tab3 >= 0 ? trimmed.substring(tab2 + 1, tab3) : trimmed.substring(tab2 + 1)).trim();
                            } else {
                                word = trimmed.substring(tab + 1).trim();
                            }
                        } else {
                            word = col0;
                        }
                    } else {
                        word = trimmed;
                    }
                    if (!word.isEmpty()) {
                        (optional ? swear : set).add(word.toLowerCase(Locale.ROOT));
                    }
                }
            }
            swear.removeAll(set);
            set.addAll(swear);
            return new NeverSuggest(set, swear);
        }

        public static NeverSuggest fromBuffer(ByteBuffer buffer, String language) throws IOException {
            if (buffer == null) return new NeverSuggest(Collections.emptySet());
            ByteBuffer dup = buffer.slice().asReadOnlyBuffer();
            byte[] bytes = new byte[dup.limit()];
            dup.get(bytes);
            return fromInputStream(new ByteArrayInputStream(bytes), language);
        }

        public static NeverSuggest fromFile(File file, String language) throws IOException {
            return fromBuffer(mapFile(file), language);
        }

        public static NeverSuggest fromPath(Path path, String language) throws IOException {
            return fromFile(path.toFile(), language);
        }

        public boolean isBlocked(String lower) {
            return lower != null && words.contains(lower);
        }

        boolean isBlocked(String lower, boolean filterProfanity) {
            return isBlocked(lower) && (filterProfanity || !profanity.contains(lower));
        }

        public int size() {
            return words.size();
        }

        BitSet indexFor(TypingModel model) {
            if (words.isEmpty() || model.wordCount() == 0) return null;
            BitSet bits = new BitSet(model.wordCount());
            for (String w : words) {
                int idx = model.indexOf(w);
                if (idx >= 0) bits.set(idx);
            }
            return bits;
        }
    }

    /** Sorted UTF-8 {@code plain\tyoForm\n} table binary-searched directly in its ByteBuffer. */
    public static final class UnambiguousYo {
        private final ByteBuffer data;

        private UnambiguousYo(ByteBuffer buffer) {
            this.data = sliceUtf8NoBom(buffer);
        }

        public static UnambiguousYo fromBuffer(ByteBuffer buffer) {
            return new UnambiguousYo(buffer);
        }

        public static UnambiguousYo fromBytes(byte[] bytes) {
            return new UnambiguousYo(ByteBuffer.wrap(bytes == null ? new byte[0] : bytes));
        }

        public static UnambiguousYo fromFile(File file) throws IOException {
            return new UnambiguousYo(mapFile(file));
        }

        public static UnambiguousYo fromPath(Path path) throws IOException {
            return fromFile(path.toFile());
        }

        public String restore(String lower) {
            if (lower == null || lower.isEmpty() || data.limit() == 0 || lower.indexOf('е') < 0) {
                return null;
            }
            byte[] keyBytes = lower.getBytes(StandardCharsets.UTF_8);
            long span = findTsvValueSpan(data, keyBytes);
            if (span < 0L) return null;
            int start = (int) (span >>> 32);
            int end = (int) span;
            int len = end - start;
            if (len <= 0) return null;
            byte[] out = new byte[len];
            for (int i = 0; i < len; i++) {
                out[i] = data.get(start + i);
            }
            return new String(out, StandardCharsets.UTF_8);
        }
    }

    private final ByteBuffer data;
    private final int wordCount;
    private final int pairCount;
    private final int blobBytes;
    private final int alphabet;
    private final String language;
    private final boolean russian;
    private final int joinCode;

    private final char[] codeToChar;
    private final int[] codeToBase;
    private final int[] codeToFlags;
    private final int[] bmpCharToCode;
    private final Map<Character, Integer> extraCharToCode;

    private final int startsOff;
    private final int uniOff;
    private final int rowsOff;
    private final int secondsOff;
    private final int biOff;
    private final int blobOff;
    private final double maxUnigramCost;
    private final double oovCost;
    final int[] commonSwipeIds;

    private volatile byte[] cachedSha256Prefix16;

    private final CompactValidWords validWords;
    private final CapitalsTable capitals;
    private final NeverSuggest neverSuggest;
    private final BitSet blockedBits;
    private final UnambiguousYo unambiguousYo;

    private TypingModel(ByteBuffer buffer) {
        if (buffer == null) {
            throw new IllegalArgumentException("HXTM buffer must not be null");
        }
        ByteBuffer ro = buffer.slice().asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
        int limit = ro.limit();
        if (limit < HEADER_BYTES) {
            throw new IllegalArgumentException("HXTM buffer too small: " + limit);
        }
        int magic = ro.getInt(0);
        if (magic != MAGIC) {
            throw new IllegalArgumentException("Bad HXTM magic: 0x" + Integer.toHexString(magic));
        }
        int version = ro.getInt(4);
        if (version != VERSION) {
            throw new IllegalArgumentException("Unsupported HXTM version: " + version);
        }
        int wc = ro.getInt(8);
        int pc = ro.getInt(12);
        int bb = ro.getInt(16);
        int alpha = ro.getInt(20);
        if (wc < 0 || pc < 0 || bb < 0 || alpha < 1 || alpha > 255) {
            throw new IllegalArgumentException(
                "Invalid HXTM header: words=" + wc + ", pairs=" + pc + ", blob=" + bb + ", alphabet=" + alpha);
        }

        StringBuilder langSb = new StringBuilder(4);
        for (int i = 0; i < 4; i++) {
            int b = ro.get(24 + i) & 0xFF;
            if (b == 0) break;
            if (b > ' ') langSb.append((char) b);
        }
        String lang = langSb.toString().toLowerCase(Locale.ROOT);

        long startsL = HEADER_BYTES + 8L * alpha;
        long uniL = startsL + 4L * (wc + 1L);
        long rowsL = (uniL + wc + 3L) & ~3L;
        long secondsL = rowsL + 4L * (wc + 1L);
        long biL = secondsL + 4L * pc;
        long blobL = biL + pc;
        long endL = blobL + bb;
        if (endL != limit) {
            throw new IllegalArgumentException(
                "HXTM size mismatch: expected " + endL + " bytes, got " + limit);
        }

        char[] c2ch = new char[alpha + 1];
        int[] c2base = new int[alpha + 1];
        int[] c2flags = new int[alpha + 1];
        int[] bmp = new int[BMP_FAST_LIMIT];
        Map<Character, Integer> extra = null;
        for (int i = 0; i < alpha; i++) {
            int off = HEADER_BYTES + i * 8;
            int cp = ro.getInt(off);
            int code = ro.get(off + 4) & 0xFF;
            int base = ro.get(off + 5) & 0xFF;
            int fl = ro.getShort(off + 6) & 0xFFFF;
            if (code < 1 || code > alpha || base < 1 || base > alpha || cp < 0 || cp > 0xFFFF) {
                throw new IllegalArgumentException("Invalid HXTM alphabet entry at " + i);
            }
            char ch = (char) cp;
            c2ch[code] = ch;
            c2base[code] = base;
            c2flags[code] = fl;
            if (cp < BMP_FAST_LIMIT) {
                bmp[cp] = code;
            } else {
                if (extra == null) extra = new HashMap<>();
                extra.put(ch, code);
            }
        }

        int sOff = (int) startsL;
        int uOff = (int) uniL;
        int rOff = (int) rowsL;
        int secOff = (int) secondsL;
        int bOff = (int) biL;
        int blOff = (int) blobL;

        if (ro.getInt(sOff) != 0 || ro.getInt(sOff + wc * 4) != bb) {
            throw new IllegalArgumentException("Invalid HXTM starts table bounds");
        }
        if (ro.getInt(rOff) != 0 || ro.getInt(rOff + wc * 4) != pc) {
            throw new IllegalArgumentException("Invalid HXTM rows table bounds");
        }

        int maxUniByte = 0;
        int[] frequencies = new int[256];
        int[] common = new int["ru".equals(lang) ? Math.min(wc, 4096) : 0];
        int commonSize = 0;
        for (int i = 0; i < wc; i++) {
            int u = ro.get(uOff + i) & 0xFF;
            frequencies[u]++;
            if (u > maxUniByte) maxUniByte = u;
            if (u <= 80 && commonSize < common.length) common[commonSize++] = i;
        }
        commonSwipeIds = java.util.Arrays.copyOf(common, commonSize);

        this.data = ro;
        this.wordCount = wc;
        this.pairCount = pc;
        this.blobBytes = bb;
        this.alphabet = alpha;
        this.language = lang;
        this.russian = "ru".equals(lang);
        this.codeToChar = c2ch;
        this.codeToBase = c2base;
        this.codeToFlags = c2flags;
        this.bmpCharToCode = bmp;
        this.extraCharToCode = extra;
        this.joinCode = this.russian ? code('-') : code('\'');
        this.startsOff = sOff;
        this.uniOff = uOff;
        this.rowsOff = rOff;
        this.secondsOff = secOff;
        this.biOff = bOff;
        this.blobOff = blOff;
        this.maxUnigramCost = maxUniByte * COST_SCALE;
        // A handful of newly observed spellings can have a single occurrence.
        // Calibrate unknown-word edits on the 98th percentile instead of the
        // rarest entry, without changing any individual dictionary weight.
        int tail = wc / 50;
        int cutoff = maxUniByte;
        while (cutoff > 0 && tail >= frequencies[cutoff]) tail -= frequencies[cutoff--];
        this.oovCost = Math.min(24.0, Math.max(20.0, cutoff * COST_SCALE + 4.0));
        this.validWords = null;
        this.capitals = null;
        this.neverSuggest = null;
        this.blockedBits = null;
        this.unambiguousYo = null;
    }

    private TypingModel(TypingModel base,
                        CompactValidWords validWords,
                        CapitalsTable capitals,
                        NeverSuggest neverSuggest,
                        UnambiguousYo unambiguousYo) {
        this.data = base.data;
        this.wordCount = base.wordCount;
        this.pairCount = base.pairCount;
        this.blobBytes = base.blobBytes;
        this.alphabet = base.alphabet;
        this.language = base.language;
        this.russian = base.russian;
        this.joinCode = base.joinCode;
        this.codeToChar = base.codeToChar;
        this.codeToBase = base.codeToBase;
        this.codeToFlags = base.codeToFlags;
        this.bmpCharToCode = base.bmpCharToCode;
        this.extraCharToCode = base.extraCharToCode;
        this.startsOff = base.startsOff;
        this.uniOff = base.uniOff;
        this.rowsOff = base.rowsOff;
        this.secondsOff = base.secondsOff;
        this.biOff = base.biOff;
        this.blobOff = base.blobOff;
        this.maxUnigramCost = base.maxUnigramCost;
        this.oovCost = base.oovCost;
        this.commonSwipeIds = base.commonSwipeIds;
        this.cachedSha256Prefix16 = base.cachedSha256Prefix16;
        this.validWords = validWords;
        this.capitals = capitals;
        this.neverSuggest = neverSuggest;
        this.blockedBits = neverSuggest != null ? neverSuggest.indexFor(this) : null;
        this.unambiguousYo = unambiguousYo;
    }

    public static TypingModel fromBuffer(ByteBuffer buffer) {
        return new TypingModel(buffer);
    }

    public static TypingModel fromFile(File file) throws IOException {
        return fromBuffer(mapFile(file));
    }

    public static TypingModel fromPath(Path path) throws IOException {
        return fromFile(path.toFile());
    }

    public TypingModel withTables(CompactValidWords validWords,
                                  CapitalsTable capitals,
                                  NeverSuggest neverSuggest,
                                  UnambiguousYo unambiguousYo) {
        return new TypingModel(this, validWords, capitals, neverSuggest, unambiguousYo);
    }

    // Change only the exclusion set. Both views use identical word IDs and costs.
    TypingModel withoutProfanityFilter() {
        if (neverSuggest == null || neverSuggest.profanity.isEmpty()) return this;
        Set<String> permanent = new HashSet<>(neverSuggest.words);
        permanent.removeAll(neverSuggest.profanity);
        return withTables(validWords, capitals, new NeverSuggest(permanent), unambiguousYo);
    }

    public boolean isRussian() { return russian; }
    public String language() { return language; }
    public int wordCount() { return wordCount; }
    public int pairCount() { return pairCount; }
    public int alphabet() { return alphabet; }
    public int joinCode() { return joinCode; }
    public double maxUnigramCost() { return maxUnigramCost; }

    /** OOV unigram cost calibrated against this model's vocabulary scale. */
    public double oovUnigramCost() {
        return oovCost;
    }

    public CompactValidWords validWords() { return validWords; }
    public CapitalsTable capitals() { return capitals; }
    public NeverSuggest neverSuggest() { return neverSuggest; }
    public UnambiguousYo unambiguousYo() { return unambiguousYo; }

    public int code(char c) {
        if (c < BMP_FAST_LIMIT) return bmpCharToCode[c];
        if (extraCharToCode == null) return 0;
        Integer v = extraCharToCode.get(c);
        return v == null ? 0 : v.intValue();
    }

    public char character(int code) {
        return (code >= 1 && code <= alphabet) ? codeToChar[code] : 0;
    }

    public int baseCode(int code) {
        return (code >= 1 && code <= alphabet) ? codeToBase[code] : 0;
    }

    public int flags(int code) {
        return (code >= 1 && code <= alphabet) ? codeToFlags[code] : 0;
    }

    public int length(int word) {
        int s = data.getInt(startsOff + word * 4);
        int e = data.getInt(startsOff + (word + 1) * 4);
        return e - s;
    }

    public int byteAt(int word, int depth) {
        int s = data.getInt(startsOff + word * 4);
        int e = data.getInt(startsOff + (word + 1) * 4);
        if (depth < 0 || s + depth >= e) return 0;
        return data.get(blobOff + s + depth) & 0xFF;
    }

    char letterAt(int word, int depth) {
        return codeToChar[byteAt(word, depth)];
    }

    public String text(int word) {
        int s = data.getInt(startsOff + word * 4);
        int e = data.getInt(startsOff + (word + 1) * 4);
        int len = e - s;
        char[] out = new char[len];
        for (int i = 0; i < len; i++) {
            out[i] = codeToChar[data.get(blobOff + s + i) & 0xFF];
        }
        return new String(out);
    }

    public int indexOf(String word) {
        if (word == null || word.isEmpty() || wordCount == 0) return -1;
        int lo = 0;
        int hi = wordCount;
        int len = word.length();
        for (int i = 0; i < len; i++) {
            int c = code(word.charAt(i));
            if (c == 0) return -1;
            long range = narrow(lo, hi, i, c);
            if (range == 0L) return -1;
            lo = (int) (range >>> 32);
            hi = (int) range;
        }
        return length(lo) == len ? lo : -1;
    }

    /**
     * Narrows prefix range {@code [lo, hi)} at {@code depth} to words having {@code code}.
     * Returns {@code ((long) nlo << 32) | (nhi & 0xFFFFFFFFL)}, or {@code 0L} if empty.
     */
    public long narrow(int lo, int hi, int depth, int code) {
        if (lo >= hi || code <= 0 || code > alphabet) return 0L;
        int l = lo;
        int r = hi;
        while (l < r) {
            int mid = (l + r) >>> 1;
            if (byteAt(mid, depth) < code) l = mid + 1;
            else r = mid;
        }
        int nlo = l;
        if (nlo >= hi || byteAt(nlo, depth) != code) return 0L;
        r = hi;
        while (l < r) {
            int mid = (l + r) >>> 1;
            if (byteAt(mid, depth) <= code) l = mid + 1;
            else r = mid;
        }
        int nhi = l;
        return (((long) nlo) << 32) | (nhi & 0xFFFFFFFFL);
    }

    /** Returns the unique word index in {@code [lo, hi)} of exact length {@code depth}, or -1. */
    public int exactWord(int lo, int hi, int depth) {
        return (lo < hi && length(lo) == depth) ? lo : -1;
    }

    /** Fast upper bound for enumerating distinct child codes at {@code depth} in {@code [from, hi)}. */
    int upperBoundAtDepth(int from, int hi, int depth, int code) {
        if (from >= hi || byteAt(from, depth) != code) return from;
        int l = from + 1;
        int r = hi;
        while (l < r) {
            int mid = (l + r) >>> 1;
            if (byteAt(mid, depth) <= code) l = mid + 1;
            else r = mid;
        }
        return l;
    }

    public int frequencyCost(int word) {
        return data.get(uniOff + word) & 0xFF;
    }

    public double unigramCost(int word) {
        return (data.get(uniOff + word) & 0xFF) * COST_SCALE;
    }

    public int pairIndex(int prev, int word) {
        if (prev < 0 || prev >= wordCount || word < 0 || word >= wordCount || pairCount == 0) {
            return -1;
        }
        int lo = data.getInt(rowsOff + prev * 4);
        int hi = data.getInt(rowsOff + (prev + 1) * 4) - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            int v = data.getInt(secondsOff + mid * 4);
            if (v == word) return mid;
            if (v < word) lo = mid + 1;
            else hi = mid - 1;
        }
        return -1;
    }

    public double pairCost(int prev, int word) {
        int idx = pairIndex(prev, word);
        return idx >= 0 ? (data.get(biOff + idx) & 0xFF) * COST_SCALE : -1.0;
    }

    public boolean hasPair(int prev, int word) {
        return pairIndex(prev, word) >= 0;
    }

    /** Stupid-backoff bigram cost: unigram if {@code prev < 0}, else {@code min(0.92 + uni, pair)}. */
    public double languageCost(int prev, int word) {
        double uni = unigramCost(word);
        if (prev < 0 || prev >= wordCount) return uni;
        double backoff = BACKOFF_PENALTY + uni;
        double pair = pairCost(prev, word);
        return pair >= 0.0 ? Math.min(backoff, pair) : backoff;
    }

    /**
     * Stupid-backoff trigram cost using {@code trigrams} when {@code prev2 >= 0 && prev1 >= 0}.
     */
    public double languageCost(int prev2, int prev1, int word, TrigramModel trigrams) {
        double bi = languageCost(prev1, word);
        if (trigrams == null || prev2 < 0 || prev1 < 0) return bi;
        double backoff = BACKOFF_PENALTY + bi;
        double tri = trigrams.trigramCost(this, prev2, prev1, word);
        return tri >= 0.0 ? Math.min(backoff, tri) : backoff;
    }

    public boolean isKnownWord(String lower) {
        if (lower == null || lower.isEmpty()) return false;
        return indexOf(lower) >= 0 || (validWords != null && validWords.contains(lower));
    }

    public int capitalPercent(String lower) {
        return capitals != null ? capitals.capitalPercent(lower) : 0;
    }

    public boolean isBlocked(String lower) {
        return neverSuggest != null && neverSuggest.isBlocked(lower);
    }

    public boolean isBlocked(int wordIdx) {
        return blockedBits != null && wordIdx >= 0 && blockedBits.get(wordIdx);
    }

    public String restoreUnambiguousYo(String lower) {
        return unambiguousYo != null ? unambiguousYo.restore(lower) : null;
    }

    public byte[] sha256Prefix16() {
        byte[] prefix = cachedSha256Prefix16;
        if (prefix == null) {
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                ByteBuffer dup = data.duplicate();
                Buffer dupBuf = dup;
                dupBuf.position(0);
                byte[] chunk = new byte[8192];
                while (dup.hasRemaining()) {
                    int n = Math.min(chunk.length, dup.remaining());
                    dup.get(chunk, 0, n);
                    md.update(chunk, 0, n);
                }
                byte[] digest = md.digest();
                prefix = new byte[16];
                System.arraycopy(digest, 0, prefix, 0, 16);
                cachedSha256Prefix16 = prefix;
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 unavailable", e);
            }
        }
        return prefix.clone();
    }

    static ByteBuffer mapFile(File file) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r");
             FileChannel ch = raf.getChannel()) {
            long size = ch.size();
            if (size == 0L) return ByteBuffer.allocate(0).asReadOnlyBuffer();
            if (size > Integer.MAX_VALUE) {
                throw new IOException("File too large to map: " + size);
            }
            MappedByteBuffer mapped = ch.map(FileChannel.MapMode.READ_ONLY, 0L, size);
            return mapped;
        }
    }

    private static ByteBuffer sliceUtf8NoBom(ByteBuffer buffer) {
        if (buffer == null) return ByteBuffer.allocate(0).asReadOnlyBuffer();
        ByteBuffer ro = buffer.slice().asReadOnlyBuffer();
        if (ro.limit() >= 3
                && (ro.get(0) & 0xFF) == 0xEF
                && (ro.get(1) & 0xFF) == 0xBB
                && (ro.get(2) & 0xFF) == 0xBF) {
            Buffer b = ro;
            b.position(3);
            ro = ro.slice().asReadOnlyBuffer();
        }
        return ro;
    }

    /**
     * Binary-searches a sorted UTF-8 {@code key\tvalue\n} ByteBuffer by unsigned-byte key order.
     * Returns {@code ((long) valStart << 32) | (valEnd & 0xFFFFFFFFL)}, or {@code -1L} if absent.
     */
    private static long findTsvValueSpan(ByteBuffer buf, byte[] keyBytes) {
        int lo = 0;
        int hi = buf.limit();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            int lineStart = mid;
            while (lineStart > lo && buf.get(lineStart - 1) != '\n') lineStart--;
            int lineEnd = mid;
            while (lineEnd < hi && buf.get(lineEnd) != '\n') lineEnd++;
            int contentEnd = lineEnd;
            if (contentEnd > lineStart && buf.get(contentEnd - 1) == '\r') contentEnd--;
            int tab = lineStart;
            while (tab < contentEnd && buf.get(tab) != '\t') tab++;
            int cmp = compareBufferUnsigned(buf, lineStart, tab - lineStart, keyBytes);
            if (cmp == 0) {
                if (tab >= contentEnd) return -1L;
                return (((long) (tab + 1)) << 32) | (contentEnd & 0xFFFFFFFFL);
            }
            if (cmp < 0) {
                lo = lineEnd < hi ? lineEnd + 1 : hi;
            } else {
                hi = lineStart;
            }
        }
        return -1L;
    }

    private static int compareBufferUnsigned(ByteBuffer buf, int off, int len, byte[] target) {
        int min = Math.min(len, target.length);
        for (int i = 0; i < min; i++) {
            int ua = buf.get(off + i) & 0xFF;
            int ub = target[i] & 0xFF;
            if (ua != ub) return ua - ub;
        }
        return len - target.length;
    }
}
