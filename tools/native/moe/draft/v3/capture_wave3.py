"""Capture and receipt original target-only Qwen4 traces for wave three."""

from __future__ import annotations

import hashlib
import json
import os
import struct
import subprocess
import time
from pathlib import Path

from prompts_wave3 import INPUTS, PROMPTS, write

ROOT = Path(__file__).resolve().parents[5] / ".verify" / "qwen4-mobile" / "exp13"
WORK = Path(os.environ.get("MCA_V3_WAVE3_WORK", "E:/mca-independent-v3-wave3-data"))
TARGET = Path("E:/model/qwen4-35b-a3b-hex/Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf")
LIMIT = 384
EXPECTED = {"train": 20, "dev": 8}


def sha(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


CAPTURE_SOURCE_SHA256 = sha(Path(__file__))


def require(condition: bool, message: str) -> None:
    if not condition:
        raise ValueError(message)


def main() -> None:
    if not PROMPTS.exists() and not INPUTS.exists():
        write()
    elif not PROMPTS.is_file() or not INPUTS.is_dir():
        raise ValueError("partial wave-three prompt preparation")
    manifest = json.loads(PROMPTS.read_text(encoding="utf-8"))
    require(
        manifest.get("splits") == {"train": 20, "dev": 8, "blind": 8},
        "wave-three prompt split changed",
    )
    for split, count in {**EXPECTED, "blind": 8}.items():
        selected = [item for item in manifest["tasks"] if item["split"] == split]
        prompt_binary = struct.pack("<i", count)
        for item in selected:
            encoded = item["prompt"].encode("utf-8")
            require(
                hashlib.sha256(encoded).hexdigest() == item["sha256"],
                "prompt manifest hash mismatch",
            )
            prompt_binary += struct.pack("<i", len(encoded)) + encoded
        require(
            len(selected) == count
            and (INPUTS / f"{split}.bin").read_bytes() == prompt_binary,
            f"{split} prompt binary differs from the manifest",
        )
    build = json.loads(
        (ROOT / "teacher-wave2-build.json").read_text(encoding="utf-8-sig")
    )
    for item in build:
        require(sha(Path(item["Path"])) == item["Hash"].lower(), "teacher build changed")
    executable = Path(os.environ["TEMP"]) / "mca-independent-v3-wave2-teacher" / "teacher-wave2.exe"
    require(sha(executable) == build[1]["Hash"].lower(), "teacher executable mismatch")
    assets = json.loads(
        Path(".verify/qwen4-mobile/exp10/assets.json").read_text(encoding="utf-8")
    )["assets"][:2]
    for item in assets:
        model_path = Path("E:/model/qwen4-35b-a3b-hex") / item["file"]
        require(
            model_path.stat().st_size == item["bytes"] and sha(model_path) == item["sha256"],
            "Qwen4 target asset changed",
        )
    WORK.mkdir(parents=True, exist_ok=True)
    require(
        __import__("shutil").disk_usage(WORK).free > 60 * 1024**2,
        "wave-three output requires at least 60 MiB free after allocation",
    )
    for split, count in EXPECTED.items():
        prompt_path = INPUTS / f"{split}.bin"
        output = WORK / f"{split}.bin"
        log = WORK / f"{split}.out"
        error_log = WORK / f"{split}.err"
        receipt_path = ROOT / f"{split}-wave3-capture.json"
        require(not receipt_path.exists(), f"{split} receipt already exists")
        require(
            not output.exists() and not log.exists() and not error_log.exists(),
            f"{split} output exists and needs review",
        )
        started = time.perf_counter()
        with log.open("xb") as stdout, error_log.open("xb") as stderr:
            subprocess.run(
                [
                    str(executable),
                    str(TARGET),
                    str(prompt_path),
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
        import sys

        sys.path.insert(0, str(Path(__file__).resolve().parent / "training"))
        from trace_validation import validate

        lengths = validate(output, count, LIMIT, log)
        selected = [item for item in manifest["tasks"] if item["split"] == split]
        receipt = {
            "format": "MCAV3WAVE3CAP01",
            "split": split,
            "output_sha256": sha(output),
            "output_bytes": output.stat().st_size,
            "log_sha256": sha(log),
            "error_log_sha256": sha(error_log),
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
            "prompt_manifest_sha256": sha(PROMPTS),
            "prompt_binary_sha256": sha(prompt_path),
            "prompt_hashes": [item["sha256"] for item in selected],
            "capture_script_sha256": CAPTURE_SOURCE_SHA256,
            "teacher_source_sha256": sha(Path("tools/native/moe/draft/v3/scratch_teacher.cpp")),
            "teacher_executable_sha256": sha(executable),
            "teacher_build_receipt_sha256": sha(ROOT / "teacher-wave2-build.json"),
            "target_assets": assets,
            "wave1_submodule": json.loads(
                Path(".verify/qwen4-mobile/exp12/train-capture-r2.json").read_text(
                    encoding="utf-8"
                )
            )["submodule"],
            "seconds": round(time.perf_counter() - started, 2),
            "blind_captured": False,
        }
        receipt_path.write_text(
            json.dumps(receipt, indent=2, allow_nan=False) + "\n", encoding="utf-8"
        )
        print(
            split,
            "captured",
            receipt["output_bytes"],
            "seconds",
            receipt["seconds"],
            flush=True,
        )


if __name__ == "__main__":
    main()
