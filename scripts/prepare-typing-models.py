#!/usr/bin/env python3
"""Build offline typing models (HXTM v3, HXVB v1, HXTR v1, capitals, ru.yo,
never-suggest.tsv, SHA256SUMS) and held-out Tatoeba evaluation sets for RU & EN.

Usage:
    python3 scripts/prepare-typing-models.py /Users/maksimnikolaev/.cache/gigakb-nw
    python3 scripts/prepare-typing-models.py /Users/maksimnikolaev/.cache/gigakb-nw --download
    python3 scripts/prepare-typing-models.py /Users/maksimnikolaev/.cache/gigakb-nw --check
"""
import argparse
import bz2
import collections
import gc
import gzip
import hashlib
import io
import json
import math
import re
import struct
import subprocess
import sys
import tarfile
import urllib.request
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(Path(__file__).resolve().parent))
import taboo_filter
import spoken_frequency

DICT_DIR = ROOT / "app/src/main/assets/dictionaries"
OUT_DIR = ROOT / "app/src/main/assets/typing"
GATE_DIR = ROOT / "tests/typing-gate"

LEIPZIG = "https://downloads.wortschatz-leipzig.de/corpora/"
HPLT_DIACHRONIC = "https://data.hplt-project.org/three/diachronic/"
EYO_BASE = (
    "https://raw.githubusercontent.com/e2yo/eyo-kernel/"
    "95577dfb33127956d1f5bd70d898e2af0df8cd97/dictionary/"
)

SOURCES = {
    **spoken_frequency.SOURCES,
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
    "rus_wikipedia_2021_1M.tar.gz": (
        LEIPZIG + "rus_wikipedia_2021_1M.tar.gz",
        "f87d687024ccf3b586aa8b666f2928a369aae9064bfc3b22149087e79ec7ab5b",
    ),
    "eng-com_web-public_2018_1M.tar.gz": (
        LEIPZIG + "eng-com_web-public_2018_1M.tar.gz",
        "de8849fe30c7d5bf3502f620093232f4dceca10a6ac19a9ad49f474b62df0a5f",
    ),
    "eng_news_2025_1M.tar.gz": (
        LEIPZIG + "eng_news_2025_1M.tar.gz",
        "7cad9136013d27b6230841558d19c5ab39b18c502dce8ccd3a821fdf74b4081b",
    ),
    "eng_wikipedia_2016_1M.tar.gz": (
        LEIPZIG + "eng_wikipedia_2016_1M.tar.gz",
        "42cc4e689b93a320151fa4378572db9d6c5a5eee6e13c966fdefe77954d6596d",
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
        None,
        "32e961149827f3787d9db0238ecc41d2dadc5e09d66822142d29fc3040a69d24",
    ),
    "modern/hplt3-id-en.txt.gz": (
        None,
        "9f4f39a1656f406d252365a8efc757a495a0ab6c2b1b2b2e67ed061bb6b60673",
    ),
    "ldnoobw-en.txt": (
        "https://raw.githubusercontent.com/LDNOOBW/"
        "List-of-Dirty-Naughty-Obscene-and-Otherwise-Bad-Words/"
        "5faf2ba42d7b1c0977169ec3611df25a3c08eb13/en",
        "af851ecef1d5f212caba17339b12ac39cc2fef7d78c74876f67237644fcee8bd",
    ),
    "eyo-safe.txt": (
        EYO_BASE + "safe.txt",
        "11fc6d9c3cc6d0fff6a21cd642fa6aecbf3f9eb784f84ccd78141f32e51e0693",
    ),
    "eyo-not-safe.txt": (
        EYO_BASE + "not_safe.txt",
        "1c7e62e91a8cf1d619442b1705b47f405f9f3625ef346f8b29306271ac2d8cfe",
    ),
    "russian-words.txt": (
        "https://raw.githubusercontent.com/danakt/russian-words/"
        "d68c007fe9260d2d40ce413f13f77335c5af1e62/russian.txt",
        "ba83a6c3b175e0a2258c775bd0d375aebdb005512bbb03bf85d43181a4786bf8",
    ),
}

CORPORA = {
    "ru": {
        "tatoeba": "rus_sentences.tsv.bz2",
        "dhplt": "dhplt-ru-2024_2025.jsonl.zst",
        "hplt3_id": "modern/hplt3-id-ru.txt.gz",
        "web": "rus-ru_web-public_2019_1M.tar.gz",
        "news": "rus_news_2024_1M.tar.gz",
        "wiki": "rus_wikipedia_2021_1M.tar.gz",
    },
    "en": {
        "tatoeba": "eng_sentences.tsv.bz2",
        "dhplt": "dhplt-en-2024_2025.jsonl.zst",
        "hplt3_id": "modern/hplt3-id-en.txt.gz",
        "web": "eng-com_web-public_2018_1M.tar.gz",
        "news": "eng_news_2025_1M.tar.gz",
        "wiki": "eng_wikipedia_2016_1M.tar.gz",
    },
}

WEIGHTS = {"tatoeba": 1.05, "hplt3_id": 0.60, "dhplt": 0.65, "web": 0.25, "news": 0.35, "wiki": 0.25}
EDITED_CORPORA = frozenset({"tatoeba", "news", "wiki"})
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

# Tatoeba Kabyle/meta artifact tokens excluded from unigrams/hextm
TATOEBA_ARTIFACTS = {
    "ru": frozenset({"татоэба", "татоэбе", "татоэбы", "татоэбу", "зири", "янни", "меннад", "скура"}),
    "en": frozenset({"ziri", "yanni", "rima", "mennad", "skura", "fadil", "kabyle", "kabylie", "tatoeba", "baya"}),
}

# Binary model budgets
HEXTM_CORE_WORDS = {"ru": 160_000, "en": 120_000}
HEXTM_MAX_BYTES = {"ru": 4_100_000, "en": 3_500_000}
HXTR_MAX_TRIGRAMS = {"ru": 300_000, "en": 220_000}
VALIDB_MAX_BYTES = {"ru": 2_450_000, "en": 1_200_000}
VALIDB_MAX_WORDS = {"ru": 850_000, "en": 250_000}
HELDOUT_COUNT = 2_000

WORD = {
    "ru": re.compile(r"[а-яё]+(?:-[а-яё]+)*"),
    "en": re.compile(r"[a-z]+(?:'[a-z]+)*"),
}
SINGLE = {"ru": set("авиксуоя"), "en": {"a", "i"}}
JOIN = set("-'’")
SKIP_QUOTES = set("\"'«»“”„()[]")
SENTENCE_END = set(".!?…")
CAP_BREAK = set(".!?…:;—–-\"'«»“”„()[]")

HELDOUT_ALLOWED_CHARS = {
    "ru": re.compile(r"^[А-Яа-яЁё ,.;:!?—–\-«»\"()…]+$"),
    "en": re.compile(r"^[A-Za-z ,.;:!?—–\-'\"()…]+$"),
}

# Common English apostrophe-dropped forms and broken contraction stems that must never block autocorrect
EN_BROKEN_CONTRACTIONS = frozenset({
    "didn", "doesn", "wouldn", "couldn", "shouldn", "isn", "wasn", "weren",
    "aren", "haven", "hasn", "hadn", "mustn", "needn", "ain", "shan", "mightn",
    "daren", "oughtn",
})
EN_CONTRACTIONS_STRIPPED = frozenset({
    "dont", "cant", "wont", "didnt", "doesnt", "isnt", "arent", "wasnt",
    "werent", "wouldnt", "couldnt", "shouldnt", "havent", "hasnt", "hadnt",
    "mustnt", "neednt", "youre", "theyre", "thats", "whats", "whos", "heres",
    "theres", "wheres", "hows", "whens", "ive", "youve", "weve", "theyve",
    "im", "hes", "shes", "itll", "youll", "theyll", "youd", "theyd", "hed",
    "shouldve", "wouldve", "couldve",
})
EN_TYPO_TRAPS = frozenset({
    "teh", "adn", "becuase", "recieve", "recieved", "recieving", "definately",
    "seperate", "seperated", "seperating", "seperates", "tommorow", "occured", "occuring",
    "wrld", "keybaord", "thnaks", "problme", "messgae", "langauge", "algoritm",
    "enviroment", "goverment", "freind", "thier", "wrod", "taht", "waht",
    "wiht", "fomr", "heklo", "helo", "ypu", "soom",
})
EN_CONTRACTION_STEMS = frozenset({
    "i", "don", "doesn", "didn", "can", "won", "isn", "aren", "wasn", "weren",
    "wouldn", "couldn", "shouldn", "haven", "hasn", "hadn", "mustn", "needn",
    "ain", "shan", "mightn", "daren", "oughtn", "let", "that", "what", "who",
    "where", "when", "why", "how", "there", "here", "it", "he", "she", "we",
    "you", "they", "y", "o", "ma", "ne",
})
EN_CONTRACTION_TAILS = frozenset({"s", "t", "m", "re", "ve", "ll", "d", "clock", "all"})

# Russian hyphen-dropped non-words and high-frequency web typo traps
RU_HYPHEN_DROPPED = frozenset({
    "чтото", "ктото", "както", "гдето", "почемуто", "кудато", "откудато",
    "когдато", "какойто", "какаято", "какоето", "какието", "какогото",
    "какомуто", "какимто", "какомто", "какуюто", "какихто", "какимито",
    "всетаки", "всётаки", "изза", "изпод", "порусски", "поанглийски",
    "помоему", "потвоему", "посвоему", "понашему", "попрежнему", "поновому",
    "похорошему", "подоброму", "повидимому", "чтонибудь", "ктонибудь",
    "какнибудь", "гденибудь", "куданибудь", "когданибудь", "какойнибудь",
    "какаянибудь", "какоенибудь", "какиенибудь", "чтолибо", "ктолибо",
    "каклибо", "гделибо", "когдалибо", "какойлибо", "коекак", "коекто",
    "коечто", "коегде", "вопервых", "вовторых", "втретьих",
})
RU_TYPO_TRAPS = frozenset({
    "пожалуста", "вобще", "зделать", "сечас", "извените", "превет", "спасиба",
    "харашо", "будующий", "вообщем", "симпотичный", "девченка",
})
RU_HYPHEN_PARTICLES = frozenset({
    "то", "нибудь", "либо", "таки", "ка", "де", "с", "по", "из", "во", "в", "кое", "мини", "экс",
})

