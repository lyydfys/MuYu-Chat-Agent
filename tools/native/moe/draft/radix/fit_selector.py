"""Adapt the original DFlash2 projection and frequent transition rows on CUDA."""
import argparse
from pathlib import Path
import time

import numpy as np
import torch
from torch import nn
from safetensors.torch import save_file

from radix_model import BF16_SHA, RUNS, HERE, TEMP, VOCAB, save_json, read_json, digest, read_tensors
from build_cache import cached, report, summarize
from benchmark_v3_paired import bootstrap_ci


def selection_ids(train, minimum=12):
    counts = torch.zeros(VOCAB, dtype=torch.int64)
    for _, data in train:
        counts += torch.bincount(data["previous"][:, 0], minlength=VOCAB)
    return torch.where(counts >= minimum)[0]


def projected_loss(logits, mass, prior, valid, anchor, ce, positions=None):
    logq = (logits.float() / TEMP).log_softmax(-1)
    q = logq.exp()
    if positions is None:
        positions = q.new_tensor([2., 1.5, 1., .7, .45, .35, .25])[:q.shape[1]]
    weights = valid.float() * positions
    soft_ce = -(mass * logq).sum(-1)
    kl = (prior * (prior.clamp_min(1.e-20).log() - logq)).sum(-1)
    # The unselected target mass cannot be recovered by the conditional ranker.
    loss = ce * soft_ce + anchor * kl - torch.minimum(q, mass).sum(-1)
    return (loss * weights).sum() / weights.sum().clamp_min(1.)


class Selector(nn.Module):
    def __init__(self, source, ids, adjust_rows=True):
        super().__init__()
        self.gate = nn.Parameter(source["gate"].float())
        self.rows = nn.ParameterDict()
        self.ids = ids.to(self.gate.device)
        self.source = source
        self.index = torch.full((VOCAB,), -1, dtype=torch.long, device=self.gate.device)
        self.index[self.ids] = torch.arange(len(ids), device=self.gate.device)
        if adjust_rows and len(ids):
            for key in ("pred", "succ"):
                self.rows[key] = nn.Parameter(source[key][self.ids].float())

    def lookup(self, key, tokens):
        if key not in self.rows:
            return self.source[key][tokens].float()
        indices = self.index[tokens]
        w = self.rows[key]
        if not self.training:
            w = w.bfloat16().float()
        return torch.where(indices[..., None] >= 0, w[indices.clamp_min(0)], self.source[key][tokens].float())

    def forward(self, batch):
        gate = self.gate if self.training else self.gate.bfloat16().float()
        proj = nn.functional.linear(batch["hidden"].float(), gate)
        cond = proj * self.lookup("pred", batch["previous"])
        succ = self.lookup("succ", batch["candidates"])
        return batch["unary"].float() + (succ * cond.unsqueeze(-2)).sum(-1)

    def checkpoint(self):
        items = {"gate": self.gate.detach().cpu().bfloat16()}
        if self.rows:
            items["ids"] = self.ids.cpu()
            items.update({key: row.detach().cpu().bfloat16() for key, row in self.rows.items()})
        return items


def cuda(data):
    return {k: t.cuda() for k, t in data.items()}


@torch.no_grad()
def evaluate(model, dev):
    model.eval()
    rows = []
    for name, batch in dev:
        q = (model(batch) / TEMP).softmax(-1)
        rows.append(dict(name=name, **report(batch, q)))
    return dict(rows=rows, **summarize(rows))


