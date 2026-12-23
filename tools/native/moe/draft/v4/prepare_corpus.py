"""Create an original, split-safe prompt corpus for the independent MCA V4 run."""

from __future__ import annotations

import hashlib
import json
import re
import struct
from pathlib import Path

ROOT = Path(__file__).resolve().parents[5] / ".verify/qwen4-mobile/exp17-v4-independent-20261219"

TRAIN = [
    "Implement a Python incremental JSON parser that accepts chunks, tracks byte offsets, enforces a nesting limit, and recovers at the next record.",
    "Write a Rust bounded worker pool with cooperative cancellation, panic isolation, stable result ordering, and deterministic tests.",
    "Create a TypeScript streaming CSV transformer that preserves quoted newlines, applies a schema, and reports exact source positions.",
    "Build a Kotlin offline search index with normalized terms, incremental updates, stable ranking, and a memory budget.",
    "Implement a C++20 generational handle table with aligned storage, stale-handle detection, deterministic reuse, and exception safety.",
    "Write a Go resumable download manager with range validation, checksums, cancellation, and atomic finalization.",
    "Create a Java event scheduler with stable ties, cancellation, injected time, and a reproducible simulation.",
    "Implement a Python SQLite migration tool with checksums, transactional steps, interruption recovery, and a command-line interface.",
    "Build a Rust binary protocol decoder with bounded varints, version negotiation, checksums, and precise truncation errors.",
    "Write a TypeScript dependency planner that returns a stable topological order and explains missing nodes and cycles.",
    "Create a Kotlin undo stack for a tree editor with grouped operations, stable identifiers, and reversible subtree moves.",
    "Implement a C++20 weighted LRU cache with pinning, concurrent readers, deterministic eviction, and property tests.",
    "Build a Go content-addressed store with atomic writes, integrity checks, bounded disk use, and concurrent access.",
    "Write a Java streaming merge of sorted files with a duplicate policy, fixed memory use, and malformed-row diagnostics.",
    "Implement a Python asynchronous job queue with bounded concurrency, retries, deadlines, and a fake-clock test suite.",
    "Create a Rust append-only journal with checksummed records, snapshot compaction, crash recovery, and stable replay.",
    "Build a TypeScript incremental lexer for nested comments and escaped strings while preserving byte-to-line mappings.",
    "Implement a Kotlin calendar recurrence expander with skipped dates, local-time boundaries, and a strict output cap.",
    "Write a C++20 sparse matrix routine for CSR inputs with deterministic duplicate handling, overflow checks, and a reference test.",
    "Create a Go token bucket limiter with per-key expiry, bounded storage, injected time, and concurrent tests.",
    "Implement a Python archive inspector that streams entries, rejects path traversal, checks digests, and reports corruption.",
    "Build a Rust paginated API client with retry-after handling, cancellation, duplicate cursor detection, and no external runtime.",
    "Write a Java interval conflict checker for appointments across time zones, including daylight-saving transitions and explanations.",
    "Create a TypeScript decimal calculator using integer coefficients, exact rounding, overflow checks, and invalid-input tests.",
    "Implement a Kotlin journaled key-value store with atomic batches, recovery after a partial final record, and corruption reports.",
    "Build a C++ command-line parser with subcommands, typed bounds, repeatable flags, and actionable errors.",
    "Write a Python graph index that handles edge updates and answers repeated bounded-depth reachability queries.",
    "Create a Go log compactor that keeps the newest record per key and safely replaces files after interruption.",
    "Implement a Rust immutable interval map with overlapping updates, point lookup, coalescing, and a vector-based oracle.",
    "Build a TypeScript JSON-lines reader that handles split UTF-8 sequences, backpressure, and byte-accurate errors.",
    "Write a Kotlin incremental Markdown heading index that keeps duplicate slugs and stable source ranges after edits.",
    "Create a Java CSV writer that streams large records and correctly escapes delimiters, quotes, and newlines.",
    "Implement a Python bounded decompression reader that verifies checksums and limits expansion while streaming members.",
    "Build a Rust filesystem snapshot manifest with sorted paths, configurable symlink policy, and content hashes.",
    "Write a C++20 thread-safe priority queue with stable handles, decrease-key, erase, and randomized reference tests.",
    "Create a Go streaming JSON-to-SQLite importer with schema checks, transactional batches, and duplicate-key policy.",
    "Implement a TypeScript spreadsheet dependency evaluator with cached invalidation, lazy recomputation, and cycle paths.",
    "Build a Kotlin routing table with longest-prefix lookup, overlapping-route diagnostics, and property tests.",
    "Write a Java fixed-point statistics calculator with streaming variance, bounded quantiles, and reproducible examples.",
    "Create a Python source scanner that finds function dependencies without importing or executing the source module.",
    "Implement a Rust bounded actor mailbox with graceful shutdown, cancellation, fairness, and deterministic scheduling tests.",
    "Build a TypeScript incremental CSS parser that preserves comments, escaped values, duplicate properties, and exact spans.",
    "Write a C++20 UTF-8 scanner that returns code-point offsets, rejects malformed encodings, and stays within its span.",
    "Create a Go event-time window aggregator with watermarks, late-event policy, bounded state, and deterministic output.",
    "Implement a Java persistent queue with atomic batches, bounded storage, interruption recovery, and corruption diagnostics.",
    "Build a Python content-addressed artifact cache with atomic replacement, lease-based cleanup, and integrity scans.",
    "Write a Rust command-line configuration merger with explicit precedence, source provenance, and duplicate diagnostics.",
    "Create a Kotlin binary log scanner with checksummed records, tail recovery, indexed lookup, and atomic compaction.",
    "Implement a TypeScript schedule simulator for recurring tasks, local dates, exclusions, and deterministic conflict reports.",
    "Build a C++20 bounded object pool with generation-safe handles, explicit close, and tests for double release.",
    "Write a Go HTTP header parser with duplicate-field rules, strict byte limits, and errors that identify the exact offset.",
    "Create a Python configuration validator for nested sections with source spans, duplicate-key rules, and partial input.",
    "Implement a Rust key-value index with copy-on-write snapshots, range scans, tombstones, and model-based tests.",
    "Build a Java task graph executor with resource limits, cancellation, bounded retries, and useful cycle diagnostics.",
    "Write a Kotlin coroutine supervisor for keyed jobs with coalescing, bounded queues, and per-key cancellation.",
    "Create a TypeScript browser cache with expiry, bounded capacity, concurrent request coalescing, and fake-time tests.",
    "Implement a C++20 fixed-width record index with duplicate keys, corruption checks, and stable pagination.",
    "Build a Python transactional file writer that uses a temporary file, verifies content, and recovers after interruption.",
    "Write a Rust URL router with named parameters, method constraints, deterministic precedence, and conflict errors.",
    "Create a Go bounded retry coordinator with exponential backoff, jitter injection, cancellation, and attempt accounting.",
    "Implement a Java streaming diff for sorted records with duplicate handling and precise mismatch reports.",
    "Build a Kotlin offline Markdown renderer that sanitizes links, preserves source positions, and supports fenced code.",
    "Write a Python deterministic test harness for an asynchronous service using a fake clock and fake transport.",
    "Create a Rust incremental parser for a compact query language with nested groups, byte spans, and error recovery.",
    "Implement a TypeScript WebSocket session pool with bounded connections, heartbeats, cancellation, and reconnect backoff.",
    "Build a C++20 resumable upload coordinator with chunk hashes, idempotent retries, and crash recovery.",
    "Write a Java task scheduler with aging, stable priority ties, cancellation, and worker completion simulation.",
    "Create an offline HTML and SVG animation of a bicycle wheel with a visible chain, adjustable speed, pause, and reset.",
    "Build a self-contained SVG pendulum experiment with gravity and damping controls and a labeled angle history.",
    "Write a single-file HTML diagram of a four-bar linkage with a scrubber and live joint-position readouts.",
    "Create an inline-SVG aquarium scene with moving fish, floating bubbles, accessible controls, and offline playback.",
    "Implement an SVG drawbridge lesson with counterweights, an angle control, and labels that remain readable on phones.",
    "Build a one-page HTML optics experiment with a movable light source, reflected rays, and measured-angle readouts.",
    "Create an offline SVG cable-car animation with a moving cabin, wind controls, and a height indicator.",
    "Write a standalone HTML and SVG illustration of a pelican pedaling a bicycle, with a looping crank and keyboard controls.",
    "Build an inline-SVG paper airplane animation that glides through a room and leaves a visible trajectory.",
    "Create a single-file HTML weather vane with a gust indicator, direction labels, and working pause and speed controls.",
    "Implement an accessible SVG barge-lock demonstration with moving gates, water levels, and step-by-step controls.",
    "Write an offline SVG sound-wave experiment with adjustable phase and a clear interference pattern.",
    "Build a small HTML solar-system animation with selectable planets, a timeline scrubber, and honest scale labels.",
    "Create an SVG mechanical clock with a visible escapement, a speed control, pause, and reset behavior.",
    "Implement a browser-only pendulum lab with adjustable length and gravity and a plotted angle history.",
    "Write a responsive inline-SVG greenhouse dashboard showing airflow, temperature controls, and a readable humidity chart.",
    "Build an offline SVG animation of a wind-powered boat with adjustable sail angle and a speed readout.",
    "Create a standalone SVG crane animation with a moving load, boom controls, and collision-safe motion.",
    "Implement a compact SVG engine diagram that highlights each stroke and lets the user scrub the cycle.",
    "Write a one-file HTML animation of a spinning top with adjustable angular speed and a visible precession path.",
    "Build an inline-SVG greenhouse scene with animated airflow and controls that work without network access.",
    "Create a responsive transit-loop map in SVG with station labels, a moving train, and an accessible speed slider.",
    "Implement a single-file HTML and SVG water-pump animation with a moving crank and a pressure readout.",
    "Write a self-contained SVG lighthouse scene with a sweeping beam, moving waves, and pause and speed controls.",
    "Build an offline HTML lesson showing a four-stroke engine with moving parts and a phase scrubber.",
    "Create an SVG wind-turbine animation with adjustable wind direction and a power readout.",
    "Implement a bicycle gear-ratio explorer in HTML and SVG with editable sprocket sizes and animated wheel speed.",
    "Write a clear explanation of how a database transaction handles a crash between writing a journal and updating an index.",
    "Compare optimistic and pessimistic concurrency control using a concrete inventory example and identify failure cases.",
    "Explain why streaming parsers need byte limits as well as row limits, with a short adversarial example.",
    "Describe a safe migration strategy for adding a nullable field while old and new mobile app versions coexist.",
    "Explain floating-point cancellation with a numeric example and show a more stable calculation.",
    "Give a concise guide to designing deterministic tests for code that reads time and retries network requests.",
    "Explain how to choose an eviction policy for a cache with objects of different sizes and access costs.",
    "Describe the trade-offs among a log, a snapshot, and a materialized index for a small offline application.",
    "Explain how UTF-8 byte offsets differ from Unicode character indices and how an editor should report both.",
    "Write a practical checklist for reviewing a file importer that handles archives from untrusted sources.",
    "Explain backpressure in a streaming pipeline and trace what happens when a downstream consumer slows down.",
    "Describe a robust cancellation contract for an asynchronous worker that may already have committed a result.",
    "Explain how daylight-saving transitions can make local appointment times ambiguous and propose a data model.",
    "Compare checksums and cryptographic hashes for detecting accidental file corruption in a local cache.",
    "Describe a recovery procedure for an append-only journal that ends with a partially written record.",
    "Explain how to preserve accessibility when adding animation controls to an SVG illustration.",
    "Write a short design note for an offline-first application that must keep edits after process death.",
    "Explain when a topological order is not unique and how a planner can make the chosen order reproducible.",
    "Describe a bounded retry policy that avoids retry storms while still respecting a server retry-after value.",
    "Explain the difference between task-level and token-level data leakage in language-model evaluation.",
    "Write a small worked example of a stable merge when both input streams contain duplicate keys.",
    "Explain how to report parser errors so a developer can locate the original bytes in a multi-line file.",
    "Describe how to structure a reproducible benchmark that compares two speculative decoding methods fairly.",
    "Explain why a small draft model can be fast yet reduce total generation speed if it predicts poorly.",
    "Write an example response that asks one focused clarification question before implementing an ambiguous requirement.",
    "Explain how a mobile application can keep a long-running local inference task responsive and cancellable.",
    "Describe how to animate a bicycle wheel in SVG without moving the wheel center or distorting the spokes.",
    "Explain a practical method for validating that an offline HTML animation works inside a restricted WebView.",
    "Write a short technical note comparing polling and server-sent events for progress updates on a local device.",
    "Explain how a tokenizer's special tokens differ from ordinary text that merely looks like a control marker.",
    "Describe how to investigate a sudden slowdown caused by file-backed model pages leaving the system cache.",
]

