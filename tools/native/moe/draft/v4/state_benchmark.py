"""Measure corrected feedback against the actual Qwen4 MTP path on the host."""
from __future__ import annotations

import argparse
import subprocess
from pathlib import Path

from compare_v4_p2 import check_build, enrich_metrics, fixture, rename_results
from state_data import ROOT, TARGET_FILES, digest, load, paired, validate_receipt, verified_exe


def inputs(args):
    native = verified_exe(args.build, "state_contest")
    original = check_build(args.host.resolve(), "contest_v4.exe")
    prompts, prompt_doc, cohort = fixture(False)
    pin = dict(target=validate_receipt(ROOT / "verified-target.json"),
               binary=paired.file_info(prompts), prompts=paired.file_info(prompt_doc),
               executable=paired.file_info(native), original=paired.file_info(original),
               build=paired.file_info(args.build), host=paired.file_info(args.host),
               sampling=paired.SAMPLING, width=paired.WIDTH, context=paired.CONTEXT, threads=paired.THREADS,
               runner=paired.file_info(Path(__file__)), analysis=paired.file_info(Path(paired.__file__)))
    return native, original, prompts, cohort, pin


def run_block(runner, kind, file, prompts, folder, name, begin, end, limit=192, cancel=-1):
    native, stdout, stderr = [folder / (name + ext) for ext in (".jsonl", ".out", ".err")]
    cmd = paired.runner_argv(runner, kind, Path(TARGET_FILES[0]["path"]), file, prompts, native, begin, end)
    cmd[7], cmd[11] = str(limit), str(cancel)
    print("start", name, paired.utc_now(), flush=True)
    if cancel >= 0:
        with stdout.open("xb") as out, stderr.open("xb") as err:
            proc = subprocess.run(cmd, stdout=out, stderr=err, timeout=1800)
        if proc.returncode != 130 or native.stat().st_size != 0:
            raise ValueError("cancellation failed")
        return [], dict(argv=cmd, code=130, outputs=[paired.file_info(p) for p in (native, stdout, stderr)])
    elapsed = paired.run_native(cmd, stdout, stderr)
    rows = paired.parse_model_rows(native.read_text(encoding="utf8"), kind, list(range(begin, end)))
    for row in rows:
        if (row["limit"] != limit or row["kind"] != kind or row["seed"] != 42 or row["width"] != 5
                or min(row["tokens"]) < 0 or max(row["tokens"]) >= 248320
                or row["generated"] != len(row["tokens"])
                or row["rounds"] != sum(row["hist"]) or row["generated"] != 1+row["rounds"]+row["accepted"]-row["eog"]
                or (row["generated"] != limit and not row["eog"])):
            raise ValueError("bad native accounting")
        if limit == paired.LIMIT:
            paired.row_metrics(row, expected_kind=kind, task=row["task"])
    print("complete", name, round(elapsed, 2), flush=True)
    return rows, dict(argv=cmd, wall_s=elapsed, outputs=[paired.file_info(p) for p in (native, stdout, stderr)])


def smoke(args):
    native, original, prompts, _, pin = inputs(args)
    folder = args.out.resolve()
    folder.mkdir(exist_ok=False, parents=True)
    paired.write_new_json(folder / "freeze.json", pin)
    first, base = run_block(original, "mtp", "-", prompts, folder, "original", 0, 2, 64)
    second, bypass = run_block(native, "mtp", "-", prompts, folder, "bypass", 0, 2, 64)
    results = []
    for a, b in zip(first, second, strict=True):
        common = next((i for i, (x, y) in enumerate(zip(a["tokens"], b["tokens"])) if x != y),
                      min(a["generated"], b["generated"]))
        results.append(dict(task=a["task"], common=common, identical=a["tokens"] == b["tokens"],
                           histogram_match=a["hist"] == b["hist"], original_rounds=a["rounds"], bypass_rounds=b["rounds"]))
    _, cancellation = run_block(native, "mtp", "-", prompts, folder, "cancel", 0, 1, 32, 1)
    if inputs(args)[-1] != pin:
        raise ValueError("inputs changed")
    report = dict(format="MCA-STATE-SMOKE-01", freeze=digest(folder / "freeze.json"), comparisons=results,
                  runs=[base, bypass, cancellation], cancellation="PASS")
    paired.write_new_json(folder / "result.json", report)
    print(results)
    if any(not (r["identical"] and r["histogram_match"]) for r in results):
        raise ValueError("review original versus bypass before benchmarking")


