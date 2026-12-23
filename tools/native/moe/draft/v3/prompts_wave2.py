"""Original prompts for an independent second-wave MCA V3 distillation run."""

from __future__ import annotations

import hashlib
import json
import re
import struct
from pathlib import Path

ROOT = Path(__file__).resolve().parents[5] / ".verify" / "qwen4-mobile" / "exp13"
PROMPTS = ROOT / "prompts-wave2.json"
INPUTS = ROOT / "teacher-wave2"

TRAIN = [
    "Write a Python async work queue with bounded concurrency, cancellation, retries, and deterministic tests using a fake clock.",
    "Implement a C++20 immutable interval map with overlapping updates, point lookup, coalescing, and property tests against a simple vector reference.",
    "Create a TypeScript JSON-lines reader that handles UTF-8 chunks crossing boundaries, reports line and byte offsets, and supports backpressure.",
    "Build a Kotlin incremental Markdown heading index that preserves duplicate slugs, updates after edits, and returns stable source ranges.",
    "Implement a Rust filesystem snapshot manifest with sorted paths, symlink policy, content hashes, and detection of changed files.",
    "Write a Go token bucket limiter with per-key expiry, bounded key storage, injectable time, and table-driven concurrent tests.",
    "Create a Java priority scheduler with aging, cancellation, stable ties, and a deterministic simulation of worker completion.",
    "Implement a Python binary reader for a versioned telemetry frame with varints, checksums, truncation errors, and round-trip tests.",
    "Write a C++17 sparse matrix multiplication routine for CSR inputs, deterministic duplicate handling, overflow checks, and a small benchmark.",
    "Build a TypeScript dependency graph planner that explains missing nodes and cycles and produces a stable execution order.",
    "Implement a Kotlin journaled key-value store with atomic batches, replay after a partial final record, and corruption diagnostics.",
    "Write a Rust URL router supporting named parameters, method constraints, deterministic precedence, and useful conflict errors.",
    "Create a Python streaming merge for sorted files that validates ordering, supports a memory budget, and reports malformed rows.",
    "Implement a Go binary heap with decrease-key handles, stable ordering, and randomized tests against a sorted reference.",
    "Write a Java CSV serializer that correctly quotes embedded delimiters and newlines while streaming large records.",
    "Build a C++17 bounded object pool with generation-safe handles, explicit close, and tests for double release.",
    "Implement a TypeScript decimal calculator using integer coefficients and scales, with exact rounding and invalid-input tests.",
    "Create a Kotlin calendar recurrence expander for weekly rules, skipped dates, local date boundaries, and a strict output cap.",
    "Write a Python AST visitor that extracts function dependencies without importing or executing the source module.",
    "Implement a Rust append-only metric aggregator with fixed-width buckets, late samples, overflow policy, and serialization.",
    "Build a Go content-addressed cache with atomic replacement, concurrent readers, checksum validation, and eviction by total bytes.",
    "Write a Java interval conflict checker for reservations across time zones, including daylight-saving transitions and explanations.",
    "Create a C++ command-line parser with subcommands, typed ranges, repeatable flags, and actionable error messages.",
    "Implement a TypeScript incremental lexer for nested comments and quoted strings, preserving exact byte-to-line mappings.",
    "Build a Python graph reachability index that handles edge updates and answers repeated bounded-depth queries.",
    "Write a Kotlin undoable tree editor with stable node IDs, grouped edits, subtree moves, and invariant tests.",
    "Implement a Rust paginated API collector with retry-after handling, cancellation, duplicate cursors, and no external runtime dependency.",
    "Create a Go log compactor that keeps the newest record per key and commits replacement files safely after interruption.",
    "Write a Java fixed-point statistics calculator with streaming variance, quantiles from a bounded sketch, and reproducible examples.",
    "Implement a C++ UTF-8 scanner that returns code point offsets, rejects invalid encodings, and never reads beyond its span.",
    "Build a TypeScript spreadsheet dependency evaluator with lazy recalculation, cycle paths, and cached invalidation.",
    "Create a Python SQLite migration runner with transactional steps, checksums, interruption recovery, and a temporary-database test.",
    "Write a standalone HTML and SVG illustration of a wind-powered weather vane with direction labels, a gust indicator, and working speed and pause controls.",
    "Build an offline SVG animation of a paper airplane gliding through a room, with adjustable lift and a visible trajectory trace.",
    "Create a single-file HTML aquarium scene with SVG fish paths, floating bubbles, light controls, and pause and reset buttons.",
    "Make an interactive SVG diagram of a four-stroke engine, highlighting each phase and allowing the user to scrub the cycle.",
    "Build a responsive offline SVG map of a fictional transit loop with a moving train, station labels, and a speed slider.",
    "Create a browser-only pendulum lab using inline SVG, with adjustable length, gravity, damping, and a plotted angle history.",
    "Make a self-contained animated SVG weather display showing wind, cloud layers, rainfall, and a control for changing wind speed.",
    "Build an offline HTML optics lesson with two mirrors, a movable light source, reflected rays, and labels for measured angles.",
    "Create a compact inline-SVG solar system animation with selectable planets, a timeline scrubber, and clear scale notes.",
    "Write a single-file SVG scene of a wind-up toy walking across a table, including a winding control and an elapsed-time display.",
    "Build an accessible SVG barge lock demonstration with moving gates, water levels, labels, and step-by-step controls.",
    "Create a responsive HTML diagram of a four-bar linkage that animates through a full turn and displays measured joint positions.",
    "Make an offline SVG sound-wave experiment with two emitters, adjustable phase, and a color map of constructive interference.",
    "Build an inline-SVG greenhouse dashboard with animated air flow, temperature controls, and a readable humidity chart.",
    "Create a one-page HTML and SVG animation of a small wind turbine, with rotor speed, wind direction, and power readouts.",
    "Write a self-contained SVG mechanical clock with escapement, minute hand, speed control, pause, and reset behavior.",
]

