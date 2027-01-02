#!/usr/bin/env python3
"""Build modern RU/EN swipe lexicons (app/src/main/assets/dictionaries/{ru,en}-modern.txt)
and intermediate verified pools for prepare-typing-models.py (Variant C + Hybrid tiers).

Sources (all pinned by SHA-256 / commit SHA):
- Kaikki.org Wiktionary extracts (CC BY-SA 3.0/4.0, Oct-Nov 2026)
- DHPLT 2024_2025 diachronic web corpora (CC0 1.0, Dec 2025)
- HPLT 3.0 Interactive Discussion / Spoken 2023-2024 conversational slices (CC0 1.0)
- Leipzig Corpora Collection rus_news_2024_1M & eng_news_2025_1M (CC BY 4.0)
- ESDB v2 / SCOWL (en-wl/wordlist, permissive) & MIT cspell-dicts (EN)
- Wikimedia top-viewed articles 2025-2026 (CC0 pageviews / CC BY-SA 4.0 titles)
- Curated versioned lexicon data/modern-lexicon/{ru-lemmas,en-words}.tsv + modern_morph.py

Usage:
    python3 scripts/prepare-modern-lexicon.py /Users/maksimnikolaev/.cache/gigakb-nw
"""
from __future__ import annotations

import argparse
import collections
import gzip
import io
import json
import math
import re
import statistics
import subprocess
import sys
import tarfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(Path(__file__).resolve().parent))

import modern_morph
import spoken_frequency
import taboo_filter

DICT_DIR = ROOT / "app/src/main/assets/dictionaries"
CURATED_DIR = ROOT / "data/modern-lexicon"

RU_ALPHA_RE = re.compile(r"^[а-яё]{2,40}$")
EN_ALPHA_RE = re.compile(r"^[a-z]{2,40}$")
RU_WORD_RE = re.compile(r"^[а-яё]+(?:-[а-яё]+)*$")
EN_WORD_RE = re.compile(r"^[a-z]+(?:'[a-z]+|-[a-z]+)*$")
TOKEN_RE = {
    "ru": re.compile(r"[а-яёА-ЯЁ]+(?:-[а-яёА-ЯЁ]+)*"),
    "en": re.compile(r"[a-zA-Z]+(?:'[a-zA-Z]+|-[a-zA-Z]+)*"),
}
ACCENT_RE = re.compile(r"[\u0300\u0301\u0302\u0308]")
REPEATED3_RE = re.compile(r"(.)\1\1")

# Exclude archaic/obsolete/non-word Wiktionary entries
BAD_WIKT_TAGS = frozenset({
    "archaic", "obsolete", "dated", "historical", "pre-1918", "misspelling",
    "table-tags", "inflection-template", "romanization", "error-unknown-tag",
    "letter", "symbol", "punctuation", "character", "proverb", "phrase",
})
BAD_ENTRY_TAGS = frozenset({
    "archaic", "obsolete", "misspelling", "pre-1918",
})

# Document-level SEO spam filter for web crawls (casino, betting, darknet, pharma spam)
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
BAD_WIKT_POS = frozenset({
    "hard-redirect", "soft-redirect", "symbol", "punct", "character",
    "phrase", "proverb", "affix", "prefix", "suffix", "infix", "circumfix",
    "combining_form", "romanization", "contraction",
})
MODERN_RU_CAT_HINTS = (
    "неологизм", "интернет", "компьютерн", "жаргон", "сленг", "молодёжн",
    "разговорн", "нейронн", "информатик", "программирован", "финтех", "криптовалют",
)
MODERN_EN_CAT_HINTS = (
    "neologism", "internet slang", "slang", "computing", "artificial intelligence",
    "social media", "video game", "cryptocurrency", "software", "programming",
)

# Common anchor words present in both legacy swipe lists and modern corpora for weight calibration
ANCHORS = {
    "ru": ["интернет", "телефон", "работа", "деньги", "фильм", "город", "время", "вопрос", "музыка", "компания"],
    "en": ["internet", "phone", "work", "money", "movie", "city", "time", "question", "music", "company"],
}

# Budgets for {ru,en}-modern.txt (compact APK footprint, high quality)
MODERN_SWIPE_CAP = {"ru": 25_000, "en": 15_000}
DHPLT_MAX_DOCS = {"ru": 65_000, "en": 65_000}

