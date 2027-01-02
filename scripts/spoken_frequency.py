"""Pinned OpenSubtitles 2018 unigram counts for both dictionary builders."""

import hashlib
from pathlib import Path

# Same OpenSubtitles release as the two 50k assets. Its tail includes
# attested forms that LatinIME exported with a zero frequency.
DIGESTS = {
    "ru": "32dfd94138aea2667ec455dcc8512029e39bd4b8ea70b09410d569b69d511a30",
    "en": "7fea67ab954e2c01df6c608c9826e594cf36f8823b3243554f88245fb75dc506",
}


ROOT = "https://raw.githubusercontent.com/hermitdave/FrequencyWords/525f9b560de45753a5ea01069454e72e9aa541c6/content/2018"
SOURCES = {f"{lang}_full.txt": (f"{ROOT}/{lang}/{lang}_full.txt", digest) for lang, digest in DIGESTS.items()}


def load(directory: Path, lang: str):
    source = directory / f"{lang}_full.txt"
    if not source.exists() or hashlib.sha256(source.read_bytes()).hexdigest() != DIGESTS[lang]:
        raise ValueError(f"Missing or unexpected FrequencyWords 2018 input: {source}")
    counts = {}
    total = 0
    with source.open(encoding="utf-8") as lines:
        for line in lines:
            fields = line.strip().rsplit(" ", 1)
            if len(fields) == 2 and fields[1].isdigit():
                word, count = fields[0].lower(), int(fields[1])
                counts[word] = max(counts.get(word, 0), count)
                total += count
    return counts, total
