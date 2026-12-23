"""Fit mergeable, original RadixArk BF16 adapters against real HEXQ2K features."""
import argparse
import copy
import math
from pathlib import Path
import time

import numpy as np
import torch
from safetensors.torch import load_file, save_file

from radix_model import (BF16_SHA, RUNS, HERE, POOL_SHA, TEMP, TOP, WIDTH, read_json, save_json,
                         lexical, noise, read_tensors, digest, require_hash)
from build_cache import predictions, report, summarize, key, split_tasks
from adapt import Adapter, DEFAULT, conditional_labels, proposal_loss
from teacher_data import metadata, tasks, verify, bind, check_questions, CAP, base
from benchmark_v3_paired import bootstrap_ci


def dataset(long_count=0, use_prefix=True):
    groups = split_tasks(tasks())
    prefix = {}
    proof = {}
    if use_prefix:
        folder = RUNS / "prefix"
        questions = metadata()
        ctx = dict(zip(questions, verify(folder, questions, 0), strict=True))
        for task in sum(groups.values(), []):
            prefix[key(task)] = bind(task, ctx[key(task)])
        proof["prefix"] = digest(folder / "receipt.json")
    if long_count:
        for name, text in check_questions().items():
            group, idx = name.split("-")
            if group == "train" and int(idx) >= long_count:
                continue
            folder = RUNS / "long" / name
            context = verify(folder, {name: text}, CAP)
            task, = base.read(folder / "trace.bin", name)
            if len(context[0]) + len(task.chosen) + WIDTH > 2048:
                raise ValueError("long task needs sliding attention")
            groups[group].append(task)
            prefix[key(task)] = bind(task, context[0])
            proof[name] = digest(folder / "receipt.json")
    if len(set(key(t) for t in sum(groups.values(), []))) != sum(map(len, groups.values())):
        raise ValueError("duplicate task")
    return groups, prefix, proof


def use_selector(weights, directory, device="cuda:0"):
    if directory is None:
        return {}
    info = read_json(directory / "best.json")
    path = directory / info["file"]
    require_hash(path, info["sha256"])
    rows = load_file(path, device=device)
    weights["gate"].copy_(rows["gate"])
    if "ids" in rows:
        for k in ("pred", "succ"):
            weights[k][rows["ids"]] = rows[k]
    return rows


def upload(task, prefix, lex):
    ids, emb, _ = lex
    tensors = {k: torch.tensor(getattr(task, k), device=emb.device) for k in ("chosen", "ids", "probs")}
    tensors["chosen"] = tensors["chosen"].long()
    tensors["ids"] = tensors["ids"].long()
    ctx = torch.tensor(task.features.copy(), device=emb.device, dtype=emb.dtype)
    if prefix is not None:
        ctx = torch.cat([prefix.to(ctx), ctx])
    tensors.update(context=ctx, offset=len(ctx)-len(task.chosen), input=noise(ids, emb, tensors["chosen"][:-1]))
    return tensors


@torch.no_grad()
def evaluate(net, selector, lex, dev, prefix, batch):
    rows = []
    for task in dev:
        data = predictions(net, selector, lex, task, batch, prefix=prefix.get(key(task)))
        rows.append(dict(name=key(task), **report(data, data["base_q"])))
        del data
    base = summarize(rows)
    return dict(rows=rows, **base)


def paired_result(a, b):
    if [r["name"] for r in a["rows"]] != [r["name"] for r in b["rows"]]:
        raise ValueError("nonmatching tasks")
    diff = [x["delivery"] - y["delivery"] for x, y in zip(a["rows"], b["rows"], strict=True)]
    return dict(delta=float(np.mean(diff)), wins=sum(d > 0 for d in diff), ci=bootstrap_ci(diff))


