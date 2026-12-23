"""Paired, conditional acceptance replay on Q8_0 weights and frozen target trajectories."""
import argparse
from pathlib import Path
import time
import re

import numpy as np
import torch

from radix_model import (ROOT, RUNS, HERE, VOCAB, TEMP, TOP, Q8, Q8_SHA, POOL_SHA, lexical, read_tensors,
                         read_json, save_json, digest, require_hash, noise, targets, scores)
from build_cache import key, report, summarize, cached
from fit_backbone import dataset, paired_result
from teacher_data import metadata, bind, verify, base, CAP, check_questions
from adapt import Adapter
from feature_panel import PANEL, verify_panel, check_traces


def panel():
    folder = ROOT.parent / "exp18-v4-attn-mix-20261219/panel"
    require_hash(folder / "traces.json", "6a8511accac24f0aa395d073072fde5b702acfe3e70a4c0aaf560f1141d1267b")
    doc = verify_panel(folder, folder.parent / "host/host-build.json", ROOT / "mixed-build/build.json")
    if read_json(folder / "traces.json") != check_traces(folder, doc):
        raise ValueError("panel changed")
    dev = base.read(folder / "attn_mix.bin", "panel")
    prefix = {}
    inputs = {key(t): PANEL[t.task][1] for t in dev}
    for t, x in zip(dev, verify(RUNS / "panel-prefix", inputs, 0), strict=True):
        prefix[key(t)] = bind(t, x)
    return dev, prefix, {"panel": digest(folder / "traces.json"), "prefix": digest(RUNS / "panel-prefix/receipt.json")}


def load_dev(nlong):
    groups, prefix, proof = dataset()
    dev = groups["dev"]
    for i in range(nlong):
        name = f"dev-{i}"
        folder = RUNS / "long" / name
        task, = base.read(folder / "trace.bin", name)
        inputs = {name: check_questions()[name]}
        prefix[key(task)] = bind(task, verify(folder, inputs, CAP)[0])
        dev.append(task)
        proof[name] = digest(folder / "receipt.json")
    return dev, prefix, proof


def make_ids(dest, sizes):
    """Rank by train-only label mass and draft candidates, then interleave early BPE and CJK."""
    folder = RUNS / "bf16"
    doc = read_json(folder / "manifest.json")
    if doc["pool"] != POOL_SHA:
        raise ValueError("wrong corpus")
    strength = np.zeros(VOCAB)
    support = np.zeros(VOCAB)
    for _, d in cached(folder, "train"):
        c = d["candidates"].numpy()
        strength += np.bincount(c.ravel(), weights=d["base_q"].numpy().ravel(), minlength=VOCAB)
        strength += .003 * np.bincount(c.ravel(), minlength=VOCAB)
        support += np.bincount(d["previous"][:, 0].numpy(), minlength=VOCAB)
    strength += support * 100.
    strength[0:1024] += 1.e8
    strength[248044:248080] += 1.e8
    t = np.arange(96000)
    order = np.column_stack([t, 96000 + t]).flatten()
    strength[order] += .034 / (1. + order.argsort() / 4000.)
    ranking = np.argsort(-strength, kind="stable")
    dest.mkdir(exist_ok=False, parents=True)
    for n in sizes:
        ids = np.sort(ranking[:n]).astype("<i8")
        path = dest / f"ids-{n}.npy"
        np.save(path, ids, allow_pickle=False)
        print(n, "train anchor coverage", support[ids].sum()/support.sum(), flush=True)
    save_json(dest / "selection.json", dict(cache=digest(folder / "manifest.json"), tasks=[t["name"] for t in doc["train"]],
                                          files={p.name: digest(p) for p in dest.glob("*.npy")}, code=digest(Path(__file__))))


def family(t):
    if t.split == "panel":
        return PANEL[t.task][0]
    if t.split.startswith("dev-"):
        return "long_svg"
    text = metadata()[key(t)]
    if re.search(r"html|svg|animation|动画|网页", text, re.I):
        return "svg"
    if re.search(r"python|rust|java|c\+\+|kotlin|typescript|algorithm|implement|实现", text, re.I):
        return "code"
    return "other"