DEV = [
    "Implement a Python streaming TOML validator that reports duplicate keys with source locations and handles an incomplete final line.",
    "Create a Rust bounded priority queue with stable handles, update-in-place, cancellation, and property tests.",
    "Build a Kotlin binary log scanner with indexed lookup, checksummed records, and recovery after a truncated tail.",
    "Write a TypeScript parser for nested CSS values that preserves comments and exact source spans.",
    "Implement a C++20 interval tree with overlap queries, deletion, and randomized comparison to a vector scan.",
    "Create a Go rolling statistics collector with out-of-order samples, bounded memory, and deterministic quantiles.",
    "Build an offline SVG illustration of a robotic arm reaching a target with joint controls and a speed slider.",
    "Write a single-file animation of a small wind turbine with wind direction and rotor speed controls.",
    "Explain how to test an atomic file replacement operation when the process can stop at any write boundary.",
    "Describe how a client should handle duplicate pages and repeated cursors from a paginated API.",
    "Explain how to compare two draft models when their generated proposal distributions differ.",
    "Write a practical explanation of memory mapping and why a large model file does not imply all bytes are resident in RAM.",
    "Create a responsive SVG diagram of a canal lock with two boats, animated gates, and a step control.",
    "Implement a Python streaming validator for versioned JSON records with line numbers and bounded memory.",
    "Describe a safe offline migration for converting a timestamp field while preserving records created by older versions.",
    "Explain how to choose held-out prompts for evaluating speculative decoding without leaking task templates.",
]

