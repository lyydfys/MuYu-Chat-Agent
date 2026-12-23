"""Audit complete W01 holdout runs using a frozen student and an optional 32-D retrieval diagnostic."""
import argparse
import json
from pathlib import Path
import re

import numpy as np

from calibrate import digest, require
import distill_rejection as dr
import recall_projection as projection
import recall_trace as rt
import reranker as rr
from score_rejection import step_summary


def logged_tasks(path):
    lines = path.with_suffix(".out").read_text(encoding="utf-8")
    pattern = r"task=(\d+) rows=(\d+) rounds=(\d+) accepted=(\d+) width=(\d+) delivered=(\d+)"
    return {int(row[0]): tuple(map(int, row[1:])) for row in re.findall(pattern, lines)}


def check_run(path, rows, limit, wide, student):
    ids = list(rt.SPLITS["holdout"])
    log = logged_tasks(path)
    require(np.array_equal(np.unique(rows["task"]), ids) and sorted(log) == ids and
            (rows["width"] == 5).all(), "expected complete five-position holdout")
    err = path.with_suffix(".err").read_text(encoding="utf-8", errors="replace")
    require(err.count("enabled MCA draft recall W01 top64 to 16") == (len(ids) if wide else 0) and
            err.count("enabled MCA draft reranker R02 positions=5") == (len(ids) if student else 0),
            "wrong CPU selector or residual mode")
    entries = {}
    for i in ids:
        data = rows[rows["task"] == i]
        summary = rt.actual(data)
        n = summary["delivered"]
        blocks = data[data["step"] == 0]
        expected = len(data), len(blocks), int(blocks["accepted"].sum()), 5, n
        require(log[i] == expected and n <= limit and (summary["eog_blocks"] or n >= limit - 5),
                "inconsistent task counters or premature truncation")
        entries[i] = summary
    return dict(pooled=rt.actual(rows), by_task=entries, by_step=step_summary(rows),
                equal_task={name: float(np.mean([entry[name] for entry in entries.values()]))
                            for name in ("total_per_verification", "overlap", "mean_accepted", "coverage")},
                trace_sha256=digest(path), stdout_sha256=digest(path.with_suffix(".out")),
                stderr_sha256=digest(path.with_suffix(".err")))


def audit(source, teacher, model, card_sha, baseline, wide, student, output, diagnostic=None):
    card_path = model.with_suffix(".json")
    require(digest(card_path) == card_sha.lower(), "student card changed after freeze")
    card = json.loads(card_path.read_text(encoding="utf-8"))
    require(digest(source) == card["base"] == rr.BASE and digest(model) == card["sha256"] and
            digest(rt.FIXTURE) == card["fixtures"] == rt.FIXTURE_HASH and digest(teacher) == card["teacher"] and
            card["split"]["holdout"] == list(rt.SPLITS["holdout"]), "inconsistent model or fixtures")
    params = rr.decode(card["selected"]["encoded"], version="R02")
    base, w01, fitted = rt.tr.read(baseline), rt.read(wide), rt.read(student, params)
    result = dict(teacher=card["teacher"], student=card["sha256"], w01=card["w01"],
                  card_sha256=card_sha.lower(), fixtures=rt.FIXTURE_HASH,
                  seed=card["inference_seed"], limit=card["independent_output_limit"])
    for key, path, data in (("code_v2", baseline, base), ("w01", wide, w01), ("w01_r02", student, fitted)):
        entry = check_run(path, data, result["limit"], key != "code_v2", key == "w01_r02")
        if key != "code_v2":
            entry["weight_check"] = rt.verify_weights(data, source)
        result[key] = entry
    for i in rt.SPLITS["holdout"]:
        first = [a["prefix"][a["task"] == i][0] for a in (base, w01, fitted)]
        require(np.array_equal(first[0], first[1]) and np.array_equal(first[0], first[2]), "wrong prompt")
    group = (w01, rr.inputs(w01))
    result["w01_fixed_prefix"] = dict(pool=rt.fixed_pool(w01), w01=dr.evaluate(group),
                                      w01_r02=dr.evaluate(group, params))
    if diagnostic:
        config = json.loads(diagnostic.read_text(encoding="utf-8"))
        npz = diagnostic.with_suffix(".npz")
        require(config["v4_sha256"] == card["traces"] and config["head_sha256"] == digest(npz),
                "unfrozen retrieval head")
        with np.load(npz, allow_pickle=False) as factors:
            mapping = np.memmap(source, mode="r", dtype="<i8", offset=297431264, shape=(32768,))
            result["projection_bound"] = projection.evaluate(w01, mapping, factors["basis"], factors["head"])
    with output.open("x", encoding="utf-8") as stream:
        json.dump(result, stream, indent=2, allow_nan=False)
    print(json.dumps({k: result[k]["pooled"] for k in ("code_v2", "w01", "w01_r02")}, indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("source", "teacher", "model"):
        parser.add_argument(name, type=Path)
    parser.add_argument("card_sha")
    for name in ("baseline", "wide", "student", "output"):
        parser.add_argument(name, type=Path)
    parser.add_argument("--diagnostic", type=Path)
    audit(**vars(parser.parse_args()))