# Famous Russian е/ё homographs that must NEVER appear in ru.yo (in addition to eyo-not-safe.txt)
RU_YO_NEVER = frozenset({
    "все", "небо", "сел", "лет", "берет", "осел", "мел", "весел",
    "узнаем", "признаем", "передохнем", "совершенный", "совершенная",
    "совершенное", "совершенные", "совершенного", "совершенному",
    "совершенным", "совершенном", "совершенной", "совершенную",
    "совершенных", "совершенными", "падеж", "ведра", "звезды", "жены",
    "сестры", "слезы", "стекла", "щеки", "пчелы", "шелка", "черт",
    "крестный", "поем", "поешь", "чем", "моем", "тема", "лев", "сема",
})

MUST_INCLUDE_YO = {
    "еще": "ещё",
    "елка": "ёлка",
    "еж": "ёж",
    "тетя": "тётя",
    "черный": "чёрный",
    "прием": "приём",
    "самолет": "самолёт",
    "ребенок": "ребёнок",
    "идет": "идёт",
    "живет": "живёт",
    "вперед": "вперёд",
    "счет": "счёт",
    "желтый": "жёлтый",
    "жесткий": "жёсткий",
    "легкий": "лёгкий",
    "теплый": "тёплый",
    "лед": "лёд",
}

MUST_EXCLUDE_YO = (
    "все", "небо", "сел", "лет", "берет", "осел", "мел", "весел",
    "узнаем", "признаем", "передохнем", "совершенный", "падеж",
    "звезды", "тема", "лев",
)

# Function words / pronouns excluded from .capitals (EN 'i' and its contractions are handled explicitly)
FUNCTION_WORDS = {
    "ru": frozenset({
        "я", "ты", "он", "она", "оно", "мы", "вы", "они",
        "меня", "мне", "мной", "мною", "тебя", "тебе", "тобой", "тобою",
        "его", "ему", "им", "нём", "нем", "её", "ее", "ей", "ней", "неё", "нее",
        "нас", "нам", "нами", "вас", "вам", "вами", "их", "ими", "них",
        "мой", "моя", "моё", "мое", "мои", "твой", "твоя", "твоё", "твое", "твои",
        "наш", "наша", "наше", "наши", "ваш", "ваша", "ваше", "ваши",
        "вашего", "вашему", "вашим", "вашем", "вашей", "вашу", "ваших", "вашими",
        "свой", "своя", "своё", "свое", "свои", "себя", "себе", "собой", "собою",
        "это", "этот", "эта", "эти", "этого", "этому", "этим", "этом", "этой", "эту", "этих", "этими",
        "тот", "та", "то", "те", "того", "тому", "тем", "том", "той", "ту", "тех", "теми",
        "весь", "вся", "всё", "все", "всего", "всему", "всем", "всём", "всей", "всю", "всех", "всеми",
        "кто", "что", "какой", "какая", "какое", "какие", "который", "которая", "которое", "которые",
        "где", "когда", "куда", "откуда", "почему", "зачем", "как", "сколько",
        "и", "а", "но", "да", "или", "либо", "ни", "не", "же", "бы", "б", "ли", "ль",
        "в", "во", "на", "с", "со", "к", "ко", "о", "об", "обо", "у", "от", "до", "из",
        "за", "по", "под", "над", "при", "про", "без", "для", "через", "между", "перед",
        "если", "чтобы", "чтоб", "хотя", "потому", "поэтому", "так", "тоже", "также",
        "уже", "еще", "ещё", "тут", "там", "здесь", "вот", "вон", "нет", "ну",
        "привет", "здравствуйте", "спасибо", "пожалуйста", "хорошо", "ладно",
    }),
    "en": frozenset({
        "the", "a", "an", "and", "or", "but", "if", "in", "on", "at", "to", "for",
        "of", "by", "with", "from", "as", "is", "are", "was", "were", "be", "been",
        "being", "have", "has", "had", "do", "does", "did", "will", "would", "shall",
        "should", "can", "could", "may", "might", "must", "he", "she", "it", "we",
        "you", "they", "me", "him", "her", "us", "them", "my", "your", "his", "its",
        "our", "their", "this", "that", "these", "those", "who", "whom", "whose",
        "which", "what", "where", "when", "why", "how", "not", "no", "yes", "so",
        "than", "then", "there", "here", "all", "any", "some", "each", "every",
        "both", "few", "more", "most", "other", "such", "only", "own", "same", "too",
        "very", "just", "also", "now", "well", "out", "up", "down", "over", "under",
        "again", "into", "about", "after", "before", "between", "through", "during",
        "without", "within", "along", "across", "behind", "beyond", "upon", "since",
        "until", "while", "hello", "hi", "thanks", "please", "ok", "okay",
    }),
}

EN_ALWAYS_CAPITAL = ("i", "i'm", "i've", "i'll", "i'd")

WORD_SHIFT = 18
WORD_MASK = (1 << WORD_SHIFT) - 1
PACK_SHIFT = 40
PACK_MASK = (1 << PACK_SHIFT) - 1
PAREN_RE = re.compile(r"\(([^()]*)\)")


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def download_missing(source_dir: Path) -> None:
    source_dir.mkdir(parents=True, exist_ok=True)
    for name, (url, digest) in SOURCES.items():
        dest = source_dir / name
        if dest.exists() and sha256_file(dest) == digest:
            continue
        if not url:
            raise SystemExit(f"Missing derived source {dest}; run scripts/refresh-dictionaries.py first")
        dest.parent.mkdir(parents=True, exist_ok=True)
        print(f"Downloading {name} from {url} ...", file=sys.stderr, flush=True)
        part = dest.parent / (dest.name + ".part")
        req = urllib.request.Request(url, headers={"User-Agent": "GigaKeyboardModelBuilder/1.0"})
        with urllib.request.urlopen(req, timeout=180) as resp, open(part, "wb") as out:
            while True:
                chunk = resp.read(1 << 18)
                if not chunk:
                    break
                out.write(chunk)
        got = sha256_file(part)
        if got != digest:
            part.unlink(missing_ok=True)
            raise SystemExit(f"SHA-256 mismatch after download for {name}: got {got}, expected {digest}")
        part.replace(dest)


def verify_sources(source_dir: Path) -> None:
    for name, (_, digest) in SOURCES.items():
        path = source_dir / name
        if not path.exists():
            raise SystemExit(f"Missing {path}; run with --download")
        got = sha256_file(path)
        if got != digest:
            raise SystemExit(f"SHA-256 mismatch for {path}: got {got}, expected {digest}")


def tokens(text: str):
    """Yield (start, token) matching NextWordLexicon.tokens / prepare-next-words.py."""
    i, n = 0, len(text)
    while i < n:
        c = text[i]
        if c.isspace():
            i += 1
            continue
        s = i
        if c.isalpha():
            i += 1
            while True:
                while i < n and text[i].isalpha():
                    i += 1
                if i + 1 < n and text[i] in JOIN and text[i + 1].isalpha():
                    i += 1
                else:
                    break
        elif c.isdecimal():
            while i < n and text[i].isdecimal():
                i += 1
        else:
            i += 1
        yield s, text[s:i]


def norm(tok: str) -> str:
    return tok.lower().replace("’", "'")


def dedup_key(text: str) -> str:
    return re.sub(r"\W+", " ", text.lower()).strip()


def taboo(word: str, lang: str, blocked_en: set[str]) -> bool:
    return taboo_filter.is_taboo(word, lang, blocked_en)


def load_blocked_en(source_dir: Path) -> set[str]:
    return taboo_filter.load_blocked_en(source_dir)


def ensure_dhplt_clean(source_dir: Path, lang: str, zst_name: str) -> Path:
    """Deterministically materialize DHPLT_SENT_LIMIT clean quality sentences from pinned DHPLT 2024_2025."""
    out = source_dir / "modern-build" / f"dhplt-clean-{lang}.txt.gz"
    if out.exists() and out.stat().st_size > 1_000_000:
        return out
    out.parent.mkdir(parents=True, exist_ok=True)
    src = source_dir / zst_name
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


def iter_sentences(source_dir: Path, name: str, lang: str | None = None):
    path = source_dir / name
    if name.endswith(".bz2"):
        with bz2.open(path, "rt", encoding="utf-8", errors="replace") as f:
            for line in f:
                parts = line.rstrip("\r\n").split("\t", 2)
                if len(parts) == 3:
                    yield parts[2]
    elif name.endswith(".jsonl.zst"):
        clean = ensure_dhplt_clean(source_dir, lang or ("ru" if "-ru-" in name else "en"), name)
        with gzip.open(clean, "rt", encoding="utf-8", errors="replace") as f:
            for line in f:
                yield line.rstrip("\r\n")
    elif name.endswith(".txt.gz"):
        with gzip.open(path, "rt", encoding="utf-8", errors="replace") as f:
            for line in f:
                yield line.rstrip("\r\n")
    else:
        with tarfile.open(path, "r:gz") as tar:
            member = None
            for m in tar.getmembers():
                if m.isfile() and m.name.endswith("-sentences.txt"):
                    member = m
                    break
            if member is None:
                raise SystemExit(f"No -sentences.txt member found in {path}")
            raw = tar.extractfile(member)
            if raw is None:
                raise SystemExit(f"Could not extract {member.name} from {path}")
            with io.TextIOWrapper(raw, encoding="utf-8", errors="replace") as f:
                for line in f:
                    parts = line.rstrip("\r\n").split("\t", 1)
                    yield parts[-1]


def iter_corpus(source_dir: Path, lang: str, corpus_name: str, excluded_keys: set[str]):
    seen = set()
    for text in iter_sentences(source_dir, CORPORA[lang][corpus_name], lang):
        key = dedup_key(text)
        if not key or key in seen or key in excluded_keys:
            continue
        seen.add(key)
        yield text


