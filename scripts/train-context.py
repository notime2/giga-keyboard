#!/usr/bin/env python3
"""Train a small word-context predictor on public corpora used by the typing models.

Python 3.12, numpy, torch. The shipped continuation table defines the output
allowlist. No keyboard logs, clipboard data or on-device training are involved.
"""

import argparse
import bz2
import gzip
import hashlib
import io
import importlib.util
import itertools
import re
import struct
import time
import zlib
from pathlib import Path

import numpy as np
import torch
from torch import nn
from torch.nn import functional as F
from typing_vocabulary import load_vocabulary

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
HISTORY, INPUTS, OUTPUTS, SUFFIXES = 6, 32768, 2048, 4096
DIM, HIDDEN, PROJECT, AUX = 48, 192, 64, 32
TOKENS = INPUTS + SUFFIXES + 3
WEB = {"ru": "rus-ru_web-public_2019_1M-sentences.txt", "en": "eng-com_web-public_2018_1M-sentences.txt"}
SOURCE_HASHES = {
    WEB["ru"]: "ae922003421a399546574882a486bc24ca9fe2b5750da3cbdb6e5adb4038a0f5",
    WEB["en"]: "bb2a7ceb31a74c35e3213f6a4f27663650d77873f7b1fa54564624ab27aee494",
    "rus_sentences.tsv.bz2": "217c6483d243b99b076c36f2dbbd4f9b879ae4a73b8ccfe4b93bf377c1d01ffc",
    "eng_sentences.tsv.bz2": "06f0fe7ea94fb93fda0d5d75822890cfd0e7160ae5f535c6b8fea7e2c04db1fd",
    "modern-build/dhplt-clean-ru.txt.gz": "8ccb7b3cf673db2d961ce00af799a96c5bb21f9070676d18d2a72e3399985829",
    "modern-build/dhplt-clean-en.txt.gz": "7b5210b788eb72089cc4ec1c89c6ed6d5c346f8a363ae713e8d3cddeb8091716",
    "modern/hplt3-id-ru.txt.gz": "32e961149827f3787d9db0238ecc41d2dadc5e09d66822142d29fc3040a69d24",
    "modern/hplt3-id-en.txt.gz": "9f4f39a1656f406d252365a8efc757a495a0ab6c2b1b2b2e67ed061bb6b60673",
}


def vocabulary(lang):
    spec = importlib.util.spec_from_file_location("bench", ROOT / "tests/next-word-bench.py")
    bench = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(bench)
    tables = bench.decode(ASSETS / "dictionaries/next-words.bin")[lang]
    allowed = {word.lower() for table in tables for row in table.values() for word in row}
    words, costs, fingerprint = load_vocabulary(ASSETS / f"typing/{lang}.hextm")
    n = len(words)
    order = sorted(range(n), key=costs.__getitem__)
    inputs = [words[i] for i in order[:INPUTS]]
    outputs = [words[i] for i in order if words[i] in allowed][:OUTPUTS]
    assert len(outputs) == OUTPUTS
    return inputs, outputs, words, fingerprint


def lines(directory, lang):
    for name in (
        ("rus" if lang == "ru" else "eng") + "_sentences.tsv.bz2",
        f"modern-build/dhplt-clean-{lang}.txt.gz",
        f"modern/hplt3-id-{lang}.txt.gz",
    ):
        source = directory / name
        if hashlib.sha256(source.read_bytes()).hexdigest() != SOURCE_HASHES[name]:
            raise ValueError(f"Unexpected corpus: {name}")
        print("Reading", name, flush=True)
        if name.endswith(".bz2"):
            with bz2.open(source, "rt", encoding="utf-8") as f:
                for line in f:
                    yield line.rstrip().split("\t", 2)[-1]
        else:
            with gzip.open(source, "rt", encoding="utf-8") as f:
                for line in f:
                    yield line.rstrip()


def signature(text):
    return re.sub(r"\W+", " ", text.lower()).strip()


