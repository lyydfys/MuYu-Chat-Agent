"""Prepare, train and retain the independent mobile V3 draft (stage 2/3).

Subcommands
-----------
manifest  Validate actual target-only MCAV3P02 trace files, their local logs
          and write a new ``splits.json`` receipt.  Missing historical
          receipts are recorded as MISSING; nothing is reconstructed.
train     Train a randomly initialised five-layer TransitionGRU baseline
          (or PrefixGRU) on the rows selected in the manifest, select the
          best epoch on the development split by exact rejection replay,
          early-stop on dev, and write the full checkpoint chain:
          init.json, best.pt, last.pt, train.jsonl, dev.json, best.json
          (training card), training.json, vocab.json, config.json and
          data-manifest.json.  Existing output directories are never reused
          except by an explicit, hash-verified ``--resume``.
select    Rank completed seed directories on the dev metric and, optionally,
          retain the winner byte-identically as candidate.pt (plus card,
          metadata, last.pt and init.json) in a new directory.

The script never reads blind, holdout, competitor or P2 data.
"""

from __future__ import annotations

import argparse
import gc
import hashlib
import json
import os
import platform
import random
import re
import shutil
import sys
import tempfile
import time
from datetime import datetime, timezone
from pathlib import Path
from types import SimpleNamespace

import numpy as np
import torch

HERE = Path(__file__).resolve().parent
TRAINING = HERE / "training"
REPO = HERE.parents[4]
for _entry in (str(HERE), str(TRAINING), str(HERE.parent)):
    if _entry not in sys.path:
        sys.path.insert(0, _entry)

from data import coverage, mapping, read
from prefix_objective import center_from_train, loss, prepare, replay
from provenance import sha
from trace_validation import validate

import mobile_model as mm

MANIFEST_FORMAT = "MCAV3MOBILE_SPLITS01"
DEFAULT_RUN_ROOT = REPO / ".verify" / "qwen4-mobile" / "exp14-v3-20tps-20261219-145745"
DEFAULT_L39 = Path(os.environ.get("MCA_V3_L39_WORK", "C:/mca-independent-v3-l39"))
END_TOKENS = {248044, 248046, 248063, 248064, 248065}
TEMP = Path(os.environ.get("TEMP") or tempfile.gettempdir())
DEFAULT_WAVES = (
    ("wave1", TEMP / "mca-independent-v3-r2-data"),
    (
        "wave2",
        Path(os.environ.get("MCA_V3_WAVE2_WORK", "D:/mca-independent-v3-wave2-data")),
    ),
    (
        "wave3",
        Path(os.environ.get("MCA_V3_WAVE3_WORK", "E:/mca-independent-v3-wave3-data")),
    ),
    (
        "wave4",
        Path(os.environ.get("MCA_V3_WAVE4_WORK", "C:/mca-independent-v3-wave4-data")),
    ),
)

RUNTIME_CODE = (
    "tools/native/moe/draft/v3/fit_v3_mobile.py",
    "tools/native/moe/draft/v3/export_v3_mobile.py",
    "tools/native/moe/draft/v3/training/mobile_model.py",
    "tools/native/moe/draft/v3/training/data.py",
    "tools/native/moe/draft/v3/training/prefix_model.py",
    "tools/native/moe/draft/v3/training/induction.py",
    "tools/native/moe/draft/v3/training/prefix_objective.py",
    "tools/native/moe/draft/v3/training/provenance.py",
    "tools/native/moe/draft/v3/training/trace_validation.py",
    "tools/native/moe/draft/v3/export_prefix.py",
    "tools/native/moe/draft/draft_renewal.py",
    "tools/native/moe/draft/calibrate.py",
    "tools/native/moe/draft/v3/check_prefix.cpp",
    "tools/native/moe/draft/v3/prefix_reference.hpp",
    "tools/native/moe/draft/v3/renewal_reference_wide.hpp",
)

LIMITATIONS = (
    "Historical .verify/qwen4-mobile/exp13 and exp12 receipt files are "
    "missing from disk; capture receipts, prompt manifests, teacher build "
    "receipts and target-asset hash cards cannot be re-verified and were "
    "not reconstructed.",
    "Provenance for waves 1-3 is limited to the actual trace files, their "
    "local .out/.err logs, SHA-256 digests, strict MCAV3P02 re-validation, "
    "and agreement with the historical seed806 training card corpus "
    "(124 train tasks / 35,328 tokens / coverage 0.9992482244007049) and "
    "recomputed shortlist ids digest.",
    "Target model fingerprint and tokenizer fingerprint are null: their "
    "historical hash cards are absent.",
    "The host checker binary check-prefix-r4.exe exists on disk and its "
    "SHA-256 equals the checker recorded in the historical seed806 export "
    "card, but its historical build receipt is missing; no build receipt "
    "is claimed.",
)


def utcnow() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def current_code_hashes() -> dict:
    return {name: sha(REPO / name) for name in RUNTIME_CODE}


