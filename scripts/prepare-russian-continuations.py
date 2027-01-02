#!/usr/bin/env python3
"""Build GRN1 for after-space suggestions, entirely offline from pinned public inputs.

Python 3.12, numpy, torch, tokenizers. See TYPING_QUALITY_0.8.30.md for source
links, environment, protocol and checks. No editor data or user dictionary.
"""

import argparse
import hashlib
import json
import os
import re
import runpy
import struct
import zlib
from pathlib import Path

os.environ.setdefault("VECLIB_MAXIMUM_THREADS", "3")

import numpy as np
import torch
from tokenizers import Tokenizer, models, pre_tokenizers

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
REVISION = "a9307e696cd3c5b7f953ff4cb19d76a4d81821d5"
DIGESTS = {
    # https://huggingface.co/ai-forever/rugpt3small_based_on_gpt2 at REVISION
    "pytorch_model.bin": "0d2a4a387b0430654bb1f6813436bd31f8e10a06e18ea0e5c41b33120b78458e",
    "vocab.json": "5c53f37e3f21b1adc676bcb276d76f4bc20d2a58a2b118096072939fc94f4bb8",
    "merges.txt": "bd05ba8658a199897510cd84cd98ec1424c812259db6e03319c33a5bfcac2b90",
    "rus-ru_web-public_2019_1M-sentences.txt": "ae922003421a399546574882a486bc24ca9fe2b5750da3cbdb6e5adb4038a0f5",
}
GROUP = 64
WIDTH = 768
LAYERS = 12
HISTORY = 20


def checked(source):
    with source.open("rb") as f:
        actual = hashlib.file_digest(f, "sha256").hexdigest()
    if actual != DIGESTS[source.name]:
        raise ValueError(f"Unexpected source {source.name}: {actual}")


def calibration(model_dir, web):
    """Fixed sample for estimating quantization error, independent of validation and test corpora."""
    tokenizer = Tokenizer(models.BPE.from_file(str(model_dir / "vocab.json"), str(model_dir / "merges.txt")))
    tokenizer.pre_tokenizer = pre_tokenizers.ByteLevel(add_prefix_space=False)
    sample, seen = [], set()
    with web.open(encoding="utf-8") as source:
        for i, line in enumerate(source):
            if i < 130000:
                continue
            text = line.rstrip().split("\t", 1)[1]
            if not 30 <= len(text) <= 125 or not re.fullmatch("[А-Яа-яёЁ ,:;?!—.–-]+", text):
                continue
            key = " ".join(re.findall(r"[а-яё]+(?:-[а-яё]+)*", text.lower().replace("ё", "е")))
            if key.count(" ") < 6 or key in seen:
                continue
            seen.add(key)
            sample.append(text)
            if len(sample) == 1536:
                break
    tokens = np.zeros((len(sample), 16), dtype=np.int32)
    for i, encoded in enumerate(tokenizer.encode_batch(sample)):
        ids = encoded.ids[:16]
        tokens[i, :len(ids)] = ids
    if len(tokens) != 1536 or np.count_nonzero(tokens) != 22168:
        raise ValueError("Unexpected calibration split or tokenizer")
    return tokens


