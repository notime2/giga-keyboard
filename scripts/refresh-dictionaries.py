#!/usr/bin/env python3
"""Semi-annual reproducible dictionary refresh orchestrator & diff reporter (Variant C).

Runs the complete offline dictionary pipeline from pinned sources:
  1. Snapshots current shipped assets (sizes, vocabularies, counts)
  2. Builds {ru,en}-modern.txt + verified modern pools (scripts/prepare-modern-lexicon.py)
  3. Builds typing models & dual held-out sets (scripts/prepare-typing-models.py)
  4. Builds next-words.bin (scripts/prepare-next-words.py)
  5. Regenerates Java parity cases (tests/next-word-bench.py cases)
  6. Emits a Markdown diff & diachronic burst review report (--report)

Usage:
    python3 scripts/refresh-dictionaries.py /Users/maksimnikolaev/.cache/gigakb-nw
    python3 scripts/refresh-dictionaries.py /Users/maksimnikolaev/.cache/gigakb-nw --report out/dict-refresh-report.md
    python3 scripts/refresh-dictionaries.py /Users/maksimnikolaev/.cache/gigakb-nw --skip-build --report out/dict-refresh-report.md
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import re
import struct
import subprocess
import sys
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
DICT_DIR = ROOT / "app/src/main/assets/dictionaries"
TYP_DIR = ROOT / "app/src/main/assets/typing"

HPLT3_ID_SPECS = {
    "ru": [
        ("https://data.hplt-project.org/three/sorted/rus_Cyrl/8_10.jsonl.zst", 300_000_000),
        ("https://data.hplt-project.org/three/sorted/rus_Cyrl/8_12.jsonl.zst", 200_000_000),
    ],
    "en": [
        ("https://data.hplt-project.org/three/sorted/eng_Latn/7_1.jsonl.zst", 300_000_000),
        ("https://data.hplt-project.org/three/sorted/eng_Latn/8_6.jsonl.zst", 150_000_000),
    ],
}
SENT_SPLIT = re.compile(r"(?<=[.!?…])\s+|\n+")


def read_hextm_vocab_bytes(data: bytes) -> set[str]:
    if not data:
        return set()
    _, _, wc, pc, blob_bytes, alpha, _ = struct.unpack_from("<4sIIIII4s", data, 0)
    pos = 28
    c2ch = {}
    for _ in range(alpha):
        cp, code, _, _ = struct.unpack_from("<IBBH", data, pos)
        pos += 8
        c2ch[code] = chr(cp)
    starts = struct.unpack_from(f"<{wc + 1}I", data, pos)
    pos += 4 * (wc + 1) + wc
    pos += (-pos) & 3
    pos += 4 * (wc + 1) + 4 * pc + pc
    blob = data[pos : pos + blob_bytes]
    return {"".join(c2ch[b] for b in blob[starts[i] : starts[i + 1]]) for i in range(wc)}


def read_hextm_vocab(path: Path) -> set[str]:
    return read_hextm_vocab_bytes(path.read_bytes()) if path.exists() else set()


def read_validb_vocab_bytes(data: bytes) -> set[str]:
    if not data:
        return set()
    _, _, _, pc, _, ri = struct.unpack_from("<4sIIIII", data, 0)
    offsets = struct.unpack_from(f"<{pc + 1}I", data, 24)
    words = set()
    for p in range(pc):
        cur = offsets[p]
        (fk_len,) = struct.unpack_from("<H", data, cur)
        cur += 2 + fk_len + 4
        body = zlib.decompress(data[cur : offsets[p + 1]], -15)
        cnt, rcnt = struct.unpack_from("<HH", body, 0)
        bpos = 4 + 2 * rcnt
        prev = b""
        for idx in range(cnt):
            if idx % ri == 0:
                prev = b""
            plen, slen = body[bpos], body[bpos + 1]
            bpos += 2
            wb = prev[:plen] + body[bpos : bpos + slen]
            bpos += slen
            words.add(wb.decode("utf-8"))
            prev = wb
    return words


def read_validb_vocab(path: Path) -> set[str]:
    return read_validb_vocab_bytes(path.read_bytes()) if path.exists() else set()


def read_wordlist_keys_bytes(data: bytes) -> set[str]:
    if not data:
        return set()
    out = set()
    for line in data.decode("utf-8", errors="replace").splitlines():
        parts = line.strip().split()
        if parts:
            out.add(parts[0].lower())
    return out


def read_wordlist_keys(path: Path) -> set[str]:
    return read_wordlist_keys_bytes(path.read_bytes()) if path.exists() else set()


def read_never_suggest_bytes(data: bytes) -> dict[str, set[str]]:
    res = {"ru": set(), "en": set()}
    if not data:
        return res
    for line in data.decode("utf-8", errors="replace").splitlines():
        parts = line.split("\t")
        if len(parts) >= 3 and parts[0] in res:
            res[parts[0]].add(parts[2])
    return res


def read_never_suggest(path: Path) -> dict[str, set[str]]:
    return read_never_suggest_bytes(path.read_bytes()) if path.exists() else {"ru": set(), "en": set()}


def _read_asset_bytes(rel_path: str, git_ref: str | None) -> bytes:
    if git_ref is None:
        p = ROOT / rel_path
        return p.read_bytes() if p.exists() else b""
    proc = subprocess.run(
        ["git", "show", f"{git_ref}:{rel_path}"],
        cwd=str(ROOT), stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
    )
    return proc.stdout if proc.returncode == 0 else b""


def snapshot_assets(git_ref: str | None = None) -> dict:
    tracked = [
        "app/src/main/assets/dictionaries/ru-modern.txt",
        "app/src/main/assets/dictionaries/en-modern.txt",
        "app/src/main/assets/dictionaries/next-words.bin",
        "app/src/main/assets/typing/ru.hextm",
        "app/src/main/assets/typing/en.hextm",
        "app/src/main/assets/typing/ru.hxtr",
        "app/src/main/assets/typing/en.hxtr",
        "app/src/main/assets/typing/ru.validb",
        "app/src/main/assets/typing/en.validb",
        "app/src/main/assets/typing/ru.capitals",
        "app/src/main/assets/typing/en.capitals",
        "app/src/main/assets/typing/ru.yo",
        "app/src/main/assets/typing/never-suggest.tsv",
    ]
    blobs = {Path(rp).name: _read_asset_bytes(rp, git_ref) for rp in tracked}
    sizes = {name: len(data) for name, data in blobs.items()}
    return {
        "sizes": sizes,
        "hextm": {lang: read_hextm_vocab_bytes(blobs[f"{lang}.hextm"]) for lang in ("ru", "en")},
        "validb": {lang: read_validb_vocab_bytes(blobs[f"{lang}.validb"]) for lang in ("ru", "en")},
        "modern": {lang: read_wordlist_keys_bytes(blobs[f"{lang}-modern.txt"]) for lang in ("ru", "en")},
        "capitals": {lang: read_wordlist_keys_bytes(blobs[f"{lang}.capitals"]) for lang in ("ru", "en")},
        "yo": read_wordlist_keys_bytes(blobs["ru.yo"]),
        "never": read_never_suggest_bytes(blobs["never-suggest.tsv"]),
    }


def fetch_hplt3_id_slices(source_dir: Path) -> None:
    """Reproducibly stream pinned HPLT 3.0 byte ranges to extract 2023-2024 ID/SP conversational slices."""
    modern_dir = source_dir / "modern"
    modern_dir.mkdir(parents=True, exist_ok=True)
    for lang, shards in HPLT3_ID_SPECS.items():
        out_path = modern_dir / f"hplt3-id-{lang}.txt.gz"
        if out_path.exists() and out_path.stat().st_size > 100_000:
            continue
        sents = []
        seen = set()
        for url, nbytes in shards:
            print(f"Streaming {nbytes // 1_000_000}MB from {url} ...", file=sys.stderr, flush=True)
            cproc = subprocess.Popen(
                ["curl", "-fsSL", "-A", "GigaKeyboardBuilder/1.0", "-r", f"0-{nbytes - 1}", url],
                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
            )
            zproc = subprocess.Popen(
                ["zstd", "-dc"], stdin=cproc.stdout, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
            )
            cproc.stdout.close()
            for raw_line in zproc.stdout:
                if not raw_line.endswith(b"\n"):
                    break
                try:
                    obj = json.loads(raw_line)
                except Exception:
                    continue
                if (obj.get("ts") or "") < "2023":
                    continue
                wr = obj.get("web-register") or {}
                if not (
                    wr.get("ID", 0.0) >= 0.40
                    or wr.get("SP", 0.0) >= 0.55
                    or (wr.get("OP", 0.0) >= 0.50 and wr.get("ID", 0.0) >= 0.20)
                ):
                    continue
                scores = obj.get("doc_scores") or []
                if scores and scores[0] < 6.5:
                    continue
                for s in SENT_SPLIT.split(obj.get("text") or ""):
                    s = " ".join(s.split()).strip()
                    if not (15 <= len(s) <= 320):
                        continue
                    if "http://" in s or "https://" in s or "www." in s:
                        continue
                    k = s.lower()[:80]
                    if k in seen:
                        continue
                    seen.add(k)
                    sents.append(s)
            zproc.wait()
            cproc.wait()
        part = out_path.with_suffix(".gz.part")
        with gzip.GzipFile(filename="", mode="wb", fileobj=open(part, "wb"), mtime=0) as gz:
            gz.write(("\n".join(sents) + "\n").encode("utf-8"))
        part.replace(out_path)
        h = hashlib.sha256(out_path.read_bytes()).hexdigest()
        print(f"Extracted {out_path.name}: {len(sents):,} sents, sha256={h}", file=sys.stderr, flush=True)


def run_step(cmd: list[str]) -> None:
    print(f"\n>>> {' '.join(cmd)}", file=sys.stderr, flush=True)
    subprocess.run(cmd, cwd=str(ROOT), check=True)


def write_diff_report(before: dict, after: dict, source_dir: Path, report_path: Path) -> None:
    lines = ["# Dictionary Refresh Diff Report (Variant C)\n"]
    lines.append("## 1. Asset Size Deltas\n")
    lines.append("| Asset | Before | After | Delta |")
    lines.append("|---|---:|---:|---:|")
    tot_b, tot_a = 0, 0
    for name in before["sizes"]:
        sb, sa = before["sizes"][name], after["sizes"][name]
        tot_b += sb
        tot_a += sa
        lines.append(f"| `{name}` | {sb:,} B | {sa:,} B | {sa - sb:+,} B |")
    lines.append(f"| **TOTAL tracked** | **{tot_b:,} B** | **{tot_a:,} B** | **{tot_a - tot_b:+,} B** |\n")

    lines.append("## 2. Vocabulary Deltas\n")
    for lang in ("ru", "en"):
        L = lang.upper()
        lines.append(f"### {L}")
        for key, label in [
            ("modern", f"{lang}-modern.txt (swipe)"),
            ("hextm", f"{lang}.hextm"),
            ("validb", f"{lang}.validb"),
            ("capitals", f"{lang}.capitals"),
            ("never", f"never-suggest ({lang})"),
        ]:
            bset = before[key][lang]
            aset = after[key][lang]
            added = sorted(aset - bset)
            removed = sorted(bset - aset)
            lines.append(f"- **{label}**: {len(bset):,} -> {len(aset):,} (+{len(added):,} / -{len(removed):,})")
            if added:
                lines.append(f"  - Sample added: `{', '.join(added[:25])}`")
            if removed:
                lines.append(f"  - Sample removed: `{', '.join(removed[:25])}`")
        lines.append("")

    yo_add = sorted(after["yo"] - before["yo"])
    yo_rem = sorted(before["yo"] - after["yo"])
    lines.append(f"### RU `ru.yo`: {len(before['yo']):,} -> {len(after['yo']):,} (+{len(yo_add):,} / -{len(yo_rem):,})")
    if yo_add:
        lines.append(f"- Added: `{', '.join(yo_add[:30])}`\n")

    lines.append("## 3. Top Diachronic Burst Candidates (for next semi-annual review)\n")
    for lang in ("ru", "en"):
        bp = source_dir / "modern-build" / f"burst-report-{lang}.tsv"
        if not bp.exists():
            continue
        lines.append(f"### {lang.upper()} Top 25 rising words")
        lines.append("| Word | Burst Ratio | DF (2024-25) | PM Now | PM Pre-2020 | Lexicon | Swipe |")
        lines.append("|---|---:|---:|---:|---:|---|---|")
        for row in bp.read_text(encoding="utf-8").splitlines()[1:26]:
            cols = row.split("\t")
            if len(cols) == 7:
                lines.append(f"| `{cols[0]}` | {cols[1]}x | {cols[2]} | {cols[3]} | {cols[4]} | {cols[5]} | {cols[6]} |")
        lines.append("")

    report_path.parent.mkdir(parents=True, exist_ok=True)
    report_path.write_text("\n".join(lines), encoding="utf-8")
    print(f"\nWrote diff report -> {report_path}", file=sys.stderr, flush=True)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("source_dir", type=Path, help="directory with cached corpora")
    parser.add_argument("--fetch-hplt3-id", action="store_true", help="stream pinned HPLT 3.0 ID slices if missing")
    parser.add_argument("--report", type=Path, help="optional path to write Markdown diff & burst report")
    parser.add_argument("--base-git", type=str, default=None, help="optional git ref for 'before' snapshot (e.g. HEAD)")
    parser.add_argument("--skip-build", action="store_true", help="only print current snapshot")
    args = parser.parse_args()

    before = snapshot_assets(args.base_git)
    if args.fetch_hplt3_id:
        fetch_hplt3_id_slices(args.source_dir)
    if not args.skip_build:
        run_step([sys.executable, "scripts/prepare-modern-lexicon.py", str(args.source_dir)])
        run_step([sys.executable, "scripts/prepare-typing-models.py", str(args.source_dir)])
        run_step([sys.executable, "scripts/prepare-next-words.py", str(args.source_dir)])
        run_step([sys.executable, "tests/next-word-bench.py", "cases", str(args.source_dir)])
    after = snapshot_assets()
    if args.report:
        write_diff_report(before, after, args.source_dir, args.report)


if __name__ == "__main__":
    main()
