#!/usr/bin/env python3
"""Train a single swipe network (GGS2) or a pair for RU and EN (GGS3).

Python 3.12 with numpy, orjson and torch. Supply the original files or their
exact byte ranges described in TYPING_QUALITY_0.8.29.md. The optional mixed
experiment uses the training portion of NeuroSwipe, never valid or test.
"""

import argparse
import hashlib
import math
import re
import struct
import time
import zlib
from collections import Counter
from itertools import islice
from pathlib import Path

import numpy as np
import orjson
import torch
from torch import nn
from torch.nn import functional as F
from typing_vocabulary import swipe_prior

STEPS, FEATURES, WIDTH = 48, 16, 32
DILATIONS = (1, 1, 2, 4, 8, 1)
POSITION = np.linspace(0, 1, STEPS)
MAX_LABELS, MAX_KEYS, VALIDATION = 22, 33, 4096
FUTO_BYTES = 2_048_000_000
FULL_FUTO_BYTES = 5_157_753_763
FULL_FUTO_HASH = "6e12f113459857e08f235ad7007af5519e6b3f01e0fdaaff39b988827e588365"
FUTO_HASH = "c8b0b701af518b53865be5f3d4f836e270d1814aab790be3870aa9273b6423f7"
LAYOUT_HASH = "1965ecd59c9e4bff89446bb56ff3a2d0070b16eeae4ce424ce08b06ed6864632"
RU_START, RU_BYTES = 2_770_548, 207_229_453
EXTRA_BYTES = 300_000_000
EXTRA_HASH = "54815a987bedb0060aa6279d02974be14b273d2dc75f63af9b2a66c520837f5f"
RU_HASH = "4a03edf7c0f2335d6892a5b57dd0f5f90b5211c0c2d5771fa495f86f7adb9bd4"


def checked_range(path, offset, size, expected):
    digest = hashlib.sha256()
    with path.open("rb") as f:
        f.seek(offset)
        remaining = size
        while remaining:
            block = f.read(min(remaining, 1 << 20))
            if not block:
                raise ValueError(f"Short training file {path}")
            digest.update(block)
            remaining -= len(block)
    if digest.hexdigest() != expected:
        raise ValueError(f"Unexpected training bytes in {path}")


def training_lines(root, ru, extra):
    if not ru:
        source = root / "train.jsonl"
        limit = FULL_FUTO_BYTES if extra else FUTO_BYTES
        checked_range(source, 0, limit, FULL_FUTO_HASH if extra else FUTO_HASH)
        with source.open("rb") as f:
            for line in f:
                end = f.tell()
                if end > limit or not line.endswith(b"\n"):
                    break
                # A line straddling the cut belongs only to the second pass.
                if not extra or end > FUTO_BYTES:
                    yield line
        return

    # A range beginning at the local ZIP header is enough. Never use a partial
    # last line. Leave the first 50,000 rows for decoder development.
    archive = root / "data.zip"
    if archive.exists():
        parts = [(archive, RU_START, RU_BYTES, RU_HASH)]
        if extra:
            parts.append((archive, RU_START + RU_BYTES, EXTRA_BYTES, EXTRA_HASH))
    else:
        parts = [(root / "ndtrain-range", 0, RU_BYTES, RU_HASH)]
        if extra:
            parts.append((root / "ndtrain-ext", 0, EXTRA_BYTES, EXTRA_HASH))
    for part in parts:
        checked_range(*part)

    decoder = zlib.decompressobj(-15)
    pending = b""
    # The first slice ends after accepted sample 355,000 on input row
    # 411,422. Retain the decompressor state across the byte boundary.
    skip = 411_422 if extra else 50_000
    for i, (source, offset, length, _) in enumerate(parts):
        with source.open("rb") as f:
            f.seek(offset)
            if i == 0:
                header = f.read(30)
                name_bytes, extra_bytes = struct.unpack_from("<HH", header, 26)
                if header[:4] != b"PK\x03\x04" or f.read(name_bytes) != b"train.jsonl":
                    raise ValueError("Expected the NeuroSwipe training entry")
                f.read(extra_bytes)
            while f.tell() < offset + length:
                block = f.read(min(1 << 20, offset + length - f.tell()))
                if not block:
                    raise ValueError("Short NeuroSwipe archive")
                lines = (pending + decoder.decompress(block)).split(b"\n")
                pending = lines.pop()
                if skip:
                    count = min(skip, len(lines))
                    skip -= count
                    del lines[:count]
                yield from lines


