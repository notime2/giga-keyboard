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

`next-words.tsv` is a ranked continuation table licensed under
[CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/).

- Russian primary table: [UD Russian Taiga](https://universaldependencies.org/treebanks/ru_taiga/index.html),
  Universal Dependencies 2.19, Olga Lyashevskaya, Olga Rudina, Natalia Vlasova
  and Anna Zhuravleva, [pinned source](https://github.com/UniversalDependencies/UD_Russian-Taiga/tree/25ec1a29bedcb51b8ca48f31b26f2cd8818739db).
  Counted consecutive lowercase word forms separated by whitespace within a
  sentence, excluding multiword tokens, proper nouns, uncategorized tokens,
  repeated words and common profanity. Kept the 1,800 most frequent contexts
  with at least one pair occurring three or more times and up to three
  followers. `привет как` is a deliberate exception. These rows are unchanged.
- Russian reserve: Helium314's [experimental Russian AOSP dictionary](https://codeberg.org/Helium314/aosp-dictionaries/raw/branch/main/dictionaries/main_ru__experimental.dict),
  [source notice](https://codeberg.org/Helium314/aosp-dictionaries/src/branch/main/wordlists/main_ru__experimental.source).
  Based on the [Leipzig Corpora Collection](https://wortschatz.uni-leipzig.de/en/download/),
  Universität Leipzig, CC BY 4.0 (D. Goldhahn, T. Eckart and U. Quasthoff,
  *Building Large Monolingual Dictionaries at the Leipzig Corpora Collection*,
  LREC 2012). Adds rows only where the primary table has none and only suggests
  words already used as followers by the primary table. Limit: 128 KiB.
- English: vvilla-01's [Enhanced English (US) HeliBoard dictionary](https://github.com/vvilla-01/heliboard-enhanced-dictionaries/tree/1fc8f69097336491d9429fa827ef3743d792f80a),
  CC BY-SA 4.0; [upstream license and attribution](https://github.com/vvilla-01/heliboard-enhanced-dictionaries/blob/1fc8f69097336491d9429fa827ef3743d792f80a/LICENSE.md).
  Derived frequencies are from Robyn Speer's wordfreq (data CC BY-SA 4.0);
  vocabulary is from AOSP LatinIME (Apache-2.0), SCOWL by Kevin Atkinson, and
  Leipzig Corpora Collection. Bigrams are from Leipzig Corpora Collection,
  Peter Norvig's Google Web Trillion Word Corpus counts, and curated phrases.
  Offensive-word flags include data from LDNOOBW (CC BY 4.0). Limit: 192 KiB.

The generated sections use the published bigram scores, lowercase alphabetic
forms (retaining uppercase English `I`), and up to three continuations per
context. Entries flagged as non-words or potentially offensive are excluded.
Contexts are kept in unigram frequency order within each size budget, with
alphabetic ties. The table contains no source sentences or typed user text.

To regenerate, download the above dictionaries as `ru-heliboard.dict` and
`en-heliboard.dict`, then run `python3 scripts/prepare-next-words.py <directory>`.
The helper verifies the pinned SHA-256 values before reading either file.
