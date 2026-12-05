#!/usr/bin/env python3
"""Held-out benchmark for next-word suggestions, and the Java parity fixture.

  bench  SOURCE_DIR [--baseline OLD.tsv]   train on 95% of each corpus, score on the rest
  cases  SOURCE_DIR                         write tests/next-words-cases.tsv from the shipped asset

A suggestion point is a word preceded by a word and whitespace ("space"), by
",", ":" or a dash and whitespace ("punct"), or the sentence start ("start").
Hit@k: the lowercased target, with ё folded to е, is among the first k
suggestions; positions with no suggestion count as misses.
"""
import argparse, collections, hashlib, importlib.util, random, struct, sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("nw", ROOT / "scripts/prepare-next-words.py")
nw = importlib.util.module_from_spec(spec)
spec.loader.exec_module(nw)
CASES = ROOT / "tests/next-words-cases.tsv"
BOUND = (nw.START, ",", ":", "—")


def held_out(key):
    return int(hashlib.md5(key.encode()).hexdigest()[:8], 16) % 20 == 0


def test_set(directory, lang, name, n=4000):
    rows = list(nw.corpus(directory, lang, name, held_out))
    random.Random(1).shuffle(rows)
    return rows[:n]


def lookup(tables, hist):
    bi, tri = tables
    if hist[-1] == nw.X: return []
    if len(hist) >= 2 and hist[-2] != nw.X and (hist[-2], hist[-1]) in tri: return tri[(hist[-2], hist[-1])]
    return bi.get(hist[-1], [])


def legacy(path, lang):
    """Old next-words.tsv: previous word only, nothing after punctuation or at the start."""
    table = {}
    for line in open(path, encoding="utf-8"):
        if line.startswith(lang + "\t"):
            _, key, *words = line.rstrip("\n").split("\t")
            table[key] = [w.lower() for w in words]
    return lambda hist: [] if hist[-1] in BOUND or hist[-1] == nw.X else table.get(hist[-1], [])


def score(predict, texts, lang):
    total, hits = collections.Counter(), collections.Counter()
    for text in texts:
        for hist, kind, word, _, _ in nw.events(text, lang):
            if not kind: continue
            got = [w.lower().replace("ё", "е") for w in predict(hist)[:3]]
            target = word.replace("ё", "е")
            total[kind] += 1
            for k in (1, 3): hits[(kind, k)] += target in got[:k]
    n = sum(total.values()) or 1
    parts = [f"{kind} {hits[(kind, 3)] / (total[kind] or 1):5.1%}" for kind in ("space", "punct", "start")]
    return f"@1 {sum(hits[(k, 1)] for k in total) / n:5.1%}  @3 {sum(hits[(k, 3)] for k in total) / n:5.1%}  ({', '.join(parts)}; n={n})"


def bench(args):
    nw.verify(args.source_dir)
    blocked = nw.blocked_words(args.source_dir)
    for lang in nw.CORPORA:
        tests = {name: test_set(args.source_dir, lang, name) for name in nw.CORPORA[lang]}
        keys = {nw.dedup_key(t) for rows in tests.values() for t in rows}
        held = lambda key: not held_out(key) and key not in keys
        c2, c3 = nw.count(lang, {n: nw.corpus(args.source_dir, lang, n, held) for n in nw.CORPORA[lang]})
        tables = nw.build(lang, c2, c3, blocked)
        models = [("n-gram", lambda h: lookup(tables, h))]
        if args.baseline: models.insert(0, ("baseline", legacy(args.baseline, lang)))
        for name, rows in tests.items():
            for label, predict in models:
                print(f"{lang} {name:<8} {label:<9} {score(predict, rows, lang)}", flush=True)


def varint(data, pos):
    value = shift = 0
    while True:
        b = data[pos]; pos += 1
        value |= (b & 0x7F) << shift
        shift += 7
        if not b & 0x80: return value, pos


def decode(path):
    data = path.read_bytes()
    magic, count = struct.unpack_from(">IB", data)
    assert magic == nw.MAGIC
    pos, out = 5, {}
    for _ in range(count):
        lang = data[pos:pos + 2].decode(); pos += 2
        n, pos = varint(data, pos)
        vocab = []
        for _ in range(n):
            size, pos = varint(data, pos)
            vocab.append(data[pos:pos + size].decode()); pos += size
        def rows(keyed):
            nonlocal pos
            table, last = {}, -1
            m, pos = varint(data, pos)
            for _ in range(m):
                delta, pos = varint(data, pos)
                last += delta + 1
                k, pos = varint(data, pos)
                words = []
                for _ in range(k):
                    i, pos = varint(data, pos); words.append(vocab[i])
                table[keyed(last)] = words
            return table
        bi = rows(lambda key: vocab[key])
        tri = rows(lambda key: (vocab[key // n], vocab[key % n]))
        out[lang] = (bi, tri)
    return out


def cases(args):
    tables = decode(nw.ASSET)
    lines = ["# Java parity cases for NextWordLexicon: language, prefix (\\t, \\n escaped), expected words.",
             "# Prefixes are cut from Tatoeba (CC BY 2.0 FR) and Leipzig Corpora Collection (CC BY 4.0) sentences."]
    for lang in nw.CORPORA:
        for name in nw.CORPORA[lang]:
            rows = test_set(args.source_dir, lang, name, 400)
            rng = random.Random(lang + name)
            for text in rows:
                points = [(list(hist), start) for hist, kind, _, start, _ in nw.events(text, lang) if kind]
                if not points: continue
                hist, start = rng.choice(points)
                prefix = text[:start]
                if prefix and not nw.space(prefix[-1]): continue
                expected = lookup(tables[lang], hist)
                esc = prefix.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")
                lines.append("\t".join([lang, esc, *expected]))
    CASES.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"{CASES}: {len(lines) - 2} cases")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("mode", choices=("bench", "cases"))
    parser.add_argument("source_dir", type=Path)
    parser.add_argument("--baseline", type=Path, help="old next-words.tsv to score alongside")
    args = parser.parse_args()
    bench(args) if args.mode == "bench" else cases(args)
