"""Collect additional original, target-only Qwen4 features for V3 training."""

from __future__ import annotations

import hashlib
import json
import os
import subprocess
import time
from pathlib import Path

from prompts_wave2 import INPUTS, PROMPTS, write

ROOT = Path(__file__).resolve().parents[5] / ".verify" / "qwen4-mobile" / "exp13"
WORK = Path(
    os.environ.get(
        "MCA_V3_WAVE2_WORK", Path(os.environ["TEMP"]) / "mca-independent-v3-wave2"
    )
)
EXP12 = Path(".verify/qwen4-mobile/exp12")
LIMIT = 384
TARGET = Path("E:/model/qwen4-35b-a3b-hex/Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf")


def sha(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def require(value: bool, message: str) -> None:
    if not value:
        raise ValueError(message)


def main() -> None:
    write()
    prompt_manifest = json.loads(PROMPTS.read_text(encoding="utf-8"))
    capture_build = json.loads(
        (ROOT / "teacher-wave2-build.json").read_text(encoding="utf-8-sig")
    )
    for record in capture_build:
        require(
            sha(Path(record["Path"])) == record["Hash"].lower(), "capture input changed"
        )
    executable = (
        Path(os.environ["TEMP"])
        / "mca-independent-v3-wave2-teacher"
        / "teacher-wave2.exe"
    )
    require(
        sha(executable) == capture_build[1]["Hash"].lower(),
        "teacher executable changed",
    )
    assets = json.loads(
        (Path(".verify/qwen4-mobile/exp10/assets.json")).read_text(encoding="utf-8")
    )
    require(len(assets["assets"]) >= 2, "missing target asset receipt")
    target_records = assets["assets"][:2]
    for record in target_records:
        path = Path("E:/model/qwen4-35b-a3b-hex") / record["file"]
        require(
            path.stat().st_size == record["bytes"] and sha(path) == record["sha256"],
            "target asset changed",
        )
    WORK.mkdir(parents=True, exist_ok=True)
    expected = {"train": 48, "dev": 8}
    for split, count in expected.items():
        prompts_path = INPUTS / f"{split}.bin"
        output = WORK / f"{split}.bin"
        log = WORK / f"{split}.out"
        proof = ROOT / f"{split}-wave2-capture.json"
        if proof.exists():
            receipt = json.loads(proof.read_text(encoding="utf-8"))
            require(receipt["sha256"] == sha(output), f"{split} capture changed")
            print(split, "already valid", output.stat().st_size, flush=True)
            continue
        require(
            not output.exists() and not log.exists(),
            f"unfinished {split} capture must be inspected",
        )
        started = time.perf_counter()
        with log.open("xb") as stdout, (WORK / f"{split}.err").open("xb") as stderr:
            subprocess.run(
                [
                    str(executable),
                    str(TARGET),
                    str(prompts_path),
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
        # Validate every target row, probability, feature and termination boundary.
        import sys

        sys.path.insert(0, str(Path(__file__).resolve().parent / "training"))
        from trace_validation import validate

        lengths = validate(output, count, LIMIT, log)
        receipt = {
            "format": "MCAV3P02",
            "split": split,
            "source": sha(Path("tools/native/moe/draft/v3/scratch_teacher.cpp")),
            "source_binary": sha(executable),
            "capture_script": sha(Path(__file__)),
            "build_script": sha(Path("tools/native/moe/draft/v3/compile_wave2.ps1")),
            "build_inputs": capture_build,
            "target_assets": target_records,
            "submodule": json.loads((EXP12 / "train-capture-r2.json").read_text())[
                "submodule"
            ],
            "prompt_manifest": sha(PROMPTS),
            "prompt_binary": sha(prompts_path),
            "prompt_ids": [
                x["sha256"] for x in prompt_manifest["tasks"] if x["split"] == split
            ],
            "sampler": {
                "seed": 42,
                "temperature": 0.6,
                "top_k": 20,
                "top_p": 0.9,
                "min_p": 0.0,
                "repeat_penalty": 1.05,
                "repeat_last_n": 64,
            },
            "horizon": LIMIT,
            "lengths": lengths,
            "trace_log": sha(log),
            "seconds": round(time.perf_counter() - started, 2),
            "sha256": sha(output),
        }
        proof.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
        print(
            split,
            "captured",
            output.stat().st_size,
            "seconds",
            receipt["seconds"],
            flush=True,
        )


if __name__ == "__main__":
    main()
