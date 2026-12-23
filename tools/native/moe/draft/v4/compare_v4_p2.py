"""Frozen CPU comparison of P2 with a native V4 draft or RadixArk Q8_0."""
from __future__ import annotations

import argparse
import os
import sys
from pathlib import Path

from audit_prompts import verify_holdout
from capture_teacher import ROOT, TARGET_FILES, digest
from verify_target import validate_receipt

V3 = Path(__file__).resolve().parents[1] / "v3"
sys.path.insert(0, str(V3))
import benchmark_v3_paired as paired

LEGACY = ROOT.parent / "exp14-v3-20tps-20261219-145745/comparisons/regenerated-wave4-blind"
P2 = Path(os.environ.get("TEMP", "C:/Temp")) / "mca-q4-v3-lab/P2-MCA.gguf"
RADIX = ROOT.parent / "exp15-radix-dflash2/data/radixark-qwen4-dflash2-q8_0.gguf"
RADIX_HASH = "e738c27675318a72ce83ff8d38b0bd73cc4c59fd3c7d331533b09c4a84827384"


def check_build(proof, name):
    build = paired.load_json(proof)
    if build.get("format") != "MCA-V4-HOST-01":
        raise ValueError("unrecognized build receipt")
    path = (proof.parent / "bin" / name).resolve()
    files = [x for x in build["artifacts"] if Path(x["Path"]).resolve() == path]
    if len(files) != 1 or digest(path) != files[0]["Hash"].lower():
        raise ValueError("binary not bound to host build")
    return path


def fixture(holdout):
    if holdout:
        directory = ROOT / "holdout"
        loaded = verify_holdout(directory)
        return directory / "questions.bin", directory / "questions.json", loaded
    previous = paired.load_json(LEGACY / "provenance.json")
    if previous.get("notOriginalExp13Evidence") is not True:
        raise ValueError("unexpected comparison source")
    for name in ("blind.bin", "prompts-wave4-blind.json"):
        if digest(LEGACY / name) != previous["files"][name]["sha256"]:
            raise ValueError("legacy diagnostic prompt drift")
    binary = LEGACY / "blind.bin"
    document = LEGACY / "prompts-wave4-blind.json"
    return binary, document, paired.load_prompts(binary, document)


def rename_results(value, model):
    if isinstance(value, dict):
        return {key.replace("v3", model): rename_results(v, model) for key, v in value.items()}
    if isinstance(value, list):
        return [rename_results(row, model) for row in value]
    if isinstance(value, str):
        return value.replace("V3 does not win", model + " does not win")
    return value


def enrich_metrics(analysis, rows):
    for model, items in rows.items():
        rounds = sum(r["rounds"] for r in items)
        proposals = sum(r["drafted"] for r in items)
        counts = [sum(r["hist"][i] for r in items) for i in range(paired.WIDTH + 1)]
        entered = sum(r["rounds"] - r["partial"] for r in items)
        result = analysis["paired"][model]
        result["accepted_per_drafted"] = sum(r["accepted"] for r in items) / proposals
        result["rounds_with_acceptance_including_tail"] = (rounds - counts[0]) / rounds
        result["full_width_rounds"] = entered
        result["histogram"] = counts
        result["fraction_with_at_least_n_including_tail"] = [
            sum(counts[i:]) / rounds for i in range(1, len(counts))]


