"""Compare two frozen DFlash2 rejection runs and replay the residual on common inputs."""
import argparse
from datetime import datetime, timezone
import json
from pathlib import Path

import numpy as np
from scipy.special import softmax

from calibrate import TEMP, digest, require
from distill_rejection import PLAN, VERSION, evaluate
import rejection_trace as trace
import reranker as rr


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def freeze_candidate(model, teacher, holdout_sha, output, width, limit):
    """Bind a candidate and predeclared evaluation to a digest only, before opening holdout."""
    report = model.with_suffix(".json")
    card = read_json(report)
    require(digest(model) == card["output_sha256"] and card["encoding"] == VERSION and
            card["base_sha256"] == rr.BASE and card["plan_sha256"] == digest(PLAN),
            "invalid candidate")
    require(len(holdout_sha) == 64 and all(c in "0123456789abcdef" for c in holdout_sha.lower())
            and width in (3, 5) and 8 <= limit <= 512, "invalid evaluation configuration")
    selected = card["candidates"][card["selected_index"]]
    dev = card["fixed_prefix"]["dev"]
    frozen = dict(time_utc=datetime.now(timezone.utc).isoformat(), variant=VERSION,
                  sha256=card["output_sha256"], base=rr.BASE, model_card=digest(report),
                  holdout_sha=holdout_sha.lower(), seed=selected["seed"], lr=selected["lr"],
                  first_weight=selected["first_weight"], ce=selected["ce_weight"],
                  epochs=selected["selected_epoch"], dev_base=dev["base"]["overlap"],
                  dev_candidate=dev["candidate"]["overlap"], sampling_seed=42, width=width,
                  limit=limit, teacher=digest(teacher))
    with output.open("x", encoding="utf-8") as stream:
        json.dump(frozen, stream, indent=2, allow_nan=False)


def load_run(path, fixture, expected, frozen):
    run = read_json(path.with_suffix(".json"))
    require(digest(path) == run["trace_sha256"] and digest(fixture) == run["fixture_sha256"] and
            expected == run["draft_sha256"] and frozen["teacher"].lower() == run["teacher_sha256"] and
            all(run[k] == frozen[k] for k in ("width", "limit")),
            "trace, fixture, executable or sampling configuration changed")
    rows = trace.read(path)
    require((rows["width"] == frozen["width"]).all() and
            np.array_equal(np.unique(rows["task"]), np.arange(12)), "incomplete paired evaluation")
    tasks = {i: trace.metrics(rows[rows["task"] == i]) for i in range(12)}
    for value in tasks.values():
        require(value["delivered"] <= frozen["limit"] and
                (value["eog_blocks"] or value["delivered"] >= frozen["limit"] - frozen["width"]),
                "unexpected truncation")
    return rows, dict(tasks=tasks, pooled=trace.metrics(rows), trace_sha256=run["trace_sha256"],
                      by_step=step_summary(rows))


def step_summary(rows):
    """Separate conditional acceptance among reached proposals from whole-block survival."""
    blocks = rows[rows["step"] == 0]
    result = []
    for step in range(int(blocks[0]["width"])):
        reached = rows[rows["step"] == step]
        accepted = int(np.sum(blocks["accepted"] > step))
        require(accepted <= len(reached), "accepted an unreached position")
        result.append(dict(position=step + 1, reached=len(reached), accepted=accepted,
                           conditional=accepted / len(reached) if len(reached) else None,
                           survival=accepted / len(blocks),
                           calculated_unreached=len(blocks) - len(reached)))
    return result


def paired_summary(base, candidate, fields, groups):
    """Family-stratified, paired task bootstrap. The 12-task sample is exploratory."""
    require(set(base) == set(candidate) == set(range(len(groups))), "unpaired tasks")
    rng = np.random.default_rng(42)
    strata = [[i for i, row in enumerate(groups) if row["family"] == family] for family in trace.FAMILIES]
    require(all(len(subset) == 2 for subset in strata), "unbalanced groups")
    sample = np.column_stack([rng.choice(subset, size=(10000, len(subset))) for subset in strata])
    result = {}
    for field in fields:
        x, y = [np.array([data[i][field] for i in range(len(groups))]) for data in (base, candidate)]
        diff = y - x
        result[field] = dict(base=float(x.mean()), candidate=float(y.mean()), delta=float(diff.mean()),
                             positive=int((diff > 0).sum()), negative=int((diff < 0).sum()),
                             tie=int((diff == 0).sum()),
                             paired_bootstrap_95=np.quantile(diff[sample].mean(1), [.025, .975]).tolist())
    return result


