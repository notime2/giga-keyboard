#!/usr/bin/env python3
"""Deterministic, dependency-free Russian and English morphological expander
for data/modern-lexicon/{ru-lemmas,en-words}.tsv.

Generates clean, grammatically accurate inflected wordforms for productive
modern loanwords and neologisms (nouns, adjectives, verbs) without heuristic
hallucinations on indeclinables (INV).
"""
from __future__ import annotations

import re

RU_VOWELS = set("аеёиоуыэюя")
RU_VELARS = set("гкх")
RU_SIBILANTS = set("жчшщ")
RU_LABIALS = set("бвмпф")

RU_WORD_RE = re.compile(r"^[а-яё]+(?:-[а-яё]+)*$")
EN_WORD_RE = re.compile(r"^[a-z]+(?:'[a-z]+|-[a-z]+)*$")


def _add_yo_pair(forms: set[str]) -> set[str]:
    out = set(forms)
    for w in list(forms):
        if "ё" in w:
            out.add(w.replace("ё", "е"))
    return out


def _fem_gen_pl_ka(stem: str) -> str:
    """Genitive plural for feminine -ка/-га/-ха nouns (нейронка -> нейронок, таска -> тасок, фича handled elsewhere)."""
    if len(stem) >= 2 and stem[-1] == "к":
        prev = stem[-2]
        if prev in ("ь", "й"):
            return stem[:-2] + "ек"
        if prev in RU_SIBILANTS or prev == "ц":
            return stem[:-1] + "ек"
        if prev not in RU_VOWELS:
            return stem[:-1] + "ок"
    return stem


def _verb_1sg_it(stem: str) -> str | None:
    """Conservative 1st-person singular for -ить verbs (avoids awkward consonant mutations on slang)."""
    if not stem:
        return None
    last = stem[-1]
    if last in RU_LABIALS:
        return stem + "лю"
    if last in RU_SIBILANTS:
        return stem + "у"
    if last in ("л", "р", "н", "о", "а", "е"):
        return stem + "ю"
    # For -т/-д/-с/-з/-ст (коммитить, хайпить, фиксить, релизить, рофлить), 1sg often varies or is avoided in writing;
    # keep -л/-р/-н/labials/sibilants exact, skip uncertain mutations to prevent ungrammatical forms.
    return None