@torch.no_grad()
def forward(net, selector, lex, task, prefix, batch, width, mappings):
    ids, emb, head = lex
    ctx = torch.tensor(task.features.copy(), dtype=emb.dtype, device=emb.device)
    off = len(prefix)
    ctx = torch.cat([prefix.to(ctx), ctx])
    n = len(task.chosen) - 1
    x = noise(ids, emb, torch.tensor(task.chosen[:-1], device=emb.device, dtype=torch.long), width)
    chunks = {name: [] for name in mappings}
    for start in range(0, n, batch):
        until = min(n, start + batch)
        origins = torch.arange(start, until, device=x.device)
        h = net(x[start:until], ctx[:off+until], origins + off + 1)[:, 1:].contiguous()
        full = h @ head.T
        for name, mapping in mappings.items():
            if mapping is None:
                unary, cand = full.topk(TOP)
            else:
                unary, local = full.index_select(-1, mapping).topk(TOP)
                cand = mapping[local]
            labels = targets(task, origins, cand)
            q = (scores(h, unary, labels["previous"], cand, selector) / TEMP).softmax(-1)
            chunks[name].append(dict(candidates=cand, q=q, **labels))
        del full
    result = {}
    for name, rows in chunks.items():
        data = {k: torch.cat([r[k] for r in rows]) for k in rows[0]}
        result[name] = dict(name=key(task), family=family(task), **report(data, data["q"]))
    return result


def assess(args):
    start = time.monotonic()
    torch.set_num_threads(2)
    dev, prefix, proof = panel() if args.panel else load_dev(args.long_dev)
    lex = lexical(dev)
    tables = {"full": None}
    for path in args.ids:
        require_hash(path, read_json(path.parent / "selection.json")["files"][path.name])
        ids = np.load(path, allow_pickle=False)
        if ids.ndim != 1 or ids.min() < 0 or ids.max() >= VOCAB or not np.all(np.diff(ids) > 0):
            raise ValueError("invalid mapping")
        tables[str(len(ids))] = torch.tensor(ids, device="cuda", dtype=torch.long)
    args.out.mkdir(parents=True, exist_ok=False)
    save_json(args.out / "inputs.json", dict(data=proof, pool=POOL_SHA, script=digest(Path(__file__)), width=args.width,
                                             ids={p.name: digest(p) for p in args.ids}, reference=Q8_SHA,
                                             tasks=[key(t) for t in dev], batch=args.batch))
    reference = None
    for directory in [None] + args.candidate:
        if directory is None:
            path, sha, label = Q8, Q8_SHA, "reference"
        else:
            info = read_json(directory / "model.json")
            path, sha, label = directory / info["output"], info["sha256"], directory.name
        print("reading", path, flush=True)
        net, selector = read_tensors(path, sha=sha)
        model = Adapter(net, 1, (), False)
        rows = {k: [] for k in tables}
        for t in dev:
            results = forward(model, selector, lex, t, prefix[key(t)], args.batch, args.width, tables)
            for k, row in results.items():
                rows[k].append(row)
        for k, values in rows.items():
            summary = dict(rows=values, **summarize(values), sha256=sha)
            if reference is None:
                reference = summary.copy()
            summary.update(paired_result(summary, reference))
            summary["families"] = {}
            for group in sorted(set(r["family"] for r in values)):
                group_rows = [r for r in values if r["family"] == group]
                base_rows = [r for r in reference["rows"] if r["family"] == group]
                summary["families"][group] = dict(count=len(group_rows), **summarize(group_rows),
                                                   **paired_result(dict(rows=group_rows), dict(rows=base_rows)))
            save_json(args.out / f"{label}-{k}.json", summary)
            print(label, k, summary["delivery"], "delta", summary["delta"], summary["ci"]["ci95"],
                  {g: round(v["delta"], 4) for g, v in summary["families"].items()}, flush=True)
        del model, net, selector
    print("seconds", time.monotonic() - start, flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--select", type=int, nargs="+")
    p.add_argument("--ids", nargs="*", type=Path, default=[])
    p.add_argument("--candidate", type=Path, nargs="+")
    p.add_argument("--panel", action="store_true")
    p.add_argument("--long-dev", type=int, choices=[0, 1, 2], default=0)
    p.add_argument("--width", type=int, choices=[5, 7], default=5)
    p.add_argument("--batch", type=int, default=64)
    args = p.parse_args()
    if args.select:
        torch.set_num_threads(2)
        make_ids(args.out, args.select)
    else:
        assess(args)
