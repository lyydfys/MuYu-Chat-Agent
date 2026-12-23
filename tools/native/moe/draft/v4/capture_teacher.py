"""Capture and validate fresh target-only V4 traces in resumable task shards."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import struct
import subprocess
import sys
import time
from datetime import datetime, timezone
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[4] / ".verify/qwen4-mobile/exp17-v4-independent-20261219"
DEFAULT_TEACHER = Path(os.environ.get("TEMP", "C:/Temp")) / "mca-independent-v3-wave2-teacher" / "teacher-wave2.exe"
MIXED = ROOT.parent / "exp18-v4-attn-mix-20261219"
DEFAULT_TARGET = Path("E:/model/qwen4-35b-a3b-hex/Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf")
TARGET_FILES = [
    {
        "path": "E:/model/qwen4-35b-a3b-hex/Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf",
        "bytes": 12_922_970_208,
        "sha256": "e9e21a445df8efd4824ec5dc7c5a907cc9c84d17e48ed7760d698efbcf225089",
    },
    {
        "path": "E:/model/qwen4-35b-a3b-hex/Qwen4-35B-A3B-HEXQ2K-00002-of-00002.gguf",
        "bytes": 11_520_258_240,
        "sha256": "419b93856e79a6f2338160d98d3b6b75042c57786af92c3010405b7b808dc4b4",
    },
]


def digest(path: Path) -> str:
    value = hashlib.sha256()
    with Path(path).open("rb") as stream:
        for block in iter(lambda: stream.read(4 * 1024 * 1024), b""):
            value.update(block)
    return value.hexdigest()


def atomic_json(path: Path, value: dict) -> None:
    pending = path.with_suffix(path.suffix + ".tmp")
    pending.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    os.replace(pending, path)


def mixed_teacher(build):
    data = json.loads(build.read_text(encoding="utf-8-sig"))
    if data.get("format") != "MCA-V4-ATTN-MIX-BUILD-01":
        raise ValueError("wrong teacher build")
    paths = {}
    for row in data["inputs"] + [data["binary"]]:
        path = Path(row["Path"]).resolve()
        if digest(path) != row["Hash"].lower():
            raise ValueError(f"teacher input changed {path.name}")
        paths[path.name] = path
    if (paths["attn_mix_teacher.cpp"] != HERE / "attn_mix_teacher.cpp" or
            paths["build_attn_mix.ps1"] != HERE / "build_attn_mix.ps1" or
            paths["attn_mix_teacher.exe"] != build.parent.resolve() / "attn_mix_teacher.exe"):
        raise ValueError("teacher, source and build must agree")
    return paths["attn_mix_teacher.exe"]


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--teacher", type=Path, default=DEFAULT_TEACHER)
    parser.add_argument("--target", type=Path, default=DEFAULT_TARGET)
    parser.add_argument("--mixed-build", type=Path)
    parser.add_argument("--only", choices=("train", "dev", "all"), default="all")
    parser.add_argument("--shard", action="append", default=[])
    args = parser.parse_args()
    from verify_target import validate_receipt
    validate_receipt(ROOT / "verified-target.json")
    if args.target.resolve() != DEFAULT_TARGET.resolve():
        raise ValueError("target path differs from full-model receipt")
    root = MIXED if args.mixed_build else ROOT
    if args.mixed_build:
        args.teacher = mixed_teacher(args.mixed_build)
    elif args.teacher.resolve() != DEFAULT_TEACHER.resolve():
        raise ValueError("unbound teacher executable")
    if not args.teacher.is_file() or not args.target.is_file():
        raise FileNotFoundError("target-only teacher executable or Qwen4 target shard is absent")

    prompts_path = ROOT / "prompts.json"
    prompts = json.loads(prompts_path.read_text(encoding="utf-8"))
    teacher_hash = digest(args.teacher)
    source = HERE / "attn_mix_teacher.cpp" if args.mixed_build else HERE.parent / "v3" / "scratch_teacher.cpp"
    source_hash = digest(source)
    if args.target.stat().st_size != TARGET_FILES[0]["bytes"]:
        raise ValueError("first target shard size differs from the audited Qwen4 asset")
    for item in TARGET_FILES:
        asset = Path(item["path"])
        if not asset.is_file() or asset.stat().st_size != item["bytes"]:
            raise ValueError(f"target shard size mismatch: {asset}")

    sys.path.insert(0, str(HERE.parent / "v3" / "training"))
    from trace_validation import validate

    root.mkdir(exist_ok=True, parents=True)
    receipt_path = root / "teacher-capture.json"
    receipt = {
        "format": "MCA-V4-TARGET-CAPTURE-01",
        "created_utc": datetime.now(timezone.utc).isoformat(),
        "purpose": "fresh target-only training and development traces for a self-initialized draft",
        "target": TARGET_FILES,
        "teacher": {
            "path": str(args.teacher.resolve()),
            "bytes": args.teacher.stat().st_size,
            "sha256": teacher_hash,
            "source": source.as_posix(),
            "source_sha256": source_hash,
            "historical_build_receipt": "MISSING",
            "limitation": "The standalone teacher binary predates this receipt. Its exact compiler and link inputs cannot be reconstructed from the current checkout.",
        },
        "sampling": {
            "seed_per_task": 42,
            "temperature": 0.6,
            "top_k": 20,
            "top_p": 0.9,
            "min_p": 0.0,
            "repeat_penalty": 1.05,
            "repeat_last_n": 64,
            "target_only": True,
            "draft_loaded": False,
            "mtp_loaded": False,
            "feature_taps": [20, 24, 28, 32, 36],
            "feature_source": "attn_mix" if args.mixed_build else "stream_mean",
        },
        "prompts": {
            "path": prompts_path.as_posix(),
            "sha256": digest(prompts_path),
            "source": prompts.get("source"),
            "counts": prompts["split_counts"],
        },
        "blind_used_for_capture": False,
        "runs": {},
    }
    if args.mixed_build:
        receipt["teacher"].update(build=args.mixed_build.resolve().as_posix(),
                                  build_sha256=digest(args.mixed_build), historical_build_receipt="PRESENT")
        del receipt["teacher"]["limitation"]
    if receipt_path.is_file():
        previous = json.loads(receipt_path.read_text(encoding="utf-8"))
        previous["sampling"].setdefault("feature_source", "stream_mean")
        if (
            previous.get("teacher", {}).get("sha256") != teacher_hash
            or previous["sampling"] != receipt["sampling"]
            or previous["teacher"]["source_sha256"] != source_hash
            or previous.get("prompts", {}).get("sha256") != receipt["prompts"]["sha256"]
            or previous.get("target") != TARGET_FILES
        ):
            raise ValueError("capture receipt identity changed")
        receipt["runs"] = previous.get("runs", {})
        receipt["created_utc"] = previous["created_utc"]
        for name, record in receipt["runs"].items():
            if any(digest(Path(record[k])) != record[k + "_sha256"] for k in ("trace", "stdout", "stderr")):
                raise ValueError(f"previous capture changed: {name}")
            if args.mixed_build and b"MCA_V4_FEATURES=attn_mix" not in Path(record["stderr"]).read_bytes().splitlines():
                raise ValueError("missing mixed feature marker")

    selections = ("train", "dev") if args.only == "all" else (args.only,)
    for split in selections:
        for item in prompts["binary_shards"][split]:
            name = item["name"]
            if args.shard and name not in args.shard:
                continue
            if name in receipt["runs"]:
                print("already validated", name, flush=True)
                continue
            prompt_path = Path(item["path"])
            if digest(prompt_path) != item["sha256"]:
                raise ValueError(f"prompt binary digest changed: {name}")
            raw_count = struct.unpack("<i", prompt_path.read_bytes()[:4])[0]
            if raw_count != item["count"]:
                raise ValueError(f"prompt count differs from manifest: {name}")
            cap = 512 if split == "train" else 256
            output_root = root / "traces"
            output_root.mkdir(parents=True, exist_ok=True)
            output_dir = output_root / name
            if output_dir.exists():
                attempt = 1
                while (output_root / f"{name}-attempt-{attempt:02d}").exists():
                    attempt += 1
                output_dir = output_root / f"{name}-attempt-{attempt:02d}"
            output_dir.mkdir(parents=False, exist_ok=False)
            binary = output_dir / f"{split}.bin"
            stdout_path = output_dir / f"{split}.out"
            stderr_path = output_dir / f"{split}.err"
            command = [
                str(args.teacher.resolve()),
                str(args.target.resolve()),
                str(prompt_path.resolve()),
                str(binary.resolve()),
                str(cap),
                "0",
                str(item["count"]),
                str(cap),
            ]
            started = time.perf_counter()
            print("capture", name, "tasks", item["count"], "cap", cap, flush=True)
            with stdout_path.open("xb") as stdout, stderr_path.open("xb") as stderr:
                result = subprocess.run(command, stdout=stdout, stderr=stderr, check=False)
            elapsed = time.perf_counter() - started
            if result.returncode:
                raise RuntimeError(f"teacher failed on {name} with exit code {result.returncode}")
            if args.mixed_build and b"MCA_V4_FEATURES=attn_mix" not in stderr_path.read_bytes().splitlines():
                raise ValueError("missing mixed feature marker")
            validate_receipt(ROOT / "verified-target.json")
            rows = validate(binary, item["count"], cap, stdout_path)
            records = re.findall(
                r"task=(\d+) rows=(\d+) eog=(\d+) total=(\d+)",
                stdout_path.read_text(encoding="utf-8"),
            )
            if len(records) != item["count"] or [int(row[0]) for row in records] != list(range(item["count"])):
                raise ValueError(f"teacher task log is incomplete: {name}")
            receipt["runs"][name] = {
                "split": split,
                "tasks": item["count"],
                "tokens": int(sum(rows)),
                "cap": cap,
                "prompt_input": prompt_path.as_posix(),
                "prompt_sha256": item["sha256"],
                "trace": binary.as_posix(),
                "trace_bytes": binary.stat().st_size,
                "trace_sha256": digest(binary),
                "stdout": stdout_path.as_posix(),
                "stdout_sha256": digest(stdout_path),
                "stderr": stderr_path.as_posix(),
                "stderr_sha256": digest(stderr_path),
                "returncode": result.returncode,
                "validation": "PASS",
                "elapsed_seconds": elapsed,
                "tokens_per_second_capture": int(sum(rows)) / max(elapsed, 1.0e-9),
            }
            atomic_json(receipt_path, receipt)
            print(
                "validated",
                name,
                "tokens",
                sum(rows),
                "seconds",
                round(elapsed, 1),
                "teacher_tokens_s",
                round(int(sum(rows)) / max(elapsed, 1.0e-9), 2),
                flush=True,
            )
    receipt["updated_utc"] = datetime.now(timezone.utc).isoformat()
    atomic_json(receipt_path, receipt)
    print("capture receipt", receipt_path, "runs", len(receipt["runs"]), flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