def suffix(word):
    value = 0
    for c in word[-3:]:
        value = value * 37 + ord(c)
    return 3 + INPUTS + value % SUFFIXES


def web(directory, lang, remainder=False):
    path = directory / WEB[lang]
    if hashlib.sha256(path.read_bytes()).hexdigest() != SOURCE_HASHES[path.name]:
        raise ValueError(f"Unexpected corpus {path.name}")
    with path.open(encoding="utf-8") as f:
        for i, line in enumerate(f):
            if (i % 3 != 0) == remainder:
                yield line.rstrip().split("\t", 1)[-1]


def prepare(directory, dest, lang, inputs, outputs, exclusions=None, remainder=False):
    heldout = set()
    for tag in ("heldout", "modern-heldout"):
        with gzip.open(ROOT / f"tests/typing-gate/{lang}-{tag}.tsv.gz", "rt", encoding="utf-8") as f:
            heldout.update(signature(line.split("\t", 1)[1]) for line in f)
    if exclusions is not None:
        for split in ("test", "valid"):
            with (exclusions / f"{lang}-{split}-ted.tsv").open(encoding="utf-8") as f:
                heldout.update(signature(line.split("\t", 1)[1]) for line in f)
    tokens = re.compile(
        r"[а-яё]+(?:-[а-яё]+)*|[,;:–—]|[^\s]" if lang == "ru" else r"[a-z]+(?:'[a-z]+)*|[,;:–—]|[^\s]"
    )
    valid = re.compile(r"[а-яё]" if lang == "ru" else r"[a-z]")
    ids = {word: i + 3 for i, word in enumerate(inputs)}
    classes = {word: i + 1 for i, word in enumerate(outputs)}
    skipped = 0
    rows = []
    texts = (
        web(directory, lang, remainder=True)
        if remainder
        else itertools.chain(lines(directory, lang), web(directory, lang))
    )
    with dest.open("wb") as out:
        for text in texts:
            if signature(text) in heldout:
                skipped += 1
                continue
            history = [0] * HISTORY
            for token in tokens.findall(text.lower().replace("’", "'")):
                if token in ",;:–—":
                    index = 1 if token in ",;" else 2
                elif valid.match(token):
                    index = ids.get(token)
                    if index is None:
                        index = suffix(token)
                    # Include sentence starts. Predict a frequent-word class AND
                    # the lexical code of the next word (including rare endings).
                    rows.append(history + [classes.get(token, 0), index])
                elif token in "\"'«»“”„()[]":
                    continue
                else:
                    history = [0] * HISTORY
                    continue
                history = history[1:] + [index]
            if len(rows) >= 50000:
                np.asarray(rows, dtype="<u2").tofile(out)
                rows.clear()
        np.asarray(rows, dtype="<u2").tofile(out)
    print(lang, "held-out sentences skipped", skipped, flush=True)


def vocabulary_map(words, inputs):
    # A two-byte array in the order of the mapped typing dictionary saves a
    # large second string table on the phone. The header binds it to that file.
    ids = {word: i + 3 for i, word in enumerate(inputs)}
    return np.array([ids.get(word, suffix(word)) for word in words], dtype=">u2")