def compare_native(base, candidate, features, weights):
    # A block at the same output offset can have different history or lattice
    # after an earlier rejection. Restrict numerical checks to identical inputs.
    def key(row):
        return row["task"], row["base"], row["step"], row["prefix"].tobytes()
    positions = {key(row): i for i, row in enumerate(candidate)}
    require(len(positions) == len(candidate), "ambiguous position")
    pairs = [(i, positions[key(row)]) for i, row in enumerate(base) if key(row) in positions]
    require(pairs, "no common prefixes")
    i, j = np.array(pairs).T
    match = np.ones(len(i), dtype=bool)
    for field in ("tokens", "unary", "gate"):
        match &= np.all(base[field][i] == candidate[field][j], axis=1)
    i, j = i[match], j[match]
    require(len(i) > 0, "no identical lattices")
    scores = rr.predict(features[i], base["score"][i], weights)
    q = softmax(scores / TEMP, axis=1)
    max_error = float(abs(q - candidate["q"][j]).max())
    max_score_error = float(abs(scores - candidate["score"][j]).max())
    require(max_error <= 1.e-5 and max_score_error <= 1.e-5, "native/NumPy residual mismatch")
    return dict(prefix_pairs=len(pairs), identical_inputs=len(i), max_q_error=max_error,
                max_score_error=max_score_error, changed_q_rows=int(np.sum(np.any(
                    abs(base["q"][i] - candidate["q"][j]) > 1.e-5, axis=1))),
                by_position=np.bincount(base["step"][i], minlength=int(base["width"][0])).tolist())


def score(freeze, model, holdout, fixture, base, candidate, output):
    frozen = read_json(freeze)
    report = model.with_suffix(".json")
    card = read_json(report)
    require(digest(model) == frozen["sha256"].lower() == card["output_sha256"] and
            digest(report) == frozen["model_card"].lower() and card["base_sha256"] == rr.BASE and
            card["encoding"] == VERSION and frozen["sampling_seed"] == 42 and
            card["plan_sha256"] == digest(PLAN), "unexpected model or split")
    weights = rr.decode(card["candidates"][card["selected_index"]]["encoded"], version=VERSION)
    expected = trace.fixtures(holdout, frozen["holdout_sha"])
    groups = [row for row, _ in expected]
    require(fixture.read_bytes() == "".join(text + "\n" for _, text in expected).encode() and
            {row["fingerprint"] for row in groups}.isdisjoint(
                row["fingerprint"] for row, _ in trace.fixtures(PLAN)), "unexpected or repeated fixtures")
    a, sa = load_run(base, fixture, rr.BASE, frozen)
    b, sb = load_run(candidate, fixture, card["output_sha256"], frozen)
    x = rr.inputs(a)
    fixed_a = evaluate((a, x))
    fixed_b = evaluate((a, x), weights)
    fields = ("overlap", "first_overlap", "coverage")
    summary = dict(freeze=frozen, groups=groups, seed=42, bootstrap_resamples=10000,
                   fixture_sha256=digest(fixture), native_check=compare_native(a, b, x, weights),
                   actual=dict(base=sa, candidate=sb, task_equal=paired_summary(
                       sa["tasks"], sb["tasks"], fields + ("mean_accepted", "delivered_per_block"), groups)),
                   fixed_prefix=dict(base=fixed_a, candidate=fixed_b, task_equal=paired_summary(
                       fixed_a["tasks"], fixed_b["tasks"], fields, groups)))
    with output.open("x", encoding="utf-8") as stream:
        json.dump(summary, stream, indent=2, allow_nan=False)
    print(json.dumps(dict(native_check=summary["native_check"], actual=summary["actual"]["task_equal"],
                          fixed_prefix=summary["fixed_prefix"]["task_equal"]), indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest="action", required=True)
    select = actions.add_parser("freeze")
    select.add_argument("model", type=Path)
    select.add_argument("teacher", type=Path)
    select.add_argument("holdout_sha")
    select.add_argument("output", type=Path)
    select.add_argument("--width", type=int, default=5)
    select.add_argument("--limit", type=int, default=64)
    compare = actions.add_parser("compare")
    for name in ("freeze", "model", "holdout", "fixture", "base", "candidate", "output"):
        compare.add_argument(name, type=Path)
    options = vars(parser.parse_args())
    action = options.pop("action")
    (freeze_candidate if action == "freeze" else score)(**options)
