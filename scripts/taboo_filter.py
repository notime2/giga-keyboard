#!/usr/bin/env python3
"""Shared taboo / profanity filter for ГигаКлавиатура dictionary builders.

Policy ("Строгий + починка багов + Более мягкий режим"):
- Hard profanity & slurs (RU мат / EN hard profanity) are strictly blocked from
  suggestions, autocorrect targets, next-words, and built-in swipe.
  (Manual typing of words present in validb is never censored, and user-added
  personal dictionary words always work in swipe.)
- Fixes RU regex false positives on normal literary words:
  бляха/бляшка, всухую/вглухую/втихую/претихую, заштрихую, *-ухую/*-верхую/*-брюхую,
  сучковат*/сучков*/сучкорез*.
- Mild mode: unblocks normal everyday, medical, and mild internet/slang words
  falsely caught by LDNOOBW in EN (sex, sexy, sexual, nude, escort, suck, sucks,
  butt, erotic, orgasm, nsfw, shitpost, enshittification, penis, vagina, nipple,
  panties, viagra, kink, fetish, lingerie) while keeping mild RU colloquialisms
  (хрень, фигня, срач, жопа) allowed.
"""
from __future__ import annotations

import re
from pathlib import Path

RU_TABOO = re.compile(
    r"пизд|ху[йеяюи]|^(?:за|на|от|вы|по|у|до|раз|при|про|об|под|из|съ|отъ|подъ|въ|долбо|ъ)?ъ?[её]б(?:[аеилнутё]|$)"
    r"|^бля|^муд(?:ак|ил|о[хзв]|еб)|^пид[оа]р|^гандон|^шлюх|^сук(?:а|и|у|ой|ам|ин)|^сучк|^залуп|^дроч|^говн|^манд[аеуы]$"
)

RU_TABOO_OK = re.compile(
    r"страх|псих|штриху"
    r"|^бля[хш](?:а|и|е|у|ой|ою|ек|ка|ки|ке|ку|кой|кою|кам|ками|ках|ечк|енк|ам|ами|ах|$)"
    r"|^сучк(?:оват|ов|орез)"
    r"|(?:^|в|не|полу|пере|под|пре|сверх|по)(?:плох|сух|тих|глух|ветх|лих)ую$"
    r"|(?:ух|верх|брюх|лох|мох|пух|дух|мех|чех|орех|петух|пастух|лопух)ую$"
)

# Everyday, medical, and mild modern internet/slang terms over-blocked by LDNOOBW
EN_MILD_ALLOW = frozenset({
    "sex", "sexy", "sexual", "sexuality",
    "nude", "nudes", "naked",
    "escort", "escorts",
    "suck", "sucks", "sucking", "sucked",
    "butt", "erotic", "erotica", "orgasm", "orgasms",
    "nsfw", "shitpost", "shitposting", "shitposts", "enshittification",
    "crap", "crappy", "damn", "damned", "hell", "wtf",
    "penis", "vagina", "nipple", "nipples", "panties", "viagra",
    "kink", "kinky", "fetish", "lingerie",
})


def load_blocked_en(source_dir: Path) -> set[str]:
    """Load LDNOOBW English blocklist minus EN_MILD_ALLOW."""
    raw = {
        w.strip().lower()
        for w in (source_dir / "ldnoobw-en.txt").read_text(encoding="utf-8").splitlines()
        if w.strip() and " " not in w.strip()
    }
    return raw - EN_MILD_ALLOW


def is_taboo(word: str, lang: str, blocked_en: set[str]) -> bool:
    low = word.lower()
    if lang == "ru":
        w = low.replace("ё", "е")
        return bool(RU_TABOO.search(w)) and not bool(RU_TABOO_OK.search(w))
    if low in EN_MILD_ALLOW:
        return False
    return low in blocked_en or any(part in blocked_en for part in low.split("'"))


if __name__ == "__main__":
    # Self-test for bug fixes + strictness + mild mode
    blocked = {"fuck", "shit", "bitch", "asshole", "sex", "sexy", "nude", "nsfw", "sucks", "porn"} - EN_MILD_ALLOW
    for ok_ru in (
        "плохую", "всухую", "вглухую", "втихую", "претихую", "заштрихую",
        "лопоухую", "вислоухую", "белобрюхую", "безверхую", "бляха", "бляшка",
        "бляшечка", "сучковатую", "сучковую", "сучкорезную", "страхую", "психую",
        "хрень", "фигня", "жопа", "срач",
    ):
        assert not is_taboo(ok_ru, "ru", blocked), f"False positive on RU {ok_ru!r}"
    for bad_ru in ("хуй", "пиздец", "блядь", "блять", "ебать", "мудак", "пидор", "сука", "сучка", "говно"):
        assert is_taboo(bad_ru, "ru", blocked), f"Missed hard RU profanity {bad_ru!r}"
    for ok_en in ("sex", "sexy", "nude", "nsfw", "sucks", "shitpost", "enshittification"):
        assert not is_taboo(ok_en, "en", blocked), f"False positive on EN {ok_en!r}"
    for bad_en in ("fuck", "shit", "bitch", "asshole", "porn"):
        assert is_taboo(bad_en, "en", blocked), f"Missed hard EN profanity {bad_en!r}"
    print("taboo_filter self-test passed")