BLIND = [
    "Implement an offline SVG animation of a paper windmill with adjustable wind and a visible rotation counter.",
    "Create a Python archive reader that streams entries, verifies checksums, rejects path traversal, and reports byte offsets.",
    "Write a Rust actor mailbox with bounded capacity, graceful shutdown, cancellation, and deterministic fairness tests.",
    "Build a single-file HTML animation of a small bird riding a tricycle with inline SVG and keyboard-accessible controls.",
    "Implement a TypeScript parser for nested command expressions with source spans and recovery at the next valid statement.",
    "Create a Java persistent queue with atomic batches, bounded storage, interruption recovery, and corruption diagnostics.",
    "Write a C++ UTF-8 line index that supports incremental edits and maps code-point ranges to source bytes.",
    "Build a Python generator for a reproducible HTML report with tables, inline SVG charts, and no network requests.",
    "Explain how to distinguish a proposal-quality problem from a target-verification bottleneck in a mobile benchmark.",
    "Create an accessible SVG animation of a small sailboat turning into the wind with pause and reset controls.",
    "Implement a Kotlin offline cache with weighted eviction, pinned entries, and recovery after process death.",
    "Describe a reproducible method for testing a local model's cancellation behavior without clearing user data.",
    "Build a single-file SVG demonstration of a hydraulic lift with labeled pressures and a motion control.",
    "Write a Go streaming parser for tab-separated records with quoted fields, size limits, and exact error positions.",
    "Explain how training and evaluation prompts should be separated when many prompts share the same task template.",
    "Create a one-page HTML animation of a mechanical bird flapping across a landscape with a speed control.",
]


