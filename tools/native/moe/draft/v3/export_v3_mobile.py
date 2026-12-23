"""Export and host-verify the independently trained mobile V3 draft.

The baseline candidate keeps the five-layer ``TransitionGRU`` layout and is
exported as MCAPFX02, exactly like the existing seed806 reference.  This file
reuses ``export_prefix.load_prefix``, ``export_prefix.encode`` and
``export_prefix.parity`` (no existing module is modified) and adds:

* strict identity checks between candidate.pt, candidate.json, init.json,
  vocab.json, config.json and data-manifest.json in the retained directory;
* an independent read-only binary inspection (header, vocabulary ids, tensor
  table with names/shapes/offsets/byte counts/SHA-256, exact equality with
  the loaded FP32 tensors);
* host verification with an existing checker binary.  The historical build
  receipt for the checker is missing; the actual binary on disk is hashed
  and cross-referenced against the checker digest recorded in the existing
  seed806 export card.  Verification is never skipped.

Output format for the baseline is MCAPFX02, 32-byte header ``<8s6i``:
magic, rows=8192, dim=384, embedding=128, key_size=64, vocab=248320,
features=10240, followed by rows little-endian int32 global IDs in ascending
order and the 29 FP32 tensors in ORDER + TRANSITION order.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import struct
import subprocess
import sys
import tempfile
import time
from datetime import datetime, timezone
from pathlib import Path

import numpy as np
import torch

HERE = Path(__file__).resolve().parent
TRAINING = HERE / "training"
REPO = HERE.parents[4]
for _entry in (str(HERE), str(TRAINING), str(HERE.parent)):
    if _entry not in sys.path:
        sys.path.insert(0, _entry)

import export_prefix as ep
from provenance import sha

import mobile_model as mm

RECEIPT_FORMAT = "MCAV3MOBILE_EXPORT01"
HEADER = struct.Struct("<8s6i")
# SHA-256 of the existing host checker rebuilt after the final prefix change
# and recorded as "checker" in C:/mca-independent-v3-wave4/seed806-transition.export.json.
CHECKER_SHA256 = "c95bc889744db4a71c5c9e168587d08f2a280abf724b8d213d98ee28f6e2a236"
DEFAULT_CHECKER = Path(
    os.environ.get("MCA_V3_CHECKER")
    or (Path(os.environ.get("TEMP") or tempfile.gettempdir()) / "mca-independent-v3-wave2" / "check-prefix-r4.exe")
)
SEED806_DIR = Path(
    os.environ.get("MCA_V3_SEED806_DIR", "C:/mca-independent-v3-wave4")
)
SEED806_HASHES = {
    "seed806-transition.pt": "cc1156118dffe7af4ec6244337e1a41f18c48dc4236ed8410f4cffb3152ae736",
    "seed806-transition.mca": "12aae4c0bcd5c7a37631114b22ad04bcb81808cbd08e0a29c8b11c3eb1c18940",
}
CHECKER_BUILD_RECEIPT = ".verify/qwen4-mobile/exp13/check-prefix-r4-build.json"


def utcnow() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def read_json(path: Path) -> dict:
    return json.loads(Path(path).read_text(encoding="utf-8"))


def inspect_mca(path: Path, model, ids: np.ndarray, expected_format: str) -> dict:
    """Strict read-only inspection of an exported MCAPFX file."""
    raw = Path(path).read_bytes()
    if len(raw) < HEADER.size + len(ids) * 4:
        raise ValueError("exported file is too short")
    magic, rows, dim, embedding, key_size, vocab, features = HEADER.unpack_from(raw, 0)
    if magic != expected_format.encode("ascii"):
        raise ValueError(f"unexpected export magic {magic!r}, expected {expected_format!r}")
    if (vocab, features) != (mm.GLOBAL_VOCAB, mm.FEATURE_DIM):
        raise ValueError("unexpected global vocabulary or feature dimension")
    if rows != len(ids) or not 32 <= rows <= 65536:
        raise ValueError("exported shortlist size mismatch")
    if dim != model.cell.hidden_size or embedding != model.embed.embedding_dim or key_size != model.key.out_features:
        raise ValueError("exported header shape disagrees with loaded model")
    if expected_format not in ("MCAPFX01", "MCAPFX02", "MCAPFX03"):
        raise ValueError("unrecognized prefix format")
    if (expected_format == "MCAPFX03") != (getattr(model, "feature_source", "stream_mean") == "attn_mix"):
        raise ValueError("checkpoint and file feature sources disagree")
    architecture = mm.PREFIX_ARCH if expected_format == "MCAPFX01" else mm.TRANSITION_ARCH
    layout = list(mm.exported_tensors(architecture))
    state = model.state_dict()
    if set(state) != set(mm.tensor_layout(architecture)) or not set(layout) <= set(state):
        raise ValueError("loaded model state keys disagree with the export layout")
    ids_offset = HEADER.size
    ids_bytes = rows * 4
    stored_ids = np.frombuffer(raw, dtype="<i4", count=rows, offset=ids_offset)
    expected_ids = np.asarray(ids, dtype="<i4")
    if not np.array_equal(stored_ids, expected_ids):
        raise ValueError("stored vocabulary ids differ from checkpoint ids")
    if int(stored_ids.min()) < 0 or int(stored_ids.max()) >= mm.GLOBAL_VOCAB or not np.all(np.diff(stored_ids) > 0):
        raise ValueError("stored vocabulary ids are not strictly increasing in range")
    offset = ids_offset + ids_bytes
    table = []
    for name in layout:
        reference = state[name].detach().to(device="cpu", dtype=torch.float32).contiguous().numpy()
        numel = int(reference.size)
        byte_count = numel * 4
        if offset + byte_count > len(raw):
            raise ValueError(f"truncated tensor {name}")
        payload = raw[offset : offset + byte_count]
        values = np.frombuffer(payload, dtype="<f4", count=numel)
        if not np.isfinite(values).all() or not (np.abs(values) < 1.0e4).all():
            raise ValueError(f"non-finite or out-of-range exported tensor {name}")
        if not np.array_equal(values.reshape(reference.shape), reference):
            raise ValueError(f"exported tensor values differ from loaded checkpoint: {name}")
        table.append(
            {
                "name": name,
                "shape": [int(v) for v in reference.shape],
                "dtype": "float32",
                "offset": int(offset),
                "bytes": int(byte_count),
                "sha256": hashlib.sha256(payload).hexdigest(),
            }
        )
        offset += byte_count
    if offset != len(raw):
        raise ValueError("trailing bytes after exported tensors")
    return {
        "header": {
            "magic": expected_format,
            "rows": int(rows),
            "dim": int(dim),
            "embedding": int(embedding),
            "key_dim": int(key_size),
            "vocab": int(vocab),
            "features": int(features),
            "header_bytes": HEADER.size,
            "ids_offset": ids_offset,
            "ids_bytes": ids_bytes,
            "tensors_offset": ids_offset + ids_bytes,
            "endianness": "little",
        },
        "ids": {
            "count": int(rows),
            "first": int(stored_ids[0]),
            "last": int(stored_ids[-1]),
            "sha256": hashlib.sha256(stored_ids.tobytes()).hexdigest(),
            "strictly_increasing": True,
            "within_global_vocab": True,
        },
        "tensors": table,
        "tensor_bytes": int(offset - ids_offset - ids_bytes),
        "file_bytes": len(raw),
        "file_sha256": hashlib.sha256(raw).hexdigest(),
        "values_equal_loaded_checkpoint": True,
    }


def checker_cross_reference(checker_sha: str) -> dict:
    reference = {}
    for name, expected in SEED806_HASHES.items():
        candidate = SEED806_DIR / name
        if candidate.is_file():
            actual = sha(candidate)
            reference[name] = {
                "path": candidate.as_posix(),
                "sha256": actual,
                "expected_handoff_sha256": expected,
                "matches_handoff": actual == expected,
            }
        else:
            reference[name] = {"path": candidate.as_posix(), "status": "ABSENT"}
    export_card = SEED806_DIR / "seed806-transition.export.json"
    card_info = {"path": export_card.as_posix()}
    if export_card.is_file():
        card = read_json(export_card)
        card_info.update(
            {
                "sha256": sha(export_card),
                "checker": card.get("checker"),
                "matches_actual_checker": card.get("checker") == checker_sha,
                "format": card.get("format"),
                "native": card.get("native"),
            }
        )
    else:
        card_info["status"] = "ABSENT"
    return {
        "historical_artifacts": reference,
        "historical_export_card": card_info,
        "historical_build_receipt": {
            "path": CHECKER_BUILD_RECEIPT,
            "status": "MISSING",
            "note": (
                "The legacy .verify receipt tree is absent from disk.  No "
                "build receipt is reconstructed or forged; the receipt above "
                "records only the actual binary digest, source file digests, "
                "the historical export-card cross-reference and the host "
                "parity results obtained in this run."
            ),
        },
    }


def parse_checker(checker: Path, expected_sha: str, allow_any: bool = False) -> tuple[str, dict]:
    checker = Path(checker).resolve()
    if not checker.is_file():
        raise FileNotFoundError(f"host checker binary not found: {checker}")
    checker_sha = sha(checker)
    if allow_any:
        if not expected_sha:
            raise ValueError("--allow-any-checker requires --checker-sha256")
    if expected_sha and checker_sha != expected_sha:
        raise ValueError(
            f"checker digest mismatch: actual {checker_sha}, expected {expected_sha}"
        )
    if not allow_any and checker.name != "check-prefix-r4.exe":
        raise ValueError(f"unexpected checker name: {checker.name}")
    return checker, checker_info(checker, checker_sha)


def checker_info(checker: Path, checker_sha: str) -> dict:
    return {
        "path": checker.as_posix(),
        "sha256": checker_sha,
        "bytes": checker.stat().st_size,
        "source": {
            "check_prefix.cpp": sha(HERE / "check_prefix.cpp"),
            "prefix_reference.hpp": sha(HERE / "prefix_reference.hpp"),
            "renewal_reference_wide.hpp": sha(HERE / "renewal_reference_wide.hpp"),
        },
        "note": (
            "Existing on-disk binary; source digests are recorded for review "
            "but are not claimed to be the exact build inputs because the "
            "historical build receipt is missing."
        ),
    }


def export(options) -> None:
    started = time.time()
    checkpoint = Path(options.checkpoint).resolve()
    out = Path(options.out).resolve()
    receipt_path = Path(options.receipt).resolve()
    if not checkpoint.is_file():
        raise FileNotFoundError(checkpoint)
    if out.exists():
        raise FileExistsError(out)
    if receipt_path.exists():
        raise FileExistsError(receipt_path)
    out.parent.mkdir(parents=True, exist_ok=True)
    receipt_path.parent.mkdir(parents=True, exist_ok=True)
    card_path = checkpoint.with_suffix(".json")
    if not card_path.is_file():
        raise FileNotFoundError(card_path)
    card = read_json(card_path)
    if (
        card.get("format") != mm.TRAIN_CARD_FORMAT
        or card.get("architecture") not in mm.SUPPORTED_ARCHITECTURES
        or card.get("initialization") != mm.INITIALIZATION_TEXT
        or card.get("parent_checkpoint") is not None
        or card.get("competitor_weights_used") is not False
        or card.get("competitor_trajectories_used") is not False
        or card.get("blind_used") is not False
        or card.get("holdout_used") is not False
    ):
        raise ValueError("candidate training card failed provenance checks")
    checkpoint_sha = sha(checkpoint)
    if card.get("weights_sha256") != checkpoint_sha:
        raise ValueError("checkpoint digest does not match training card")
    architecture = card["architecture"]
    expected_format = mm.EXPORT_FORMATS[architecture]

    # Cross-check the sealed metadata next to the retained checkpoint.
    metadata_checks = {"card_sha256": sha(card_path)}
    for field, filename in (
        ("init_sha256", "init.json"),
        ("data_manifest_sha256", "data-manifest.json"),
        ("deployment_config_sha256", "config.json"),
        ("vocab_file_sha256", "vocab.json"),
    ):
        recorded = card.get(field)
        sibling = checkpoint.parent / filename
        if not isinstance(recorded, str) or not sibling.is_file():
            raise ValueError(f"missing retained metadata: {filename}")
        actual = sha(sibling)
        if actual != recorded:
            raise ValueError(f"retained metadata digest mismatch: {filename}")
        metadata_checks[filename] = actual
    init_doc = read_json(checkpoint.parent / "init.json")
    if (
        init_doc.get("format") != mm.INIT_FORMAT
        or init_doc.get("seed") != card["seed"]
        or init_doc.get("architecture") != architecture
        or init_doc.get("mode") != "random"
        or init_doc.get("parent_checkpoint") is not None
    ):
        raise ValueError("init.json disagrees with training card")

    # The existing export loader must accept the checkpoint unchanged.
    model, ids, loaded_card = ep.load_prefix(checkpoint)
    if loaded_card["weights_sha256"] != checkpoint_sha or loaded_card["architecture"] != architecture:
        raise ValueError("export_prefix loader returned an inconsistent card")
    state = torch.load(checkpoint, map_location="cpu", weights_only=True)
    if state["epoch"] != card["selected_epoch"] or state["seed"] != card["seed"]:
        raise ValueError("checkpoint epoch/seed disagrees with training card")
    if state["config"] != card["config"]:
        raise ValueError("checkpoint config disagrees with training card")
    vocab_doc = read_json(checkpoint.parent / "vocab.json")
    if vocab_doc.get("format") != mm.VOCAB_FORMAT:
        raise ValueError("unsupported vocab document")
    if [int(v) for v in vocab_doc["ids"]] != [int(v) for v in ids.tolist()]:
        raise ValueError("vocab.json ids disagree with checkpoint")
    if vocab_doc.get("ids_sha256") != mm.vocab_digest(ids):
        raise ValueError("vocab.json digest disagrees with checkpoint")
    deploy_doc = read_json(checkpoint.parent / "config.json")
    if deploy_doc.get("format") != mm.DEPLOY_CONFIG_FORMAT or deploy_doc.get("architecture") != architecture:
        raise ValueError("deployment config disagrees with checkpoint")
    if deploy_doc["vocab"]["shortlist_size"] != len(ids) or deploy_doc["vocab"]["ids_sha256"] != mm.vocab_digest(ids):
        raise ValueError("deployment config vocabulary disagrees with checkpoint")
    if deploy_doc.get("export_format") != expected_format:
        raise ValueError("deployment config export format disagrees with architecture")

    checker, checker_doc = parse_checker(
        Path(options.checker), options.checker_sha256, options.allow_any_checker
    )
    powers = (1.0,) * 5
    torch.set_num_threads(1)
    with tempfile.TemporaryDirectory(dir=out.parent, prefix=".v3-export-") as work:
        pending = Path(work) / out.name
        ep.encode(pending, model, ids)
        structure = inspect_mca(pending, model, ids, expected_format)
        if structure["file_sha256"] != sha(pending):
            raise RuntimeError("binary inspection digest mismatch")
        validation = ep.parity(checker, pending, model, ids, powers)
        if (
            validation.get("top_equal") is not True
            or int(validation.get("distributions", 0)) < 100
            or int(validation.get("rejected", 0)) != 4
            or float(validation.get("max_abs", 1.0)) > 1.0e-4
        ):
            raise ValueError(f"host parity validation insufficient: {validation}")
        pending_receipt = Path(work) / "export.json"
        pending_out = Path(work) / out.name
        report = {
            "format": RECEIPT_FORMAT,
            "created_utc": utcnow(),
            "export_format": expected_format,
            "export_format_version": (
                "MCAPFX02 (five-layer TransitionGRU baseline; unchanged)"
                if expected_format == "MCAPFX02"
                else "MCAPFX01 (PrefixGRU baseline; unchanged)"
            ),
            "architecture": architecture,
            "source_checkpoint": checkpoint.as_posix(),
            "source_sha256": checkpoint_sha,
            "source": checkpoint_sha,
            "card": card_path.as_posix(),
            "card_sha256": metadata_checks["card_sha256"],
            "selected_epoch": int(card["selected_epoch"]),
            "seed": int(card["seed"]),
            "metadata_checks": metadata_checks,
            "init": {
                "sha256": metadata_checks["init.json"],
                "initial_parameter_sha256": init_doc["initial_parameters"]["digest_sha256"],
                "parent_checkpoint": None,
            },
            "output": out.as_posix(),
            "output_sha256": structure["file_sha256"],
            "native": structure["file_sha256"],
            "bytes": structure["file_bytes"],
            "header": structure["header"],
            "vocab": {
                "shortlist_size": int(len(ids)),
                "global_vocab": mm.GLOBAL_VOCAB,
                "reserved_oov_local_index": int(len(ids)),
                "ids_sha256": structure["ids"]["sha256"],
                "first_global_id": structure["ids"]["first"],
                "last_global_id": structure["ids"]["last"],
                "mapping": "vocab.json",
                "mapping_file_sha256": metadata_checks["vocab.json"],
                "mapping_rule": (
                    "global token ID -> local shortlist index for the 8192 "
                    "ascending stored ids; any other ID is embedded by reserved "
                    "local row = shortlist_size and emitted under its original "
                    "global ID when copied"
                ),
            },
            "weights_layout": [entry["name"] for entry in structure["tensors"]],
            "tensor_table": structure["tensors"],
            "tensor_bytes": structure["tensor_bytes"],
            "normalization": {
                "folded_weights": True,
                "center_gain_folded_into": ["encode.weight", "encode.bias"],
                "runtime_must_not_renormalize": True,
                "tap_norm": "F.normalize(tap, dim=-1) * sqrt(2048) per tap, then flatten 5x2048",
                "temperature": 0.6,
                "calibration_powers": list(powers),
                "calibration_applied": False,
            },
            "merge_rules": {
                "generation": "softmax(output(post(decoded)) / (0.6 * scale)) over shortlist rows",
                "copy": (
                    "attention over causal prefix slots 1..i plus null slot; "
                    "generation mass multiplied by null mass; each copy-slot "
                    "mass added to the global token id it points at"
                ),
                "oov_and_repeats": (
                    "copy mass for any shortlist id is added to that id's "
                    "shortlist row; copied ids outside the shortlist are "
                    "appended under their original global ID; repeated OOV ids "
                    "aggregate into one support entry; no truncation to a "
                    "pre-computed top-k and no renormalisation beyond q's "
                    "probability sum"
                ),
                "five_positions": (
                    "each origin emits up to five conditional distributions "
                    "(steps 0..4); tentative predecessors are the student's "
                    "own previously proposed tokens"
                ),
            },
            "target_model_fingerprint": None,
            "tokenizer_fingerprint": None,
            "fingerprint_note": (
                "Historical target-asset and tokenizer fingerprint cards are "
                "missing from .verify; no value is invented.  Data identity is "
                "the trace SHA-256 list in data-manifest.json."
            ),
            "checker": checker_doc["path"],
            "checker_sha256": checker_doc["sha256"],
            "checker_bytes": checker_doc["bytes"],
            "checker_source": checker_doc["source"],
            "checker_build_receipt": {
                "path": CHECKER_BUILD_RECEIPT,
                "status": "MISSING",
                "note": (
                    "The legacy .verify receipt tree is absent from disk.  No "
                    "build receipt is reconstructed or forged; the binary "
                    "digest, current source digests, historical export-card "
                    "cross-reference and this run's parity results are the "
                    "only checker evidence."
                ),
            },
            "checker_cross_reference": checker_cross_reference(checker_doc["sha256"]),
            "checker_limitations": (
                "Historical build receipt is missing; only the actual binary "
                "digest, current source digests, seed806 export-card checker "
                "cross-reference and this run's parity results are verified."
            ),
            "validation": validation,
            "validation_scope": (
                "export_prefix.parity over 100 distributions (20 fixture "
                "states x 5 proposal positions; sizes 13 and 7; repeated "
                "shortlist tokens and OOV tokens; both accepted/varying "
                "targets), comparing Python q against the C++ host checker "
                "and checking ordered support ids, top-1 agreement, total "
                "mass and exact rejection of 4 malformed files"
            ),
            "validation_exit": "PASS (checker subprocess exit 0 for both fixtures)",
            "source_code": {
                "export_v3_mobile.py": sha(__file__),
                "export_prefix.py": sha(HERE / "export_prefix.py"),
                "mobile_model.py": sha(TRAINING / "mobile_model.py"),
            },
            "command": " ".join(sys.argv),
            "seconds": round(time.time() - started, 3),
            "limitations": [
                "Historical .verify receipts for the checker build, target "
                "assets and tokenizer are missing; no such receipt is claimed.",
                "Host parity is a CPU reference check on 100 distributions; "
                "real ARM64 device load and execution are validated separately.",
                "The exported format matches the five-layer TransitionGRU "
                "MCAPFX02 layout; any later structural change must bump the "
                "format version and be rejected by old readers.",
            ],
        }
        # Record the actual output path only after the final rename.
        report["output"] = out.as_posix()
        with pending_receipt.open("x", encoding="utf-8") as stream:
            stream.write(json.dumps(report, indent=2, allow_nan=False) + "\n")
        os.replace(pending, out)
        os.replace(pending_receipt, receipt_path)
    if sha(out) != structure["file_sha256"]:
        raise RuntimeError("final exported file digest mismatch")
    print(
        "exported",
        out,
        "format",
        expected_format,
        "bytes",
        structure["file_bytes"],
        "sha256",
        structure["file_sha256"],
        "checker",
        checker_doc["sha256"],
        "distributions",
        validation["distributions"],
        "max_abs",
        validation["max_abs"],
        "rejected",
        validation["rejected"],
        "receipt",
        receipt_path,
        flush=True,
    )


def parser() -> argparse.ArgumentParser:
    root = argparse.ArgumentParser(description=__doc__)
    root.add_argument("--checkpoint", type=Path, required=True)
    root.add_argument("--out", type=Path, required=True)
    root.add_argument("--receipt", type=Path, required=True)
    root.add_argument("--checker", type=Path, default=DEFAULT_CHECKER)
    root.add_argument("--checker-sha256", default=CHECKER_SHA256)
    root.add_argument("--allow-any-checker", action="store_true")
    return root


def main(argv: list[str] | None = None) -> int:
    export(parser().parse_args(argv))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
