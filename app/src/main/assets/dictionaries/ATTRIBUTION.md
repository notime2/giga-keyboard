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
The keyboard merges these lists with the AOSP lexicon. The full `ru_full.txt`
and `en_full.txt` files from the same commit also supply observed frequencies
for previously unrated words in the modern supplements and typing models.
Their source hashes are in `scripts/spoken_frequency.py`.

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
  (CC BY 4.0) with additional English inflections, an everyday/medical/mild modern allowlist,
  and the Russian pattern with false-positive guards.

Transformations: sentences were deduplicated and tokenised into lowercase word
forms (Russian hyphenated words and English contractions kept) and boundaries
(sentence start, comma, colon, dash). Counts were normalised per corpus and mixed
with weights Tatoeba 0.70, DHPLT 2024_2025 1.0, HPLT 3.0 ID 0.50, Leipzig web 0.40,
Leipzig news 2024/2025 0.45. Capitalised words inside sentences (names),
Tatoeba meta/Kabyle artifacts, hybrid `valid_only` variants, repeated words and stray
single letters are never suggested. Kept: the most frequent 60,000 Russian and 30,000
English one-word contexts, and up to 120,000 Russian and 80,000 English two-word contexts
whose merged result differs from the one-word row.
The table includes profanity. Both modes use the same stored rows.
The runtime switch controls the exclusion of words marked `swear` in `never-suggest.tsv`.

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
normalised with per-corpus weights (DHPLT 2024_2025 0.65, Tatoeba 1.05 with OOV-name skew cap,
HPLT 3.0 ID 0.60, News 2024/2025 0.35, Wikipedia 0.25, Web 0.25), quantised to `-round(log(p) * 8)` costs,
and entropy-pruned (`gain = c * log(p / (0.4 * backoff)) > 0`) into `HXTM` v3 (unigrams + bigrams,
with Russian `base('й') == code('й')` and `base('ё') == code('е')`) and `HXTR` v1 (trigrams linked to
`HXTM` by SHA-256 prefix). Valid wordsets are front-coded and raw-deflate compressed into `HXVB` v1 pages.
Words missing a reliable LatinIME prior can use OpenSubtitles counts normalized
to the same ten-million-token scale. Historically omitted spellings with repeated
usage or independent dictionary confirmation may survive vocabulary pruning.
Their rank comes from measured usage.

The separate quantized word predictors `ru.context` and `en.context` are trained from the
Tatoeba, DHPLT, HPLT and Leipzig web text above using `scripts/train-context.py` and the existing
typing and next-word vocabularies. New rows were trained with the encoder and
shared word vectors frozen to preserve the feature space of existing personal profiles.
Distributed under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/).

The Russian continuation model in typing/ru.next uses
[ruGPT-3-small](https://huggingface.co/ai-forever/rugpt3small_based_on_gpt2/tree/a9307e696cd3c5b7f953ff4cb19d76a4d81821d5)
from SberDevices. See assets/third-party/ruGPT-3-small-MIT-LICENSE.txt.
The converter scripts/prepare-russian-continuations.py reduces the vocabulary to Russian
input and outputs permitted by next-words.bin and quantizes the model to 4 bits per weight
with a shared scale for each group of 64. Calibration uses the Leipzig web 2019 source
listed above. The derived output vocabulary retains the continuation table's CC BY-SA 4.0 license.

The index typing/ru.pieces maps the existing Russian typing vocabulary to ruGPT tokens.
It is generated offline from ru.hextm and ru.next by scripts/prepare-russian-pieces.py.
The index contains token IDs, conditional unigram costs and word boundaries.
It is distributed under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/).

The paired gesture weights in the APK are trained with scripts/train-gesture.py.
Both use the [FUTO swipe-1 training split](https://huggingface.co/datasets/futo-org/swipe.futo.org/tree/d71bf5fd7f45b3e7c2ed2d76a21b0dbd3b4ba566),
copyright (c) 2025 FUTO, MIT License. See assets/third-party/FUTO-swipe-MIT-LICENSE.txt.
The Russian model also uses [NeuroSwipe training data, Yandex Cup 2023](https://disk.yandex.ru/d/IYiSpLob-zAxqg).
The optional Russian gesture model in typing/ru.swipe is trained separately
with scripts/russian-swipe/train.py using the training portion of NeuroSwipe.
It contains quantized weights, aggregate word frequencies and extra spellings
derived from the existing typing and swipe dictionaries and patterns for repeated laughter.
For unobserved spellings, both Russian swipe priors use the normalized text
probability multiplied by the size of the respective gesture training sample.
The dictionary portion retains the terms of its sources above.
The APK contains no raw gesture data.

The shared Russian personalization weights in `typing/ru.style` were trained locally
on numeric ranking examples from the following public sources.

- [Russian IT Community Corpus](https://huggingface.co/datasets/wwewtech/russian-it-community-corpus/tree/33ea35a1123081d2c2172528d83ebee098601aa9), Russian IT Community Open Research Group, 2026. [Dataset card and terms](https://huggingface.co/datasets/wwewtech/russian-it-community-corpus/blob/33ea35a1123081d2c2172528d83ebee098601aa9/README.md).
- [Russian dialogues](https://huggingface.co/datasets/Den4ikAI/russian_dialogues/tree/94415c507af3bb878bd62448780209c8681deaaa), Denis Petrov, 2023, MIT as indicated by the dataset card.
- [Tatoeba contributors](https://tatoeba.org/en/downloads), Russian detailed export of 2026-12-19, [CC BY 2.0 FR](https://creativecommons.org/licenses/by/2.0/fr/).

The personal projection and motion corrections start empty and learn on the device.
The shared ranker contains no chat messages, contributor names or stored user profiles.

To regenerate and round-trip verify dictionary assets with a diff report, run:
`python3 scripts/refresh-dictionaries.py <directory> --report <report.md>`
