#!/usr/bin/env python3
"""Build a training set from a local NeuroSwipe archive, without reading validation answers."""

import argparse
import collections
import hashlib
import struct
import subprocess
import tempfile
import zipfile
from pathlib import Path

import orjson

HERE = Path(__file__).resolve().parent
PROJECT = HERE.parents[1]
ARCHIVE_SHA256 = "2e65d7a28ec737f208d2553c24e062d64ab1c71173c2609d0d3878f123b37521"


def split(i):
    if i < 50_000:
        return "dev"
    if 1_000_000 <= i < 1_050_000:
        return "hold"
    if 1_050_000 <= i < 1_200_000:
        return "ranking"
    return "train"


class Packer:
    def __init__(self):
        self.layouts = {}
        self.formats = {}

    def record(self, line, index):
        # The exact archive is checked first. Avoid parsing the entire list of
        # key hitboxes six million times. Both layouts have fixed geometry.
        pos = line.index(b',"grid":')
        layout = line[pos + 8 : -3]
        if layout not in self.layouts:
            name = orjson.loads(line)["curve"]["grid"]["grid_name"]
            self.layouts[layout] = ("default", "extra").index(name)
        board = self.layouts[layout]
        row = orjson.loads(line[:pos] + b"}}")
        curve = row["curve"]
        x, y, t = curve["x"], curve["y"], curve["t"]
        n = len(x)
        if n != len(y) or n != len(t) or n > 65535:
            raise ValueError(f"Malformed stroke at row {index}")
        if n not in self.formats:
            self.formats[n] = struct.Struct(f"<{2 * n}h{n}i")
        points = self.formats[n].pack(*x, *y, *t)
        key = hashlib.blake2b(points, digest_size=12, salt=bytes([board])).digest()
        label = row.get("word", "").lower().encode()
        record = struct.pack("<IHBB", index, n, board, len(label)) + label + points
        return record, key


def pack(archive, folder):
    with archive.open("rb") as src:
        if hashlib.file_digest(src, "sha256").hexdigest() != ARCHIVE_SHA256:
            raise ValueError("Unexpected NeuroSwipe data.zip")
    blocked = set()
    sizes = collections.Counter()
    duplicates = collections.Counter()
    packer = Packer()
    with zipfile.ZipFile(archive) as z:
        with z.open("valid.jsonl") as stream:
            for i, line in enumerate(stream):
                _, key = packer.record(line, i)
                blocked.add(key)
                sizes["valid"] += 1
        # Reserve the original development prefix, the independent holdout,
        # and a separate split for fitting the word ranking coefficients.
        with z.open("train.jsonl") as stream, (folder / "dev.raw").open("wb") as target:
            for i, line in enumerate(stream):
                if i >= 1_200_000:
                    break
                group = split(i)
                if group == "train":
                    continue
                record, key = packer.record(line, i)
                if key in blocked:
                    duplicates[group] += 1
                    continue
                blocked.add(key)
                sizes[group] += 1
                if group == "dev":
                    target.write(record)
        with z.open("train.jsonl") as stream, (folder / "train.raw").open("wb") as target:
            for i, line in enumerate(stream):
                if split(i) != "train":
                    continue
                record, key = packer.record(line, i)
                if key in blocked:
                    duplicates["train"] += 1
                    continue
                target.write(record)
                sizes["train"] += 1
    print("Partition sizes", dict(sizes), "excluded duplicates", dict(duplicates), flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=output) as temp:
        tmp = Path(temp)
        pack(args.archive, tmp)
        subprocess.run(
            ["c++", "-std=c++17", "-O3", "-march=native", HERE / "samples.cpp", "-o", tmp / "samples"],
            check=True,
        )
        for group in ("dev", "train"):
            subprocess.run(
                [
                    tmp / "samples",
                    tmp / f"{group}.raw",
                    output / f"{group}.xyt",
                    "1" if group == "train" else "0",
                ],
                check=True,
            )
        subprocess.run(
            [
                "javac",
                "--release",
                "11",
                "-encoding",
                "UTF-8",
                "-sourcepath",
                "app/src/main/java",
                "-d",
                tmp,
                HERE / "SwipeTrainingVocabulary.java",
            ],
            cwd=PROJECT,
            check=True,
        )
        subprocess.run(
            [
                "java",
                "-cp",
                tmp,
                "com.dot.gigaime.SwipeTrainingVocabulary",
                output / "train.xyt.freq",
                output / "vocabulary.tsv",
            ],
            cwd=PROJECT,
            check=True,
        )


if __name__ == "__main__":
    main()
