"""Create a train/development-only view of the wave-three prompt manifest."""

from __future__ import annotations

import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[5] / ".verify" / "qwen4-mobile" / "exp13"
SOURCE = ROOT / "prompts-wave3.json"
OUTPUT = ROOT / "prompts-wave3-train-dev.json"


def sha(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def main() -> None:
    manifest = json.loads(SOURCE.read_text(encoding="utf-8"))
    rows = [item for item in manifest["tasks"] if item["split"] in ("train", "dev")]
    result = {
        "format": "MCAV3TRAINDEV01",
        "source_manifest_sha256": sha(SOURCE),
        "splits": {"train": 20, "dev": 8},
        "tasks": rows,
        "blind_entries_copied": False,
    }
    if len(rows) != 28 or any(row["split"] == "blind" for row in rows):
        raise ValueError("unexpected train/development prompt selection")
    encoded = json.dumps(result, indent=2) + "\n"
    if OUTPUT.exists():
        if OUTPUT.read_text(encoding="utf-8") != encoded:
            raise FileExistsError("train/development manifest already differs")
    else:
        OUTPUT.write_text(encoded, encoding="utf-8")
    print(
        json.dumps(
            {
                "format": result["format"],
                "source_manifest_sha256": result["source_manifest_sha256"],
                "train_dev_sha256": sha(OUTPUT),
                "task_count": len(rows),
                "blind_entries_copied": False,
            },
            indent=2,
        )
    )


if __name__ == "__main__":
    main()
