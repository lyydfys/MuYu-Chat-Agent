"""Post-hoc L39 audit and isolated missing-dev capture.

``audit-existing`` compares the existing P03 train shard with the P02 wave-4
train shard, records every missing original receipt as missing (never
recreates it), and marks the result ``provenance=post_hoc``.
``capture-missing`` only supports ``--split dev``: after binding to a passing
post-hoc train audit, it reconstructs the wave-4 prompt bundle from the
checked-in prompt source, runs the existing teacher executable into a fresh
directory, and writes new P03+receipts there. Existing source files are only
ever opened for reading.
"""

from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import os
import re
import struct
import subprocess
import sys
import time
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import numpy as np

V3_DIR = Path(__file__).resolve().parent
TRAINING_DIR = V3_DIR / "training"
if str(TRAINING_DIR) not in sys.path:
    sys.path.insert(0, str(TRAINING_DIR))
import l39_trace as lt  # noqa: E402

REPO_ROOT = V3_DIR.parents[4]
DEFAULT_RECEIPTS_DIR = REPO_ROOT / ".verify/qwen4-mobile/exp13"
DEFAULT_PROMPTS_SOURCE = V3_DIR / "prompts_wave4.py"
DEFAULT_TARGET_DIR = Path("E:/model/qwen4-35b-a3b-hex")
DEFAULT_ASSETS_RECEIPT = REPO_ROOT / ".verify/qwen4-mobile/exp10/assets.json"
DEFAULT_BASELINE_DOC = REPO_ROOT / "docs/proposals/qwen4-mobile-inference/baseline.json"
DEFAULT_LIBS_RECEIPT = REPO_ROOT / ".verify/qwen4-mobile/exp04/draft/libs-w01.json"
DEFAULT_TEACHER = (
    Path(os.environ.get("TEMP", str(Path.home() / "AppData/Local/Temp")))
    / "mca-independent-v3-wave2-teacher"
    / "teacher-layer39.exe"
)
SHARDS = (
    "Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf",
    "Qwen4-35B-A3B-HEXQ2K-00002-of-00002.gguf",
)
REQUIRED_RUNTIME = {
    "n_layer": 40,
    "n_layer_all": 41,
    "n_embd": 2048,
    "n_vocab": 248320,
    "n_ctx": 16384,
    "n_batch": 512,
    "n_ubatch": 32,
    "n_seq_max": 1,
}
P02_LAYER_IDS = (20, 24, 28, 32, 36)
L39_LAYER_IDS = (39,)
P02_PROMPT_SOURCE = "scratch_teacher.cpp"


def utc_now() -> str:
    return (
        datetime.now(timezone.utc)
        .isoformat(timespec="seconds")
        .replace("+00:00", "Z")
    )


def file_info(path: Path | str, *, digest: bool = True) -> dict[str, Any]:
    path = Path(path)
    if not path.is_file():
        return {
            "path": str(path),
            "exists": False,
            "bytes": None,
            "sha256": None,
            "mtime_utc": None,
            "status": "MISSING",
        }
    stat = path.stat()
    info: dict[str, Any] = {
        "path": str(path),
        "exists": True,
        "bytes": stat.st_size,
        "sha256": None,
        "mtime_utc": (
            datetime.fromtimestamp(stat.st_mtime, tz=timezone.utc)
            .isoformat(timespec="seconds")
            .replace("+00:00", "Z")
        ),
        "status": "PRESENT",
    }
    if digest:
        info["sha256"] = lt.sha256_file(path)
    return info


def write_new_json(path: Path | str, payload: Any) -> None:
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    text = json.dumps(
        lt.to_builtin(payload), indent=2, ensure_ascii=False, allow_nan=False
    ) + "\n"
    with path.open("x", encoding="utf-8", newline="\n") as stream:
        stream.write(text)


def read_json(path: Path | str) -> Any:
    return json.loads(Path(path).read_text(encoding="utf-8"))


def _sha_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


