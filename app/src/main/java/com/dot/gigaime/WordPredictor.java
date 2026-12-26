package com.dot.gigaime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Manual, prefix-preserving completions. Never used by the automatic replacement decision. */
final class WordPredictor {
    private final TypingModel model;
    private final TrigramModel trigrams;

    WordPredictor(TypingModel model, TrigramModel trigrams) {
        this.model = model;
        this.trigrams = trigrams;
    }

    List<String> complete(String raw, String before, NextWordLexicon next, WordProfile profile,
                          WordTable builtIn, WordTable custom, WordTable added) {
        return complete(raw, before, next, profile, builtIn, custom, added, null);
    }

    List<String> complete(String raw, String before, NextWordLexicon next, WordProfile profile,
                          WordTable builtIn, WordTable custom, WordTable added,
                          RussianContinuationModel.Scores russian) {
        boolean ru = model.isRussian();
        if (TokenPolicy.shouldSkipToken(raw, before) || raw.length() < 2 || raw.length() >= WordLexicon.MAX)
            return Collections.emptyList();
        String prefix = raw.toLowerCase(Locale.ROOT);
        if (before == null) before = "";
        int lo = 0, hi = model.wordCount();
        int twoLo = 0, twoHi = 0;
        for (int i = 0; i < prefix.length(); i++) {
            int code = model.code(prefix.charAt(i));
            if (code == 0) return Collections.emptyList();
            long span = model.narrow(lo, hi, i, code);
            lo = (int) (span >>> 32);
            hi = (int) span;
            if (i == 1) {
                twoLo = lo;
                twoHi = hi;
            }
        }
        String[] previous = AutocorrectEngine.extractPreviousTwoWords(before, ru);
        int prev2 = model.indexOf(previous[0]), prev1 = model.indexOf(previous[1]);
        // The mapped lexicon is sorted by letter code. Score only the narrowed range,
        // delaying string creation and profile lookups until the shortlist is known.
        NextWordLexicon.History context = next == null ? null : next.history(before, before.length(),
            before.length() < NextWordLexicon.CONTEXT, ru, model);
        ContextModel network = context == null ? null : context.network;
        ContextModel.Query query = network == null ? null : network.prefixQuery(context.tokens);
        if (!ru || context == null || query == null || hi - lo < 2) russian = null;
        else if (russian == null) russian = next.russianScores(before, model);
        RussianContinuationModel.Refinement refined = russian == null ? null : russian.refine(model, twoLo, twoHi);
        int limit = 24;
        int[] ids = new int[limit];
        double[] costs = new double[limit];
        int n = 0;
        for (int i = lo; i < hi; i++) {
            if (model.length(i) <= prefix.length() || model.isBlocked(i)) continue;
            double cost = model.languageCost(prev2, prev1, i, trigrams);
            if (russian != null) {
                cost = russian.completionCost(i, model.length(i), model.unigramCost(i), cost, query.lift(i), refined);
            } else if (network != null) {
                double lift = query.lift(i);
                cost = .46 * cost + .54 * model.unigramCost(i) - .92 * lift;
            }
            if (n == limit && costs[n - 1] <= cost) continue;
            int pos = Math.min(n, limit - 1);
            while (pos > 0 && costs[pos - 1] > cost) {
                costs[pos] = costs[pos - 1];
                ids[pos] = ids[pos - 1];
                pos--;
            }
            costs[pos] = cost;
            ids[pos] = i;
            if (n < limit) n++;
        }
        RussianStyleModel.Prediction personal = ru && profile != null
            ? profile.prediction(model, previous[0], previous[1], prefix.length(), query, builtIn) : null;
        Choices choices = new Choices(raw, prefix, personal == null ? profile : null);
        String[] shortlist = new String[n];
        for (int i = 0; i < n; i++) {
            String word = model.text(ids[i]);
            shortlist[i] = word;
            // Spoken usage is useful for equal-looking inflections. A specific phrase
            // remains stronger than this small prior from the conversational dictionary.
            int frequency = builtIn.weightOf(word);
            double prior = (network == null ? .32 : russian == null ? .10 : .02) * Math.log((frequency + 30.0) / 1000.0);
            double cost = costs[i];
            if (network == null && !model.hasPair(prev1, ids[i])) cost = Math.round(cost * 2) * .5;
            if (context != null && context.row != null) {
                for (int j = 0; j < context.row.length; j++)
                    if (word.equalsIgnoreCase(context.row[j])) cost -= (russian == null ? 1.65 : .20) / (1 + j);
            }
            costs[i] = cost - prior;
            if (personal != null) personal.consider(costs[i]);
        }
        for (int i = 0; i < n; ++i) {
            double gain = personal == null ? 0 : personal.lift(shortlist[i], ids[i], costs[i], false);
            choices.offer(shortlist[i], costs[i] - gain);
        }
        choices.custom(custom);
        choices.custom(added);
        if (context != null && context.row != null) {
            for (int i = 0; i < context.row.length; i++) {
                String w = context.row[i].toLowerCase(Locale.ROOT);
                if (network == null || model.indexOf(w) < 0) choices.offer(w, 2.5 + .55 * i);
            }
        }
        if (profile != null) {
            // Recover confirmed words outside the 24 ordinary candidates.
            // Inside a phrase they must also fit the preceding text.
            String[] frequent = profile.completions(prefix, builtIn, custom, added);
            if (frequent != null) {
                double prior = profile.priorCost();
                for (String word : frequent) {
                    int id = model.indexOf(word);
                    // At the start of a message a saved, repeatedly confirmed
                    // spelling still competes on its own frequency. The neural
                    // shortlist can otherwise push a rare word out entirely.
                    if (personal != null && (before.isEmpty() || id < 0)) {
                        double literal = prior + (before.isEmpty() ? 0 : 1.4);
                        choices.offer(word, literal - profile.predictionBoost(word, id < 0 ? 16 : model.unigramCost(id)));
                        if (id < 0) continue;
                    }
                    if (personal != null && id >= lo && id < hi && !model.isBlocked(id)) {
                        boolean present = false;
                        for (int i = 0; i < n; ++i) if (ids[i] == id) present = true;
                        if (present) continue;
                        // Compare a recovered spelling on the same scale as the shortlist.
                        double cost = model.languageCost(prev2, prev1, id, trigrams);
                        if (russian != null) {
                            cost = russian.completionCost(id, word.length(), model.unigramCost(id), cost, query.lift(id), refined);
                        } else if (query != null) {
                            cost = .46 * cost + .54 * model.unigramCost(id) - .92 * query.lift(id);
                        }
                        cost -= (network == null ? .32 : russian == null ? .10 : .02)
                            * Math.log((builtIn.weightOf(word) + 30.0) / 1000.0);
                        choices.offer(word, cost - personal.lift(word, id, cost, true));
                        continue;
                    }
                    double lift = query == null || id < 0 ? 0 : Math.max(-2, Math.min(3, query.lift(id)));
                    double contextCost = before.isEmpty() ? 0 : 1.4 - .7 * lift;
                    choices.offer(word, prior + contextCost);
                }
            }
        }
        if (profile != null && previous[1] != null) {
            String phrase = previous[0] == null ? previous[1] : previous[0] + " " + previous[1];
            String[] learned = profile.predict(phrase, null, builtIn, custom, added);
            if (learned != null) for (int i = 0; i < learned.length; i++) choices.offer(learned[i], -10 + 3 * i);
        }
        return choices.result();
    }