def train(args):
    torch.manual_seed(args.seed)
    torch.set_num_threads(2)
    start = time.monotonic()
    doc = read_json(args.cache / "manifest.json")
    if doc["model"] != BF16_SHA or doc["temperature"] != TEMP:
        raise ValueError("requires verified BF16 parent")
    train_data = list(cached(args.cache, "train"))
    dev = [(name, cuda(d)) for name, d in cached(args.cache, "dev")]
    if not train_data or not dev or set(dict(train_data)) & set(dict(dev)):
        raise ValueError("invalid split")
    ids = selection_ids(train_data, args.minimum)
    model = Selector(read_tensors(selector_only=True), ids, not args.gate_only)
    groups = [dict(params=[model.gate], lr=args.lr)]
    if model.rows:
        groups.append(dict(params=list(model.rows.parameters()), lr=args.row_lr))
    optimizer = torch.optim.AdamW(groups, weight_decay=0., fused=True)
    schedule = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=args.epochs * len(train_data))
    base = evaluate(model, dev)
    if max(abs(row["delivery"] - ref["delivery"]) for row, ref in zip(base["rows"], doc["dev"], strict=True)) > 1.e-5:
        raise ValueError("base selector did not reproduce the cache")
    args.out.mkdir(parents=True, exist_ok=False)
    config = dict(parent=BF16_SHA, cache=digest(args.cache / "manifest.json"),
                  torch=str(torch.__version__), gpu=torch.cuda.get_device_name(),
                  train_origins=sum(len(d["valid"]) for _, d in train_data),
                  rows=len(ids), params=sum(p.numel() for p in model.parameters()),
                  args={k: str(v) if isinstance(v, Path) else v for k, v in vars(args).items()},
                  code={p.name: digest(p) for p in (Path(__file__), HERE / "build_cache.py", HERE / "radix_model.py")})
    save_json(args.out / "config.json", config)
    save_json(args.out / "base.json", base)
    print("BF16 baseline", base["delivery"], config["params"], "parameters", len(ids), "rows", flush=True)
    best = None
    for epoch in range(1, args.epochs + 1):
        losses = []
        model.train()
        for j in torch.randperm(len(train_data)).tolist():
            data = cuda(train_data[j][1])
            optimizer.zero_grad(set_to_none=True)
            loss = projected_loss(model(data), data["mass"], data["base_q"], data["valid"], args.anchor, args.ce)
            loss.backward()
            nn.utils.clip_grad_norm_(model.parameters(), 1., error_if_nonfinite=True)
            optimizer.step()
            schedule.step()
            losses.append(loss.item())
        result = evaluate(model, dev)
        diff = [a["delivery"] - b["delivery"] for a, b in zip(result["rows"], base["rows"], strict=True)]
        result.update(epoch=epoch, loss=float(np.mean(losses)), delta=float(np.mean(diff)), ci=bootstrap_ci(diff),
                      wins=sum(d > 0 for d in diff), seconds=time.monotonic()-start)
        if best is None or result["delivery"] > best["delivery"]:
            checkpoint = args.out / f"selector-{epoch:02d}.safetensors"
            save_file(model.checkpoint(), checkpoint, metadata={"parent": BF16_SHA, "type": "RadixArk-derived"})
            best = dict(epoch=epoch, file=checkpoint.name, sha256=digest(checkpoint), delivery=result["delivery"],
                        delta=result["delta"], ci=result["ci"])
        save_json(args.out / f"epoch-{epoch:02d}.json", result)
        print(epoch, round(result["loss"], 6), round(result["delivery"], 6), round(result["delta"], 6),
              result["wins"], "wins", round(result["seconds"], 1), flush=True)
        if epoch - best["epoch"] >= 4:
            break
    save_json(args.out / "best.json", best)
    print("best", best, flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--cache", type=Path, default=RUNS / "bf16")
    p.add_argument("--out", type=Path, default=RUNS / "sel-01")
    p.add_argument("--seed", type=int, default=5201)
    p.add_argument("--epochs", type=int, default=10)
    p.add_argument("--lr", type=float, default=.00004)
    p.add_argument("--row-lr", type=float, default=.0003)
    p.add_argument("--minimum", type=int, default=12)
    p.add_argument("--anchor", type=float, default=.35)
    p.add_argument("--ce", type=float, default=.3)
    p.add_argument("--gate-only", action="store_true")
    train(p.parse_args())
