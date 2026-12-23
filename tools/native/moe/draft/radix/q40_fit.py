"""Train mobile Q4_0 scales on pinned HEXQ2K traces. No device access or blind scoring."""
from __future__ import annotations

import argparse
from pathlib import Path
import re

from safetensors.torch import save_file, load_file
import torch

from radix_model import (BF16_SHA, Q8, Q8_SHA, POOL_SHA, TARGET_FILES, HERE, read_tensors,
                         digest, lexical, save_json, read_json, require_hash)
from joint_model import SlidingAdapter
from joint_fit import optimize, row_ids, schedule, sources, steps_for
from joint_corpus import OUTPUT, entries
from joint_replay import WIDTHS, checked_set, measure, paired
from teacher_data import metadata, check_questions
from q40_model import PILOT_RECIPE, PILOT_SHA, original_q40, trainable, packed_state

PROHIBITED = re.compile(r"pelican|bicycl|tricycl|cyclist|\bbike\b|鹈鹕|自行车|单车|脚踏车|<\|", re.I)


def checked_split(root):
    """Revalidate the pilot split, including the exclusion of evaluation-only prompts."""
    require_hash(root / "pilot/config.json", PILOT_RECIPE)
    pilot = read_json(root / "pilot/config.json")
    split, receipts = checked_set(root, dict(train=1, dev=0))
    tasks = {g: {s.name: s.n for s in ss} for g, ss in split.items()}
    if tasks != pilot["tasks"] or receipts != pilot["receipts"] or digest(root / "plan.json") != pilot["corpus"]:
        raise ValueError("pilot split or immutable trace receipts changed")
    texts = metadata()
    texts.update({k + "-000": v for k, v in check_questions().items()})
    texts.update({k: row["text"] for k, row in entries().items() if row["group"] == "train"})
    for group in tasks.values():
        for name in group:
            if name not in texts or PROHIBITED.search(texts[name]):
                raise ValueError("unauthorized fixture " + name)
    return split, dict(tasks=tasks, receipts=receipts, corpus=pilot["corpus"])


def script_hashes():
    return {**sources(), **{k: digest(HERE / (k + ".py")) for k in (
        "q40_blocks", "q40_model", "q40_fit", "package_radix")}}


def controls(dev, lex, args):
    print("original GGML Q4_0", flush=True)
    model, selector = original_q40()
    base = measure(dev, model, selector, lex, args.batch)
    save_json(args.out / "original-q4_0.json", base)
    del model, selector
    torch.cuda.empty_cache()
    print("canonical Q4_0", base["delivery"], "loading original Q8_0", flush=True)
    model, selector = read_tensors(Q8)
    q8 = measure(dev, SlidingAdapter(model), selector, lex, args.batch)
    save_json(args.out / "original-q8_0.json", q8)
    print("original Q8_0", q8["delivery"], flush=True)
    return base, q8


def scale_groups(trunk, selector, args):
    return [dict(params=list(trunk.delta.parameters()), lr=args.lr),
            dict(params=list(selector.gate.parameters()), lr=args.gate_lr),
            dict(params=list(selector.rows.parameters()), lr=args.row_lr)]


def snapshot(trunk, selector, out):
    state = {name: p.detach().cpu() for name, p in torch.nn.ModuleList(
        [trunk, selector]).named_parameters() if p.requires_grad}
    save_file(state, out, metadata={"source": BF16_SHA, "specialization": PILOT_SHA})


def restore(trunk, selector, path):
    state = load_file(path)
    with torch.no_grad():
        for name, p in torch.nn.ModuleList([trunk, selector]).named_parameters():
            if p.requires_grad:
                p.copy_(state.pop(name))
        if state:
            raise ValueError("unexpected parameters in scale checkpoint")