def fit(args):
    start = time.monotonic()
    torch.set_num_threads(2)
    torch.manual_seed(args.seed)
    torch.backends.cuda.matmul.allow_tf32 = False
    print("loading verified prompts", flush=True)
    groups, prefix, proof = dataset(args.long_count, not args.no_prefix)
    if args.smoke:
        groups = {k: v[:2] for k, v in groups.items()}
    net, selector = read_tensors()
    lex = lexical(sum(groups.values(), []))
    model = Adapter(net, args.rank, args.projections, not args.freeze_norms)
    original = Adapter(net, 1, (), False)
    merged = Adapter(copy.deepcopy(net), args.rank, (), False)
    opt = torch.optim.AdamW([dict(params=model.delta.parameters(), lr=args.lr),
                             dict(params=model.norms.parameters(), lr=args.lr * .3)],
                            weight_decay=0., fused=True)
    print("scoring original", time.monotonic()-start, flush=True)
    args.out.mkdir(exist_ok=False, parents=True)
    initial = evaluate(merged, selector, lex, groups["dev"], prefix, args.batch)
    changed_sel = use_selector(selector, args.selector)
    save_json(args.out / "reference.json", initial)
    config = dict(source=BF16_SHA, pool=POOL_SHA, data=proof, torch=str(torch.__version__),
                  gpu=torch.cuda.get_device_name(), params=sum(p.numel() for p in model.parameters() if p.requires_grad),
                  args={k: str(v) if isinstance(v, Path) else v for k, v in vars(args).items()},
                  tasks={k: [key(t) for t in v] for k, v in groups.items()},
                  sources={p.name: digest(p) for p in [Path(__file__), HERE / "adapt.py", HERE / "radix_model.py",
                                                      HERE / "build_cache.py", HERE / "teacher_data.py",
                                                      HERE.parent / "backbone_model.py"]})
    if args.selector:
        config["selector"] = read_json(args.selector / "best.json")
    save_json(args.out / "config.json", config)
    print("reference", initial["delivery"], "parameters", config["params"], flush=True)
    num = lambda task: math.ceil((len(task.chosen) - 1) / (args.batch * args.stride))
    steps = args.epochs * sum(num(t) for t in groups["train"])
    def rate(i):
        if i < .06 * steps:
            return .15 + .85 * (i + 1) / (.06 * steps)
        return .1 + .9 * .5 * (1.+math.cos(math.pi * (i/steps-.06)/.94))
    sched = torch.optim.lr_scheduler.LambdaLR(opt, rate)
    best = None
    for epoch in range(1, args.epochs + 1):
        losses = []
        for j, k in enumerate(torch.randperm(len(groups["train"])).tolist()):
            task = groups["train"][k]
            data = upload(task, prefix.get(key(task)), lex)
            subset = torch.randperm(len(task.chosen)-1, device="cuda")[:num(task)*args.batch]
            for origins in subset.split(args.batch):
                opt.zero_grad(set_to_none=True)
                starts = origins + data["offset"] + 1
                block = data["input"][origins]
                reference = None
                if args.anchor:
                    with torch.no_grad():
                        reference = original(block, data["context"], starts)[:, 1:]
                h = model(block, data["context"], starts)[:, 1:]
                labels = conditional_labels(data, origins, WIDTH)
                loss = proposal_loss(h, lex[2], labels, selector, TOP, TEMP, args.aux,
                                     reference=reference, anchor=args.anchor)
                loss.backward()
                torch.nn.utils.clip_grad_norm_([*model.delta.parameters(), *model.norms.parameters()], 1.,
                                               error_if_nonfinite=True)
                opt.step()
                sched.step()
                losses.append(loss.item())
                del h, loss
            del data
            if j % 20 == 0:
                print(epoch, j, "loss", round(np.mean(losses), 5), "seconds", round(time.monotonic()-start, 1),
                      "peak MiB", round(torch.cuda.max_memory_allocated()/2**20), flush=True)
        with torch.no_grad():
            weights = model.changes()
            merged.net.load_state_dict(weights, strict=False)
            result = evaluate(merged, selector, lex, groups["dev"], prefix, args.batch)
            result.update(paired_result(result, initial))
            result.update(epoch=epoch, loss=float(np.mean(losses)), seconds=time.monotonic()-start,
                          peak_MiB=torch.cuda.max_memory_allocated()/2**20)
            save_json(args.out / f"epoch-{epoch:02d}.json", result)
            if best is None or best["delivery"] < result["delivery"]:
                payload = {name: tensor.cpu().contiguous() for name, tensor in weights.items()}
                payload.update({k: v.cpu().contiguous() for k, v in changed_sel.items()})
                path = args.out / f"merged-{epoch:02d}.safetensors"
                save_file(payload, path, metadata={"parent": BF16_SHA, "type": "RadixArk-derived"})
                best = dict(epoch=epoch, file=path.name, sha256=digest(path), delivery=result["delivery"],
                            delta=result["delta"], ci=result["ci"])
                del payload
            del weights
        print("end epoch", epoch, result["delivery"], result["delta"], result["ci"]["ci95"], result["wins"],
              "wins", result["seconds"], flush=True)
        if epoch - best["epoch"] >= args.patience or result["ci"]["upper_lt_zero"]:
            break
    save_json(args.out / "best.json", best)
    print("best", best, flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--out", type=Path, default=RUNS / "backbone-01")
    p.add_argument("--selector", type=Path)
    p.add_argument("--long-count", type=int, default=0)
    p.add_argument("--seed", type=int, default=5202)
    p.add_argument("--rank", type=int, default=8)
    p.add_argument("--anchor", type=float, default=.8)
    p.add_argument("--projections", nargs="+", choices=DEFAULT, default=DEFAULT)
    p.add_argument("--freeze-norms", action="store_true")
    p.add_argument("--batch", type=int, default=64)
    p.add_argument("--lr", type=float, default=.00012)
    p.add_argument("--aux", type=float, default=.18)
    p.add_argument("--stride", type=int, default=2)
    p.add_argument("--epochs", type=int, default=5)
    p.add_argument("--patience", type=int, default=2)
    p.add_argument("--no-prefix", action="store_true")
    p.add_argument("--smoke", action="store_true")
    fit(p.parse_args())
