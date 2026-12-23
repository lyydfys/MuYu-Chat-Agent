"""Fine-tune RadixArk projections and the conditional selector on frozen HEXQ2K samples."""
from __future__ import annotations

import argparse
from pathlib import Path
import math

import numpy as np
from safetensors.torch import save_file
import torch
from torch import nn

from radix_model import (BF16_SHA, Q8_SHA, POOL_SHA, HERE, VOCAB, digest, lexical, save_json)
from joint_model import trainable
from joint_objective import objective
from joint_corpus import OUTPUT
from joint_replay import WIDTHS, checked_set, inference_inputs, measure, paired

PROJECTIONS = ["fc.weight", "attn_v", "attn_k"]


def row_ids(samples, minimum):
    tokens = np.concatenate([s.task.chosen[:-1] for s in samples])
    counts = np.bincount(tokens, minlength=VOCAB)
    ids = np.where(counts >= minimum)[0]
    if not len(ids) or minimum <= 0:
        raise ValueError("no eligible selector rows")
    return torch.from_numpy(ids)


def sources():
    files = ["adapt", "build_cache", "fit_backbone", "fit_selector", "joint_corpus", "joint_replay",
             "joint_fit", "joint_model", "joint_objective", "long_selector", "radix_model", "teacher_data",
             "../draft_renewal", "../backbone_model", "../v3/training/data", "../v4/target_tables"]
    return {name: digest(HERE / (name + ".py")) for name in files}


def steps_for(sample, args):
    stride = args.short_stride if sample.category == "short" else args.stride
    return max(1, math.ceil(sample.n / (args.batch * stride)))


def make_batches(samples, args):
    # Sample throughout each task. Sort *within* a task only to share K/V projection cost.
    batches = []
    for sample in samples:
        n = steps_for(sample, args) * args.batch
        ids = torch.randperm(sample.n)[:n].sort().values
        batches.append((sample, ids.split(args.batch)))
    for i in torch.randperm(len(batches)).tolist():
        yield batches[i]


def parameters(trunk, selector, args):
    groups = [dict(params=list(trunk.delta.parameters()), lr=args.lr),
              dict(params=[selector.gate], lr=args.gate_lr),
              dict(params=list(selector.rows.parameters()), lr=args.row_lr)]
    if trunk.norms:
        groups.append(dict(params=list(trunk.norms.parameters()), lr=args.lr * .3))
    return groups


def schedule(step, n):
    x = (step + 1) / n
    if x < .08:
        return .15 + .85 * x / .08
    return .1 + .45 * (1. + math.cos(math.pi * (x - .08) / .92))


def optimize(nets, lex, samples, optimizer, scheduler, trainable_params, args):
    trunk, selector, original, fixed = nets
    trunk.train()
    selector.train()
    losses = []
    for sample, batches in make_batches(samples, args):
        data = sample.upload(lex)
        for pos in torch.randperm(len(batches)).tolist():
            ids = batches[pos]
            origins = ids.to(lex[-1].device)
            inputs = inference_inputs(data, origins, int(ids[0]), int(ids[-1]) + 1)
            optimizer.zero_grad(set_to_none=True)
            with torch.no_grad():
                prior = original(*inputs)[:, 1:].contiguous()
            predicted = trunk(*inputs)[:, 1:].contiguous()
            loss = objective(predicted, prior, data, origins, lex[-1], selector, fixed,
                             {w: 1. for w in WIDTHS}, args.anchor, args.aux)
            loss.backward()
            nn.utils.clip_grad_norm_(trainable_params, 1., error_if_nonfinite=True)
            optimizer.step()
            scheduler.step()
            losses.append(loss.item())
            if len(losses) == 1 or len(losses) % 64 == 0:
                print("minibatch", len(losses), "loss", np.mean(losses[-64:]),
                      "peak MiB", torch.cuda.max_memory_allocated() / 2**20, flush=True)
        del data
    return float(np.mean(losses))


@torch.no_grad()
def save_checkpoint(trunk, selector, stats, folder):
    changes = {k: v.cpu().contiguous() for k, v in trunk.changes().items()}
    changes.update(selector.checkpoint())
    path = folder / f"merged-{stats['epoch']:02d}.safetensors"
    save_file(changes, path, metadata={"parent": BF16_SHA, "type": "RadixArk-derived"})
    return dict(file=path.name, sha256=digest(path), **{k: stats[k] for k in
                ("epoch", "delta", "late_delta", "score", "ci", "delivery", "by_width")})


