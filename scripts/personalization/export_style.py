"""Pack a trained residual ranker with the Russian lexicon fingerprint."""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import zlib

import mlx.core as mx
import numpy as np


def export(checkpoint: Path, context: Path, dest: Path):
    cfg = json.loads(checkpoint.with_suffix(".json").read_text())
    width = cfg["width"]
    assert cfg["deep"] and 4 <= width <= 64
    net = {k: np.array(v) for k, v in mx.load(str(checkpoint)).items()}
    assert net["dense.weight"].shape == (width, 32)
    assert net["hidden.weight"].shape == (width, width)
    assert net["head.weight"].shape == (1, width)
    for i in range(32):
        if i not in cfg["mask"]:
            net["dense.weight"][:, i] = 0

    model = context.read_bytes()
    assert model[:6] == b"GCX2ru" and zlib.crc32(model[14:]) == struct.unpack_from(">I", model, 10)[0]
    payload = bytearray(model[14:30])
    payload.extend(struct.pack(">If", width, cfg["cap"]))
    for layer in ("dense", "hidden"):
        table = np.column_stack((net[layer + ".bias"], net[layer + ".weight"]))
        payload.extend(table.astype(">f4").tobytes())
    payload.extend(net["head.weight"].astype(">f4").tobytes())
    blob = struct.pack(">4sII", b"GST1", len(payload), zlib.crc32(payload)) + payload
    dest.write_bytes(blob)
    print(len(blob), hashlib.sha256(blob).hexdigest(), dest.name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkpoint", type=Path)
    parser.add_argument("context", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    export(args.checkpoint, args.context, args.output)