def compare(args):
    output = args.out.resolve()
    proof = args.build.resolve()
    runner = check_build(proof, "contest_v4.exe")
    verified = validate_receipt(ROOT / "verified-target.json")
    target = Path(TARGET_FILES[0]["path"])
    binary, prompts_doc, prompts = fixture(args.holdout)
    if args.radix:
        if args.holdout:
            raise ValueError("V4 final set is reserved for the V4/P2 comparison")
        model = "radix"
        draft = RADIX
        if draft.stat().st_size != 431123776 or digest(draft) != RADIX_HASH:
            raise ValueError("RadixArk Q8_0 asset drift")
        draft_kind = "dflash2"
        expected_features = "attn_mix"
    else:
        model = "v4"
        draft = args.v4.resolve()
        export = paired.load_json(draft.parent / "export.json")
        expected_features = export.get("feature_source")
        formats = {"stream_mean": "MCAPFX02", "attn_mix": "MCAPFX03"}
        if (export.get("format") != "MCA-V4-EXPORT-01" or expected_features not in formats or
                export["export_format"] != formats[expected_features] or export["build_sha256"] != digest(proof)
                or export["training_sha256"] != digest(draft.parent / "training.json")
                or export["checkpoint_sha256"] != digest(draft.parent / "candidate.pt")):
            raise ValueError("candidate is not bound to the checked V4 training and build")
        with draft.open("rb") as f:
            if f.read(8) != formats[expected_features].encode() or digest(draft) != export["output_sha256"]:
                raise ValueError("candidate does not match the declared V4 features")
        if (export["validation"]["top_equal"] is not True or export["validation"]["distributions"] != 100
                or export["validation"]["max_abs"] > 1e-4 or export["validation"]["rejected"] != 4):
            raise ValueError("missing parity check")
        draft_kind = "prefix"
    if P2.stat().st_size != 328626400 or digest(P2) != paired.P2_ADAPTED_SHA256:
        raise ValueError("P2 comparator identity mismatch")
    plan = [(model if x == "v3" else x, a, b)
            for x, a, b in paired.execution_plan(len(prompts["prompts"]), "alternating")]
    freeze = {
        "format": "MCA-V4-PAIRED-INPUTS-01",
        "target": verified, "p2": paired.file_info(P2), model: paired.file_info(draft),
        "host_build": paired.file_info(proof), "runner": paired.file_info(runner),
        "prompts": paired.file_info(binary), "prompt_manifest": paired.file_info(prompts_doc),
        "analysis": paired.file_info(Path(paired.__file__)), "driver": paired.file_info(Path(__file__)),
        "sampling": paired.SAMPLING, "width": paired.WIDTH, "limit": paired.LIMIT,
        "context": paired.CONTEXT, "threads": paired.THREADS, "plan": plan,
        "holdout": args.holdout, "blind_eligible": args.holdout,
        "feature_source": expected_features,
        "scope": "CPU full-task Windows diagnostic; no Android or UI throughput inference",
    }
    output.mkdir(parents=True, exist_ok=False)
    paired.write_new_json(output / "freeze.json", freeze)
    docs = []
    rows = {"p2": [], model: []}
    for counter, (which, start, end) in enumerate(plan):
        kind = "dflash2" if which == "p2" else draft_kind
        asset = P2 if which == "p2" else draft
        stem = f"{counter:02d}-{which}-{start}-{end}"
        native, stdout, stderr = (output / (stem + s) for s in (".jsonl", ".out", ".err"))
        cmd = paired.runner_argv(runner, kind, target, asset, binary, native, start, end)
        print("start", stem, flush=True)
        elapsed = paired.run_native(cmd, stdout, stderr)
        features = [line.strip() for line in stderr.read_text(encoding="utf-8", errors="replace").splitlines()
                    if "MCA_V4_FEATURES=" in line]
        expected = "stream_mean" if which == "p2" else expected_features
        if features != ["MCA_V4_FEATURES=" + expected]:
            raise ValueError(f"unexpected feature selection {which}: {features}")
        batch = paired.parse_model_rows(native.read_text(encoding="utf-8"), kind, list(range(start, end)))
        for row in batch:
            paired.row_metrics(row, expected_kind=kind, task=row["task"])
            if max(row["tokens"]) >= 248320:
                raise ValueError("invalid global token")
        rows[which] += batch
        docs.append(dict(argv=cmd, features=features, wall_s=elapsed,
                         outputs=[paired.file_info(p) for p in (native, stdout, stderr)]))
        print(stem, "complete", round(elapsed, 2), flush=True)
    analysis = paired.analyze(rows["p2"], rows[model], prompts["families"], kind_v3=draft_kind)
    analysis = rename_results(analysis, model)
    enrich_metrics(analysis, rows)
    for i, row in enumerate(analysis["paired"]["per_task"]):
        row["family"] = prompts["families"][i]
    for key in ("p2", model, "runner", "prompts", "driver", "analysis", "host_build", "prompt_manifest"):
        if digest(Path(freeze[key]["path"])) != freeze[key]["sha256"]:
            raise RuntimeError("benchmark input drift: " + key)
    if verified != validate_receipt(ROOT / "verified-target.json"):
        raise RuntimeError("target changed")
    report = dict(format="MCA-V4-PAIRED-01", completed_utc=paired.utc_now(),
                  freeze_sha256=digest(output / "freeze.json"), runs=docs, analysis=analysis,
                  scope=freeze["scope"], holdout=args.holdout, manual_review="NOT_RUN")
    paired.write_new_json(output / "report.json", report)
    print(analysis["verdict"], analysis["paired"]["delivery_bootstrap"]["ci95"],
          analysis["paired"]["speed_bootstrap"]["ci95"])


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--build", type=Path, default=ROOT / "host/host-build.json")
    choice = p.add_mutually_exclusive_group(required=True)
    choice.add_argument("--radix", action="store_true")
    choice.add_argument("--v4", type=Path)
    p.add_argument("--holdout", action="store_true")
    p.add_argument("--out", type=Path, required=True)
    compare(p.parse_args())