def geometry(grid):
    boxes = {
        k["label"]: k["hitbox"] for k in grid["keys"] if len(k.get("label", "")) == 1 and k["label"].isalpha()
    }
    keys = sorted((ch, b["x"] + 0.5 * b["w"], b["y"] + 0.5 * b["h"]) for ch, b in boxes.items())
    xy = np.asarray([(x, y) for _, x, y in keys])
    low, high = xy[:, 1].min(), xy[:, 1].max()
    first = xy[xy[:, 1] < low + 5, 0]
    middle = (first.max() + first.min()) / 2, (high + low) / 2
    pitch = (first.max() - first.min()) / (len(first) - 1), (high - low) / 2
    return {ch: i + 1 for i, (ch, *_) in enumerate(keys)}, (xy - middle) / pitch, middle, pitch


def resample(x, y, label, keys, density):
    if not 2 <= len(label) <= MAX_LABELS or len(x) < 3:
        return None
    # Eliminate clearly truncated labels, without assuming the last recorded
    # point is the intended key. A fast flick can end beyond it.
    first, last = keys[label[0] - 1], keys[label[-1] - 1]
    if (x[0] - first[0]) ** 2 + (y[0] - first[1]) ** 2 > 1.9**2:
        return None
    tail = zip(x[-10:], y[-10:])
    if min((a - last[0]) ** 2 + (b - last[1]) ** 2 for a, b in tail) > 2.65**2:
        return None
    xx, yy, axis = [x[0]], [y[0]], [0.0]
    for a, b in zip(x[1:], y[1:]):
        distance = math.hypot(a - xx[-1], b - yy[-1])
        if distance < 0.045:
            continue
        axis.append(axis[-1] + distance + density)
        xx.append(a)
        yy.append(b)
    if len(axis) < 4 or not 0.7 <= axis[-1] <= 100:
        return None
    at = POSITION * axis[-1]
    return np.stack((np.interp(at, axis, xx), np.interp(at, axis, yy)), 1)


def process(root, ru, extra=False):
    if ru:
        expected = 500_000 if extra else 355_000
    else:
        expected = 518_459 if extra else 330_991
    points = np.empty((expected, STEPS, 2), np.float32)
    labels = np.zeros((expected, MAX_LABELS), np.uint8)
    sizes = np.empty(expected, np.uint8)
    layout_ids = np.empty(expected, np.uint8)
    layouts, grids = [], {}
    layout_id = 0
    if not ru:
        data = (root / "qwerty.json").read_bytes()
        if hashlib.sha256(data).hexdigest() != LAYOUT_HASH:
            raise ValueError("Unexpected QWERTY layout")
        q = sorted(orjson.loads(data)["keys"], key=lambda k: k["letter"])
        keys = np.array([(e["cx"] * 10 - 5, e["cy"] * 3 - 1.5) for e in q])
        letter = {e["letter"]: i + 1 for i, e in enumerate(q)}
        layouts.append(keys)
    n = 0
    for line in training_lines(root, ru, extra):
        rec = orjson.loads(line)
        if ru:
            curve = rec["curve"]
            grid = curve["grid"]
            name = grid["grid_name"]
            if name not in grids:
                layout = geometry(grid)
                grids[name] = (*layout, len(layouts))
                layouts.append(layout[1])
            letter, keys, (mx, my), (px, py), layout_id = grids[name]
            word = rec["word"].lower()
            if "ё" not in letter:
                word = word.replace("ё", "е")
        else:
            if rec["orientation"] != "portrait-primary" or rec["potentially_invalid_sentence"]:
                continue
            word = rec["word"].strip(".,!?;:").lower()
        # Exactly as in SwipeDecoder, collapse adjacent identical keys.
        word = re.sub(r"(.)\1+", r"\1", word)
        try:
            label = [letter[ch] for ch in word]
        except KeyError:
            continue
        if ru:
            x = [(v - mx) / px for v in curve["x"]]
            y = [(v - my) / py for v in curve["y"]]
        else:
            x = [p["x"] * 10 - 5 for p in rec["data"]]
            y = [p["y"] * 3 - 1.5 for p in rec["data"]]
        xy = resample(x, y, label, keys, 0.30 if extra and ru else 0.10)
        if xy is None:
            continue
        points[n] = xy
        sizes[n] = len(label)
        labels[n, : len(label)] = label
        layout_ids[n] = layout_id
        n += 1
        if n == expected:
            break
    if n != expected:
        raise ValueError(f"Expected {expected} complete examples, found {n}")
    # Disused key slots are far outside the normalized keyboard.
    padded = np.full((len(layouts), MAX_KEYS, 2), 60.0, dtype=np.float32)
    for i, layout in enumerate(layouts):
        padded[i, : len(layout)] = layout
    return points, labels, sizes, layout_ids, padded