# --------------------------------------------------------------------------
# Prompts: reconstruct deterministically; never touch the old exp13 tree.
# --------------------------------------------------------------------------
def load_prompt_values(source_path: Path) -> tuple[list[str], list[str]]:
    spec = importlib.util.spec_from_file_location(
        "_mca_l39_prompts_wave4", str(source_path)
    )
    if spec is None or spec.loader is None:
        raise ValueError(f"cannot load prompt source {source_path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    train = list(getattr(module, "TRAIN", []))
    dev = list(getattr(module, "DEV", []))
    if not train or not dev:
        raise ValueError("prompt source has empty TRAIN or DEV")
    return train, dev


def build_prompt_bundle(
    source_path: Path, *, write_dir: Path | None = None
) -> dict[str, Any]:
    source_path = Path(source_path)
    if not source_path.is_file():
        raise FileNotFoundError(f"prompt source missing: {source_path}")
    train, dev = load_prompt_values(source_path)
    groups = {"train": train, "dev": dev}
    encoded: dict[str, tuple[str, bytes, dict[str, Any]]] = {}
    for split, values in groups.items():
        encoded[split] = lt.encode_prompt_group(values, split)
        lt.verify_prompt_binary(
            encoded[split][2], encoded[split][1],
            expected_split=split, expected_count=len(values),
        )
    train_text, train_bin, _ = encoded["train"]
    dev_text, dev_bin, _ = encoded["dev"]
    train_manifest_sha = _sha_bytes(train_text.encode("utf-8"))
    dev_manifest_sha = _sha_bytes(dev_text.encode("utf-8"))
    aggregate = {
        "format": "MCAV3TRAINDEV01",
        "splits": {"train": len(train), "dev": len(dev)},
        "train": train_manifest_sha,
        "dev": dev_manifest_sha,
    }
    aggregate_text = json.dumps(aggregate, indent=2) + "\n"
    split_evidence: dict[str, Any] = {}
    for split, values in groups.items():
        text, binary, manifest = encoded[split]
        entry = {
            "count": len(values),
            "manifest_sha256": _sha_bytes(text.encode("utf-8")),
            "manifest_bytes": len(text.encode("utf-8")),
            "binary_sha256": _sha_bytes(binary),
            "binary_bytes": len(binary),
            "prompt_sha256": [
                task["sha256"] for task in manifest["tasks"]
            ],
        }
        split_evidence[split] = entry
    evidence: dict[str, Any] = {
        "source": file_info(source_path),
        "counts": {"train": len(train), "dev": len(dev)},
        "splits": split_evidence,
        "train_dev_manifest_sha256": _sha_bytes(aggregate_text.encode("utf-8")),
        "train_dev_manifest_bytes": len(aggregate_text.encode("utf-8")),
        "reconstruction": (
            "exact deterministic replay of prompts_wave4.py write_group "
            "serialization; original exp13 manifests/binaries were not used"
        ),
    }
    if write_dir is not None:
        write_dir = Path(write_dir)
        teacher_dir = write_dir / "teacher-wave4"
        teacher_dir.mkdir(parents=True, exist_ok=False)
        files = {
            "train_manifest": write_dir / "prompts-wave4-train.json",
            "dev_manifest": write_dir / "prompts-wave4-dev.json",
            "train_binary": teacher_dir / "train.bin",
            "dev_binary": teacher_dir / "dev.bin",
            "train_dev_manifest": write_dir / "prompts-wave4-train-dev.json",
        }
        payloads = {
            "train_manifest": train_text.encode("utf-8"),
            "dev_manifest": dev_text.encode("utf-8"),
            "train_binary": train_bin,
            "dev_binary": dev_bin,
            "train_dev_manifest": aggregate_text.encode("utf-8"),
        }
        for key, path in files.items():
            with path.open("xb") as stream:
                stream.write(payloads[key])
            item = file_info(path)
            evidence.setdefault("files", {})[key] = item
            if key == "train_binary":
                evidence["splits"]["train"]["binary_path"] = str(path)
            elif key == "dev_binary":
                evidence["splits"]["dev"]["binary_path"] = str(path)
            elif key == "train_manifest":
                evidence["splits"]["train"]["manifest_path"] = str(path)
            elif key == "dev_manifest":
                evidence["splits"]["dev"]["manifest_path"] = str(path)
            else:
                evidence["train_dev_manifest_path"] = str(path)
        evidence["root"] = str(write_dir)
        evidence["written"] = True
    else:
        evidence["written"] = False
    return evidence


def inspect_original_prompts(prompts_dir: Path) -> dict[str, Any]:
    prompts_dir = Path(prompts_dir)
    names = (
        "prompts-wave4-train-dev.json",
        "prompts-wave4-train.json",
        "prompts-wave4-dev.json",
        "teacher-wave4/train.bin",
        "teacher-wave4/dev.bin",
    )
    files = {name: file_info(prompts_dir / name, digest=False) for name in names}
    result: dict[str, Any] = {
        "root": str(prompts_dir),
        "directory_exists": prompts_dir.is_dir(),
        "files": files,
        "status": "MISSING",
    }
    present = [name for name, info in files.items() if info["exists"]]
    if not present:
        return result
    if len(present) != len(names):
        result["status"] = "PARTIAL"
        result["present"] = present
        return result
    aggregate = read_json(prompts_dir / names[0])
    if aggregate.get("format") != "MCAV3TRAINDEV01":
        raise lt.TraceValidationError("invalid prompts-wave4-train-dev.json format")
    splits = aggregate.get("splits")
    if splits != {"train": 24, "dev": 8}:
        raise lt.TraceValidationError(
            f"unexpected prompt counts in original train/dev manifest: {splits!r}"
        )
    verified: dict[str, Any] = {}
    for split, count in splits.items():
        manifest_path = prompts_dir / names[1 if split == "train" else 2]
        binary_path = prompts_dir / names[3 if split == "train" else 4]
        manifest_bytes = manifest_path.read_bytes()
        if _sha_bytes(manifest_bytes) != aggregate[split]:
            raise lt.TraceValidationError(
                f"original {split} prompt manifest hash disagrees with train-dev manifest"
            )
        manifest = json.loads(manifest_bytes.decode("utf-8"))
        binary = binary_path.read_bytes()
        checked = lt.verify_prompt_binary(
            manifest, binary, expected_split=split, expected_count=count
        )
        verified[split] = {
            "count": count,
            "manifest": file_info(manifest_path),
            "binary": file_info(binary_path),
            **checked,
        }
    result.update({"status": "VERIFIED", "splits": verified, "aggregate": aggregate})
    return result


# --------------------------------------------------------------------------
# Teacher, build receipts, static libraries, target shards, capture receipts
# --------------------------------------------------------------------------
def _verify_hash_list(path: Path) -> dict[str, Any]:
    info = file_info(path, digest=True)
    if not info["exists"]:
        return {"path": str(path), "status": "MISSING", "items": [], "sha256": None}
    items = read_json(path)
    checked = []
    ok = True
    for item in items:
        target = Path(item.get("Path", ""))
        expected = str(item.get("Hash", "")).lower()
        current = file_info(target, digest=True)
        match = bool(
            current["exists"] and current["sha256"] and current["sha256"] == expected
        )
        ok = ok and match
        checked.append(
            {
                "path": str(target),
                "exists": current["exists"],
                "expected_sha256": expected or None,
                "current_sha256": current["sha256"],
                "match": match,
            }
        )
    return {
        "path": str(path),
        "exists": True,
        "sha256": info["sha256"],
        "status": "MATCH" if ok and checked else "MISMATCH",
        "items_checked": len(checked),
        "items": checked,
    }


def _probe_executable(exe: Path) -> dict[str, Any]:
    if not exe.is_file():
        return {
            "command": [str(exe)],
            "expected_exit": 2,
            "exit_code": None,
            "ok": False,
            "status": "MISSING",
        }
    try:
        completed = subprocess.run(
            [str(exe)],
            cwd=str(REPO_ROOT),
            capture_output=True,
            timeout=30,
            check=False,
        )
        code = completed.returncode
        ok = code == 2
        return {
            "command": [str(exe)],
            "expected_exit": 2,
            "exit_code": code,
            "ok": ok,
            "status": "PASS" if ok else "MISMATCH",
            "note": "No-argument invocation checks loadability and returns 2 before model load.",
        }
    except Exception as exc:  # pragma: no cover - host-specific failure path
        return {
            "command": [str(exe)],
            "expected_exit": 2,
            "exit_code": None,
            "ok": False,
            "status": "ERROR",
            "error": f"{type(exc).__name__}: {exc}",
        }


def collect_teacher_evidence(
    *,
    teacher: Path,
    receipts_dir: Path,
    libs_receipt: Path,
    repo_root: Path = REPO_ROOT,
    probe: bool = True,
) -> dict[str, Any]:
    teacher = Path(teacher)
    receipts_dir = Path(receipts_dir)
    source = repo_root / "tools/native/moe/draft/v3/scratch_teacher_l39.cpp"
    p02_source = repo_root / "tools/native/moe/draft/v3/scratch_teacher.cpp"
    build_script = repo_root / "tools/native/moe/draft/v3/compile_teacher_l39.ps1"
    object_path = teacher.with_suffix(".obj")
    evidence: dict[str, Any] = {
        "binary": file_info(teacher, digest=True),
        "object": file_info(object_path, digest=True),
        "source": file_info(source, digest=True),
        "build_script": file_info(build_script, digest=True),
        "build_receipt": _verify_hash_list(receipts_dir / "teacher-layer39-build.json"),
        "p02_source": file_info(p02_source, digest=True),
        "p02_build_receipt": _verify_hash_list(receipts_dir / "teacher-wave2-build.json"),
        "static_libraries_receipt": _verify_hash_list(Path(libs_receipt)),
        "executable_probe": (
            _probe_executable(teacher) if probe else {"status": "NOT_RUN"}
        ),
    }
    return evidence


def collect_target_assets(
    *,
    target_dir: Path,
    assets_receipt: Path,
    baseline_doc: Path,
    hash_now: bool = True,
) -> dict[str, Any]:
    target_dir = Path(target_dir)
    expected: dict[str, dict[str, Any]] = {}
    references: list[dict[str, Any]] = []
    assets_info = file_info(assets_receipt, digest=False)
    if assets_info["exists"]:
        assets = read_json(assets_receipt).get("assets", [])
        assets_info["status"] = "PRESENT"
        references.append(
            {
                "kind": "runtime_assets_receipt",
                "path": str(assets_receipt),
                "sha256": lt.sha256_file(assets_receipt),
            }
        )
        for item in assets:
            if item.get("file") in SHARDS:
                expected[item["file"]] = {
                    "bytes": int(item["bytes"]),
                    "sha256": str(item["sha256"]),
                    "source": str(assets_receipt),
                }
    else:
        assets_info["status"] = "MISSING"
    baseline_info = file_info(baseline_doc, digest=True)
    if baseline_info["exists"]:
        baseline_assets = read_json(baseline_doc).get("assets", [])
        references.append(
            {
                "kind": "baseline_doc",
                "path": str(baseline_doc),
                "sha256": baseline_info["sha256"],
            }
        )
        for item in baseline_assets:
            name = item.get("file")
            if name not in SHARDS:
                continue
            entry = {
                "bytes": int(item["bytes"]),
                "sha256": str(item["sha256"]),
                "source": str(baseline_doc),
            }
            if name in expected and expected[name] != entry:
                raise lt.TraceValidationError(
                    f"baseline.json and assets.json disagree for {name}"
                )
            expected.setdefault(name, entry)
    files = []
    ok = True
    for name in SHARDS:
        info = file_info(target_dir / name, digest=hash_now)
        wanted = expected.get(name)
        info["name"] = name
        info["expected_bytes"] = wanted["bytes"] if wanted else None
        info["expected_sha256"] = wanted["sha256"] if wanted else None
        info["expected_source"] = wanted["source"] if wanted else None
        if not info["exists"]:
            info["matches_expected"] = False
            info["status"] = "MISSING"
            ok = False
        elif wanted is None:
            info["matches_expected"] = None
            info["status"] = "UNVERIFIED_NO_REFERENCE"
            ok = False
        elif hash_now:
            info["matches_expected"] = bool(
                info["sha256"] == wanted["sha256"]
                and info["bytes"] == wanted["bytes"]
            )
            info["status"] = "PASS" if info["matches_expected"] else "MISMATCH"
            ok = ok and info["matches_expected"]
        else:
            info["matches_expected"] = None
            info["status"] = "HASH_NOT_RECOMPUTED"
            ok = False
        files.append(info)
    return {
        "root": str(target_dir),
        "primary_shard": str(target_dir / SHARDS[0]),
        "assets_receipt": assets_info,
        "references": references,
        "files": files,
        "expected_hashes_verified_against": [
            ref["path"] for ref in references if ref["kind"] == "baseline_doc"
        ]
        or ([str(assets_receipt)] if assets_info["exists"] else []),
        "status": "PASS" if ok else "UNVERIFIED",
    }


def inspect_capture_receipt(
    *,
    path: Path,
    split: str,
    output_path: Path,
    log_path: Path,
    error_path: Path,
    lengths: list[int],
    expected_format: str,
) -> dict[str, Any]:
    info = file_info(path, digest=True)
    if not info["exists"]:
        return {"path": str(path), "status": "MISSING", "sha256": None}
    receipt = read_json(path)
    mismatches: list[str] = []
    checks = 0

    def check(condition: bool, field: str) -> None:
        nonlocal checks
        checks += 1
        if not condition:
            mismatches.append(field)

    check(receipt.get("format") == expected_format, "format")
    check(receipt.get("split") == split, "split")
    check(
        receipt.get("output_sha256") == lt.sha256_file(output_path),
        "output_sha256",
    )
    check(
        receipt.get("output_bytes") == output_path.stat().st_size,
        "output_bytes",
    )
    check(receipt.get("log_sha256") == lt.sha256_file(log_path), "log_sha256")
    check(
        receipt.get("error_sha256") == lt.sha256_file(error_path),
        "error_sha256",
    )
    if "lengths" in receipt:
        check(receipt.get("lengths") == lengths, "lengths")
    if mismatches:
        raise lt.TraceValidationError(
            f"original capture receipt {path} conflicts with current files: "
            + ", ".join(mismatches)
        )
    return {
        "path": str(path),
        "status": "MATCH",
        "sha256": info["sha256"],
        "fields_checked": checks,
    }


def inspect_sampling_header_source(source_path: Path) -> dict[str, Any]:
    text = Path(source_path).read_text(encoding="utf-8")
    checks = {
        "sampler_constants": (
            "p.seed=42;p.temp=.6f;p.top_k=20;p.top_p=.9f;p.min_p=0.f;"
            in text
        ),
        "penalties": "p.penalty_repeat=1.05f;p.penalty_last_n=64;" in text,
        "maxnew_parameter_present": "maxnew" in text,
        "limit_100_arg_contract": "argc!=8" in text,
    }
    return {
        "seed": 42,
        "temperature": 0.6,
        "top_k": 20,
        "top_p": 0.9,
        "min_p": 0.0,
        "repeat_penalty": 1.05,
        "repeat_last_n": 64,
        "source": str(source_path),
        "source_consistent": all(checks.values()),
        "source_checks": checks,
        "original_receipt_verified": False,
        "observed_in_log": False,
        "note": "Sampler values are read post hoc from scratch_teacher_l39.cpp; no original receipt or argv log survived.",
    }


# --------------------------------------------------------------------------
# Runtime log parsing and static semantics
# --------------------------------------------------------------------------
def parse_teacher_runtime(error_text: str) -> dict[str, Any]:
    out: dict[str, Any] = {}
    patterns = {
        "model_path": r"llama_model_loader: loaded meta data .*? from (.+?) \(version ",
        "n_layer": r"^print_info: n_layer\s*=\s*(\d+)",
        "n_layer_all": r"^print_info: n_layer_all\s*=\s*(\d+)",
        "n_embd": r"^print_info: n_embd\s*=\s*(\d+)",
        "n_vocab": r"^print_info: n_vocab\s*=\s*(\d+)",
        "n_ctx": r"^llama_context: n_ctx\s*=\s*(\d+)",
        "n_batch": r"^llama_context: n_batch\s*=\s*(\d+)",
        "n_ubatch": r"^llama_context: n_ubatch\s*=\s*(\d+)",
        "n_seq_max": r"^llama_context: n_seq_max\s*=\s*(\d+)",
        "load_mode": r"load_mode = (\w+)",
    }
    for key, pattern in patterns.items():
        match = re.search(pattern, error_text, re.MULTILINE)
        if match:
            value = match.group(1)
            out[key] = value if key in ("model_path", "load_mode") else int(value)
    out["layer_inp"] = [
        {"lid": int(lid), "enable": int(enable)}
        for lid, enable in re.findall(
            r"set_embeddings_layer_inp: lid = (\d+), enable = (\d+)", error_text
        )
    ]
    return out


def runtime_checks(
    runtime: dict[str, Any], *, expected_lids: tuple[int, ...], target_path: Path
) -> dict[str, Any]:
    checks: dict[str, Any] = {}
    missing: list[str] = []
    mismatches: list[str] = []
    for key, expected in REQUIRED_RUNTIME.items():
        observed = runtime.get(key)
        if observed is None:
            missing.append(key)
            checks[key] = {"expected": expected, "observed": None, "status": "NOT_OBSERVED"}
        elif int(observed) != expected:
            mismatches.append(key)
            checks[key] = {"expected": expected, "observed": observed, "status": "MISMATCH"}
        else:
            checks[key] = {"expected": expected, "observed": observed, "status": "MATCH"}
    load_mode = runtime.get("load_mode")
    if load_mode is None:
        missing.append("load_mode")
        checks["load_mode"] = {"expected": "mmap", "observed": None, "status": "NOT_OBSERVED"}
    elif load_mode != "mmap":
        mismatches.append("load_mode")
        checks["load_mode"] = {"expected": "mmap", "observed": load_mode, "status": "MISMATCH"}
    else:
        checks["load_mode"] = {"expected": "mmap", "observed": load_mode, "status": "MATCH"}
    model_path = runtime.get("model_path")
    if model_path is None:
        missing.append("model_path")
        checks["model_path"] = {
            "expected": str(target_path),
            "observed": None,
            "status": "NOT_OBSERVED",
        }
    else:
        matches = Path(model_path).resolve() == Path(target_path).resolve()
        if not matches:
            mismatches.append("model_path")
        checks["model_path"] = {
            "expected": str(target_path),
            "observed": model_path,
            "status": "MATCH" if matches else "MISMATCH",
        }
    layer_inp = runtime.get("layer_inp", [])
    enabled = sorted(item["lid"] for item in layer_inp if item["enable"] == 1)
    if not layer_inp:
        missing.append("layer_inp")
        checks["layer_inp"] = {
            "expected_lids": list(expected_lids),
            "observed": [],
            "status": "NOT_OBSERVED",
        }
    elif enabled != sorted(expected_lids):
        mismatches.append("layer_inp")
        checks["layer_inp"] = {
            "expected_lids": list(expected_lids),
            "observed": layer_inp,
            "status": "MISMATCH",
        }
    else:
        checks["layer_inp"] = {
            "expected_lids": list(expected_lids),
            "observed": layer_inp,
            "status": "MATCH",
        }
    status = "MISMATCH" if mismatches else ("INCOMPLETE" if missing else "PASS")
    return {
        "status": status,
        "checks": checks,
        "missing_fields": missing,
        "mismatches": mismatches,
        "observed": runtime,
    }


SEMANTIC_SOURCES = {
    "third_party/llama.cpp/src/models/qwen4exp.cpp": [
        "static ggml_tensor * hc_stream_mean(ggml_context * ctx, ggml_tensor * x)",
        "return ggml_scale(ctx, acc, 1.0f / (float) hc);",
        "const bool capture = (size_t) il < cparams.embeddings_layer_inp.size() && cparams.embeddings_layer_inp[il];",
        "if (capture && !cparams.layer_inp_attn_mix) {",
        "res->t_layer_inp[il] = hc_stream_mean(ctx0, res_hc);",
        "if (capture && cparams.layer_inp_attn_mix) {",
        "res->t_layer_inp[il] = cur;",
        "hc_mix head_mix = build_hc_mix(res_hc,",
        "res->t_h_nextn = ggml_reshape_2d(ctx0, res_hc, n_embd*hc, res_hc->ne[2]);",
    ],
    "third_party/llama.cpp/src/llama-cparams.h": [
        "bool layer_inp_attn_mix = false;",
    ],
    "third_party/llama.cpp/src/llama-context.cpp": [
        "bool llama_context::extract_layer_inputs(const llm_graph_result * res, size_t token_offset, size_t n_tokens)",
        "const size_t dst_offset = token_offset * row_floats;",
        "ggml_backend_tensor_get_async(backend, t, embd_layer_inp[il].data + dst_offset, 0, nbytes);",
        "bool extract_all_idxs = extract_layer_inputs(res, n_tokens_prev, ubatch.n_tokens);",
        "n_tokens_prev  += ubatch.n_tokens;",
        "float * llama_context::get_embeddings_layer_inp(uint32_t lid)",
        "return embd_layer_inp[lid].data;",
    ],
    "third_party/llama.cpp/src/llama-graph.cpp": [
        "ggml_set_output(t_layer_inp[il]);",
    ],
    "tools/native/moe/draft/v3/scratch_teacher_l39.cpp": [
        "constexpr int D=2048, K=20, L[1]={39};",
        "for(uint32_t l:L)llama_set_embeddings_layer_inp(ctx.get(),l,true);",
        "for(int l:L){",
        "float*x=llama_get_embeddings_layer_inp(c,l);",
        "const float * features=x+size_t(row)*D;",
        "const int rows=step==0?int(history.size()):1;",
        "save(out,ctx.get(),task,step,next,distribution,rows-1);",
        "Header hdr{{'M','C','A','V','3','P','0','3'},1,D,K,248320};",
    ],
}


def build_static_semantics() -> dict[str, Any]:
    files = []
    missing: list[dict[str, str]] = []
    for rel, snippets in SEMANTIC_SOURCES.items():
        path = REPO_ROOT / rel
        info = file_info(path, digest=True)
        files.append(info)
        if not info["exists"]:
            missing.extend({"file": rel, "snippet": "<file missing>"} for _ in snippets)
            continue
        text = path.read_text(encoding="utf-8", errors="replace")
        for snippet in snippets:
            if snippet not in text:
                missing.append({"file": rel, "snippet": snippet})
    if missing:
        raise lt.TraceValidationError(
            "static semantic source checks failed: "
            + json.dumps(missing[:5], ensure_ascii=False)
        )
    return {
        "layer_zero_based": 39,
        "layer_role": (
            "input to the final Transformer block (block index 39 of 0..39); "
            "the hyper-connection residual state after block 38 and before "
            "block 39's PLE/attention/FFN"
        ),
        "captured_state": "res_hc (hyper-connection residual streams) at start of block 39 loop",
        "tensor": "res->t_layer_inp[39]",
        "representation": "hc_stream_mean",
        "representation_detail": (
            "arithmetic mean over the hc hyper-connection streams of res_hc, "
            "computed by hc_stream_mean(): ggml_scale(sum_s res_hc[:,s,:], 1/hc)"
        ),
        "layer_inp_attn_mix": False,
        "is_attention_mix": False,
        "is_final_mixer_output": False,
        "is_mtp_hidden": False,
        "forbidden_interpretations": {
            "attention_mix": "not selected: layer_inp_attn_mix defaults false and the teacher never enables it; the attention-mix branch at qwen4exp.cpp:531-533 is not taken",
            "final_mixer_output": "not captured: head_mix at qwen4exp.cpp:585-588 runs after all blocks; L39 is captured before block 39",
            "mtp_hidden": "not captured: t_h_nextn at qwen4exp.cpp:573-576 is the MTP input; layer_inp is a different tensor",
        },
        "batch_indexing": {
            "n_batch": 512,
            "n_ubatch": 32,
            "explanation": (
                "extract_layer_inputs copies each ubatch's t_layer_inp rows into "
                "host embd_layer_inp[lid] at token_offset*row_floats, and "
                "n_tokens_prev accumulates ubatch.n_tokens. A prefill split into "
                "32-token ubatches therefore fills rows 0..history.size()-1. The "
                "teacher reads row=history.size()-1 for prefill (step 0) and row=0 "
                "for every single-token decode. This is static code evidence only."
            ),
            "source_files": ["third_party/llama.cpp/src/llama-context.cpp", "third_party/llama.cpp/src/llama-graph.cpp"],
        },
        "source_files": files,
        "snippet_checks": {
            "status": "PASS",
            "checked": sum(len(v) for v in SEMANTIC_SOURCES.values()),
            "missing": [],
        },
        "empirical_probe": {
            "status": "NOT_RUN",
            "reason": (
                "No isolated llama.cpp probe was run: the original build receipts "
                "and static-library list (.verify/qwen4-mobile/exp04/draft/libs-w01.json) "
                "are missing, so an independent harness cannot be linked from "
                "verified inputs, and this task does not modify native runtime/tests."
            ),
            "required_checks": [
                "prefill last row vs single-shot reference (index history.size()-1)",
                "single-token decode row 0 after prefill (index 0)",
                "prefill crossing 32-row ubatch boundary (rows 31/32/33 and last)",
                "batched verification middle rows retained with batch.logits",
                "rows retained after rejected drafter tokens / rollback",
                "same-prefix one-shot versus batched capture: error and index report",
            ],
        },
        "online_device_semantic_equivalence": {
            "status": "NOT_RUN",
            "reason": (
                "Device/Gradle/ADB work is outside this task's scope; no online "
                "tap with identical HC-mean semantics has been verified. If the "
                "device runtime cannot expose this exact semantic, this feature "
                "must be dropped per handoff 1B.4."
            ),
        },
    }


# --------------------------------------------------------------------------
# Shared audit helpers
# --------------------------------------------------------------------------
def _receipt_evidence(
    *,
    split: str,
    receipts_dir: Path,
    p03_path: Path,
    p03_log: Path,
    p03_err: Path,
    p03_lengths: list[int],
    p02_path: Path,
    p02_log: Path,
    p02_err: Path,
    p02_lengths: list[int],
) -> dict[str, Any]:
    return {
        "expected_dir": str(receipts_dir),
        "directory_exists": receipts_dir.is_dir(),
        "p03_capture": inspect_capture_receipt(
            path=receipts_dir / f"{split}-wave4-l39-capture.json",
            split=split,
            output_path=p03_path,
            log_path=p03_log,
            error_path=p03_err,
            lengths=p03_lengths,
            expected_format="MCAV3L39CAP01",
        ),
        "p02_capture": inspect_capture_receipt(
            path=receipts_dir / f"{split}-wave4-capture.json",
            split=split,
            output_path=p02_path,
            log_path=p02_log,
            error_path=p02_err,
            lengths=p02_lengths,
            expected_format="MCAV3WAVE4CAP01",
        ),
    }


def _missing_evidence(
    *,
    split: str,
    receipts_dir: Path,
    prompts_evidence: dict[str, Any],
    teacher: dict[str, Any],
    target: dict[str, Any],
    receipts: dict[str, Any],
    semantic: dict[str, Any],
) -> list[dict[str, Any]]:
    missing: list[dict[str, Any]] = []

    def add(item: str, path: Any, impact: str, status: str = "MISSING") -> None:
        missing.append(
            {"item": item, "expected_path": None if path is None else str(path), "status": status, "impact": impact}
        )

    for key, label in (
        ("p03_capture", f"original P03 {split} on-policy capture receipt"),
        ("p02_capture", f"original P02 {split} capture receipt"),
    ):
        if receipts[key].get("status") != "MATCH":
            add(label, receipts[key].get("path"), "original on-policy provenance receipt is not available")
    origins = prompts_evidence["originals"]
    if origins["status"] != "VERIFIED":
        for name, info in origins["files"].items():
            if not info["exists"]:
                add(
                    f"original prompt artifact {name}",
                    info["path"],
                    "original prompt binary/manifest hashes cannot be compared; prompt bundle is reconstructed from source",
                )
    if teacher["build_receipt"].get("status") != "MATCH":
        add(
            "teacher-layer39-build.json",
            teacher["build_receipt"].get("path"),
            "original teacher build receipt (source/exe/obj/static-lib hashes) is not available",
        )
    if teacher["p02_build_receipt"].get("status") != "MATCH":
        add(
            "teacher-wave2-build.json",
            teacher["p02_build_receipt"].get("path"),
            "original P02 teacher build receipt is not available",
        )
    if teacher["static_libraries_receipt"].get("status") != "MATCH":
        add(
            "libs-w01.json (static libraries)",
            teacher["static_libraries_receipt"].get("path"),
            "static library hashes cannot be re-verified; only current exe/obj/source hashes exist",
        )
    if target["assets_receipt"]["status"] != "PRESENT":
        add(
            "assets.json (target hash receipt)",
            target["assets_receipt"]["path"],
            "runtime asset receipt is missing; target hashes were checked against baseline.json instead",
        )
    add(
        "original P03 capture argv and sampling receipt",
        None,
        "argv and sampler settings are inferred post hoc from source and output shape; not observed from a surviving receipt",
    )
    add(
        "empirical same-prefix single-step vs batched layer_inp probe",
        None,
        "batch indexing is verified statically only; no runtime probe was executed",
        status="NOT_RUN",
    )
    add(
        "online/device equivalence of HC-mean layer_inp semantic",
        None,
        "device runtime tap parity is unverified; device work is outside this task",
        status="NOT_RUN",
    )
    return missing


def _size_only_missing(evidence: dict[str, Any]) -> bool:
    return evidence.get("status") == "MISSING"


# --------------------------------------------------------------------------
# audit-existing
# --------------------------------------------------------------------------
def audit_existing(
    *,
    split: str,
    source: Path,
    base: Path,
    out: Path,
    receipts_dir: Path | None = None,
    prompts_dir: Path | None = None,
    prompts_source: Path | None = None,
    target_dir: Path | None = None,
    assets_receipt: Path | None = None,
    baseline_doc: Path | None = None,
    libs_receipt: Path | None = None,
    teacher: Path | None = None,
    hash_targets: bool = True,
) -> dict[str, Any]:
    out = Path(out)
    if out.exists():
        raise FileExistsError(f"refusing to overwrite existing receipt: {out}")
    split = lt.validate_split(split, allowed=("train", "dev"))
    source = Path(source)
    base = Path(base)
    receipts_dir = Path(receipts_dir or DEFAULT_RECEIPTS_DIR)
    prompts_dir = Path(prompts_dir or receipts_dir)
    prompts_source = Path(prompts_source or DEFAULT_PROMPTS_SOURCE)
    target_dir = Path(target_dir or DEFAULT_TARGET_DIR)
    assets_receipt = Path(assets_receipt or DEFAULT_ASSETS_RECEIPT)
    baseline_doc = Path(baseline_doc or DEFAULT_BASELINE_DOC)
    libs_receipt = Path(libs_receipt or DEFAULT_LIBS_RECEIPT)
    teacher = Path(
        teacher
        or os.environ.get("MCA_V3_L39_TEACHER")
        or DEFAULT_TEACHER
    )
    p03_bin = source / f"{split}.bin"
    p03_out = source / f"{split}.out"
    p03_err = source / f"{split}.err"
    p02_bin = base / f"{split}.bin"
    p02_out = base / f"{split}.out"
    p02_err = base / f"{split}.err"
    receipt: dict[str, Any] = {
        "format": "MCAV3L39AUDIT01",
        "created_utc": utc_now(),
        "split": split,
        "provenance": "post_hoc",
        "scope": "post_hoc_consistency_only",
        "status": "FAIL",
        "consistent": False,
        "original_capture_receipts_complete": False,
        "receipt_complete": False,
        "formal_training_receipt": False,
        "training_ready": False,
        "note": (
            "Post-hoc consistency audit of pre-existing files. Missing original "
            "receipts are reported as MISSING/null and were not recreated. This "
            "is not an original on-policy capture receipt and must not be used "
            "as proof of formal training provenance by itself."
        ),
    }
    try:
        for path in (p03_bin, p03_out, p03_err, p02_bin, p02_out, p02_err):
            if not path.is_file():
                raise FileNotFoundError(f"required trace/log missing: {path}")
        p03_log = lt.parse_completion_log(p03_out, limit=lt.P03_LIMIT, label=str(p03_out))
        p03_tasks = lt.read_p03(
            p03_bin,
            split=split,
            expected_tasks=len(p03_log),
            expected_lengths=[r["rows"] for r in p03_log],
            limit=lt.P03_LIMIT,
        )
        p03_log = lt.validate_completion_log(
            p03_out, p03_tasks, limit=lt.P03_LIMIT, label=str(p03_out)
        )
        p02_tasks = lt.read_p02(p02_bin, f"wave4_{split}")
        p02_log = lt.validate_completion_log(
            p02_out, p02_tasks, limit=lt.P02_LIMIT, label=str(p02_out)
        )
        alignment = lt.align_p02_p03(
            p02_tasks,
            p03_tasks,
            split=split,
            p02_log=p02_log,
            p03_log=p03_log,
            limit=lt.P03_LIMIT,
        )
        p03_stats = lt.summarize_p03(p03_tasks)
        p02_stats = lt.summarize_p02(p02_tasks)

        prompts_recon = build_prompt_bundle(prompts_source, write_dir=None)
        prompts_orig = inspect_original_prompts(prompts_dir)
        expected_count = prompts_recon["counts"][split]
        if len(p03_tasks) != expected_count or len(p02_tasks) != expected_count:
            raise lt.TraceValidationError(
                f"task count mismatch: reconstructed {split} prompts={expected_count}, "
                f"P03 tasks={len(p03_tasks)}, P02 tasks={len(p02_tasks)}"
            )
        if prompts_orig["status"] == "VERIFIED":
            for split_name in ("train", "dev"):
                if (
                    prompts_orig["splits"][split_name]["manifest"]["sha256"]
                    != prompts_recon["splits"][split_name]["manifest_sha256"]
                    or prompts_orig["splits"][split_name]["binary"]["sha256"]
                    != prompts_recon["splits"][split_name]["binary_sha256"]
                ):
                    raise lt.TraceValidationError(
                        f"original {split_name} prompt artifacts disagree with reconstructed source"
                    )
            prompts_status = "ORIGINAL_VERIFIED_MATCHES_RECONSTRUCTION"
        elif prompts_orig["status"] == "MISSING":
            prompts_status = "ORIGINAL_MISSING_RECONSTRUCTED_FROM_SOURCE"
        else:
            prompts_status = "ORIGINAL_PARTIAL_RECONSTRUCTED_FROM_SOURCE"
        prompts_evidence = {
            "directory": str(prompts_dir),
            "originals": prompts_orig,
            "reconstructed_from_source": prompts_recon,
            "status": prompts_status,
            "task_count_verified": {
                "split": split,
                "count": expected_count,
                "p02_tasks": len(p02_tasks),
                "p03_tasks": len(p03_tasks),
            },
        }

        teacher_ev = collect_teacher_evidence(
            teacher=teacher,
            receipts_dir=receipts_dir,
            libs_receipt=libs_receipt,
        )
        target_ev = collect_target_assets(
            target_dir=target_dir,
            assets_receipt=assets_receipt,
            baseline_doc=baseline_doc,
            hash_now=hash_targets,
        )
        target_primary = Path(target_ev["primary_shard"])
        p03_error_text = p03_err.read_text(encoding="utf-8", errors="replace")
        p02_error_text = p02_err.read_text(encoding="utf-8", errors="replace")
        runtime_p03 = parse_teacher_runtime(p03_error_text)
        runtime_p02 = parse_teacher_runtime(p02_error_text)
        checks_p03 = runtime_checks(
            runtime_p03, expected_lids=L39_LAYER_IDS, target_path=target_primary
        )
        checks_p02 = runtime_checks(
            runtime_p02, expected_lids=P02_LAYER_IDS, target_path=target_primary
        )
        if checks_p03["status"] == "MISMATCH" or checks_p02["status"] == "MISMATCH":
            raise lt.TraceValidationError(
                "teacher log runtime mismatch: "
                f"P03={checks_p03['mismatches']} P02={checks_p02['mismatches']}"
            )
        semantic = build_static_semantics()
        semantic["runtime_log_observations"] = {
            "p03": checks_p03,
            "p02": checks_p02,
        }
        receipts = _receipt_evidence(
            split=split,
            receipts_dir=receipts_dir,
            p03_path=p03_bin,
            p03_log=p03_out,
            p03_err=p03_err,
            p03_lengths=[len(t) for t in p03_tasks],
            p02_path=p02_bin,
            p02_log=p02_out,
            p02_err=p02_err,
            p02_lengths=[len(t.chosen) for t in p02_tasks],
        )
        sampling = inspect_sampling_header_source(
            REPO_ROOT / "tools/native/moe/draft/v3/scratch_teacher_l39.cpp"
        )
        command_inferred = [
            str(teacher),
            str(target_primary),
            str(prompts_dir / "teacher-wave4" / f"{split}.bin"),
            str(p03_bin),
            str(lt.P03_LIMIT),
            "0",
            str(expected_count),
            str(lt.P02_LIMIT),
        ]
        evidence = {
            "collector_source": file_info(V3_DIR / "capture_layer39.py", digest=True),
            "receipts": receipts,
            "prompts": prompts_evidence,
            "teacher": teacher_ev,
            "target_assets": target_ev,
            "runtime": {"p02": checks_p02, "p03": checks_p03},
            "sampling": sampling,
            "command": {
                "inferred": command_inferred,
                "observed_argv": False,
                "source": (
                    "inferred post hoc from scratch_teacher_l39.cpp (argc==8), "
                    "P03 rows=100/task, P03 completion log, and capture_layer39.py"
                ),
                "original_receipt": missing_or_none(receipts["p03_capture"]),
            },
        }
        missing = _missing_evidence(
            split=split,
            receipts_dir=receipts_dir,
            prompts_evidence=prompts_evidence,
            teacher=teacher_ev,
            target=target_ev,
            receipts=receipts,
            semantic=semantic,
        )
        if checks_p03["status"] == "INCOMPLETE":
            missing.append(
                {
                    "item": "P03 err-log runtime fields",
                    "expected_path": str(p03_err),
                    "status": "INCOMPLETE",
                    "impact": "observed fields: "
                    + ", ".join(checks_p03["missing_fields"]),
                }
            )
        warnings = [
            "provenance is post_hoc; no original on-policy receipt survived.",
            "original .verify/qwen4-mobile/exp13 prompt manifests/binaries, capture receipts, teacher build receipt, and .verify exp10/exp04 receipts are missing; nulls and MISSING entries are intentional and were not forged.",
            "prompt task counts and hashes were reconstructed deterministically from tools/native/moe/draft/v3/prompts_wave4.py; original prompt binaries were not recovered.",
            "sampler settings are read from source only and are not independently verified by an original receipt.",
            "target shard hashes match the tracked baseline.json reference (runtime assets.json receipt missing).",
            "static HC stream-mean semantics is checked against current source snippets; the empirical single-step-vs-batched probe and online device parity were not run.",
        ]
        if checks_p03["status"] == "INCOMPLETE":
            warnings.append(
                "some P03 err-log runtime fields were not observed: "
                + ", ".join(checks_p03["missing_fields"])
            )
        receipt.update(
            {
                "status": "PASS",
                "consistent": True,
                "task_count": expected_count,
                "task_count_source": (
                    "reconstructed prompts_wave4.py ({} tasks) cross-checked against "
                    "P02/P03 completion logs ({} / {} tasks); original manifests MISSING"
                ).format(expected_count, len(p02_tasks), len(p03_tasks)),
                "limits": {
                    "p03_rows_per_task": lt.P03_LIMIT,
                    "p02_rows_per_task": lt.P02_LIMIT,
                    "alignment_abs_tolerance": lt.ABS_PROB_TOL,
                    "alignment_rel_tolerance": lt.REL_PROB_TOL,
                },
                "p03": {
                    "root": str(source),
                    "binary": file_info(p03_bin),
                    "completion_log": file_info(p03_out),
                    "error_log": file_info(p03_err),
                    "header": {
                        "struct": "<8s4i",
                        "bytes": 24,
                        "magic": "MCAV3P03",
                        "layers": 1,
                        "hidden": 2048,
                        "max_support": 20,
                        "vocab": 248320,
                        "contains_task_count": False,
                    },
                    "tasks": len(p03_tasks),
                    "rows": sum(len(t) for t in p03_tasks),
                    "rows_per_task": [len(t) for t in p03_tasks],
                    "eog_per_task": [r["eog"] for r in p03_log],
                    "stats": p03_stats,
                },
                "p02": {
                    "root": str(base.resolve()),
                    "binary": file_info(p02_bin),
                    "completion_log": file_info(p02_out),
                    "error_log": file_info(p02_err),
                    "header": {
                        "struct": "<8s4i",
                        "bytes": 24,
                        "magic": "MCAV3P02",
                        "layers": 5,
                        "hidden": 2048,
                        "max_support": 20,
                        "vocab": 248320,
                    },
                    "tasks": len(p02_tasks),
                    "rows": sum(len(t.chosen) for t in p02_tasks),
                    "rows_per_task": [len(t.chosen) for t in p02_tasks],
                    "eog_per_task": [r["eog"] for r in p02_log],
                    "alignment_rows_used": alignment["rows_compared"],
                    "stats": p02_stats,
                },
                "alignment": alignment,
                "evidence": evidence,
                "missing_evidence": missing,
                "warnings": warnings,
                "original_capture_receipts_complete": False,
                "receipt_complete": False,
                "formal_training_receipt": False,
                "training_ready": False,
                "recommended_use": (
                    "diagnostic_only_pending_original_receipts_and_online_semantic_equivalence"
                ),
                "quarantine": None,
                "next_steps": [
                    "Use only as post-hoc diagnostic evidence unless the lead explicitly accepts the missing original receipts.",
                    "If L39 is used for formal training, obtain original capture receipts or explicitly classify the data as diagnostic; do not present this audit as an original receipt.",
                    "Run the same-prefix single-step vs batched layer_inp probe when verified static libraries/build inputs are available, and verify the online device tap exposes HC stream mean with identical indexing.",
                ],
                "semantics": semantic,
            }
        )
        write_new_json(out, receipt)
        return receipt
    except Exception as exc:
        failure = dict(receipt)
        failure.update(
            {
                "status": "FAIL",
                "consistent": False,
                "error": f"{type(exc).__name__}: {exc}",
                "mismatch": exc.to_dict()
                if isinstance(exc, lt.AlignmentMismatch)
                else None,
                "quarantine": {
                    "isolated": True,
                    "mode": "excluded_from_training; source files left untouched",
                    "split": split,
                    "p03": str(p03_bin),
                    "p02": str(p02_bin),
                    "p03_sha256": lt.sha256_file(p03_bin) if p03_bin.is_file() else None,
                    "p02_sha256": lt.sha256_file(p02_bin) if p02_bin.is_file() else None,
                    "reason": f"{type(exc).__name__}: {exc}",
                    "action_required": "Do not assemble this split; investigate the reported mismatch.",
                },
                "provenance": "post_hoc",
            }
        )
        if not out.exists():
            write_new_json(out, failure)
        raise


def missing_or_none(item: dict[str, Any]) -> Any:
    if item.get("status") == "MATCH":
        return {"path": item["path"], "sha256": item.get("sha256")}
    return None


# --------------------------------------------------------------------------
# capture-missing (dev only)
# --------------------------------------------------------------------------
class CaptureBlocked(RuntimeError):
    """Preflight evidence/resource condition prevents a real capture."""


def _check_train_audit(train_audit: Path, base: Path) -> dict[str, Any]:
    audit_path = Path(train_audit)
    if not audit_path.is_file():
        raise CaptureBlocked(f"train audit missing: {audit_path}")
    audit = read_json(audit_path)
    if audit.get("format") != "MCAV3L39AUDIT01":
        raise CaptureBlocked("train audit has wrong format")
    if audit.get("split") != "train":
        raise CaptureBlocked("train audit is not for split train")
    if audit.get("provenance") != "post_hoc":
        raise CaptureBlocked("train audit provenance is not post_hoc")
    if audit.get("status") != "PASS" or audit.get("consistent") is not True:
        raise CaptureBlocked("train audit is not a passing consistency audit")
    alignment = audit.get("alignment", {})
    if alignment.get("status") != "MATCH":
        raise CaptureBlocked("train audit alignment is not MATCH")
    if float(alignment.get("max_abs_p_error", 1.0)) > lt.ABS_PROB_TOL:
        raise CaptureBlocked("train audit probability error exceeds tolerance")
    p03 = audit.get("p03", {}).get("binary", {})
    p02 = audit.get("p02", {}).get("binary", {})
    if not p03.get("path") or not p02.get("path"):
        raise CaptureBlocked("train audit lacks P03/P02 binary paths")
    if lt.sha256_file(p03["path"]) != p03.get("sha256"):
        raise CaptureBlocked("P03 train shard changed since audit")
    if lt.sha256_file(p02["path"]) != p02.get("sha256"):
        raise CaptureBlocked("P02 train shard changed since audit")
    if Path(audit.get("p02", {}).get("root", "")).resolve() != Path(base).resolve():
        raise CaptureBlocked("P02 train audit root differs from --base")
    audit_sha = lt.sha256_file(audit_path)
    return {"path": str(audit_path), "sha256": audit_sha, "audit": audit}


def _audit_binding(audit_info: dict[str, Any]) -> dict[str, Any]:
    audit = audit_info["audit"]
    return {
        "path": audit_info["path"],
        "sha256": audit_info["sha256"],
        "format": audit.get("format"),
        "split": audit.get("split"),
        "provenance": audit.get("provenance"),
        "status": audit.get("status"),
        "consistent": audit.get("consistent"),
        "original_capture_receipts_complete": audit.get("original_capture_receipts_complete"),
        "training_ready": audit.get("training_ready"),
        "train_p03_sha256": audit["p03"]["binary"]["sha256"],
        "train_p02_sha256": audit["p02"]["binary"]["sha256"],
        "train_rows_compared": audit["alignment"]["rows_compared"],
        "train_task_count": audit["task_count"],
    }


def _quarantine_failure(
    out: Path,
    *,
    exc: Exception,
    base: Path,
    prompts_evidence: dict[str, Any] | None,
    teacher: dict[str, Any] | None,
    audit_info: dict[str, Any],
    partial: dict[str, Any] | None = None,
) -> dict[str, Any]:
    work = out / ".work"
    quarantine = out / "quarantine"
    moved: list[str] = []
    if work.exists() and not quarantine.exists():
        work.rename(quarantine)
        moved = sorted(p.name for p in quarantine.iterdir())
    elif work.exists():
        quarantine.mkdir(exist_ok=True)
        for item in work.iterdir():
            item.rename(quarantine / item.name)
            moved.append(item.name)
        work.rmdir()
    q_entry: dict[str, Any] = {
        "isolated": True,
        "directory": str(quarantine) if quarantine.exists() else None,
        "files": moved,
        "split": "dev",
    }
    if partial:
        q_entry.update(partial)
    if quarantine.exists():
        devbin = quarantine / "dev.bin"
        if devbin.is_file():
            q_entry["p03_sha256"] = lt.sha256_file(devbin)
            q_entry["p03_bytes"] = devbin.stat().st_size
    failure = {
        "format": "MCAV3L39DEV01",
        "created_utc": utc_now(),
        "split": "dev",
        "provenance": "post_hoc",
        "scope": "post_hoc_dev_recapture",
        "status": "FAIL",
        "consistent": False,
        "original_capture_receipts_complete": False,
        "formal_training_receipt": False,
        "training_ready": False,
        "error": f"{type(exc).__name__}: {exc}",
        "mismatch": exc.to_dict() if isinstance(exc, lt.AlignmentMismatch) else None,
        "quarantine": q_entry,
        "train_audit": _audit_binding(audit_info),
        "evidence": {
            "prompts": prompts_evidence,
            "teacher": teacher,
        },
        "note": (
            "Dev recapture failed post-hoc validation. Partial P03 output, if any, "
            "is isolated under quarantine/ and must not be used. Old source data "
            "and existing receipts were not modified."
        ),
    }
    write_new_json(out / "l39-dev.json", failure)
    failure["format"] = "MCAV3L39DEVCAP01"
    write_new_json(out / "dev-capture.json", failure)
    return failure


def capture_missing(
    *,
    split: str,
    base: Path,
    train_audit: Path,
    out: Path,
    receipts_dir: Path | None = None,
    prompts_source: Path | None = None,
    teacher: Path | None = None,
    target_dir: Path | None = None,
    assets_receipt: Path | None = None,
    baseline_doc: Path | None = None,
    libs_receipt: Path | None = None,
    hash_targets: bool = True,
) -> dict[str, Any]:
    if split != "dev":
        raise ValueError(
            f"capture-missing supports only --split dev; refusing split {split!r} "
            "(train already exists and blind/holdout is forbidden)"
        )
    out = Path(out)
    if out.exists():
        raise FileExistsError(f"refusing to overwrite existing output: {out}")
    base = Path(base)
    out_resolved = out.resolve()
    if out_resolved == base.resolve() or base.resolve() in out_resolved.parents:
        raise ValueError("--out must be outside the read-only P02 base directory")
    receipts_dir = Path(receipts_dir or DEFAULT_RECEIPTS_DIR)
    if receipts_dir.exists() and (
        out_resolved == receipts_dir.resolve()
        or receipts_dir.resolve() in out_resolved.parents
    ):
        raise ValueError("--out must not be inside the old receipts directory")
    prompts_source = Path(prompts_source or DEFAULT_PROMPTS_SOURCE)
    teacher = Path(teacher or os.environ.get("MCA_V3_L39_TEACHER") or DEFAULT_TEACHER)
    target_dir = Path(target_dir or DEFAULT_TARGET_DIR)
    assets_receipt = Path(assets_receipt or DEFAULT_ASSETS_RECEIPT)
    baseline_doc = Path(baseline_doc or DEFAULT_BASELINE_DOC)
    libs_receipt = Path(libs_receipt or DEFAULT_LIBS_RECEIPT)

    audit_info = _check_train_audit(Path(train_audit), base)
    audit = audit_info["audit"]
    evidence = audit.get("evidence", {})
    collector_path = V3_DIR / "capture_layer39.py"
    if evidence.get("collector_source", {}).get("sha256") != lt.sha256_file(collector_path):
        raise CaptureBlocked(
            "capture_layer39.py changed since the train audit; regenerate audit first"
        )
    if not prompts_source.is_file():
        raise CaptureBlocked(f"prompt source missing: {prompts_source}")
    if lt.sha256_file(prompts_source) != evidence.get("prompts", {}).get("reconstructed_from_source", {}).get("source", {}).get("sha256"):
        raise CaptureBlocked("prompts_wave4.py changed since the train audit")
    audit_source_sha = evidence.get("teacher", {}).get("source", {}).get("sha256")
    current_source = REPO_ROOT / "tools/native/moe/draft/v3/scratch_teacher_l39.cpp"
    if lt.sha256_file(current_source) != audit_source_sha:
        raise CaptureBlocked("scratch_teacher_l39.cpp changed since the train audit")
    if not teacher.is_file():
        raise CaptureBlocked(f"teacher executable missing: {teacher}")
    teacher_sha = lt.sha256_file(teacher)
    audit_exe_sha = evidence.get("teacher", {}).get("binary", {}).get("sha256")
    if teacher_sha != audit_exe_sha:
        raise CaptureBlocked(
            f"teacher executable hash {teacher_sha} differs from train audit {audit_exe_sha}"
        )
    probe = _probe_executable(teacher)
    if not probe["ok"]:
        raise CaptureBlocked(f"teacher executable probe failed: {probe}")

    p02_dev_bin = base / "dev.bin"
    p02_dev_out = base / "dev.out"
    p02_dev_err = base / "dev.err"
    for path in (p02_dev_bin, p02_dev_out, p02_dev_err):
        if not path.is_file():
            raise CaptureBlocked(f"required P02 dev artifact missing: {path}")
    p02_dev = lt.read_p02(p02_dev_bin, "wave4_dev")
    p02_dev_log = lt.validate_completion_log(
        p02_dev_out, p02_dev, limit=lt.P02_LIMIT, label=str(p02_dev_out)
    )
    train_values, dev_values = load_prompt_values(prompts_source)
    if len(dev_values) != len(p02_dev):
        raise CaptureBlocked(
            f"prompt source DEV count {len(dev_values)} != P02 dev tasks {len(p02_dev)}"
        )
    if len(train_values) != int(audit["task_count"]):
        raise CaptureBlocked(
            f"prompt source TRAIN count {len(train_values)} != audited train task count {audit['task_count']}"
        )

    target_ev = collect_target_assets(
        target_dir=target_dir,
        assets_receipt=assets_receipt,
        baseline_doc=baseline_doc,
        hash_now=hash_targets,
    )
    if target_ev["status"] != "PASS":
        raise CaptureBlocked(
            "target assets are not verified: "
            + ", ".join(f"{f['name']}={f['status']}" for f in target_ev["files"])
        )
    for current, audited in zip(target_ev["files"], evidence.get("target_assets", {}).get("files", [])):
        if current.get("sha256") != audited.get("sha256") or current.get("bytes") != audited.get("bytes"):
            raise CaptureBlocked(f"target asset changed since train audit: {current['path']}")
    target_primary = Path(target_ev["primary_shard"])

    # Preflight done. Create only the new isolated output tree.
    out.mkdir(parents=True, exist_ok=False)
    work = out / ".work"
    work.mkdir()
    prompts_evidence: dict[str, Any] | None = None
    teacher_ev: dict[str, Any] | None = None
    partial: dict[str, Any] = {}
    try:
        prompts_evidence = build_prompt_bundle(prompts_source, write_dir=out / "prompts")
        if prompts_evidence["counts"] != {"train": len(train_values), "dev": len(dev_values)}:
            raise CaptureBlocked("reconstructed prompt counts changed unexpectedly")
        prompt_bin = out / "prompts" / "teacher-wave4" / "dev.bin"
        p03_work = work / "dev.bin"
        out_work = work / "dev.out"
        err_work = work / "dev.err"
        command = [
            str(teacher),
            str(target_primary),
            str(prompt_bin),
            str(p03_work),
            str(lt.P03_LIMIT),
            "0",
            str(len(dev_values)),
            str(lt.P02_LIMIT),
        ]
        started = utc_now()
        clock = time.perf_counter()
        with out_work.open("xb") as stdout, err_work.open("xb") as stderr:
            completed = subprocess.run(
                command,
                cwd=str(REPO_ROOT),
                stdout=stdout,
                stderr=stderr,
                check=False,
            )
        elapsed = round(time.perf_counter() - clock, 3)
        partial["command"] = command
        partial["seconds"] = elapsed
        teacher_ev = collect_teacher_evidence(
            teacher=teacher,
            receipts_dir=receipts_dir,
            libs_receipt=libs_receipt,
            probe=False,
        )
        teacher_ev["executable_probe"] = probe
        if completed.returncode != 0:
            tail = err_work.read_text(encoding="utf-8", errors="replace")[-1200:]
            raise RuntimeError(
                f"teacher exited {completed.returncode} for command {command}; stderr tail: {tail}"
            )
        p03_log = lt.parse_completion_log(out_work, limit=lt.P03_LIMIT, label=str(out / "dev.out"))
        p03_tasks = lt.read_p03(
            p03_work,
            split="dev",
            expected_tasks=len(dev_values),
            expected_lengths=[r["rows"] for r in p03_log],
            limit=lt.P03_LIMIT,
        )
        p03_log = lt.validate_completion_log(
            out_work, p03_tasks, limit=lt.P03_LIMIT, label=str(out / "dev.out")
        )
        if len(p03_tasks) != len(p02_dev):
            raise lt.TraceValidationError(
                f"dev P03 task count {len(p03_tasks)} != P02 dev {len(p02_dev)}"
            )
        alignment = lt.align_p02_p03(
            p02_dev,
            p03_tasks,
            split="dev",
            p02_log=p02_dev_log,
            p03_log=p03_log,
            limit=lt.P03_LIMIT,
        )
        p03_stats = lt.summarize_p03(p03_tasks)
        runtime_text = err_work.read_text(encoding="utf-8", errors="replace")
        runtime = parse_teacher_runtime(runtime_text)
        checks = runtime_checks(runtime, expected_lids=L39_LAYER_IDS, target_path=target_primary)
        if checks["status"] != "PASS":
            raise lt.TraceValidationError(
                f"dev teacher runtime checks not PASS: status={checks['status']} "
                f"missing={checks['missing_fields']} mismatch={checks['mismatches']}"
            )
        rows_per_task = [r["rows"] for r in p03_log]
        early_eog = [r["task"] for r in p03_log if r["eog"] == 1]
        short_tasks = [r["task"] for r in p03_log if r["rows"] < lt.P03_LIMIT]
        if short_tasks and not all(r["eog"] == 1 for r in p03_log if r["task"] in short_tasks):
            raise lt.TraceValidationError("short dev task without EOG")
        # Move validated artifacts into final names; never write outside out.
        out_work.replace(out / "dev.out")
        err_work.replace(out / "dev.err")
        p03_work.replace(out / "dev.bin")
        work.rmdir()
        p02_dev_receipt = inspect_capture_receipt(
            path=receipts_dir / "dev-wave4-capture.json",
            split="dev",
            output_path=p02_dev_bin,
            log_path=p02_dev_out,
            error_path=p02_dev_err,
            lengths=[len(t.chosen) for t in p02_dev],
            expected_format="MCAV3WAVE4CAP01",
        )
        originals = inspect_original_prompts(receipts_dir)
        prompts_block = {
            "originals": originals,
            "reconstructed_from_source": prompts_evidence,
            "status": "ORIGINAL_MISSING_RECONSTRUCTED_FROM_SOURCE",
        }
        semantic = build_static_semantics()
        semantic["runtime_log_observations"] = {"dev_capture": checks}
        receipts_block = {
            "expected_dir": str(receipts_dir),
            "directory_exists": receipts_dir.is_dir(),
            "p03_original_dev_capture": {
                "path": str(receipts_dir / "dev-wave4-l39-capture.json"),
                "status": "MISSING",
            },
            "p02_capture": p02_dev_receipt,
            "new_dev_capture": {
                "path": str(out / "dev-capture.json"),
                "status": "CREATED_NOW_POST_HOC",
            },
        }
        missing = _missing_evidence(
            split="dev",
            receipts_dir=receipts_dir,
            prompts_evidence=prompts_block,
            teacher=teacher_ev,
            target=target_ev,
            receipts={
                "p03_capture": {"path": str(receipts_dir / "dev-wave4-l39-capture.json"), "status": "MISSING"},
                "p02_capture": p02_dev_receipt,
            },
            semantic=semantic,
        )
        missing.insert(
            0,
            {
                "item": "original dev P03 capture from exp13",
                "expected_path": str(receipts_dir / "dev-wave4-l39-capture.json"),
                "status": "MISSING",
                "impact": "dev P03 did not exist before this run; this run captures it now from reconstructed prompts with the surviving teacher executable.",
            },
        )
        warnings = [
            "provenance is post_hoc: this dev shard was captured now in an isolated runRoot directory, not by the lost original on-policy session.",
            "prompts were rebuilt deterministically from tools/native/moe/draft/v3/prompts_wave4.py because original exp13 prompt manifests/binaries are missing; alignment against P02 dev first 100 rows is the functional cross-check.",
            "teacher executable is the surviving temp binary whose hash equals the hash audited against the train shard; original teacher-layer39-build.json and static-library receipts are missing.",
            "command, logs, P03 output and prompt bundle under this directory are newly generated and frozen read-only by hash; existing source files were not modified.",
            "the new dev shard is diagnostic/post-hoc evidence unless the lead explicitly accepts the missing original receipts; empirical same-prefix probe and online device parity remain NOT_RUN.",
        ]
        dev_bin_final = out / "dev.bin"
        dev_out_final = out / "dev.out"
        dev_err_final = out / "dev.err"
        receipt: dict[str, Any] = {
            "format": "MCAV3L39DEVCAP01",
            "created_utc": utc_now(),
            "split": "dev",
            "provenance": "post_hoc",
            "scope": "post_hoc_dev_recapture",
            "status": "PASS",
            "consistent": True,
            "original_capture_receipts_complete": False,
            "receipt_complete": False,
            "formal_training_receipt": False,
            "training_ready": False,
            "note": (
                "Post-hoc isolated recapture of the missing dev split. Prompts "
                "reconstructed from prompts_wave4.py, teacher executable reused "
                "unchanged, P02 dev only read from base. Original receipts remain "
                "missing and are not fabricated."
            ),
            "recommended_use": "diagnostic_only_pending_explicit_acceptance_of_post_hoc_provenance_and_semantic_verification",
            "task_count": len(p03_tasks),
            "limits": {
                "p03_cap_rows_per_task": lt.P03_LIMIT,
                "maxnew": lt.P02_LIMIT,
                "alignment_abs_tolerance": lt.ABS_PROB_TOL,
                "alignment_rel_tolerance": lt.REL_PROB_TOL,
            },
            "command": {
                "argv": command,
                "cwd": str(REPO_ROOT),
                "started_utc": started,
                "seconds": elapsed,
                "exit_code": completed.returncode,
                "observed_argv": True,
                "note": "argv recorded directly by this capture; teacher-layer39.exe TARGET PROMPT_BIN NEW_OUT 100 0 8 128",
            },
            "all_tasks_reached_100_rows": not short_tasks,
            "early_eog_tasks": early_eog,
            "short_tasks": short_tasks,
            "rows_total": sum(rows_per_task),
            "rows_per_task": rows_per_task,
            "eog_per_task": [r["eog"] for r in p03_log],
            "p03": {
                "root": str(out),
                "binary": file_info(dev_bin_final),
                "completion_log": file_info(dev_out_final),
                "error_log": file_info(dev_err_final),
                "header": {
                    "struct": "<8s4i",
                    "bytes": 24,
                    "magic": "MCAV3P03",
                    "layers": 1,
                    "hidden": 2048,
                    "max_support": 20,
                    "vocab": 248320,
                    "contains_task_count": False,
                },
                "tasks": len(p03_tasks),
                "rows": sum(len(t) for t in p03_tasks),
                "stats": p03_stats,
            },
            "p02": {
                "root": str(base.resolve()),
                "binary": file_info(p02_dev_bin),
                "completion_log": file_info(p02_dev_out),
                "error_log": file_info(p02_dev_err),
                "tasks": len(p02_dev),
                "rows": sum(len(t.chosen) for t in p02_dev),
                "rows_per_task": [len(t.chosen) for t in p02_dev],
                "eog_per_task": [r["eog"] for r in p02_dev_log],
                "alignment_rows_used": alignment["rows_compared"],
            },
            "alignment": alignment,
            "train_audit": _audit_binding(audit_info),
            "evidence": {
                "collector_source": file_info(collector_path, digest=True),
                "receipts": receipts_block,
                "prompts": prompts_block,
                "teacher": teacher_ev,
                "target_assets": target_ev,
                "runtime": {"dev_capture": checks},
            },
            "prompts": prompts_block,
            "teacher": teacher_ev,
            "target_assets": target_ev,
            "runtime": {"dev_capture": checks},
            "semantics": semantic,
            "missing_evidence": missing,
            "warnings": warnings,
            "quarantine": None,
            "next_steps": [
                "Do not treat this recapture as an original on-policy receipt; original exp13 receipts are still missing.",
                "Use l39-dev for ablation/diagnostics only unless the lead explicitly accepts post-hoc provenance.",
                "Verify the online device layer_inp semantics before using L39 in formal training or product claims.",
            ],
        }
        write_new_json(out / "dev-capture.json", receipt)
        summary = dict(receipt)
        summary["format"] = "MCAV3L39DEV01"
        summary["detail_receipt"] = "dev-capture.json"
        write_new_json(out / "l39-dev.json", summary)
        return summary
    except Exception as exc:
        failure = _quarantine_failure(
            out,
            exc=exc,
            base=base,
            prompts_evidence=prompts_evidence,
            teacher=teacher_ev,
            audit_info=audit_info,
            partial=partial,
        )
        raise RuntimeError(
            f"capture-missing failed and quarantined partial output at {out}; see l39-dev.json: {exc}"
        ) from exc


# --------------------------------------------------------------------------
# CLI
# --------------------------------------------------------------------------
def _add_common_paths(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--base", required=True, help="P02 wave-4 base (MCA_V3_WAVE4_WORK)")
    parser.add_argument("--out", required=True, help="new output file/directory; must not exist")
    parser.add_argument("--receipts-dir", default=str(DEFAULT_RECEIPTS_DIR))
    parser.add_argument("--prompts-source", default=str(DEFAULT_PROMPTS_SOURCE))
    parser.add_argument("--teacher", default=os.environ.get("MCA_V3_L39_TEACHER", str(DEFAULT_TEACHER)))
    parser.add_argument("--target-dir", default=str(DEFAULT_TARGET_DIR))
    parser.add_argument("--assets-receipt", default=str(DEFAULT_ASSETS_RECEIPT))
    parser.add_argument("--baseline-doc", default=str(DEFAULT_BASELINE_DOC))
    parser.add_argument("--libs-receipt", default=str(DEFAULT_LIBS_RECEIPT))
    parser.add_argument("--no-target-hash", action="store_true", help="skip 24GB target sha256 recomputation (not for formal audit)")


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="capture_layer39.py",
        description=(
            "Post-hoc audit and isolated missing-dev capture for Qwen4 L39 P03 traces. "
            "Old source files are read-only; existing receipts are never overwritten."
        ),
    )
    sub = parser.add_subparsers(dest="command", required=True)
    audit = sub.add_parser("audit-existing", help="audit an existing P03 split against P02")
    audit.add_argument("--split", required=True, help="train or dev")
    audit.add_argument("--source", required=True, help="directory with existing <split>.bin/.out/.err")
    audit.add_argument("--prompts-dir", default=None, help="expected original prompt manifest directory (default: receipts-dir)")
    _add_common_paths(audit)
    capture = sub.add_parser("capture-missing", help="capture only the missing dev P03 split")
    capture.add_argument("--split", required=True, help="must be dev")
    capture.add_argument("--train-audit", required=True)
    _add_common_paths(capture)
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        if args.command == "audit-existing":
            receipt = audit_existing(
                split=args.split,
                source=Path(args.source),
                base=Path(args.base),
                out=Path(args.out),
                receipts_dir=Path(args.receipts_dir),
                prompts_dir=Path(args.prompts_dir) if args.prompts_dir else None,
                prompts_source=Path(args.prompts_source),
                teacher=Path(args.teacher),
                target_dir=Path(args.target_dir),
                assets_receipt=Path(args.assets_receipt),
                baseline_doc=Path(args.baseline_doc),
                libs_receipt=Path(args.libs_receipt),
                hash_targets=not args.no_target_hash,
            )
            print(
                json.dumps(
                    {
                        "status": receipt["status"],
                        "provenance": receipt["provenance"],
                        "split": receipt["split"],
                        "tasks": receipt["task_count"],
                        "rows_compared": receipt["alignment"]["rows_compared"],
                        "max_abs_p_error": receipt["alignment"]["max_abs_p_error"],
                        "original_capture_receipts_complete": receipt["original_capture_receipts_complete"],
                        "missing_evidence": len(receipt["missing_evidence"]),
                        "out": str(args.out),
                    },
                    ensure_ascii=False,
                ),
                flush=True,
            )
            return 0
        if args.command == "capture-missing":
            receipt = capture_missing(
                split=args.split,
                base=Path(args.base),
                train_audit=Path(args.train_audit),
                out=Path(args.out),
                receipts_dir=Path(args.receipts_dir),
                prompts_source=Path(args.prompts_source),
                teacher=Path(args.teacher),
                target_dir=Path(args.target_dir),
                assets_receipt=Path(args.assets_receipt),
                baseline_doc=Path(args.baseline_doc),
                libs_receipt=Path(args.libs_receipt),
                hash_targets=not args.no_target_hash,
            )
            print(
                json.dumps(
                    {
                        "status": receipt["status"],
                        "provenance": receipt["provenance"],
                        "split": receipt["split"],
                        "tasks": receipt["task_count"],
                        "rows": receipt["rows_total"],
                        "rows_per_task": receipt["rows_per_task"],
                        "eog_per_task": receipt["eog_per_task"],
                        "max_abs_p_error": receipt["alignment"]["max_abs_p_error"],
                        "output_sha256": receipt["p03"]["binary"]["sha256"],
                        "output_bytes": receipt["p03"]["binary"]["bytes"],
                        "original_capture_receipts_complete": receipt["original_capture_receipts_complete"],
                        "missing_evidence": len(receipt["missing_evidence"]),
                        "out": str(args.out),
                    },
                    ensure_ascii=False,
                ),
                flush=True,
            )
            return 0
        parser.error(f"unknown command {args.command}")
    except Exception as exc:
        print(f"{args.command} failed: {type(exc).__name__}: {exc}", file=sys.stderr, flush=True)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
