#!/usr/bin/env python3
"""Package the gesture encoder, quantized training frequencies and supplementary spellings."""

import argparse
import collections
import json
import math
import re
import struct
import sys
import zlib
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from typing_vocabulary import swipe_prior


def encoder(path):
    # The trainer writes FP32 safetensors. No ML framework is needed for export.
    data = path.read_bytes()
    size = int.from_bytes(data[:8], "little")
    state = json.loads(data[8 : 8 + size])
    payload = memoryview(data)[8 + size :]
    parts = []

    def read(key, shape):
        meta = state[key]
        start, end = meta["data_offsets"]
        if meta["dtype"] != "F32" or tuple(meta["shape"]) != shape:
            raise ValueError(f"Unexpected tensor {key} in {path}")
        values = np.frombuffer(payload[start:end], dtype="<f4").reshape(shape)
        if not np.isfinite(values).all():
            raise ValueError(f"Nonfinite tensor {key}")
        return values

    def vector(key, *shape):
        parts.append(read(key, shape).tobytes())

    def panel(key, rows, *shape):
        values = read(key, (rows, *shape)).reshape(rows, -1)
        if rows % 16:
            values = np.pad(values, ((0, -rows % 16), (0, 0)))
        parts.append(values.reshape(-1, 16, values.shape[1]).transpose(0, 2, 1).tobytes())

    panel("stem", 64, 3, 56)
    vector("stemn", 64)
    panel("fold", 96, 128)
    vector("pos", 24, 96)
    for i in range(4):
        prefix = f"blocks.{i}."
        vector(prefix + "n1", 96)
        panel(prefix + "kqv", 288, 96)
        panel(prefix + "out", 96, 96)
        vector(prefix + "n2", 96)
        panel(prefix + "up", 192, 96)
        panel(prefix + "down", 96, 192)
    vector("last", 96)
    panel("frame", 66, 96)
    vector("frame_bias", 33)
    vector("embed", 33, 96)
    vector("position", 16, 96)
    for i in range(2):
        prefix = f"readout.{i}."
        vector(prefix + "n1", 96)
        panel(prefix + "kqv", 288, 96)
        panel(prefix + "out", 96, 96)
        vector(prefix + "nc", 96)
        panel(prefix + "ask", 96, 96)
        panel(prefix + "cross", 192, 96)
        panel(prefix + "answer", 96, 96)
        vector(prefix + "n2", 96)
        panel(prefix + "up", 192, 96)
        panel(prefix + "down", 96, 192)
    vector("final", 96)
    panel("spell", 33, 96)
    return b"".join(parts)


def key(word):
    # FNV-1a on lowercase Cyrillic code units. The low byte stores a log count.
    h = 14695981039346656037
    for letter in word.replace("ё", "е"):
        h = ((h ^ ord(letter)) * 1099511628211) & ((1 << 64) - 1)
    return (h if h < 1 << 63 else h - (1 << 64)) & ~255


def prepare(counts, sources):
    support = collections.Counter()
    for line in counts.read_text(encoding="utf-8").splitlines():
        word, n = line.split("\t")
        support[word.replace("ё", "е")] += int(n)
    # Admit only common short forms and forms already recognized elsewhere by
    # the keyboard. Laughter is a regular repetition on two letter keys.
    supplement = {}
    known = set()
    for line in sources.read_text(encoding="utf-8").splitlines():
        word, origin = line.split("\t")
        folded = word.replace("ё", "е")
        if origin == "swipe":
            known.add(folded)
            continue
        count = support[folded]
        if not re.fullmatch("[а-я]{2,18}", word) or re.fullmatch(r"(.)\1+", word):
            continue
        if origin == "other":
            if count < 100 or not re.fullmatch(r"а?(?:ха){2,4}х?", word):
                continue
        elif count < (100 if len(word) < 4 else 6):
            continue
        if origin == "valid" and len(word) < 4 and count < 250:
            continue
        if not re.search(r"(.)\1\1", word):
            supplement[word] = max(2, min(1100, round(10 * math.sqrt(count))))
    known.update(supplement)
    model = Path(__file__).resolve().parents[2] / "app/src/main/assets/typing/ru.hextm"
    _, frequencies, _ = swipe_prior(model, support)
    hashes = {}
    prior = []
    for word in sorted(known):
        h = key(word)
        if h in hashes:
            raise ValueError("Duplicate word signature")
        hashes[h] = word
        value = min(255, round(20 * math.log1p(frequencies.get(word, 0))))
        if value:
            prior.append(h | value)
    return sorted(prior), supplement


def quantize(weights):
    """Store 32 signed bytes and one FP32 scale per block. Expand once at load time."""
    flat = np.frombuffer(weights, dtype="<f4")
    values = np.pad(flat, (0, -len(flat) % 32)).reshape(-1, 32)
    blocks = np.empty(len(values), dtype=[("scale", "<f4"), ("values", "i1", 32)])
    scales = np.maximum(1e-10, np.max(np.abs(values), axis=1)) / 127
    blocks["scale"] = scales
    blocks["values"] = np.rint(values / scales[:, None]).clip(-127, 127).astype(np.int8)
    return blocks.tobytes()


def write(path, weights, prior, extra):
    words = bytearray()
    for word, count in sorted(extra.items()):
        text = word.encode("utf-8")
        words.extend(struct.pack(">H", len(text)) + text + struct.pack(">H", count))
    packed = quantize(weights)
    body = packed + struct.pack(f">{len(prior)}q", *prior) + words
    header = struct.pack(">4s5I", b"GRS2", len(body), zlib.crc32(body), len(packed), len(prior), len(extra))
    path.write_bytes(header + body)
    print("Network bytes", len(packed), "prior entries", len(prior), "additional words", len(extra))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkpoint", type=Path)
    parser.add_argument("counts", type=Path)
    parser.add_argument("vocabulary", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    write(args.output, encoder(args.checkpoint), *prepare(args.counts, args.vocabulary))


if __name__ == "__main__":
    main()