def expand_ru(lemma: str, morph: str) -> list[str]:
    """Expand a Russian lemma according to its explicit morphological class."""
    w = lemma.strip().lower()
    if not w or not RU_WORD_RE.match(w):
        return []
    forms: set[str] = {w}

    if morph == "INV":
        return sorted(_add_yo_pair(forms))

    if morph in ("M_HARD", "M_ANIM", "M_VELAR", "M_ANIM_VELAR", "M_SIB", "M_ANIM_SIB"):
        anim = "ANIM" in morph
        velar = "VELAR" in morph or w[-1] in RU_VELARS
        sib = "SIB" in morph or w[-1] in RU_SIBILANTS
        # Sg: nom, gen, dat, acc, ins, pre
        forms.update({w + "а", w + "у", w + "е"})
        if sib:
            forms.add(w + "ем")
            forms.update({w + "и", w + "ей", w + "ам", w + "ами", w + "ах"})
        elif velar:
            forms.add(w + "ом")
            forms.update({w + "и", w + "ов", w + "ам", w + "ами", w + "ах"})
        else:
            forms.add(w + "ом")
            forms.update({w + "ы", w + "ов", w + "ам", w + "ами", w + "ах"})
        if anim:
            # acc.sg == gen.sg (already added), acc.pl == gen.pl (already added)
            pass

    elif morph in ("M_J", "M_ANIM_J"):
        # e.g. деплой -> деплоя, деплою, деплоем, деплое, деплои, деплоев, деплоям, деплоями, деплоях
        if w.endswith("й"):
            s = w[:-1]
            forms.update({
                s + "я", s + "ю", s + "ем", s + "е",
                s + "и", s + "ев", s + "ям", s + "ями", s + "ях",
            })

    elif morph == "M_IY":
        # e.g. репозиторий -> репозитория, репозиторию, репозиторием, репозитории, репозиториев, репозиториям...
        if w.endswith("ий"):
            s = w[:-2]
            forms.update({
                s + "ия", s + "ию", s + "ием", s + "ии",
                s + "иев", s + "иям", s + "иями", s + "иях",
            })

    elif morph in ("F_A", "F_ANIM_A"):
        if w.endswith("а"):
            s = w[:-1]
            forms.update({
                s + "ы", s + "е", s + "у", s + "ой",
                s, s + "ам", s + "ами", s + "ах",
            })

    elif morph in ("F_KA", "F_ANIM_KA"):
        if w.endswith("а"):
            s = w[:-1]
            gpl = _fem_gen_pl_ka(s)
            forms.update({
                s + "и", s + "е", s + "у", s + "ой",
                gpl, s + "ам", s + "ами", s + "ах",
            })

    elif morph in ("F_SHA", "F_ANIM_SHA"):
        # фича -> фичи, фиче, фичу, фичей, фич, фичам, фичами, фичах
        if w.endswith("а"):
            s = w[:-1]
            forms.update({
                s + "и", s + "е", s + "у", s + "ей", s + "ой",
                s, s + "ам", s + "ами", s + "ах",
            })

    elif morph == "F_IYA":
        if w.endswith("ия"):
            s = w[:-2]
            forms.update({
                s + "ии", s + "ию", s + "ией",
                s + "ий", s + "иям", s + "иями", s + "иях",
            })

    elif morph == "F_SOFT":
        # нейросеть -> нейросети, нейросетью, нейросетей, нейросетям, нейросетями, нейросетях
        if w.endswith("ь"):
            s = w[:-1]
            forms.update({
                s + "и", s + "ью",
                s + "ей", s + "ям", s + "ями", s + "ях",
            })

    elif morph == "N_O":
        if w.endswith("о"):
            s = w[:-1]
            forms.update({
                s + "а", s + "у", s + "ом", s + "е",
                s, s + "ам", s + "ами", s + "ах",
            })

    elif morph == "N_IE":
        if w.endswith("ие"):
            s = w[:-2]
            forms.update({
                s + "ия", s + "ию", s + "ием", s + "ии",
                s + "ий", s + "иям", s + "иями", s + "иях",
            })

    elif morph == "PL_HARD":
        # эйрподсы -> эйрподсов, эйрподсам, эйрподсами, эйрподсах
        if w.endswith(("ы", "и")):
            s = w[:-1]
            forms.update({s + "ов", s + "ам", s + "ами", s + "ах"})

    elif morph == "PL_FEM_KA":
        # госуслуги -> госуслуг, госуслугам, госуслугами, госуслугах
        if w.endswith("и"):
            s = w[:-1]
            forms.update({s, s + "ам", s + "ами", s + "ах"})

    elif morph == "ADJ_HARD":
        # вайбовый -> вайбовая, вайбовое, вайбовые, ..., вайбово
        if w.endswith("ый"):
            s = w[:-2]
            forms.update({
                s + "ая", s + "ое", s + "ые",
                s + "ого", s + "ому", s + "ым", s + "ом",
                s + "ой", s + "ую",
                s + "ых", s + "ыми",
                s + "о",
            })

    elif morph == "ADJ_VELAR":
        # веганский -> веганская, веганское, веганские, веганского, ...
        if w.endswith("ий"):
            s = w[:-2]
            forms.update({
                s + "ая", s + "ое", s + "ие",
                s + "ого", s + "ому", s + "им", s + "ом",
                s + "ой", s + "ую",
                s + "их", s + "ими",
            })

    elif morph == "V_IT":
        if w.endswith("ить"):
            s = w[:-3]
            f1 = _verb_1sg_it(s)
            if f1:
                forms.add(f1)
            th_pl = "ат" if s and s[-1] in RU_SIBILANTS else "ят"
            forms.update({
                s + "ишь", s + "ит", s + "им", s + "ите", s + th_pl,
                s + "ил", s + "ила", s + "ило", s + "или",
                s + "и", s + "ите",
            })

    elif morph == "V_IT_REFL":
        if w.endswith("иться"):
            s = w[:-5]
            f1 = _verb_1sg_it(s)
            if f1:
                forms.add(f1 + "сь")
            th_pl = "атся" if s and s[-1] in RU_SIBILANTS else "ятся"
            forms.update({
                s + "ишься", s + "ится", s + "имся", s + "итесь", s + th_pl,
                s + "ился", s + "илась", s + "илось", s + "ились",
                s + "ись",
            })

    elif morph == "V_AT":
        # тапать, свайпать, лутать, чекать
        if w.endswith("ать"):
            s = w[:-3]
            forms.update({
                s + "аю", s + "аешь", s + "ает", s + "аем", s + "аете", s + "ают",
                s + "ал", s + "ала", s + "ало", s + "али",
                s + "ай", s + "айте",
            })

    elif morph == "V_NUT":
        # тапнуть, свайпнуть, лайкнуть, чекнуть
        if w.endswith("нуть"):
            s = w[:-4]
            forms.update({
                s + "ну", s + "нешь", s + "нет", s + "нем", s + "нете", s + "нут",
                s + "нёшь", s + "нёт", s + "нём", s + "нёте",
                s + "нул", s + "нула", s + "нуло", s + "нули",
                s + "ни", s + "ните",
            })

    elif morph == "V_NUT_REFL":
        # синкануться -> синканусь, синканемся, синканулся, синканулись
        if w.endswith("нуться"):
            s = w[:-6]
            forms.update({
                s + "нусь", s + "нешься", s + "нется", s + "немся", s + "нетесь", s + "нутся",
                s + "нёшься", s + "нётся", s + "нёмся", s + "нётесь",
                s + "нулся", s + "нулась", s + "нулось", s + "нулись",
                s + "нись", s + "нитесь",
            })

    elif morph == "V_OVAT":
        # кэшировать, прокрастинировать, кайфовать, тильтовать
        if w.endswith("овать"):
            s = w[:-5]
            forms.update({
                s + "ую", s + "уешь", s + "ует", s + "уем", s + "уете", s + "уют",
                s + "овал", s + "овала", s + "овало", s + "овали",
                s + "уй", s + "уйте",
            })

    elif morph == "V_EVAT":
        # кринжевать -> кринжую, кринжуешь, кринжует, кринжуем, кринжуют, кринжевал, кринжевала, кринжевали
        if w.endswith("евать"):
            s = w[:-5]
            forms.update({
                s + "ую", s + "уешь", s + "ует", s + "уем", s + "уете", s + "уют",
                s + "евал", s + "евала", s + "евало", s + "евали",
                s + "уй", s + "уйте",
            })

    else:
        raise ValueError(f"Unknown RU morph class {morph!r} for {lemma!r}")

    return sorted(f for f in _add_yo_pair(forms) if RU_WORD_RE.match(f) and 2 <= len(f) <= 40)


