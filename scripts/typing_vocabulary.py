"""Read the exact HXTM word order used to link local prediction and swipe weights."""

import hashlib
import math
import struct


def load_vocabulary(path):
    raw = path.read_bytes()
    n, _, size, alphabet = struct.unpack_from("<4I", raw, 8)
    letters = {raw[i + 4]: chr(struct.unpack_from("<I", raw, i)[0]) for i in range(28, 28 + alphabet * 8, 8)}
    offset = 28 + alphabet * 8
    starts = struct.unpack_from(f"<{n + 1}I", raw, offset)
    offset += (n + 1) * 4
    costs = raw[offset : offset + n]
    blob = raw[-size:]
    words = ["".join(letters[v] for v in blob[starts[i] : starts[i + 1]]) for i in range(n)]
    return words, costs, hashlib.sha256(raw).digest()[:16]


def swipe_prior(path, counts):
    """Use gesture counts where available, otherwise back off to measured text usage.

    Both swipe decoders fold ё into е. Combine their probability mass before
    scaling to the size of the gesture sample. No target labels from validation.
    """
    words, costs, fingerprint = load_vocabulary(path)
    sample_size = sum(counts.values())
    mass = {}
    for word, cost in zip(words, costs):
        key = word.replace("ё", "е")
        mass[key] = mass.get(key, 0.) + math.exp(-cost / 8.)
    scale = sample_size / sum(mass.values())
    prior = {word: p * scale for word, p in mass.items()}
    prior.update(counts)
    return words, prior, fingerprint
