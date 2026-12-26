#!/usr/bin/env python3
"""Compile and run tests/SwipeAdaptiveBench.java on held-out RU + EN swipe corpora."""
import os
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MAIN = ROOT / "app" / "src" / "main"
JAVA_DIR = MAIN / "java" / "com" / "dot" / "gigaime"

SOURCES = [
    JAVA_DIR / f"{name}.java"
    for name in (
        "WordProfile",
        "RussianStyleModel",
        "RussianSwipeAdapter",
        "GestureModel",
        "RussianSwipeModel",
        "PrefixBeam",
        "ContextModel",
        "RussianContinuationModel",
        "NextWordLexicon",
        "SwipeDecoder",
        "WordLexicon",
        "WordTable",
        "CompactValidWords",
        "TypingModel",
        "TrigramModel",
        "TouchPlane",
        "AdaptiveTouchModel",
        "AdaptiveSwipeModel",
        "AdaptiveSwipeLabels",
    )
] + [ROOT / "tests" / "SwipeAdaptiveBench.java"]


def main() -> int:
    env = os.environ.copy()
    if Path("/opt/homebrew/opt/openjdk/bin/javac").exists():
        env["PATH"] = "/opt/homebrew/opt/openjdk/bin:" + env.get("PATH", "")

    json_out = sys.argv[1] if len(sys.argv) > 1 else ""
    with tempfile.TemporaryDirectory(prefix="swipe-adaptive-bench-") as work:
        cmd_compile = [
            "javac", "--release", "11", "-Xlint:all", "-encoding", "UTF-8", "-d", work,
            *[str(p) for p in SOURCES],
        ]
        subprocess.run(cmd_compile, check=True, env=env)
        subprocess.run([str(ROOT / "scripts/build-next.sh"), "host", work], check=True, env=env)
        cmd_run = [
            "java", "--enable-native-access=ALL-UNNAMED", "-Djava.library.path=" + work,
            "-cp", work, "com.dot.gigaime.SwipeAdaptiveBench",
            str(MAIN / "assets" / "typing"),
            str(MAIN / "assets" / "dictionaries"),
            str(ROOT / "tests" / "typing-gate"),
        ]
        if json_out:
            cmd_run.append(json_out)
        res = subprocess.run(cmd_run, env=env, check=False)
        return res.returncode


if __name__ == "__main__":
    sys.exit(main())