def expand_en(word: str, morph: str) -> list[str]:
    """Expand an English word according to its explicit morphological class."""
    w = word.strip().lower()
    if not w or not EN_WORD_RE.match(w):
        return []
    forms: set[str] = {w}

    if morph == "INV":
        pass
    elif morph == "N":
        if w.endswith(("s", "x", "z", "ch", "sh")):
            forms.add(w + "es")
        elif len(w) > 2 and w.endswith("y") and w[-2] not in "aeiou":
            forms.add(w[:-1] + "ies")
        else:
            forms.add(w + "s")
    elif morph == "V":
        # Regular verb: +s/+es, +ed, +ing
        if w.endswith(("s", "x", "z", "ch", "sh")):
            forms.add(w + "es")
        elif len(w) > 2 and w.endswith("y") and w[-2] not in "aeiou":
            forms.add(w[:-1] + "ies")
        else:
            forms.add(w + "s")
        if w.endswith("e") and not w.endswith(("ee", "ye", "oe")):
            forms.add(w + "d")
            forms.add(w[:-1] + "ing")
        elif len(w) > 2 and w.endswith("y") and w[-2] not in "aeiou":
            forms.add(w[:-1] + "ied")
            forms.add(w + "ing")
        else:
            forms.add(w + "ed")
            forms.add(w + "ing")
    elif morph == "V_DBL":
        # Verb doubling final consonant: mog -> mogs, mogged, mogging; ship -> ships, shipped, shipping
        forms.update({w + "s", w + w[-1] + "ed", w + w[-1] + "ing"})
    elif morph == "ADJ":
        forms.add(w)
    else:
        raise ValueError(f"Unknown EN morph class {morph!r} for {word!r}")

    return sorted(f for f in forms if EN_WORD_RE.match(f) and 2 <= len(f) <= 40)


if __name__ == "__main__":
    # Quick smoke verification
    for sample, cls in [
        ("промпт", "M_HARD"),
        ("нейронка", "F_KA"),
        ("деплой", "M_J"),
        ("деплоить", "V_IT"),
        ("тапать", "V_AT"),
        ("свайпнуть", "V_NUT"),
        ("вайбовый", "ADJ_HARD"),
        ("саммари", "INV"),
    ]:
        print(f"RU {sample} ({cls}): {expand_ru(sample, cls)}")
    for sample, cls in [
        ("doomscroll", "V"),
        ("finetune", "V"),
        ("mog", "V_DBL"),
        ("worktree", "N"),
    ]:
        print(f"EN {sample} ({cls}): {expand_en(sample, cls)}")
