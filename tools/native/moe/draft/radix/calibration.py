"""Train two positive scales, fold them into existing BF16 weights, verify the quantized model separately."""
import argparse
from pathlib import Path

import numpy as np
import torch
from safetensors.torch import save_file
from safetensors import safe_open

from radix_model import (RUNS, BF16, BF16_SHA, POOL_SHA, TEMP, digest, read_json, save_json,
                         require_hash, read_tensors, scores)
from build_cache import cached, report, summarize
from fit_backbone import paired_result, use_selector


def flatten(tasks):
    offsets = [0]
    fields = ("mass", "valid", "unary", "truth", "candidates", "observed", "pair")
    combined = {k: torch.cat([row[k] for name, row in tasks]) for k in fields}
    for name, row in tasks:
        offsets.append(offsets[-1] + len(row["truth"]))
    return combined, list(zip([name for name, row in tasks], offsets[:-1], offsets[1:], strict=True))


@torch.no_grad()
def prepare(cache, group, selector):
    items = []
    for name, d in cached(cache, group):
        logits = scores(d["hidden"], d["unary"], d["previous"], d["candidates"], selector)
        d["pair"] = logits - d["unary"]
        for k in ("hidden", "previous", "base_q"):
            del d[k]
        items.append((name, d))
    return flatten(items)


def objective(logits, d, weight, strength):
    q = logits.softmax(-1)
    mass = d["mass"]
    overlap = torch.minimum(q, mass).sum(-1)
    ce = -(logits.log_softmax(-1) * mass).sum(-1)
    # Reach is evaluated against the observed prefix. Gradients optimize distribution
    # overlap conditional on reaching the slot, without peeking at the next token.
    observed = (q * (d["candidates"] == d["observed"].unsqueeze(-1))).sum(-1)
    survival = (observed / d["truth"]).clamp_max(1.) * d["valid"]
    reach = torch.cat([torch.ones_like(survival[:, :1]), survival[:, :-1].cumprod(-1)], -1)
    w = weight * (.25 + .75 * reach.detach()) * d["valid"]
    return ((strength * ce - overlap) * w).sum() / w.sum().clamp_min(1.)


def real_scores(data, a, g):
    return (data["unary"] + g * data["pair"]) * (a / TEMP)


def fit(data, ce, steps):
    logscale = torch.zeros(2, requires_grad=True)
    opt = torch.optim.Adam([logscale], lr=.04)
    schedule = torch.optim.lr_scheduler.CosineAnnealingLR(opt, steps)
    early = torch.tensor([2., 1.5, 1., .7, .45])
    for i in range(steps):
        opt.zero_grad(set_to_none=True)
        a, g = logscale.exp()
        loss = objective(real_scores(data, a, g), data, early, ce) + .015 * logscale.square().sum()
        loss.backward()
        opt.step()
        schedule.step()
    return logscale.exp().detach().tolist()


@torch.no_grad()
def measure(dev, a, g):
    d, bounds = dev
    q = real_scores(d, a, g).softmax(-1)
    rows = []
    for name, start, end in bounds:
        batch = {k: v[start:end] for k, v in d.items()}
        rows.append(dict(name=name, **report(batch, q[start:end])))
    return dict(rows=rows, **summarize(rows))


def run(args):
    torch.set_num_threads(2)
    require_hash(BF16, BF16_SHA)
    if read_json(args.cache / "manifest.json")["model"] != BF16_SHA:
        raise ValueError("wrong parent")
    selector = read_tensors(device="cpu", selector_only=True)
    # On CPU the mapped parent tensors must never be written.
    selector = {k: v.clone() for k, v in selector.items()}
    reference = measure(prepare(args.cache, "dev", selector), 1., 1.)
    changes = use_selector(selector, args.selector, device="cpu")
    dev = prepare(args.cache, "dev", selector)
    train, bounds = prepare(args.cache, "train", selector)
    if set(x[0] for x in dev[1]) & set(x[0] for x in bounds):
        raise ValueError("mixed splits")
    print("ready", len(train["truth"]), reference["delivery"], flush=True)
    a, g = fit(train, args.ce, args.steps)
    eval_data = measure(dev, a, g)
    eval_data.update(paired_result(eval_data, reference))
    scales = dict(output=a, gate=g)
    print(scales, eval_data["delivery"], eval_data["delta"], eval_data["ci"]["ci95"], flush=True)
    args.out.mkdir(exist_ok=False, parents=True)
    config = dict(parent=BF16_SHA, pool=POOL_SHA, cache=digest(args.cache / "manifest.json"),
                  base_selector=read_json(args.selector / "best.json") if args.selector else None,
                  steps=args.steps, ce=args.ce, scales=scales, code=digest(Path(__file__)),
                  target_temperature=TEMP, measured="prior to BF16 rounding and Q8_0 quantization")
    save_json(args.out / "config.json", config)
    save_json(args.out / "reference.json", reference)
    save_json(args.out / "calibrated.json", eval_data)
    with safe_open(BF16, framework="pt", device="cpu") as src:
        changes["output_norm"] = (src.get_tensor("norm.weight").float() * a).bfloat16()
    changes["gate"] = (selector["gate"].float() * g).bfloat16()
    path = args.out / "calibrated.safetensors"
    save_file(changes, path, metadata={"parent": BF16_SHA, "type": "RadixArk-derived"})
    save_json(args.out / "best.json", dict(file=path.name, sha256=digest(path), delivery=eval_data["delivery"],
                                          delta=eval_data["delta"], ci=eval_data["ci"]))


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--cache", type=Path, default=RUNS / "bf16")
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--selector", type=Path)
    p.add_argument("--ce", type=float, default=.08)
    p.add_argument("--steps", type=int, default=64)
    run(p.parse_args())
