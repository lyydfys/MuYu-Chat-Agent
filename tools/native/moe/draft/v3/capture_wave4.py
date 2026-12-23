"""Collect a fourth independently authored target-only training wave."""

from __future__ import annotations

import hashlib
import json
import os
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(".verify/qwen4-mobile/exp13")
WORK = Path(os.environ.get("MCA_V3_WAVE4_WORK", "C:/mca-independent-v3-wave4-data"))
TARGET = Path("E:/model/qwen4-35b-a3b-hex/Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf")
LIMIT = 128
SPLITS = {"train": 24, "dev": 8}


def sha(p):
    with Path(p).open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def require(x, m):
    if not x:
        raise ValueError(m)


def main():
    source = Path("tools/native/moe/draft/v3/prompts_wave4.py")
    writer = ROOT / "prompts-wave4-train-dev.json"
    manifests = {
        s: json.loads((ROOT / f"prompts-wave4-{s}.json").read_text()) for s in SPLITS
    }
    for split, count in SPLITS.items():
        manifest = manifests[split]
        binary = ROOT / "teacher-wave4" / f"{split}.bin"
        require(
            manifest["split"] == split
            and manifest["format"] == "MCAV3PROMPTS01"
            and len(manifest["tasks"]) == count,
            "invalid prompt manifest",
        )
        raw = binary.read_bytes()
        cursor = 4
        require(
            int.from_bytes(raw[:4], "little", signed=True) == count,
            "prompt binary count",
        )
        for item in manifest["tasks"]:
            n = int.from_bytes(raw[cursor : cursor + 4], "little", signed=True)
            cursor += 4
            encoded = raw[cursor : cursor + n]
            cursor += n
            require(
                hashlib.sha256(encoded).hexdigest() == item["sha256"],
                "prompt hash mismatch",
            )
        require(cursor == len(raw), "trailing prompt bytes")
    split_manifest = {
        "format": "MCAV3TRAINDEV01",
        "splits": SPLITS,
        "train": sha(ROOT / "prompts-wave4-train.json"),
        "dev": sha(ROOT / "prompts-wave4-dev.json"),
    }
    if not writer.exists():
        writer.write_text(json.dumps(split_manifest, indent=2) + "\n", encoding="utf-8")
    require(
        json.loads(writer.read_text()) == split_manifest, "train/dev manifest changed"
    )
    build = json.loads(
        (ROOT / "teacher-wave2-build.json").read_text(encoding="utf-8-sig")
    )
    for item in build:
        require(sha(item["Path"]) == item["Hash"].lower(), "teacher build drift")
    exe = (
        Path(os.environ["TEMP"])
        / "mca-independent-v3-wave2-teacher"
        / "teacher-wave2.exe"
    )
    require(sha(exe) == build[1]["Hash"].lower(), "teacher executable drift")
    assets = json.loads(
        Path(".verify/qwen4-mobile/exp10/assets.json").read_text(encoding="utf-8")
    )["assets"][:2]
    for item in assets:
        path = Path("E:/model/qwen4-35b-a3b-hex") / item["file"]
        require(
            path.stat().st_size == item["bytes"] and sha(path) == item["sha256"],
            "target shard drift",
        )
    WORK.mkdir(parents=True, exist_ok=True)
    require(
        __import__("shutil").disk_usage(WORK).free > 220 * 1024**2,
        "wave4 needs 220 MiB free",
    )
    for split, count in SPLITS.items():
        output = WORK / f"{split}.bin"
        log = WORK / f"{split}.out"
        err = WORK / f"{split}.err"
        receipt = ROOT / f"{split}-wave4-capture.json"
        require(
            not any(p.exists() for p in (output, log, err, receipt)),
            f"existing wave4 {split} output",
        )
        start = time.perf_counter()
        with log.open("xb") as stdout, err.open("xb") as stderr:
            subprocess.run(
                [
                    str(exe),
                    str(TARGET),
                    str(ROOT / "teacher-wave4" / f"{split}.bin"),
                    str(output),
                    str(LIMIT),
                    "0",
                    str(count),
                    str(LIMIT),
                ],
                stdout=stdout,
                stderr=stderr,
                check=True,
            )
        sys.path.insert(0, str(Path("tools/native/moe/draft/v3/training").resolve()))
        from trace_validation import validate

        lengths = validate(output, count, LIMIT, log)
        data = {
            "format": "MCAV3WAVE4CAP01",
            "split": split,
            "limit": LIMIT,
            "output_sha256": sha(output),
            "output_bytes": output.stat().st_size,
            "log_sha256": sha(log),
            "error_sha256": sha(err),
            "lengths": lengths,
            "prompt_manifest_sha256": sha(ROOT / f"prompts-wave4-{split}.json"),
            "prompt_binary_sha256": sha(ROOT / "teacher-wave4" / f"{split}.bin"),
            "capture_source_sha256": sha(Path(__file__)),
            "prompt_source_sha256": sha(source),
            "teacher_source_sha256": sha(
                Path("tools/native/moe/draft/v3/scratch_teacher.cpp")
            ),
            "teacher_executable_sha256": sha(exe),
            "teacher_build_receipt_sha256": sha(ROOT / "teacher-wave2-build.json"),
            "target_assets": assets,
            "seconds": round(time.perf_counter() - start, 2),
            "blind_captured": False,
        }
        receipt.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")
        print(
            split,
            "rows",
            sum(lengths),
            "bytes",
            data["output_bytes"],
            "seconds",
            data["seconds"],
            flush=True,
        )


if __name__ == "__main__":
    main()
