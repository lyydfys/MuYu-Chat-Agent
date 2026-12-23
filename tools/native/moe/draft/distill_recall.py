"""Fit and freeze an R02 residual at the post-recall 16-way sampling boundary."""
import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import platform

import numpy as np
import scipy

from calibrate import digest, require
import distill_rejection as fit
import recall_model
import recall_trace as rt
import reranker as rr


def split(rows):
    require(np.array_equal(np.unique(rows["task"]), np.arange(8)) and
            (rows["width"] == 5).all(), "expected four train and four dev groups only")
    data = {}
    for name in ("train", "dev"):
        group = rows[np.isin(rows["task"], list(rt.SPLITS[name]))]
        data[name] = group, rr.inputs(group)
    return data


def train(source, rows, teacher, model, output):
    report = output.with_suffix(".json")
    require(not output.exists() and not report.exists(), "choose an unused model and card path")
    require(digest(rt.FIXTURE) == rt.FIXTURE_HASH and digest(source) == rr.BASE and
            digest(model) == "4f2bd3ea5f885dcc31ee710328ed816ccd76bccc3116a30a141d9e3cd613f1a6",
            "fixture or model changed")
    records = rt.read(rows)
    data = split(records)
    check = rt.verify_weights(records, source)
    config = fit.CONFIG
    runs = [fit.fit(data["train"], data["dev"], seed, first, lr, ce)
            for ce in config["ce_weights"] for lr in config["learning_rates"]
            for first in config["first_weights"] for seed in config["seeds"]]
    selected = max(runs, key=lambda run: run["selection_score"])
    params = rr.decode(selected["encoded"], version="R02")
    scores = {name: dict(w01=fit.evaluate(group), distilled=fit.evaluate(group, params),
                         fixed_pool=rt.fixed_pool(group[0])) for name, group in data.items()}
    digest_out = recall_model.export(source, output, selected["encoded"])
    card = dict(version="W01+R02", base=rr.BASE, w01=digest(model), sha256=digest_out,
                frozen_utc=datetime.now(timezone.utc).isoformat(), parameters=rr.PARAMS,
                original_license_metadata="Apache-2.0",
                source="fengerhu1/Qwen4-35B-A3B-gguf-hexagon-q2k", fixtures=rt.FIXTURE_HASH,
                split={k: list(v) for k, v in rt.SPLITS.items()}, traces=digest(rows),
                teacher=digest(teacher), fixed_prefix=scores, config=config, selected=selected,
                inference_seed=42, width=5, independent_output_limit=128, candidates=runs,
                independent_replay=check, python=platform.python_version(),
                numpy=np.__version__, scipy=scipy.__version__,
                code_sha256={p.name: digest(p) for p in map(Path, (
                    __file__, fit.__file__, rt.__file__, rr.__file__, recall_model.__file__))})
    with report.open("x", encoding="utf-8") as stream:
        json.dump(card, stream, allow_nan=False, indent=2)
    print(json.dumps(dict(sha256=digest_out, replay=check, selected={
        k: v for k, v in selected.items() if k not in ("curve", "encoded")},
        dev={k: scores["dev"][k]["overlap"] for k in ("w01", "distilled")}), indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("source", "rows", "teacher", "model", "output"):
        parser.add_argument(name, type=Path)
    train(**vars(parser.parse_args()))