def carve_heldout(source_dir: Path, lang: str) -> tuple[bytes, set[str], int]:
    """Deterministically carve 2,000 clean Tatoeba sentences BEFORE n-gram counting."""
    path = source_dir / CORPORA[lang]["tatoeba"]
    word_re = WORD[lang].fullmatch
    allowed_re = HELDOUT_ALLOWED_CHARS[lang].fullmatch
    seen_keys = set()
    candidates = []

    with bz2.open(path, "rt", encoding="utf-8", errors="replace") as f:
        for line in f:
            parts = line.rstrip("\r\n").split("\t", 2)
            if len(parts) != 3:
                continue
            sent_id, _, text = parts
            text = text.strip()
            if not text or "\t" in text or "\n" in text:
                continue
            if any(ch.isdigit() for ch in text):
                continue
            if "http" in text.lower() or "www." in text.lower() or "@" in text or "/" in text or "_" in text:
                continue
            if not allowed_re(text):
                continue
            words = []
            ok = True
            for _, tok in tokens(text):
                if tok[0].isalpha():
                    low = norm(tok)
                    if not word_re(low):
                        ok = False
                        break
                    words.append(low)
            if not ok or not (4 <= len(words) <= 18):
                continue
            key = dedup_key(text)
            if not key or key in seen_keys:
                continue
            seen_keys.add(key)
            digest = hashlib.blake2b(
                f"gigakb-heldout-v1:{lang}:{key}".encode("utf-8"),
                digest_size=8,
            ).digest()
            candidates.append((digest, sent_id, text, key))

    if len(candidates) < HELDOUT_COUNT:
        raise SystemExit(f"Not enough clean Tatoeba sentences for {lang}: {len(candidates)} < {HELDOUT_COUNT}")

    candidates.sort(key=lambda item: (item[0], item[1]))
    selected = candidates[:HELDOUT_COUNT]
    heldout_keys = {item[3] for item in selected}

    # Deterministic gzip (mtime=0, empty filename)
    raw_tsv = "".join(f"{sent_id}\t{text}\n" for _, sent_id, text, _ in selected).encode("utf-8")
    buf = io.BytesIO()
    with gzip.GzipFile(filename="", mode="wb", fileobj=buf, mtime=0) as gz:
        gz.write(raw_tsv)
    return buf.getvalue(), heldout_keys, len(selected)


def carve_modern_heldout(
    source_dir: Path, lang: str, already_excluded: set[str]
) -> tuple[bytes, set[str], int]:
    """Deterministically carve 2,000 clean modern 2023-2025 sentences from DHPLT + HPLT3 ID."""
    word_re = WORD[lang].fullmatch
    allowed_re = HELDOUT_ALLOWED_CHARS[lang].fullmatch
    seen_keys = set(already_excluded)
    candidates = []
    idx_counter = 0

    for cname in ("hplt3_id", "dhplt"):
        for raw_text in iter_sentences(source_dir, CORPORA[lang][cname], lang):
            idx_counter += 1
            text = raw_text.strip()
            if not text or "\t" in text or "\n" in text:
                continue
            if any(ch.isdigit() for ch in text):
                continue
            if "http" in text.lower() or "www." in text.lower() or "@" in text or "/" in text or "_" in text:
                continue
            if not allowed_re(text):
                continue
            words = []
            ok = True
            for _, tok in tokens(text):
                if tok[0].isalpha():
                    low = norm(tok)
                    if not word_re(low):
                        ok = False
                        break
                    words.append(low)
            if not ok or not (5 <= len(words) <= 18):
                continue
            key = dedup_key(text)
            if not key or key in seen_keys:
                continue
            seen_keys.add(key)
            digest = hashlib.blake2b(
                f"gigakb-modern-heldout-v1:{lang}:{key}".encode("utf-8"),
                digest_size=8,
            ).digest()
            candidates.append((digest, f"{cname}-{idx_counter}", text, key))

    if len(candidates) < HELDOUT_COUNT:
        raise SystemExit(f"Not enough clean modern sentences for {lang}: {len(candidates)} < {HELDOUT_COUNT}")

    candidates.sort(key=lambda item: (item[0], item[1]))
    selected = candidates[:HELDOUT_COUNT]
    heldout_keys = {item[3] for item in selected}

    raw_tsv = "".join(f"{sent_id}\t{text}\n" for _, sent_id, text, _ in selected).encode("utf-8")
    buf = io.BytesIO()
    with gzip.GzipFile(filename="", mode="wb", fileobj=buf, mtime=0) as gz:
        gz.write(raw_tsv)
    return buf.getvalue(), heldout_keys, len(selected)


def expand_eyo_pattern(expr: str) -> list[str]:
    m = PAREN_RE.search(expr)
    if not m:
        return [expr]
    prefix = expr[: m.start()]
    suffix = expr[m.end() :]
    out = []
    for alt in m.group(1).split("|"):
        for tail in expand_eyo_pattern(suffix):
            out.append(prefix + alt + tail)
    return out


def build_ru_yo(source_dir: Path) -> tuple[dict[str, str], set[str]]:
    """Build strictly unambiguous Russian ё restoration map from e2yo/eyo-kernel."""
    word_re = WORD["ru"].fullmatch
    not_safe_plain: set[str] = set(RU_YO_NEVER)
    eyo_all_forms: set[str] = set()

    for line in (source_dir / "eyo-not-safe.txt").read_text(encoding="utf-8-sig").splitlines():
        expr = line.split("#", 1)[0].strip()
        if not expr:
            continue
        expr = expr.lstrip("_")
        for form in expand_eyo_pattern(expr):
            low = form.lower()
            if word_re(low):
                eyo_all_forms.add(low)
                eyo_all_forms.add(low.replace("ё", "е"))
                not_safe_plain.add(low.replace("ё", "е"))

    candidates: dict[str, set[str]] = collections.defaultdict(set)
    for line in (source_dir / "eyo-safe.txt").read_text(encoding="utf-8-sig").splitlines():
        expr = line.split("#", 1)[0].strip()
        if not expr or expr.startswith("_"):
            continue
        for form in expand_eyo_pattern(expr):
            if not form:
                continue
            low = form.lower()
            if word_re(low):
                eyo_all_forms.add(low)
                eyo_all_forms.add(low.replace("ё", "е"))
            # Per eyo-kernel spec, uppercase-initial entries are proper names only (e.g. Тёма vs тема, Лёв vs лев)
            if form[0].isupper():
                continue
            if "ё" not in low or not word_re(low):
                continue
            plain = low.replace("ё", "е")
            if plain == low:
                continue
            candidates[plain].add(low)

    yo_map: dict[str, str] = {}
    for plain, forms in candidates.items():
        if len(forms) != 1:
            continue
        if plain in not_safe_plain:
            continue
        yo_map[plain] = next(iter(forms))

    # Merge modern unambiguous ё restorations (verified against not_safe_plain homographs)
    modern_yo_path = source_dir / "modern-build" / "modern-yo-ru.tsv"
    if modern_yo_path.exists():
        added_modern_yo = 0
        for line in modern_yo_path.read_text(encoding="utf-8").splitlines():
            if "\t" not in line:
                continue
            plain, yo_form = line.split("\t", 1)
            plain, yo_form = plain.strip().lower(), yo_form.strip().lower()
            if (
                plain
                and yo_form
                and "ё" not in plain
                and "ё" in yo_form
                and yo_form.replace("ё", "е") == plain
                and plain not in not_safe_plain
                and word_re(yo_form)
            ):
                if plain not in yo_map:
                    yo_map[plain] = yo_form
                    eyo_all_forms.add(plain)
                    eyo_all_forms.add(yo_form)
                    added_modern_yo += 1
        print(f"ru.yo: merged {added_modern_yo} unambiguous modern entries", file=sys.stderr, flush=True)

    # Strict verification of unambiguous ё vs homographs
    for bad in MUST_EXCLUDE_YO:
        if bad in yo_map:
            raise AssertionError(f"Homograph {bad!r} -> {yo_map[bad]!r} leaked into ru.yo!")
    missing = [k for k, v in MUST_INCLUDE_YO.items() if yo_map.get(k) != v]
    if missing:
        raise AssertionError(f"Missing expected unambiguous ru.yo entries: {missing}")

    # Diagnostic info for borderline entries
    diag = {w: yo_map.get(w, "<excluded>") for w in ("мед", "звезды", "нес", "ее", "нее", "тема", "все")}
    print(f"ru.yo: {len(yo_map)} unambiguous entries; diag={diag}", file=sys.stderr, flush=True)
    return yo_map, eyo_all_forms


def encode_ru_yo(yo_map: dict[str, str]) -> bytes:
    items = sorted(yo_map.items(), key=lambda kv: kv[0].encode("utf-8"))
    out = bytearray()
    prev_key = b""
    for plain, yo_form in items:
        kb = plain.encode("utf-8")
        assert kb > prev_key, f"ru.yo sort error: {plain}"
        assert "ё" not in plain and "ё" in yo_form and yo_form.replace("ё", "е") == plain
        prev_key = kb
        out.extend(kb)
        out.append(0x09)  # '\t'
        out.extend(yo_form.encode("utf-8"))
        out.append(0x0A)  # '\n'
    return bytes(out)


def load_repo_wordlist(path: Path, lang: str) -> dict[str, int]:
    word_re = WORD[lang].fullmatch
    result: dict[str, int] = {}
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            parts = line.strip().split()
            if not parts:
                continue
            w = parts[0].lower()
            if not (1 <= len(w) <= 40) or not word_re(w):
                continue
            if len(w) == 1 and w not in SINGLE[lang]:
                continue
            weight = int(parts[1]) if len(parts) > 1 and parts[1].isdigit() else 1
            if weight > result.get(w, 0):
                result[w] = weight
    return result


def load_russian_words(source_dir: Path) -> tuple[set[str], set[str]]:
    """Load danakt/russian-words (cp1251). Returns (lowercase_initial_set, all_words_set)."""
    word_re = WORD["ru"].fullmatch
    lower_set: set[str] = set()
    all_set: set[str] = set()
    with open(source_dir / "russian-words.txt", "r", encoding="cp1251", errors="ignore") as f:
        for line in f:
            raw = line.strip()
            if not raw:
                continue
            w = raw.lower()
            if not (2 <= len(w) <= 40) or not word_re(w):
                continue
            if w in RU_HYPHEN_DROPPED or w in RU_TYPO_TRAPS:
                continue
            all_set.add(w)
            if raw[0].islower():
                lower_set.add(w)
    print(
        f"russian-words.txt: {len(all_set)} valid forms ({len(lower_set)} lowercase-initial)",
        file=sys.stderr,
        flush=True,
    )
    return lower_set, all_set


def is_valid_en_contraction(w: str, en_aosp: dict[str, int]) -> bool:
    if "'" not in w:
        return False
    parts = w.split("'")
    if len(parts) != 2:
        return False
    head, tail = parts
    if not head or not tail:
        return False
    if tail not in EN_CONTRACTION_TAILS:
        return False
    return head in EN_CONTRACTION_STEMS or head in en_aosp


def is_valid_ru_hyphen(w: str, clean_ru_base: set[str]) -> bool:
    if "-" not in w:
        return False
    parts = w.split("-")
    if len(parts) > 3 or any(not p for p in parts):
        return False
    return all(p in RU_HYPHEN_PARTICLES or p in clean_ru_base for p in parts)