def russian_vocabulary(model_dir):
    """Keep only merges reachable with Russian input. Output rows come first."""
    decoder = runpy.run_path(str(ROOT / "tests/next-word-bench.py"))["decode"]
    tables = decoder(ASSETS / "dictionaries/next-words.bin")["ru"]
    allowed = {word.lower() for t in tables for row in t.values() for word in row}
    vocab = json.loads((model_dir / "vocab.json").read_text(encoding="utf-8"))
    # Reversible byte-to-Unicode alphabet of the source GPT-2 tokenizer.
    plain = list(range(33, 127)) + list(range(161, 173)) + list(range(174, 256))
    remap = [i for i in range(256) if i not in plain]
    alpha = {i: chr(i) for i in plain}
    alpha.update({i: chr(256 + j) for j, i in enumerate(remap)})
    byte_ids = [vocab[alpha[i]] for i in range(256)]
    decode = {v: k for k, v in alpha.items()}
    letters = " -,:;–—" + "".join(chr(i) for i in range(0x410, 0x450)) + "ёЁ"
    used = {byte_ids[i] for i in letters.encode()}
    pairs = []
    for rank, line in enumerate((model_dir / "merges.txt").read_text(encoding="utf-8").splitlines()[1:]):
        left, right = line.split()
        a, b = vocab[left], vocab[right]
        token = rank + 261
        if vocab[left + right] != token:
            raise ValueError("Unexpected byte-pair ranks")
        if a in used and b in used:
            pairs.append((a, b, token))
            used.add(token)
    labels = {}
    for token, index in vocab.items():
        if index in used:
            piece = bytes(decode[c] for c in token).decode(errors="replace")
            if piece.startswith(" ") and piece[1:].lower() in allowed:
                labels[index] = piece[1:].lower()
    rows = sorted(labels) + sorted(used.difference(labels))
    rows += [0] * (-len(rows) % 4)
    if (len(rows), len(vocab), len(pairs)) != (43132, 50257, 43060) or len(labels) < 48:
        raise ValueError("Recheck the GRN1 dimensions before changing the vocabulary")
    indices = [65535] * len(vocab)
    for i, token in enumerate(rows):
        indices[token] = i
    fingerprint = hashlib.sha256((ASSETS / "typing/ru.hextm").read_bytes()).digest()[:16]
    meta = bytearray(fingerprint + struct.pack("<4I", len(rows), len(labels), len(vocab), len(pairs)))
    for entries in (byte_ids, indices, pairs):
        meta.extend(np.asarray(entries, dtype="<u2").tobytes())
    for i in sorted(labels):
        word = labels[i].encode()
        meta.extend(bytes([len(word)]) + word)
    meta.extend(bytes(-len(meta) % 16))
    return rows, meta


def layer_norm(x, weights, name):
    z = x - x.mean(-1, keepdims=True)
    z = z / np.sqrt((z * z).mean(-1, keepdims=True) + 1.e-5)
    return z * weights[name + ".weight"] + weights[name + ".bias"]


def attention(x):
    batch, n, _ = x.shape
    q, k, v = x.reshape(batch, n, 3, 12, 64).transpose(2, 0, 3, 1, 4)
    causal = np.triu(np.full((n, n), -1.e6, dtype=np.float32), k=1)
    scores = (q @ k.transpose(0, 1, 3, 2)) * .125 + causal
    p = np.exp(scores - scores.max(axis=-1, keepdims=True))
    p /= p.sum(axis=-1, keepdims=True)
    return (p @ v).transpose(0, 2, 1, 3).reshape(batch, n, WIDTH)


def group_scale(x, importance):
    """Choose one binary16 step per row and group, allowing a few clipped outliers."""
    base = np.maximum(np.maximum(x.max(1) / 7, -x.min(1) / 8), 1.e-7)
    best = np.full(len(base), np.inf, dtype=np.float32)
    scale = base.copy()
    for ratio in (.78, .84, .90, .95, 1., 1.05):
        s = base * ratio
        error = np.rint(x / s[:, None]).clip(-8, 7) * s[:, None] - x
        loss = (error * error * importance).sum(1)
        scale[loss < best] = s[loss < best]
        best = np.minimum(best, loss)
    return scale.astype("<f2").astype("f")


