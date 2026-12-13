package com.dot.gigaime;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.IntSupplier;

/**
 * One language. Only the IME supplies confirmed, known words. No strings survive
 * in the profile. A dictionary hash is a lookup hint, not an anonymity guarantee.
 * The UI and decoder worker can query the same profile.
 */
final class WordProfile {
    static final int TYPED = 1, PICKED = 2, ALTERNATIVE = 4;
    private static final int LIMIT = 4096;
    private static final float MAX_COUNT = 20;
    private static final int UNDO_LIMIT = 256, UNDO_DAYS = 90;
    private final IntSupplier today;
    private final byte[] salt = new byte[16];
    private final MessageDigest digest;
    private final LinkedHashMap<Long, Entry> entries = new LinkedHashMap<>();

    // Ordinary typing must not evict a recently learned veto.
    private final LinkedHashMap<Long, Entry> undos = new LinkedHashMap<>();

    private static final class Entry {
        final int day, hint;
        final float count;
        final long target;
        Entry(int day, float count, int hint, long target) {
            this.day = day;
            this.count = count;
            this.hint = hint;
            this.target = target;
        }
        float strength(int now) {
            return count / (count + 5f) * (float) Math.pow(.5, Math.max(0, now - day) / 30.0);
        }
    }

    static int day() { return (int) (System.currentTimeMillis() / 86400000L); }
    WordProfile() { this(WordProfile::day); }
    WordProfile(IntSupplier today) {
        this.today = today;
        new SecureRandom().nextBytes(salt);
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    private long id(String text) {
        digest.update(salt);
        return ByteBuffer.wrap(digest.digest(text.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8))).getLong();
    }

    private long pair(String kind, String first, String second) {
        return id(kind + first + '\0' + second);
    }

    private void update(long key, Entry value) {
        entries.remove(key);
        if (entries.size() >= LIMIT) entries.remove(entries.keySet().iterator().next());
        entries.put(key, value);
    }

    private float strength(long key) {
        Entry e = entries.get(key);
        return e == null ? 0f : e.strength(today.getAsInt());
    }

    private void add(long key, int weight) {
        float s = strength(key);
        // Cap the stored evidence as well as the bonus. Even a saturated word
        // loses half its influence after 30 unused days.
        float count = Math.min(MAX_COUNT, 5f * s / (1f - s) + weight);
        update(key, new Entry(today.getAsInt(), count, 0, 0));
    }

    synchronized float affinity(String word) {
        return entries.isEmpty() || word == null ? 0f : strength(id("w" + word));
    }

    synchronized float swipeBonus(String winner, String challenger) {
        if (entries.isEmpty()) return 0f;
        float frequency = affinity(challenger) - affinity(winner);
        float preference = strength(pair("p", winner, challenger)) - strength(pair("p", challenger, winner));
        float credit = .022f * frequency + .055f * preference;
        return Math.max(-.045f, Math.min(.045f, credit));
    }

    synchronized void learn(String word, String previous, String rejected, int weight) {
        String lower = word.toLowerCase(Locale.ROOT);
        long wordId = id("w" + lower);
        add(wordId, weight);
        if (rejected != null && !lower.equalsIgnoreCase(rejected)) {
            entries.remove(pair("p", lower, rejected));
            add(pair("p", rejected, lower), weight);
        }
        if (previous == null || previous.isEmpty()) return;
        // A continuation needs two independent uses. At most two contrary uses
        // cancel the old lead, irrespective of how often it was seen before.
        long key = id("c" + previous);
        Entry old = entries.get(key);
        int now = today.getAsInt();
        if (old != null && old.strength(now) >= .12f) {
            if (old.target == wordId) {
                update(key, new Entry(now, Math.min(3, old.count + 1), old.hint, wordId));
                return;
            }
            if (old.count > 1) {
                update(key, new Entry(old.day, old.count - 1, old.hint, old.target));
                return;
            }
        }
        update(key, new Entry(now, 1, lower.hashCode(), wordId));
    }

