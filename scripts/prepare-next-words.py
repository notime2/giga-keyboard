#!/usr/bin/env python3
"""Build app/src/main/assets/dictionaries/next-words.bin from pinned open corpora (Variant C).

Model: per-language bigram and trigram continuation tables (top 3), mixed from
Tatoeba (with OOV-name guard), DHPLT 2024_2025 (CC0), HPLT 3.0 Interactive Discussion
2023-2024 (CC0), Leipzig web and Leipzig news 2024/2025 with per-corpus normalisation.
Trigram rows already contain the merged backoff result, so the keyboard just looks up
(previous two tokens) and falls back to (previous token). Tokens are lowercase
words or the boundaries <s> (sentence start), "," , ":" and "—".

Tokenisation and history must stay identical to NextWordLexicon.java; the JVM
test replays tests/next-words-cases.tsv to check that.
"""
import argparse, bz2, collections, gzip, hashlib, io, json, re, struct, subprocess, sys, tarfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(Path(__file__).resolve().parent))
import taboo_filter

ASSET = ROOT / "app/src/main/assets/dictionaries/next-words.bin"
MAGIC = 0x474E5732  # "GNW2"
LEIPZIG = "https://downloads.wortschatz-leipzig.de/corpora/"
HPLT_DIACHRONIC = "https://data.hplt-project.org/three/diachronic/"
SOURCES = {
    "rus_sentences.tsv.bz2": (
        "https://downloads.tatoeba.org/exports/per_language/rus/rus_sentences.tsv.bz2",
        "217c6483d243b99b076c36f2dbbd4f9b879ae4a73b8ccfe4b93bf377c1d01ffc",
    ),
    "eng_sentences.tsv.bz2": (
        "https://downloads.tatoeba.org/exports/per_language/eng/eng_sentences.tsv.bz2",
        "06f0fe7ea94fb93fda0d5d75822890cfd0e7160ae5f535c6b8fea7e2c04db1fd",
    ),
    "rus-ru_web-public_2019_1M.tar.gz": (
        LEIPZIG + "rus-ru_web-public_2019_1M.tar.gz",
        "e506259846b8738731af4d26287bb7ff7516193884446b4b24c82d0dea8964cd",
    ),
    "rus_news_2024_1M.tar.gz": (
        LEIPZIG + "rus_news_2024_1M.tar.gz",
        "7df13a6ba25c47fde0e156c1ef670fce7a86b126ee9ff9d7246ba840ef964242",
    ),
    "eng-com_web-public_2018_1M.tar.gz": (
        LEIPZIG + "eng-com_web-public_2018_1M.tar.gz",
        "de8849fe30c7d5bf3502f620093232f4dceca10a6ac19a9ad49f474b62df0a5f",
    ),
    "eng_news_2025_1M.tar.gz": (
        LEIPZIG + "eng_news_2025_1M.tar.gz",
        "7cad9136013d27b6230841558d19c5ab39b18c502dce8ccd3a821fdf74b4081b",
    ),
    "dhplt-ru-2024_2025.jsonl.zst": (
        HPLT_DIACHRONIC + "rus_Cyrl/2024_2025.jsonl.zst",
        "31e54788b3a412719b27dbaa6c0d1ecd743c5fcec435eb6ad17aa7f7f023b055",
    ),
    "dhplt-en-2024_2025.jsonl.zst": (
        HPLT_DIACHRONIC + "eng_Latn/2024_2025.jsonl.zst",
        "1a037218087fc3969026506009b6e62c4a7d48e34a57099d7f71c091782b4adc",
    ),
    "modern/hplt3-id-ru.txt.gz": (
        None,  # Extracted deterministically from pinned HPLT 3.0 byte ranges
        "32e961149827f3787d9db0238ecc41d2dadc5e09d66822142d29fc3040a69d24",
    ),
    "modern/hplt3-id-en.txt.gz": (
        None,
        "9f4f39a1656f406d252365a8efc757a495a0ab6c2b1b2b2e67ed061bb6b60673",
    ),
    "ldnoobw-en.txt": (
        "https://raw.githubusercontent.com/LDNOOBW/List-of-Dirty-Naughty-Obscene-and-Otherwise-Bad-Words/"
        "5faf2ba42d7b1c0977169ec3611df25a3c08eb13/en",
        "af851ecef1d5f212caba17339b12ac39cc2fef7d78c74876f67237644fcee8bd",
    ),
}
CORPORA = {
    "ru": {
        "tatoeba": "rus_sentences.tsv.bz2",
        "dhplt": "dhplt-ru-2024_2025.jsonl.zst",
        "hplt3_id": "modern/hplt3-id-ru.txt.gz",
        "web": "rus-ru_web-public_2019_1M.tar.gz",
        "news": "rus_news_2024_1M.tar.gz",
    },
    "en": {
        "tatoeba": "eng_sentences.tsv.bz2",
        "dhplt": "dhplt-en-2024_2025.jsonl.zst",
        "hplt3_id": "modern/hplt3-id-en.txt.gz",
        "web": "eng-com_web-public_2018_1M.tar.gz",
        "news": "eng_news_2025_1M.tar.gz",
    },
}
WEIGHTS = {"tatoeba": 0.70, "dhplt": 1.0, "hplt3_id": 0.50, "web": 0.40, "news": 0.45}
BUDGET = {"ru": (60000, 120000), "en": (30000, 80000)}  # bigram, trigram contexts
K = 3
DHPLT_SENT_LIMIT = 900_000
SENT_SPLIT = re.compile(r"(?<=[.!?…])\s+|\n+")
DOC_SPAM_RE = {
    "ru": re.compile(
        r"казино|букмекер|фриспин|блэкджек|вавада|мостбет|1xbet|хбет|пинап|пин-ап|мелбет"
        r"|даркнет|блэкспрут|кракен|гидр[ауы]|мефедрон|амфетамин|гашиш|метадон|экстази|мдма"
        r"|сиалис|виагр|азартн(?:ых|ые|ая)|игровые автоматы|слот(?:ы|ов|ах)\s+(?:онлайн|казино)",
        re.IGNORECASE,
    ),
    "en": re.compile(
        r"\b(?:casino|casinos|sportsbook|sportsbooks|mostbet|1xbet|xbet|betwinner|melbet|bitstarz"
        r"|megaways|wagering|playtech|netent|pokies|baccarat|jackpots|blackjack|roulette|freespins"
        r"|erectile|cialis|viagra|clenbuterol|sildenafil|tadalafil|enlargement|cbd\s+gummies|thc\s+gummies)\b",
        re.IGNORECASE,
    ),
}