@torch.no_grad()
def transfer(net, directory, lang, inputs, outputs):
    """Keep the learned coordinate system of existing on-device profiles.

    GCX2 stores the effective (word + suffix) vectors. Transfer by spelling,
    initialize new words from their ending, and train only the new rows.
    """
    words, _, fingerprint = load_vocabulary(directory / f"{lang}.hextm")
    raw = (directory / f"{lang}.context").read_bytes()
    magic, language, size, crc = struct.unpack_from(">4s2sII", raw)
    if (magic != b"GCX2" or language != lang.encode() or size != len(raw) - 14
            or zlib.crc32(raw[14:]) != crc or raw[14:30] != fingerprint):
        raise ValueError("Invalid source context model or dictionary")
    f = io.BytesIO(raw[30:])
    if struct.unpack(">I", f.read(4))[0] != len(words):
        raise ValueError("Context map has a different word count")
    codes = np.frombuffer(f.read(2 * len(words)), dtype=">u2")
    old = {word: int(code) for word, code in zip(words, codes) if 3 <= code < INPUTS + 3}
    classes = {f.read(f.read(1)[0]).decode(): i for i in range(1, OUTPUTS + 1)}
    if len(set(old.values())) != INPUTS or len(classes) != OUTPUTS:
        raise ValueError("Incomplete context vocabulary")
    incoming = [0, 1, 2] + [old.get(w, suffix(w)) for w in inputs] + list(range(INPUTS + 3, TOKENS))
    outgoing = [0] + [classes.get(w, -1) for w in outputs]
    new_input = [False] * 3 + [w not in old for w in inputs] + [False] * SUFFIXES
    new_output = [i < 0 for i in outgoing]
    net.requires_grad_(False)
    net.suffix.weight.zero_()
    net.ending.weight.zero_()

    def copy(param, values, order=None, learn=None):
        if order is not None:
            values = values[order]
        param.copy_(torch.from_numpy(values))
        if learn is not None:
            mask = torch.tensor(learn, device=param.device).reshape(-1, *([1] * (param.ndim - 1)))
            param.requires_grad_(True)
            param.register_hook(lambda grad: grad * mask)

    for module in (net.embedding, net.layer, net.refine, net.project, net.head, net.query, net.lexical):
        rows, cols = module.weight.shape
        scale = np.frombuffer(f.read(4 * rows), dtype=">f4").astype("f")
        matrix = np.frombuffer(f.read(rows * cols), dtype="i1").reshape(rows, cols) * scale[:, None]
        if isinstance(module, nn.Embedding):
            copy(module.weight, matrix, incoming, new_input)
        else:
            bias = np.frombuffer(f.read(4 * rows), dtype=">f4").astype("f")
            if module is net.head:
                # Initialize new classes at the mean of the low-frequency tail.
                copy(module.weight, np.vstack((matrix, matrix[-256:].mean(0))), outgoing, new_output)
                copy(module.bias, np.append(bias, bias[-256:].mean()), outgoing, new_output)
            else:
                copy(module.weight, matrix)
                copy(module.bias, bias)
    if f.read(1):
        raise ValueError("Unexpected GCX2 data")
    print(lang, "new input/output rows", sum(new_input), sum(new_output), flush=True)