def word_allowed_in_vocab(
    w: str,
    lang: str,
    raw_count: int,
    edited_count: int,
    non_tatoeba_count: int,
    clean_dict: set[str],
    valid_only: set[str],
    en_aosp: dict[str, int],
) -> bool:
    if not (1 <= len(w) <= 36):
        return False
    if len(w) == 1:
        return w in SINGLE[lang]
    if w in TATOEBA_ARTIFACTS[lang] or w in valid_only:
        return False
    if lang == "en":
        if w in EN_BROKEN_CONTRACTIONS or w in EN_CONTRACTIONS_STRIPPED or w in EN_TYPO_TRAPS:
            return False
        if "'" in w:
            if is_valid_en_contraction(w, en_aosp):
                return edited_count >= 2 or raw_count >= 5
            return edited_count >= 20 and non_tatoeba_count >= 5
        if w in clean_dict:
            return True
        return edited_count >= 10 and non_tatoeba_count >= 5
    else:
        if w in RU_HYPHEN_DROPPED or w in RU_TYPO_TRAPS:
            return False
        if w in clean_dict:
            return True
        if "-" in w:
            if edited_count >= 5 and non_tatoeba_count >= 3:
                return True
            if raw_count >= 15 and non_tatoeba_count >= 5 and is_valid_ru_hyphen(w, clean_dict):
                return True
            return False
        return edited_count >= 15 and non_tatoeba_count >= 5


def pass1_unigrams_and_capitals(
    source_dir: Path,
    lang: str,
    excluded_keys: set[str],
):
    """Pass 1: stream all corpora once to collect unigram counts & sentence-internal capitalization."""
    word_re = WORD[lang].fullmatch
    uni_raw = collections.Counter()
    uni_edited = collections.Counter()
    uni_non_tatoeba = collections.Counter()
    uni_tatoeba = collections.Counter()
    uni_weighted_non_tatoeba = collections.defaultdict(float)
    uni_weighted_tatoeba = collections.defaultdict(float)
    cap_title = collections.Counter()
    cap_lower = collections.Counter()
    cap_allcaps = collections.Counter()
    cap_mixed = collections.Counter()
    corpus_scales: dict[str, float] = {}

    for cname in CORPORA[lang]:
        local = collections.Counter()
        n_words = 0
        is_edited = cname in EDITED_CORPORA
        is_tatoeba = cname == "tatoeba"
        for text in iter_corpus(source_dir, lang, cname, excluded_keys):
            prev_word = False
            prev_end = 0
            after_cap_break = True
            for s, tok in tokens(text):
                sep = text[prev_end:s]
                prev_end = s + len(tok)
                if "\n" in sep:
                    prev_word = False
                    after_cap_break = True
                low = norm(tok)
                if tok[0].isalpha() and word_re(low):
                    n_words += 1
                    local[low] += 1
                    if not after_cap_break and prev_word:
                        if len(tok) > 1 and tok.isupper():
                            cap_allcaps[low] += 1
                        elif tok[0].isupper():
                            if any(ch.isupper() for ch in tok[1:]):
                                cap_mixed[low] += 1
                            else:
                                cap_title[low] += 1
                        elif tok.islower():
                            cap_lower[low] += 1
                        else:
                            cap_mixed[low] += 1
                    prev_word = True
                    after_cap_break = False
                else:
                    if tok == ",":
                        # Comma inside a sentence does not reset capitalization tracking
                        prev_word = True
                        after_cap_break = False
                    elif tok in CAP_BREAK:
                        prev_word = False
                        after_cap_break = True
                    else:
                        prev_word = False
                        after_cap_break = True
        scale = WEIGHTS[cname] * 1e7 / max(n_words, 1)
        corpus_scales[cname] = scale
        for w, k in local.items():
            uni_raw[w] += k
            if is_edited:
                uni_edited[w] += k
            if is_tatoeba:
                uni_tatoeba[w] += k
                uni_weighted_tatoeba[w] += k * scale
            else:
                uni_non_tatoeba[w] += k
                uni_weighted_non_tatoeba[w] += k * scale
        print(f"pass1 {lang} {cname}: {n_words} words, {len(local)} unique, scale={scale:.4f}", file=sys.stderr, flush=True)

    # Combine weights with Tatoeba skew guard: cap Tatoeba contribution when a word is disproportionately
    # over-represented in Tatoeba (eliminates Kabyle-translation character names like ziri/yanni/rima).
    uni_weighted = collections.defaultdict(float)
    all_words = set(uni_weighted_non_tatoeba.keys()) | set(uni_weighted_tatoeba.keys())
    for w in all_words:
        w_non = uni_weighted_non_tatoeba.get(w, 0.0)
        w_tat = uni_weighted_tatoeba.get(w, 0.0)
        if w_tat > 0.0 and uni_non_tatoeba[w] < 50:
            cap_tat = max(3.0, w_non * 4.0) if w_non > 0.0 else min(w_tat, 2.0)
            w_tat = min(w_tat, cap_tat)
        uni_weighted[w] = w_non + w_tat

    return uni_raw, uni_edited, uni_non_tatoeba, uni_weighted, cap_title, cap_lower, cap_allcaps, cap_mixed, corpus_scales


def build_alphabet(lang: str) -> tuple[list[tuple[int, int, int]], dict[str, int], dict[int, str]]:
    """Build HXTM v3 alphabet table.
    CRITICAL FOR RU: baseCode('й') == code('й'), ONLY 'ё' maps to code('е')!
    """
    if lang == "ru":
        chars = sorted("-абвгдеёжзийклмнопрстуфхцчшщъыьэюя", key=ord)
    else:
        chars = sorted("'abcdefghijklmnopqrstuvwxyz", key=ord)
    assert len(chars) <= 254
    char_to_code = {c: idx + 1 for idx, c in enumerate(chars)}
    code_to_char = {idx + 1: c for idx, c in enumerate(chars)}
    table = []
    for c in chars:
        code = char_to_code[c]
        if lang == "ru" and c == "ё":
            base_code = char_to_code["е"]
        else:
            base_code = code
        table.append((ord(c), code, base_code))
    if lang == "ru":
        c2b = {chr(cp): bc for cp, _, bc in table}
        assert c2b["й"] == char_to_code["й"] and c2b["й"] != char_to_code["и"]
        assert c2b["ё"] == char_to_code["е"]
        for c in chars:
            if c != "ё":
                assert c2b[c] == char_to_code[c]
    return table, char_to_code, code_to_char


def prob_to_cost(p: float) -> int:
    return min(255, max(0, round(-math.log(max(p, 1e-14)) * 8.0)))


def select_hextm_vocab(
    lang: str,
    uni_raw: collections.Counter,
    uni_edited: collections.Counter,
    uni_non_tatoeba: collections.Counter,
    uni_weighted: dict[str, float],
    clean_dict: set[str],
    valid_only: set[str],
    curated_core: dict[str, tuple[str, int]],
    aosp_dict: dict[str, int],
    freq_dict: dict[str, int],
    recovered: set[str],
    ru_yo: dict[str, str],
    char_to_code: dict[str, int],
) -> tuple[list[str], dict[str, int], list[float], list[int]]:
    max_words = HEXTM_CORE_WORDS[lang]
    scored: dict[str, float] = {}

    for w, wt in uni_weighted.items():
        if w in valid_only:
            continue
        if not all(c in char_to_code for c in w):
            continue
        if word_allowed_in_vocab(w, lang, uni_raw[w], uni_edited[w], uni_non_tatoeba[w], clean_dict, valid_only, aosp_dict):
            scored[w] = wt

    # Guarantee curated core / brand / colloquial modern lemmas (2024-2026) get a clean slot in hextm
    # even if they emerged too recently to have high counts in 2024 web crawls.
    for w, (tier, is_lemma) in curated_core.items():
        if w in valid_only:
            continue
        if not (1 <= len(w) <= 36) or not all(c in char_to_code for c in w):
            continue
        if tier in ("core", "brand"):
            floor = 40.0 if is_lemma else 12.0
        else:  # colloquial
            floor = 18.0 if is_lemma else 11.0
        if scored.get(w, 0.0) < floor:
            scored[w] = floor

    # Ensure everyday "ввод" ranks above encyclopedic genitive plural "вод" as unigram prior
    # (water contexts like "сточных вод" / "минеральных вод" remain driven by bigrams).
    if lang == "ru" and "ввод" in scored and "вод" in scored and scored["ввод"] <= scored["вод"]:
        scored["ввод"] = scored["вод"] * 1.50

    # Ensure both plain and yo forms of attested unambiguous RU ё words are present
    if lang == "ru":
        for plain, yo_form in ru_yo.items():
            if plain in scored and yo_form not in scored:
                scored[yo_form] = max(0.05, scored[plain] * 0.25)
            elif yo_form in scored and plain not in scored:
                scored[plain] = max(0.05, scored[yo_form] * 0.25)

    # Low-weight dictionary fallback floor for clean words unseen in corpus so vocab fills cleanly
    min_corpus_w = min(scored.values()) if scored else 1.0
    fallback_top = min(0.01, min_corpus_w * 0.1)
    if lang == "ru":
        for src in (freq_dict, aosp_dict):
            max_f = max(src.values()) if src else 1
            for w, f in src.items():
                if w in scored or w in valid_only:
                    continue
                if w in RU_HYPHEN_DROPPED or w in RU_TYPO_TRAPS:
                    continue
                if not (1 <= len(w) <= 36) or not all(c in char_to_code for c in w):
                    continue
                if len(w) == 1 and w not in SINGLE["ru"]:
                    continue
                scored[w] = fallback_top * (0.1 + 0.9 * (f / max_f))
    else:
        max_f = max(aosp_dict.values()) if aosp_dict else 1
        for w, f in aosp_dict.items():
            if w in scored or w in valid_only:
                continue
            if w in EN_BROKEN_CONTRACTIONS or w in EN_CONTRACTIONS_STRIPPED or w in EN_TYPO_TRAPS:
                continue
            if not (1 <= len(w) <= 36) or not all(c in char_to_code for c in w):
                continue
            if len(w) == 1 and w not in SINGLE["en"]:
                continue
            scored[w] = fallback_top * (0.1 + 0.9 * (f / max_f))

    # Keep attested restorations even below the ordinary pruning threshold.
    # They retain their measured probability, including for single observations.
    ordered = sorted(scored.items(), key=lambda kv: (-kv[1], kv[0]))
    top_items = ordered[:max_words]
    top_items.extend(item for item in ordered[max_words:] if item[0] in recovered)
    # Sort strictly by encoded byte sequence
    encoded_items = [
        (bytes(char_to_code[c] for c in w), w, wt)
        for w, wt in top_items
    ]
    encoded_items.sort(key=lambda item: item[0])

    vocab = [w for _, w, _ in encoded_items]
    word_idx = {w: i for i, w in enumerate(vocab)}
    total_w = sum(wt for _, _, wt in encoded_items)
    uni_probs = [wt / total_w for _, _, wt in encoded_items]
    uni_costs = [prob_to_cost(p) for p in uni_probs]
    assert len(vocab) < (1 << WORD_SHIFT), f"vocab too large for bit packing: {len(vocab)}"
    return vocab, word_idx, uni_probs, uni_costs