# Known typo traps that must NEVER leak into modern clean pools
RU_BLOCKED_TRAPS = frozenset({
    "пожалуста", "вобще", "зделать", "сечас", "извените", "превет", "спасиба",
    "харашо", "будующий", "вообщем", "симпотичный", "девченка",
    "чтото", "ктото", "както", "гдето", "почемуто", "кудато", "откудато",
    "когдато", "какойто", "какаято", "какоето", "какието", "всетаки", "всётаки",
    "изза", "изпод", "порусски", "поанглийски", "помоему", "потвоему", "посвоему",
    "чтонибудь", "ктонибудь", "какнибудь", "гденибудь", "какойнибудь",
})
EN_BLOCKED_TRAPS = frozenset({
    "teh", "adn", "becuase", "recieve", "definately", "seperate", "tommorow",
    "wrld", "keybaord", "thnaks", "problme", "messgae", "langauge", "algoritm",
    "enviroment", "goverment", "freind", "thier", "wrod", "taht", "waht",
    "wiht", "fomr", "heklo", "helo", "ypu", "soom",
    "dont", "cant", "wont", "didnt", "doesnt", "isnt", "arent", "wasnt",
    "werent", "wouldnt", "couldnt", "shouldnt", "havent", "hasnt", "hadnt",
    "youre", "theyre", "thats", "whats", "whos", "heres", "theres", "wheres",
    "ive", "youve", "weve", "theyve", "im", "hes", "shes", "itll", "youll",
    "theyll", "youd", "theyd", "hed", "shouldve", "wouldve", "couldve",
})

# High-spam SEO / gambling / darknet words observed in web crawls (never promote into modern swipe)
SPAM_EXCLUDE = {
    "ru": frozenset({
        "букмекер", "букмекера", "букмекерская", "букмекерских", "букмекерской",
        "казино", "слоты", "гидра", "гидры", "кракен", "кракена", "мефедрон",
        "героин", "кокаин", "наркотик", "наркотики", "порно", "порнуха", "интим",
        "проститутки", "эскортницы", "татоэба", "татоэбе", "зири",
    }),
    "en": frozenset({
        "baccarat", "pokies", "microgaming", "bookmaker", "bookmakers", "casino",
        "casinos", "betting", "bettors", "bankroll", "cannabidiol", "cannabinoid",
        "cannabinoids", "darknet", "ziri", "yanni", "rima", "mennad", "skura",
        "fadil", "kabyle", "kabylie", "tatoeba",
    }),
}


def strip_accents_ru(s: str) -> str:
    # Preserve 'ё'/'Ё' (U+0451/U+0401) while removing combining acute/grave accents!
    return ACCENT_RE.sub("", s)


def load_existing_swipe(path: Path, limit: int | None = None) -> dict[str, int]:
    d: dict[str, int] = {}
    if not path.exists():
        return d
    with open(path, "r", encoding="utf-8") as f:
        for i, line in enumerate(f):
            if limit is not None and i >= limit:
                break
            parts = line.strip().rsplit(" ", 1)
            if len(parts) == 2 and parts[1].isdigit():
                w = parts[0].lower()
                wt = int(parts[1])
                if wt > d.get(w, 0):
                    d[w] = wt
    return d


def load_curated_ru() -> tuple[dict[str, str], dict[str, str], set[str], dict[str, str], dict[str, str]]:
    """Return (form->tier, lemma_forms->tier_for_lemma_only, valid_only_forms, caps_map, yo_map)."""
    form_tier: dict[str, str] = {}
    lemma_tier: dict[str, str] = {}
    valid_only: set[str] = set()
    caps: dict[str, str] = {}
    yo_map: dict[str, str] = {}
    tier_prio = {"core": 3, "brand": 3, "colloquial": 2, "valid_only": 1}

    for line in (CURATED_DIR / "ru-lemmas.tsv").read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        lemma, morph, tier, cap_hint, yo_flag = line.split("\t")
        lemma = lemma.lower()
        forms = modern_morph.expand_ru(lemma, morph)
        if tier == "valid_only":
            for f in forms:
                valid_only.add(f)
            continue
        lemma_tier[lemma] = tier
        if "ё" in lemma:
            lemma_tier[lemma.replace("ё", "е")] = tier
        for f in forms:
            prev = form_tier.get(f)
            if prev is None or tier_prio[tier] > tier_prio[prev]:
                form_tier[f] = tier
        if cap_hint == "1":
            for f in forms:
                if "-" not in f:
                    caps[f] = "96"
        if yo_flag == "1" and "ё" in lemma:
            for f in forms:
                if "ё" in f:
                    plain = f.replace("ё", "е")
                    if plain != f:
                        yo_map[plain] = f

    # Ensure valid_only never shadows an explicit core/brand/colloquial word
    valid_only -= set(form_tier.keys())
    return form_tier, lemma_tier, valid_only, caps, yo_map


def load_curated_en() -> tuple[dict[str, str], dict[str, str], set[str], dict[str, str]]:
    form_tier: dict[str, str] = {}
    lemma_tier: dict[str, str] = {}
    valid_only: set[str] = set()
    caps: dict[str, str] = {}
    tier_prio = {"core": 3, "brand": 3, "colloquial": 2, "valid_only": 1}

    for line in (CURATED_DIR / "en-words.tsv").read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        word, morph, tier, cap_hint = line.split("\t")
        word = word.lower()
        forms = modern_morph.expand_en(word, morph)
        if tier == "valid_only":
            for f in forms:
                valid_only.add(f)
            continue
        lemma_tier[word] = tier
        for f in forms:
            prev = form_tier.get(f)
            if prev is None or tier_prio[tier] > tier_prio[prev]:
                form_tier[f] = tier
        if cap_hint == "1":
            for f in forms:
                if "-" not in f:
                    caps[f] = "96"

    valid_only -= set(form_tier.keys())
    return form_tier, lemma_tier, valid_only, caps


