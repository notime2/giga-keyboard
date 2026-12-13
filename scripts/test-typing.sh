#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
MAIN="$ROOT/app/src/main"
javac --release 11 -encoding UTF-8 -d "$WORK" \
  "$MAIN"/java/com/dot/gigaime/{WordProfile,SwipeDecoder,SpaceRule,ShiftLatch,GlideMotion,SymbolPages,WordLexicon,WordTable,DictionaryBackup,ModelSpec,MicGesture,DeleteRule,LetterSymbols,NextWordLexicon,ThemePalette,CompactValidWords,TypingModel,TrigramModel,SpatialDecoder,TokenPolicy,RetroactiveRepair,AutocorrectEngine,TouchPlane,AdaptiveTouchModel,AdaptiveTouchLabels,AdaptiveSwipeModel,AdaptiveSwipeLabels}.java \
  "$MAIN/java/com/dot/gigaime/ClipboardHistory.java" "$ROOT"/tests/{TypingSmoke,WordProfileTest,PersonalSwipeTest,PersonalCorrectionTest}.java
java -cp "$WORK" com.dot.gigaime.TypingSmoke "$MAIN/assets/dictionaries" "$ROOT/tests/next-words-cases.tsv" "$MAIN/assets/typing"
