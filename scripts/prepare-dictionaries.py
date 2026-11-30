#!/usr/bin/env python3
"""Reduce pinned AOSP LatinIME word lists to an offline swipe lexicon."""
from pathlib import Path
import gzip
import math
import re
import sys

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / 'app/src/main/assets/dictionaries'
for lang, original, pattern in [('ru', 'ru', r'[а-яё]{2,24}'), ('en', 'en_US', r'[a-z]{2,24}')]:
    words = {}
    with gzip.open(Path(sys.argv[1]) / (original + '.combined.gz'), 'rt', encoding='utf-8') as f:
        for row in f:
            row = row.lstrip()
            if not row.startswith('word=') or 'not_a_word=true' in row or 'possibly_offensive=true' in row:
                continue
            fields = dict(part.split('=', 1) for part in row.strip().split(',') if '=' in part)
            word = fields.get('word','').lower()
            if not re.fullmatch(pattern, word):
                continue
            try:
                freq = int(fields.get('f','0'))
            except ValueError:
                continue
            if 0 < freq <= 255:
                words[word] = max(freq, words.get(word, 0))
    assert len(words) >= 50000, (lang,len(words))
    top = sorted(words.items(), key=lambda w: (-w[1], w[0]))[:35000]
    (OUT / (lang + '-aosp.txt')).write_text(''.join(f'{word} {round(math.exp(freq/16))}\n' for word,freq in top), encoding='utf-8')
