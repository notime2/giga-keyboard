#!/usr/bin/env python3
"""Train the offline Russian swipe encoder and the conditional spelling decoder with MLX."""

import argparse
import json
import math
import time
from pathlib import Path

import mlx.core as mx
import mlx.optimizers as optim
import numpy as np
from kernels import ctc, inputs
from mlx import nn
from mlx.utils import tree_flatten


def norm(x, w):
    return mx.fast.rms_norm(x, w.astype(x.dtype), eps=1e-5)


def dense(x, w):
    return x @ w.astype(x.dtype).T


def weight(out, dim, factor=1.0):
    return mx.random.normal((out, dim)) * (factor / math.sqrt(dim))


def attention(q, k, v, causal=False):
    a, t, d = q.shape

    def split(x):
        return x.reshape(a, -1, d // 32, 32).transpose(0, 2, 1, 3)

    y = mx.fast.scaled_dot_product_attention(
        split(q), split(k), split(v), scale=32 ** (-0.5), mask="causal" if causal else None
    )
    return y.transpose(0, 2, 1, 3).reshape(a, t, d)


class Block(nn.Module):
    def __init__(self, width, causal):
        super().__init__()
        self.causal = causal
        self.n1 = mx.ones((width,))
        self.kqv = weight(3 * width, width, 0.70)
        self.out = weight(width, width, 0.49)
        if causal:
            self.nc = mx.ones((width,))
            self.ask = weight(width, width, 0.85)
            self.cross = weight(2 * width, width, 0.85)
            self.answer = weight(width, width, 0.60)
        self.n2 = mx.ones((width,))
        self.up = weight(2 * width, width, 1.15)
        self.down = weight(width, 2 * width, 0.5)

    def __call__(self, x, state=None):
        k, q, v = mx.split(dense(norm(x, self.n1), self.kqv), 3, axis=-1)
        x = x + dense(attention(q, k, v, self.causal), self.out)
        if self.causal:
            k, v = mx.split(dense(state, self.cross), 2, axis=-1)
            q = dense(norm(x, self.nc), self.ask)
            x = x + dense(attention(q, k, v), self.answer)
        h = nn.silu(dense(norm(x, self.n2), self.up))
        return x + dense(h, self.down)


class Letters(nn.Module):
    def __init__(self, width, depth, decoder):
        super().__init__()
        self.width = width
        # The input stem sees neighboring points. Reduction to 24 samples occurs
        # after the local transform so sharp directional changes remain visible.
        self.stem = weight(64, 3 * (56), 1.6).reshape(64, 3, -1)
        self.stemn = mx.ones((64,))
        self.fold = weight(width, 128)
        self.pos = mx.random.normal((24, width)) * 0.25
        self.blocks = [Block(width, False) for _ in range(depth)]
        self.last = mx.ones((width,))
        self.frame = weight(2 * 33, width)
        self.frame_bias = mx.array([2.0] + [0.0] * 32)
        self.embed = mx.random.normal((33, width)) * 0.4
        self.position = mx.random.normal((16, width)) * 0.35
        self.readout = [Block(width, True) for _ in range(decoder)]
        self.final = mx.ones((width,))
        self.spell = weight(33, width)

    def encode(self, x):
        f = mx.conv1d(x, self.stem.astype(x.dtype), padding=1)
        x = nn.silu(norm(f, self.stemn)).reshape(len(f), 24, 128)
        x = dense(x, self.fold) + self.pos.astype(x.dtype)
        for block in self.blocks:
            x = block(x)
        return norm(x, self.last)

    def alignment(self, state):
        return dense(state.astype(mx.float32), self.frame).reshape(len(state), 48, 33) + self.frame_bias

    def decode(self, state, previous):
        x = (self.embed[previous] + self.position[None, : previous.shape[1], :]).astype(state.dtype)
        for block in self.readout:
            x = block(x, state)
        return dense(norm(x, self.final).astype(mx.float32), self.spell)


def feat(raw, aug, dtype=mx.float16):
    x = inputs(raw, aug, dtype)
    # Randomly omit time during training. Android also accepts traces without a reliable clock.
    time = raw[:, :144].view(mx.float16).reshape(len(raw), 48, 3)[:, :, 2:3].astype(mx.float32)
    time = time * mx.maximum(0.65, 1.0 + aug[:, 5:6, None])
    total = mx.maximum(0.025, time[:, -1:])
    dt = mx.maximum(time[:, 1:] - time[:, :-1], 0)
    a = mx.concatenate((dt[:, :1], dt), axis=1)
    b = mx.concatenate((dt, dt[:, -1:]), axis=1)
    f = mx.concatenate(
        [
            time / total,
            a * 50,
            b * 50,
            (total - time) * 2,
            mx.broadcast_to(total, time.shape),
            a * 47 / total,
            b * 47 / total,
            mx.ones_like(time),
        ],
        axis=2,
    )
    enabled = (aug[:, 4:5] > 0.45)[:, None, :].astype(mx.float32)
    return mx.concatenate([x, (mx.clip(f, 0.0, 5.0) * enabled).astype(x.dtype)], axis=2)


def objectives(net, raw, aug, scale):
    y = raw[:, 144:].astype(mx.int32)
    state = net.encode(feat(raw, aug))
    lp = net.alignment(state)
    aligned = ctc(lp, y)
    # 0 is both start-of-word and stop. Use the actual preceding letters
    # only in training. In the keyboard every competing word supplies its own prefix.
    z = mx.zeros((y.shape[0], 1), mx.int32)
    inputs = mx.concatenate([z, y[:, 1:]], axis=1)
    tgt = mx.concatenate([y[:, 1:], z], axis=1)
    logits = net.decode(state, inputs)
    mask = mx.arange(16)[None, :] <= y[:, 0:1]
    losses = nn.losses.cross_entropy(logits, tgt, reduction="none")
    loss = mx.sum(mx.where(mask, losses, 0.0)) / mx.sum(mask)
    reg = mx.mean(logits**2) + mx.mean(lp**2)
    return loss + scale * aligned + 0.00001 * reg, mx.stack([loss, aligned])


def train(args):
    t0 = time.monotonic()
    rng = np.random.default_rng(args.seed)
    mx.random.seed(args.seed)
    root = Path(args.data)
    out = Path(args.output)
    out.mkdir(exist_ok=True, parents=True)
    raw = np.memmap(root / "train.xyt", mode="r", dtype=np.uint16).reshape(-1, 160)
    valid = np.memmap(root / "dev.xyt", mode="r", dtype=np.uint16).reshape(-1, 160)
    valid = mx.array(valid[valid[:, 144] >= 2][:4096])
    if len(raw) != 5732779:
        raise ValueError("Unexpected training set size")
    count = len(raw)
    config = {"model": [96, 4, 2], "run": vars(args)}
    net = Letters(*config["model"])
    print(config, "train", count, "accelerator", mx.device_info()["device_name"], flush=True)
    (out / "config.json").write_text(json.dumps(config, indent=2) + "\n")
    params = sum(v.size for _, v in tree_flatten(net.trainable_parameters()))
    opt = optim.AdamW(
        learning_rate=args.lr, betas=[0.9, 0.98], eps=1e-6, weight_decay=0.03, bias_correction=True
    )
    opt.init(net.trainable_parameters())
    state = [net.state, opt.state]
    mx.eval(state)
    fn = nn.value_and_grad(net, objectives)

    def step(raw, aug, lr):
        opt.learning_rate = lr
        (value, detail), grad = fn(net, raw, aug, args.scale)
        grad, normgrad = optim.clip_grad_norm(grad, 1.0)
        opt.update(net, grad)
        return value, detail, normgrad

    step = mx.compile(step, inputs=state, outputs=state)
    batch = args.batch
    N = args.steps or args.epochs * (count // batch)
    print(
        "parameters",
        params,
        "steps",
        N,
        "batch",
        batch,
        "startup",
        round(time.monotonic() - t0, 2),
        flush=True,
    )
    tau = time.monotonic()
    losses = []
    t = tau
    per = count // batch
    for i in range(N):
        if i % per == 0:
            order = rng.permutation(count)
        a = i % per
        inds = order[a * batch : (a + 1) * batch]
        data = mx.array(raw[inds])
        warm = min(1800, max(10, N * 0.067))
        if i < warm:
            lr = args.lr * (0.1 + 0.9 * i / warm)
        else:
            lr = args.lr * (0.05 + 0.95 * (1 + math.cos(math.pi * (i - warm) / (N - warm))) / 2)
        aug = rng.standard_normal((batch, 6)).astype("f")
        aug[:, :4] *= np.array([0.012, 0.037, 0.074, 0.071]) * args.noise
        aug[:, 4] = rng.random(batch)
        aug[:, 5] *= 0.07
        loss, detail, gn = step(data, mx.array(aug), mx.array(lr))
        mx.async_eval(loss, detail, gn, state)
        losses.append(detail)
        if i in (0, 9, 39, 99) or (i + 1) % args.print_every == 0 or i == N - 1:
            val = np.array(mx.mean(mx.stack(losses), axis=0))
            gn = gn.item()
            now = time.monotonic()
            dt = now - t
            rate = batch * len(losses) / dt
            print(
                "step",
                i + 1,
                "loss",
                np.round(val, 5),
                "norm",
                round(gn, 5),
                "lr",
                round(lr, 6),
                "s",
                round(now - tau, 1),
                "examples/s",
                round(rate),
                "gpu MB",
                round(mx.get_peak_memory() / 1e6),
                flush=True,
            )
            losses = []
            t = now
            if not np.isfinite(val).all() or not math.isfinite(gn):
                raise ArithmeticError("nonfinite")
        if (i + 1) % args.check == 0 or (i + 1) % per == 0 or i == N - 1:
            net.eval()

            def evaluate(q):
                dev = []
                for k in range(0, len(valid), 256):
                    dev.append(
                        objectives(
                            net,
                            valid[k : k + 256],
                            mx.full((256, 6), 0.0) + mx.array([0.0, 0.0, 0.0, 0.0, q, 0.0]),
                            args.scale,
                        )[1]
                    )
                return np.round(np.array(mx.mean(mx.stack(dev), axis=0)), 5)

            print(
                "validation",
                i + 1,
                evaluate(-1.0),
                "timed",
                evaluate(1.0),
                "seconds",
                round(time.monotonic() - tau, 1),
                flush=True,
            )
            net.save_weights(str(out / f"model-{i + 1:06}.safetensors"))
            net.train()


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("data", help="Directory created by prepare.py")
    p.add_argument("output", help="Separate directory for training checkpoints")
    p.add_argument("--steps", type=int, default=0, help="Use a small nonzero value only for a smoke run")
    p.add_argument("--epochs", type=int, default=3)
    p.add_argument("--batch", type=int, default=256)
    p.add_argument("--seed", type=int, default=3261)
    p.add_argument("--lr", type=float, default=0.00145)
    p.add_argument("--scale", type=float, default=0.54)
    p.add_argument("--noise", type=float, default=0.72)
    p.add_argument("--print-every", type=int, default=500)
    p.add_argument("--check", type=int, default=3000)
    train(p.parse_args())
