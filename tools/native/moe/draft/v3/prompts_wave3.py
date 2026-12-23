"""Original third-wave prompts for independent Qwen4 draft distillation."""

from __future__ import annotations

import hashlib
import json
import struct
from pathlib import Path

ROOT = Path(__file__).resolve().parents[5] / ".verify" / "qwen4-mobile" / "exp13"
PROMPTS = ROOT / "prompts-wave3.json"
INPUTS = ROOT / "teacher-wave3"

TRAIN = [
    "Write a Python command line tool that scans newline-delimited JSON, validates a schema, and reports errors with exact byte offsets while streaming.",
    "Implement a Rust bounded channel with close semantics, cancellation, fairness, and deterministic tests using a fake clock.",
    "Create a Kotlin parser for a compact query language with nested groups, escaped strings, source spans, and recovery from malformed input.",
    "Build a TypeScript incremental CSV reader that handles quoted newlines, UTF-8 chunk splits, backpressure, and line diagnostics.",
    "Implement a C++20 thread-safe LRU cache with weighted capacity, stable eviction, and property tests against a reference model.",
    "Write a Go content-addressed file store with atomic writes, checksum verification, concurrent reads, and crash recovery.",
    "Create a Java interval scheduler that handles daylight-saving transitions, overlapping reservations, cancellation, and stable ordering.",
    "Implement a Python SQLite migration runner with per-step checksums, transactional upgrades, interruption recovery, and tests.",
    "Write a Rust binary protocol decoder with version negotiation, bounded varints, checksum validation, and precise truncation errors.",
    "Build a C++20 UTF-8 tokenizer that returns byte spans, rejects malformed sequences, and never reads outside the input buffer.",
    "Create a TypeScript dependency planner that reports cycle paths, missing nodes, and a deterministic topological execution order.",
    "Implement a Kotlin append-only event log with checksummed records, snapshot compaction, replay after a partial final write, and tests.",
    "Write a Go fixed-point decimal calculator with explicit scale, banker's rounding, overflow checks, and table-driven tests.",
    "Create a Python asynchronous job runner with bounded concurrency, retries, cancellation, and a deterministic fake transport.",
    "Implement a Java streaming merge of sorted files with duplicate policy, a fixed memory budget, and malformed-row diagnostics.",
    "Build a Rust filesystem snapshot tool with configurable symlink handling, sorted manifests, content hashes, and change detection.",
    "Write a C++ command parser with nested subcommands, repeatable options, typed bounds, and actionable error messages.",
    "Create a TypeScript incremental lexer for nested comments and template strings while preserving exact source offsets.",
    "Implement a Kotlin undoable tree editor with stable identifiers, grouped edits, subtree moves, and invariant checks.",
    "Write a Go token bucket limiter with injectable time, bounded key storage, expiration, and concurrent tests.",
]

DEV = [
    "Build a standalone offline HTML page that draws a bicycle wheel in inline SVG and animates its rotation with pause, reset, and speed controls.",
    "Implement a Python streaming TOML validator that tracks source locations, reports duplicate keys, and handles a final incomplete line.",
    "Create a Rust deterministic workflow executor with resource limits, cancellation, retries, and explanations for blocked tasks.",
    "Write a TypeScript diff tool for sorted JSON records that preserves duplicate keys and reports the first differing byte.",
    "Build a Kotlin routing table with longest-prefix lookup, overlapping route diagnostics, and property tests against a simple scan.",
    "Implement a C++20 binary heap with stable handles, decrease-key, erase, and randomized comparisons against a sorted vector.",
    "Create a Go rolling statistics collector with bounded buckets, late event handling, overflow policy, and reproducible output.",
    "Write a self-contained HTML and SVG diagram of a small water pump with a moving crank, pressure readout, and working speed control.",
]

BLIND = [
    "Implement an offline SVG animation of a wind-powered boat with adjustable sail angle and a visible speed indicator.",
    "Create a Python archive inspector that streams entries, checks checksums, rejects path traversal, and reports byte-level errors.",
    "Write a Rust actor mailbox with bounded capacity, graceful shutdown, cancellation, and deterministic scheduling tests.",
    "Build a single-file HTML animation of a pelican riding a bicycle with inline SVG, a pause button, and a motion speed slider.",
    "Implement a TypeScript parser for nested command expressions with byte spans and recovery at the next valid statement.",
    "Create a Java persistent queue with atomic batches, replay after interruption, bounded storage, and corruption diagnostics.",
    "Write a C++ UTF-8 line index that supports incremental edits and maps code point ranges back to source bytes.",
    "Build a Python generator for a reproducible HTML report with tables, inline SVG charts, and no external network requests.",
]


def write() -> None:
    if PROMPTS.exists() or INPUTS.exists():
        raise FileExistsError("wave-three prompt output already exists")
    tasks = []
    for split, prompts in (("train", TRAIN), ("dev", DEV), ("blind", BLIND)):
        for index, prompt in enumerate(prompts):
            encoded = prompt.encode("utf-8")
            tasks.append(
                {
                    "split": split,
                    "index": index,
                    "prompt": prompt,
                    "sha256": hashlib.sha256(encoded).hexdigest(),
                }
            )
    ROOT.mkdir(parents=True, exist_ok=True)
    INPUTS.mkdir(parents=True)
    manifest = {
        "format": "MCAV3PROMPTS01",
        "source": "original MCA-authored development prompts",
        "splits": {"train": len(TRAIN), "dev": len(DEV), "blind": len(BLIND)},
        "tasks": tasks,
    }
    PROMPTS.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    for split in ("train", "dev", "blind"):
        selected = [item["prompt"] for item in tasks if item["split"] == split]
        path = INPUTS / f"{split}.bin"
        with path.open("xb") as output:
            output.write(struct.pack("<i", len(selected)))
            for prompt in selected:
                encoded = prompt.encode("utf-8")
                output.write(struct.pack("<i", len(encoded)))
                output.write(encoded)


if __name__ == "__main__":
    write()