    private final class Choices {
        final String raw, prefix;
        final WordProfile profile;
        final String[] words = new String[3];
        final double[] costs = new double[3];
        int size;

        Choices(String raw, String prefix, WordProfile profile) {
            this.raw = raw;
            this.prefix = prefix;
            this.profile = profile;
        }

        void offer(String word, double cost) {
            if (word.length() <= prefix.length() || !word.startsWith(prefix) || model.isBlocked(word)) return;
            // Avoid hashing an entire large imported dictionary for a common prefix.
            if (size == words.length && cost - 3 >= costs[words.length - 1]) return;
            if (profile != null) {
                int id = model.indexOf(word);
                cost -= profile.predictionBoost(word, id >= 0 ? model.unigramCost(id) : 16);
            }
            int position = 0;
            while (position < size && costs[position] <= cost) {
                if (words[position].equals(word)) return;
                position++;
            }
            if (position == words.length) return;
            int last = position;
            while (last < size && !words[last].equals(word)) last++;
            if (last == size && size < words.length) size++;
            last = Math.min(last, words.length - 1);
            System.arraycopy(words, position, words, position + 1, last - position);
            System.arraycopy(costs, position, costs, position + 1, last - position);
            words[position] = word;
            costs[position] = cost;
        }

        void custom(WordTable table) {
            if (table == null || table.isEmpty()) return;
            table.forPrefix(prefix, (word, weight) -> offer(word, 15.5 - .80 * Math.log1p(weight)));
        }

        List<String> result() {
            List<String> out = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                String word = words[i];
                out.add(raw + word.substring(raw.length()));
            }
            return out;
        }
    }
}