def parse_kaikki_ru(path: Path) -> tuple[set[str], set[str], set[str]]:
    """Parse kaikki-ruwiktionary.jsonl.gz -> (all_clean_forms, modern_tagged_forms, proper_title_words)."""
    all_forms: set[str] = set()
    modern_forms: set[str] = set()
    proper_title: set[str] = set()
    rejected_lemmas: set[str] = set(RU_BLOCKED_TRAPS)
    direct_good_lemmas: set[str] = set()
    form_of_links: dict[str, set[str]] = collections.defaultdict(set)

    print(f"Parsing {path.name} ...", file=sys.stderr, flush=True)
    n_entries = 0
    with gzip.open(path, "rt", encoding="utf-8", errors="replace") as f:
        for line in f:
            if '"lang_code": "ru"' not in line:
                continue
            try:
                obj = json.loads(line)
            except Exception:
                continue
            if obj.get("lang_code") != "ru":
                continue
            pos = obj.get("pos", "")
            if pos in BAD_WIKT_POS:
                continue
            raw_word = strip_accents_ru((obj.get("word") or "").strip())
            if not raw_word or " " in raw_word:
                continue
            low = raw_word.lower()
            if not RU_WORD_RE.match(low) or not (2 <= len(low) <= 36):
                continue
            if low in RU_BLOCKED_TRAPS:
                rejected_lemmas.add(low)
                continue

            # Check sense tags for obsolete/archaic/misspelling entries
            senses = obj.get("senses") or []
            entry_tags = set(obj.get("tags") or [])
            if entry_tags & BAD_ENTRY_TAGS:
                rejected_lemmas.add(low)
                continue
            if senses:
                good_senses = [s for s in senses if not (set(s.get("tags") or []) & BAD_ENTRY_TAGS)]
                if not good_senses:
                    rejected_lemmas.add(low)
                    continue
                targets = set()
                all_form_of = True
                for s in good_senses:
                    refs = (s.get("form_of") or []) + (s.get("alt_of") or [])
                    if refs:
                        for r in refs:
                            rw = strip_accents_ru((r.get("word") or "").strip()).lower() if isinstance(r, dict) else ""
                            if rw:
                                targets.add(rw)
                    else:
                        all_form_of = False
                if all_form_of and targets:
                    form_of_links[low].update(targets)
                else:
                    direct_good_lemmas.add(low)
            else:
                direct_good_lemmas.add(low)

            n_entries += 1
            cats_str = " ".join(obj.get("categories") or []).lower()
            senses_tags_str = " ".join(
                t for s in senses for t in ((s.get("tags") or []) + (s.get("raw_tags") or []))
            ).lower()
            is_modern = any(h in cats_str or h in senses_tags_str for h in MODERN_RU_CAT_HINTS)

            if raw_word[0].isupper() and raw_word[1:].islower() and pos == "name" and low.isalpha():
                proper_title.add(low)

            entry_forms = {low}
            if "ё" in low:
                entry_forms.add(low.replace("ё", "е"))
            for fm in obj.get("forms") or []:
                ftags = set(fm.get("tags") or [])
                if ftags & BAD_WIKT_TAGS:
                    continue
                fstr = strip_accents_ru((fm.get("form") or "").strip()).lower()
                if not fstr or " " in fstr or fstr in RU_BLOCKED_TRAPS:
                    continue
                if RU_WORD_RE.match(fstr) and 2 <= len(fstr) <= 36:
                    entry_forms.add(fstr)
                    if "ё" in fstr:
                        entry_forms.add(fstr.replace("ё", "е"))

            all_forms.update(entry_forms)
            if is_modern:
                modern_forms.update(entry_forms)

    bad_only = rejected_lemmas - direct_good_lemmas
    purged_inflections = {
        w for w, tgts in form_of_links.items()
        if w not in direct_good_lemmas and tgts and tgts <= bad_only
    }
    all_forms -= (bad_only | purged_inflections)
    modern_forms -= (bad_only | purged_inflections)

    print(
        f"  Kaikki RU: {n_entries:,} entries -> {len(all_forms):,} clean forms ({len(modern_forms):,} modern/slang/tech-tagged, purged {len(purged_inflections):,} bad-lemma inflections)",
        file=sys.stderr, flush=True,
    )
    return all_forms, modern_forms, proper_title