def pass2_bigrams(
    source_dir: Path,
    lang: str,
    excluded_keys: set[str],
    word_idx: dict[str, int],
    corpus_scales: dict[str, float],
):
    """Pass 2a: count clause-internal bigrams (a, b) using packed integer keys."""
    word_re = WORD[lang].fullmatch
    n_vocab = len(word_idx)
    bi_out_total = [0.0] * n_vocab
    bi_packed: dict[int, int] = {}

    for cname in CORPORA[lang]:
        local = collections.Counter()
        local_out = collections.Counter()
        for text in iter_corpus(source_dir, lang, cname, excluded_keys):
            prev_idx = -1
            prev_end = 0
            for s, tok in tokens(text):
                sep = text[prev_end:s]
                prev_end = s + len(tok)
                if "\n" in sep:
                    prev_idx = -1
                low = norm(tok)
                if tok[0].isalpha() and word_re(low):
                    cur_idx = word_idx.get(low, -1)
                    if prev_idx >= 0:
                        local_out[prev_idx] += 1
                        if cur_idx >= 0:
                            local[(prev_idx << WORD_SHIFT) | cur_idx] += 1
                    prev_idx = cur_idx
                else:
                    if tok in SKIP_QUOTES:
                        continue
                    prev_idx = -1
        scale = corpus_scales[cname]
        for a, cnt in local_out.items():
            bi_out_total[a] += cnt * scale
        for key, cnt in local.items():
            w_milli = max(1, int(round(cnt * scale * 1000.0)))
            bi_packed[key] = bi_packed.get(key, 0) + (cnt << PACK_SHIFT) + w_milli
        print(f"pass2a {lang} {cname}: {len(local)} unique bigrams", file=sys.stderr, flush=True)
        del local, local_out

    return bi_packed, bi_out_total


def build_hextm(
    lang: str,
    alpha_table: list[tuple[int, int, int]],
    char_to_code: dict[str, int],
    vocab: list[str],
    uni_probs: list[float],
    uni_costs: list[int],
    bi_packed: dict[int, int],
    bi_out_total: list[float],
):
    """Select top-gain bigrams within MAX_BYTES and pack HXTM v3."""
    n_vocab = len(vocab)
    blob = bytearray()
    starts = [0]
    for w in vocab:
        blob.extend(char_to_code[c] for c in w)
        starts.append(len(blob))

    header_size = 28
    alpha_size = 8 * len(alpha_table)
    starts_size = 4 * (n_vocab + 1)
    uni_size = n_vocab
    pad_size = (-(header_size + alpha_size + starts_size + uni_size)) & 3
    pair_rows_size = 4 * (n_vocab + 1)
    fixed_bytes = header_size + alpha_size + starts_size + uni_size + pad_size + pair_rows_size + len(blob)
    if fixed_bytes >= HEXTM_MAX_BYTES[lang]:
        raise SystemExit(f"{lang}.hextm fixed size {fixed_bytes} >= budget {HEXTM_MAX_BYTES[lang]}")
    max_pairs = (HEXTM_MAX_BYTES[lang] - fixed_bytes) // 5

    # Stolcke gain pruning: gain = c * log(p / (0.4 * P(b))) > 0, raw_c >= 2
    candidates = []
    for key, val in bi_packed.items():
        raw_c = val >> PACK_SHIFT
        if raw_c < 2:
            continue
        w_c = (val & PACK_MASK) / 1000.0
        a = key >> WORD_SHIFT
        b = key & WORD_MASK
        denom = max(bi_out_total[a], w_c)
        p = min(1.0, w_c / denom)
        backoff = 0.4 * uni_probs[b]
        if p <= backoff:
            continue
        gain = w_c * math.log(p / backoff)
        if gain > 0.0:
            candidates.append((gain, a, b, p))

    candidates.sort(key=lambda item: (-item[0], item[1], item[2]))
    kept = candidates[:max_pairs]
    kept.sort(key=lambda item: (item[1], item[2]))  # CSR order: ascending (a, b)

    pair_rows = [0] * (n_vocab + 1)
    pair_words: list[int] = []
    pair_costs: list[int] = []
    pair_lookup: dict[int, int] = {}
    pair_prob: dict[int, float] = {}

    cur_a = 0
    for idx, (_, a, b, p) in enumerate(kept):
        while cur_a < a:
            cur_a += 1
            pair_rows[cur_a] = idx
        pair_words.append(b)
        pair_costs.append(prob_to_cost(p))
        k = (a << WORD_SHIFT) | b
        pair_lookup[k] = idx
        pair_prob[k] = p
    while cur_a < n_vocab:
        cur_a += 1
        pair_rows[cur_a] = len(kept)

    pair_count = len(kept)
    lang_field = lang.encode("ascii").ljust(4, b"\x00")
    out = bytearray()
    out.extend(struct.pack("<4sIIIII4s", b"HXTM", 3, n_vocab, pair_count, len(blob), len(alpha_table), lang_field))
    for cp, code, base_code in alpha_table:
        out.extend(struct.pack("<IBBH", cp, code, base_code, 0))
    out.extend(struct.pack(f"<{n_vocab + 1}I", *starts))
    out.extend(bytes(uni_costs))
    out.extend(b"\x00" * pad_size)
    out.extend(struct.pack(f"<{n_vocab + 1}I", *pair_rows))
    if pair_count:
        out.extend(struct.pack(f"<{pair_count}I", *pair_words))
        out.extend(bytes(pair_costs))
    out.extend(blob)

    hextm_bytes = bytes(out)
    assert len(hextm_bytes) <= HEXTM_MAX_BYTES[lang], f"{lang}.hextm exceeds MAX_BYTES: {len(hextm_bytes)}"
    expected_pairs = [(a, b, prob_to_cost(p)) for _, a, b, p in kept]
    return hextm_bytes, pair_lookup, pair_prob, expected_pairs


def pass2b_trigrams(
    source_dir: Path,
    lang: str,
    excluded_keys: set[str],
    word_idx: dict[str, int],
    pair_lookup: dict[int, int],
    corpus_scales: dict[str, float],
):
    """Pass 2b: count trigrams (a, b, c) ONLY where (a, b) is in .hextm bigrams."""
    word_re = WORD[lang].fullmatch
    n_pairs = len(pair_lookup)
    tri_out_total = [0.0] * n_pairs
    tri_packed: dict[int, int] = {}

    for cname in CORPORA[lang]:
        local = collections.Counter()
        local_out = collections.Counter()
        for text in iter_corpus(source_dir, lang, cname, excluded_keys):
            p2, p1 = -1, -1
            prev_end = 0
            for s, tok in tokens(text):
                sep = text[prev_end:s]
                prev_end = s + len(tok)
                if "\n" in sep:
                    p2, p1 = -1, -1
                low = norm(tok)
                if tok[0].isalpha() and word_re(low):
                    cur = word_idx.get(low, -1)
                    if p2 >= 0 and p1 >= 0:
                        pair_idx = pair_lookup.get((p2 << WORD_SHIFT) | p1)
                        if pair_idx is not None:
                            local_out[pair_idx] += 1
                            if cur >= 0:
                                local[(pair_idx << WORD_SHIFT) | cur] += 1
                    p2, p1 = p1, cur
                else:
                    if tok in SKIP_QUOTES:
                        continue
                    p2, p1 = -1, -1
        scale = corpus_scales[cname]
        for pidx, cnt in local_out.items():
            tri_out_total[pidx] += cnt * scale
        for key, cnt in local.items():
            w_milli = max(1, int(round(cnt * scale * 1000.0)))
            tri_packed[key] = tri_packed.get(key, 0) + (cnt << PACK_SHIFT) + w_milli
        print(f"pass2b {lang} {cname}: {len(local)} unique trigrams", file=sys.stderr, flush=True)
        del local, local_out

    return tri_packed, tri_out_total


def build_hxtr(
    lang: str,
    hextm_bytes: bytes,
    pair_count: int,
    pair_b_by_idx: list[int],
    pair_prob: dict[int, float],
    uni_probs: list[float],
    tri_packed: dict[int, int],
    tri_out_total: list[float],
):
    """Select top-gain trigrams and pack HXTR v1."""
    max_tri = HXTR_MAX_TRIGRAMS[lang]
    candidates = []
    for key, val in tri_packed.items():
        raw_c = val >> PACK_SHIFT
        if raw_c < 3:
            continue
        w_c = (val & PACK_MASK) / 1000.0
        pidx = key >> WORD_SHIFT
        c = key & WORD_MASK
        denom = max(tri_out_total[pidx], w_c)
        p_tri = min(1.0, w_c / denom)
        b = pair_b_by_idx[pidx]
        p_bi = pair_prob.get((b << WORD_SHIFT) | c, 0.4 * uni_probs[c])
        backoff = 0.4 * p_bi
        if p_tri <= backoff:
            continue
        gain = w_c * math.log(p_tri / backoff)
        if gain > 0.0:
            candidates.append((gain, pidx, c, p_tri))

    candidates.sort(key=lambda item: (-item[0], item[1], item[2]))
    kept = candidates[:max_tri]
    kept.sort(key=lambda item: (item[1], item[2]))

    tri_rows = [0] * (pair_count + 1)
    tri_third: list[int] = []
    tri_costs: list[int] = []
    cur_p = 0
    for idx, (_, pidx, c, p_tri) in enumerate(kept):
        while cur_p < pidx:
            cur_p += 1
            tri_rows[cur_p] = idx
        tri_third.append(c)
        tri_costs.append(prob_to_cost(p_tri))
    while cur_p < pair_count:
        cur_p += 1
        tri_rows[cur_p] = len(kept)

    tri_count = len(kept)
    hash_prefix = hashlib.sha256(hextm_bytes).digest()[:16]
    out = bytearray()
    out.extend(struct.pack("<4sIII16s", b"HXTR", 1, pair_count, tri_count, hash_prefix))
    out.extend(struct.pack(f"<{pair_count + 1}I", *tri_rows))
    if tri_count:
        out.extend(struct.pack(f"<{tri_count}I", *tri_third))
        out.extend(bytes(tri_costs))
    expected_tri = [(pidx, c, prob_to_cost(p_tri)) for _, pidx, c, p_tri in kept]
    return bytes(out), expected_tri