DEV = [
    "Create an offline SVG model of a cable car crossing a valley, with a moving cabin, wind control, and height readout.",
    "Implement a Python streaming parser for nested configuration sections with source spans, duplicate-key rules, and tests.",
    "Build a single-file HTML demonstration of a robotic arm reaching a target, drawn in SVG with joint and speed controls.",
    "Write a Rust bounded event journal with checksums, snapshot compaction, recovery tests, and stable replay order.",
    "Create an inline-SVG animation of a lighthouse beam sweeping across waves, with adjustable rotation and pause controls.",
    "Implement a Kotlin routing table that performs longest-prefix matching and reports ambiguous or invalid entries.",
    "Build an offline SVG lesson about a drawbridge, including counterweights, a moving deck, and a control for opening angle.",
    "Write a TypeScript streaming diff for sorted records with stable duplicate handling and precise mismatch reporting.",
]

BLIND = [
    "Build an offline HTML and SVG animation of a mechanical crane lifting a container, with load and boom controls.",
    "Implement a C++20 deterministic task graph executor with resource limits, cancellation, retries, and cycle diagnostics.",
    "Create a standalone SVG animation showing a glider circling a thermal, with lift controls and a readable altitude history.",
    "Write a Rust incremental parser for a small query language with nested expressions, byte spans, and recovery after errors.",
    "Make a responsive SVG diagram of a canal lock with two boats, animated gates, and a step control.",
    "Implement a Python streaming validator for JSON records with schema versions, line numbers, and bounded memory.",
    "Create an offline SVG demonstration of a spinning top with adjustable angular speed and a visible precession path.",
    "Build a TypeScript schedule simulator for recurring tasks, local dates, exclusions, and deterministic conflict reports.",
]


def normalized(text: str) -> str:
    return re.sub(r"[\W_]+", "", text.casefold())


def write() -> None:
    rows = (
        [("train", x) for x in TRAIN]
        + [("dev", x) for x in DEV]
        + [("blind", x) for x in BLIND]
    )
    if (len(TRAIN), len(DEV), len(BLIND)) != (48, 8, 8):
        raise ValueError("prompt split changed")
    if len({normalized(prompt) for _, prompt in rows}) != len(rows):
        raise ValueError("duplicate prompt")
    manifest = {
        "version": "MCA Independent Draft V3 original prompts wave 2",
        "origin": "written for this experiment; no competitor outputs or prompt sets",
        "splits": {"train": len(TRAIN), "dev": len(DEV), "blind": len(BLIND)},
        "tasks": [
            {
                "split": split,
                "id": index,
                "prompt": prompt,
                "sha256": hashlib.sha256(prompt.encode("utf-8")).hexdigest(),
            }
            for index, (split, prompt) in enumerate(rows)
        ],
    }
    ROOT.mkdir(parents=True, exist_ok=True)
    if PROMPTS.exists():
        if json.loads(PROMPTS.read_text(encoding="utf-8")) != manifest:
            raise ValueError("prompt manifest changed")
    else:
        PROMPTS.write_text(
            json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )
    INPUTS.mkdir(parents=True, exist_ok=True)
    for split in ("train", "dev", "blind"):
        subset = [prompt for name, prompt in rows if name == split]
        raw = struct.pack("<i", len(subset)) + b"".join(
            struct.pack("<i", len(encoded := prompt.encode("utf-8"))) + encoded
            for prompt in subset
        )
        path = INPUTS / f"{split}.bin"
        if path.exists():
            if path.read_bytes() != raw:
                raise ValueError("teacher input changed")
        else:
            path.write_bytes(raw)
        print(split, len(subset), hashlib.sha256(raw).hexdigest(), path.stat().st_size)


if __name__ == "__main__":
    write()