def parse_kaikki_en(path: Path) -> tuple[set[str], set[str], set[str]]:
    """Parse kaikki-en-dict.jsonl.gz -> (all_clean_forms, modern_tagged_forms, proper_title_words)."""
    all_forms: set[str] = set()
    modern_forms: set[str] = set()
    proper_title: set[str] = set()
    rejected_lemmas: set[str] = set(EN_BLOCKED_TRAPS)
    direct_good_lemmas: set[str] = set()
    form_of_links: dict[str, set[str]] = collections.defaultdict(set)

    print(f"Parsing {path.name} ...", file=sys.stderr, flush=True)
    n_entries = 0
    with gzip.open(path, "rt", encoding="utf-8", errors="replace") as f:
        for line in f:
            try:
                obj = json.loads(line)
            except Exception:
                continue
            if obj.get("lang_code") != "en":
                continue
            pos = obj.get("pos", "")
            if pos in BAD_WIKT_POS:
                continue
            raw_word = (obj.get("word") or "").strip()
            if not raw_word or " " in raw_word:
                continue
            low = raw_word.lower()
            if not EN_WORD_RE.match(low) or not (2 <= len(low) <= 36):
                continue
            if low in EN_BLOCKED_TRAPS:
                rejected_lemmas.add(low)
                continue

            senses = obj.get("senses") or []
            entry_tags = set(obj.get("tags") or [])
            if entry_tags & BAD_ENTRY_TAGS:
                rejected_lemmas.add(low)
                continue
            if senses:
                good_senses = [s for s in senses if not (set(s.get("tags") or []) & BAD_ENTRY_TAGS)]
                if not good_senses:
                    rejected_lemmas.add(low)
                    continue
                targets = set()
                all_form_of = True
                for s in good_senses:
                    refs = (s.get("form_of") or []) + (s.get("alt_of") or [])
                    if refs:
                        for r in refs:
                            rw = (r.get("word") or "").strip().lower() if isinstance(r, dict) else ""
                            if rw:
                                targets.add(rw)
                    else:
                        all_form_of = False
                if all_form_of and targets:
                    form_of_links[low].update(targets)
                else:
                    direct_good_lemmas.add(low)
            else:
                direct_good_lemmas.add(low)

            n_entries += 1
            cats_str = " ".join(
                (c.get("name", "") if isinstance(c, dict) else str(c))
                for c in (obj.get("categories") or [])
            ).lower()
            senses_tags_str = " ".join(
                t for s in senses for t in ((s.get("tags") or []) + (s.get("raw_tags") or []))
            ).lower()
            is_modern = any(h in cats_str or h in senses_tags_str for h in MODERN_EN_CAT_HINTS)

            if raw_word[0].isupper() and raw_word[1:].islower() and pos == "name" and low.isalpha():
                proper_title.add(low)

            entry_forms = {low}
            for fm in obj.get("forms") or []:
                ftags = set(fm.get("tags") or [])
                if ftags & BAD_WIKT_TAGS:
                    continue
                fstr = (fm.get("form") or "").strip().lower()
                if not fstr or " " in fstr or fstr in EN_BLOCKED_TRAPS:
                    continue
                if EN_WORD_RE.match(fstr) and 2 <= len(fstr) <= 36:
                    entry_forms.add(fstr)

            all_forms.update(entry_forms)
            if is_modern:
                modern_forms.update(entry_forms)

    bad_only = rejected_lemmas - direct_good_lemmas
    purged_inflections = {
        w for w, tgts in form_of_links.items()
        if w not in direct_good_lemmas and tgts and tgts <= bad_only
    }
    all_forms -= (bad_only | purged_inflections)
    modern_forms -= (bad_only | purged_inflections)

    print(
        f"  Kaikki EN: {n_entries:,} entries -> {len(all_forms):,} clean forms ({len(modern_forms):,} modern/slang/tech-tagged, purged {len(purged_inflections):,} bad-lemma inflections)",
        file=sys.stderr, flush=True,
    )
    return all_forms, modern_forms, proper_title


def load_esdb_and_cspell(modern_dir: Path) -> tuple[set[str], set[str]]:
    """Load ESDB v2 + MIT cspell-dicts for EN -> (all_clean_en, modern_tech_slang_en)."""
    all_en: set[str] = set()
    modern_en: set[str] = set()

    # ESDB scowl-pre.txt (format: '<level> <word> ...' or plain word; take clean lowercase alphabetic/contraction)
    scowl_path = modern_dir / "esdb-scowl-pre.txt"
    if scowl_path.exists():
        for line in scowl_path.read_text(encoding="utf-8", errors="replace").splitlines():
            if not line or line.startswith("#"):
                continue
            # scowl-pre lines look like: "35 <pos>: word ..." or "word"
            m = re.search(r":\s*([A-Za-z][A-Za-z'-]{1,35})\b", line)
            tok = m.group(1).lower() if m else line.split()[0].lower()
            if EN_WORD_RE.match(tok) and tok not in EN_BLOCKED_TRAPS:
                all_en.add(tok)

    # ESDB modern lists (coca_llm, extra, hacker)
    for fn in ("esdb-coca-llm.txt", "esdb-extra.txt", "esdb-hacker.txt"):
        p = modern_dir / fn
        if not p.exists():
            continue
        for line in p.read_text(encoding="utf-8", errors="replace").splitlines():
            line = line.split("#", 1)[0].strip()
            if not line:
                continue
            for tok in re.findall(r"[A-Za-z][A-Za-z'-]{1,35}", line):
                low = tok.lower()
                if EN_WORD_RE.match(low) and low not in EN_BLOCKED_TRAPS:
                    all_en.add(low)
                    modern_en.add(low)

    # MIT cspell-dicts files
    for p in sorted(modern_dir.glob("cspell-*.txt")):
        for line in p.read_text(encoding="utf-8", errors="replace").splitlines():
            line = line.split("#", 1)[0].strip()
            if not line or line.startswith(("!", "+", "~")):
                continue
            # Strip cspell casing markers or compound separators
            tok = line.strip().split()[0].lower()
            if EN_WORD_RE.match(tok) and 2 <= len(tok) <= 36 and tok not in EN_BLOCKED_TRAPS:
                all_en.add(tok)
                modern_en.add(tok)

    print(
        f"  ESDB v2 + MIT cspell: {len(all_en):,} EN words ({len(modern_en):,} modern/tech/slang)",
        file=sys.stderr, flush=True,
    )
    return all_en, modern_en


