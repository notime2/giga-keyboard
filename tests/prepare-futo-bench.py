#!/usr/bin/env python3
"""Convert FUTO JSONL or dataset-viewer pages and QWERTY geometry to word/point TSV."""
import argparse
import json
import re
from collections import defaultdict


def rows(name):
    with open(name, encoding="utf-8") as source:
        if name.endswith(".jsonl"):
            yield from map(json.loads, source)
        else:
            for entry in json.load(source)["rows"]:
                yield entry["row"]


parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("layout")
parser.add_argument("recordings", nargs="+")
mode = parser.add_mutually_exclusive_group()
mode.add_argument("--context", action="store_true", help="Include only preceding words of the public prompt")
mode.add_argument("--sessions", action="store_true", help="Replay prompt context and adaptation in recording order")
args = parser.parse_args()
sessions = defaultdict(list)
with open(args.layout, encoding="utf-8") as source:
    for key in json.load(source)["keys"]:
        print("K", key["letter"], key["cx"], key["cy"], sep="\t")
for path in args.recordings:
    for row in rows(path):
        word = row["word"].strip(".,!?;:").lower()
        if (row["orientation"] != "portrait-primary" or row.get("potentially_invalid_sentence", False)
                or not re.fullmatch(r"[a-z]{2,20}", word)):
            continue
        trace = []
        for point in row["data"]:
            if "x" in point and "y" in point:
                trace.extend((f"{point['x']:.5f}", f"{point['y']:.5f}"))
        if len(trace) >= 6:
            aspect = row["canvas_height"] / row["canvas_width"]
            if args.context or args.sessions:
                tokens = row["sentence"].split()
                i = row["word_idx"]
                if not 0 <= i < len(tokens) or tokens[i].strip(".,!?;:").lower() != word:
                    raise ValueError("Unaligned FUTO prompt")
                left = " ".join(tokens[:i]) + (" " if i else "")
                entry = "\t".join(["C", word, str(aspect), left[-64:], *trace])
                if args.sessions:
                    sessions[(path, row["session"])].append((row["timestamp"], entry))
                else:
                    print(entry)
            else:
                print("W", word, aspect, *trace, sep="\t")

# Only anonymous boundaries go to the replay file. Timestamps and original
# session identifiers are needed for ordering, never for model input.
for records in sessions.values():
    print("S")
    for _, entry in sorted(records, key=lambda pair: pair[0]):
        print(entry)
