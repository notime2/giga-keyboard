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
    private static final int LEGACY = 0x47575031, WITH_STYLE = 0x47575032;
    static final int TYPED = 1, PICKED = 2, ALTERNATIVE = 4;
    private static final int LIMIT = 4096;
    // Keep a probationary slot so a one-off word cannot evict three learned choices.
    private static final int PHRASE_SLOTS = 4;
    private static final float MIN_PHRASE_STRENGTH = .18f;
    private static final float MAX_COUNT = 20;
    private static final int UNDO_LIMIT = 256, UNDO_DAYS = 90;
    private final IntSupplier today;
    // A small, memory-only cache of confirmed word tags. Nothing from this
    // ring is written to disk or inspected with personalization disabled.
    private final long[] recent = new long[48];
    private int recentHead, recentCount;
    private final byte[] salt = new byte[16];
    private final MessageDigest digest;
    private final LinkedHashMap<Long, Entry> entries = new LinkedHashMap<>();
    private RussianStyleModel.State style;
    TypingModel styleTyping;
    ContextModel styleContext;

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

    synchronized void bindRussian(TypingModel model, ContextModel context) {
        if (styleTyping == model && styleContext == context) return;
        if (model == null || !model.isRussian() || context == null || context.style() == null
                || !context.matches(model)) return;
        if (style == null) style = new RussianStyleModel.State();
        styleTyping = model;
        styleContext = context;
    }

    synchronized void detachRussian(ContextModel context) {
        if (context == styleContext) {
            styleContext = null;
            styleTyping = null;
        }
    }

    synchronized int styleCount() { return style == null ? 0 : style.count(today.getAsInt()); }

    synchronized RussianStyleModel.Prediction prediction(TypingModel model, String before, String last, int prefix,
                                                       ContextModel.Query query, WordTable vocabulary) {
        if (styleContext == null || styleTyping != model || vocabulary == null || styleCount() < RussianStyleModel.MIN_WORDS) return null;
        return styleContext.style().new Prediction(this, style, today.getAsInt(), last, before, prefix, query, vocabulary);
    }

    // Materialize the few relevant slots once per request. Scoring a word
    // needs just one salted lookup, irrespective of how many contexts exist.
    static final class History {
        final Entry[] single, exact;
        History(Entry[] single, Entry[] exact) {
            this.single = single;
            this.exact = exact;
        }

        static float weight(Entry[] slots, long id, int day) {
            if (slots != null) for (Entry e : slots) {
                if (e == null || e.target != id) continue;
                float strength = e.strength(day);
                return 5 * strength / (1 - strength);
            }
            return 0;
        }
    }

    private Entry[] slots(String group) {
        Entry[] slots = new Entry[PHRASE_SLOTS];
        for (int i = 0; i < slots.length; i++) slots[i] = entries.get(slotKey(group, i));
        return slots;
    }

    History history(String last, String before) {
        if (last == null) return new History(null, null);
        Entry[] single = slots("b" + last);
        if (single[0] == null) single = slots("c" + last);
        return new History(single, before == null ? null : slots("c" + before + " " + last));
    }

    synchronized void fillEvidence(String word, History history, int now, float[] features) {
        long key = id("w" + word);
        Entry e = entries.get(key);
        if (e != null) {
            float s = e.strength(now);
            float weight = 5 * s / (1 - s);
            features[11] = 2 * s;
            features[12] = (float) Math.log1p(weight);
            features[13] = Math.min(1, weight * 3);
            int age = Math.max(0, now - e.day);
            features[14] = age > 30 ? 0 : (float) Math.pow(.5, age / 5.);
            if (e.day == now) {
                for (int i = 1; i <= recentCount; ++i) {
                    if (recent[(recentHead + recent.length - i) % recent.length] != key) continue;
                    features[15] = 1 - .01f * i;
                    features[16] = (float) Math.pow(.5, i / 6.);
                    break;
                }
                features[17] = 1;
            }
        }
        float pair = History.weight(history.single, key, now);
        float triple = History.weight(history.exact, key, now);
        features[18] = (float) Math.log1p(pair);
        features[19] = (float) Math.log1p(triple);
        features[20] = Math.min(1, pair * 4);
        features[21] = Math.min(1, triple * 4);
        if (word.length() >= 5) {
            float related = strength(familyKey(word));
            float total = 5 * related / (1 - related);
            float own = 5 * features[11] / (2 - features[11]);
            features[22] = (float) Math.log1p(Math.max(0, total - own));
        }
    }

    // Soft evidence for inflected and related forms. This key is never
    // resolved to a word and cannot introduce a new suggestion.
    private long familyKey(String word) {
        return id("m" + word.substring(0, 5).replace('ё', 'е'));
    }

    synchronized double priorCost() {
        // A word used twice in a small, specialized vocabulary is a stronger
        // preference than two occurrences in a large, diverse profile.
        return Math.log(220 + 1.5 * entries.size());
    }

    synchronized double predictionBoost(String word, double unigram) {
        if (entries.isEmpty()) return 0;
        long key = id("w" + word);
        Entry e = entries.get(key);
        if (e == null) return 0;
        int now = today.getAsInt();
        double strength = e.strength(now);
        if (strength < .08) return 0;
        double count = 5 * strength / (1 - strength);
        double expected = Math.exp(-unigram) * Math.max(500, entries.size());
        double boost = .36 * Math.log(count / (.42 + expected));
        if (e.day == now) {
            for (int i = 1; i <= recentCount; i++) {
                if (recent[(recentHead + recent.length - i) % recent.length] != key) continue;
                boost += .9 * (1 - .01 * i);
                break;
            }
        }
        return Math.min(3, Math.max(0, boost));
    }

    float swipeBonus(String winner, String challenger) {
        return swipeBonus(winner, challenger, null);
    }

    synchronized float explicitPreference(String winner, String challenger) {
        return entries.isEmpty() ? 0f : strength(pair("p", winner, challenger)) - strength(pair("p", challenger, winner));
    }

    synchronized float swipeBonus(String winner, String challenger, String previous) {
        if (entries.isEmpty()) return 0f;
        float frequency = affinity(challenger) - affinity(winner);
        float preference = explicitPreference(winner, challenger);
        float credit = .022f * frequency + .055f * preference;
        if (previous != null) {
            long a = id("w" + winner), b = id("w" + challenger);
            float local = phrasePreference(previous, a, b);
            int space = previous.lastIndexOf(' ');
            if (local == 0 && space >= 0) local = phrasePreference(previous.substring(space + 1), a, b);
            credit += .11f * local;
        }
        return Math.max(-.045f, Math.min(.045f, credit));
    }

    private float phrasePreference(String context, long winner, long challenger) {
        int now = today.getAsInt();
        float result = 0;
        for (int i = 0; i < PHRASE_SLOTS; i++) {
            Entry e = entries.get(slotKey("c" + context, i));
            if (e == null || (e.target != winner && e.target != challenger)) continue;
            float s = e.strength(now);
            if (s >= MIN_PHRASE_STRENGTH) result += e.target == winner ? -s : s;
        }
        return result;
    }

    // Slot zero uses the original context key so saved profiles need no migration.
    private long slotKey(String group, int slot) {
        return id(slot == 0 ? group : slot + "\0" + group);
    }

    synchronized void learn(String word, String previous, String rejected, int weight) {
        String lower = word.toLowerCase(Locale.ROOT);
        long wordId = id("w" + lower);
        float prior = strength(wordId);
        add(wordId, weight);
        recent[recentHead] = wordId;
        recentHead = (recentHead + 1) % recent.length;
        recentCount = Math.min(recent.length, recentCount + 1);
        if (rejected != null && !lower.equalsIgnoreCase(rejected)) {
            entries.remove(pair("p", lower, rejected));
            add(pair("p", rejected, lower), weight);
        }
        // A weighted pick is still only one occurrence. Reuse the word's entry
        // after another confirmed use. Keeping a prefix tag here (rather than a
        // fixed four-word bucket) lets a longer prefix find less common words.
        if (lower.length() >= 4 && prior >= .08f) {
            Entry wordEntry = entries.get(wordId);
            entries.put(wordId, new Entry(wordEntry.day, wordEntry.count, lower.hashCode(),
                id("f" + lower.substring(0, 2))));
        }
        if (previous != null && !previous.isEmpty()) remember("c" + previous, wordId, lower.hashCode());
        if (styleContext != null) {
            String last = previous == null ? null : previous.substring(previous.lastIndexOf(' ') + 1);
            if (last != null && !last.isEmpty()) remember("b" + last, wordId, lower.hashCode());
            int index = styleTyping.indexOf(lower);
            if (index >= 0) {
                if (lower.length() >= 5) add(familyKey(lower), weight);
                style.observe(styleContext, index, last == null ? -1 : styleTyping.indexOf(last),
                    today.getAsInt(), styleTyping.unigramCost(index) >= 7 ? Math.min(1f, 10 * prior / (1 - prior)) : 0f);
            }
        }
    }

    private void remember(String group, long wordId, int hint) {
        int now = today.getAsInt();
        int slot = 0;
        float weakest = Float.POSITIVE_INFINITY;
        float count = 1;
        for (int i = 0; i < PHRASE_SLOTS; i++) {
            Entry old = entries.get(slotKey(group, i));
            float s = old == null ? 0f : old.strength(now);
            if (old != null && old.target == wordId) {
                // A pick counts as one occurrence, however much it weighed as a word choice.
                count = Math.min(3f, 1 + 5f * s / (1 - s));
                slot = i;
                break;
            }
            if (s <= weakest) { slot = i; weakest = s; }
        }
        long first = slotKey(group, 0);
        Entry former = entries.get(first);
        if (slot != 0) {
            long displaced = slotKey(group, slot);
            if (former != null) update(displaced, former);
            else entries.remove(displaced);
        }
        update(first, new Entry(now, count, hint, wordId));
    }

    // Resolve only through today's dictionaries. Recheck the salted tag even
    // when several words have the same Java hash or the table was rebuilt.
    private int collect(String group, WordTable[] dictionaries, String[] choices, int n) {
        int now = today.getAsInt(), begin = n;
        float[] scores = new float[choices.length];
        for (int i = 0; i < PHRASE_SLOTS; i++) {
            Entry pick = entries.get(slotKey(group, i));
            if (pick == null) continue;
            float score = pick.strength(now);
            if (score < MIN_PHRASE_STRENGTH) continue;
            String word = lookup(pick.hint, pick.target, dictionaries);
            if (word == null || contains(choices, n, word)) continue;
            int pos = begin;
            while (pos < n && scores[pos] >= score) pos++;
            if (pos == choices.length) continue;
            int last = Math.min(choices.length - 1, n);
            System.arraycopy(choices, pos, choices, pos + 1, last - pos);
            System.arraycopy(scores, pos, scores, pos + 1, last - pos);
            scores[pos] = score;
            choices[pos] = word;
            if (n < choices.length) n++;
        }
        return n;
    }

    private static boolean contains(String[] words, int n, String word) {
        for (int i = 0; i < n; i++) if (word.equalsIgnoreCase(words[i])) return true;
        return false;
    }

    private String lookup(int hint, long target, WordTable[] dictionaries) {
        for (WordTable words : dictionaries) {
            if (words == null || words.isEmpty()) continue;
            int mask = words.keys.length - 1;
            for (int i = WordTable.mix(hint) & mask; words.keys[i] != null; i = (i + 1) & mask) {
                String w = words.keys[i];
                if (w.hashCode() == hint && id("w" + w) == target) return w;
            }
        }
        return null;
    }

    synchronized String[] completions(String prefix, WordTable... words) {
        if (entries.isEmpty() || prefix.length() < 2) return null;
        String group = "f" + prefix.substring(0, 2);
        long tag = id(group);
        int now = today.getAsInt(), n = 0;
        String[] result = new String[PHRASE_SLOTS];
        float[] scores = new float[result.length];
        // At most LIMIT entries, including unrelated prefixes, which take one
        // integer comparison. Resolve through the current dictionaries only.
        for (Map.Entry<Long, Entry> item : entries.entrySet()) {
            Entry e = item.getValue();
            if (e.target != tag) continue;
            float score = e.strength(now);
            if (score < MIN_PHRASE_STRENGTH) continue;
            String candidate = lookup(e.hint, item.getKey(), words);
            if (candidate == null || candidate.length() <= prefix.length() || !candidate.startsWith(prefix)) continue;
            int pos = 0;
            while (pos < n && scores[pos] > score) pos++;
            if (pos == result.length) continue;
            int last = Math.min(result.length - 1, n);
            System.arraycopy(result, pos, result, pos + 1, last - pos);
            System.arraycopy(scores, pos, scores, pos + 1, last - pos);
            result[pos] = candidate;
            scores[pos] = score;
            if (n < result.length) n++;
        }
        // 0.8.28 stored completions in separate slots under this tag.
        if (n < result.length && entries.containsKey(tag)) {
            String[] old = new String[PHRASE_SLOTS];
            int count = collect(group, words, old, 0);
            for (int i = 0; i < count && n < result.length; i++) {
                if (old[i].length() > prefix.length() && old[i].startsWith(prefix)
                        && !contains(result, n, old[i])) result[n++] = old[i];
            }
        }
        return n == 0 ? null : Arrays.copyOf(result, n);
    }

    String[] predict(String previous, String[] base, WordTable... words) {
        return continuations(previous, base, null, words);
    }

    synchronized String[] pairCandidates(String last, WordTable[] words) {
        String[] result = new String[PHRASE_SLOTS];
        int n = collect("b" + last, words, result, 0);
        return Arrays.copyOf(result, n);
    }

    synchronized String[] continuations(String previous, String[] base, TypingModel model, WordTable... words) {
        if (entries.isEmpty() || previous == null) return base;
        String[] result = new String[3];
        int n = collect("c" + previous, words, result, 0);
        int space = previous.lastIndexOf(' ');
        // An independently learned single word can fill an empty row. It
        // should not displace a specific two-word prediction from another phrase.
        if (n < result.length && space >= 0 && base == null)
            n = collect("c" + previous.substring(space + 1), words, result, n);
        // A couple of occurrences of a ubiquitous word (roughly two
        // per thousand tokens) say very little about a personal preference.
        // Such a word can still rank first through the language model.
        if (model != null && base != null && base.length >= 2 && n > 0) {
            int kept = 0;
            for (int i = 0; i < n; i++) {
                int id = model.indexOf(result[i]);
                if (id >= 0 && model.unigramCost(id) < 6.2 && !result[i].equalsIgnoreCase(base[0])) continue;
                result[kept++] = result[i];
            }
            n = kept;
        }
        if (n == 0) return base;
        // A short, ambiguous context may have several incompatible endings.
        // Leave the best stock word accessible even after two repeats.
        if (n == 1 && base != null && base.length >= 2 && !result[0].equalsIgnoreCase(base[0])) {
            long choice = id("w" + result[0]);
            int alternatives = 0, now = today.getAsInt();
            for (int i = 0; i < PHRASE_SLOTS; i++) {
                Entry other = entries.get(slotKey("c" + previous, i));
                if (other == null || other.target == choice || other.strength(now) < .12f) continue;
                String candidate = lookup(other.hint, other.target, words);
                if (candidate != null && (model == null || !model.isBlocked(candidate))) alternatives++;
            }
            if (alternatives >= 2 || (space < 0 && alternatives > 0)) {
                result[1] = result[0];
                result[0] = base[0];
                n++;
            }
        }
        if (base != null) for (String word : base) {
            if (n < result.length && !contains(result, n, word)) result[n++] = word;
        }
        return n == result.length ? result : Arrays.copyOf(result, n);
    }

    // Includes unknown misspellings and split/merged tokens. Only the digest of
    // the entire direction-specific pair is kept, never a new dictionary word.
    synchronized void reject(String from, String to) {
        entries.remove(id("a" + from));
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

    synchronized void accept(String from, String to) {
        if (from.equals(to)) return;
        undos.remove(pair("u", from, to));
        if (!russianToken(from) || !russianToken(to)) return;
        long key = id("a" + from), target = id("w" + to);
        Entry e = entries.get(key);
        int now = today.getAsInt();
        float count = e != null && e.target == target && e.strength(now) >= .08f ? Math.min(3, e.count + 1) : 1;
        update(key, new Entry(now, count, 0, target));
    }

    private static boolean russianToken(String word) {
        if (word.length() < 2 || word.length() > WordLexicon.MAX) return false;
        for (int i = 0; i < word.length(); ++i) {
            char c = Character.toLowerCase(word.charAt(i));
            if ((c < 'а' || c > 'я') && c != 'ё') return false;
        }
        return true;
    }

    synchronized float correctionStrength(String typed, String choice) {
        if (entries.isEmpty() || !russianToken(typed)) return 0;
        Entry e = entries.get(id("a" + typed));
        if (e == null || e.count < 2 || e.target != id("w" + choice)) return 0;
        float value = e.strength(today.getAsInt());
        return value < MIN_PHRASE_STRENGTH ? 0 : Math.min(.95f, 3 * value);
    }

    static void writeProfiles(DataOutputStream out, WordProfile[] profiles) throws IOException {
        WordProfile ru = profiles[0];
        out.writeInt(WITH_STYLE);
        ru.write(out);
        profiles[1].write(out);
        byte[] snapshot;
        synchronized (ru) {
            snapshot = ru.styleCount() > 0 ? ru.style.encode() : null;
        }
        if (snapshot != null) out.write(snapshot);
    }

    static WordProfile[] readProfiles(DataInputStream in, IntSupplier today) throws IOException {
        int magic = in.readInt();
        if (magic != LEGACY && magic != WITH_STYLE) throw new IOException("Unknown profile");
        WordProfile ru = read(in, today), en = read(in, today);
        if (magic == WITH_STYLE) {
            byte[] extension = new byte[RussianStyleModel.State.BYTES];
            int offset = 0;
            while (offset < extension.length) {
                int n = in.read(extension, offset, extension.length - offset);
                if (n <= 0) break;
                offset += n;
            }
            if (offset == extension.length) ru.style = RussianStyleModel.State.decode(extension, today.getAsInt());
        }
        if (in.read() != -1) throw new IOException("Trailing profile data");
        return new WordProfile[]{ru, en};
    }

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
