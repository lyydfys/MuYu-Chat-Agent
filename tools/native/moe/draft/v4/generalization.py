"""Compare train and development delivery without reading a blind continuation."""
from __future__ import annotations

import argparse
from pathlib import Path

import torch
import numpy as np

from dataset import Corpus, base, read_json, digest
from diagnostics import row_stats, top_mass, summarize
from prefix_objective import predict


@torch.no_grad()
def measure(args):
    torch.set_num_threads(2)
    records = []
    corpus = None
    for folder in args.runs:
        doc = read_json(folder / "training.json")
        cfg = read_json(folder / "recipe.json")
        if (doc["recipe"] != cfg or doc["manifest_sha256"] != digest(args.manifest)
                or any(Path(k).name != k or digest(folder / k) != v for k, v in doc["artifacts"].items())
                or doc["format"] not in ("MCA-V4-COMPLETE-01", "MCA-V4-GRAMMAR-COMPLETE-01")):
            raise ValueError("source drift")
        if corpus is None:
            corpus = Corpus(args.manifest, cfg)
        model, state, ids = base.mm.load_best(folder / "best.pt")
        if (not np.array_equal(ids, corpus.ids) or state["feature_source"] != corpus.source
                or state["seed"] != doc["seed"] or state["epoch"] != doc["selected_epoch"]):
            raise ValueError("feature, seed or vocabulary mismatch")
        row = dict(run=folder.name, checkpoint=digest(folder / "best.pt"), train={}, dev={})
        model.eval().to(args.device)
        for split, tasks in corpus.splits.items():
            values = []
            for task in tasks:
                example = corpus.example(task, args.device)
                _, copies, q, *_ = predict(model, example)
                values.append(row_stats(example, top_mass(q, 64)))
                values[-1]["copy_mean"] = float(1 - copies[0, :, -1].mean())
                del example, copies, q
            row[split] = dict(summary=summarize(values), tasks=values)
            report = row[split]["summary"]
            print(folder.name, split, {k: round(report[k], 5) for k in
                  ("delivery", "first_survival", "recall_1", "recall_16", "copy_mean")}, flush=True)
        if abs(row["dev"]["summary"]["delivery"]-read_json(folder / "dev.json")["summary"]["delivery_top64"]) > 1e-4:
            raise ValueError("training replay discrepancy")
        records.append(row)
    base.write_json_new(args.out, dict(format="MCA-V4-GAP-01", runs=records, code=digest(Path(__file__)),
                                       manifest=digest(args.manifest), scope="train and dev, capped top64"))


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--manifest", type=Path, required=True)
    p.add_argument("--runs", nargs="+", type=Path, required=True)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--device", choices=["cuda", "cpu"], default="cuda")
    measure(p.parse_args())
