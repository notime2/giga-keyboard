#!/usr/bin/env python3
"""Convert LatinIME format=2 XML dictionaries (zip or directory) to GigaKeyboard import or asset format."""
import html
import io
import math
import re
import sys
import zipfile
from pathlib import Path

HEADER = "GigaKeyboard dictionary 1"
END = "end"
MANUAL_WEIGHT = 15000
MAX_WEIGHT = 100_000_000
CAP = 500_000

WORD_RE = re.compile(r'<w\s+word="([^"]+)"\s+f="(\d+)"')
LANG_SPECS = [
    ("ru", "main_ru.xml", re.compile(r"^[а-яё]{2,40}$")),
    ("en", "main_en.xml", re.compile(r"^[a-z]{2,40}$")),
]


def detect_encoding(sample: bytes) -> str:
    try:
        sample.decode("utf-8")
        return "utf-8"
    except UnicodeDecodeError:
        return "cp1251"


def freq_to_weight(freq: int) -> int:
    if freq <= 0:
        return 1
    weight = max(2, round(math.exp(min(freq, 255) / 16.0)))
    return min(weight, MAX_WEIGHT)


def parse_xml_bytes(raw: bytes, pattern: re.Pattern) -> tuple[dict[str, int], int]:
    enc = detect_encoding(raw[:8192])
    try:
        text_stream = io.TextIOWrapper(io.BytesIO(raw), encoding=enc, errors="strict")
        words: dict[str, int] = {}
        for line in text_stream:
            m = WORD_RE.search(line)
            if not m:
                continue
            word = html.unescape(m.group(1)).lower()
            if not pattern.match(word):
                continue
            freq = int(m.group(2))
            prev = words.get(word, -1)
            if freq > prev:
                words[word] = freq
    except UnicodeDecodeError:
        text_stream = io.TextIOWrapper(io.BytesIO(raw), encoding="cp1251", errors="replace")
        words = {}
        for line in text_stream:
            m = WORD_RE.search(line)
            if not m:
                continue
            word = html.unescape(m.group(1)).lower()
            if not pattern.match(word):
                continue
            freq = int(m.group(2))
            prev = words.get(word, -1)
            if freq > prev:
                words[word] = freq
    zero_count = sum(1 for v in words.values() if v <= 0)
    return words, zero_count


def read_member(source: Path, filename: str) -> bytes | None:
    if source.is_file() and zipfile.is_zipfile(source):
        with zipfile.ZipFile(source) as zf:
            for name in zf.namelist():
                if Path(name).name == filename:
                    return zf.read(name)
        return None
    candidate = source / filename
    return candidate.read_bytes() if candidate.is_file() else None


def read_existing_asset(path: Path, pattern: re.Pattern) -> dict[str, int]:
    weights: dict[str, int] = {}
    if not path.is_file():
        return weights
    with path.open("r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            split = line.rfind(" ")
            if split < 2:
                continue
            word = line[:split].lower()
            if not pattern.match(word):
                continue
            try:
                w = int(line[split + 1:])
            except ValueError:
                continue
            if w > weights.get(word, 0):
                weights[word] = min(w, MAX_WEIGHT)
    return weights


def merge_into_assets(source: Path, assets_dir: Path) -> int:
    assets_dir.mkdir(parents=True, exist_ok=True)
    for lang, filename, pattern in LANG_SPECS:
        raw = read_member(source, filename)
        if raw is None:
            continue
        out_path = assets_dir / f"{lang}-aosp.txt"
        merged = read_existing_asset(out_path, pattern)
        xml_words, zero_count = parse_xml_bytes(raw, pattern)
        for word, freq in xml_words.items():
            weight = freq_to_weight(freq)
            if weight > merged.get(word, 0):
                merged[word] = weight
        if len(merged) > CAP:
            raise SystemExit(f"{lang}: {len(merged)} words exceeds CAP={CAP}")
        ordered = sorted(merged.items(), key=lambda item: (-item[1], item[0]))
        with out_path.open("w", encoding="utf-8", newline="\n") as out:
            for word, weight in ordered:
                out.write(f"{word} {weight}\n")
        print(f"{out_path}: {len(ordered)} words (xml f=0 at weight 1: {zero_count})")
    return 0


def export_import_file(source: Path, output: Path) -> int:
    output.parent.mkdir(parents=True, exist_ok=True)
    total = 0
    with output.open("w", encoding="utf-8", newline="\n") as out:
        out.write(HEADER + "\n")
        for lang, filename, pattern in LANG_SPECS:
            raw = read_member(source, filename)
            if raw is None:
                continue
            words, zero_count = parse_xml_bytes(raw, pattern)
            if len(words) > CAP:
                raise SystemExit(f"{lang}: {len(words)} words exceeds CAP={CAP}")
            ordered = sorted(words.items(), key=lambda item: (-item[1], item[0]))
            for word, freq in ordered:
                weight = freq_to_weight(freq)
                if weight == MANUAL_WEIGHT:
                    out.write(f"{lang}\t{word}\n")
                else:
                    out.write(f"{lang}\t{word}\t{weight}\n")
            total += len(ordered)
            print(f"{lang}: {len(ordered)} words (f=0 at weight 1: {zero_count})")
        out.write(END + "\n")
    print(f"total: {total} words -> {output}")
    return 0


def main() -> int:
    if len(sys.argv) == 4 and sys.argv[1] == "--merge-into-assets":
        return merge_into_assets(Path(sys.argv[2]), Path(sys.argv[3]))
    if len(sys.argv) == 3:
        return export_import_file(Path(sys.argv[1]), Path(sys.argv[2]))
    print(
        f"Usage:\n  {sys.argv[0]} <zip-or-dir> <output.txt>\n"
        f"  {sys.argv[0]} --merge-into-assets <zip-or-dir> <assets-dictionaries-dir>",
        file=sys.stderr,
    )
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
