"""Quantization-aware RadixArk selector adaptation on prompt-aligned HEXQ2K traces."""
import argparse
from pathlib import Path
import time

import numpy as np
import torch
from torch import nn
from safetensors.torch import save_file, load_file

from radix_model import (RUNS, HERE, BF16_SHA, POOL_SHA, Q8, Q8_SHA, TEMP, WIDTH, TOP, read_json,
                         save_json, digest, require_hash, lexical, read_tensors, delivery)
from fit_selector import Selector, selection_ids, projected_loss, cuda
from fit_backbone import dataset, paired_result
from package_radix import updates
from build_cache import predictions, report, summarize, key, cached
from evaluate_q8 import family
from adapt import Adapter
from radix_fit_history import sample_weights


def quantized(w):
    """Match GGML Q8_0 block size, F16 scale, and away-from-zero rounding."""
    with torch.no_grad():
        x = w.detach().bfloat16().float().reshape(-1, 32)
        scale = x.abs().amax(-1, keepdim=True) / 127.
        z = x * torch.where(scale == 0., 0., 1./scale)
        q = z.sign() * (z.abs() + .5).floor()
        result = (q * scale.half().float()).bfloat16().float().reshape(w.shape)
    return w + (result - w).detach()


class MobileSelector(Selector):
    def __init__(self, source, ids, bf16):
        super().__init__(source, ids)
        self.gate = nn.Parameter(bf16["gate"].float())
        for k in self.rows:
            self.rows[k] = nn.Parameter(bf16[k][self.ids].float())

    def lookup(self, key, tokens):
        local = self.index[tokens]
        return torch.where(local[..., None] >= 0, quantized(self.rows[key])[local.clamp_min(0)],
                           self.source[key][tokens].float())

    def forward(self, batch):
        proj = nn.functional.linear(batch["hidden"].float(), quantized(self.gate))
        cond = proj * self.lookup("pred", batch["previous"])
        succ = self.lookup("succ", batch["candidates"])
        return batch["unary"].float() + (succ * cond.unsqueeze(-2)).sum(-1)


@torch.no_grad()
def build(args):
    start = time.monotonic()
    groups, prefix, proof = dataset(args.long_count)
    if args.extra_only:
        groups = {"train": [t for t in groups["train"] if t.split.startswith("train-")
                            and int(t.split.split("-")[1]) >= args.start]}
    items = sum(groups.values(), [])
    if not items:
        raise ValueError("empty corpus")
    parent = read_json(args.model / "model.json")
    print("loading", parent["sha256"], len(items), flush=True)
    net, sel = read_tensors(args.model / parent["output"], sha=parent["sha256"])
    model = Adapter(net, 1, (), False)
    lex = lexical(items)
    args.out.mkdir(exist_ok=False, parents=True)
    receipt = dict(model=parent["sha256"], pool=POOL_SHA, data=proof, code=digest(Path(__file__)),
                   width=WIDTH, top=TOP, temperature=TEMP, batch=args.batch)
    for split, tasks in groups.items():
        rows = []
        for i, t in enumerate(tasks):
            name = key(t)
            batch = predictions(model, sel, lex, t, args.batch, prefix=prefix[name])
            stats = report(batch, batch["base_q"])
            f = args.out / (name + ".safetensors")
            save_file({k: v.cpu().contiguous() for k, v in batch.items()}, f)
            category = "train_svg" if t.split.startswith("train-") else family(t)
            rows.append(dict(name=name, family=category, sha256=digest(f), **stats))
            if i % 10 == 0 or i+1 == len(tasks):
                print(split, i+1, name, category, stats["delivery"], round(time.monotonic()-start, 1), flush=True)
            del batch
        receipt[split] = rows
    save_json(args.out / "manifest.json", receipt)


@torch.no_grad()
def measure(model, dev):
    if model is not None:
        model.eval()
    rows, late = [], []
    for name, item in dev:
        q = item["base_q"] if model is None else (model(item) / TEMP).softmax(-1)
        rows.append(dict(name=name, **report(item, q)))
        if name.startswith("dev-") and len(q) > 1024:
            tail = {k: v[512:] for k, v in item.items()}
            late.append(delivery(q[512:], tail)[0])
    if len(late) != 2:
        raise ValueError("missing long tasks")
    return dict(rows=rows, **summarize(rows), tail=float(np.mean(late)), tail_tasks=late)


