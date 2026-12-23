"""Independently audit a completed, target-only V3 wave-two capture."""

from __future__ import annotations

import hashlib
import json
import os
import struct
import subprocess
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[5] / ".verify" / "qwen4-mobile" / "exp13"
WORK = Path(
    os.environ.get(
        "MCA_V3_WAVE2_WORK", Path(os.environ["TEMP"]) / "mca-independent-v3-wave2"
    )
)
ASSET_ROOT = Path("E:/model/qwen4-35b-a3b-hex")
SPLITS = {"train": 48, "dev": 8}
LIMIT = 384


def sha(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def load(path: Path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def prompt_binary_tasks(path: Path) -> list[str]:
    raw = path.read_bytes()
    if len(raw) < 4:
        raise ValueError("prompt binary is truncated")
    count = struct.unpack_from("<i", raw)[0]
    if count <= 0:
        raise ValueError("prompt binary has no tasks")
    cursor = 4
    result = []
    for _ in range(count):
        if cursor + 4 > len(raw):
            raise ValueError("prompt binary misses a length")
        size = struct.unpack_from("<i", raw, cursor)[0]
        cursor += 4
        if size <= 0 or cursor + size > len(raw):
            raise ValueError("prompt binary has an invalid length")
        prompt = raw[cursor : cursor + size]
        cursor += size
        prompt.decode("utf-8", errors="strict")
        result.append(hashlib.sha256(prompt).hexdigest())
    if cursor != len(raw):
        raise ValueError("prompt binary has trailing bytes")
    return result


def current_submodule() -> dict[str, str]:
    head = subprocess.check_output(
        ["git", "-C", "third_party/llama.cpp", "rev-parse", "HEAD"], text=True
    ).strip()
    diff = subprocess.check_output(
        ["git", "-C", "third_party/llama.cpp", "diff", "--binary"]
    )
    return {"head": head, "diff": hashlib.sha256(diff).hexdigest()}


def audit(split: str) -> dict:
    if split not in SPLITS:
        raise ValueError("only train and dev captures may be audited")

    prompts_path = ROOT / "prompts-wave2.json"
    prompt_binary = ROOT / "teacher-wave2" / f"{split}.bin"
    source = Path("tools/native/moe/draft/v3/scratch_teacher.cpp")
    capture_source = Path("tools/native/moe/draft/v3/capture_wave2.py")
    build_receipt_path = ROOT / "teacher-wave2-build.json"
    manifest = load(prompts_path)
    require(manifest["splits"] == {"train": 48, "dev": 8, "blind": 8}, "prompt split changed")
    task_ids = [
        item["sha256"] for item in manifest["tasks"] if item["split"] == split
    ]
    require(len(task_ids) == SPLITS[split], "prompt count mismatch")
    require(
        prompt_binary_tasks(ROOT / "teacher-wave2" / f"{split}.bin") == task_ids,
        "prompt binary differs from original prompt manifest",
    )

    build = load(build_receipt_path)
    require(len(build) >= 2, "incomplete native build receipt")
    for item in build:
        require(sha(Path(item["Path"])) == item["Hash"].lower(), "native build input changed")
    require(sha(source) == build[0]["Hash"].lower(), "teacher source differs from build")
    executable = Path(build[1]["Path"])
    require(executable.is_file(), "teacher executable missing")

    asset_receipt = load(Path(".verify/qwen4-mobile/exp10/assets.json"))["assets"][:2]
    for item in asset_receipt:
        target = ASSET_ROOT / item["file"]
        require(
            target.stat().st_size == item["bytes"] and sha(target) == item["sha256"],
            "target model asset changed",
        )

    # Do not report today's file hash as the loaded program when the source
    # changed after the collector started. Older observations used camelCase.
    capture_source_hash = None
    capture_source_note = "Executed capture source hash is unavailable."
    observation_path = ROOT / "capture-wave2-runtime-observation.json"
    if observation_path.exists():
        observation = load(observation_path)
        edited = observation.get(
            "sourceEditedAfterStart",
            observation.get("source_edited_after_start", True),
        )
        snapshot = observation.get("executedSourceSnapshotPreserved", False)
        snapshot_hash = observation.get("executedSourceSha256")
        if edited and snapshot and isinstance(snapshot_hash, str) and len(snapshot_hash) == 64:
            capture_source_hash = snapshot_hash.lower()
            capture_source_note = "Hash of the preserved collector source snapshot."
        elif not edited:
            capture_source_hash = sha(capture_source)
            capture_source_note = "Source was reported unchanged while the collector was running."
        else:
            capture_source_note = (
                "Collector source changed after process start and its loaded bytes were not preserved; "
                "the current source hash is not the executed version."
            )

    output = WORK / f"{split}.bin"
    log = WORK / f"{split}.out"
    raw_receipt_path = ROOT / f"{split}-wave2-capture.json"
    raw_receipt = load(raw_receipt_path) if raw_receipt_path.exists() else None

    # Import the strict row validator without importing the collector module.
    import sys

    sys.path.insert(0, str(Path(__file__).resolve().parent / "training"))
    from trace_validation import validate

    lengths = validate(output, SPLITS[split], LIMIT, log)
    require(len(lengths) == SPLITS[split], "capture task count mismatch")

    inherited = load(Path(".verify/qwen4-mobile/exp12/train-capture-r2.json"))[
        "submodule"
    ]
    receipt = {
        "format": "MCAV3AUDIT01",
        "split": split,
        "audited_utc": datetime.now(timezone.utc).isoformat(),
        "output": str(output.resolve()),
        "output_sha256": sha(output),
        "output_bytes": output.stat().st_size,
        "trace_log": str(log.resolve()),
        "trace_log_sha256": sha(log),
        "lengths": lengths,
        "horizon": LIMIT,
        "target_only_sampler": {
            "seed": 42,
            "temperature": 0.6,
            "top_k": 20,
            "top_p": 0.9,
            "min_p": 0.0,
            "repeat_penalty": 1.05,
            "repeat_last_n": 64,
        },
        "prompt_manifest_sha256": sha(prompts_path),
        "prompt_binary_sha256": sha(prompt_binary),
        "prompt_task_hashes": task_ids,
        "teacher_source_sha256": sha(source),
        "teacher_executable_sha256": sha(executable),
        "teacher_build_receipt_sha256": sha(build_receipt_path),
        "teacher_build_inputs": build,
        "capture_script_sha256": capture_source_hash,
        "capture_script_hash_note": capture_source_note,
        "capture_script_current_sha256": sha(capture_source),
        "capture_process_observation": (
            str(observation_path.resolve()) if observation_path.exists() else None
        ),
        "target_assets": asset_receipt,
        "submodule_at_wave1": inherited,
        "submodule_at_audit": current_submodule(),
        "base_receipt_sha256": sha(raw_receipt_path) if raw_receipt_path.exists() else None,
        "base_receipt_fields": sorted(raw_receipt) if raw_receipt else [],
        "blind_split_read": False,
        "validator_sha256": sha(Path("tools/native/moe/draft/v3/training/trace_validation.py")),
        "auditor_sha256": sha(Path(__file__)),
    }
    audit_path = ROOT / f"{split}-wave2-audit.json"
    encoded = json.dumps(receipt, indent=2, allow_nan=False) + "\n"
    if audit_path.exists():
        require(audit_path.read_text(encoding="utf-8") == encoded, "audit receipt already exists and differs")
    else:
        audit_path.write_text(encoded, encoding="utf-8")
    print(split, "audited", receipt["output_bytes"], "rows", sum(lengths), flush=True)
    return receipt


if __name__ == "__main__":
    import argparse

    parser = argparse.ArgumentParser()
    parser.add_argument("split", choices=tuple(SPLITS))
    args = parser.parse_args()
    audit(args.split)