def load_wikimedia_top_brands(modern_dir: Path, lang: str) -> tuple[set[str], set[str], dict[str, int]]:
    """Extract clean single-word high-pageview titles from Wikimedia 2025-2026 top views."""
    p = modern_dir / f"wikimedia-top-{lang}.tsv"
    if not p.exists():
        return set(), set(), {}
    rx = RU_ALPHA_RE if lang == "ru" else EN_ALPHA_RE
    brands: set[str] = set()
    title_brands: set[str] = set()
    views_map: dict[str, int] = {}
    for line in p.read_text(encoding="utf-8").splitlines():
        parts = line.split("\t")
        if len(parts) != 2:
            continue
        title, v_str = parts[0], parts[1]
        if "_" in title or "(" in title or "," in title or "." in title:
            continue
        low = title.lower()
        if not rx.match(low) or len(low) < 3:
            continue
        v = int(v_str)
        if v >= 50_000:
            brands.add(low)
            if title[0].isupper() and title[1:].islower():
                title_brands.add(low)
            views_map[low] = max(views_map.get(low, 0), v)
    print(f"  Wikimedia top-viewed {lang.upper()}: {len(brands):,} single-word high-traffic titles ({len(title_brands):,} Title-Case)", file=sys.stderr, flush=True)
    return brands, title_brands, views_map