def optimize_scales(args, split, nets, lex, groups, steps, base, q8):
    trunk, selector = nets[:2]
    initial = measure(split["dev"], trunk, selector, lex, args.batch)
    save_json(args.out / "specialized-init.json", initial)
    print("calibrated BF16 pilot", initial["delivery"], flush=True)
    params = [p for g in groups for p in g["params"]]
    optimizer = torch.optim.AdamW(groups, weight_decay=0., fused=True)
    lr = torch.optim.lr_scheduler.LambdaLR(optimizer, lambda i: schedule(i, steps * args.epochs))
    best = None
    for epoch in range(1, args.epochs + 1):
        loss = optimize(nets, lex, split["train"], optimizer, lr, params, args)
        current = measure(split["dev"], trunk, selector, lex, args.batch)
        current["epoch"], current["loss"] = epoch, loss
        for name, before in (("original_q40", base), ("original_q80", q8), ("calibrated", initial)):
            current[name] = paired(current["rows"], before["rows"])
        current["score"] = current["calibrated"]["delta"] + .35 * current["calibrated"]["late_delta"]
        save_json(args.out / f"epoch-{epoch:02d}.json", current)
        print(epoch, "dev", current["delivery"], "late", current["late"],
              "gain vs init", current["calibrated"]["delta"], flush=True)
        if best is None or current["score"] > best["score"]:
            path = args.out / f"scales-{epoch:02d}.safetensors"
            snapshot(trunk, selector, path)
            best = {k: v for k, v in current.items() if k != "rows"}
            best.update(scales=path.name, scale_sha256=digest(path))
        if epoch - best["epoch"] >= 2:
            break
    if best["score"] <= 0 or best["original_q40"]["delta"] <= 0:
        raise ValueError("training did not improve the predeclared development criterion")
    require_hash(args.out / best["scales"], best["scale_sha256"])
    restore(trunk, selector, args.out / best["scales"])
    payload = args.out / "blocks.safetensors"
    save_file(packed_state(trunk, selector), payload, metadata={"source": BF16_SHA, "specialization": PILOT_SHA})
    best.update(file=payload.name, sha256=digest(payload), peak_mib=torch.cuda.max_memory_allocated() / 2**20)
    save_json(args.out / "best.json", best)
    print("selected", best["epoch"], best["delivery"], best["sha256"], flush=True)


def train(args):
    if min(args.stride, args.short_stride, args.batch, args.epochs, args.lr, args.gate_lr, args.row_lr) <= 0:
        raise ValueError("invalid configuration")
    torch.manual_seed(args.seed)
    torch.set_num_threads(2)
    torch.backends.cuda.matmul.allow_tf32 = False
    args.out.mkdir(exist_ok=False, parents=True)
    print("checking pinned receipts and split", flush=True)
    split, evidence = checked_split(args.root)
    rows = row_ids(split["train"], 8)
    steps = sum(steps_for(s, args) for s in split["train"])
    print("train, dev, frequent rows, batches", len(split["train"]), len(split["dev"]), len(rows), steps, flush=True)
    lex = lexical([s.task for s in split["train"] + split["dev"]])
    base, q8 = controls(split["dev"], lex, args)
    torch.cuda.empty_cache()
    nets = trainable(args.root / "pilot", rows)
    groups = scale_groups(*nets[:2], args)
    config = dict(source=BF16_SHA, original_q8=Q8_SHA, parent_update=PILOT_SHA, pilot_recipe=PILOT_RECIPE,
                  pool=POOL_SHA, target=TARGET_FILES, **evidence, scripts=script_hashes(), widths=WIDTHS,
                  args={k: str(v) if isinstance(v, Path) else v for k, v in vars(args).items()},
                  gpu=torch.cuda.get_device_name(), torch=str(torch.__version__), cuda=torch.version.cuda,
                  params=sum(p.numel() for g in groups for p in g["params"]), rows=len(rows), batches_per_epoch=steps,
                  criterion="dev task mean delta plus 0.35 x delta after 1024 generated positions vs calibrated pilot",
                  evaluation="Frozen-trace proposal delivery estimate at widths 5 and 7, not throughput.")
    save_json(args.out / "config.json", config)
    print("trainable block scales", config["params"], flush=True)
    optimize_scales(args, split, nets, lex, groups, steps, base, q8)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--root", type=Path, default=OUTPUT)
    p.add_argument("--out", required=True, type=Path)
    p.add_argument("--seed", type=int, default=52801)
    p.add_argument("--batch", type=int, default=48)
    p.add_argument("--stride", type=int, default=4)
    p.add_argument("--short-stride", type=int, default=8)
    p.add_argument("--epochs", type=int, default=4)
    p.add_argument("--lr", type=float, default=.00125)
    p.add_argument("--gate-lr", type=float, default=.001)
    p.add_argument("--row-lr", type=float, default=.003)
    p.add_argument("--anchor", type=float, default=.85)
    p.add_argument("--aux", type=float, default=.085)
    train(p.parse_args())