def pack_validb(words: set[str]) -> tuple[bytes, list[bytes]]:
    """Pack HXVB v1 (exact Hex format, raw deflate wbits=-15, page=1024, restart=32)."""
    words_utf8 = sorted({w.encode("utf-8") for w in words})
    page_size = 1024
    restart_interval = 32
    page_blobs: list[bytes] = []

    for start in range(0, len(words_utf8), page_size):
        chunk = words_utf8[start : start + page_size]
        count = len(chunk)
        restart_count = (count + restart_interval - 1) // restart_interval
        records_base = 4 + 2 * restart_count
        restart_offsets: list[int] = []
        rec = bytearray()
        prev = b""

        for idx, wb in enumerate(chunk):
            if idx % restart_interval == 0:
                off = records_base + len(rec)
                if off > 0xFFFF:
                    raise ValueError(f"HXVB page restart offset exceeds u16: {off}")
                restart_offsets.append(off)
                prev = b""
            max_p = min(len(prev), len(wb), 255)
            plen = 0
            while plen < max_p and prev[plen] == wb[plen]:
                plen += 1
            suffix = wb[plen:]
            if len(suffix) > 255:
                raise ValueError(f"HXVB suffix exceeds u8: {len(suffix)}")
            rec.append(plen)
            rec.append(len(suffix))
            rec.extend(suffix)
            prev = wb

        body = struct.pack(f"<HH{restart_count}H", count, restart_count, *restart_offsets) + bytes(rec)
        comp_obj = zlib.compressobj(level=9, method=zlib.DEFLATED, wbits=-15)
        compressed = comp_obj.compress(body) + comp_obj.flush()
        first_key = chunk[0]
        page_blob = struct.pack("<H", len(first_key)) + first_key + struct.pack("<I", len(body)) + compressed
        page_blobs.append(page_blob)

    header = struct.pack("<4sIIIII", b"HXVB", 1, len(words_utf8), len(page_blobs), page_size, restart_interval)
    offset = 24 + 4 * (len(page_blobs) + 1)
    page_offsets = [offset]
    for pb in page_blobs:
        offset += len(pb)
        page_offsets.append(offset)
    data = header + struct.pack(f"<{len(page_offsets)}I", *page_offsets) + b"".join(page_blobs)
    return data, words_utf8


def build_validb_for_lang(
    lang: str,
    vocab: list[str],
    uni_costs: list[int],
    uni_raw: collections.Counter,
    uni_edited: collections.Counter,
    aosp_dict: dict[str, int],
    freq_dict: dict[str, int],
    modern_swipe: dict[str, int],
    modern_clean: set[str],
    valid_only: set[str],
    curated_core: dict[str, tuple[str, int]],
    ru_words_lower: set[str],
    ru_words_all: set[str],
    ru_yo: dict[str, str],
) -> tuple[bytes, list[bytes]]:
    """Build clean, size-budgeted HXVB v1 wordset for RU or EN."""
    word_re = WORD[lang].fullmatch
    vocab_set = set(vocab)
    # High-frequency 1-char truncation shield: never let unattested/non-hextm truncated typos
    # of top-2,500 words (e.g. "приве" -> "привет", "всегд" -> "всегда", "abou" -> "about")
    # sit in validb and block autocorrect. Real short words in hextm (e.g. "хорош", "потом", "работ")
    # are in vocab_set and stay untouched.
    top_idx = sorted(range(len(vocab)), key=lambda i: uni_costs[i])[:2500]
    protected = vocab_set | valid_only | set(curated_core.keys())
    trunc_shadows = {vocab[i][:-1] for i in top_idx if len(vocab[i]) >= 5} - protected
    tier1: set[str] = set()

    def add_ru(w: str, dst: set[str]) -> None:
        if not (1 <= len(w) <= 40) or not word_re(w):
            return
        if len(w) == 1 and w not in SINGLE["ru"]:
            return
        if w in RU_HYPHEN_DROPPED or w in RU_TYPO_TRAPS or w in trunc_shadows:
            return
        dst.add(w)
        if "ё" in w:
            plain = w.replace("ё", "е")
            if plain not in trunc_shadows:
                dst.add(plain)

    def add_en(w: str, dst: set[str]) -> None:
        if not (1 <= len(w) <= 40) or not word_re(w):
            return
        if len(w) == 1 and w not in SINGLE["en"]:
            return
        if w in EN_BROKEN_CONTRACTIONS or w in EN_CONTRACTIONS_STRIPPED or w in EN_TYPO_TRAPS or w in trunc_shadows:
            return
        dst.add(w)

    if lang == "ru":
        for w in vocab:
            add_ru(w, tier1)
        for w in modern_swipe:
            add_ru(w, tier1)
        for w in valid_only:
            add_ru(w, tier1)
        for w in aosp_dict:
            add_ru(w, tier1)
        for w in freq_dict:
            if w in modern_clean or uni_edited[w] >= 5:
                add_ru(w, tier1)
        for plain, yo_form in ru_yo.items():
            add_ru(yo_form, tier1)
            add_ru(plain, tier1)
        for w, rc in uni_raw.items():
            if (w in modern_clean and (rc >= 3 or uni_edited[w] >= 2)) or (w in ru_words_all and uni_edited[w] >= 3) or uni_edited[w] >= 5:
                add_ru(w, tier1)
        # Ensure critical morphological forms are included from Wiktionary-verified russian-words + attested modern Wiktionary
        p6 = {w[:6] for w in tier1 if len(w) >= 6}
        p5 = {w[:5] for w in tier1 if 5 <= len(w) <= 6}

        tier2_candidates = []
        attested_modern = {w for w in modern_clean if uni_raw[w] >= 1}
        verified_ru_lower = ru_words_lower & modern_clean
        extra_pool = verified_ru_lower | attested_modern
        for w in extra_pool:
            if w in tier1 or w in trunc_shadows:
                continue
            if w in attested_modern and w not in verified_ru_lower:
                prio = 0  # Corpus-attested modern Wiktionary forms
            elif len(w) >= 6 and w[:6] in p6:
                prio = 1
            elif 5 <= len(w) <= 6 and w[:5] in p5:
                prio = 2
            else:
                prio = 3
            tier2_candidates.append((prio, 1 if "-" in w else 0, len(w), w))
        tier2_candidates.sort()

        budget_extra = max(0, VALIDB_MAX_WORDS["ru"] - len(tier1))
        lo, hi = 0, min(len(tier2_candidates), budget_extra)

        def build_with_k(k: int):
            ws = set(tier1)
            for _, _, _, w in tier2_candidates[:k]:
                add_ru(w, ws)
            return pack_validb(ws)

        data, words_utf8 = build_with_k(hi)
        if len(data) > VALIDB_MAX_BYTES["ru"]:
            # Binary search largest k keeping compressed ru.validb <= VALIDB_MAX_BYTES["ru"]
            best_data, best_words = build_with_k(0)
            if len(best_data) > VALIDB_MAX_BYTES["ru"]:
                return best_data, best_words
            lo_b, hi_b = 0, hi
            while lo_b <= hi_b:
                mid = (lo_b + hi_b) // 2
                d, w_u8 = build_with_k(mid)
                if len(d) <= VALIDB_MAX_BYTES["ru"]:
                    best_data, best_words = d, w_u8
                    lo_b = mid + 1
                else:
                    hi_b = mid - 1
            data, words_utf8 = best_data, best_words
        return data, words_utf8

    # English
    for w in vocab:
        add_en(w, tier1)
    for w in modern_swipe:
        add_en(w, tier1)
    for w in valid_only:
        add_en(w, tier1)
    for w in aosp_dict:
        add_en(w, tier1)
    for w in modern_clean:
        if uni_raw[w] >= 2:
            add_en(w, tier1)
    for w in freq_dict:
        if uni_edited[w] >= 5:
            add_en(w, tier1)
    for w, rc in uni_raw.items():
        if "'" in w:
            if is_valid_en_contraction(w, aosp_dict) and (uni_edited[w] >= 2 or rc >= 5):
                add_en(w, tier1)
            elif uni_edited[w] >= 20:
                add_en(w, tier1)
        elif uni_edited[w] >= 10:
            add_en(w, tier1)
    return pack_validb(tier1)


def build_capitals(
    lang: str,
    vocab_set: set[str],
    cap_title: collections.Counter,
    cap_lower: collections.Counter,
    cap_allcaps: collections.Counter,
    cap_mixed: collections.Counter,
    modern_caps: dict[str, int],
) -> tuple[bytes, int]:
    fn_words = FUNCTION_WORDS[lang]
    entries: dict[str, int] = {}
    for w in vocab_set:
        if w in fn_words:
            continue
        t = cap_title[w]
        lo = cap_lower[w]
        ac = cap_allcaps[w]
        mx = cap_mixed[w]
        total = t + lo
        if total < 15:
            continue
        if ac >= t or mx >= t:
            continue  # Skip acronyms (США/API/HTTP) and mixed-case brands (DeepSeek/ChatGPT/GitHub/YouTube/iPhone)
        pct = min(100, max(0, round(100.0 * t / total)))
        if pct >= 50:
            entries[w] = pct
    for w, pct in modern_caps.items():
        if w in vocab_set and w not in fn_words:
            if cap_mixed[w] > cap_title[w]:
                continue
            entries[w] = max(entries.get(w, 0), min(100, max(50, pct)))
    if lang == "en":
        for w in EN_ALWAYS_CAPITAL:
            if w in vocab_set:
                entries[w] = 100

    items = sorted(entries.items(), key=lambda kv: kv[0].encode("utf-8"))
    out = bytearray()
    prev_kb = b""
    for w, pct in items:
        kb = w.encode("utf-8")
        assert kb > prev_kb
        assert 50 <= pct <= 100
        prev_kb = kb
        out.extend(kb)
        out.extend(f"\t{pct}\n".encode("ascii"))
    return bytes(out), len(items)