WORD = {"ru": re.compile(r"[а-яё]+(?:-[а-яё]+)*"), "en": re.compile(r"[a-z]+(?:'[a-z]+)*")}
SINGLE = {"ru": set("авиксуоя"), "en": {"a", "i"}}
START, X = "<s>", "<x>"
BOUNDARY = {".": START, "!": START, "?": START, "…": START,
            ",": ",", ";": ",", ":": ":", "—": "—", "–": "—", "-": "—"}
SKIP = set("\"'«»“”„()[]")
JOIN = set("-'’")

# Tatoeba Kabyle/meta artifact tokens excluded from next-word suggestions & contexts
TATOEBA_ARTIFACTS = {
    "ru": frozenset({"татоэба", "татоэбе", "татоэбы", "татоэбу", "зири", "янни", "меннад", "скура"}),
    "en": frozenset({"ziri", "yanni", "rima", "mennad", "skura", "fadil", "kabyle", "kabylie", "tatoeba", "baya"}),
}


def letter(c): return c.isalpha()
def digit(c): return c.isdecimal()
def space(c): return c.isspace()


def tokens(text):
    """(start, token) with the same rules as NextWordLexicon.tokens."""
    i, n = 0, len(text)
    while i < n:
        c = text[i]
        if space(c):
            i += 1
            continue
        s = i
        if letter(c):
            i += 1
            while True:
                while i < n and letter(text[i]): i += 1
                if i + 1 < n and text[i] in JOIN and letter(text[i + 1]): i += 1
                else: break
        elif digit(c):
            while i < n and digit(text[i]): i += 1
        else:
            i += 1
        yield s, text[s:i]


def norm(tok):
    return tok.lower().replace("’", "'")


