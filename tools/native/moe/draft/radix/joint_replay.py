"""Conditional sampled-verification replay on the frozen full-vocabulary draft."""
from __future__ import annotations

from dataclasses import dataclass
import numpy as np
import torch

from radix_model import TOP, TEMP, scores, noise, targets
from build_cache import key
from draft_renewal import evaluate
from benchmark_v3_paired import bootstrap_ci
from joint_model import WINDOW, retrieve
from joint_corpus import manifest, read_one
from fit_backbone import dataset

WIDTHS = (5, 7)


@dataclass
class Sample:
    name: str
    category: str
    task: object
    prefix: torch.Tensor

    @property
    def n(self):
        return len(self.task.chosen) - 1

    def upload(self, lex):
        ids, emb, _ = lex
        ctx = torch.as_tensor(self.task.features.copy(), device=emb.device, dtype=emb.dtype)
        ctx = torch.cat([self.prefix.to(ctx), ctx])
        data = {k: torch.tensor(getattr(self.task, k), device=emb.device) for k in ("chosen", "ids", "probs")}
        data["chosen"] = data["chosen"].long()
        data["ids"] = data["ids"].long()
        data.update(context=ctx, offset=len(self.prefix),
                    inputs=noise(ids, emb, data["chosen"][:-1], max(WIDTHS)))
        return data


def checked_set(root, counts):
    """Allow an explicitly sized pilot but keep the entire blind split sealed."""
    plans = manifest(root)["tasks"]
    evidence = {}
    if "blind" in counts:
        if counts != {"blind": sum(row["group"] == "blind" for row in plans.values())}:
            raise ValueError("blind must be scored independently in full")
        groups = {"blind": []}
    else:
        if set(counts) != {"dev", "train"}:
            raise ValueError("missing train or dev")
        split, prefixes, evidence = dataset(8)
        groups = {k: [Sample(key(t), "short" if t.split.startswith("v4-") else "legacy_svg",
                             t, prefixes[key(t)]) for t in tasks] for k, tasks in split.items()}
    for part, n in counts.items():
        names = [k for k, row in plans.items() if row["group"] == part]
        if not 0 <= n <= len(names):
            raise ValueError("wrong split size")
        for name in names[:n]:
            task, prefix, evidence[name] = read_one(root, name, plans[name])
            groups[part].append(Sample(name, plans[name]["category"], task, prefix))
    samples = sum(groups.values(), [])
    if (not all(groups.values()) or len(set(s.name for s in samples)) != len(samples)
            or min(s.n for s in samples) < max(WIDTHS)):
        raise ValueError("invalid split")
    return groups, evidence


def inference_inputs(data, origins, begin, end):
    """Drop prefix keys already evicted at the earliest anchor in the batch."""
    low = max(0, begin + data["offset"] + 2 - WINDOW)
    high = end + data["offset"]
    return data["inputs"][origins], data["context"][low:high], origins + data["offset"] + 1, low


@torch.no_grad()
def replay(sample, model, selector, lex, batch):
    data = sample.upload(lex)
    head = lex[-1]
    acceptance, overlaps, coverage = [], [], []
    for start in range(0, sample.n, batch):
        end = min(sample.n, start + batch)
        origins = torch.arange(start, end, device=head.device)
        h = model(*inference_inputs(data, origins, start, end))[:, 1:].contiguous()
        cand = retrieve(h, head, TOP)
        raw = (head[cand].float() * h.float().unsqueeze(-2)).sum(-1)
        labels = targets(sample.task, origins, cand)
        previous = labels["previous"]
        if isinstance(selector, dict):
            logits = scores(h, raw, previous, cand, selector)
        else:
            logits = selector(dict(hidden=h, unary=raw, previous=previous, candidates=cand))
        q = (logits / TEMP).softmax(-1)
        hit = cand == labels["observed"].unsqueeze(-1)
        survive = ((q * hit).sum(-1) / labels["truth"]).clamp_max(1.) * labels["valid"]
        acceptance.append(survive)
        overlaps.append(torch.minimum(q, labels["mass"]).sum(-1))
        coverage.append(labels["mass"].sum(-1))
    a = torch.cat(acceptance).double().cpu().numpy()
    denom = np.arange(sample.n, sample.n - a.shape[1], -1)
    overlap = torch.cat(overlaps).double().sum(0).cpu().numpy() / denom
    support = torch.cat(coverage).double().sum(0).cpu().numpy() / denom
    if not np.isfinite(overlap + support).all():
        raise ValueError("nonfinite predictions")
    return row(sample, a, overlap, support)


def row(sample, a, overlap, support):
    by_width = [sample.n / evaluate(a[:, :w]).cost for w in WIDTHS]
    result = dict(name=sample.name, category=sample.category, origins=sample.n, overlap=overlap.tolist(),
                  support=support.tolist(), by_width=by_width, delivery=float(np.mean(by_width)))
    for label, start in (("late", 1024), ("post_window", WINDOW)):
        if sample.n > start + max(WIDTHS):
            result[label] = float(np.mean([(sample.n - start) / evaluate(a[start:, :w]).cost for w in WIDTHS]))
    return result


def aggregate(rows):
    result = dict(rows=rows, delivery=float(np.mean([r["delivery"] for r in rows])),
                  by_width=np.mean([r["by_width"] for r in rows], axis=0).tolist())
    for label in ("late", "post_window"):
        values = [r[label] for r in rows if label in r]
        if values:
            result[label] = float(np.mean(values))
    return result


def paired(rows, base):
    if not rows or [r["name"] for r in rows] != [r["name"] for r in base]:
        raise ValueError("mismatched replay")
    diff = np.array([r["delivery"] - b["delivery"] for r, b in zip(rows, base, strict=True)])
    result = dict(delta=float(diff.mean()), wins=int((diff > 0).sum()), tasks=len(diff),
                  ci=bootstrap_ci(diff.tolist()))
    for label in ("late", "post_window"):
        if [label in r for r in rows] != [label in b for b in base]:
            raise ValueError("mismatched lengths")
        subset = [r[label] - b[label] for r, b in zip(rows, base, strict=True) if label in r]
        if subset:
            result[label + "_delta"] = float(np.mean(subset))
            result[label + "_tasks"] = len(subset)
    return result


def measure(samples, model, selector, lex, batch):
    model.eval()
    if not isinstance(selector, dict):
        selector.eval()
    return aggregate([replay(sample, model, selector, lex, batch) for sample in samples])