def count_modern_corpora(source_dir: Path, lang: str) -> tuple[collections.Counter, collections.Counter, int, collections.Counter]:
    """Count TF and DF across DHPLT 2024_2025 + HPLT3 ID 2023-2024 + Leipzig News 2024/2025,
    plus baseline TF on Leipzig web 2018/2019 for diachronic burst detection."""
    tok_re = TOKEN_RE[lang]
    tf = collections.Counter()
    df = collections.Counter()
    total_tokens = 0

    # 1. DHPLT 2024_2025 (CC0) — quality filtered by doc_scores[0] >= 7.5 + anti-SEO spam doc filter
    dhplt_path = source_dir / f"dhplt-{lang}-2024_2025.jsonl.zst"
    max_docs = DHPLT_MAX_DOCS[lang]
    spam_doc_re = DOC_SPAM_RE[lang]
    if dhplt_path.exists():
        print(f"  Streaming DHPLT {dhplt_path.name} (up to {max_docs:,} clean non-spam docs) ...", file=sys.stderr, flush=True)
        proc = subprocess.Popen(["zstd", "-dc", str(dhplt_path.resolve())], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        kept = 0
        skipped_spam = 0
        for raw_line in proc.stdout:
            try:
                obj = json.loads(raw_line)
            except Exception:
                continue
            scores = obj.get("doc_scores") or []
            if scores and scores[0] < 7.5:
                continue
            text = obj.get("text") or ""
            if not text:
                continue
            if spam_doc_re.search(text):
                skipped_spam += 1
                continue
            kept += 1
            seen_doc = set()
            for tok in tok_re.findall(text):
                low = tok.lower()
                tf[low] += 1
                total_tokens += 1
                seen_doc.add(low)
            for w in seen_doc:
                df[w] += 1
            if kept >= max_docs:
                break
        proc.terminate()
        proc.wait()
        if kept != max_docs:
            raise ValueError(f"Incomplete DHPLT sample: {kept}/{max_docs}")
        print(
            f"    DHPLT {lang}: {kept:,} clean docs (skipped {skipped_spam:,} SEO/spam docs), {total_tokens:,} tokens, {len(tf):,} unique",
            file=sys.stderr, flush=True,
        )

    # 2. HPLT 3.0 ID conversational slice (CC0, weighted 2x for conversational relevance)
    id_path = source_dir / "modern" / f"hplt3-id-{lang}.txt.gz"
    if id_path.exists():
        n_id = 0
        with gzip.open(id_path, "rt", encoding="utf-8", errors="replace") as f:
            for line in f:
                seen_s = set()
                for tok in tok_re.findall(line):
                    low = tok.lower()
                    tf[low] += 2
                    total_tokens += 2
                    seen_s.add(low)
                for w in seen_s:
                    df[w] += 1
                n_id += 1
        print(f"    HPLT3 ID {lang}: {n_id:,} conversational sents", file=sys.stderr, flush=True)

    # 3. Leipzig News 2024 (RU) / 2025 (EN)
    news_name = "rus_news_2024_1M.tar.gz" if lang == "ru" else "eng_news_2025_1M.tar.gz"
    news_path = source_dir / news_name
    if news_path.exists():
        n_news = 0
        with tarfile.open(news_path, "r:gz") as tar:
            member = next(m for m in tar.getmembers() if m.isfile() and m.name.endswith("-sentences.txt"))
            raw = tar.extractfile(member)
            with io.TextIOWrapper(raw, encoding="utf-8", errors="replace") as f:
                for line in f:
                    sent = line.rstrip("\r\n").split("\t", 1)[-1]
                    seen_s = set()
                    for tok in tok_re.findall(sent):
                        low = tok.lower()
                        tf[low] += 1
                        total_tokens += 1
                        seen_s.add(low)
                    for w in seen_s:
                        df[w] += 1
                    n_news += 1
        print(f"    Leipzig {news_name}: {n_news:,} sents", file=sys.stderr, flush=True)

    # 4. Pre-2020 baseline (Leipzig web 2019/2018) for diachronic burst detection
    base_name = "rus-ru_web-public_2019_1M.tar.gz" if lang == "ru" else "eng-com_web-public_2018_1M.tar.gz"
    base_path = source_dir / base_name
    base_tf = collections.Counter()
    if base_path.exists():
        with tarfile.open(base_path, "r:gz") as tar:
            member = next(m for m in tar.getmembers() if m.isfile() and m.name.endswith("-sentences.txt"))
            raw = tar.extractfile(member)
            with io.TextIOWrapper(raw, encoding="utf-8", errors="replace") as f:
                for line in f:
                    sent = line.rstrip("\r\n").split("\t", 1)[-1]
                    for tok in tok_re.findall(sent):
                        base_tf[tok.lower()] += 1

    return tf, df, max(total_tokens, 1), base_tf


def calibrate_scale(lang: str, existing_swipe: dict[str, int], tf: collections.Counter, total_tokens: int) -> float:
    ratios = []
    for a in ANCHORS[lang]:
        ew = existing_swipe.get(a, 0)
        pm = tf[a] * 1e6 / total_tokens
        if ew > 0 and pm > 0:
            ratios.append(ew / pm)
    scale = statistics.median(ratios) if ratios else 100.0
    print(f"  Calibration scale {lang.upper()}: {scale:.2f} (from {len(ratios)} anchors)", file=sys.stderr, flush=True)
    return scale


def build_language(source_dir: Path, build_dir: Path, lang: str) -> None:
    print(f"\n=== Building Modern Lexicon for {lang.upper()} ===", file=sys.stderr, flush=True)
    alpha_re = RU_ALPHA_RE if lang == "ru" else EN_ALPHA_RE
    traps = RU_BLOCKED_TRAPS if lang == "ru" else EN_BLOCKED_TRAPS
    spam = SPAM_EXCLUDE[lang]

    # Existing swipe dictionaries
    aosp = load_existing_swipe(DICT_DIR / f"{lang}-aosp.txt")
    spoken = load_existing_swipe(DICT_DIR / f"{lang}.txt", 32_000)
    existing_swipe = dict(aosp)
    for w, wt in spoken.items():
        if wt > existing_swipe.get(w, 0):
            existing_swipe[w] = wt

    # Curated hybrid lexicon
    if lang == "ru":
        cur_form_tier, cur_lemma_tier, valid_only, cur_caps, cur_yo = load_curated_ru()
        wikt_all, wikt_modern, wikt_proper = parse_kaikki_ru(source_dir / "kaikki-ruwiktionary.jsonl.gz")
        extra_all, extra_modern = set(), set()
    else:
        cur_form_tier, cur_lemma_tier, valid_only, cur_caps = load_curated_en()
        cur_yo = {}
        wikt_all, wikt_modern, wikt_proper = parse_kaikki_en(source_dir / "kaikki-en-dict.jsonl.gz")
        extra_all, extra_modern = load_esdb_and_cspell(source_dir / "modern")

    wiki_brands, wiki_title_brands, wiki_views = load_wikimedia_top_brands(source_dir / "modern", lang)
    tf, df, total_tokens, base_tf = count_modern_corpora(source_dir, lang)
    scale = calibrate_scale(lang, existing_swipe, tf, total_tokens)

    # Full verified lexicographic clean_dict (fed into prepare-typing-models.py)
    clean_pool = (wikt_all | extra_all | set(cur_form_tier.keys()) | wiki_brands) - valid_only - traps - spam
    clean_pool = {
        w for w in clean_pool
        if w in cur_form_tier or not REPEATED3_RE.search(w)
    }

    # Select entries for {ru,en}-modern.txt (swipe + suppresses '+ слово')
    # Policy:
    # - NEVER include valid_only, traps, or spam
    # - Curated core/brand: calibrated weight (floor 900 lemma / 220 inflected, cap 40,000)
    # - Curated colloquial: moderate calibrated weight (floor 280 lemma / 90 inflected, cap 3,500)
    # - Auto modern (Wiktionary / ESDB / cspell / Wikimedia): only if missing from existing swipe OR severely underweighted (<=10)
    #   AND attested in modern 2024-2025 corpora (DF >= 12, or DF >= 4 if tagged modern/slang/tech/brand)
    # - Short-word collision caps: len <= 3 -> max 200; len == 4 colloquial/new -> max 600
    swipe_weights: dict[str, int] = {}

    def apply_caps(w: str, wt: int, tier: str) -> int:
        if len(w) <= 3:
            wt = min(wt, 200)
        elif len(w) == 4 and tier in ("colloquial", "auto"):
            wt = min(wt, 600)
        if tier == "colloquial":
            wt = min(wt, 3_500)
        else:
            wt = min(wt, 40_000)
        return max(1, int(round(wt)))

    # 1. All curated core / brand / colloquial forms (guaranteed swipeable!)
    for w, tier in cur_form_tier.items():
        if not alpha_re.match(w):
            continue
        pm = tf[w] * 1e6 / total_tokens
        cal = pm * scale
        is_lemma = w in cur_lemma_tier
        if tier in ("core", "brand"):
            floor = 900 if is_lemma else 220
        else:  # colloquial
            floor = 280 if is_lemma else 90
        wt = apply_caps(w, max(floor, cal), tier)
        # Only write if missing or improves weight meaningfully
        if existing_swipe.get(w, 0) < wt:
            swipe_weights[w] = wt

    # 2. Corpus-attested modern words from Kaikki / ESDB / cspell / Wikimedia
    auto_modern_tags = wikt_modern | extra_modern | wiki_brands
    auto_candidates = []
    for w in clean_pool:
        if w in swipe_weights or not alpha_re.match(w):
            continue
        if w in valid_only:
            continue
        w_df = df[w]
        # Never auto-mine 2-3 letter tokens (prevents ALL-CAPS acronyms & morphemes like
        # "нк", "ый", "ов", "гд", "az", "tx" from hijacking short swipe paths);
        # legitimate short modern words (тг, вк, вб, сбп, пвз, vpn, llm, api, ...) are curated.
        if len(w) <= 3:
            continue
        if w_df < 4:
            continue
        is_tagged = w in auto_modern_tags
        if not is_tagged and w_df < 15:
            continue
        # Only add if missing from existing swipe OR drastically underweighted (<= 10) despite high modern usage
        ew = existing_swipe.get(w, 0)
        pm = tf[w] * 1e6 / total_tokens
        cal = apply_caps(w, max(60, pm * scale), "auto")
        if ew == 0:
            auto_candidates.append((cal, w_df, w))
        elif ew <= 10 and w_df >= 30 and cal >= 250:
            auto_candidates.append((cal, w_df, w))

    auto_candidates.sort(key=lambda item: (-item[0], -item[1], item[2]))
    remaining = max(0, MODERN_SWIPE_CAP[lang] - len(swipe_weights))
    for wt, _, w in auto_candidates[:remaining]:
        swipe_weights[w] = wt

    # Recover zero-frequency entries regardless of their subject. Keep observed
    # subtitle counts in the same units as the existing conversational list.
    # For spellings absent there, use the calibrated modern corpus frequency.
    full, _ = spoken_frequency.load(source_dir, lang)
    for w, old in aosp.items():
        if old != 1 or w in valid_only or w in traps or w in spam:
            continue
        weight = full.get(w, 0)
        if weight <= 1 and df[w] >= 2:
            weight = apply_caps(w, tf[w] * 1e6 / total_tokens * scale, "auto")
        if weight > existing_swipe[w]:
            swipe_weights[w] = max(weight, swipe_weights.get(w, 0))
    for w, count in full.items():
        if count >= 50 and w not in existing_swipe and alpha_re.fullmatch(w) and w in clean_pool:
            swipe_weights[w] = max(count, swipe_weights.get(w, 0))

    # Also recover sub-threshold dictionary forms previously discarded by the
    # builders. As above, use exact subtitle counts, never a hand-assigned floor.
    blocked_en = taboo_filter.load_blocked_en(source_dir) | taboo_filter.EN_SWEAR_FORMS
    for w, count in full.items():
        if (count < 2 or w in existing_swipe or w in valid_only or w in spam or w in traps
                or not (alpha_re.fullmatch(w) or lang == "ru" and RU_WORD_RE.fullmatch(w))):
            continue
        if taboo_filter.is_taboo(w, lang, blocked_en):
            swipe_weights[w] = max(count, swipe_weights.get(w, 0))

    # For curated unambiguous ё-words, keep plain 'е' strictly ahead of 'ё' on tie in swipe
    # so raw SwipeDecoder respects autoYo=OFF and formatSwipeWord(..., autoYo=true) restores 'ё'.
    if lang == "ru":
        for plain, yo_form in cur_yo.items():
            if plain in swipe_weights and yo_form in swipe_weights and swipe_weights[yo_form] >= swipe_weights[plain]:
                swipe_weights[yo_form] = max(1, swipe_weights[plain] - 10)
        # Double-letter everyday word priority on identical swipe path ("в-о-д"):
        # keep everyday "ввод" strictly above encyclopedic genitive plural "вод" (ru-aosp: 2322).
        vod_w = max(existing_swipe.get("вод", 0), swipe_weights.get("вод", 0))
        if vod_w > 0:
            swipe_weights["ввод"] = max(swipe_weights.get("ввод", 0), vod_w + 900)

    # Write app/src/main/assets/dictionaries/{lang}-modern.txt
    modern_out = DICT_DIR / f"{lang}-modern.txt"
    ordered = sorted(swipe_weights.items(), key=lambda kv: (-kv[1], kv[0]))
    with modern_out.open("w", encoding="utf-8", newline="\n") as out:
        for w, wt in ordered:
            out.write(f"{w} {wt}\n")
    print(f"  Wrote {modern_out}: {len(ordered):,} words ({modern_out.stat().st_size:,} B)", file=sys.stderr, flush=True)

    # Write intermediate build files for prepare-typing-models.py
    build_dir.mkdir(parents=True, exist_ok=True)
    (build_dir / f"clean-dict-{lang}.txt").write_text(
        "".join(f"{w}\n" for w in sorted(clean_pool)), encoding="utf-8"
    )
    (build_dir / f"valid-only-{lang}.txt").write_text(
        "".join(f"{w}\n" for w in sorted(valid_only)), encoding="utf-8"
    )
    # Curated core/brand/colloquial guaranteed-in-hextm forms (for brand-new 2025-2026 terms with low 2024 corpus counts)
    cur_core_lines = []
    for w, tier in sorted(cur_form_tier.items()):
        is_lemma = 1 if w in cur_lemma_tier else 0
        cur_core_lines.append(f"{w}\t{tier}\t{is_lemma}\n")
    (build_dir / f"curated-core-{lang}.tsv").write_text("".join(cur_core_lines), encoding="utf-8")

    # Modern capitals hints (curated cap_hint=1 + strict Title-Case high-traffic Wikimedia proper brands)
    caps_out = dict(cur_caps)
    for w in wiki_title_brands:
        if w in wikt_proper and df[w] >= 10:
            caps_out.setdefault(w, "95")
    (build_dir / f"modern-caps-{lang}.tsv").write_text(
        "".join(f"{w}\t{pct}\n" for w, pct in sorted(caps_out.items())), encoding="utf-8"
    )

    if lang == "ru":
        (build_dir / "modern-yo-ru.tsv").write_text(
            "".join(f"{k}\t{v}\n" for k, v in sorted(cur_yo.items())), encoding="utf-8"
        )

    # Diachronic burst report: rising 2024-2025 words NOT yet in curated TSVs (for semi-annual review)
    base_total = max(sum(base_tf.values()), 1)
    bursts = []
    for w, c in tf.items():
        if not alpha_re.match(w) or len(w) < 3 or w in cur_form_tier or w in valid_only:
            continue
        if w in traps or w in spam:
            continue
        if df[w] < 25:
            continue
        pm_now = c * 1e6 / total_tokens
        pm_old = base_tf[w] * 1e6 / base_total
        ratio = (pm_now + 0.2) / (pm_old + 0.2)
        if ratio >= 5.0 and pm_now >= 2.0:
            in_dict = "WIKT" if w in clean_pool else "OOV"
            in_sw = "SWIPE" if (w in existing_swipe or w in swipe_weights) else "NEW"
            bursts.append((ratio * math.log1p(df[w]), ratio, df[w], pm_now, pm_old, in_dict, in_sw, w))
    bursts.sort(reverse=True)
    with (build_dir / f"burst-report-{lang}.tsv").open("w", encoding="utf-8", newline="\n") as bf:
        bf.write("word\tburst_ratio\tdf_2024_2025\tpm_now\tpm_pre2020\tlexicon\tswipe_status\n")
        for _, ratio, wdf, pmn, pmo, ind, insw, w in bursts[:500]:
            bf.write(f"{w}\t{ratio:.2f}\t{wdf}\t{pmn:.2f}\t{pmo:.2f}\t{ind}\t{insw}\n")
    print(f"  Burst report {lang.upper()}: {len(bursts):,} rising candidates (top 500 saved)", file=sys.stderr, flush=True)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source_dir", type=Path, help="directory with cached corpora & modern/ sources")
    args = parser.parse_args()

    build_dir = args.source_dir / "modern-build"
    for lang in ("ru", "en"):
        build_language(args.source_dir, build_dir, lang)


if __name__ == "__main__":
    main()
