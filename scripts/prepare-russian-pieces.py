#!/usr/bin/env python3
"""Link Russian words to their first two ruGPT tokens. No training or downloads."""
import argparse
import hashlib
import itertools
import math
import struct
import zlib
from pathlib import Path

from typing_vocabulary import load_vocabulary

TYPING = Path(__file__).resolve().parents[1] / "app/src/main/assets/typing"


def tokenizer(model):
    magic, length, checksum, meta = struct.unpack_from("<4s3I", model)
    if magic != b"GRN1" or length != len(model) - 16 or zlib.crc32(model[16:]) != checksum:
        raise ValueError("Invalid ru.next")
    size, _, tokens, pairs = struct.unpack_from("<4I", model, 32)
    alphabet = struct.unpack_from("<256H", model, 48)
    rows = struct.unpack_from(f"<{tokens}H", model, 560)
    start = 560 + 2 * tokens
    if start + pairs * 6 > 16 + meta:
        raise ValueError("Invalid ru.next token table")
    merges = {(a, b): k for a, b, k in struct.iter_unpack("<3H", model[start:start + 6 * pairs])}

    def encode(word):
        # A word follows a space, independently of the letters already typed.
        seq = [alphabet[c] for c in (" " + word).encode()]
        while len(seq) > 1:
            rank = min(merges.get(p, 65535) for p in itertools.pairwise(seq))
            if rank == 65535:
                break
            result = []
            j = 0
            while j < len(seq):
                if j + 1 < len(seq) and merges.get((seq[j], seq[j + 1])) == rank:
                    result.append(rank)
                    j += 2
                else:
                    result.append(seq[j])
                    j += 1
            seq = result
        ids = [rows[t] for t in seq]
        if max(ids) >= size:
            raise ValueError("Unsupported dictionary token")
        return ids

    # A leading space or punctuation completes the previous word. Hyphens
    # inside Russian words remain continuations.
    initial = {token: byte for byte, token in enumerate(alphabet)}
    for (a, _), token in merges.items():
        initial[token] = initial[a]
    boundary = bytearray(size)
    for token, row in enumerate(rows):
        if row < size:
            boundary[row] = initial.get(token) in (32, 44, 58, 59, 226)
    return encode, boundary


def build(typing):
    words, costs, fingerprint = load_vocabulary(typing / "ru.hextm")
    model = (typing / "ru.next").read_bytes()
    if model[16:32] != fingerprint:
        raise ValueError("Vocabulary mismatch between ru.hextm and ru.next")
    encode, boundary = tokenizer(model)
    first, second = [], []
    mass = [0.] * len(boundary)
    pairs = {}
    for word, cost in zip(words, costs):
        pieces = encode(word)
        first.append(pieces[0])
        second.append(pieces[1] if len(pieces) > 1 else 65535)
        p = math.exp(-cost / 8.)
        mass[pieces[0]] += p
        key = (pieces[0], second[-1])
        pairs[key] = pairs.get(key, 0.) + p
    # Within each unresolved token group, distribute probability according
    # to the unigram frequency. Costs are in eighths of a natural log unit.
    shares = bytes(
        min(255, max(0, round(cost + 8. * math.log(mass[token])))) for token, cost in zip(first, costs)
    )
    remaining = bytes(
        min(255, max(0, round(cost + 8. * math.log(pairs[a, b])))) for a, b, cost in zip(first, second, costs)
    )
    body = fingerprint + model[8:12] + struct.pack("<I", len(words))
    body += struct.pack(f"<{len(first)}H", *first) + struct.pack(f"<{len(second)}H", *second)
    body += shares + remaining + boundary
    return struct.pack("<4sII", b"GRP1", len(body), zlib.crc32(body)) + body


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--typing", type=Path, default=TYPING)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    target = args.typing / "ru.pieces"
    data = build(args.typing)
    if args.check:
        if data != target.read_bytes():
            raise SystemExit("ru.pieces is out of sync")
    else:
        target.write_bytes(data)
    print(hashlib.sha256(data).hexdigest(), target.name)
