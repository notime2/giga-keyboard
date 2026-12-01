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
