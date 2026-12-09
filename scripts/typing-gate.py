#!/usr/bin/env python3
"""Compile and run tests/TypingGate.java against built RU + EN typing models."""
import os
import shutil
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
        "SwipeDecoder",
        "WordLexicon",
        "WordTable",
        "CompactValidWords",
        "TypingModel",
        "TrigramModel",
        "SpatialDecoder",
        "TokenPolicy",
        "RetroactiveRepair",
        "AutocorrectEngine",
    )
] + [ROOT / "tests" / "TypingGate.java"]


def main() -> int:
    env = os.environ.copy()
    if Path("/opt/homebrew/opt/openjdk/bin/javac").exists():
        env["PATH"] = "/opt/homebrew/opt/openjdk/bin:" + env.get("PATH", "")

    with tempfile.TemporaryDirectory(prefix="typing-gate-") as work:
        cmd_compile = [
            "javac", "--release", "11", "-encoding", "UTF-8", "-d", work,
            *[str(p) for p in SOURCES],
        ]
        subprocess.run(cmd_compile, check=True, env=env)
        cmd_run = [
            "java", "-cp", work, "com.dot.gigaime.TypingGate",
            str(MAIN / "assets" / "typing"),
            str(MAIN / "assets" / "dictionaries"),
            str(ROOT / "tests" / "typing-gate"),
        ]
        res = subprocess.run(cmd_run, env=env)
        return res.returncode


if __name__ == "__main__":
    sys.exit(main())