def train(args):
    if min(args.stride, args.short_stride, args.batch, args.epochs, args.rank, args.lr) <= 0:
        raise ValueError("invalid configuration")
    torch.manual_seed(args.seed)
    torch.set_num_threads(2)
    torch.backends.cuda.matmul.allow_tf32 = False
    counts = dict(train=args.train_count, dev=args.dev_count)
    print("validating training inputs", counts, flush=True)
    split, evidence = checked_set(args.root, counts)
    train_set, dev = split["train"], split["dev"]
    rows = row_ids(train_set, args.minimum)
    print("verified", len(train_set), len(dev), len(rows), "eligible token ids", flush=True)
    nets = trainable(rows, args.rank, args.projections, args.norms)
    trunk, selector, original, fixed = nets
    if not trunk.delta:
        raise ValueError("empty projection set")
    lex = lexical([s.task for s in train_set + dev])
    groups = parameters(trunk, selector, args)
    params = [p for group in groups for p in group["params"]]
    steps = sum(steps_for(s, args) for s in train_set)
    config = dict(source=BF16_SHA, original_q8=Q8_SHA, pool=POOL_SHA, receipts=evidence,
                  corpus=digest(args.root / "plan.json"), scripts=sources(), widths=WIDTHS,
                  args={k: str(v) if isinstance(v, Path) else v for k, v in vars(args).items()},
                  tasks={k: {s.name: s.n for s in samples} for k, samples in split.items()},
                  gpu=torch.cuda.get_device_name(), torch=str(torch.__version__), cuda=torch.version.cuda,
                  params=sum(p.numel() for p in params), rows=len(rows), batches_per_epoch=steps,
                  criterion="dev task mean delta + 0.35 x delta after 1024 generated positions")
    args.out.mkdir(exist_ok=False, parents=True)
    save_json(args.out / "config.json", config)
    optimizer = torch.optim.AdamW(groups, weight_decay=0., fused=True)
    lr = torch.optim.lr_scheduler.LambdaLR(optimizer, lambda i: schedule(i, steps * args.epochs))
    print("measuring draft agreement", steps, "minibatches/epoch", flush=True)
    before = measure(dev, original, fixed, lex, args.batch)
    save_json(args.out / "reference.json", before)
    print("base", before["delivery"], before["late"], flush=True)
    best = None
    for epoch in range(1, args.epochs + 1):
        loss = optimize(nets, lex, train_set, optimizer, lr, params, args)
        current = measure(dev, trunk, selector, lex, args.batch)
        current.update(paired(current["rows"], before["rows"]), loss=loss, epoch=epoch)
        current["score"] = current["delta"] + .35 * current["late_delta"]
        save_json(args.out / f"epoch-{epoch:02d}.json", current)
        print(epoch, "delta", current["delta"], "late", current["late_delta"],
              "wins", current["wins"], flush=True)
        if best is None or current["score"] > best["score"]:
            best = save_checkpoint(trunk, selector, current, args.out)
        if epoch - best["epoch"] >= 2:
            break
    save_json(args.out / "best.json", best)
    print("selected", best, flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--root", type=Path, default=OUTPUT)
    p.add_argument("--out", required=True, type=Path)
    p.add_argument("--seed", type=int, default=52701)
    p.add_argument("--train-count", type=int, default=8)
    p.add_argument("--dev-count", type=int, default=2)
    p.add_argument("--projections", nargs="+", choices=PROJECTIONS + ["attn_q", "attn_output",
                   "ffn_down", "attn_conv_proj", "ffn_conv_proj"], default=PROJECTIONS)
    p.add_argument("--norms", action="store_true")
    p.add_argument("--rank", type=int, default=8)
    p.add_argument("--minimum", type=int, default=8)
    p.add_argument("--batch", type=int, default=48)
    p.add_argument("--stride", type=int, default=3)
    p.add_argument("--short-stride", type=int, default=8)
    p.add_argument("--epochs", type=int, default=4)
    p.add_argument("--lr", type=float, default=.000035)
    p.add_argument("--gate-lr", type=float, default=.000012)
    p.add_argument("--row-lr", type=float, default=.00012)
    p.add_argument("--anchor", type=float, default=.6)
    p.add_argument("--aux", type=float, default=.085)
    train(p.parse_args())