def checked_adapter(path, build):
    if path.name != "adapter.bin":
        raise ValueError("unrecognized weight file")
    folder = path.parent
    card = load(folder / "training.json")
    init = load(folder / "init.json")
    if (card["format"] != "MCA-STATE-COMPLETE-01" or init["format"] != "MCA-STATE-TRAIN-01"
            or init["competitor_weights"] or init["competitor_trajectories"] or init["holdout_used"]
            or init["contest"] != digest(build) or card["parity"]["max_abs"] > .001
            or card["parity"]["rows"] != 32 or card["rank"] != card["parity"]["rank"]
            or not {"best.pt", "adapter.bin", "init.json", "last.pt", "dev.json", "train.jsonl"} <= card["artifacts"].keys()
            or any(Path(k).name != k or digest(folder / k) != v for k, v in card["artifacts"].items())):
        raise ValueError("unverified adapter")
    return dict(training=paired.file_info(folder / "training.json"), weights=paired.file_info(path))


def benchmark(args):
    native, _, prompts, cohort, pin = inputs(args)
    folder = args.out.resolve()
    adapter = args.adapter.resolve()
    smoke_proof = load(args.smoke / "result.json")
    if (load(args.smoke / "freeze.json") != pin or smoke_proof["freeze"] != digest(args.smoke / "freeze.json")
            or smoke_proof["cancellation"] != "PASS" or len(smoke_proof["comparisons"]) != 2
            or not all(x["identical"] and x["histogram_match"] for x in smoke_proof["comparisons"])):
        raise ValueError("bypass parity not established")
    proof = checked_adapter(adapter, args.build)
    schedule = [("mtp" if kind == "p2" else "state", a, b)
                for kind, a, b in paired.execution_plan(len(cohort["prompts"]), "alternating")]
    folder.mkdir(exist_ok=False, parents=True)
    paired.write_new_json(folder / "freeze.json", dict(**pin, adapter=proof, plan=schedule, limit=192,
                          smoke=digest(args.smoke / "result.json")))
    rows, reports = {"state": [], "mtp": []}, []
    for i, (kind, a, b) in enumerate(schedule):
        part, log = run_block(native, kind, adapter if kind == "state" else "-", prompts,
                              folder, f"{i:02d}-{kind}-{a}-{b}", a, b)
        reports.append(log)
        rows[kind] += part
    result = paired.analyze(rows["mtp"], rows["state"], cohort["families"], kind_p2="mtp", kind_v3="state")
    result = rename_results(result, "state")
    enrich_metrics(result, {"p2": rows["mtp"], "state": rows["state"]})
    def relabel(obj):
        if isinstance(obj, dict):
            return {k.replace("p2", "mtp"): relabel(v) for k, v in obj.items()}
        if isinstance(obj, list):
            return [relabel(v) for v in obj]
        return obj
    result = relabel(result)
    if inputs(args)[-1] != pin or checked_adapter(adapter, args.build) != proof:
        raise ValueError("benchmark inputs changed")
    paired.write_new_json(folder / "result.json", dict(format="MCA-STATE-BENCH-01", runs=reports,
                          freeze=digest(folder / "freeze.json"), analysis=result, utc=paired.utc_now(),
                          scope="Diagnostic host run only. Qwen4 MTP dependency. No P2 or phone result."))
    print(result["verdict"], result["paired"]["mean_delivery_diff"], result["paired"]["mean_speed_diff"])


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("operation", choices=["smoke", "compare"])
    for name in ("host", "build", "out"):
        p.add_argument("--" + name, type=Path, required=True)
    p.add_argument("--adapter", type=Path)
    p.add_argument("--smoke", type=Path)
    args = p.parse_args()
    if args.operation == "compare" and (not args.adapter or not args.smoke):
        p.error("provide --adapter and --smoke")
    (smoke if args.operation == "smoke" else benchmark)(args)