def build_never_suggest(
    ru_candidates: set[str],
    en_candidates: set[str],
    blocked_en: set[str],
) -> tuple[bytes, dict[str, set[str]]]:
    ru_word_re = WORD["ru"].fullmatch
    en_word_re = WORD["en"].fullmatch

    ru_bad: set[str] = set()
    for w in ru_candidates:
        if ru_word_re(w) and taboo(w, "ru", blocked_en):
            ru_bad.add(w)
            if "ё" in w:
                ru_bad.add(w.replace("ё", "е"))

    en_bad: set[str] = set()
    for w in blocked_en:
        if en_word_re(w):
            en_bad.add(w)
    for w in en_candidates:
        if en_word_re(w) and taboo(w, "en", blocked_en):
            en_bad.add(w)

    en_bad.update(taboo_filter.EN_SWEAR_FORMS)
    # Keep the vocabulary recovered from the old builders independent of
    # additions to the runtime mask. No word is dropped from the model here.
    historical = {"ru": ru_bad, "en": en_bad}
    out = bytearray()
    for lang, candidates in (("en", en_candidates), ("ru", ru_candidates)):
        words = historical[lang] | {w for w in candidates if taboo_filter.extra_runtime_label(w, lang)}
        for w in sorted(words, key=lambda s: s.encode("utf-8")):
            out.extend(f"{lang}\tswear\t{w}\n".encode("utf-8"))
    return bytes(out), historical


# ------------------------ 100% Round-Trip Binary Verifiers ------------------------


def verify_hextm(
    data: bytes,
    lang: str,
    expected_vocab: list[str],
    expected_pairs: list[tuple[int, int, int]],
) -> None:
    assert len(data) <= HEXTM_MAX_BYTES[lang], f"{lang}.hextm exceeds budget"
    magic, version, word_count, pair_count, blob_bytes, alphabet, lang_bytes = struct.unpack_from("<4sIIIII4s", data, 0)
    assert magic == b"HXTM" and struct.unpack_from("<I", data, 0)[0] == 0x4D545848
    assert version == 3
    assert word_count == len(expected_vocab)
    assert pair_count == len(expected_pairs)
    assert alphabet <= 254
    assert lang_bytes == lang.encode("ascii").ljust(4, b"\x00")

    pos = 28
    code_to_char: dict[int, str] = {}
    char_to_code: dict[str, int] = {}
    char_to_base: dict[str, int] = {}
    for _ in range(alphabet):
        cp, code, base_code, reserved = struct.unpack_from("<IBBH", data, pos)
        pos += 8
        assert reserved == 0
        assert 1 <= code <= alphabet and 1 <= base_code <= alphabet
        ch = chr(cp)
        code_to_char[code] = ch
        char_to_code[ch] = code
        char_to_base[ch] = base_code

    if lang == "ru":
        assert char_to_base["й"] == char_to_code["й"], "CRITICAL: base('й') must equal code('й')!"
        assert char_to_base["й"] != char_to_code["и"], "CRITICAL: 'й' must NOT fold to 'и'!"
        assert char_to_base["ё"] == char_to_code["е"], "CRITICAL: base('ё') must equal code('е')!"
        for ch, code in char_to_code.items():
            if ch != "ё":
                assert char_to_base[ch] == code, f"Unexpected baseCode for {ch!r}"
    else:
        for ch, code in char_to_code.items():
            assert char_to_base[ch] == code, f"Unexpected EN baseCode for {ch!r}"

    starts = struct.unpack_from(f"<{word_count + 1}I", data, pos)
    pos += 4 * (word_count + 1)
    assert starts[0] == 0 and starts[word_count] == blob_bytes

    uni_costs = data[pos : pos + word_count]
    pos += word_count
    assert len(uni_costs) == word_count

    pad = (-pos) & 3
    assert data[pos : pos + pad] == b"\x00" * pad
    pos += pad
    assert pos % 4 == 0

    pair_rows = struct.unpack_from(f"<{word_count + 1}I", data, pos)
    pos += 4 * (word_count + 1)
    assert pair_rows[0] == 0 and pair_rows[word_count] == pair_count

    pair_words = struct.unpack_from(f"<{pair_count}I", data, pos) if pair_count else ()
    pos += 4 * pair_count
    pair_costs = data[pos : pos + pair_count]
    pos += pair_count

    blob = data[pos : pos + blob_bytes]
    pos += blob_bytes
    assert pos == len(data), f"Trailing bytes in {lang}.hextm: {len(data) - pos}"

    prev_enc = b""
    for i in range(word_count):
        enc = blob[starts[i] : starts[i + 1]]
        assert enc > prev_enc, f"HXTM vocab not strictly sorted at {i}"
        prev_enc = enc
        decoded = "".join(code_to_char[b] for b in enc)
        assert decoded == expected_vocab[i], f"HXTM word mismatch at {i}: {decoded!r} != {expected_vocab[i]!r}"

    unpacked_pairs = []
    for a in range(word_count):
        s, e = pair_rows[a], pair_rows[a + 1]
        assert s <= e
        prev_b = -1
        for j in range(s, e):
            b = pair_words[j]
            assert 0 <= b < word_count and b > prev_b, f"HXTM bigram row {a} unsorted"
            prev_b = b
            unpacked_pairs.append((a, b, pair_costs[j]))
    assert unpacked_pairs == expected_pairs, f"HXTM pairs round-trip mismatch for {lang}"


