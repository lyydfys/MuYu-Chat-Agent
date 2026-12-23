"""Assemble validated trace shards into four small-memory training waves."""

from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path

ROOT = Path(__file__).resolve().parents[5] / ".verify/qwen4-mobile/exp17-v4-independent-20261219"


def digest(path: Path) -> str:
    value = hashlib.sha256()
    with Path(path).open("rb") as stream:
        for block in iter(lambda: stream.read(4 * 1024 * 1024), b""):
            value.update(block)
    return value.hexdigest()


def link(source: Path, destination: Path, expected: str) -> dict:
    if not source.is_file() or digest(source) != expected:
        raise ValueError(f"capture trace missing or changed: {source}")
    if destination.exists():
        raise FileExistsError(destination)
    destination.parent.mkdir(parents=True, exist_ok=True)
    os.link(source, destination)
    if digest(destination) != expected:
        raise RuntimeError(f"hard-link integrity check failed: {destination}")
    return {
        "path": destination.as_posix(),
        "source": source.as_posix(),
        "bytes": destination.stat().st_size,
        "sha256": expected,
        "same_file_id": os.stat(source).st_ino == os.stat(destination).st_ino,
    }


def main() -> None:
    prompts = json.loads((ROOT / "prompts.json").read_text(encoding="utf-8"))
    capture_path = ROOT / "teacher-capture.json"
    capture = json.loads(capture_path.read_text(encoding="utf-8"))
    wave_docs = []
    for index in range(4):
        train_name = f"train-{index:02d}"
        dev_name = f"dev-{index:02d}"
        if train_name not in capture["runs"] or dev_name not in capture["runs"]:
            raise ValueError(f"validated traces are incomplete for wave {index}")
        train_run = capture["runs"][train_name]
        dev_run = capture["runs"][dev_name]
        wave = ROOT / "traces" / f"wave-{index:02d}"
        wave.mkdir(parents=True, exist_ok=False)
        entries = {
            "train": link(Path(train_run["trace"]), wave / "train.bin", train_run["trace_sha256"]),
            "train.out": link(Path(train_run["stdout"]), wave / "train.out", train_run["stdout_sha256"]),
            "train.err": link(Path(train_run["stderr"]), wave / "train.err", train_run["stderr_sha256"]),
            "dev": link(Path(dev_run["trace"]), wave / "dev.bin", dev_run["trace_sha256"]),
            "dev.out": link(Path(dev_run["stdout"]), wave / "dev.out", dev_run["stdout_sha256"]),
            "dev.err": link(Path(dev_run["stderr"]), wave / "dev.err", dev_run["stderr_sha256"]),
        }
        wave_docs.append(
            {
                "name": f"v4-{index:02d}",
                "directory": wave.as_posix(),
                "train_prompt_indices": [index * 32 + i for i in range(prompts["binary_shards"]["train"][index]["count"])],
                "dev_prompt_indices": [index * 4 + i for i in range(4)],
                "files": entries,
            }
        )
    receipt = {
        "format": "MCA-V4-DATA-WAVES-01",
        "prompt_manifest_sha256": hashlib.sha256((ROOT / "prompts.json").read_bytes()).hexdigest(),
        "capture_receipt_sha256": hashlib.sha256(capture_path.read_bytes()).hexdigest(),
        "purpose": "fresh target-only training and dev data; blind prompt split excluded",
        "waves": wave_docs,
    }
    output = ROOT / "data-waves.json"
    if output.exists():
        raise FileExistsError(output)
    output.write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"output": output.as_posix(), "waves": len(wave_docs), "all_hardlinks_verified": all(f["same_file_id"] for w in wave_docs for f in w["files"].values())}, indent=2))


if __name__ == "__main__":
    main()
