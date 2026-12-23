"""Causal candidate coverage and acceptance diagnostics for a folded MCA draft."""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

import numpy as np
import torch

V3 = Path(__file__).resolve().parents[1] / "v3"
sys.path[:0] = [str(V3), str(V3 / "training"), str(V3.parent)]
import fit_v3_mobile as base
from draft_renewal import evaluate
from prefix_objective import predict, prepare


def top_mass(q, n):
    values, slots = q.topk(min(n, q.shape[-1]), dim=-1)
    return torch.zeros_like(q).scatter_(-1, slots, values / values.sum(-1, keepdim=True))


@torch.no_grad()
def row_stats(item, q):
    """Replay the exact merged distribution, including unseen copied IDs."""
    target = item.support
    valid = item.valid
    hit = q.gather(-1, target.clamp_min(0)) * (target >= 0)
    probs = item.mass
    overlap = torch.minimum(hit, probs).sum(-1)
    picked = q.gather(-1, item.wanted[..., None]).squeeze(-1)
    surv = (picked / item.observed).clamp_max(1) * valid
    chain = surv.cumprod(0)
    prior = torch.cat((torch.ones_like(chain[:1]), chain[:-1]), 0) * valid
    result = evaluate(surv.T.cpu().numpy())
    length = surv.size(1)
    row = dict(task=item.name, tokens=length, steps=result.cost, delivery=length / result.cost)
    row["survival"] = (surv.sum(1) / valid.sum(1).clamp_min(1)).tolist()
    row["conditional_survival"] = (chain.sum(1) / prior.sum(1).clamp_min(1e-8)).tolist()
    row["overlap"] = ((overlap * valid).sum(1) / valid.sum(1).clamp_min(1)).tolist()
    row["first_overlap"] = row["overlap"][0]
    row["first_survival"] = row["survival"][0]
    row["entropy"] = float(-(probs[0] * probs[0].clamp_min(1e-30).log()).sum(-1).mean())
    row["first_support"] = float((probs[0] * (target[0] >= 0)).sum(-1).mean())
    row["first_top1_confidence"] = float(q[0].amax(-1).mean())
    row["teacher_top1_confidence"] = float(probs[0].amax(-1).mean())
    for k in (1, 4, 16, 64):
        values, slots = q[0].topk(min(k, q.shape[-1]), dim=-1)
        covered = ((slots == item.wanted[0, :, None]) & (values > 0)).any(-1)
        row[f"recall_{k}"] = float(covered.float().mean())
        kept = torch.zeros_like(q[0]).scatter_(-1, slots, values)
        support = kept.gather(-1, target[0].clamp_min(0)) * (target[0] >= 0)
        row[f"target_mass_{k}"] = float((probs[0] * (support > 0)).sum(-1).mean())
    return row


def summarize(rows):
    if not rows:
        raise ValueError("empty dev report")
    report = {k: np.mean([r[k] for r in rows], axis=0).tolist()
              for k in rows[0] if k not in ("task", "tokens", "steps")}
    report.update(pooled=sum(r["tokens"] for r in rows) / sum(r["steps"] for r in rows),
                  tokens=sum(r["tokens"] for r in rows), count=len(rows))
    return report


def load_development(manifest, model, ids, device):
    mapping = np.full(248320, -1, dtype="<i4")
    mapping[ids] = np.arange(len(ids), dtype="<i4")
    for entry in manifest["splits"]["dev"]["waves"]:
        base.verify_entry_files(entry)
        tasks = base.read(Path(entry["path"]), entry["name"] + "_dev")
        base.check_tasks_against_entry(tasks, entry)
        include = entry.get("include", range(len(tasks)))
        for i in include:
            yield prepare(tasks[i], mapping, model.vocab, device)


@torch.no_grad()
def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--checkpoint", type=Path, required=True)
    parser.add_argument("--manifest", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--device", choices=["cpu", "cuda"], default="cuda")
    args = parser.parse_args()
    if args.out.exists():
        raise FileExistsError(args.out)
    torch.set_num_threads(2)
    model, state, ids = base.mm.load_best(args.checkpoint)
    model.to(args.device).eval()
    manifest = json.loads(args.manifest.read_text(encoding="utf-8"))
    rows = []
    for item in load_development(manifest, model, ids, args.device):
        _, copy, q, *_ = predict(model, item)
        row = row_stats(item, q)
        row["mean_copy"] = float((1 - copy[0, :, -1]).mean())
        for k in (1, 4, 16, 64):
            restricted = top_mass(q, k)
            hit = restricted.gather(-1, item.wanted[..., None]).squeeze(-1)
            values = (hit / item.observed).clamp_max(1) * item.valid
            row[f"delivery_top{k}"] = values.size(1) / evaluate(values.T.cpu().numpy()).cost
        rows.append(row)
    doc = dict(checkpoint_sha256=base.sha(args.checkpoint), manifest_sha256=base.sha(args.manifest),
               summary=summarize(rows), tasks=rows, epoch=state["epoch"], seed=state["seed"])
    base.write_json_new(args.out, doc)
    print(json.dumps(doc["summary"], indent=2, allow_nan=False))


if __name__ == "__main__":
    main()