def corpus(root, mixed, extra):
    points, labels, sizes, layout_ids, centers, train, validation = [], [], [], [], [], [], []
    offset = 0
    splits = [(True, False), (False, False)] if mixed else [(False, False)]
    if extra:
        splits.append((mixed, True))
    for ru, extended in splits:
        x, y, length, ids, keys = process(root, ru, extended)
        points.append(x)
        labels.append(y)
        sizes.append(length)
        layout_ids.append(ids + len(centers))
        centers.extend(keys)
        end = offset + len(x)
        train.append(torch.arange(offset, end - VALIDATION))
        validation.append(torch.arange(end - VALIDATION, end))
        offset = end
    return (
        torch.from_numpy(np.concatenate(points)),
        torch.from_numpy(np.concatenate(labels)).long(),
        torch.from_numpy(np.concatenate(sizes)).long(),
        torch.from_numpy(np.concatenate(layout_ids)).long(),
        torch.from_numpy(np.array(centers)),
        train,
        validation,
    )


def features(xy):
    """Match GestureModel.evaluate: key units, progress, speed, direction and turns."""
    dp = xy[:, 1:] - xy[:, :-1]
    d = torch.linalg.vector_norm(dp, dim=-1, keepdim=True)
    total = d.sum(1, keepdim=True).clamp(min=0.1)
    unit = dp / d.clamp(min=0.05)
    a = F.pad(dp, (0, 0, 1, 0))
    b = F.pad(dp, (0, 0, 0, 1))
    v = F.pad(d, (0, 0, 1, 0))
    w = F.pad(d, (0, 0, 0, 1))
    ud = F.pad(unit, (0, 0, 1, 0))
    ue = F.pad(unit, (0, 0, 0, 1))
    progress = torch.linspace(-1, 1, STEPS).view(1, -1, 1).expand_as(v)
    return torch.cat(
        (
            xy * torch.tensor([0.2, 1.0]),
            a * 2,
            b * 2,
            v * 2,
            v * (STEPS - 1) / total,
            progress,
            total.expand_as(v) * 0.05,
            ud,
            ue,
            w * (STEPS - 1) / total,
            (ud * ue).sum(2, keepdim=True),
        ),
        2,
    ).transpose(1, 2)


def network():
    modules = []
    ins = FEATURES
    for dilation in DILATIONS:
        modules.extend(
            (
                nn.Conv1d(ins, WIDTH, 3, dilation=dilation, padding=dilation, bias=False),
                nn.BatchNorm1d(WIDTH),
                nn.ReLU(),
            )
        )
        ins = WIDTH
    return nn.Sequential(*modules, nn.Conv1d(WIDTH, 6, 1))


def loss(model, xy, keys, targets, ln):
    out = model(features(xy)).transpose(1, 2)
    point = xy + 1.6 * out[..., :2].tanh()
    dx, dy = (keys[:, None, :, :] - point[:, :, None, :]).unbind(-1)
    sx, sy, rho, bias = out[..., 2:].unbind(-1)
    x = dx * (0.45 + 4.1 * sx.sigmoid()).unsqueeze(-1)
    y = dy * (0.45 + 4.1 * sy.sigmoid()).unsqueeze(-1)
    logits = bias.unsqueeze(-1) - x.square() - y.square() + 1.65 * rho.tanh().unsqueeze(-1) * x * y
    p = F.log_softmax(F.pad(logits, (1, 0)), -1)
    return F.ctc_loss(p.transpose(0, 1), targets, torch.full_like(ln, STEPS), ln)


