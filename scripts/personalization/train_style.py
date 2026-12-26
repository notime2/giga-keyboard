"""Train the small shared reader of causal profile features, never the owner's fast weights."""
import argparse
from functools import partial
import json
from pathlib import Path

import mlx.core as mx
import mlx.nn as nn
import mlx.optimizers as optim
import numpy as np


WIDTH = 24
BOUND = 5.25
BATCH = 768
SEED = 5056
EPOCHS = 9
# Column 23 was a suffix-only experiment. A suffix alone is not reliable evidence.
FEATURES = [i for i in range(32) if i != 23]


def read(root, name):
    labels = np.load(root / f"{name}.labels.npy", allow_pickle=False)
    data = np.load(root / f"{name}.style.npy", mmap_mode="r", allow_pickle=False)
    if labels.shape[1:] != (8,) or data.shape[1:] != (24, 35) or len(data) < len(labels):
        raise ValueError(f"Unexpected dimensions in {name}")
    if not ((labels[:, 6] >= 0) & (labels[:, 6] < labels[:, 7]) & (labels[:, 6] < 24)).all():
        raise ValueError(f"Invalid target slot in {name}")
    return labels, data[:len(labels)]


def training_rows(root):
    # The remaining Tatoeba authors and the separate validation and test
    # profiles are not used in an update. Balance the smaller contributor set.
    h, x = read(root, "train")
    authors, examples = read(root, "tatdev")
    use = authors[:, 0] < 24
    control, mixed = read(root, "mixed")
    labels = np.concatenate([h, authors[use], authors[use], authors[use], control])
    inputs = np.concatenate([x, examples[use], examples[use], examples[use], mixed])
    return labels[:, 6], inputs


class Personal(nn.Module):
    def __init__(self):
        super().__init__()
        self.dense = nn.Linear(32, WIDTH)
        self.hidden = nn.Linear(WIDTH, WIDTH)
        self.head = nn.Linear(WIDTH, 1, bias=False)

    def score(self, features):
        first = nn.silu(self.dense(features))
        second = nn.silu(self.hidden(first))
        return self.head(second).squeeze(-1)

    def __call__(self, x):
        x = x * feature_mask
        gain = self.score(x) - self.score(x * empty_profile)
        return BOUND * mx.tanh(gain / BOUND)


feature_mask = mx.array([float(i in FEATURES) for i in range(32)])
empty_profile = mx.array([0. if 11 <= i <= 26 or i == 31 else 1. for i in range(32)])


def loss(net, batch, target):
    # The first columns are outcome, original slot and general cost. Only
    # the 32 columns after them enter the personalized logit correction.
    scores = net(batch[:, :, 3:]) - batch[:, :, 2]
    return nn.losses.cross_entropy(scores, target, reduction="mean")


def train(root: Path, destination: Path):
    labels, x = training_rows(root)
    if len(labels) < BATCH:
        raise ValueError("Not enough rows for one batch")
    print("Ranking examples", len(labels), flush=True)
    mx.random.seed(SEED)
    rng = np.random.default_rng(SEED)
    net = Personal()
    optimizer = optim.AdamW(learning_rate=.008, weight_decay=.012)
    grad = nn.value_and_grad(net, loss)
    state = [net.state, optimizer.state]

    @partial(mx.compile, inputs=state, outputs=state)
    def step(batch, target):
        value, gradients = grad(net, batch, target)
        optimizer.update(net, gradients)
        return value

    mx.eval(net.parameters())
    for epoch in range(1, EPOCHS + 1):
        if epoch == 7:
            optimizer.learning_rate = .003
        total = 0.
        order = rng.permutation(len(labels))
        for start in range(0, len(labels) - BATCH + 1, BATCH):
            idx = order[start:start + BATCH]
            batch = mx.array(np.array(x[idx], dtype=np.float32))
            result = step(batch, mx.array(labels[idx]))
            mx.eval(state, result)
            total += result.item()
        print(f"Epoch {epoch}, mean loss {total / (len(labels) // BATCH):.5f}", flush=True)

    destination.mkdir(parents=True, exist_ok=True)
    net.save_weights(str(destination / "style.safetensors"))
    config = {"width": WIDTH, "deep": True, "mask": FEATURES, "cap": BOUND,
              "epoch": EPOCHS, "seed": SEED, "rows": len(labels)}
    (destination / "style.json").write_text(json.dumps(config, indent=2) + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("features", type=Path)
    parser.add_argument("out", type=Path)
    args = parser.parse_args()
    train(args.features, args.out)