class ContextModel(nn.Module):
    def __init__(self, words):
        super().__init__()
        self.register_buffer(
            "suf",
            torch.tensor(
                [SUFFIXES] * 3 + [suffix(w) - 3 - INPUTS for w in words] + list(range(SUFFIXES)),
                dtype=torch.long,
            ),
        )
        self.embedding = nn.Embedding(TOKENS, DIM)
        self.suffix = nn.Embedding(SUFFIXES + 1, DIM)
        self.layer = nn.Linear(HISTORY * DIM, HIDDEN)
        self.refine = nn.Linear(HIDDEN, HIDDEN)
        self.project = nn.Linear(HIDDEN, PROJECT)
        self.head = nn.Linear(PROJECT, OUTPUTS + 1)
        self.query = nn.Linear(HIDDEN, AUX)
        self.lexical = nn.Embedding(TOKENS, AUX)
        self.ending = nn.Embedding(SUFFIXES + 1, AUX)
        nn.init.normal_(self.lexical.weight, std=0.14)
        nn.init.normal_(self.ending.weight, std=0.14)

    def forward(self, data):
        inp = data[:, :HISTORY]
        raw = self.embedding(inp) + 0.6 * self.suffix(self.suf[inp])
        x = F.dropout(raw.flatten(1), 0.115, self.training)
        h = F.relu(self.layer(x))
        h = h + F.relu(self.refine(F.dropout(h, 0.10, self.training)))
        h = F.dropout(h, 0.10, self.training)
        logits = self.head(self.project(h))
        y = data[:, HISTORY + 1]
        lex = self.lexical(y) + 0.65 * self.ending(self.suf[y])
        q = self.query(h)
        # Within-group negatives follow the unigram distribution. The resulting
        # inner product estimates a conditional lift, separately from frequency.
        size = 256
        scores = torch.bmm(q.view(-1, size, AUX), lex.view(-1, size, AUX).transpose(1, 2))
        labels = torch.arange(size, device=scores.device).repeat(len(inp) // size)
        return F.cross_entropy(logits, data[:, HISTORY]), F.cross_entropy(scores.flatten(0, 1), labels)

    def export(self, codes, fingerprint, outputs, path, lang):
        self.eval()
        payload = bytearray(fingerprint + struct.pack(">I", len(codes)) + codes.tobytes())
        for word in outputs:
            b = word.encode()
            payload.extend(bytes([len(b)]) + b)
        with torch.no_grad():
            emb = self.embedding.weight + 0.6 * self.suffix(self.suf)
            lex = self.lexical.weight + 0.65 * self.ending(self.suf)
            for mod in (emb, self.layer, self.refine, self.project, self.head, self.query, lex):
                matrix = (mod.weight if isinstance(mod, nn.Linear) else mod).detach().cpu().numpy()
                scale = np.maximum(1e-8, np.abs(matrix).max(1) / 127)
                payload.extend(scale.astype(">f4").tobytes())
                payload.extend(np.rint(matrix / scale[:, None]).astype("i1").tobytes())
                if isinstance(mod, nn.Linear):
                    payload.extend(mod.bias.detach().cpu().numpy().astype(">f4").tobytes())
        header = struct.pack(">4s2sII", b"GCX2", lang.encode(), len(payload), zlib.crc32(payload))
        path.write_bytes(header + payload)


def update(net, optimizer, schedule, data, weight):
    ce, contrastive = net(data)
    loss = ce + weight * contrastive
    optimizer.zero_grad(set_to_none=True)
    loss.backward()
    optimizer.step()
    schedule.step()
    return torch.stack([ce.detach(), contrastive.detach()])


def refine(args, lang, trained, vocab, codes, fingerprint, outputs, cache):
    """Make one quarter of examples compete with words sharing their first two letters."""
    extra = args.work / f"{lang}-more.bin"
    prepare(args.directory, extra, lang, vocab, outputs, args.exclude_ted, remainder=True)
    torch.manual_seed(292)
    torch.set_num_threads(2)
    net = ContextModel(vocab)
    net.load_state_dict(trained.cpu().state_dict())
    net.to(args.device)
    rng = np.random.default_rng(744)
    original = np.memmap(cache, mode="r", dtype="<u2").reshape(-1, HISTORY + 2)
    more = np.memmap(extra, mode="r", dtype="<u2").reshape(-1, HISTORY + 2)
    rows = np.concatenate([original, more])
    sample = rng.choice(len(original), min(len(original), int(1.05 * len(more))), replace=False)
    base = np.concatenate([sample.astype("i4"), np.arange(len(original), len(rows), dtype="i4")])

    # The exact spelling is available only for full vocabulary codes. Do not
    # infer an initial letter from a colliding suffix hash.
    prefix = np.full(TOKENS, -1, np.int32)
    groups = {}
    for i, word in enumerate(vocab):
        if len(word) >= 4:
            prefix[i + 3] = groups.setdefault(word[:2], len(groups))
    group = prefix[rows[:, HISTORY + 1]]
    allowed = np.flatnonzero(group >= 0).astype("i4")
    batch, hard, epochs = 3072, 768, 2
    steps = len(base) // (batch - hard)
    opt = torch.optim.AdamW(net.parameters(), lr=0.00125)
    schedule = torch.optim.lr_scheduler.OneCycleLR(
        opt, max_lr=0.00125, epochs=epochs, steps_per_epoch=steps, pct_start=0.13
    )
    for epoch in range(epochs):
        candidates = rng.choice(allowed, steps * hard, replace=False)
        same = candidates[np.argsort(group[candidates], kind="stable")].reshape(-1, 256)
        rng.shuffle(same, axis=0)
        general = rng.permutation(base)[: steps * (batch - hard)].reshape(steps, batch - hard)
        order = np.column_stack([general, same.reshape(steps, hard)])
        net.train()
        total = torch.zeros(2, device=args.device)
        for indices in order:
            data = torch.from_numpy(rows[indices].astype(np.int64)).to(args.device)
            total += update(net, opt, schedule, data, 0.78)
        print(lang, "refinement", epoch + 1, "loss", (total / steps).tolist(), flush=True)
        net.export(codes, fingerprint, outputs, args.work / f"{lang}.context", lang)
        if args.device == "mps":
            torch.mps.empty_cache()


def train(lang, args):
    torch.manual_seed(249)
    torch.set_num_threads(3)
    vocab, outputs, words, fingerprint = vocabulary(lang)
    codes = vocabulary_map(words, vocab)
    cache = args.work / f"{lang}-events.bin"
    prepare(args.directory, cache, lang, vocab, outputs, args.exclude_ted)
    rows = np.fromfile(cache, dtype="<u2").reshape(-1, HISTORY + 2)
    n = len(rows)
    device = torch.device(args.device)
    net = ContextModel(vocab).to(device)
    print(lang, "train events", n, "params", sum(p.numel() for p in net.parameters()), flush=True)
    if args.transfer:
        transfer(net, args.transfer, lang, vocab, outputs)
    opt = torch.optim.AdamW(net.parameters(), lr=0.004, weight_decay=0.0 if args.transfer else 0.01)
    b = args.batch
    sch = torch.optim.lr_scheduler.OneCycleLR(
        opt, max_lr=0.004, epochs=args.epochs, steps_per_epoch=n // b, pct_start=0.09
    )
    rng = np.random.default_rng(42)
    start = time.monotonic()
    for e in range(args.epochs):
        net.train()
        order = rng.permutation(n).astype(np.int32)
        total = torch.zeros(2, device=device)
        for j in range(n // b):
            idx = order[j * b : (j + 1) * b]
            data = torch.from_numpy(rows[idx].astype(np.int64)).to(device)
            total += update(net, opt, sch, data, 0.58)
            if j in (20, 200) or (j + 1) % 2000 == 0:
                print(
                    lang,
                    e + 1,
                    j + 1,
                    "loss",
                    (total / (j + 1)).tolist(),
                    "sec",
                    round(time.monotonic() - start, 1),
                    flush=True,
                )
        print(
            lang,
            "epoch",
            e + 1,
            (total / (n // b)).tolist(),
            "sec",
            round(time.monotonic() - start, 1),
            flush=True,
        )
        net.export(codes, fingerprint, outputs, args.work / f"{lang}.context", lang)
        if args.device == "mps":
            torch.mps.empty_cache()

    if args.refine:
        del rows
        refine(args, lang, net, vocab, codes, fingerprint, outputs, cache)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="Public sources used by prepare-typing-models.py")
    parser.add_argument("work", type=Path)
    parser.add_argument("--exclude-ted", type=Path, help="Directory with {ru,en}-{valid,test}-ted.tsv")
    parser.add_argument("--refine", action="store_true", help="Add two epochs with same-prefix negatives")
    parser.add_argument("--transfer", type=Path, help="Adapt new vocabulary rows using previous HXTM/GCX2 files")
    parser.add_argument("--lang", choices=["ru", "en", "both"], default="both")
    parser.add_argument("--epochs", type=int, default=5)
    parser.add_argument("--batch", type=int, default=3072)
    parser.add_argument("--device", default="cpu")
    args = parser.parse_args()
    if args.transfer and args.refine:
        parser.error("Refinement trains the entire network and cannot preserve existing profile coordinates")
    if args.batch < 256 or args.batch % 256:
        parser.error("--batch must be a positive multiple of 256 for the in-batch comparisons")
    args.work.mkdir(exist_ok=True, parents=True)
    for language in ["ru", "en"] if args.lang == "both" else [args.lang]:
        train(language, args)