def quantize(weights, observed, embedding=False):
    """Groupwise GPTQ. Reorder channels and propagate the rounding error to later columns."""
    rows, width = weights.shape
    gram = observed.T @ observed / len(observed)
    rms = np.maximum(np.diag(gram), 1.e-10) ** .5
    scale = rms / np.maximum((weights ** 2).mean(0), 1.e-8) ** .5
    scale = np.clip((scale / np.median(scale)) ** .23, .5, 3.).astype("f")
    h = gram / scale[:, None] / scale
    perm = np.arange(width) if embedding else np.argsort(-np.diag(h), kind="stable")
    h = h[perm][:, perm].copy()
    h[np.diag_indices(width)] += np.diag(h).mean() * (.30 if embedding else .008)
    # Reverse-order Cholesky gives R.T R = inverse(H) with an upper triangular R.
    inverse = np.linalg.inv(np.linalg.cholesky(h[::-1, ::-1]))[::-1, ::-1].copy()
    remaining = (weights * scale)[:, perm].copy()
    step = np.empty((rows, width // GROUP), dtype="<f2")
    codes = np.empty((rows, width), dtype="i1")
    for start in range(0, width, GROUP):
        end = start + GROUP
        group = remaining[:, start:end].copy()
        importance = (1. / np.diag(inverse)[start:end]) ** 2
        delta = group_scale(group, importance)
        step[:, start // GROUP] = delta
        error = np.zeros_like(group)
        for j in range(GROUP):
            k = start + j
            current = group[:, j].copy()
            q = np.rint(current / delta).clip(-8, 7)
            codes[:, k] = q
            residual = (current - q * delta) / inverse[k, k]
            error[:, j] = residual
            if k + 1 < end:
                group[:, j + 1:] -= residual[:, None] * inverse[k, k + 1:end]
        if end < width:
            remaining[:, end:] -= error @ inverse[start:end, end:]
    return codes, step, 1. / scale, perm


def pack(codes, step):
    """The two nibbles share a 4-byte input lane pair in russian_next.cpp."""
    rows, cols = codes.shape
    groups = cols // GROUP
    chunks = codes.reshape(rows // 4, 4, groups, 4, 2, 2, 4)
    lanes = chunks.transpose(0, 2, 3, 4, 1, 6, 5).reshape(rows // 4, groups, 128, 2)
    packed = (lanes[:, :, :, 0] & 15) | ((lanes[:, :, :, 1] & 15) << 4)
    scale = step.reshape(rows // 4, 4, groups).transpose(0, 2, 1).copy(order="C")
    return np.concatenate([scale.view(np.uint8), packed.view(np.uint8)], axis=2).tobytes()


def build(model_dir, web):
    for name in ("pytorch_model.bin", "vocab.json", "merges.txt"):
        checked(model_dir / name)
    checked(web)
    rows, meta = russian_vocabulary(model_dir)
    tokens = calibration(model_dir, web)
    mask = (tokens > 0).reshape(-1)
    state = torch.load(model_dir / "pytorch_model.bin", map_location="cpu", weights_only=True)
    weights = {
        key.removeprefix("transformer."): tensor.numpy().astype("f2").astype("f")
        for key, tensor in state.items()
        if key.startswith("transformer.") and not key.endswith((".attn.bias", ".attn.masked_bias"))
    }
    del state
    h = weights["wte.weight"][tokens] + weights["wpe.weight"][:tokens.shape[1]]
    data = bytearray()

    def floats(values):
        data.extend(values.astype("<f4").tobytes())

    def normalize(x, key):
        floats(weights[key + ".weight"])
        floats(weights[key + ".bias"])
        return layer_norm(x, weights, key)

    def linear(x, key):
        flat = x.reshape(-1, x.shape[-1])
        matrix, bias = weights[key + ".weight"], weights[key + ".bias"]
        codes, step, inv, perm = quantize(matrix.T.copy(), flat[mask])
        floats(inv)
        data.extend(perm.astype("<u2").tobytes())
        floats(bias)
        data.extend(pack(codes, step))
        return (flat @ matrix + bias).reshape(*x.shape[:2], -1)

    for layer in range(LAYERS):
        prefix = f"h.{layer}."
        qkv = linear(normalize(h, prefix + "ln_1"), prefix + "attn.c_attn")
        h = h + linear(attention(qkv), prefix + "attn.c_proj")
        z = linear(normalize(h, prefix + "ln_2"), prefix + "mlp.c_fc")
        activated = .5 * z * (1. + np.tanh(.7978845608028654 * z * (1. + .044715 * z * z)))
        h = h + linear(activated, prefix + "mlp.c_proj")
        print(f"Layer {layer + 1}/{LAYERS}", flush=True)

    # The input embeddings are also the classifier. Removing their common
    # mean changes all logits by the same constant. Restore it on input.
    hidden = normalize(h, "ln_f").reshape(-1, WIDTH)[mask]
    embeddings = weights["wte.weight"][rows]
    mean = embeddings.mean(0)
    codes, step, inv, _ = quantize(embeddings - mean, hidden, embedding=True)
    payload = (meta + inv.astype("<f4").tobytes()
               + (weights["wpe.weight"][:HISTORY] + mean).astype("<f4").tobytes()
               + pack(codes, step) + data)
    if len(payload) - len(meta) != 63656352:
        raise ValueError("Unexpected model size")
    return struct.pack("<4s3I", b"GRN1", len(payload), zlib.crc32(payload), len(meta)) + payload


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path, help=f"Local snapshot of ai-forever/rugpt3small_based_on_gpt2 @ {REVISION}")
    parser.add_argument("web", type=Path, help="Extracted rus-ru_web-public_2019_1M-sentences.txt")
    parser.add_argument("--out", type=Path, default=ASSETS / "typing/ru.next")
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    result = build(args.model, args.web)
    if args.check:
        if result != args.out.read_bytes():
            raise SystemExit("GRN1 differs. Check the source files, BLAS and toolchain.")
    else:
        args.out.write_bytes(result)
    print(hashlib.sha256(result).hexdigest(), args.out)