def events(text, lang):
    """Yield (history, kind, target, start, raw) for every word token; history is a live
    list, so copy it to keep it.
    kind is "space", "punct", "start" or None (not a suggestion point)."""
    hist, prev_end, prev_word, valid = [START], 0, False, WORD[lang].fullmatch
    for s, tok in tokens(text):
        sep = text[prev_end:s]
        prev_end = s + len(tok)
        if "\n" in sep and hist[-1] != START:
            hist.append(START)
            prev_word = False
        low = norm(tok)
        if valid(low):
            if hist[-1] == START: kind = "start"
            elif prev_word and sep: kind = "space"
            elif not prev_word and sep and hist[-1] in (",", ":", "—"): kind = "punct"
            else: kind = None
            yield hist, kind, low, s, tok
            hist.append(low)
            prev_word = True
        else:
            prev_word = False
            if tok in SKIP: continue
            hist.append(BOUNDARY.get(tok, X))


def taboo(word, lang, blocked):
    if word in TATOEBA_ARTIFACTS[lang]:
        return True
    return taboo_filter.is_taboo(word, lang, blocked)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""): h.update(chunk)
    return h.hexdigest()


def verify(directory):
    for name, (_, digest) in SOURCES.items():
        path = directory / name
        if not path.exists(): raise SystemExit(f"Missing {path}; run with --download")
        if sha256(path) != digest: raise SystemExit(f"SHA-256 mismatch for {path}")


