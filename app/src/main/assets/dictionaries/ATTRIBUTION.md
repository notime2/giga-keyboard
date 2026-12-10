Offline swipe lexicons derived from AOSP LatinIME ru and en_US dictionaries.
Copyright (C) The Android Open Source Project. Apache License, Version 2.0.
https://android.googlesource.com/platform/packages/inputmethods/LatinIME/+/refs/tags/android-security-13.0.0_r32/dictionaries/
The upstream LatinIME NOTICE credits dictionary content to Lexiteria LLC.
The original NOTICE is included in the APK as assets/third-party/LatinIME-NOTICE.txt.
Changes: normalized case, filtered to single alphabetic entries (2–40 chars), converted weights with exp(f/16), and merged the AOSP LatinIME wordlists with expanded LatinIME format=2 Russian (`main_ru.xml`) and English (`main_en.xml`) wordlists (`YandexDictEnRu.zip`, retaining f=0 entries at minimum weight 1). See scripts/prepare-dictionaries.py and scripts/convert-latinime-xml.py.

The separate en.txt / ru.txt frequency lists are unmodified FrequencyWords data by
hermitdave, based on OpenSubtitles2018 (OPUS); licensed CC BY-SA 4.0.
https://github.com/hermitdave/FrequencyWords/tree/525f9b560de45753a5ea01069454e72e9aa541c6/content/2018
https://creativecommons.org/licenses/by-sa/4.0/
The lists are separate files. During running, the app merges their candidates with the AOSP lexicon.

