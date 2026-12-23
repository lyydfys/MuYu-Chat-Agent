"""Record the source-hash correction without rewriting historical audit receipts."""

from __future__ import annotations

import hashlib
import json
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[5] / ".verify" / "qwen4-mobile" / "exp13"
OUTPUT = ROOT / "capture-wave2-provenance-correction.json"


def sha(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def main() -> None:
    observation_path = ROOT / "capture-wave2-runtime-observation.json"
    observation = json.loads(observation_path.read_text(encoding="utf-8"))
    if (
        observation.get("sourceEditedAfterStart") is not True
        or observation.get("executedSourceSnapshotPreserved") is not False
    ):
        raise ValueError("collector source observation does not support correction")
    capture_source = Path("tools/native/moe/draft/v3/capture_wave2.py")
    current_capture_hash = sha(capture_source)
    splits = {}
    for split in ("train", "dev"):
        path = ROOT / f"{split}-wave2-audit.json"
        proof = json.loads(path.read_text(encoding="utf-8"))
        if (
            proof["capture_script_sha256"] != current_capture_hash
            or proof["capture_script_current_sha256"] != current_capture_hash
            or proof["capture_process_observation"] != str(observation_path.resolve())
        ):
            raise ValueError(f"{split} historical receipt does not match observation")
        splits[split] = {
            "audit_receipt_sha256": sha(path),
            "previous_auditor_sha256": proof["auditor_sha256"],
            "reported_capture_source_sha256": proof["capture_script_sha256"],
            "executed_capture_source_sha256": None,
            "reason": (
                "The observation says the collector source changed after process start "
                "and no executed source snapshot was preserved."
            ),
        }
    correction = {
        "format": "MCAV3AUDITCORR01",
        "corrected_utc": datetime.now(timezone.utc).isoformat(),
        "observation_sha256": sha(observation_path),
        "capture_source_current_sha256": current_capture_hash,
        "audit_correction_tool_sha256": sha(Path(__file__)),
        "source_edited_after_collector_start": True,
        "executed_source_snapshot_preserved": False,
        "executed_capture_source_sha256": None,
        "splits": splits,
        "training_scope": "The teacher outputs and target-only distributions remain independently validated. The exact loaded Python collector source version is unknown.",
    }
    encoded = json.dumps(correction, indent=2, allow_nan=False) + "\n"
    if OUTPUT.exists():
        if OUTPUT.read_text(encoding="utf-8") != encoded:
            raise FileExistsError("correction receipt exists and differs")
    else:
        OUTPUT.write_text(encoded, encoding="utf-8")
    print(json.dumps(correction, indent=2))


if __name__ == "__main__":
    main()