def ensure_dhplt_clean(directory: Path, lang: str, zst_name: str) -> Path:
    """Deterministically materialize DHPLT_SENT_LIMIT clean quality sentences (cached in modern-build/)."""
    out = directory / "modern-build" / f"dhplt-clean-{lang}.txt.gz"
    if out.exists() and out.stat().st_size > 1_000_000:
        return out
    out.parent.mkdir(parents=True, exist_ok=True)
    src = directory / zst_name
    print(f"Materializing {DHPLT_SENT_LIMIT:,} clean sentences from {zst_name} ...", file=sys.stderr, flush=True)
    proc = subprocess.Popen(["zstd", "-dc", str(src)], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    seen = set()
    sents = []
    spam_re = DOC_SPAM_RE[lang]
    for raw_line in proc.stdout:
        try:
            obj = json.loads(raw_line)
        except Exception:
            continue
        scores = obj.get("doc_scores") or []
        if scores and scores[0] < 7.5:
            continue
        text = obj.get("text") or ""
        if not text or spam_re.search(text):
            continue
        for s in SENT_SPLIT.split(text):
            s = " ".join(s.split()).strip()
            if not (20 <= len(s) <= 260):
                continue
            if "http://" in s or "https://" in s or "www." in s:
                continue
            k = dedup_key(s)
            if not k or k in seen:
                continue
            seen.add(k)
            sents.append(s)
            if len(sents) >= DHPLT_SENT_LIMIT:
                break
        if len(sents) >= DHPLT_SENT_LIMIT:
            break
    proc.terminate()
    proc.wait()
    part = out.with_suffix(".gz.part")
    with gzip.GzipFile(filename="", mode="wb", fileobj=open(part, "wb"), mtime=0) as gz:
        gz.write(("\n".join(sents) + "\n").encode("utf-8"))
    part.replace(out)
    print(f"  Cached {out.name}: {len(sents):,} sentences ({out.stat().st_size:,} B)", file=sys.stderr, flush=True)
    return out


def sentences(directory, name, lang=None):
    path = directory / name
    if name.endswith(".bz2"):
        with bz2.open(path, "rt", encoding="utf-8", errors="replace") as f:
            for line in f: yield line.rstrip("\n").split("\t", 2)[-1]
    elif name.endswith(".jsonl.zst"):
        clean = ensure_dhplt_clean(directory, lang or ("ru" if "-ru-" in name else "en"), name)
        with gzip.open(clean, "rt", encoding="utf-8", errors="replace") as f:
            for line in f: yield line.rstrip("\n")
    elif name.endswith(".txt.gz"):
        with gzip.open(path, "rt", encoding="utf-8", errors="replace") as f:
            for line in f: yield line.rstrip("\n")
    else:
        stem = name[:-len(".tar.gz")]
        with tarfile.open(path, "r:gz") as tar:
            member = None
            for m in tar.getmembers():
                if m.isfile() and m.name.endswith("-sentences.txt"):
                    member = m
                    break
            raw = tar.extractfile(member)
            for line in io.TextIOWrapper(raw, encoding="utf-8", errors="replace"):
                yield line.rstrip("\n").split("\t", 1)[-1]


def dedup_key(text):
    return re.sub(r"\W+", " ", text.lower()).strip()


def corpus(directory, lang, name, keep=lambda key: True):
    seen = set()
    for text in sentences(directory, CORPORA[lang][name], lang):
        key = dedup_key(text)
        if not key or key in seen or not keep(key): continue
        seen.add(key)
        yield text


def capital_i(word, lang):
    return lang == "en" and (word == "i" or word.startswith("i'"))


def load_valid_only(directory: Path, lang: str) -> set[str]:
    p = directory / "modern-build" / f"valid-only-{lang}.txt"
    if not p.exists():
        return set()
    return {w.strip().lower() for w in p.read_text(encoding="utf-8").splitlines() if w.strip()}


def count(lang, corpora):
    """corpora: {name: iterable of sentences}. Returns weighted bigram and trigram counts.
    A capitalised word inside a sentence is a name ("Том", "Москвы"), so it never counts
    as a follower; sentence-initial forms of words that are mostly capitalised inside
    sentences of that corpus are dropped for the same reason."""
    c2, c3 = collections.defaultdict(collections.Counter), collections.defaultdict(collections.Counter)
    for name, texts in corpora.items():
        l2, l3 = collections.defaultdict(collections.Counter), collections.defaultdict(collections.Counter)
        s2, s3, caps, n = collections.defaultdict(collections.Counter), collections.defaultdict(collections.Counter), collections.Counter(), 0
        for text in texts:
            for hist, _, word, _, raw in events(text, lang):
                n += 1
                if hist[-1] == START:
                    d2, d3 = s2, s3
                else:
                    upper = raw[0].isupper() and not capital_i(word, lang)
                    caps[(word, upper)] += 1
                    if upper: continue
                    d2, d3 = l2, l3
                if hist[-1] != X: d2[hist[-1]][word] += 1
                if len(hist) >= 2 and X not in hist[-2:]: d3[(hist[-2], hist[-1])][word] += 1
        for src, dst in ((s2, l2), (s3, l3)):
            for ctx, cnt in src.items():
                for word, k in cnt.items():
                    if caps[(word, True)] <= caps[(word, False)]: dst[ctx][word] += k
        scale = WEIGHTS[name] * 1e7 / max(n, 1)
        for table, local in ((c2, l2), (c3, l3)):
            for ctx, cnt in local.items():
                if sum(cnt.values()) < 2: continue
                dst = table[ctx]
                for word, k in cnt.items(): dst[word] += k * scale
        print(f"{lang} {name}: {n} words", file=sys.stderr, flush=True)
    return c2, c3


def build(lang, c2, c3, blocked, budget=None, valid_only=None):
    max2, max3 = budget or BUDGET[lang]
    vo = valid_only or set()
    def ok(word, ctx_last):
        if word == ctx_last or word in vo or taboo(word, lang, blocked): return False
        return len(word) > 1 or word in SINGLE[lang]
    def bad_ctx(ctx):
        return any(t not in (START, ",", ":", "—") and (t in vo or taboo(t, lang, blocked)) for t in ctx)
    def ranked(ctx, cnt, minc):
        total = sum(cnt.values())
        return total, [(w, c / total) for w, c in cnt.most_common() if ok(w, ctx[-1]) and c >= minc][:K]
    bi = {}
    for ctx, cnt in c2.items():
        if bad_ctx((ctx,)): continue
        total, top = ranked((ctx,), cnt, 2.0)
        if top: bi[ctx] = (total, top)
    tri = []
    for ctx, cnt in c3.items():
        if bad_ctx(ctx): continue
        total, top = ranked(ctx, cnt, 3.0)
        if not top: continue
        back = bi.get(ctx[1], (0, []))[1]
        scores = dict(top)
        for w, p in back: scores[w] = max(scores.get(w, 0), 0.4 * p)
        merged = sorted(scores, key=lambda w: (-scores[w], w))[:K]
        if merged != [w for w, _ in back]: tri.append((total, ctx, merged))
    bi = sorted(((t, c, [w for w, _ in top]) for c, (t, top) in bi.items()), key=lambda r: (-r[0], r[1]))[:max2]
    tri = sorted(tri, key=lambda r: (-r[0], r[1]))[:max3]
    return {c: f for _, c, f in bi}, {c: f for _, c, f in tri}


def shown(word, lang):
    return "I" + word[1:] if capital_i(word, lang) else word


def varint(out, value):
    while True:
        b = value & 0x7F
        value >>= 7
        out.append(b | 0x80 if value else b)
        if not value: return


def encode(tables):
    out = bytearray(struct.pack(">IB", MAGIC, len(tables)))
    for lang, (bi, tri) in tables.items():
        words = {shown(w, lang) for f in list(bi.values()) + list(tri.values()) for w in f}
        words |= set(bi) | {t for c in tri for t in c}
        vocab = sorted(words)  # code-point order == Java String order for BMP text
        ids = {w: i for i, w in enumerate(vocab)}
        out += lang.encode()
        varint(out, len(vocab))
        for w in vocab:
            b = w.encode("utf-8")
            varint(out, len(b))
            out += b
        rows = lambda f: [ids[shown(w, lang)] for w in f]
        varint(out, len(bi))
        last = -1
        for ctx in sorted(bi, key=ids.get):
            varint(out, ids[ctx] - last - 1)
            last = ids[ctx]
            f = rows(bi[ctx]); varint(out, len(f))
            for i in f: varint(out, i)
        varint(out, len(tri))
        last = -1
        for ctx in sorted(tri, key=lambda c: (ids[c[0]], ids[c[1]])):
            key = ids[ctx[0]] * len(vocab) + ids[ctx[1]]
            varint(out, key - last - 1)
            last = key
            f = rows(tri[ctx]); varint(out, len(f))
            for i in f: varint(out, i)
    return bytes(out)


def blocked_words(directory):
    return taboo_filter.load_blocked_en(directory)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("source_dir", type=Path, help="directory with the pinned source files")
    parser.add_argument("--download", action="store_true", help="download missing source files first")
    parser.add_argument("--check", action="store_true", help="fail if the asset differs instead of writing it")
    parser.add_argument("--dump", type=Path, help="also write a readable TSV of the tables here")
    args = parser.parse_args()
    if args.download:
        import urllib.request
        args.source_dir.mkdir(parents=True, exist_ok=True)
        for name, (url, _) in SOURCES.items():
            dest = args.source_dir / name
            if not dest.exists() and url:
                dest.parent.mkdir(parents=True, exist_ok=True)
                urllib.request.urlretrieve(url, dest)
    verify(args.source_dir)
    blocked = blocked_words(args.source_dir)
    tables = {}
    for lang in CORPORA:
        vo = load_valid_only(args.source_dir, lang)
        c2, c3 = count(lang, {n: corpus(args.source_dir, lang, n) for n in CORPORA[lang]})
        tables[lang] = build(lang, c2, c3, blocked, valid_only=vo)
        print(f"{lang}: {len(tables[lang][0])} bigram, {len(tables[lang][1])} trigram contexts", file=sys.stderr)
    data = encode(tables)
    if args.dump:
        with open(args.dump, "w", encoding="utf-8") as f:
            for lang, (bi, tri) in tables.items():
                for c, w in sorted(bi.items()): f.write("\t".join([lang, c, "", *(shown(x, lang) for x in w)]) + "\n")
                for c, w in sorted(tri.items()): f.write("\t".join([lang, *c, *(shown(x, lang) for x in w)]) + "\n")
    if args.check:
        if not ASSET.exists() or ASSET.read_bytes() != data: raise SystemExit("next-words.bin does not match the sources")
    else:
        ASSET.write_bytes(data)
    print(f"next-words.bin: {len(data)} bytes, sha256 {hashlib.sha256(data).hexdigest()}", file=sys.stderr)


if __name__ == "__main__":
    main()