def export(model, output):
    model.eval()
    weights = []
    for i in range(0, len(model), 3):
        layer = model[i] if i == len(model) - 1 else torch.nn.utils.fuse_conv_bn_eval(model[i], model[i + 1])
        weights += [layer.weight.detach().transpose(1, 2).numpy().reshape(-1), layer.bias.detach().numpy()]
    payload = np.concatenate(weights).astype(">f4").tobytes()
    output.write_bytes(struct.pack(">4sI", b"GGS2", zlib.crc32(payload)) + payload)


def russian_prior(root):
    """Bounded bonuses for common Russian word forms, indexed by the shipped dictionary.

    The first 50k rows are reserved for development. Leave an extra margin before
    the end of each training portion to exclude its entire validation tail.
    Neither raw labels nor word identifiers from the source corpus are exported.
    """
    counts = Counter()
    for extra, limit in [(False, 406_000 - 50_000), (True, 915_000 - 411_422)]:
        for record in islice(training_lines(root, True, extra), limit):
            word = orjson.loads(record)["word"].lower().replace("ё", "е")
            counts[word] += 1
    source = Path(__file__).resolve().parents[1] / "app/src/main/assets/typing/ru.hextm"
    words, prior, fingerprint = swipe_prior(source, counts)

    def code(word):
        n = prior[word.replace("ё", "е")]
        return round(63 * min(4.0, math.log(max(2, n) / 2)))

    return fingerprint + bytes(code(word) for word in words)


def refresh_prior(original, destination, prior):
    """Rebuild the dictionary-indexed part without retraining the two geometric encoders."""
    data = original.read_bytes()
    magic, crc, old_size = struct.unpack_from(">4sII", data)
    count = WIDTH * (FEATURES * 3 + 1) + (len(DILATIONS) - 1) * WIDTH * (WIDTH * 3 + 1) + 6 * (WIDTH + 1)
    if magic != b"GGS3" or len(data) != 12 + count * 8 + old_size or zlib.crc32(data[12:]) != crc:
        raise ValueError(f"Invalid paired gesture model: {original}")
    body = data[12:12 + count * 8] + prior
    destination.write_bytes(struct.pack(">4sII", magic, zlib.crc32(body), len(prior)) + body)


def pair_models(first, english, destination, prior=b""):
    """Combine two single GGS2 exports. The decoder evaluates one network per stroke."""
    parts = []
    count = WIDTH * (FEATURES * 3 + 1) + (len(DILATIONS) - 1) * WIDTH * (WIDTH * 3 + 1) + 6 * (WIDTH + 1)
    for path in (first, english):
        data = path.read_bytes()
        if len(data) != 8 + count * 4 or data[:4] != b"GGS2":
            raise ValueError(f"Expected a single GGS2 model in {path}")
        payload = data[8:]
        if zlib.crc32(payload) != struct.unpack_from(">I", data, 4)[0]:
            raise ValueError(f"Damaged gesture model {path}")
        parts.append(payload)
    combined = b"".join(parts) + prior
    destination.write_bytes(struct.pack(">4sII", b"GGS3", zlib.crc32(combined), len(prior)) + combined)