The separate `ru-modern.txt` / `en-modern.txt` modern swipe supplements are licensed under
[CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) and built reproducibly by
`scripts/prepare-modern-lexicon.py` from:
- [Kaikki.org / Wiktextract](https://kaikki.org/) Wiktionary extracts (`ruwiktionary` and `enwiktionary`,
  Wiktionary contributors, [CC BY-SA 3.0 / 4.0](https://creativecommons.org/licenses/by-sa/4.0/);
  Tatu Ylonen, *Wiktextract*, LREC 2022).
- [DHPLT / HPLT 3.0](https://hplt-project.org/datasets/v3.0) (`2024_2025` diachronic web corpora and
  `web-register` Interactive Discussion / Spoken 2023–2024 conversational slices),
  [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/), filtered at document level against SEO/casino/spam.
- [Leipzig Corpora Collection](https://wortschatz.uni-leipzig.de/en/download/),
  Universität Leipzig, CC BY 4.0: `rus_news_2024_1M`, `eng_news_2025_1M`,
  `rus-ru_web-public_2019_1M`, `eng-com_web-public_2018_1M`.
- [English Speller Database (ESDB v2 / SCOWL)](https://github.com/en-wl/wordlist)
  (Copyright 2000–2026 Kevin Atkinson, permissive notice; COCA 3-gram data used under NDA notice).
- MIT-licensed domain wordlists from [streetsidesoftware/cspell-dicts](https://github.com/streetsidesoftware/cspell-dicts)
  (`en_US`, `en-slang`, `software-terms`, `companies`, `cryptocurrencies`, `data-science`,
  `fullstack`, `gaming-terms`, `k8s`, `docker`; GPL Russian dictionaries are NOT used).
- [Wikimedia Pageviews](https://wikimedia.org/api/rest_v1/) (CC0) & Wikipedia titles (CC BY-SA 4.0)
  for high-traffic 2025–2026 brands and proper nouns.
- Curated project lexicon in `data/modern-lexicon/{ru-lemmas,en-words}.tsv` expanded with
  `scripts/modern_morph.py` using a hybrid policy (canonical/colloquial words in swipe + `validb`;
  non-standard phonetic brand variants and rare meme slang strictly in `validb` only).

`next-words.bin` is a ranked continuation table licensed under
[CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). It contains
word bigram and trigram continuations (top 3) for Russian and English and no
source sentences or typed user text.

- [Tatoeba](https://tatoeba.org/) per-language sentence exports `rus_sentences.tsv`
  and `eng_sentences.tsv`, [CC BY 2.0 FR](https://creativecommons.org/licenses/by/2.0/fr/)
  (some sentences CC0). SHA-256 digests are pinned in `scripts/prepare-next-words.py`.
- [DHPLT / HPLT 3.0](https://data.hplt-project.org/three/diachronic/) (`2024_2025` quality-filtered
  and HPLT 3.0 Interactive Discussion / Spoken 2023–2024 slices), [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/).
- [Leipzig Corpora Collection](https://wortschatz.uni-leipzig.de/en/download/),
  Universität Leipzig, CC BY 4.0: `rus-ru_web-public_2019_1M`, `rus_news_2024_1M`,
  `eng-com_web-public_2018_1M`, `eng_news_2025_1M` (D. Goldhahn, T. Eckart and
  U. Quasthoff, *Building Large Monolingual Dictionaries at the Leipzig Corpora
  Collection*, LREC 2012).
- Offensive-word filter: `scripts/taboo_filter.py` combining
  [LDNOOBW](https://github.com/LDNOOBW/List-of-Dirty-Naughty-Obscene-and-Otherwise-Bad-Words/tree/5faf2ba42d7b1c0977169ec3611df25a3c08eb13)
  (CC BY 4.0) minus everyday/medical/mild modern allowlist, and the Russian pattern with false-positive guards.

Transformations: sentences were deduplicated and tokenised into lowercase word
forms (Russian hyphenated words and English contractions kept) and boundaries
(sentence start, comma, colon, dash). Counts were normalised per corpus and mixed
with weights Tatoeba 0.70, DHPLT 2024_2025 1.0, HPLT 3.0 ID 0.50, Leipzig web 0.40,
Leipzig news 2024/2025 0.45. Capitalised words inside sentences (names), hard profanity,
Tatoeba meta/Kabyle artifacts, hybrid `valid_only` variants, repeated words and stray
single letters are never suggested. Kept: the most frequent 60,000 Russian and 30,000
English one-word contexts, and up to 120,000 Russian and 80,000 English two-word contexts
whose merged result differs from the one-word row.

## Offline Typing & Autocorrect Models (`app/src/main/assets/typing/`)

The binary typing models (`ru.hextm`, `en.hextm`, `ru.validb`, `en.validb`,
`ru.hxtr`, `en.hxtr`), sentence-internal capitalization tables (`ru.capitals`,
`en.capitals`), unambiguous Russian `ё` restoration table (`ru.yo`), and
suppression list (`never-suggest.tsv`) are licensed under
[CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). They contain
only aggregated word-level statistics, valid-word tables, and orthographic
mappings, with no source sentences or typed user text.

Sources (all URLs and SHA-256 digests pinned in `scripts/prepare-typing-models.py` and `scripts/prepare-modern-lexicon.py`):

- [Tatoeba](https://tatoeba.org/) per-language sentence exports `rus_sentences.tsv`
  and `eng_sentences.tsv`, [CC BY 2.0 FR](https://creativecommons.org/licenses/by/2.0/fr/)
  (some sentences CC0). 2,000 clean sentences per language are deterministically
  carved out into `tests/typing-gate/{ru,en}-heldout.tsv.gz` and excluded from
  all training counts before n-gram extraction.
- [DHPLT / HPLT 3.0](https://data.hplt-project.org/three/diachronic/) (`2024_2025` quality-filtered
  and HPLT 3.0 Interactive Discussion / Spoken 2023–2024 conversational slices),
  [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/). 2,000 clean modern sentences per language
  are deterministically carved out into `tests/typing-gate/{ru,en}-modern-heldout.tsv.gz`
  and excluded from all training counts.
- [Leipzig Corpora Collection](https://wortschatz.uni-leipzig.de/en/download/),
  Universität Leipzig, CC BY 4.0: `rus-ru_web-public_2019_1M`, `rus_news_2024_1M`,
  `rus_wikipedia_2021_1M`, `eng-com_web-public_2018_1M`, `eng_news_2025_1M`, and
  `eng_wikipedia_2016_1M`.
- [Kaikki.org / Wiktextract](https://kaikki.org/) Wiktionary extracts (CC BY-SA 3.0/4.0),
  [ESDB v2](https://github.com/en-wl/wordlist) (permissive), MIT-licensed
  [cspell-dicts](https://github.com/streetsidesoftware/cspell-dicts), and curated
  `data/modern-lexicon/` for modern vocabulary validation, inflections, brands, and hybrid `valid_only` protection.
- [e2yo/eyo-kernel](https://github.com/e2yo/eyo-kernel/tree/95577dfb33127956d1f5bd70d898e2af0df8cd97)
  (`dictionary/safe.txt` and `dictionary/not_safe.txt`), MIT License, supplemented with
  homograph-checked modern unambiguous `ё` forms (`удалёнка`, `сёрчить`, `сёрфить`, `бёрнаут`).
- [danakt/russian-words](https://github.com/danakt/russian-words/tree/d68c007fe9260d2d40ce413f13f77335c5af1e62)
  (`russian.txt`), MIT License. Combined with `ru-aosp.txt`, `ru.txt`, `ru-modern.txt`,
  curated `valid_only`, and attested corpus/Wiktionary wordforms to build `ru.validb`.
- Offensive-word filter: `scripts/taboo_filter.py` (LDNOOBW CC BY 4.0 with everyday/mild allowlist;
  Russian pattern with false-positive guards).
- Binary container format design (`HXTM` / `HXVB`): adapted from
  [Hex](https://github.com/anomalyco/hex), MIT License (see `notices/Hex-MIT-LICENSE.txt`).

Transformations: corpora are deduplicated, spam-filtered, and filtered against both held-out sets,
normalised with per-corpus weights (DHPLT 2024_2025 1.0, Tatoeba 0.70 with OOV-name skew cap,
HPLT 3.0 ID 0.45, News 2024/2025 0.45, Wikipedia 0.35, Web 0.30), quantised to `-round(log(p) * 8)` costs,
and entropy-pruned (`gain = c * log(p / (0.4 * backoff)) > 0`) into `HXTM` v3 (unigrams + bigrams,
with Russian `base('й') == code('й')` and `base('ё') == code('е')`) and `HXTR` v1 (trigrams linked to
`HXTM` by SHA-256 prefix). Valid wordsets are front-coded and raw-deflate compressed into `HXVB` v1 pages.

To regenerate and round-trip verify all assets with a diff report, run:
`python3 scripts/refresh-dictionaries.py <directory> --report <report.md>`
