#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
MAIN="$ROOT/app/src/main"
"$ROOT/scripts/build-next.sh" host "$WORK"
javac --release 11 -encoding UTF-8 -d "$WORK" \
  "$MAIN"/java/com/dot/gigaime/{WordProfile,RussianStyleModel,RussianSwipeAdapter,GestureModel,RussianSwipeModel,PrefixBeam,WordPredictor,ContextModel,RussianContinuationModel,SwipeDecoder,SpaceRule,ShiftLatch,GlideMotion,SymbolPages,WordLexicon,WordTable,DictionaryBackup,ModelSpec,MicGesture,DeleteRule,LetterSymbols,NextWordLexicon,ThemePalette,CompactValidWords,TypingModel,TrigramModel,SpatialDecoder,TokenPolicy,RetroactiveRepair,AutocorrectEngine,TouchPlane,AdaptiveTouchModel,AdaptiveTouchLabels,AdaptiveSwipeModel,AdaptiveSwipeLabels}.java \
  "$MAIN/java/com/dot/gigaime/ClipboardHistory.java" "$MAIN/java/com/dot/gigaime/KeyLiftMotion.java" \
  "$ROOT"/tests/{TypingSmoke,GestureModelTest,PredictiveInputTest,WordProfileTest,PersonalSwipeTest,PersonalCorrectionTest,PersonalAdaptationTest}.java
java --enable-native-access=ALL-UNNAMED -Djava.library.path="$WORK" -cp "$WORK" com.dot.gigaime.TypingSmoke "$MAIN/assets/dictionaries" "$ROOT/tests/next-words-cases.tsv" "$MAIN/assets/typing"