    // Only resolve through today's dictionary. Recheck the salted tag even
    // when several words have the same Java hash or the table was rebuilt.
    private String continuation(String previous, WordTable[] dictionaries) {
        Entry pick = entries.get(id("c" + previous));
        if (pick == null || pick.strength(today.getAsInt()) < .18f) return null;
        for (WordTable words : dictionaries) {
            if (words.isEmpty()) continue;
            String word = lookup(pick, words);
            if (word != null) return word;
        }
        return null;
    }

    private String lookup(Entry pick, WordTable words) {
        int mask = words.keys.length - 1;
        for (int i = WordTable.mix(pick.hint) & mask; words.keys[i] != null; i = (i + 1) & mask) {
            String w = words.keys[i];
            if (w.hashCode() == pick.hint && id("w" + w) == pick.target) return w;
        }
        return null;
    }

    synchronized String[] predict(String previous, String[] base, WordTable... words) {
        if (entries.isEmpty() || previous == null) return base;
        String choice = continuation(previous, words);
        int space = previous.lastIndexOf(' ');
        if (choice == null && space >= 0) choice = continuation(previous.substring(space + 1), words);
        if (choice == null) {
            if (base == null || base.length < 2) return base;
            // Small boost within the existing row. Never insert an unrelated favorite.
            float best = affinity(base[0]);
            for (int i = 1; i < base.length; i++) {
                float score = affinity(base[i]) - .32f * i;
                if (score > best) { choice = base[i]; best = score; }
            }
        }
        if (choice == null || (base != null && base.length > 0 && choice.equals(base[0]))) return base;
        String[] result = new String[3];
        result[0] = choice;
        int n = 1;
        if (base != null) for (String w : base)
            if (n < 3 && !choice.equals(w)) result[n++] = w;
        return Arrays.copyOf(result, n);
    }

    // Includes unknown misspellings and split/merged tokens. Only the digest of
    // the entire direction-specific pair is kept, never a new dictionary word.
    synchronized void reject(String from, String to) {
        long key = pair("u", from, to);
        Entry old = undos.remove(key);
        int now = today.getAsInt();
        int n = old != null && now - old.day < UNDO_DAYS ? 2 : 1;
        if (undos.size() >= UNDO_LIMIT) undos.remove(undos.keySet().iterator().next());
        undos.put(key, new Entry(now, n, 0, 0));
    }

    synchronized boolean suppressed(String from, String to) {
        if (undos.isEmpty() || from == null || to == null) return false;
        Entry e = undos.get(pair("u", from, to));
        return e != null && e.count >= 2 && today.getAsInt() - e.day < UNDO_DAYS;
    }

    synchronized void accept(String from, String to) { if (!from.equals(to)) undos.remove(pair("u", from, to)); }

    void write(DataOutputStream out) throws IOException {
        Map<Long, Entry> counts, vetoes;
        synchronized (this) {
            counts = new LinkedHashMap<>(entries);
            vetoes = new LinkedHashMap<>(undos);
        }
        out.write(salt);
        writeTable(out, counts);
        writeTable(out, vetoes);
    }

    private static void writeTable(DataOutputStream out, Map<Long, Entry> snapshot) throws IOException {
        out.writeInt(snapshot.size());
        for (Map.Entry<Long, Entry> row : snapshot.entrySet()) {
            Entry e = row.getValue();
            out.writeLong(row.getKey());
            out.writeInt(e.day);
            out.writeFloat(e.count);
            out.writeInt(e.hint);
            out.writeLong(e.target);
        }
    }

    static WordProfile read(DataInputStream in, IntSupplier today) throws IOException {
        WordProfile profile = new WordProfile(today);
        in.readFully(profile.salt);
        profile.readTable(in, profile.entries, LIMIT, 270);
        profile.readTable(in, profile.undos, UNDO_LIMIT, UNDO_DAYS);
        return profile;
    }

    private void readTable(DataInputStream in, Map<Long, Entry> table, int limit, int lifetime) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > limit) throw new IOException("Bad profile size");
        int now = today.getAsInt();
        for (int i = 0; i < n; i++) {
            long key = in.readLong();
            Entry e = new Entry(in.readInt(), in.readFloat(), in.readInt(), in.readLong());
            if (!(e.count > 0 && e.count <= MAX_COUNT) || e.day < 0) throw new IOException("Bad counter");
            if (e.day <= now + 1 && now - e.day < lifetime) table.put(key, e);
        }
    }
}
