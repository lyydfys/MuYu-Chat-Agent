"""Evaluate and export independently trained dual-view checkpoints for the existing mobile reader."""
from __future__ import annotations

import argparse
from pathlib import Path
import tempfile
from statistics import mean

import numpy as np
import torch

from compare_features import validate_pair
from dataset import base, hashes, read_json
from export_v4 import TAGS, check_build, export_prefix, inspect_mca, validate_receipt, ROOT
from feature_panel import MODES, PANEL, SEEDS, check_traces, digest, paired, verify_panel
from fit_views import config, source_hashes
from paired_views import score
from prefix_objective import prepare
from verify_mobile import compiled, run as native_run


def verify_files(folder, record, required):
    if set(record) != required or any(Path(k).name != k or digest(folder/k) != v for k, v in record.items()):
        raise ValueError("missing or changed training artifacts")


def validate_inputs(root, manifests, seed):
    name = f"paired-{seed}"
    folder = root / name
    completion = read_json(folder / "training.json")
    init = read_json(folder / "init.json")
    design = config("paired", seed)
    if (completion["format"] != "MCA-V4-TWO-VIEW-COMPLETE-01"
            or init["format"] != "MCA-V4-TWO-VIEW-01" or completion["init"] != digest(folder/"init.json")
            or init["sources"] != source_hashes() or init["parent_checkpoint"] is not None
            or init["seed"] != seed or init["recipe"] != design or init["initialization"] != base.mm.INITIALIZATION_TEXT
            or any(init[k] is not False for k in ("competitor_weights_used", "competitor_trajectories_used",
                                                 "blind_used", "holdout_used"))
            or init["pair_sha256"] != digest(manifests / "paired.json")
            or set(completion["selected"]) != set(MODES)):
        raise ValueError("unverified paired views")
    required = {"init.json", "last.pt", "train.jsonl"} | {m + suffix for m in MODES for suffix in (".pt", ".json")}
    verify_files(folder, completion["artifacts"], required)
    for m in MODES:
        p = manifests / (m + ".json")
        doc = read_json(p)
        if (init["manifests"][m] != digest(p) or doc["completed"] != 4 or doc["feature_source"] != m
                or doc["target"] != validate_receipt(ROOT / "verified-target.json") or doc["code"] != hashes()
                or doc["pair"] != read_json(manifests/"paired.json") or not doc["fresh"]["sampling"]["target_only"]
                or doc["fresh"]["sampling"]["draft_loaded"] or doc["fresh"]["sampling"]["mtp_loaded"]):
            raise ValueError("training cohort or source changed")
    return init, completion


def read_checkpoint(folder, mode, init, receipt):
    expected = receipt["selected"][mode]
    path = folder / (mode+".pt")
    if expected["sha256"] != digest(path):
        raise ValueError("wrong checkpoint hash")
    model, state, ids = base.mm.load_best(path)
    if (state["init"] != receipt["init"] or state["seed"] != init["seed"]
            or state["feature_source"] != mode or state["epoch"] != expected["epoch"]
            or init["shape"] != state["config"] or base.mm.vocab_digest(ids) != init["vocab"]
            or state["architecture"] != base.mm.TRANSITION_ARCH
            or set(state["model"]) != {p["name"] for p in init["initial"]["tensors"]}):
        raise ValueError("weight or view mismatch")
    return model, ids


def export(args, seed, init, receipt, mode):
    folder = args.runs / f"paired-{seed}"
    model, ids = read_checkpoint(folder, mode, init, receipt)
    work = args.out / f"paired-{seed}" / mode
    work.mkdir(exist_ok=False, parents=True)
    checker = check_build(args.host.resolve(), "check_v4.exe")
    with tempfile.TemporaryDirectory(dir=work) as directory:
        staging = Path(directory)
        path = staging / "candidate.mca"
        export_prefix.encode(path, model, ids)
        info = inspect_mca(path, model, ids, TAGS[mode])
        parity = export_prefix.parity(checker, path, model, ids)
        if (parity["distributions"] != 100 or not parity["top_equal"] or parity["rejected"] != 4
                or parity["max_abs"] > 1e-4 or digest(path) != info["file_sha256"]):
            raise ValueError("host parity failure")
        mobile = native_run(compiled(args.mobile), path, mode, 12, staging)
        if "current" not in mobile:
            raise ValueError("production reader missing")
        report = dict(format="MCA-V4-TWO-VIEW-EXPORT-01", tag=TAGS[mode], seed=seed, source=mode,
                      checkpoint=receipt["selected"][mode]["sha256"], init=receipt["init"],
                      selected=receipt["selected"][mode], manifest=init["manifests"][mode],
                      inspection=info, parity=parity, mobile=mobile,
                      training=digest(folder/"training.json"), host=digest(args.host),
                      reader=digest(args.mobile), exporter=digest(Path(__file__)), utc=base.utcnow())
        path.rename(work / path.name)
        base.write_json_new(work/"export.json", report)
    print("export", seed, mode, info["file_sha256"], parity, flush=True)