def train_pass(args, data, model, refine):
    xy, labels, lens, idx, grids, splits, checks = data
    # The extra pass mixes previously unseen gestures with a fresh
    # subset of the original training strokes on each epoch.
    if refine:
        torch.manual_seed(366)
        previous = model
        model = network()
        model.load_state_dict(previous.state_dict())
        remaining = splits[-1]
        sizes = (90_000, 175_000) if args.include_neuroswipe else (165_000,)
        count = len(remaining) + sum(sizes)
        epochs, peak, ramp = args.extra_epochs, 0.0017, 0.09
        stretch, mirror, displacement, noise = 0.14, 0.38, 0.074, 0.007
    else:
        initial = 2 if args.include_neuroswipe else 1
        train = torch.cat(splits[:initial])
        checks = checks[:initial]
        count = len(train)
        epochs, peak, ramp = args.epochs, 0.006, 0.10
        stretch, mirror, displacement, noise = 0.18, 0.45, 0.085, 0.011
    opt = torch.optim.AdamW(model.parameters(), lr=peak if refine else 0.004)
    sched = torch.optim.lr_scheduler.OneCycleLR(
        opt, max_lr=peak, epochs=epochs, steps_per_epoch=math.ceil(count / args.batch), pct_start=ramp
    )
    t0 = time.monotonic()
    print(
        "Refine" if refine else "Train",
        count,
        "check",
        [len(c) for c in checks],
        "params",
        sum(p.numel() for p in model.parameters()),
        flush=True,
    )
    for epoch in range(epochs):
        if refine:
            retained = [part[torch.randperm(len(part))[:size]] for part, size in zip(splits, sizes)]
            train = torch.cat([*retained, remaining])
        model.train()
        train_loss = 0
        for j, k in enumerate(train[torch.randperm(len(train))].split(args.batch)):
            n = len(k)
            scale = (1 - stretch / 2) + stretch * torch.rand(n, 1, 2)
            scale[:, :, 0] *= torch.where(torch.rand(n, 1) < mirror, -1.0, 1.0)
            shift = displacement * torch.randn(n, 1, 2)
            aug = xy[k] * scale + shift + noise * torch.randn(n, STEPS, 2)
            v = loss(model, aug, grids[idx[k]] * scale, labels[k], lens[k])
            opt.zero_grad(set_to_none=True)
            v.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 3.0)
            opt.step()
            sched.step()
            train_loss += v.item() * n
            if (epoch == 0 and j in [1, 50, 200]) or (j + 1) % 800 == 0:
                print(
                    "epoch",
                    epoch + 1,
                    "batch",
                    j + 1,
                    "loss",
                    round(v.item(), 4),
                    "seconds",
                    round(time.monotonic() - t0, 1),
                    flush=True,
                )
        model.eval()
        with torch.no_grad():
            dev = [
                sum(
                    loss(model, xy[k], grids[idx[k]], labels[k], lens[k]).item() * len(k)
                    for k in check.split(args.batch)
                )
                / len(check)
                for check in checks
            ]
        print(
            "epoch",
            epoch + 1,
            "train",
            round(train_loss / len(train), 4),
            "dev",
            [round(x, 4) for x in dev],
            "seconds",
            round(time.monotonic() - t0, 1),
            flush=True,
        )
        export(model, args.output)
        if args.checkpoints:
            tag = "extra" if refine else "base"
            export(model, args.checkpoints / f"{tag}-{epoch + 1:02d}.bin")
    return model


def run(args):
    torch.manual_seed(249)
    torch.set_num_threads(args.threads)
    data = corpus(args.inputs, args.include_neuroswipe, args.extra_epochs > 0)
    model = train_pass(args, data, network(), False)
    if args.extra_epochs:
        train_pass(args, data, model, True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("inputs", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--refresh-prior", type=Path, help="Reuse a paired GGS3 encoder and rebuild its Russian prior")
    parser.add_argument(
        "--include-neuroswipe", action="store_true", help="Add the RU research training slice"
    )
    parser.add_argument(
        "--pair-english", type=Path, help="Pretrained English GGS2 to include as a second set of weights"
    )
    parser.add_argument(
        "--extra-epochs", type=int, default=0, help="Refine on the next disjoint portion of training data"
    )
    parser.add_argument("--checkpoints", type=Path, help="Keep a separate GGS2 file after every epoch")
    parser.add_argument("--epochs", type=int, default=16)
    parser.add_argument("--batch", type=int, default=320)
    parser.add_argument("--threads", type=int, default=5)
    args = parser.parse_args()
    if args.refresh_prior:
        refresh_prior(args.refresh_prior, args.output, russian_prior(args.inputs))
        raise SystemExit(0)
    if args.epochs < 1 or args.extra_epochs < 0 or args.batch < 1 or args.threads < 1:
        parser.error("Expected positive epochs, batch size and threads, and nonnegative extra epochs")
    if args.pair_english and args.pair_english.resolve() == args.output.resolve():
        parser.error("Use a separate output file when pairing the models")
    if args.checkpoints:
        args.checkpoints.mkdir(exist_ok=True, parents=True)
    args.output.parent.mkdir(exist_ok=True, parents=True)
    run(args)
    if args.pair_english:
        prior = russian_prior(args.inputs) if args.include_neuroswipe and args.extra_epochs else b""
        pair_models(args.output, args.pair_english, args.output, prior)
