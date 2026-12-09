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

`next-words.bin` is a ranked continuation table licensed under
[CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). It contains
word bigram and trigram continuations (top 3) for Russian and English and no
source sentences or typed user text.

- [Tatoeba](https://tatoeba.org/) per-language sentence exports `rus_sentences.tsv`
  and `eng_sentences.tsv`, [CC BY 2.0 FR](https://creativecommons.org/licenses/by/2.0/fr/)
  (some sentences CC0). The exports are updated weekly; the SHA-256 of the
  snapshot used is pinned in `scripts/prepare-next-words.py`.
- [Leipzig Corpora Collection](https://wortschatz.uni-leipzig.de/en/download/),
  Universität Leipzig, CC BY 4.0: `rus-ru_web-public_2019_1M`, `rus_news_2023_1M`,
  `eng-com_web-public_2018_1M`, `eng_news_2023_1M` (D. Goldhahn, T. Eckart and
  U. Quasthoff, *Building Large Monolingual Dictionaries at the Leipzig Corpora
  Collection*, LREC 2012).
- English offensive-word filter: [LDNOOBW](https://github.com/LDNOOBW/List-of-Dirty-Naughty-Obscene-and-Otherwise-Bad-Words/tree/5faf2ba42d7b1c0977169ec3611df25a3c08eb13),
  CC BY 4.0. Russian obscene roots are filtered by a pattern in the generator.

Transformations: sentences were deduplicated and tokenised into lowercase word
forms (Russian hyphenated words and English contractions kept) and boundaries
(sentence start, comma, colon, dash). Counts were normalised per corpus and mixed
with weights Tatoeba 1, web 1, news 0.5. Capitalised words inside sentences
(names), obscene words, repeated words and stray single letters are never
suggested. Kept: the most frequent 60,000 Russian and 30,000 English one-word
contexts, and up to 120,000 Russian and 80,000 English two-word contexts whose
merged result differs from the one-word row.

To regenerate, run `python3 scripts/prepare-next-words.py <directory> --download`.
The helper verifies the pinned SHA-256 values before reading any file.

## Offline Typing & Autocorrect Models (`app/src/main/assets/typing/`)

The binary typing models (`ru.hextm`, `en.hextm`, `ru.validb`, `en.validb`,
`ru.hxtr`, `en.hxtr`), sentence-internal capitalization tables (`ru.capitals`,
`en.capitals`), unambiguous Russian `ё` restoration table (`ru.yo`), and
suppression list (`never-suggest.tsv`) are licensed under
[CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). They contain
only aggregated word-level statistics, valid-word tables, and orthographic
mappings, with no source sentences or typed user text.

Sources (all URLs and SHA-256 digests pinned in `scripts/prepare-typing-models.py`):

- [Tatoeba](https://tatoeba.org/) per-language sentence exports `rus_sentences.tsv`
  and `eng_sentences.tsv`, [CC BY 2.0 FR](https://creativecommons.org/licenses/by/2.0/fr/)
  (some sentences CC0). 2,000 clean sentences per language are deterministically
  carved out into `tests/typing-gate/{ru,en}-heldout.tsv.gz` and excluded from
  all training counts before n-gram extraction.
- [Leipzig Corpora Collection](https://wortschatz.uni-leipzig.de/en/download/),
  Universität Leipzig, CC BY 4.0: `rus-ru_web-public_2019_1M`, `rus_news_2023_1M`,
  `rus_wikipedia_2021_1M`, `eng-com_web-public_2018_1M`, `eng_news_2023_1M`, and
  `eng_wikipedia_2016_1M` (D. Goldhahn, T. Eckart and U. Quasthoff, *Building Large
  Monolingual Dictionaries at the Leipzig Corpora Collection*, LREC 2012).
- [e2yo/eyo-kernel](https://github.com/e2yo/eyo-kernel/tree/95577dfb33127956d1f5bd70d898e2af0df8cd97)
  (`dictionary/safe.txt` and `dictionary/not_safe.txt`), MIT License. Used to build
  the strictly unambiguous `ru.yo` restoration table while excluding `е/ё` homographs
  and uppercase-only proper names.
- [danakt/russian-words](https://github.com/danakt/russian-words/tree/d68c007fe9260d2d40ce413f13f77335c5af1e62)
  (`russian.txt`), MIT License. Combined with `ru-aosp.txt`, `ru.txt`, and attested
  corpus wordforms to build `ru.validb` with complete Russian morphological coverage.
- English offensive-word filter: [LDNOOBW](https://github.com/LDNOOBW/List-of-Dirty-Naughty-Obscene-and-Otherwise-Bad-Words/tree/5faf2ba42d7b1c0977169ec3611df25a3c08eb13),
  CC BY 4.0; Russian offensive-word filter pattern in `scripts/prepare-typing-models.py`.
- Binary container format design (`HXTM` / `HXVB`): adapted from
  [Hex](https://github.com/anomalyco/hex), MIT License (see `notices/Hex-MIT-LICENSE.txt`).

Transformations: corpora are deduplicated and filtered against held-out sentences,
normalised with per-corpus weights (Tatoeba 1.0, Web 1.0, News 0.45, Wikipedia 0.45),
quantised to `-round(log(p) * 8)` costs, and entropy-pruned (`gain = c * log(p / (0.4 * backoff)) > 0`)
into `HXTM` v3 (unigrams + bigrams, with Russian `base('й') == code('й')` and
`base('ё') == code('е')`) and `HXTR` v1 (trigrams linked to `HXTM` by SHA-256 prefix).
Valid wordsets are front-coded and raw-deflate compressed into `HXVB` v1 pages.

To regenerate and round-trip verify all assets, run:
`python3 scripts/prepare-typing-models.py <directory> --download`
