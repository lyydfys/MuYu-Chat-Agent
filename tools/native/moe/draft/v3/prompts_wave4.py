"""Prepare a new target-only distillation wave with a separate blind fixture."""

from __future__ import annotations

import hashlib
import json
import struct
from pathlib import Path

ROOT = Path(".verify/qwen4-mobile/exp13")
TRAIN = [
    "Implement a Python streaming XML event reader with namespace handling, bounded depth, mixed-content preservation, and location-aware errors.",
    "Build a Rust transactional in-memory B-tree map with snapshot iterators, range scans, tombstones, and model-based randomized tests.",
    "Create a Kotlin JSON patch engine supporting add, remove, replace, move, copy, escaped paths, and atomic failure rollback.",
    "Implement a TypeScript WebSocket session pool with bounded connections, heartbeat timeouts, cancellation, reconnect backoff, and fake-clock tests.",
    "Write a C++20 generational arena allocator with aligned storage, stale-handle detection, deterministic reuse, and destructor guarantees.",
    "Build a Go resumable multipart upload coordinator with checksums, concurrent chunks, idempotent retries, and crash recovery.",
    "Implement a Java glob matcher with character classes, bounded wildcards, escaped separators, and a dynamic-programming reference test.",
    "Create a Python incremental HTTP header parser with duplicate-field policy, folded-line rejection, byte limits, and exact offsets.",
    "Write a Rust deterministic dependency injection container with scoped lifetimes, cycle diagnostics, and reverse-order cleanup.",
    "Implement a Kotlin bounded LRU cache with weighted eviction, pinned entries, concurrent access, and observable statistics.",
    "Build a TypeScript binary search index for sorted fixed-width records with duplicate keys, corruption checks, and stable pagination.",
    "Create a C++20 work-stealing deque with safe shutdown, task cancellation, and stress tests under a deterministic scheduler.",
    "Implement a Go streaming CSV-to-SQLite importer with schema inference, transaction batches, duplicate policy, and byte-offset errors.",
    "Write a Java parser for nested arithmetic expressions with source spans, operator precedence, overflow checks, and recovery diagnostics.",
    "Build a Python content-addressed artifact store with atomic publication, lease-based cleanup, bounded disk use, and integrity scans.",
    "Create a Rust event-time window aggregator with watermarks, late-event policy, bounded state, and deterministic serialization.",
    "Implement a TypeScript immutable tree diff that preserves node identity, groups moves, detects cycles, and applies reversible patches.",
    "Write a Kotlin coroutine supervisor for keyed jobs with coalescing, per-key cancellation, bounded queues, and lifecycle tests.",
    "Build a C++ UTF-16 to UTF-8 converter that reports malformed surrogate offsets and supports incremental input chunks.",
    "Implement a Go persistent radix trie with prefix enumeration, copy-on-write snapshots, and randomized reference tests.",
    "Create a Java interval set supporting union, intersection, subtraction, adjacency policy, and overflow-safe endpoints.",
    "Write a Python bounded decompression reader that verifies checksums, rejects expansion bombs, and streams archive members safely.",
    "Implement a Rust command-line configuration merger with precedence rules, source provenance, duplicate diagnostics, and stable output.",
    "Build an offline HTML and SVG bicycle gear-ratio explorer with editable sprockets, animated wheel speed, and accessible controls.",
]
DEV = [
    "Implement a Python incremental Markdown table parser that handles escaped pipes, alignment rows, source offsets, and incomplete input.",
    "Create a Rust bounded priority queue with stable handles, update-in-place, cancellation, and property tests against a sorted model.",
    "Build a Kotlin binary log scanner with checksummed records, recovery after a truncated tail, indexed lookup, and atomic compaction.",
    "Write a TypeScript incremental CSS declaration parser that preserves comments, escaped values, duplicate properties, and exact spans.",
    "Implement a C++20 interval tree with overlap queries, deletion, stable duplicate endpoints, and randomized comparison to a vector scan.",
    "Create a Go streaming rate estimator with out-of-order samples, bounded memory, deterministic quantiles, and injectable time.",
    "Build a self-contained HTML and SVG pelican bicycle animation with a moving crank, pause, reset, and speed slider.",
    "Create an offline SVG piston engine diagram with four phases, moving parts, a scrubber, and readable state indicators.",
]


def write_group(name, values, split):
    manifest = {
        "format": "MCAV3PROMPTS01",
        "source": "MCA authored; held-out prompt text kept outside training manifest",
        "split": split,
        "tasks": [],
    }
    binary = bytearray(struct.pack("<i", len(values)))
    for i, prompt in enumerate(values):
        encoded = prompt.encode()
        manifest["tasks"].append(
            {"index": i, "sha256": hashlib.sha256(encoded).hexdigest()}
        )
        binary.extend(struct.pack("<i", len(encoded)))
        binary.extend(encoded)
    m = ROOT / f"prompts-wave4-{name}.json"
    b = ROOT / "teacher-wave4" / f"{name}.bin"
    encoded = json.dumps(manifest, indent=2) + "\n"
    b.parent.mkdir(parents=True, exist_ok=True)
    if m.exists():
        if m.read_text(encoding="utf-8") != encoded:
            raise FileExistsError(name + " manifest differs")
    else:
        m.write_text(encoded, encoding="utf-8")
    if b.exists():
        if b.read_bytes() != binary:
            raise FileExistsError(name + " binary differs")
    else:
        b.write_bytes(binary)
    return {
        "manifest": str(m),
        "sha256": hashlib.sha256(m.read_bytes()).hexdigest(),
        "binary": str(b),
        "binary_sha256": hashlib.sha256(b.read_bytes()).hexdigest(),
        "count": len(values),
    }


if __name__ == "__main__":
    print(
        json.dumps(
            {
                "train": write_group("train", TRAIN, "train"),
                "dev": write_group("dev", DEV, "dev"),
            },
            indent=2,
        )
    )
