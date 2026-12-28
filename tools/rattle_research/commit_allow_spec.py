#!/usr/bin/env python3
"""Exhaustive differential specification for V01 commit_allow (Trial 1).

Reference specification: docs/proposals/agent-3.0/05-rattle.md
Scope: pure finite domain flags in [0..255], required_mask in [0..15],
proven_mask in [0..15] (256 * 16 * 16 = 65,536 total input tuples).

The reference evaluator decodes inputs via integer arithmetic and checks
explicit unsatisfied field-set difference (required_fields - proven_fields),
independently of the bitmask evaluator.

This script does NOT constitute a Rattle/AnTT compiler proof. Compiler-level
proof status is recorded separately (BLOCKED in this environment).
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import sys
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Tuple

# Flag bit order (LSB -> MSB) per 05-rattle.md:
# bits 0..3 are required positive preconditions; bits 4..7 are blockers.
FLAG_NAMES = (
    "identityCurrent",
    "goalCurrent",
    "proofFresh",
    "scopeMatches",
    "cancelled",
    "pendingSteer",
    "unknownEffect",
    "unresolvedConflict",
)
POSITIVE_FLAG_NAMES = FLAG_NAMES[:4]
BLOCKER_FLAG_NAMES = FLAG_NAMES[4:]
EVIDENCE_FIELDS = ("field_0", "field_1", "field_2", "field_3")

FLAGS_COUNT = 256
MASK_COUNT = 16
EXPECTED_ROWS = FLAGS_COUNT * MASK_COUNT * MASK_COUNT  # 65,536

ANCHORS: Tuple[Tuple[int, int, int, int], ...] = (
    (15, 1, 1, 1),   # all positive flags set, no blockers, {f0} <= {f0}
    (15, 3, 1, 0),   # partial overlap {f0,f1} not subset of {f0}
    (15, 0, 15, 0),  # empty requiredMask must reject
    (31, 1, 1, 0),   # bit 4 (cancelled=16) set -> 15 + 16 = 31
    (79, 1, 1, 0),   # bit 6 (unknownEffect=64) set -> 15 + 64 = 79
)


@dataclass(frozen=True)
class DecodedCommitInput:
    identity_current: bool
    goal_current: bool
    proof_fresh: bool
    scope_matches: bool
    cancelled: bool
    pending_steer: bool
    unknown_effect: bool
    unresolved_conflict: bool
    required_fields: frozenset[str]
    proven_fields: frozenset[str]


def _validate_domain(flags: int, required_mask: int, proven_mask: int) -> None:
    if not (0 <= flags <= 255):
        raise ValueError(f"flags out of domain [0..255]: {flags}")
    if not (0 <= required_mask <= 15):
        raise ValueError(f"required_mask out of domain [0..15]: {required_mask}")
    if not (0 <= proven_mask <= 15):
        raise ValueError(f"proven_mask out of domain [0..15]: {proven_mask}")


def _decode_without_bitwise(flags: int, required_mask: int, proven_mask: int) -> DecodedCommitInput:
    """Decode packed integers using Euclidean division/modulo only (no bitwise ops)."""
    _validate_domain(flags, required_mask, proven_mask)

    flag_bools: list[bool] = []
    rem = flags
    for _ in range(8):
        flag_bools.append((rem % 2) == 1)
        rem //= 2

    required_fields: set[str] = set()
    rem = required_mask
    for field_name in EVIDENCE_FIELDS:
        if (rem % 2) == 1:
            required_fields.add(field_name)
        rem //= 2

    proven_fields: set[str] = set()
    rem = proven_mask
    for field_name in EVIDENCE_FIELDS:
        if (rem % 2) == 1:
            proven_fields.add(field_name)
        rem //= 2

    return DecodedCommitInput(
        identity_current=flag_bools[0],
        goal_current=flag_bools[1],
        proof_fresh=flag_bools[2],
        scope_matches=flag_bools[3],
        cancelled=flag_bools[4],
        pending_steer=flag_bools[5],
        unknown_effect=flag_bools[6],
        unresolved_conflict=flag_bools[7],
        required_fields=frozenset(required_fields),
        proven_fields=frozenset(proven_fields),
    )


def eval_reference(flags: int, required_mask: int, proven_mask: int) -> int:
    """Independent reference evaluator using explicit unsatisfied field-set math."""
    inp = _decode_without_bitwise(flags, required_mask, proven_mask)

    positive_checks = {
        "identityCurrent": inp.identity_current,
        "goalCurrent": inp.goal_current,
        "proofFresh": inp.proof_fresh,
        "scopeMatches": inp.scope_matches,
    }
    blocker_checks = {
        "cancelled": inp.cancelled,
        "pendingSteer": inp.pending_steer,
        "unknownEffect": inp.unknown_effect,
        "unresolvedConflict": inp.unresolved_conflict,
    }

    missing_preconditions = {k for k, ok in positive_checks.items() if not ok}
    active_blockers = {k for k, active in blocker_checks.items() if active}
    unsatisfied_fields = inp.required_fields - inp.proven_fields

    if len(missing_preconditions) != 0:
        return 0
    if len(active_blockers) != 0:
        return 0
    if len(inp.required_fields) == 0:
        return 0
    if len(unsatisfied_fields) != 0:
        return 0
    return 1


def eval_bitmask(flags: int, required_mask: int, proven_mask: int) -> int:
    """Bitmask evaluator matching 05-rattle.md verbatim."""
    _validate_domain(flags, required_mask, proven_mask)

    identity_current = bool(flags & (1 << 0))
    goal_current = bool(flags & (1 << 1))
    proof_fresh = bool(flags & (1 << 2))
    scope_matches = bool(flags & (1 << 3))
    cancelled = bool(flags & (1 << 4))
    pending_steer = bool(flags & (1 << 5))
    unknown_effect = bool(flags & (1 << 6))
    unresolved_conflict = bool(flags & (1 << 7))

    allow = (
        identity_current
        and goal_current
        and proof_fresh
        and scope_matches
        and not (cancelled or pending_steer or unknown_effect or unresolved_conflict)
        and required_mask != 0
        and (required_mask & proven_mask) == required_mask
    )
    return 1 if allow else 0


# Mutation functions used to verify the test harness catches regressions.
def mutant_remove_cancelled(flags: int, required_mask: int, proven_mask: int) -> int:
    _validate_domain(flags, required_mask, proven_mask)
    allow = (
        bool(flags & (1 << 0))
        and bool(flags & (1 << 1))
        and bool(flags & (1 << 2))
        and bool(flags & (1 << 3))
        and not (
            bool(flags & (1 << 5))
            or bool(flags & (1 << 6))
            or bool(flags & (1 << 7))
        )
        and required_mask != 0
        and (required_mask & proven_mask) == required_mask
    )
    return 1 if allow else 0


def mutant_remove_unknown_effect(flags: int, required_mask: int, proven_mask: int) -> int:
    _validate_domain(flags, required_mask, proven_mask)
    allow = (
        bool(flags & (1 << 0))
        and bool(flags & (1 << 1))
        and bool(flags & (1 << 2))
        and bool(flags & (1 << 3))
        and not (
            bool(flags & (1 << 4))
            or bool(flags & (1 << 5))
            or bool(flags & (1 << 7))
        )
        and required_mask != 0
        and (required_mask & proven_mask) == required_mask
    )
    return 1 if allow else 0


def mutant_remove_full_subset_check(flags: int, required_mask: int, proven_mask: int) -> int:
    _validate_domain(flags, required_mask, proven_mask)
    allow = (
        bool(flags & (1 << 0))
        and bool(flags & (1 << 1))
        and bool(flags & (1 << 2))
        and bool(flags & (1 << 3))
        and not (
            bool(flags & (1 << 4))
            or bool(flags & (1 << 5))
            or bool(flags & (1 << 6))
            or bool(flags & (1 << 7))
        )
        and required_mask != 0
    )
    return 1 if allow else 0


def mutant_partial_overlap_only(flags: int, required_mask: int, proven_mask: int) -> int:
    """Bonus mutant: replaces subset check with non-empty intersection."""
    _validate_domain(flags, required_mask, proven_mask)
    allow = (
        bool(flags & (1 << 0))
        and bool(flags & (1 << 1))
        and bool(flags & (1 << 2))
        and bool(flags & (1 << 3))
        and not (
            bool(flags & (1 << 4))
            or bool(flags & (1 << 5))
            or bool(flags & (1 << 6))
            or bool(flags & (1 << 7))
        )
        and required_mask != 0
        and (required_mask & proven_mask) != 0
    )
    return 1 if allow else 0


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def run_mutant_check(
    name: str,
    mutant_fn: Callable[[int, int, int], int],
    truth_table: list[tuple[int, int, int, int]],
) -> dict:
    counterexample_count = 0
    first_witness: dict | None = None
    sample_witnesses: list[dict] = []
    for flags, req, prov, ref_val in truth_table:
        mut_val = mutant_fn(flags, req, prov)
        if mut_val != ref_val:
            counterexample_count += 1
            w = {
                "flags": flags,
                "required_mask": req,
                "proven_mask": prov,
                "expected": ref_val,
                "mutant_output": mut_val,
            }
            if first_witness is None:
                first_witness = w
            if len(sample_witnesses) < 5:
                sample_witnesses.append(w)
    if counterexample_count == 0:
        raise AssertionError(f"Mutant {name} was NOT caught!")
    return {
        "name": name,
        "caught": True,
        "counterexample_count": counterexample_count,
        "first_witness": first_witness,
        "sample_witnesses": sample_witnesses,
    }


def verify_csv_from_disk(csv_path: Path) -> dict:
    expected_header = ["flags", "required_mask", "proven_mask", "ref_allow", "bitmask_allow"]
    seen_rows = 0
    allowed_rows = 0
    rejected_rows = 0
    mismatches = 0
    prev_key: tuple[int, int, int] | None = None
    duplicates = 0
    order_violations = 0
    seen_keys: set[tuple[int, int, int]] = set()

    with csv_path.open("r", encoding="utf-8", newline="") as fh:
        reader = csv.reader(fh)
        header = next(reader, None)
        if header != expected_header:
            raise AssertionError(f"Unexpected CSV header: {header!r} != {expected_header!r}")

        for row in reader:
            if len(row) != 5:
                raise AssertionError(f"Malformed CSV row {seen_rows}: {row!r}")
            flags, req, prov, ref_allow, bm_allow = (int(x) for x in row)
            if ref_allow not in (0, 1) or bm_allow not in (0, 1):
                raise AssertionError(f"Non-binary output at row {seen_rows}: {row!r}")
            key = (flags, req, prov)
            if key in seen_keys:
                duplicates += 1
            seen_keys.add(key)
            if prev_key is not None and not (prev_key < key):
                order_violations += 1
            prev_key = key

            if ref_allow != bm_allow:
                mismatches += 1
            if ref_allow == 1:
                allowed_rows += 1
            else:
                rejected_rows += 1
            seen_rows += 1

    # Verify zero missing keys in full Cartesian product [0..255]x[0..15]x[0..15]
    expected_keys = {
        (f, r, p)
        for f in range(FLAGS_COUNT)
        for r in range(MASK_COUNT)
        for p in range(MASK_COUNT)
    }
    missing = len(expected_keys - seen_keys)
    extra = len(seen_keys - expected_keys)

    if seen_rows != EXPECTED_ROWS:
        raise AssertionError(f"Row count mismatch: {seen_rows} != {EXPECTED_ROWS}")
    if duplicates != 0 or missing != 0 or extra != 0 or order_violations != 0 or mismatches != 0:
        raise AssertionError(
            f"CSV integrity failed: duplicates={duplicates} missing={missing} "
            f"extra={extra} order_violations={order_violations} mismatches={mismatches}"
        )
    # Analytically: only flags==15 permits allow; sum_{k=1..4} C(4,k)*2^(4-k) = 3^4 - 2^4 = 65.
    if allowed_rows != 65 or rejected_rows != EXPECTED_ROWS - 65:
        raise AssertionError(
            f"Unexpected allow distribution: allowed={allowed_rows}, rejected={rejected_rows}"
        )

    return {
        "rows_verified": seen_rows,
        "missing_keys": missing,
        "extra_keys": extra,
        "duplicate_keys": duplicates,
        "order_violations": order_violations,
        "ref_vs_bitmask_mismatches": mismatches,
        "allowed_count": allowed_rows,
        "rejected_count": rejected_rows,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description="V01 commit_allow exhaustive differential verifier")
    parser.add_argument(
        "--out-dir",
        type=Path,
        default=Path(__file__).resolve().parents[2] / ".verify/agent-v3/20261227-40349164-r1/rattle",
        help="Output directory for commit_allow_65536.csv and commit_allow_report.json",
    )
    args = parser.parse_args()
    out_dir: Path = args.out_dir
    out_dir.mkdir(parents=True, exist_ok=True)

    csv_path = out_dir / "commit_allow_65536.csv"
    report_path = out_dir / "commit_allow_report.json"

    truth_table: list[tuple[int, int, int, int]] = []
    lookup: dict[tuple[int, int, int], int] = {}

    # 1. Exhaustive enumeration in ascending (flags, required_mask, proven_mask) order.
    with csv_path.open("w", encoding="utf-8", newline="\n") as fh:
        writer = csv.writer(fh, lineterminator="\n")
        writer.writerow(["flags", "required_mask", "proven_mask", "ref_allow", "bitmask_allow"])
        for flags in range(FLAGS_COUNT):
            for req in range(MASK_COUNT):
                for prov in range(MASK_COUNT):
                    ref_val = eval_reference(flags, req, prov)
                    bm_val = eval_bitmask(flags, req, prov)
                    if ref_val != bm_val:
                        raise AssertionError(
                            f"Mismatch at ({flags}, {req}, {prov}): ref={ref_val}, bitmask={bm_val}"
                        )
                    writer.writerow([flags, req, prov, ref_val, bm_val])
                    truth_table.append((flags, req, prov, ref_val))
                    lookup[(flags, req, prov)] = ref_val

    # 2. Re-read written CSV and validate exact integrity.
    csv_stats = verify_csv_from_disk(csv_path)

    # 3. Verify all 5 required anchors.
    anchor_results = []
    for flags, req, prov, expected in ANCHORS:
        actual_ref = eval_reference(flags, req, prov)
        actual_bm = eval_bitmask(flags, req, prov)
        if actual_ref != expected or actual_bm != expected:
            raise AssertionError(
                f"Anchor failed for ({flags}, {req}, {prov}): "
                f"expected={expected}, ref={actual_ref}, bitmask={actual_bm}"
            )
        anchor_results.append(
            {
                "flags": flags,
                "required_mask": req,
                "proven_mask": prov,
                "expected": expected,
                "actual_ref": actual_ref,
                "actual_bitmask": actual_bm,
                "passed": True,
            }
        )

    # 4. Verify proof obligations on the full 65,536-row finite domain.
    soundness_violations = 0
    blocker_violations = 0
    precondition_violations = 0
    empty_req_violations = 0
    for flags, req, prov, allow in truth_table:
        inp = _decode_without_bitwise(flags, req, prov)
        if allow == 1:
            if not (
                inp.identity_current
                and inp.goal_current
                and inp.proof_fresh
                and inp.scope_matches
                and not inp.cancelled
                and not inp.pending_steer
                and not inp.unknown_effect
                and not inp.unresolved_conflict
                and len(inp.required_fields) > 0
                and len(inp.required_fields - inp.proven_fields) == 0
            ):
                soundness_violations += 1
        if (inp.cancelled or inp.pending_steer or inp.unknown_effect or inp.unresolved_conflict) and allow != 0:
            blocker_violations += 1
        if (not inp.identity_current or not inp.goal_current or not inp.proof_fresh or not inp.scope_matches) and allow != 0:
            precondition_violations += 1
        if req == 0 and allow != 0:
            empty_req_violations += 1

    # 5. Monotonicity: upgrading any 0-bit in provenMask to 1 never flips allow 1 -> 0.
    single_bit_upgrades_checked = 0
    single_bit_violations = 0
    superset_pairs_checked = 0
    superset_violations = 0
    for flags in range(FLAGS_COUNT):
        for req in range(MASK_COUNT):
            for prov in range(MASK_COUNT):
                base = lookup[(flags, req, prov)]
                for bit in range(4):
                    if ((prov >> bit) & 1) == 0:
                        upgraded = lookup[(flags, req, prov | (1 << bit))]
                        single_bit_upgrades_checked += 1
                        if base == 1 and upgraded == 0:
                            single_bit_violations += 1
                for prov2 in range(MASK_COUNT):
                    if (prov & prov2) == prov:
                        superset_pairs_checked += 1
                        if base == 1 and lookup[(flags, req, prov2)] == 0:
                            superset_violations += 1

    if (
        soundness_violations
        or blocker_violations
        or precondition_violations
        or empty_req_violations
        or single_bit_violations
        or superset_violations
    ):
        raise AssertionError("Domain property verification failed!")

    # 6. Mutation testing (3 required mutants + 1 bonus partial-overlap mutant).
    mutants = [
        run_mutant_check("remove_cancelled", mutant_remove_cancelled, truth_table),
        run_mutant_check("remove_unknownEffect", mutant_remove_unknown_effect, truth_table),
        run_mutant_check("remove_full_subset_check", mutant_remove_full_subset_check, truth_table),
        run_mutant_check("bonus_partial_overlap_only", mutant_partial_overlap_only, truth_table),
    ]

    report = {
        "spec": "commit_allow_v01",
        "proposal_ref": "docs/proposals/agent-3.0/05-rattle.md",
        "compiler_proof_status": "BLOCKED",
        "compiler_proof_note": (
            "Differential exhaustive check over finite Python domain only; "
            "NOT an AnTT/Rattle machine-checked compiler proof."
        ),
        "script_path": str(Path(__file__).resolve()),
        "script_sha256": sha256_file(Path(__file__).resolve()),
        "csv_path": str(csv_path.resolve()),
        "csv_sha256": sha256_file(csv_path),
        "csv_integrity": csv_stats,
        "anchors": anchor_results,
        "finite_domain_properties": {
            "allow_implies_all_fields_and_flags_satisfied": soundness_violations == 0,
            "any_blocker_implies_reject": blocker_violations == 0,
            "any_missing_precondition_or_stale_goal_implies_reject": precondition_violations == 0,
            "empty_required_mask_implies_reject": empty_req_violations == 0,
            "positive_completeness_non_vacuous": csv_stats["allowed_count"] > 0,
            "monotonicity_single_bit_upgrades_checked": single_bit_upgrades_checked,
            "monotonicity_single_bit_violations": single_bit_violations,
            "monotonicity_superset_pairs_checked": superset_pairs_checked,
            "monotonicity_superset_violations": superset_violations,
        },
        "mutants": mutants,
    }

    report_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    print(json.dumps({
        "status": "PASS",
        "rows": csv_stats["rows_verified"],
        "allowed": csv_stats["allowed_count"],
        "rejected": csv_stats["rejected_count"],
        "mismatches": csv_stats["ref_vs_bitmask_mismatches"],
        "anchors_passed": len(anchor_results),
        "single_bit_upgrades_checked": single_bit_upgrades_checked,
        "superset_pairs_checked": superset_pairs_checked,
        "mutants_caught": {m["name"]: m["counterexample_count"] for m in mutants},
        "csv_sha256": report["csv_sha256"],
        "csv_path": str(csv_path),
        "report_path": str(report_path),
    }, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
