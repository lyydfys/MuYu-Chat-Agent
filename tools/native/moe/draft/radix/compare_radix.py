"""Run a frozen native Q8_0 A/B on the legacy diagnostic prompts, without opening V4 holdout."""
import argparse
from pathlib import Path

from radix_model import (ROOT, RUNS, Q8, Q8_SHA, BF16_SHA, VOCAB, TARGET_FILES,
                         validate_receipt, read_json, require_hash, digest)
from compare_v4_p2 import fixture, paired, enrich_metrics
from radix_history_data import check_build


def relabel(value):
    if isinstance(value, dict):
        return {k.replace("p2", "original").replace("v3", "tuned"): relabel(v) for k, v in value.items()}
    if isinstance(value, list):
        return [relabel(x) for x in value]
    if isinstance(value, str):
        return value.replace("V3 does not win", "Tuned draft does not win")
    return value


def run(directory, output):
    build = check_build()
    runner = Path(build["runner"]["Path"])
    verified = validate_receipt(ROOT / "verified-target.json")
    target = Path(TARGET_FILES[0]["path"])
    binary, manifest, prompts = fixture(False)
    if len(prompts["prompts"]) != 8:
        raise ValueError("expected eight legacy diagnostic prompts")
    receipt = read_json(directory / "model.json")
    if receipt["source"] != BF16_SHA or receipt["original_q8"] != Q8_SHA:
        raise ValueError("incorrect parent")
    tuned = directory / receipt["output"]
    if tuned.resolve().parent != directory.resolve() or receipt["sha256"] == Q8_SHA:
        raise ValueError("unexpected candidate")
    require_hash(directory / "training.json", receipt["recipe"])
    require_hash(tuned, receipt["sha256"])
    require_hash(Q8, Q8_SHA)
    assets = {"original": Q8, "tuned": tuned}
    plan = [(dict(p2="original", v3="tuned")[which], start, end)
            for which, start, end in paired.execution_plan(8, "alternating")]
    inputs = {k: paired.file_info(p.resolve()) for k, p in {
        **assets, "receipt": directory / "model.json", "recipe": directory / "training.json",
        "driver": Path(__file__), "statistics": Path(paired.__file__), "runner": runner,
        "build": RUNS / "host/build.json", "prompts": binary, "manifest": manifest}.items()}
    freeze = dict(inputs=inputs, plan=plan, target=verified, feature_source="attn_mix", width=paired.WIDTH,
                  seed=paired.SEED, sampling=paired.SAMPLING, limit=paired.LIMIT, context=paired.CONTEXT,
                  threads=paired.THREADS, holdout=False, scope="Windows CPU diagnostics only")
    output.mkdir(parents=True, exist_ok=False)
    paired.write_new_json(output / "freeze.json", freeze)
    runs = []
    rows = {k: [] for k in assets}
    for i, (which, start, end) in enumerate(plan):
        stem = f"{i:02d}-{which}-{start}-{end}"
        native, out, err = [output / (stem + suffix) for suffix in [".jsonl", ".out", ".err"]]
        cmd = paired.runner_argv(runner, "dflash2", target, assets[which], binary, native, start, end)
        print("start", stem, flush=True)
        elapsed = paired.run_native(cmd, out, err)
        lines = err.read_text(encoding="utf8", errors="replace").splitlines()
        if [s.strip() for s in lines if "MCA_V4_FEATURES=" in s] != ["MCA_V4_FEATURES=attn_mix"]:
            raise ValueError("unexpected mixed attention configuration")
        batch = paired.parse_model_rows(native.read_text(encoding="utf8"), "dflash2", list(range(start, end)))
        for row in batch:
            paired.row_metrics(row, expected_kind="dflash2", task=row["task"])
            if max(row["tokens"]) >= VOCAB:
                raise ValueError("token outside full vocabulary")
        rows[which].extend(batch)
        runs.append(dict(argv=cmd, wall_s=elapsed, files=[paired.file_info(p) for p in [native, out, err]]))
        print("completed", stem, round(elapsed, 2), "rounds", [r["rounds"] for r in batch], flush=True)
    analysis = relabel(paired.analyze(rows["original"], rows["tuned"], prompts["families"],
                                     kind_p2="dflash2", kind_v3="dflash2"))
    enrich_metrics(analysis, rows)
    for r, family in zip(analysis["paired"]["per_task"], prompts["families"], strict=True):
        r["family"] = family
    for name, batch in rows.items():
        rounds = sum(row["rounds"] for row in batch)
        analysis["paired"][name]["pooled_ms_per_round"] = {
            k: sum(r[k] for r in batch) * 1000. / rounds
            for k in ("propose", "target", "injection", "sampling_and_rollback", "decode")}
    for item in inputs.values():
        require_hash(Path(item["path"]), item["sha256"])
    if check_build() != build or validate_receipt(ROOT / "verified-target.json") != verified:
        raise ValueError("native build or teacher changed")
    report = dict(format="MCA-RADIX-PAIRED-01", freeze_sha256=digest(output / "freeze.json"),
                  analysis=analysis, runs=runs, completed_utc=paired.utc_now(), scope=freeze["scope"])
    paired.write_new_json(output / "report.json", report)
    print(analysis["verdict"], analysis["paired"]["delivery_bootstrap"]["ci95"],
          analysis["paired"]["speed_bootstrap"]["ci95"], flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--candidate", type=Path, required=True)
    p.add_argument("--out", type=Path, required=True)
    args = p.parse_args()
    run(args.candidate.resolve(), args.out.resolve())