def contrast(rows):
    if not rows or len({r["seed"] for r in rows}) != len(rows):
        raise ValueError("missing or duplicate seed")
    by_seed, tasks = [], []
    for row in rows:
        control, treatment = row["reference"], row["paired"]
        if not control or len(control) != len(treatment):
            raise ValueError("missing tasks")
        values, names = [], []
        for a, b in zip(control, treatment, strict=True):
            if (a["task"], a["tokens"]) != (b["task"], b["tokens"]) or a["task"] in names:
                raise ValueError("unmatched task")
            names.append(a["task"])
            values.append(b["delivery"]-a["delivery"])
        if tasks and names != tasks:
            raise ValueError("task order differs")
        tasks = names
        by_seed.append(values)
    delta = paired.bootstrap_ci([mean(unit) for unit in zip(*by_seed, strict=True)])
    return dict(delta=delta, seed_differences=list(map(mean, by_seed)),
                improved=delta["lower_gt_zero"] and all(mean(x) > 0 for x in by_seed))


def compare(args, records):
    panel = verify_panel(args.panel, args.host, args.mixed)
    proof = check_traces(args.panel, panel)
    if proof != read_json(args.panel / "traces.json"):
        raise ValueError("panel changed")
    raw = {m: base.read(args.panel / (m + ".bin"), "panel") for m in MODES}
    if any(len(v) != len(PANEL) for v in raw.values()):
        raise ValueError("incomplete panel")
    rows = []
    for seed, (init, receipt) in records.items():
        ref = [args.reference / f"{m}-{seed}" for m in MODES]
        baseline_init, *_ = validate_pair(*ref, args.manifests, seed)
        if baseline_init != init["initial"]["digest_sha256"]:
            raise ValueError("unmatched initial parameters")
        row = {"seed": seed, "init": receipt["init"]}
        for mode, src in zip(MODES, ref, strict=True):
            a, state, labels = base.mm.load_best(src / "best.pt")
            b, ids = read_checkpoint(args.runs / f"paired-{seed}", mode, init, receipt)
            if not np.array_equal(labels, ids) or state["feature_source"] != mode:
                raise ValueError("baseline vocab or feature drift")
            mapping = np.full(248320, -1, dtype="<i4")
            mapping[ids] = np.arange(len(ids), dtype="<i4")
            items = [prepare(t, mapping, len(ids), args.device) for t in raw[mode]]
            row[mode] = dict(reference=score(a.to(args.device), items)["tasks"],
                             paired=score(b.to(args.device), items)["tasks"],
                             checkpoints=[digest(src / "best.pt"), receipt["selected"][mode]["sha256"]])
            del items, a, b, state
        rows.append(row)
    summary = {}
    for m in MODES:
        inputs = [dict(seed=r["seed"], **r[m]) for r in rows]
        summary[m] = contrast(inputs)
        summary[m]["means"] = {k: mean(t["delivery"] for r in inputs for t in r[k])
                               for k in ("reference", "paired")}
        print(m, summary[m]["means"], summary[m]["delta"]["ci95"], flush=True)
    report = dict(format="MCA-V4-TWO-VIEW-PANEL-01", panel=proof, rows=rows, summary=summary,
                  registered_seeds=list(records)==SEEDS, evaluator=digest(Path(__file__)),
                  scope="Exploratory top64 replay, not a phone benchmark or a P2 test. No selection on this panel.")
    base.write_json_new(args.out / "panel.json", report)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("action", choices=["export", "panel"])
    for name in ("runs", "manifests", "host", "out"):
        p.add_argument("--"+name, type=Path, required=True)
    for name in ("mobile", "reference", "panel", "mixed"):
        p.add_argument("--"+name, type=Path)
    p.add_argument("--seeds", type=int, nargs="+", default=SEEDS)
    p.add_argument("--device", choices=["cpu", "cuda"], default="cpu")
    args = p.parse_args()
    if not set(args.seeds) <= set(SEEDS) or len(set(args.seeds)) != len(args.seeds):
        p.error("unregistered or duplicate seeds")
    torch.set_num_threads(2)
    data = {s: validate_inputs(args.runs, args.manifests, s) for s in args.seeds}
    if args.action == "export":
        if not args.mobile:
            p.error("provide the mobile parity build")
        for s, (meta, run) in data.items():
            for feature in MODES:
                export(args, s, meta, run, feature)
    else:
        if not all((args.reference, args.panel, args.mixed)):
            p.error("provide panel, reference and mixed")
        compare(args, data)
