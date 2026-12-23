"""Prepare a held-out benchmark whose prompt text is kept out of training."""

import hashlib
import json
import struct
from pathlib import Path

ROOT = Path(".verify/qwen4-mobile/exp13")
BLIND = [
    "Write a Python streaming binary patch applier with bounded memory, overlapping-copy rejection, checksum verification, and exact failure offsets.",
    "Implement a Rust lock-free read-mostly registry with generation numbers, snapshot iteration, reclamation, and loom-style tests.",
    "Build a TypeScript query planner for joins and filters that estimates cost, preserves stable ordering, and explains rejected plans.",
    "Create a Kotlin incremental UTF-8 decoder that carries incomplete sequences across chunks and maps output positions to input bytes.",
    "Implement a C++20 journal reader with record checksums, sequence gaps, partial-write recovery, and a deterministic repair report.",
    "Write a Go scheduler for recurring local-time jobs that handles daylight-saving gaps, duplicate runs, cancellation, and fake-clock tests.",
    "Create a Java streaming JSON redactor with nested path rules, bounded token buffers, source locations, and atomic output.",
    "Build a single-file HTML and SVG animation of a pelican riding a bicycle, with realistic spinning wheels, pause, and adjustable cadence.",
]
if __name__ == "__main__":
    manifest = {"format": "MCAV3BLINDPROMPTS01", "split": "blind", "tasks": []}
    raw = bytearray(struct.pack("<i", len(BLIND)))
    for i, p in enumerate(BLIND):
        b = p.encode()
        manifest["tasks"].append(
            {"index": i, "prompt": p, "sha256": hashlib.sha256(b).hexdigest()}
        )
        raw.extend(struct.pack("<i", len(b)))
        raw.extend(b)
    (ROOT / "prompts-wave4-blind.json").write_text(
        json.dumps(manifest, indent=2) + "\n", encoding="utf-8"
    )
    path = ROOT / "teacher-wave4" / "blind.bin"
    path.write_bytes(raw)
    print(path, hashlib.sha256(raw).hexdigest())
