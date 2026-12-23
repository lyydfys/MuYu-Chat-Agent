"""Bind training to verified target-only samples. The blind split is unavailable here."""

import hashlib
import json
from pathlib import Path

from data import read


def sha(path):
    with Path(path).open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def require_new(output):
    for path in (output, output.with_suffix(".json"), output.with_suffix(".pending")):
        if path.exists():
            raise FileExistsError(path)


def verified(root, work, split):
    if split not in ("train", "dev"):
        raise ValueError("unavailable split")
    meta = json.loads((root / (split + "-capture-r2.json")).read_text(encoding="utf-8"))
    assets = json.loads((root / "target-hashes.json").read_text(encoding="utf-8-sig"))
    path = work / (split + ".bin")
    if (
        meta["format"] != "MCAV3P02"
        or meta["sha256"] != sha(path)
        or meta["last_split"] != split
        or meta["prompt_manifest"] != sha(root / "prompts.json")
        or meta["prompt_binary"][split] != sha(root / "teacher" / (split + ".bin"))
        or meta["target_assets"]
        != [{k: a[k] for k in ("file", "bytes", "sha256")} for a in assets]
        or meta["source"] != sha(Path("tools/native/moe/draft/v3/scratch_teacher.cpp"))
    ):
        raise ValueError("teacher provenance mismatch")
    tasks = read(path, split)
    if [len(t.chosen) for t in tasks] != meta["lengths"] or len(tasks) != {
        "train": 32,
        "dev": 8,
    }[split]:
        raise ValueError("task length mismatch")
    return tasks


def freeze_weights(model):
    return {
        k: v.detach().to(device="cpu", copy=True) for k, v in model.state_dict().items()
    }
