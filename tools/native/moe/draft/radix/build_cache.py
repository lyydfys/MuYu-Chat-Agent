"""Freeze DFlash2 full-vocabulary unary predictions, then attach conditional labels."""
import argparse
from pathlib import Path
import time

import numpy as np
from safetensors.torch import save_file, load_file
import torch
from radix_model import (BF16, Q8, RUNS, POOL_SHA, WIDTH, TOP, TEMP, HERE, digest, lexical, noise,
                         targets, read_tensors, scores, delivery, corpus, save_json, read_json, require_hash)


def split_tasks(pool):
    # Reserve every eighth approved training question before computing any metrics.
    dev = list(pool["dev"]) + [t for i, t in enumerate(pool["train"]) if i % 8 == 3]
    train = [t for i, t in enumerate(pool["train"]) if i % 8 != 3]
    return {"dev": dev, "train": train}


def key(task):
    return f"{task.split}-{task.task:03d}"


@torch.no_grad()
def predictions(net, selector, lex, task, batch, width=WIDTH, prefix=None):
    ids, emb, head = lex
    ctx = torch.tensor(task.features.copy(), dtype=emb.dtype, device=emb.device)
    off = 0
    if prefix is not None:
        off = len(prefix)
        ctx = torch.cat([prefix.to(ctx), ctx])
    n = len(task.chosen) - 1
    chosen = torch.tensor(task.chosen, dtype=torch.long, device=ctx.device)
    x = noise(ids, emb, chosen[:-1], width)
    pieces = []
    for start in range(0, n, batch):
        until = min(n, start + batch)
        origins = torch.arange(start, until, device=x.device)
        h = net(x[start:until], ctx[:off+until], origins + off + 1)[:, 1:].contiguous()
        # Compute every logit, then retain the native selector's sixteen candidates.
        unary, candidates = torch.topk(h @ head.T, TOP, dim=-1)
        chunk = targets(task, origins, candidates)
        chunk.update(hidden=h, unary=unary.float(), candidates=candidates)
        pieces.append(chunk)
    data = {k: torch.cat([part[k] for part in pieces]) for k in pieces[0]}
    logits = scores(data["hidden"], data["unary"], data["previous"], data["candidates"], selector)
    data["base_q"] = (logits / TEMP).softmax(-1)
    return data


def report(data, q):
    value, a = delivery(q, data)
    valid = data["valid"]
    denom = valid.sum(0)
    mass = data["mass"]
    coverage = (mass.sum((0, 2)) / denom).tolist()
    overlap = (torch.minimum(q, mass).sum((0, 2)) / denom).tolist()
    if not np.isfinite([value] + coverage + overlap).all():
        raise ValueError("non-finite predictions")
    return dict(delivery=value, accepted=(a.sum(0) / denom.cpu().numpy()).tolist(),
                coverage=coverage, overlap=overlap, origins=len(q))


def summarize(rows):
    return {k: np.mean([row[k] for row in rows], axis=0).tolist()
            for k in ("delivery", "accepted", "overlap", "coverage")}


def cached(path, group):
    doc = read_json(path / "manifest.json")
    if doc["pool"] != POOL_SHA or doc["width"] != WIDTH or doc["top"] != TOP:
        raise ValueError("wrong cached corpus or geometry")
    for row in doc[group]:
        file = path / (row["name"] + ".safetensors")
        require_hash(file, row["sha256"])
        yield row["name"], load_file(file, device="cpu")


def run(path, parent, batch, dev_only, sha=None):
    torch.set_num_threads(2)
    start = time.monotonic()
    splits = split_tasks(corpus())
    if dev_only:
        splits.pop("train")
    tasks = sum(splits.values(), [])
    if len(set(key(t) for t in tasks)) != len(tasks):
        raise ValueError("duplicate tasks")
    print("loading", parent, "tasks", len(tasks), flush=True)
    model, selector = read_tensors(parent, sha=sha)
    lex = lexical(tasks)
    path.mkdir(parents=True, exist_ok=False)
    meta = dict(pool=POOL_SHA, model=digest(parent), width=WIDTH, top=TOP, temperature=TEMP,
                torch=str(torch.__version__), device=torch.cuda.get_device_name(), batch=batch,
                sources={p.name: digest(p) for p in (Path(__file__), HERE / "radix_model.py",
                                                    HERE.parent / "backbone_model.py")})
    for group, subset in splits.items():
        rows = []
        for j, task in enumerate(subset):
            data = predictions(model, selector, lex, task, batch)
            stats = report(data, data["base_q"])
            file = path / (key(task) + ".safetensors")
            save_file({k: v.cpu().contiguous() for k, v in data.items()}, file)
            rows.append(dict(name=key(task), sha256=digest(file), **stats))
            if j % 5 == 0:
                print(group, j+1, key(task), round(stats["delivery"], 4), np.round(stats["coverage"], 3),
                      "s", round(time.monotonic()-start, 1), flush=True)
            del data
        meta[group] = rows
        meta[group + "_mean"] = summarize(rows)
        print(group, meta[group + "_mean"], flush=True)
    meta["seconds"] = time.monotonic() - start
    meta["peak_MiB"] = torch.cuda.max_memory_allocated() / 2**20
    save_json(path / "manifest.json", meta)
    print("done", meta["seconds"], meta["peak_MiB"], flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--out", type=Path, default=RUNS / "bf16")
    p.add_argument("--q8", action="store_true")
    p.add_argument("--dev-only", action="store_true")
    p.add_argument("--candidate", type=Path)
    p.add_argument("--sha")
    p.add_argument("--batch", type=int, default=48)
    args = p.parse_args()
    run(args.out, args.candidate or (Q8 if args.q8 else BF16), args.batch, args.dev_only, args.sha)
