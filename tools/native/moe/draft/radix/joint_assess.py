"""Paired check of exported Q8_0 candidates against the same held-out task trajectories."""
from __future__ import annotations

import argparse
import gc
from pathlib import Path

import torch

from radix_model import (BF16_SHA, Q8, Q8_SHA, RUNS, HERE, digest, gguf, lexical, read_json, read_tensors,
                         require_hash, save_json)
from build_cache import key
from evaluate_q8 import panel, family
from joint_corpus import OUTPUT, SEQUENCES
from joint_fit import sources
from joint_model import SlidingAdapter
from joint_package import FIELD, POLICY
from joint_replay import Sample, WIDTHS, checked_set, measure, paired
from package_radix import validate


def held_out(root, split):
    if split == "panel":
        tasks, prefixes, proof = panel()
        if len(tasks) != 16:
            raise ValueError("incomplete panel")
        return [Sample(key(t), family(t), t, prefixes[key(t)]) for t in tasks], proof
    if split == "blind":
        splits, proof = checked_set(root, {"blind": len(SEQUENCES["blind"])})
        return splits["blind"], proof
    raise ValueError("invalid split")


def verified_package(directory, require_tag):
    info = read_json(directory / "model.json")
    name = "mca-radix-joint-q8_0.gguf" if require_tag else "mca-radix-tuned-q8_0.gguf"
    if (info["source"] != BF16_SHA or info["original_q8"] != Q8_SHA or info["output"] != name
            or not info["modified"]):
        raise ValueError("unknown parent")
    path = directory / name
    require_hash(path, info["sha256"])
    require_hash(directory / "training.json", info["recipe"])
    model = gguf.GGUFReader(path)
    validate(model)
    if require_tag and (model.get_field(FIELD).contents() != POLICY or info["policy"] != POLICY):
        raise ValueError("missing policy")
    return path, info["sha256"]


def compare(result, reference):
    rows, before = result["rows"], reference["rows"]
    groups = sorted({row["category"] for row in rows})
    families = {}
    for category in groups:
        current = [r for r in rows if r["category"] == category]
        baseline = [r for r in before if r["category"] == category]
        families[category] = paired(current, baseline)
    return dict(**paired(rows, before), categories=families,
                by_width_delta=[a - b for a, b in zip(result["by_width"], reference["by_width"], strict=True)])


def run(args):
    torch.set_num_threads(2)
    torch.backends.cuda.matmul.allow_tf32 = False
    models = dict(original=(Q8, Q8_SHA), bb02=verified_package(RUNS / "export-bb02", False),
                  candidate=verified_package(args.candidate, True))
    training = read_json(args.candidate / "training.json")
    require_hash(args.root / "plan.json", training["corpus"])
    if training["scripts"] != sources():
        raise ValueError("training sources changed")
    samples, evidence = held_out(args.root, args.split)
    names = {sample.name for sample in samples}
    if len(names) != len(samples) or any(names.intersection(part) for part in training["tasks"].values()):
        raise ValueError("evaluation task collision")
    args.out.mkdir(parents=True, exist_ok=False)
    print("verified", args.split, len(samples), sum(s.n for s in samples), flush=True)
    lex = lexical([s.task for s in samples])
    reports = {}
    for label, (path, sha) in models.items():
        net, selector = read_tensors(path, sha=sha)
        report = measure(samples, SlidingAdapter(net), selector, lex, args.batch)
        report.update(model=sha, split=args.split, widths=WIDTHS)
        save_json(args.out / (label + ".json"), report)
        reports[label] = report
        del net, selector
        gc.collect()
        torch.cuda.empty_cache()
        print(label, report["delivery"], report["by_width"], flush=True)
    stats = dict(split=args.split, primary="equal task mean conditional tokens per block, widths 5 and 7",
                 notes="Fixed target trajectories. BF16 replay of GGUF tensors; excludes wall-clock and HTP.",
                 evidence=evidence, scripts=dict(sources(), joint_assess=digest(Path(__file__)),
                                                evaluate_q8=digest(HERE / "evaluate_q8.py")),
                 cuda_peak_mib=torch.cuda.max_memory_allocated() / 2**20,
                 config=dict(batch=args.batch, torch=str(torch.__version__), gpu=torch.cuda.get_device_name()),
                 reports={k: digest(args.out / (k + ".json")) for k in models},
                 vs_original=compare(reports["candidate"], reports["original"]),
                 vs_bb02=compare(reports["candidate"], reports["bb02"]))
    save_json(args.out / "paired.json", stats)
    for field in ("vs_original", "vs_bb02"):
        row = stats[field]
        print(field, row["delta"], row["wins"], row["ci"]["ci95"], flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=OUTPUT)
    parser.add_argument("--candidate", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--split", choices=("panel", "blind"), required=True)
    parser.add_argument("--batch", type=int, default=32)
    run(parser.parse_args())