def write_json_new(path: Path, document: dict) -> str:
    path = Path(path)
    if path.exists():
        raise FileExistsError(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("x", encoding="utf-8") as stream:
        stream.write(json.dumps(document, indent=2, allow_nan=False) + "\n")
    return sha(path)


def write_json_replace(path: Path, document: dict) -> str:
    path = Path(path)
    pending = path.with_name(path.name + ".tmp")
    with pending.open("w", encoding="utf-8") as stream:
        stream.write(json.dumps(document, indent=2, allow_nan=False) + "\n")
    os.replace(pending, path)
    return sha(path)


def read_log_records(path: Path) -> list[tuple[int, int, int, int]]:
    records = []
    text = Path(path).read_text(encoding="utf-8")
    for line in text.splitlines():
        if not line.strip():
            continue
        match = re.fullmatch(r"task=(\d+) rows=(\d+) eog=(\d+) total=(\d+)", line.strip())
        if not match:
            raise ValueError(f"unexpected completion log line in {path}: {line[:80]!r}")
        records.append(tuple(int(value) for value in match.groups()))
    if not records:
        raise ValueError(f"empty completion log: {path}")
    return records


def check_log(records, tasks: int, lengths: list[int]) -> None:
    if len(records) != tasks:
        raise ValueError("completion log task count mismatch")
    total = 0
    for index, (task, rows, eog, recorded_total) in enumerate(records):
        total += rows
        if (
            task != index
            or rows != lengths[index]
            or eog not in (0, 1)
            or recorded_total != total
            or not 0 < rows <= 512
        ):
            raise ValueError(f"invalid completion log record {index}")


def scan_wave(name: str, directory: Path, split: str) -> dict:
    """Strictly parse, validate and fingerprint one P02 train/dev wave."""
    directory = Path(directory)
    binary = directory / f"{split}.bin"
    log_out = directory / f"{split}.out"
    log_err = directory / f"{split}.err"
    for path in (binary, log_out, log_err):
        if not path.is_file():
            raise FileNotFoundError(path)
    binary_sha = sha(binary)
    out_sha = sha(log_out)
    err_sha = sha(log_err)
    records = read_log_records(log_out)
    tasks_expected = len(records)
    lengths_log = [record[1] for record in records]
    check_log(records, tasks_expected, lengths_log)
    limit = max(lengths_log)
    rows = validate(binary, tasks_expected, limit, log_out)
    if rows != lengths_log:
        raise ValueError(f"{name} {split}: trace validator rows disagree with log")
    tasks = read(binary, f"{name}_{split}")
    try:
        lengths = [len(task.chosen) for task in tasks]
        if lengths != lengths_log:
            raise ValueError(f"{name} {split}: parsed task lengths disagree with log")
        eog = [int(task.chosen[-1]) in END_TOKENS for task in tasks]
        if eog != [bool(record[2]) for record in records]:
            raise ValueError(f"{name} {split}: EOG flags disagree with log")
        tokens = int(sum(lengths))
        info = {
            "name": name,
            "split": split,
            "path": binary.as_posix(),
            "bytes": binary.stat().st_size,
            "sha256": binary_sha,
            "tasks": int(len(tasks)),
            "tokens": tokens,
            "lengths": [int(value) for value in lengths],
            "length_min": int(min(lengths)),
            "length_max": int(max(lengths)),
            "length_limit_for_log_validator": int(limit),
            "log_out": {
                "path": log_out.as_posix(),
                "bytes": log_out.stat().st_size,
                "sha256": out_sha,
            },
            "log_err": {
                "path": log_err.as_posix(),
                "bytes": log_err.stat().st_size,
                "sha256": err_sha,
            },
            "eog_flags": [bool(value) for value in eog],
            "validation": {
                "format": "MCAV3P02",
                "header": {"layers": 5, "hidden": 2048, "top_k": 20, "vocab": 248320},
                "reader": "training/data.py:read (strict structural parser)",
                "trace_validator": "training/trace_validation.py:validate (streaming full-file check)",
                "log_records_match": True,
                "eog_match": True,
                "status": "PASS",
            },
        }
    finally:
        del tasks
        gc.collect()
    if sha(binary) != binary_sha:
        raise RuntimeError(f"{name} {split}: trace changed during scan")
    return info


def scan_p03_optional(directory: Path, audit_path: Path) -> dict:
    """Record only observable facts about the optional P03 train trace."""
    directory = Path(directory)
    binary = directory / "train.bin"
    if not binary.is_file():
        return {"status": "absent", "path": binary.as_posix()}
    raw = binary.read_bytes()
    if len(raw) < 24:
        raise ValueError("P03 header truncated")
    import struct

    magic, layers, hidden, top_k, vocab = struct.unpack("<8s4i", raw[:24])
    result = {
        "status": "RECORDED_NOT_USED",
        "path": binary.as_posix(),
        "bytes": binary.stat().st_size,
        "sha256": hashlib.sha256(raw).hexdigest(),
        "header": {
            "magic": magic.decode("ascii", "replace"),
            "layers": layers,
            "hidden": hidden,
            "top_k": top_k,
            "vocab": vocab,
        },
        "log_out": None,
        "log_err": None,
        "audit": {
            "status": "NOT_PRESENT_AT_MANIFEST_BUILD",
            "expected_path": audit_path.as_posix(),
        },
        "note": (
            "P03 is an optional single-layer final-block feature source.  It "
            "is not part of the five-layer MCAV3P02 baseline, was not used "
            "for training or selection, and requires the independent "
            "l39-auditor audit plus a matching L39 dev capture before use."
        ),
    }
    del raw
    log_out = directory / "train.out"
    log_err = directory / "train.err"
    if log_out.is_file():
        records = read_log_records(log_out)
        result["log_out"] = {
            "path": log_out.as_posix(),
            "bytes": log_out.stat().st_size,
            "sha256": sha(log_out),
            "tasks": len(records),
            "rows": int(sum(record[1] for record in records)),
        }
    if log_err.is_file():
        result["log_err"] = {
            "path": log_err.as_posix(),
            "bytes": log_err.stat().st_size,
            "sha256": sha(log_err),
        }
    if audit_path.is_file():
        audit = json.loads(audit_path.read_text(encoding="utf-8"))
        result["audit"] = {
            "status": "PRESENT",
            "path": audit_path.as_posix(),
            "sha256": sha(audit_path),
            "summary": {
                key: audit.get(key)
                for key in (
                    "format",
                    "split",
                    "status",
                    "provenance",
                    "scope",
                    "consistent",
                    "original_capture_receipts_complete",
                    "receipt_complete",
                    "formal_training_receipt",
                    "training_ready",
                    "task_count",
                    "recommended_use",
                    "note",
                )
                if key in audit
            },
            "alignment": {
                key: audit.get("alignment", {}).get(key)
                for key in (
                    "status",
                    "tasks",
                    "rows_compared",
                    "max_abs_p_error",
                    "abs_tolerance",
                    "chosen_equal",
                    "support_lengths_equal",
                    "ordered_support_ids_equal",
                )
                if key in audit.get("alignment", {})
            },
            "warnings": audit.get("warnings"),
        }
        result["used_for_training_or_selection"] = False
        result["use_decision"] = (
            "NOT_USED: five-layer baseline requires no L39 layer; the audit "
            "marks training_ready=false / diagnostic-only pending original "
            "receipts and online semantic equivalence."
        )
    return result


def scan_l39_dev_optional(directory: Path) -> dict:
    """Record only observable facts about the optional L39 dev capture."""
    directory = Path(directory)
    binary = directory / "dev.bin"
    if binary.is_file() and binary.stat().st_size > 0:
        result = {
            "status": "PRESENT_NOT_USED",
            "path": binary.as_posix(),
            "bytes": binary.stat().st_size,
            "sha256": sha(binary),
            "note": (
                "Optional L39 dev capture; not part of the five-layer "
                "baseline dev selection and not read by training."
            ),
        }
        for name in (
            "dev.out",
            "dev.err",
            "dev-capture.json",
            "l39-dev.json",
            "capture.json",
            "receipt.json",
        ):
            candidate = directory / name
            if candidate.is_file():
                result[name] = {
                    "path": candidate.as_posix(),
                    "bytes": candidate.stat().st_size,
                    "sha256": sha(candidate),
                }
        return result
    if directory.exists():
        return {
            "status": "NOT_COMPLETE_AT_MANIFEST_BUILD",
            "path": directory.as_posix(),
            "note": "L39 dev capture directory exists but dev.bin was not complete.",
        }
    return {"status": "absent", "path": directory.as_posix()}


def parse_wave_arguments(values: list[str]) -> list[tuple[str, Path]]:
    if not values:
        return list(DEFAULT_WAVES)
    waves = []
    seen = set()
    for value in values:
        if "=" not in value:
            raise ValueError(f"--wave expects NAME=DIRECTORY, got {value!r}")
        name, directory = value.split("=", 1)
        name = name.strip()
        if not re.fullmatch(r"[A-Za-z0-9_.-]+", name) or name in seen:
            raise ValueError(f"invalid or duplicate wave name: {name!r}")
        seen.add(name)
        waves.append((name, Path(directory)))
    return waves


def build_manifest(options) -> None:
    out = options.out.resolve()
    if out.exists():
        raise FileExistsError(f"manifest already exists: {out}")
    waves = parse_wave_arguments(options.wave)
    splits = {"train": [], "dev": []}
    for name, directory in waves:
        for split in ("train", "dev"):
            splits[split].append(scan_wave(name, directory, split))
    audit_path = Path(options.l39_audit) if options.l39_audit else out.parent.parent / "audit" / "l39-audit.json"
    manifest = {
        "format": MANIFEST_FORMAT,
        "created_utc": utcnow(),
        "purpose": (
            "Target-teacher traces for independent random-initialised mobile "
            "V3 training and dev selection only.  Blind, holdout, formal "
            "pelican prompt text, user chats, P2 and competitor data are not "
            "listed, read or used."
        ),
        "historical_receipts": mm.HISTORICAL_RECEIPTS,
        "target_teacher": {
            "format": "MCAV3P02",
            "layers": 5,
            "hidden": 2048,
            "top_k": 20,
            "vocab": 248320,
            "feature_input_dim": 10240,
            "feature_storage": (
                "on disk: 5x2048 float32 per row; training/data.py:read "
                "checks FP32 finiteness/non-staleness, then stores float16"
            ),
            "taps": list(mm.TAPS),
            "teacher": (
                "target-only outputs recorded by the project's full target "
                "teacher; no draft/MTP logits in P02.  Historical target "
                "asset fingerprints are missing (see historical_receipts)."
            ),
        },
        "splits": {
            split: {
                "waves": splits[split],
                "tasks": int(sum(item["tasks"] for item in splits[split])),
                "tokens": int(sum(item["tokens"] for item in splits[split])),
                "lengths_by_wave": {
                    item["name"]: sorted(set(item["lengths"])) for item in splits[split]
                },
            }
            for split in ("train", "dev")
        },
        "excluded": {
            "blind": "not listed and not read",
            "holdout": "not listed and not read",
            "p2_or_competitor": "not listed and not read",
            "user_chats": "not listed and not read",
            "formal_pelican_task": "not listed and not read",
        },
        "optional": {
            "l39_train_p03": scan_p03_optional(Path(options.l39), audit_path),
            "l39_dev_capture": scan_l39_dev_optional(out.parent / "l39-dev"),
        },
        "code": current_code_hashes(),
        "code_root": REPO.as_posix(),
        "environment": {
            "python": platform.python_version(),
            "numpy": np.__version__,
            "torch": torch.__version__,
            "cuda": torch.version.cuda,
            "gpu": torch.cuda.get_device_name(0) if torch.cuda.is_available() else None,
            "platform": platform.platform(),
        },
        "limitations": list(LIMITATIONS),
    }
    manifest_sha = write_json_new(out, manifest)
    print(
        "manifest",
        out,
        "train_tasks",
        manifest["splits"]["train"]["tasks"],
        "train_tokens",
        manifest["splits"]["train"]["tokens"],
        "dev_tasks",
        manifest["splits"]["dev"]["tasks"],
        "dev_tokens",
        manifest["splits"]["dev"]["tokens"],
        "sha256",
        manifest_sha,
        flush=True,
    )


def load_manifest(path: Path) -> tuple[dict, bytes, str]:
    raw = Path(path).read_bytes()
    manifest = json.loads(raw)
    if not isinstance(manifest, dict) or manifest.get("format") != MANIFEST_FORMAT:
        raise ValueError("unsupported splits manifest format")
    if not isinstance(manifest.get("splits"), dict):
        raise ValueError("manifest has no splits")
    historical = manifest.get("historical_receipts", {})
    if historical.get("status") != "MISSING":
        raise ValueError("manifest historical receipt marker changed")
    return manifest, raw, hashlib.sha256(raw).hexdigest()


def manifest_entry(manifest: dict, name: str, split: str) -> dict:
    matches = [
        item
        for item in manifest["splits"][split]["waves"]
        if item.get("name") == name and item.get("split") == split
    ]
    if len(matches) != 1:
        raise ValueError(f"manifest lacks unique {split} wave {name!r}")
    return matches[0]


def verify_entry_files(entry: dict, check_logs: bool = True) -> None:
    binary = Path(entry["path"])
    if not binary.is_file():
        raise FileNotFoundError(binary)
    if binary.stat().st_size != entry["bytes"] or sha(binary) != entry["sha256"]:
        raise ValueError(f"trace digest mismatch: {binary}")
    if check_logs:
        for key in ("log_out", "log_err"):
            log = Path(entry[key]["path"])
            if not log.is_file():
                raise FileNotFoundError(log)
            if log.stat().st_size != entry[key]["bytes"] or sha(log) != entry[key]["sha256"]:
                raise ValueError(f"log digest mismatch: {log}")


def verify_entry_structure(entry: dict) -> None:
    """Re-run the streaming validator and compare against the manifest."""
    binary = Path(entry["path"])
    log = Path(entry["log_out"]["path"])
    lengths = entry["lengths"]
    if len(lengths) != entry["tasks"] or sum(lengths) != entry["tokens"]:
        raise ValueError("inconsistent manifest entry")
    if min(lengths) != entry["length_min"] or max(lengths) != entry["length_max"]:
        raise ValueError("inconsistent manifest length bounds")
    rows = validate(binary, entry["tasks"], entry["length_max"], log)
    if rows != lengths:
        raise ValueError(f"trace validation mismatch for {entry['name']}")


def check_tasks_against_entry(tasks: list, entry: dict) -> None:
    lengths = [len(task.chosen) for task in tasks]
    if lengths != entry["lengths"]:
        raise ValueError(f"{entry['name']} {entry['split']}: task lengths changed")
    if sum(lengths) != entry["tokens"] or len(tasks) != entry["tasks"]:
        raise ValueError(f"{entry['name']} {entry['split']}: task totals changed")


def verify_code_hashes(manifest: dict) -> dict:
    expected = manifest.get("code")
    if not isinstance(expected, dict) or not expected:
        raise ValueError("manifest lacks source fingerprints")
    actual = current_code_hashes()
    if set(expected) != set(actual):
        raise RuntimeError("manifest source list differs from current source list")
    changed = [name for name in actual if expected[name] != actual[name]]
    if changed:
        raise RuntimeError(f"source changed since manifest build: {changed}")
    return actual


def dev_summary(reports: list[dict]) -> dict:
    tasks = [task for report in reports for task in report["tasks"]]
    if not tasks:
        raise ValueError("empty dev reports")
    tokens = sum(task["tokens"] for task in tasks)
    steps = sum(task["steps"] for task in tasks)
    return {
        "mean_task_delivery": float(np.mean([task["delivery"] for task in tasks])),
        "pooled_delivery": float(tokens / steps),
        "first_overlap": float(np.mean([task["first_overlap"] for task in tasks])),
        "first_survival": float(np.mean([task["first_survival"] for task in tasks])),
        "mean_copy_fraction": float(np.mean([task["mean_copy"] for task in tasks])),
        "tokens": int(tokens),
        "steps": float(steps),
        "tasks": len(tasks),
    }


def evaluate_dev(model, dev_data) -> tuple[float, list[dict]]:
    reports = [replay(model, examples, 1.0) for examples in dev_data]
    summary = dev_summary(reports)
    return summary["mean_task_delivery"], reports


def capture_rng(cuda: bool) -> dict:
    state = np.random.get_state()
    return {
        "python": random.getstate(),
        "numpy": {
            "keys": state[1].astype(np.uint32).tolist(),
            "pos": int(state[2]),
            "has_gauss": int(state[3]),
            "cached_gaussian": float(state[4]),
        },
        "torch": torch.get_rng_state(),
        "cuda": torch.cuda.get_rng_state_all() if cuda else [],
    }


def restore_rng(state: dict, cuda: bool) -> None:
    python_state = state["python"]
    random.setstate((int(python_state[0]), tuple(int(v) for v in python_state[1]), python_state[2]))
    numpy_state = state["numpy"]
    np.random.set_state(
        (
            "MT19937",
            np.asarray(numpy_state["keys"], dtype=np.uint32),
            int(numpy_state["pos"]),
            int(numpy_state["has_gauss"]),
            float(numpy_state["cached_gaussian"]),
        )
    )
    torch.set_rng_state(state["torch"])
    if cuda:
        if not state.get("cuda"):
            raise ValueError("missing CUDA RNG state in checkpoint")
        torch.cuda.set_rng_state_all(state["cuda"])


def raw_training_state(model) -> dict:
    return {
        name: value.detach().to(device="cpu", dtype=torch.float32, copy=True)
        for name, value in model.state_dict().items()
    }


def optimizer_step_count(optimizer) -> int:
    return int(optimizer.state_dict()["state"].get(0, {}).get("step", 0))


def validate_history_chain(
    rows: list[dict], checkpoint: dict, resume_sha: str, init: dict
) -> None:
    if not rows:
        raise ValueError("resume requires a non-empty train.jsonl")
    if len(rows) != checkpoint["epoch"] or len(rows) != checkpoint["history_len"]:
        raise ValueError("train.jsonl length disagrees with checkpoint epoch")
    previous = None
    best_previous = None
    for index, row in enumerate(rows, start=1):
        if row.get("epoch") != index:
            raise ValueError("train.jsonl epoch sequence is not contiguous")
        if row.get("previous_checkpoint_sha256") != previous:
            raise ValueError(f"broken checkpoint chain at epoch {index}")
        if row.get("init_sha256") != init["sha256"]:
            raise ValueError("train.jsonl init digest mismatch")
        if row.get("best_checkpoint_sha256") != best_previous and row.get("improved"):
            best_previous = row.get("best_checkpoint_sha256")
        elif row.get("improved"):
            raise ValueError(f"best checkpoint chain broken at epoch {index}")
        elif row.get("best_checkpoint_sha256") != best_previous:
            raise ValueError(f"best checkpoint reference changed without improvement at {index}")
        previous = row.get("checkpoint_sha256")
    if rows[-1]["checkpoint_sha256"] != resume_sha:
        raise ValueError("resume checkpoint digest does not match train.jsonl")
    if checkpoint["previous_checkpoint_sha256"] != rows[-1]["previous_checkpoint_sha256"]:
        raise ValueError("checkpoint chain predecessor mismatch")
    if checkpoint["init_sha256"] != init["sha256"]:
        raise ValueError("checkpoint init digest mismatch")
    if checkpoint["manifest_sha256"] != init["manifest_sha256"]:
        raise ValueError("checkpoint manifest digest mismatch")
    if checkpoint["config_sha256"] != init["config_sha256"]:
        raise ValueError("checkpoint config digest mismatch")
    if checkpoint["seed"] != init["seed"] or checkpoint["architecture"] != init["architecture"]:
        raise ValueError("checkpoint identity mismatch")
    if rows[-1]["best_epoch"] != checkpoint["best_epoch"] or abs(
        rows[-1]["best_score"] - checkpoint["best_score"]
    ) > 0.0:
        raise ValueError("checkpoint best metric mismatch")
    if rows[-1]["best_checkpoint_sha256"] != checkpoint["best_checkpoint_sha256"]:
        raise ValueError("checkpoint best payload mismatch")
    if rows[-1].get("stopped_early") != checkpoint.get("stopped_early"):
        raise ValueError("checkpoint early-stop marker mismatch")


def command_line() -> str:
    return " ".join(sys.argv)


def train(options) -> None:
    if options.init != "random":
        raise ValueError("only --init random is supported")
    config_path = Path(options.config).resolve()
    config_raw = config_path.read_bytes()
    config_sha = hashlib.sha256(config_raw).hexdigest()
    cfg = mm.validate_training_config(json.loads(config_raw))
    architecture = cfg["architecture"]
    train_cfg = cfg["train"]
    early_cfg = cfg["early_stopping"]
    seed = int(options.seed)
    if seed not in cfg["seeds"]:
        raise ValueError(f"seed {seed} is not listed in config.seeds {cfg['seeds']}")

    manifest_path = Path(options.manifest).resolve()
    manifest, manifest_raw, manifest_sha = load_manifest(manifest_path)
    if manifest_path.name != cfg["data"]["manifest"]:
        raise ValueError("manifest filename disagrees with config.data.manifest")
    code_hashes = verify_code_hashes(manifest)

    train_names = list(cfg["data"]["train"])
    dev_names = list(cfg["data"]["dev"])
    entries = {}
    for split, names in (("train", train_names), ("dev", dev_names)):
        for name in names:
            entries[(name, split)] = manifest_entry(manifest, name, split)

    out = Path(options.out).resolve()
    resume_path = Path(options.resume).resolve() if options.resume else None
    cfg_epochs = int(train_cfg["epochs"])
    requested_max = cfg_epochs if options.max_epochs is None else int(options.max_epochs)
    if not 1 <= requested_max <= cfg_epochs:
        raise ValueError("--max-epochs outside configured epoch range")
    epoch_min = int(early_cfg["min_epoch"])
    warmup = int(train_cfg["renewal_warmup_epochs"])
    ramp = int(train_cfg["renewal_ramp_epochs"])
    anchor = float(train_cfg["anchor_weight"])
    renewal = float(train_cfg["renewal"])
    clip = float(train_cfg["gradient_clip"])

    device_name = options.device
    if device_name == "cuda":
        if not torch.cuda.is_available():
            raise RuntimeError("CUDA requested but no CUDA device is available")
        device = torch.device("cuda")
        os.environ.setdefault("CUBLAS_WORKSPACE_CONFIG", ":4096:8")
        torch.cuda.empty_cache()
    elif device_name == "cpu":
        device = torch.device("cpu")
    else:
        raise ValueError("device must be cuda or cpu")
    use_cuda = device.type == "cuda"
    torch.set_num_threads(int(train_cfg["num_threads"]))
    torch.backends.cuda.matmul.allow_tf32 = False

    # ---- seed / fresh output or verified resume -------------------------
    init_path = out / "init.json"
    train_log_path = out / "train.jsonl"
    best_path = out / "best.pt"
    last_path = out / "last.pt"
    if resume_path is None:
        if out.exists():
            raise FileExistsError(f"output directory already exists: {out}")
        out.mkdir(parents=True, exist_ok=False)
        torch.manual_seed(seed)
        np.random.seed(seed)
        random.seed(seed)
        if use_cuda:
            torch.cuda.manual_seed_all(seed)
        rows: list[dict] = []
        start_epoch = 1
        resume_info = None
    else:
        if not out.is_dir():
            raise FileNotFoundError(out)
        if resume_path != last_path:
            raise ValueError("--resume must point at this run's last.pt")
        if not init_path.is_file() or not train_log_path.is_file():
            raise FileNotFoundError("resume requires init.json and train.jsonl")
        resume_sha = sha(resume_path)
        init_file = json.loads(init_path.read_text(encoding="utf-8"))
        init_sha = sha(init_path)
        if init_file.get("sha256") is not None:
            raise ValueError("init.json must not contain its own hash")
        if (
            init_file.get("format") != mm.INIT_FORMAT
            or init_file.get("seed") != seed
            or init_file.get("architecture") != architecture
            or init_file.get("manifest_sha256") != manifest_sha
            or init_file.get("config_sha256") != config_sha
            or init_file.get("source_code") != code_hashes
        ):
            raise ValueError("resume arguments disagree with init.json")
        for name, recorded in init_file["files"].items():
            target = out / name
            if not target.is_file() or sha(target) != recorded:
                raise ValueError(f"resume metadata changed: {name}")
        checkpoint = torch.load(resume_path, map_location="cpu", weights_only=True)
        if checkpoint.get("format") != mm.LAST_FORMAT:
            raise ValueError("unsupported last.pt format")
        if checkpoint.get("complete") is True:
            raise RuntimeError("checkpoint already represents a complete run")
        rows = [json.loads(line) for line in train_log_path.read_text(encoding="utf-8").splitlines() if line.strip()]
        if len(rows) != checkpoint["epoch"]:
            raise ValueError("train.jsonl and checkpoint epoch disagree")
        validate_history_chain(
            rows,
            checkpoint,
            resume_sha,
            {"sha256": init_sha, "seed": seed, "architecture": architecture, "manifest_sha256": manifest_sha, "config_sha256": config_sha},
        )
        if checkpoint["best_checkpoint_sha256"] is None or not best_path.is_file():
            raise ValueError("resume checkpoint has no best.pt payload")
        if sha(best_path) != checkpoint["best_checkpoint_sha256"]:
            raise ValueError("best.pt differs from checkpoint chain")
        start_epoch = int(checkpoint["epoch"]) + 1
        if start_epoch > requested_max:
            raise ValueError("resume target epoch does not advance the run")
        resume_info = checkpoint

    # ---- verify and read data -------------------------------------------
    for key in sorted(entries, key=lambda item: (item[1], train_names.index(item[0]) if item[1] == "train" else dev_names.index(item[0]))):
        entry = entries[key]
        verify_entry_files(entry)
        verify_entry_structure(entry)

    proxies = []
    for name in train_names:
        entry = entries[(name, "train")]
        tasks = read(entry["path"], f"{name}_train")
        try:
            check_tasks_against_entry(tasks, entry)
            for task in tasks:
                proxies.append(SimpleNamespace(ids=task.ids, probs=task.probs))
        finally:
            del tasks
            gc.collect()
    ids, local_map, train_coverage = mapping(proxies, int(cfg["model"]["vocab"]))
    del proxies
    gc.collect()
    actual_vocab = int(len(ids))
    if not 32 <= actual_vocab <= int(cfg["model"]["vocab"]):
        raise ValueError(f"unexpected shortlist size {actual_vocab}")
    vocab_sha = mm.vocab_digest(ids)
    model_cfg = mm.model_config(cfg, actual_vocab)
    if model_cfg["vocab"] != actual_vocab:
        raise RuntimeError("model config vocabulary mismatch")
    train_tokens = int(sum(entries[(name, "train")]["tokens"] for name in train_names))
    train_tasks_count = int(sum(entries[(name, "train")]["tasks"] for name in train_names))
    dev_tasks_count = int(sum(entries[(name, "dev")]["tasks"] for name in dev_names))

    # ---- model, initialization receipt, optimizer -----------------------
    model = mm.build_model(model_cfg, architecture)
    initial_summary = mm.initial_state_summary(model)
    initial_digest = initial_summary["digest_sha256"]
    parameter_count = int(initial_summary["parameter_count"])
    tensor_shapes = {name: list(value.shape) for name, value in model.state_dict().items()}

    if resume_info is None:
        data_manifest_sha = sha(out / "data-manifest.json") if (out / "data-manifest.json").exists() else None
        with (out / "data-manifest.json").open("xb") as stream:
            stream.write(manifest_raw)
        data_manifest_sha = sha(out / "data-manifest.json")
        if data_manifest_sha != manifest_sha:
            raise RuntimeError("copied data manifest digest mismatch")
        deploy = mm.deployment_config(
            architecture,
            model_cfg,
            vocab_sha,
            int(cfg["model"]["vocab"]),
            tensor_shapes,
        )
        deploy_sha = write_json_new(out / "config.json", deploy)
        vocab_doc = {
            "format": mm.VOCAB_FORMAT,
            "created_utc": utcnow(),
            "global_vocab": mm.GLOBAL_VOCAB,
            "vocab_size": actual_vocab,
            "configured_cap": int(cfg["model"]["vocab"]),
            "ids": [int(value) for value in ids.tolist()],
            "ids_sha256": vocab_sha,
            "reserved_oov_local_index": actual_vocab,
            "oov_policy": (
                "prefix tokens outside the shortlist are embedded by reserved "
                "row index vocab_size; copied mass is kept under the original "
                "global token ID and repeated OOV IDs aggregate"
            ),
            "selection": (
                "top-k global IDs by summed target probability mass over the "
                "training waves only (data.mapping); ties by global ID "
                "ascending; selected IDs stored ascending"
            ),
            "train_tasks": train_tasks_count,
            "train_tokens": train_tokens,
            "train_coverage_mean": float(np.mean(train_coverage)),
            "train_coverage_min": float(np.min(train_coverage)),
            "dev_used_for_vocabulary": False,
            "blind_used": False,
        }
        vocab_file_sha = write_json_new(out / "vocab.json", vocab_doc)
        init_doc = {
            "format": mm.INIT_FORMAT,
            "created_utc": utcnow(),
            "mode": "random",
            "initialization": mm.INITIALIZATION_TEXT,
            "parent_checkpoint": None,
            "seed": seed,
            "architecture": architecture,
            "model_config": model_cfg,
            "random_sources": [
                "torch.manual_seed(seed)",
                "numpy.random.seed(seed)",
                "random.seed(seed)",
            ]
            + (["torch.cuda.manual_seed_all(seed)"] if use_cuda else []),
            "device": str(device),
            "gpu": torch.cuda.get_device_name(0) if use_cuda else None,
            "torch": str(torch.__version__),
            "cuda": torch.version.cuda,
            "python": platform.python_version(),
            "numpy": np.__version__,
            "config_sha256": config_sha,
            "manifest_sha256": manifest_sha,
            "source_code": code_hashes,
            "files": {
                "vocab.json": vocab_file_sha,
                "config.json": deploy_sha,
                "data-manifest.json": data_manifest_sha,
            },
            "vocab_size": actual_vocab,
            "vocab_ids_sha256": vocab_sha,
            "initial_parameters": initial_summary,
            "command": command_line(),
            "historical_receipts": mm.HISTORICAL_RECEIPTS,
        }
        write_json_new(init_path, init_doc)
        init_sha = sha(init_path)
    else:
        init_file = json.loads(init_path.read_text(encoding="utf-8"))
        init_sha = sha(init_path)
        initial_digest = init_file["initial_parameters"]["digest_sha256"]
        data_manifest_sha = init_file["files"]["data-manifest.json"]
        vocab_sha = init_file["vocab_ids_sha256"]

    model.to(device)
    if resume_info is None:
        train_data = []
        for name in train_names:
            entry = entries[(name, "train")]
            tasks = read(entry["path"], f"{name}_train")
            try:
                check_tasks_against_entry(tasks, entry)
                for task in tasks:
                    train_data.append(prepare(task, local_map, actual_vocab, str(device)))
            finally:
                del tasks
                gc.collect()
        if train_cfg["center"]:
            # Center only after the data exists; it is a training-only buffer.
            center_from_train(model, train_data)
        fused = bool(train_cfg["fused"]) and use_cuda
        optimizer = torch.optim.AdamW(
            model.parameters(),
            lr=float(train_cfg["lr"]),
            weight_decay=float(train_cfg["weight_decay"]),
            fused=fused,
        )
        schedule = torch.optim.lr_scheduler.CosineAnnealingLR(
            optimizer,
            T_max=cfg_epochs,
            eta_min=float(train_cfg["lr"]) * float(train_cfg["eta_min_ratio"]),
        )
        best_score = -1.0e30
        best_epoch = 0
        best_sha = None
        since_best = 0
        last_checkpoint_sha = None
        started = time.perf_counter()
        base_seconds = 0.0
        epoch_seconds_last = 0.0
    else:
        checkpoint = resume_info
        model.load_state_dict(checkpoint["model"])
        if train_cfg["center"]:
            if checkpoint.get("center") is None or checkpoint.get("gain") is None:
                raise ValueError("resume checkpoint lacks calibration buffers")
            model.center = checkpoint["center"].to(device)
            model.gain = checkpoint["gain"].to(device)
        else:
            if checkpoint.get("center") is not None or checkpoint.get("gain") is not None:
                raise ValueError("unexpected calibration buffers in checkpoint")
        train_data = []
        for name in train_names:
            entry = entries[(name, "train")]
            tasks = read(entry["path"], f"{name}_train")
            try:
                check_tasks_against_entry(tasks, entry)
                for task in tasks:
                    train_data.append(prepare(task, local_map, actual_vocab, str(device)))
            finally:
                del tasks
                gc.collect()
        fused = bool(train_cfg["fused"]) and use_cuda
        optimizer = torch.optim.AdamW(
            model.parameters(),
            lr=float(train_cfg["lr"]),
            weight_decay=float(train_cfg["weight_decay"]),
            fused=fused,
        )
        optimizer.load_state_dict(checkpoint["optimizer"])
        schedule = torch.optim.lr_scheduler.CosineAnnealingLR(
            optimizer,
            T_max=cfg_epochs,
            eta_min=float(train_cfg["lr"]) * float(train_cfg["eta_min_ratio"]),
        )
        schedule.load_state_dict(checkpoint["scheduler"])
        saved_order = checkpoint.get("train_order")
        if not isinstance(saved_order, list) or sorted(saved_order) != sorted(
            item.name for item in train_data
        ):
            raise ValueError("resume checkpoint training order disagrees with corpus")
        by_name = {item.name: item for item in train_data}
        train_data = [by_name[name] for name in saved_order]
        best_score = float(checkpoint["best_score"])
        best_epoch = int(checkpoint["best_epoch"])
        best_sha = checkpoint["best_checkpoint_sha256"]
        since_best = int(checkpoint["since_best"])
        last_checkpoint_sha = resume_sha
        base_seconds = float(rows[-1]["seconds"]) if rows else 0.0
        started = time.perf_counter() - base_seconds
        epoch_seconds_last = 0.0

    dev_data = []
    for name in dev_names:
        entry = entries[(name, "dev")]
        tasks = read(entry["path"], f"{name}_dev")
        try:
            check_tasks_against_entry(tasks, entry)
            dev_data.append([prepare(task, local_map, actual_vocab, str(device)) for task in tasks])
        finally:
            del tasks
            gc.collect()
    if resume_info is not None:
        # Restore exactly before the epoch loop, after model/optimizer setup
        # (building the model consumes torch RNG state and must not leak).
        restore_rng(resume_info["rng"], use_cuda)

    # ---- training loop ---------------------------------------------------
    best_reports = None
    stopped_early = False
    complete = False
    epoch = start_epoch - 1
    for epoch in range(start_epoch, requested_max + 1):
        epoch_started = time.perf_counter()
        model.train()
        random.shuffle(train_data)
        train_order = [item.name for item in train_data]
        weight = renewal * min(1.0, max(0.0, (epoch - warmup) / ramp))
        total = torch.zeros((), device=device)
        for item in train_data:
            optimizer.zero_grad(set_to_none=True)
            value = loss(model, item, weight, anchor)
            if not torch.isfinite(value):
                raise ValueError(f"non-finite training objective at epoch {epoch}")
            value.backward()
            torch.nn.utils.clip_grad_norm_(
                model.parameters(), clip, error_if_nonfinite=True
            )
            optimizer.step()
            total += value.detach()
        train_loss = float(total / len(train_data))
        if not np.isfinite(train_loss):
            raise ValueError(f"non-finite training loss at epoch {epoch}")
        lr_used = float(schedule.get_last_lr()[0])
        model.eval()
        score, reports = evaluate_dev(model, dev_data)
        if not np.isfinite(score):
            raise ValueError(f"non-finite dev metric at epoch {epoch}")
        summary = dev_summary(reports)
        improved = bool(score > best_score + float(early_cfg["min_delta"]))
        if improved:
            payload = mm.folded_payload(
                model, ids, model_cfg, epoch, seed, architecture
            )
            pending = out / "best.pt.tmp"
            with pending.open("wb") as stream:
                torch.save(payload, stream)
            os.replace(pending, best_path)
            best_score = float(score)
            best_epoch = epoch
            best_sha = sha(best_path)
            best_reports = reports
            since_best = 0
        else:
            since_best += 1
        schedule.step()
        will_stop_early = bool(
            early_cfg["enabled"]
            and epoch >= epoch_min
            and since_best >= int(early_cfg["patience"])
            and epoch < requested_max
        )
        if early_cfg["enabled"] and epoch >= epoch_min and since_best >= int(early_cfg["patience"]) and epoch == requested_max:
            # patience exhausted exactly at the planned last epoch: the run
            # completed normally (or the override target), not early.
            will_stop_early = False
        complete = bool(will_stop_early or epoch == cfg_epochs)
        epoch_seconds = time.perf_counter() - epoch_started
        checkpoint = {
            "format": mm.LAST_FORMAT,
            "architecture": architecture,
            "seed": seed,
            "epoch": epoch,
            "model_config": model_cfg,
            "model": raw_training_state(model),
            "center": model.center.detach().to("cpu", torch.float32, copy=True)
            if model.center is not None
            else None,
            "gain": model.gain.detach().to("cpu", torch.float32, copy=True)
            if model.gain is not None
            else None,
            "optimizer": optimizer.state_dict(),
            "scheduler": schedule.state_dict(),
            "rng": capture_rng(use_cuda),
            "best_epoch": best_epoch,
            "best_score": best_score,
            "best_checkpoint_sha256": best_sha,
            "since_best": since_best,
            "stopped_early": will_stop_early,
            "complete": complete,
            "previous_checkpoint_sha256": last_checkpoint_sha,
            "history_len": epoch,
            "init_sha256": init_sha,
            "manifest_sha256": manifest_sha,
            "config_sha256": config_sha,
            "optimizer_step_count": optimizer_step_count(optimizer),
            "train_order": train_order,
            "gpu_peak_allocated": int(torch.cuda.max_memory_allocated()) if use_cuda else 0,
        }
        pending_last = out / "last.pt.tmp"
        with pending_last.open("wb") as stream:
            torch.save(checkpoint, stream)
        os.replace(pending_last, last_path)
        last_sha = sha(last_path)
        row = {
            "epoch": epoch,
            "lr": lr_used,
            "renewal_weight": float(weight),
            "train_loss": train_loss,
            "mean_delivery": float(score),
            "pooled_delivery": summary["pooled_delivery"],
            "first_overlap": summary["first_overlap"],
            "first_survival": summary["first_survival"],
            "mean_copy_fraction": summary["mean_copy_fraction"],
            "wave_delivery": {
                name: float(report["delivery"])
                for name, report in zip(dev_names, reports, strict=True)
            },
            "wave_first_overlap": {
                name: float(report["first_overlap"])
                for name, report in zip(dev_names, reports, strict=True)
            },
            "improved": improved,
            "best_epoch": best_epoch,
            "best_score": float(best_score),
            "since_best": since_best,
            "best_checkpoint_sha256": best_sha,
            "checkpoint_sha256": last_sha,
            "previous_checkpoint_sha256": last_checkpoint_sha,
            "stopped_early": will_stop_early,
            "complete": complete,
            "optimizer_step_count": checkpoint["optimizer_step_count"],
            "epoch_seconds": epoch_seconds,
            "seconds": time.perf_counter() - started,
            "init_sha256": init_sha,
        }
        rows.append(row)
        with train_log_path.open("a", encoding="utf-8") as stream:
            stream.write(json.dumps(row, allow_nan=False) + "\n")
        last_checkpoint_sha = last_sha
        print(
            seed,
            epoch,
            *[round(row["wave_delivery"][name], 4) for name in dev_names],
            "mean",
            round(score, 5),
            "loss",
            round(train_loss, 4),
            "best",
            best_epoch,
            round(best_score, 5),
            "sec",
            round(row["seconds"], 1),
            "stop" if will_stop_early else "",
            flush=True,
        )
        if will_stop_early:
            stopped_early = True
            break
        if epoch == requested_max:
            break
        gc.collect()
        if use_cuda:
            torch.cuda.empty_cache()

    if best_sha is None or best_epoch == 0 or best_epoch > rows[-1]["epoch"]:
        raise RuntimeError("no finite candidate was selected")
    if sha(best_path) != best_sha:
        raise RuntimeError("best.pt changed during training")
    if use_cuda:
        torch.cuda.synchronize()

    # ---- end-of-run integrity checks -------------------------------------
    if current_code_hashes() != code_hashes:
        raise RuntimeError("source changed while the training process was running")
    for entry in entries.values():
        verify_entry_files(entry)
    if sha(out / "data-manifest.json") != manifest_sha:
        raise RuntimeError("data manifest changed during training")

    # ---- reload best.pt (folded FP16 weights) and replay dev -------------
    import export_prefix as export_loader

    reloaded_model, reloaded_state, reloaded_ids = mm.load_best(best_path, architecture)
    if not np.array_equal(reloaded_ids, ids):
        raise RuntimeError("saved vocab ids differ from training shortlist")
    if reloaded_state["epoch"] != best_epoch or reloaded_state["seed"] != seed:
        raise RuntimeError("saved checkpoint identity mismatch")
    reloaded_model.to(device)
    reloaded_mean, reloaded_reports = evaluate_dev(reloaded_model, dev_data)
    reloaded_summary = dev_summary(reloaded_reports)
    difference = abs(float(reloaded_mean) - float(best_score))
    if difference > 0.01:
        raise RuntimeError(
            f"reloaded checkpoint dev metric drifted by {difference:.6f} (limit 0.01)"
        )
    del reloaded_model, reloaded_ids
    gc.collect()
    if use_cuda:
        torch.cuda.empty_cache()

    training_row = rows[best_epoch - 1]
    finished = time.perf_counter() - started
    last_sha = sha(last_path)
    weights_sha = sha(best_path)
    vocab_file_sha = sha(out / "vocab.json")
    deploy_sha = sha(out / "config.json")
    gpu_peak = int(torch.cuda.max_memory_allocated()) if use_cuda else 0
    checkpoint_chain = [
        {
            "epoch": row["epoch"],
            "last_sha256": row["checkpoint_sha256"],
            "previous_last_sha256": row["previous_checkpoint_sha256"],
            "best_sha256": row["best_checkpoint_sha256"],
            "improved": row["improved"],
        }
        for row in rows
    ]

    card = {
        "format": mm.TRAIN_CARD_FORMAT,
        "model": "MCA Mobile TransitionGRU V3"
        if architecture == mm.TRANSITION_ARCH
        else "MCA Mobile PrefixGRU V3",
        "architecture": architecture,
        "export_format": mm.EXPORT_FORMATS[architecture],
        "architecture_source": (
            "training/mobile_model.py subclass of existing induction.TransitionGRU; "
            "identical parameter names/shapes/forward and MCAPFX02 layout"
            if architecture == mm.TRANSITION_ARCH
            else "training/mobile_model.py subclass of existing prefix_model.PrefixGRU; "
            "identical parameter names/shapes/forward and MCAPFX01 layout"
        ),
        "initialization": mm.INITIALIZATION_TEXT,
        "parent_checkpoint": None,
        "mode": "random",
        "competitor_weights_used": False,
        "competitor_trajectories_used": False,
        "blind_used": False,
        "holdout_used": False,
        "teacher": (
            "Target-only teacher traces in MCAV3P02 format (top-20 target "
            "distributions and five 2048-d hidden taps per token).  Historical "
            "target-asset fingerprints and capture receipts are missing (see "
            "historical_receipts); no identity beyond the hashed trace files "
            "and logs is claimed."
        ),
        "teacher_inputs": {
            f"{name}_{split}": entries[(name, split)]["sha256"]
            for split, names in (("train", train_names), ("dev", dev_names))
            for name in names
        },
        "sources_and_receipts": code_hashes,
        "training": {
            **train_cfg,
            "selection_metric": cfg["selection"]["metric"],
            "early_stopping": early_cfg,
            "optimizer_effective": (
                f"AdamW fused={bool(train_cfg['fused']) and use_cuda}, "
                f"lr={float(train_cfg['lr'])}, weight_decay={float(train_cfg['weight_decay'])}, "
                f"clip={clip}, cosine eta_min_ratio={float(train_cfg['eta_min_ratio'])}"
            ),
            "renewal_schedule": "weight = renewal * min(1, max(0, (epoch - warmup)/ramp))",
            "position_weights": [2.4, 1.25, 0.75, 0.5, 0.35]
            if anchor
            else [1.0, 0.85, 0.7, 0.6, 0.5],
            "first_step_epoch": 1,
            "task_order": "manifest order per wave, shuffled with random.shuffle each epoch",
        },
        "optimizer": (
            f"AdamW (fused={bool(train_cfg['fused']) and use_cuda}), weight_decay "
            f"{float(train_cfg['weight_decay'])}, clip {clip}, cosine to "
            f"{float(train_cfg['eta_min_ratio']) * 100:g} percent"
        ),
        "precision": "FP32 with TF32 disabled, folded FP16 saved tensors",
        "seed": seed,
        "config": model_cfg,
        "train_tokens": train_tokens,
        "train_tasks": train_tasks_count,
        "train_waves": train_names,
        "dev_waves": dev_names,
        "coverage": float(np.mean(train_coverage)),
        "coverage_min": float(np.min(train_coverage)),
        "dev_tasks": dev_tasks_count,
        "dev_tokens": int(sum(entries[(name, "dev")]["tokens"] for name in dev_names)),
        "selection": (
            f"equal mean of {dev_tasks_count} fixed-text dev replays across "
            f"{len(dev_names)} waves, width 5; single-token delivery = "
            "expected rounds from exact observed-prefix rejection replay "
            "(draft_renewal.evaluate via prefix_objective.replay)"
        ),
        "selection_metric": cfg["selection"]["metric"],
        "device": torch.cuda.get_device_name(0) if use_cuda else "cpu",
        "torch": str(torch.__version__),
        "cuda": torch.version.cuda,
        "python": platform.python_version(),
        "parameters": parameter_count,
        "history": rows,
        "best_score": float(best_score),
        "selected_epoch": int(best_epoch),
        "selected_training_time_wave_delivery": training_row["wave_delivery"],
        "reloaded_mean": float(reloaded_mean),
        "reloaded_summary": reloaded_summary,
        "reloaded_reports": reloaded_reports,
        "reload_tolerance": 0.01,
        "reload_difference": difference,
        "weights_sha256": weights_sha,
        "weights_file": best_path.name,
        "last_checkpoint_sha256": last_sha,
        "last_checkpoint_epoch": int(rows[-1]["epoch"]),
        "last_checkpoint_file": last_path.name,
        "completed_epochs": int(rows[-1]["epoch"]),
        "configured_epochs": cfg_epochs,
        "stopped_early": bool(stopped_early),
        "early_stop_patience": int(early_cfg["patience"]),
        "early_stop_min_epoch": epoch_min,
        "complete": bool(rows[-1]["complete"]),
        "optimizer_step_count": int(rows[-1]["optimizer_step_count"]),
        "total_optimizer_steps": int(sum(len(train_data) for _ in rows)),
        "init_sha256": init_sha,
        "init_manifest": "init.json",
        "initial_parameter_sha256": initial_digest,
        "data_manifest": "data-manifest.json",
        "data_manifest_sha256": manifest_sha,
        "vocab_file": "vocab.json",
        "vocab_file_sha256": vocab_file_sha,
        "vocab_ids_sha256": vocab_sha,
        "deployment_config": "config.json",
        "deployment_config_sha256": deploy_sha,
        "gpu_peak_allocated": gpu_peak,
        "gpu_peak_reserved": int(torch.cuda.max_memory_reserved()) if use_cuda else 0,
        "training_seconds": float(finished),
        "created_utc": utcnow(),
        "command": command_line(),
        "historical_receipts": mm.HISTORICAL_RECEIPTS,
        "limitations": list(LIMITATIONS),
    }
    card_sha = write_json_replace(out / "best.json", card)
    # The historical export loader must accept the same artifact unchanged.
    via_export_model, via_export_ids, via_card = export_loader.load_prefix(best_path)
    if not np.array_equal(via_export_ids, ids):
        raise RuntimeError("export_prefix loader shortlist mismatch")
    expected_folded_digest = mm.parameter_digest(
        {name: value.to(torch.float32) for name, value in reloaded_state["model"].items()}
    )
    if mm.parameter_digest(via_export_model.state_dict()) != expected_folded_digest:
        raise RuntimeError("export_prefix loaded parameters differ from best.pt payload")
    if via_card["weights_sha256"] != weights_sha:
        raise RuntimeError("export_prefix card digest mismatch")
    del via_export_model, via_export_ids, via_card

    dev_document = {
        "format": mm.DEV_FORMAT,
        "created_utc": utcnow(),
        "seed": seed,
        "architecture": architecture,
        "primary_metric": mm.PRIMARY_METRIC,
        "selection_description": card["selection"],
        "dev_tasks": dev_tasks_count,
        "dev_tokens": card["dev_tokens"],
        "dev_waves": dev_names,
        "best_epoch": int(best_epoch),
        "training_time_mean_delivery": float(best_score),
        "reloaded_mean_delivery": float(reloaded_mean),
        "absolute_difference": float(difference),
        "reload_tolerance": 0.01,
        "reloaded_summary": reloaded_summary,
        "training_time_wave_delivery": training_row["wave_delivery"],
        "training_time_wave_first_overlap": training_row["wave_first_overlap"],
        "reloaded_reports": reloaded_reports,
        "checkpoint_sha256": weights_sha,
        "reloaded_from": "best.pt (folded FP16 tensors cast to FP32 for replay)",
        "blind_used": False,
        "complete": bool(rows[-1]["complete"]),
    }
    dev_sha = write_json_replace(out / "dev.json", dev_document)

    training_document = {
        "format": mm.TRAINING_FORMAT,
        "created_utc": utcnow(),
        "seed": seed,
        "architecture": architecture,
        "initialization": mm.INITIALIZATION_TEXT,
        "parent_checkpoint": None,
        "hyperparameters": card["training"],
        "optimizer": card["optimizer"],
        "precision": card["precision"],
        "data": {
            "manifest": "data-manifest.json",
            "manifest_sha256": manifest_sha,
            "manifest_source": manifest_path.as_posix(),
            "train_waves": train_names,
            "dev_waves": dev_names,
            "train_tasks": train_tasks_count,
            "train_tokens": train_tokens,
            "dev_tasks": dev_tasks_count,
            "dev_tokens": card["dev_tokens"],
            "coverage_mean": float(np.mean(train_coverage)),
            "coverage_min": float(np.min(train_coverage)),
            "vocab_size": actual_vocab,
            "vocab_ids_sha256": vocab_sha,
            "historical_receipts": mm.HISTORICAL_RECEIPTS,
        },
        "model": {
            "config": model_cfg,
            "parameters": parameter_count,
            "deployment_config_sha256": deploy_sha,
            "initial_parameter_sha256": initial_digest,
            "best_folded_parameter_sha256": expected_folded_digest,
            "best_epoch": int(best_epoch),
            "best_score": float(best_score),
            "reloaded_mean_delivery": float(reloaded_mean),
            "reload_difference": float(difference),
        },
        "checkpoints": {
            "best_pt": {"file": "best.pt", "sha256": weights_sha, "epoch": int(best_epoch)},
            "last_pt": {"file": "last.pt", "sha256": last_sha, "epoch": int(rows[-1]["epoch"])},
            "init_json": {"file": "init.json", "sha256": init_sha},
            "chain": checkpoint_chain,
        },
        "artifacts": {
            "best.json": card_sha,
            "dev.json": dev_sha,
            "vocab.json": vocab_file_sha,
            "config.json": deploy_sha,
            "data-manifest.json": manifest_sha,
            "train.jsonl": sha(train_log_path),
        },
        "result": {
            "completed_epochs": int(rows[-1]["epoch"]),
            "configured_epochs": cfg_epochs,
            "stopped_early": bool(stopped_early),
            "complete": bool(rows[-1]["complete"]),
            "total_optimizer_steps": card["total_optimizer_steps"],
            "training_seconds": float(finished),
            "device": card["device"],
            "gpu_peak_allocated": gpu_peak,
            "gpu_peak_reserved": card["gpu_peak_reserved"],
        },
        "source_code": code_hashes,
        "command": command_line(),
        "limitations": list(LIMITATIONS),
    }
    training_sha = write_json_replace(out / "training.json", training_document)
    print(
        "selected",
        seed,
        "epoch",
        best_epoch,
        "train_mean",
        round(best_score, 5),
        "reloaded_mean",
        round(reloaded_mean, 5),
        "stopped_early",
        stopped_early,
        "complete",
        rows[-1]["complete"],
        "best_sha",
        weights_sha,
        "training_sha",
        training_sha,
        flush=True,
    )


def select(options) -> None:
    train_dir = Path(options.train).resolve()
    out = Path(options.out).resolve()
    if out.exists():
        raise FileExistsError(out)
    retain = Path(options.retain).resolve() if options.retain else None
    if retain is not None and retain.exists():
        raise FileExistsError(f"retain directory already exists: {retain}")
    seed_dirs = sorted(
        (path for path in train_dir.glob("seed-*") if path.is_dir()),
        key=lambda path: path.name,
    )
    if not seed_dirs:
        raise ValueError(f"no seed-* directories under {train_dir}")
    entries = []
    for directory in seed_dirs:
        for filename in (
            "best.pt",
            "best.json",
            "last.pt",
            "init.json",
            "dev.json",
            "training.json",
            "config.json",
            "vocab.json",
            "data-manifest.json",
            "train.jsonl",
        ):
            if not (directory / filename).is_file():
                raise FileNotFoundError(directory / filename)
        card = json.loads((directory / "best.json").read_text(encoding="utf-8"))
        dev = json.loads((directory / "dev.json").read_text(encoding="utf-8"))
        training = json.loads((directory / "training.json").read_text(encoding="utf-8"))
        if not card.get("complete") or not dev.get("complete"):
            raise ValueError(f"incomplete seed run: {directory}")
        best_sha = sha(directory / "best.pt")
        if best_sha != card["weights_sha256"]:
            raise ValueError(f"best.pt digest disagrees with card: {directory}")
        if card["seed"] != dev["seed"] or card["seed"] != training["seed"]:
            raise ValueError(f"seed identity mismatch: {directory}")
        if abs(float(card["reloaded_mean"]) - float(dev["reloaded_mean_delivery"])) > 1e-12:
            raise ValueError(f"dev/card reloaded mean mismatch: {directory}")
        if sha(directory / "data-manifest.json") != card["data_manifest_sha256"]:
            raise ValueError(f"data manifest digest mismatch: {directory}")
        if sha(directory / "last.pt") != card["last_checkpoint_sha256"]:
            raise ValueError(f"last.pt digest disagrees with card: {directory}")
        if sha(directory / "init.json") != card["init_sha256"]:
            raise ValueError(f"init.json digest disagrees with card: {directory}")
        entries.append(
            {
                "seed": int(card["seed"]),
                "directory": directory.as_posix(),
                "architecture": card["architecture"],
                "best_sha256": best_sha,
                "last_sha256": card["last_checkpoint_sha256"],
                "selected_epoch": int(card["selected_epoch"]),
                "completed_epochs": int(card["completed_epochs"]),
                "stopped_early": bool(card["stopped_early"]),
                "dev_tasks": int(card["dev_tasks"]),
                "dev_tokens": int(card["dev_tokens"]),
                "training_time_mean_delivery": float(card["best_score"]),
                "reloaded_mean_delivery": float(card["reloaded_mean"]),
                "reloaded_pooled_delivery": float(card["reloaded_summary"]["pooled_delivery"]),
                "reloaded_first_overlap": float(card["reloaded_summary"]["first_overlap"]),
                "reloaded_first_survival": float(card["reloaded_summary"]["first_survival"]),
                "wave_delivery": card["selected_training_time_wave_delivery"],
                "training_seconds": float(card["training_seconds"]),
                "gpu_peak_allocated": int(card["gpu_peak_allocated"]),
                "init_sha256": card["init_sha256"],
                "data_manifest_sha256": card["data_manifest_sha256"],
            }
        )
    if len({entry["architecture"] for entry in entries}) != 1:
        raise ValueError("cannot compare candidates with different architectures")
    if len({entry["dev_tasks"] for entry in entries}) != 1 or len(
        {entry["data_manifest_sha256"] for entry in entries}
    ) != 1:
        raise ValueError("candidates were not selected on the same dev set")
    ranking = sorted(
        entries,
        key=lambda item: (
            -item["reloaded_mean_delivery"],
            -item["training_time_mean_delivery"],
            item["seed"],
        ),
    )
    winner = ranking[0]
    selection_doc = {
        "format": mm.SELECTION_FORMAT,
        "created_utc": utcnow(),
        "criterion": {
            "primary": "reloaded_mean_delivery on the fixed dev split",
            "description": (
                "Mean single-token delivery across all dev tasks, measured by "
                "replaying the saved folded FP16 best.pt over the exact "
                "observed-prefix rejection process (prefix_objective.replay -> "
                "draft_renewal.evaluate), i.e. the actual retained weights "
                "rather than only the FP32 training-time model."
            ),
            "tie_breakers": [
                "higher training_time_mean_delivery",
                "lower seed",
            ],
            "wall_clock_round_timing_on_device": (
                "NOT_RUN at this stage: no APK/device measurement; training "
                "seconds are cost only and are not a deployment latency metric."
            ),
            "dev_tasks": entries[0]["dev_tasks"],
            "dev_tokens": entries[0]["dev_tokens"],
            "blind_used": False,
            "formal_pelican_used": False,
        },
        "candidates": entries,
        "ranking": [entry["seed"] for entry in ranking],
        "selected_seed": winner["seed"],
        "selected": winner,
        "spread": {
            "mean_delivery_min": min(entry["reloaded_mean_delivery"] for entry in entries),
            "mean_delivery_max": max(entry["reloaded_mean_delivery"] for entry in entries),
            "mean_delivery_range": max(entry["reloaded_mean_delivery"] for entry in entries)
            - min(entry["reloaded_mean_delivery"] for entry in entries),
        },
    }
    if retain is not None:
        retain.mkdir(parents=True, exist_ok=False)
        winner_dir = Path(winner["directory"])
        copies = {
            "best.pt": "candidate.pt",
            "best.json": "candidate.json",
            "last.pt": "last.pt",
            "init.json": "init.json",
            "config.json": "config.json",
            "vocab.json": "vocab.json",
            "training.json": "training.json",
            "data-manifest.json": "data-manifest.json",
            "dev.json": "dev.json",
        }
        retained = {}
        for source, target in copies.items():
            source_path = winner_dir / source
            target_path = retain / target
            shutil.copy2(source_path, target_path)
            source_sha = sha(source_path)
            if sha(target_path) != source_sha:
                raise RuntimeError(f"retained copy digest mismatch: {target}")
            retained[target] = {"source": source, "sha256": source_sha, "bytes": target_path.stat().st_size}
        if retained["candidate.pt"]["sha256"] != winner["best_sha256"]:
            raise RuntimeError("retained candidate.pt differs from winner best.pt")
        if retained["candidate.json"]["sha256"] != sha(winner_dir / "best.json"):
            raise RuntimeError("retained training card mismatch")
        selection_doc["retained"] = {
            "directory": retain.as_posix(),
            "byte_identical_copies": retained,
            "note": (
                "candidate.pt is a byte-identical copy of the winning seed's "
                "best.pt; candidate.json is its training card (the card name "
                "export_prefix.load_prefix expects).  Exported files "
                "(candidate.mca, export.json) are produced separately by "
                "export_v3_mobile.py."
            ),
        }
    selection_sha = write_json_new(out, selection_doc)
    if retain is not None:
        shutil.copy2(out, retain / "selection.json")
    print(
        "selected seed",
        winner["seed"],
        "reloaded_mean",
        round(winner["reloaded_mean_delivery"], 6),
        "training_mean",
        round(winner["training_time_mean_delivery"], 6),
        "ranking",
        selection_doc["ranking"],
        "selection",
        out,
        "sha256",
        selection_sha,
        "retained",
        retain.as_posix() if retain is not None else None,
        flush=True,
    )


def parser() -> argparse.ArgumentParser:
    root = argparse.ArgumentParser(description=__doc__)
    sub = root.add_subparsers(dest="command", required=True)

    manifest = sub.add_parser("manifest", help="validate traces and write splits.json")
    manifest.add_argument("--out", type=Path, required=True)
    manifest.add_argument(
        "--wave",
        action="append",
        default=[],
        help="NAME=DIRECTORY (default: wave1..wave4 at their actual work directories)",
    )
    manifest.add_argument("--l39", type=Path, default=DEFAULT_L39)
    manifest.add_argument("--l39-audit", type=Path, default=None)
    manifest.set_defaults(handler=build_manifest)

    train_parser = sub.add_parser("train", help="train one seed from random initialization")
    train_parser.add_argument("--init", choices=["random"], required=True)
    train_parser.add_argument("--manifest", type=Path, required=True)
    train_parser.add_argument("--config", type=Path, required=True)
    train_parser.add_argument("--seed", type=int, required=True)
    train_parser.add_argument("--out", type=Path, required=True)
    train_parser.add_argument("--resume", type=Path, default=None)
    train_parser.add_argument("--max-epochs", type=int, default=None)
    train_parser.add_argument("--device", choices=["cuda", "cpu"], default="cuda")
    train_parser.set_defaults(handler=train)

    select_parser = sub.add_parser("select", help="rank seeds and optionally retain the winner")
    select_parser.add_argument("--train", type=Path, required=True)
    select_parser.add_argument("--out", type=Path, required=True)
    select_parser.add_argument("--retain", type=Path, default=None)
    select_parser.set_defaults(handler=select)
    return root


def main(argv: list[str] | None = None) -> int:
    options = parser().parse_args(argv)
    options.handler(options)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
