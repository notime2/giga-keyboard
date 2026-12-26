package com.dot.gigaime;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static com.dot.gigaime.TypingSmoke.*;

/** Real model, synthetic centered touches. The profile may break ties, never grant permission to edit. */
final class PersonalCorrectionTest {
    static void run(Path dictsDir, Path typingDir) throws Exception {
        AutocorrectEngine engine = new AutocorrectEngine(
            loadTypingModel(typingDir, true), TrigramModel.fromPath(typingDir.resolve("ru.hxtr")),
            loadTypingModel(typingDir, false), TrigramModel.fromPath(typingDir.resolve("en.hxtr")));
        SpatialDecoder.KeyGrid ruGrid = buildGrid(true);
        SpatialDecoder.KeyGrid enGrid = buildGrid(false);
        WordProfile ru = new WordProfile();
        WordProfile en = new WordProfile();
        List<SpatialDecoder.Tap> typo = centerTaps("должн", ruGrid, engine, true, false);
        AutocorrectEngine.SuggestionResult stock = engine.suggest("должн", typo, "", true, false);
        require("должен".equals(stock.primaryReplacement), "near tie stock replacement");
        require(stock.suggestions.equals(engine.suggest("должн", typo, "", true, null, null, false, ru).suggestions),
            "an empty profile is neutral");

        WordProfile pair = new WordProfile();
        pair.accept("должн", "должны");
        require("должен".equals(engine.suggest("должн", typo, "", true, null, null, false, pair).primaryReplacement),
            "one correction must not override a near tie");
        pair.accept("должн", "должны");
        require("должны".equals(engine.suggest("должн", typo, "", true, null, null, false, pair).primaryReplacement),
            "repeated explicit correction applies to that same typo");
        pair.reject("должн", "должны");
        require("должен".equals(engine.suggest("должн", typo, "", true, null, null, false, pair).primaryReplacement),
            "undo withdraws the correction preference");

        for (int i = 0; i < 10; i++) {
            ru.learn("должны", null, null, 2);
            ru.learn("вернись", null, null, 2);
            en.learn("woman", null, null, 2);
            en.learn("witch", null, null, 2);
        }
        AutocorrectEngine.SuggestionResult personal = engine.suggest("Должн", typo, "", true, null, null, false, ru);
        require(personal.willReplaceOnSpace && "Должны".equals(personal.primaryReplacement)
                && personal.suggestions.equals(List.of("Должны", "Должн", "Должен")),
            "RU close replacements keep case, original and previous winner");
        AutocorrectEngine.BoundaryDecision committed = engine.decideOnBoundary(
            "Должн", typo, "", true, null, null, false, typo, ru);
        require(personal.primaryReplacement.equals(committed.replacement) && committed.baselineConfirmed,
            "a matching adaptive baseline confirms the same personalized alternative");
        require(!engine.decideOnBoundary("Должн", typo, "", true, null, null, false,
                centerTaps("домик", ruGrid, engine, true, false), ru).baselineConfirmed,
            "personalization cannot bypass an adaptive baseline veto");
        require(engine.suggest("Должн", typo, "Я ", true, null, null, false, ru).primaryReplacement == null,
            "proper name guard remains in effect");
        require(engine.suggest("должн", typo, "https://", true, null, null, false, ru).suggestions.isEmpty(),
            "technical contexts still skipped");
        WordTable dictionary = WordTable.ofStrings(Set.of("должн"));
        require(engine.suggest("должн", typo, "", true, dictionary, null, false, ru).primaryReplacement == null,
            "explicit personal words stay protected");
        List<SpatialDecoder.Tap> nearMiss = centerTaps("верниь", ruGrid, engine, true, false);
        require(!engine.suggest("верниь", nearMiss, "", true, null, null, false, ru).willReplaceOnSpace,
            "frequency must not turn a below-threshold typo into an automatic edit");

        List<SpatialDecoder.Tap> known = centerTaps("with", enGrid, engine, false, false);
        require(engine.suggest("with", known, "", false, false).suggestions.equals(List.of("with", "width", "witch")),
            "known word stock order");
        AutocorrectEngine.SuggestionResult reordered = engine.suggest("with", known, "", false, null, null, false, en);
        require(!reordered.willReplaceOnSpace && reordered.suggestions.equals(List.of("with", "witch", "width")),
            "manual suggestions may reorder next to a valid word, leaving it untouched");
        List<SpatialDecoder.Tap> english = centerTaps("womn", enGrid, engine, false, false);
        require("woman".equals(engine.suggest("womn", english, "", false, null, null, false, en).primaryReplacement),
            "English near tie follows local usage");
        engine.suppress("womn", "woman");
        require(!"woman".equals(engine.suggest("womn", english, "", false, null, null, false, en).primaryReplacement),
            "session veto beats profile bonus");
        engine.clearSuppressions();

        ru.reject("должн", "должны");
        ru.reject("должн", "должны");
        AutocorrectEngine.SuggestionResult stopped = engine.suggest("должн", typo, "", true, null, null, false, ru);
        require(!stopped.willReplaceOnSpace && stopped.suggestions.contains("должны"),
            "repeated undo keeps typing literal and allows manual acceptance");
        require(engine.decideOnBoundary("должн", typo, "", true, null, null, false, null, ru).replacement == null,
            "boundary respects the same undo as live suggestions");
        require("должен".equals(engine.suggest("должн", typo, "", true, null, null, false, null).primaryReplacement),
            "switching off restores stock choice");
        en.reject("laterMary", "later Mary");
        en.reject("laterMary", "later Mary");
        require(!engine.suggest("laterMary", null, "", false, null, null, false, en).willReplaceOnSpace,
            "shifted split respects undo");
        System.out.println("Personal corrections: RU/EN ties, guards, adaptive baseline and undo passed");
    }
}
