#!/usr/bin/env python3
"""Compile and run tests/TypingGate.java against built RU + EN typing models."""
import argparse
import json
import os
import subprocess
import sys
import tempfile
from itertools import zip_longest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MAIN = ROOT / "app" / "src" / "main"
JAVA_DIR = MAIN / "java" / "com" / "dot" / "gigaime"

SOURCES = [
    JAVA_DIR / f"{name}.java"
    for name in (
        "WordProfile",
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


def prepare_neuroswipe(directory: Path, output: Path) -> None:
    """Convert the original public validation strokes using each recorded keyboard's geometry."""
    layouts = {}
    with (directory / "valid.jsonl").open(encoding="utf-8") as traces, \
            (directory / "valid.ref").open(encoding="utf-8") as targets, \
            output.open("w", encoding="utf-8") as out:
        for line, target in zip_longest(traces, targets):
            if line is None or target is None:
                raise ValueError("valid.jsonl and valid.ref have different lengths")
            curve = json.loads(line)["curve"]
            grid = curve["grid"]
            scale = 10.0 / grid["width"]
            centers = []
            for key in grid["keys"]:
                ch = key.get("label") or ""
                if len(ch) == 1 and ("а" <= ch <= "я" or ch == "ё"):
                    box = key["hitbox"]
                    centers.append((ch, (box["x"] + box["w"] / 2) * scale, (box["y"] + box["h"] / 2) * scale))
            layout = tuple(sorted(centers))
            if layout not in layouts:
                layouts[layout] = len(layouts)
                print("G", layouts[layout], *(v for key in layout for v in key), sep="\t", file=out)
            if len(curve["x"]) != len(curve["y"]):
                raise ValueError("Stroke has different numbers of x and y coordinates")
            points = (v * scale for pair in zip(curve["x"], curve["y"]) for v in pair)
            print("W", layouts[layout], target.strip(), *points, sep="\t", file=out)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--neuroswipe", type=Path, metavar="DIR",
                        help="Measure the Russian decoder on NeuroSwipe valid.jsonl and valid.ref")
    args = parser.parse_args()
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
        if args.neuroswipe is not None:
            replay = Path(work) / "recorded-swipes.tsv"
            prepare_neuroswipe(args.neuroswipe, replay)
            cmd_run.append(str(replay))
        res = subprocess.run(cmd_run, env=env)
        return res.returncode


if __name__ == "__main__":
    sys.exit(main())