def norm(value: str) -> str:
    return re.sub(r"[\W_]+", "", value.casefold())


def write_inputs(path: Path, prompts: list[str]) -> str:
    raw = bytearray(struct.pack("<i", len(prompts)))
    for prompt in prompts:
        encoded = prompt.encode("utf-8")
        raw.extend(struct.pack("<i", len(encoded)))
        raw.extend(encoded)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(raw)
    return hashlib.sha256(raw).hexdigest()


def main() -> None:
    if len(TRAIN) < 96 or len(DEV) != 16 or len(BLIND) != 16:
        raise ValueError("prompt corpus dimensions changed")
    all_prompts = TRAIN + DEV + BLIND
    if len({norm(prompt) for prompt in all_prompts}) != len(all_prompts):
        raise ValueError("duplicate normalized prompt")
    ROOT.mkdir(parents=True, exist_ok=True)
    groups = {"train": TRAIN, "dev": DEV, "blind": BLIND}
    shards = {}
    for split, prompts in groups.items():
        shard_size = 32 if split == "train" else (4 if split == "dev" else len(prompts))
        shards[split] = []
        for start in range(0, len(prompts), shard_size):
            stop = min(start + shard_size, len(prompts))
            name = f"{split}-{start // shard_size:02d}"
            path = ROOT / "prompts" / f"{name}.bin"
            digest = write_inputs(path, prompts[start:stop])
            shards[split].append(
                {"name": name, "count": stop - start, "path": path.as_posix(), "sha256": digest}
            )
    manifest = {
        "format": "MCA-V4-ORIGINAL-PROMPTS-01",
        "source": "MCA-authored original prompts; no P2, competitor, or evaluation outputs",
        "seed_model": "Qwen4-35B-A3B-HEXQ2K, local two-shard target only",
        "split_counts": {key: len(value) for key, value in groups.items()},
        "splits": {
            split: [
                {"index": i, "sha256": hashlib.sha256(prompt.encode("utf-8")).hexdigest(), "prompt": prompt}
                for i, prompt in enumerate(prompts)
            ]
            for split, prompts in groups.items()
        },
        "binary_shards": shards,
        "note": "Blind prompts are retained separately and must not be used for fitting or checkpoint selection.",
    }
    out = ROOT / "prompts.json"
    out.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"manifest": out.as_posix(), "sha256": hashlib.sha256(out.read_bytes()).hexdigest(), "counts": manifest["split_counts"], "shards": shards}, indent=2))


if __name__ == "__main__":
    main()