def train(args):
    torch.manual_seed(args.seed)
    parent = read_json(args.model / "model.json")
    require_hash(args.model / parent["output"], parent["sha256"])
    changes, ids, info = updates(args.weights)
    if parent["checkpoint"]["sha256"] != info["sha256"]:
        raise ValueError("parent mismatch")
    selector = read_tensors(args.model / parent["output"], selector_only=True, sha=parent["sha256"])
    bf16 = read_tensors(selector_only=True)
    bf16["gate"].copy_(changes["gate"])
    for k in ("pred", "succ"):
        bf16[k][ids.cuda()] = changes[k].cuda()
    train, categories = [], {}
    for folder in args.data:
        doc = read_json(folder / "manifest.json")
        if doc["model"] != parent["sha256"]:
            raise ValueError("incorrect cache parent")
        train.extend(cached(folder, "train"))
        categories.update({r["name"]: r["family"] for r in doc["train"]})
    dev = [(name, cuda(item)) for name, item in cached(args.data[0], "dev")]
    if len(train) != len(categories) or set(categories) & set(dict(dev)):
        raise ValueError("overlapping splits")
    selected = torch.unique(torch.cat([selection_ids(train, args.minimum), ids]), sorted=True)
    model = MobileSelector(selector, selected, bf16)
    del bf16
    base = measure(None, dev)
    replay = measure(model, dev)
    if abs(base["delivery"] - replay["delivery"]) > .0002:
        raise ValueError(f"quantization mismatch {base['delivery']} {replay['delivery']}")
    args.out.mkdir(parents=True, exist_ok=False)
    save_json(args.out / "base.json", base)
    config = dict(source=BF16_SHA, q8=parent["sha256"], previous=info,
                  sources={p.name: digest(p) for p in (Path(__file__), HERE / "radix_fit_history.py",
                                                       HERE / "fit_selector.py", HERE / "build_cache.py")},
                  args={k: str(v) for k, v in vars(args).items()}, train_names=list(categories),
                  corpus=[digest(p / "manifest.json") for p in args.data],
                  task_count=len(train), train_origins=sum(len(d["valid"]) for _, d in train),
                  rows=len(selected), params=sum(p.numel() for p in model.parameters()),
                  gpu=torch.cuda.get_device_name(), torch=str(torch.__version__))
    save_json(args.out / "config.json", config)
    print("base", base["delivery"], base["tail"], config["train_origins"], config["params"], flush=True)
    opt = torch.optim.AdamW([dict(params=[model.gate], lr=args.lr),
                             dict(params=model.rows.parameters(), lr=args.row_lr)], weight_decay=0., fused=True)
    pieces = []
    for name, item in train:
        item["weight"] = sample_weights(item)
        n = len(item["valid"])
        for i in range(0, n, 384):
            pieces.append((name, {k: v[i:i+384] for k, v in item.items()}))
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, args.epochs * len(pieces))
    best = None
    for epoch in range(1, args.epochs+1):
        model.train()
        losses = []
        for i in torch.randperm(len(pieces)).tolist():
            name, part = pieces[i]
            batch = cuda(part)
            weight = batch["weight"] * batch["valid"]
            scale = args.svg if categories[name] in ("svg", "train_svg") else 1.
            logits = model(batch)
            loss = projected_loss(logits, batch["mass"], batch["base_q"], weight, args.anchor, args.ce)
            opt.zero_grad(set_to_none=True)
            (loss * scale).backward()
            nn.utils.clip_grad_norm_(model.parameters(), 1., error_if_nonfinite=True)
            opt.step()
            sched.step()
            losses.append(loss.item())
        result = measure(model, dev)
        result.update(paired_result(result, base))
        result.update(epoch=epoch, loss=float(np.mean(losses)), tail_delta=result["tail"]-base["tail"])
        result["score"] = result["delta"] + .35 * result["tail_delta"]
        save_json(args.out / f"epoch-{epoch:02d}.json", result)
        print(epoch, result["delivery"], result["delta"], result["tail_delta"], result["wins"], flush=True)
        if best is None or result["score"] > best["score"]:
            updated = model.checkpoint()
            out = args.out / f"selector-{epoch:02d}.safetensors"
            save_file(updated, out, metadata={"parent": BF16_SHA, "type": "RadixArk-derived"})
            best = dict(epoch=epoch, file=out.name, sha256=digest(out), score=result["score"],
                        delivery=result["delivery"], delta=result["delta"], tail_delta=result["tail_delta"], ci=result["ci"])
        if epoch - best["epoch"] >= 3:
            break
    merged = {k: v for k, v in changes.items() if k not in ("gate", "pred", "succ")}
    merged.update(load_file(args.out / best["file"]))
    path = args.out / "merged.safetensors"
    save_file(merged, path, metadata={"parent": BF16_SHA, "type": "RadixArk-derived"})
    best.update(file=path.name, sha256=digest(path))
    save_json(args.out / "best.json", best)
    print("best", best, flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("command", choices=["cache", "train"])
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--model", type=Path, default=RUNS / "export-bb02")
    p.add_argument("--weights", type=Path, default=RUNS / "bb02")
    p.add_argument("--data", nargs="+", type=Path)
    p.add_argument("--seed", type=int, default=5204)
    p.add_argument("--lr", type=float, default=.000018)
    p.add_argument("--row-lr", type=float, default=.00018)
    p.add_argument("--minimum", type=int, default=8)
    p.add_argument("--anchor", type=float, default=.65)
    p.add_argument("--ce", type=float, default=.15)
    p.add_argument("--svg", type=float, default=2.5)
    p.add_argument("--epochs", type=int, default=8)
    p.add_argument("--long-count", type=int, default=3)
    p.add_argument("--batch", type=int, default=64)
    p.add_argument("--extra-only", action="store_true")
    p.add_argument("--start", type=int, default=3)
    args = p.parse_args()
    torch.set_num_threads(2)
    (build if args.command == "cache" else train)(args)
