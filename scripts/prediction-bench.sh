#!/usr/bin/env bash
# Optional: ./scripts/prediction-bench.sh ru path/to/independent-sentences.tsv
set -euo pipefail
cd "$(dirname "$0")/.."
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
"./scripts/build-next.sh" host "$WORK"
javac --release 11 -encoding UTF-8 -d "$WORK" \
    app/src/main/java/com/dot/gigaime/{WordPredictor,NextWordLexicon,ContextModel,RussianContinuationModel,WordProfile,RussianStyleModel,GestureModel,RussianSwipeModel,PrefixBeam,SwipeDecoder,WordLexicon,WordTable,CompactValidWords,TypingModel,TrigramModel,SpatialDecoder,TokenPolicy,RetroactiveRepair,AutocorrectEngine}.java \
    tests/PredictionBench.java
if (( $# >= 2 )); then
    java --enable-native-access=ALL-UNNAMED -Djava.library.path="$WORK" -cp "$WORK" com.dot.gigaime.PredictionBench "$@"
else
    for lang in ru en; do
        java --enable-native-access=ALL-UNNAMED -Djava.library.path="$WORK" -cp "$WORK" com.dot.gigaime.PredictionBench "$lang" "tests/typing-gate/$lang"{,-modern}-heldout.tsv.gz
    done
fi