def verify_validb(data: bytes, expected_words_utf8: list[bytes]) -> None:
    magic, version, word_count, page_count, page_size, restart_interval = struct.unpack_from("<4sIIIII", data, 0)
    assert magic == b"HXVB"
    assert version == 1
    assert word_count == len(expected_words_utf8)
    assert page_size == 1024 and restart_interval == 32

    pos = 24
    page_offsets = struct.unpack_from(f"<{page_count + 1}I", data, pos)
    assert page_offsets[0] == 24 + 4 * (page_count + 1)
    assert page_offsets[page_count] == len(data)

    reconstructed: list[bytes] = []
    for p in range(page_count):
        p_start, p_end = page_offsets[p], page_offsets[p + 1]
        assert p_start < p_end
        cur = p_start
        (fk_len,) = struct.unpack_from("<H", data, cur)
        cur += 2
        first_key = data[cur : cur + fk_len]
        cur += fk_len
        (inflated_size,) = struct.unpack_from("<I", data, cur)
        cur += 4
        compressed = data[cur:p_end]
        body = zlib.decompress(compressed, -15)
        assert len(body) == inflated_size

        count, restart_count = struct.unpack_from("<HH", body, 0)
        assert restart_count == (count + restart_interval - 1) // restart_interval
        restarts = struct.unpack_from(f"<{restart_count}H", body, 4)
        bpos = 4 + 2 * restart_count
        prev = b""
        for idx in range(count):
            if idx % restart_interval == 0:
                assert bpos == restarts[idx // restart_interval]
                prev = b""
            plen = body[bpos]
            slen = body[bpos + 1]
            bpos += 2
            if idx % restart_interval == 0:
                assert plen == 0
            wb = prev[:plen] + body[bpos : bpos + slen]
            bpos += slen
            if idx == 0:
                assert wb == first_key
            reconstructed.append(wb)
            prev = wb
        assert bpos == len(body)

    assert reconstructed == expected_words_utf8, "HXVB round-trip word list mismatch"
    for i in range(1, len(reconstructed)):
        assert reconstructed[i - 1] < reconstructed[i], "HXVB words not strictly sorted by UTF-8 bytes"


def verify_hxtr(
    data: bytes,
    hextm_bytes: bytes,
    expected_pair_count: int,
    expected_word_count: int,
    expected_trigrams: list[tuple[int, int, int]],
) -> None:
    magic, version, pair_count, tri_count, hash_prefix = struct.unpack_from("<4sIII16s", data, 0)
    assert magic == b"HXTR" and struct.unpack_from("<I", data, 0)[0] == 0x52545848
    assert version == 1
    assert pair_count == expected_pair_count
    assert tri_count == len(expected_trigrams)
    assert hash_prefix == hashlib.sha256(hextm_bytes).digest()[:16]

    pos = 32
    tri_rows = struct.unpack_from(f"<{pair_count + 1}I", data, pos)
    pos += 4 * (pair_count + 1)
    assert tri_rows[0] == 0 and tri_rows[pair_count] == tri_count

    tri_third = struct.unpack_from(f"<{tri_count}I", data, pos) if tri_count else ()
    pos += 4 * tri_count
    tri_costs = data[pos : pos + tri_count]
    pos += tri_count
    assert pos == len(data), f"Trailing bytes in HXTR: {len(data) - pos}"

    unpacked = []
    for pidx in range(pair_count):
        s, e = tri_rows[pidx], tri_rows[pidx + 1]
        assert s <= e
        prev_c = -1
        for j in range(s, e):
            c = tri_third[j]
            assert 0 <= c < expected_word_count and c > prev_c, f"HXTR row {pidx} unsorted"
            prev_c = c
            unpacked.append((pidx, c, tri_costs[j]))
    assert unpacked == expected_trigrams, "HXTR round-trip mismatch"


def write_or_check(path: Path, data: bytes, check_only: bool) -> None:
    if check_only:
        if not path.exists() or path.read_bytes() != data:
            raise SystemExit(f"Asset mismatch: {path}")
    else:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(data)


def load_modern_build_files(source_dir: Path, lang: str):
    """Load intermediate outputs produced by scripts/prepare-modern-lexicon.py."""
    bdir = source_dir / "modern-build"
    word_re = WORD[lang].fullmatch

    def read_set(name: str) -> set[str]:
        p = bdir / name
        if not p.exists():
            return set()
        return {
            w.strip().lower()
            for w in p.read_text(encoding="utf-8").splitlines()
            if w.strip() and word_re(w.strip().lower())
        }

    modern_clean = read_set(f"clean-dict-{lang}.txt")
    valid_only = read_set(f"valid-only-{lang}.txt")

    curated_core: dict[str, tuple[str, int]] = {}
    cc_path = bdir / f"curated-core-{lang}.tsv"
    if cc_path.exists():
        for line in cc_path.read_text(encoding="utf-8").splitlines():
            parts = line.split("\t")
            if len(parts) == 3:
                w = parts[0].strip().lower()
                if word_re(w):
                    curated_core[w] = (parts[1].strip(), int(parts[2]))

    modern_caps: dict[str, int] = {}
    mc_path = bdir / f"modern-caps-{lang}.tsv"
    if mc_path.exists():
        for line in mc_path.read_text(encoding="utf-8").splitlines():
            if "\t" in line:
                w, pct = line.split("\t", 1)
                w = w.strip().lower()
                if word_re(w) and pct.strip().isdigit():
                    modern_caps[w] = int(pct.strip())

    print(
        f"modern-build {lang}: clean={len(modern_clean):,}, valid_only={len(valid_only):,}, "
        f"curated_core={len(curated_core):,}, caps={len(modern_caps):,}",
        file=sys.stderr, flush=True,
    )
    return modern_clean, valid_only, curated_core, modern_caps


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("source_dir", type=Path, help="directory with pinned corpus & dictionary files")
    parser.add_argument("--download", action="store_true", help="download missing pinned source files first")
    parser.add_argument("--check", action="store_true", help="verify generated assets match files on disk")
    args = parser.parse_args()

    if args.download:
        download_missing(args.source_dir)
    verify_sources(args.source_dir)

    blocked_en = load_blocked_en(args.source_dir)
    ru_yo_map, eyo_all_forms = build_ru_yo(args.source_dir)
    ru_yo_bytes = encode_ru_yo(ru_yo_map)
    ru_words_lower, ru_words_all = load_russian_words(args.source_dir)

    repo_aosp = {
        "ru": load_repo_wordlist(DICT_DIR / "ru-aosp.txt", "ru"),
        "en": load_repo_wordlist(DICT_DIR / "en-aosp.txt", "en"),
    }
    repo_freq = {
        "ru": load_repo_wordlist(DICT_DIR / "ru.txt", "ru"),
        "en": load_repo_wordlist(DICT_DIR / "en.txt", "en"),
    }
    repo_modern = {
        "ru": load_repo_wordlist(DICT_DIR / "ru-modern.txt", "ru") if (DICT_DIR / "ru-modern.txt").exists() else {},
        "en": load_repo_wordlist(DICT_DIR / "en-modern.txt", "en") if (DICT_DIR / "en-modern.txt").exists() else {},
    }
    modern_pools = {lang: load_modern_build_files(args.source_dir, lang) for lang in ("ru", "en")}

    # Keep the checked-in evaluation split stable when lexical policies change.
    # Only a new corpus without fixtures needs to carve a fresh split.
    heldout_keys: dict[str, set[str]] = {}
    heldout_outputs: dict[Path, bytes] = {}
    for lang in ("ru", "en"):
        heldout_keys[lang] = set()
        for split in ("heldout", "modern-heldout"):
            path = GATE_DIR / f"{lang}-{split}.tsv.gz"
            if path.exists():
                with gzip.open(path, "rt", encoding="utf-8") as lines:
                    keys = {dedup_key(line.split("\t", 1)[1]) for line in lines}
            else:
                data, keys, _ = (carve_heldout(args.source_dir, lang) if split == "heldout"
                                 else carve_modern_heldout(args.source_dir, lang, heldout_keys[lang]))
                heldout_outputs[path] = data
            if len(keys) != HELDOUT_COUNT or keys & heldout_keys[lang]:
                raise ValueError(f"Invalid evaluation split: {path}")
            heldout_keys[lang].update(keys)

    # Step 2: Pass 1 unigrams + capitalization stats for both languages
    p1 = {}
    for lang in ("ru", "en"):
        p1[lang] = pass1_unigrams_and_capitals(args.source_dir, lang, heldout_keys[lang])

    # Step 3: Build never-suggest.tsv from full RU/EN word universes
    ru_universe = set(p1["ru"][0].keys()) | set(repo_aosp["ru"]) | set(repo_freq["ru"]) | set(repo_modern["ru"]) | ru_words_all
    en_universe = set(p1["en"][0].keys()) | set(repo_aosp["en"]) | set(repo_freq["en"]) | set(repo_modern["en"]) | blocked_en
    never_suggest_bytes, historical = build_never_suggest(ru_universe, en_universe, blocked_en)
    del ru_universe, en_universe

    # Step 4: Build clean reference dicts for vocab gating (modern Wiktionary/ESDB/cspell/curated included, valid_only excluded)
    clean_dict = {
        "ru": (ru_words_all | set(repo_aosp["ru"]) | set(repo_modern["ru"]) | modern_pools["ru"][0] | eyo_all_forms | SINGLE["ru"])
        - modern_pools["ru"][1] - RU_HYPHEN_DROPPED - RU_TYPO_TRAPS,
        "en": (set(repo_aosp["en"]) | set(repo_modern["en"]) | modern_pools["en"][0] | SINGLE["en"])
        - modern_pools["en"][1] - EN_BROKEN_CONTRACTIONS - EN_CONTRACTIONS_STRIPPED - EN_TYPO_TRAPS,
    }
    for w in list(clean_dict["ru"]):
        if "ё" in w:
            clean_dict["ru"].add(w.replace("ё", "е"))

    typing_outputs: dict[str, bytes] = {
        "ru.yo": ru_yo_bytes,
        "never-suggest.tsv": never_suggest_bytes,
    }
    summary_lines = [
        f"ru.yo: {len(ru_yo_map)} entries, {len(ru_yo_bytes):,} bytes",
        f"never-suggest.tsv: {len(never_suggest_bytes.splitlines()):,} rules, {len(never_suggest_bytes):,} bytes",
    ]

    # Step 5: Per-language HXTM v3, HXTR v1, HXVB v1, .capitals + 100% round-trip verification
    for lang in ("ru", "en"):
        uni_raw, uni_edited, uni_non_tatoeba, uni_weighted, cap_title, cap_lower, cap_allcaps, cap_mixed, corpus_scales = p1[lang]
        modern_clean, valid_only, curated_core, modern_caps = modern_pools[lang]
        # Backfill missing dictionary priors. Keep the existing six-corpus
        # calibration for spellings with an ordinary LatinIME frequency.
        spoken, total = spoken_frequency.load(args.source_dir, lang)
        scale = 1e7 / total
        recovered = set()
        # The old suppression list also identifies gaps in the source vocabulary.
        # Require a dictionary witness or repeat usage. Retain the spelling, not
        # a forced score. The probability below is independent of the label.
        for word in historical[lang]:
            occurrences = spoken.get(word, 0) + uni_raw[word]
            if occurrences >= 2 or (occurrences and word in clean_dict[lang]):
                clean_dict[lang].add(word)
                recovered.add(word)
        for word in clean_dict[lang]:
            legacy = repo_aosp[lang].get(word)
            count = spoken.get(word, 0)
            if legacy == 1 and (count or uni_raw[word]):
                recovered.add(word)
            elif legacy is None and count >= 50 and word in repo_modern[lang]:
                recovered.add(word)
            sparse = legacy in (None, 1) if word in uni_raw else word in recovered
            if count and sparse:
                uni_weighted[word] += scale * count
        del spoken
        alpha_table, char_to_code, _ = build_alphabet(lang)
        vocab, word_idx, uni_probs, uni_costs = select_hextm_vocab(
            lang,
            uni_raw,
            uni_edited,
            uni_non_tatoeba,
            uni_weighted,
            clean_dict[lang],
            valid_only,
            curated_core,
            repo_aosp[lang],
            repo_freq[lang],
            recovered,
            ru_yo_map if lang == "ru" else {},
            char_to_code,
        )

        # Pass 2a -> HXTM v3
        bi_packed, bi_out_total = pass2_bigrams(args.source_dir, lang, heldout_keys[lang], word_idx, corpus_scales)
        hextm_bytes, pair_lookup, pair_prob, expected_pairs = build_hextm(
            lang, alpha_table, char_to_code, vocab, uni_probs, uni_costs, bi_packed, bi_out_total
        )
        del bi_packed, bi_out_total
        gc.collect()
        verify_hextm(hextm_bytes, lang, vocab, expected_pairs)
        pair_count = len(expected_pairs)
        pair_b_by_idx = [b for _, b, _ in expected_pairs]
        del expected_pairs

        # Pass 2b -> HXTR v1
        tri_packed, tri_out_total = pass2b_trigrams(
            args.source_dir, lang, heldout_keys[lang], word_idx, pair_lookup, corpus_scales
        )
        hxtr_bytes, expected_tri = build_hxtr(
            lang, hextm_bytes, pair_count, pair_b_by_idx, pair_prob, uni_probs, tri_packed, tri_out_total
        )
        del tri_packed, tri_out_total, pair_lookup, pair_prob, pair_b_by_idx
        gc.collect()
        verify_hxtr(hxtr_bytes, hextm_bytes, pair_count, len(vocab), expected_tri)
        tri_count = len(expected_tri)
        del expected_tri

        # HXVB v1
        validb_bytes, validb_words_utf8 = build_validb_for_lang(
            lang,
            vocab,
            uni_costs,
            uni_raw,
            uni_edited,
            repo_aosp[lang],
            repo_freq[lang],
            repo_modern[lang],
            modern_clean,
            valid_only,
            curated_core,
            ru_words_lower if lang == "ru" else set(),
            ru_words_all if lang == "ru" else set(),
            ru_yo_map if lang == "ru" else {},
        )
        verify_validb(validb_bytes, validb_words_utf8)
        validb_count = len(validb_words_utf8)
        del validb_words_utf8

        # .capitals
        cap_bytes, cap_count = build_capitals(
            lang, set(vocab), cap_title, cap_lower, cap_allcaps, cap_mixed, modern_caps
        )

        typing_outputs[f"{lang}.hextm"] = hextm_bytes
        typing_outputs[f"{lang}.hxtr"] = hxtr_bytes
        typing_outputs[f"{lang}.validb"] = validb_bytes
        typing_outputs[f"{lang}.capitals"] = cap_bytes

        summary_lines.extend([
            f"{lang}.hextm: {len(vocab):,} words, {pair_count:,} bigrams, {len(hextm_bytes):,} bytes (verified)",
            f"{lang}.hxtr: {tri_count:,} trigrams, {len(hxtr_bytes):,} bytes (verified)",
            f"{lang}.validb: {validb_count:,} words, {len(validb_bytes):,} bytes (verified)",
            f"{lang}.capitals: {cap_count:,} entries, {len(cap_bytes):,} bytes",
        ])

    # Step 6: SHA256SUMS for app/src/main/assets/typing/
    sha_lines = []
    # The neural models are trained separately. Retain them in the manifest
    # without overwriting their weights when refreshing the dictionaries.
    trained = ("en.context", "gesture.bin", "ru.context", "ru.next", "ru.pieces", "ru.style", "ru.swipe")
    for fname in sorted((*typing_outputs, *trained)):
        data = (OUT_DIR / fname).read_bytes() if fname in trained else typing_outputs[fname]
        digest = hashlib.sha256(data).hexdigest()
        sha_lines.append(f"{digest}  {fname}\n")
    typing_outputs["SHA256SUMS"] = "".join(sha_lines).encode("ascii")

    # Step 7: Write or verify all output files
    for path, data in heldout_outputs.items():
        write_or_check(path, data, args.check)
    for fname, data in typing_outputs.items():
        write_or_check(OUT_DIR / fname, data, args.check)

    print("\n=== Typing Model Build Summary ===", file=sys.stderr)
    for line in summary_lines:
        print("  " + line, file=sys.stderr)
    print("\n=== SHA256SUMS ===", file=sys.stderr)
    sys.stderr.write(typing_outputs["SHA256SUMS"].decode("ascii"))


if __name__ == "__main__":
    main()
