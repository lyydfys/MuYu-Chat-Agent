#!/usr/bin/env python3
"""Exhaustive bounded specification for V01 Trial 2: budget monotonicity & idempotency.

Reference specification: docs/proposals/agent-3.0/05-rattle.md (item 5)

Covers:
1. Monotonic non-decreasing budget consumption (`used' >= used` and `0 <= used' <= cap`).
2. Duplicate `invocationId` idempotency (0 extra delta on replay, regardless of outcome/cost).
3. Overflow safety:
   - Strict admission mode (`reject_on_overflow`): subtraction guard `cost > cap - used`
     rejects without charge (0 delta, state unchanged) and never wraps around.
   - Post-start saturating accounting mode (`saturate_on_overflow`): caps `used'` at `cap`,
     preserves monotonicity and boundedness, and records idempotency.
4. Reject-before-charge (`PRE_START_REJECT`): 0 delta, state unchanged, ID not consumed.
5. Fail-after-start-still-charged (`START_FAIL_AFTER_START`): charges exact `cost` once
   and marks `invocationId` as charged so retries do not double-charge.
6. Targeted fixed-width boundary overflow checks (`uint8`, `int64`, `uint64`) and negative
   cost rejection.
7. Mutation tests catching: dropped dedup guard, pre-start leak, skipped fail-after-start
   charge, and naive 8-bit wraparound overflow.

NOTE: This tests a pure Python finite model only. It does NOT prove equivalence with JVM
code or provide an AnTT/Rattle compiler proof (status: BLOCKED).
"""

from __future__ import annotations

import argparse
import hashlib
import itertools
import json
import sys
from dataclasses import dataclass
from enum import Enum
from pathlib import Path


class EventKind(str, Enum):
    PRE_START_REJECT = "PRE_START_REJECT"
    START_SUCCEED = "START_SUCCEED"
    START_FAIL_AFTER_START = "START_FAIL_AFTER_START"


class Outcome(str, Enum):
    DUPLICATE_IDEMPOTENT = "DUPLICATE_IDEMPOTENT"
    REJECTED_PRE_START = "REJECTED_PRE_START"
    REJECTED_NEGATIVE_COST = "REJECTED_NEGATIVE_COST"
    REJECTED_BUDGET_OVERFLOW = "REJECTED_BUDGET_OVERFLOW"
    CHARGED_SUCCEEDED = "CHARGED_SUCCEEDED"
    CHARGED_FAILED_AFTER_START = "CHARGED_FAILED_AFTER_START"
    SATURATED_CHARGED_SUCCEEDED = "SATURATED_CHARGED_SUCCEEDED"
    SATURATED_CHARGED_FAILED_AFTER_START = "SATURATED_CHARGED_FAILED_AFTER_START"


@dataclass(frozen=True)
class BudgetState:
    cap: int
    used: int
    charged_ids: frozenset[int]


@dataclass(frozen=True)
class StepResult:
    next_state: BudgetState
    delta: int
    outcome: Outcome


def apply_strict(
    state: BudgetState,
    invocation_id: int,
    cost: int,
    event: EventKind,
) -> StepResult:
    """Strict admission model: rejects overflow and pre-start failures with 0 delta."""
    if not (0 <= state.used <= state.cap):
        raise ValueError(f"Invalid input state: used={state.used}, cap={state.cap}")

    # Idempotency takes precedence: a previously charged invocationId never charges again.
    if invocation_id in state.charged_ids:
        return StepResult(state, 0, Outcome.DUPLICATE_IDEMPOTENT)

    # Reject before execution starts: 0 delta and ID is not recorded as charged.
    if event == EventKind.PRE_START_REJECT:
        return StepResult(state, 0, Outcome.REJECTED_PRE_START)

    if cost < 0:
        return StepResult(state, 0, Outcome.REJECTED_NEGATIVE_COST)

    # Overflow-safe comparison: avoids computing `state.used + cost` on fixed-width ints.
    remaining = state.cap - state.used
    if cost > remaining:
        return StepResult(state, 0, Outcome.REJECTED_BUDGET_OVERFLOW)

    next_used = state.used + cost
    next_ids = state.charged_ids | {invocation_id}
    outcome = (
        Outcome.CHARGED_SUCCEEDED
        if event == EventKind.START_SUCCEED
        else Outcome.CHARGED_FAILED_AFTER_START
    )
    return StepResult(BudgetState(state.cap, next_used, next_ids), cost, outcome)


def apply_saturating(
    state: BudgetState,
    invocation_id: int,
    cost: int,
    event: EventKind,
) -> StepResult:
    """Saturating post-start accounting variant: caps used at cap without wraparound."""
    if not (0 <= state.used <= state.cap):
        raise ValueError(f"Invalid input state: used={state.used}, cap={state.cap}")

    if invocation_id in state.charged_ids:
        return StepResult(state, 0, Outcome.DUPLICATE_IDEMPOTENT)

    if event == EventKind.PRE_START_REJECT:
        return StepResult(state, 0, Outcome.REJECTED_PRE_START)

    if cost < 0:
        return StepResult(state, 0, Outcome.REJECTED_NEGATIVE_COST)

    remaining = state.cap - state.used
    if cost > remaining:
        delta = remaining
        next_used = state.cap
        outcome = (
            Outcome.SATURATED_CHARGED_SUCCEEDED
            if event == EventKind.START_SUCCEED
            else Outcome.SATURATED_CHARGED_FAILED_AFTER_START
        )
    else:
        delta = cost
        next_used = state.used + cost
        outcome = (
            Outcome.CHARGED_SUCCEEDED
            if event == EventKind.START_SUCCEED
            else Outcome.CHARGED_FAILED_AFTER_START
        )
    return StepResult(
        BudgetState(state.cap, next_used, state.charged_ids | {invocation_id}),
        delta,
        outcome,
    )


def _check_single_step_invariants(
    fn,
    state: BudgetState,
    inv_id: int,
    cost: int,
    event: EventKind,
    *,
    saturating: bool,
) -> StepResult:
    res = fn(state, inv_id, cost, event)
    ns = res.next_state

    # Boundedness & monotonicity.
    if ns.cap != state.cap:
        raise AssertionError(f"cap mutated: {state} -> {ns}")
    if not (0 <= ns.used <= ns.cap):
        raise AssertionError(f"used out of bounds: {ns} (cost={cost}, event={event})")
    if ns.used < state.used:
        raise AssertionError(f"monotonicity violated: {state.used} -> {ns.used}")
    if res.delta != ns.used - state.used:
        raise AssertionError(f"delta mismatch: delta={res.delta}, diff={ns.used - state.used}")
    if not state.charged_ids.issubset(ns.charged_ids):
        raise AssertionError(f"charged_ids shrunk: {state.charged_ids} -> {ns.charged_ids}")

    # Idempotency.
    if inv_id in state.charged_ids:
        if res.delta != 0 or ns != state or res.outcome != Outcome.DUPLICATE_IDEMPOTENT:
            raise AssertionError(f"duplicate id violated: inv={inv_id}, res={res}")
        return res

    # Reject before charge.
    if event == EventKind.PRE_START_REJECT:
        if res.delta != 0 or ns != state or res.outcome != Outcome.REJECTED_PRE_START:
            raise AssertionError(f"pre-start reject violated: res={res}")
        return res

    # Negative cost guard.
    if cost < 0:
        if res.delta != 0 or ns != state or res.outcome != Outcome.REJECTED_NEGATIVE_COST:
            raise AssertionError(f"negative cost violated: cost={cost}, res={res}")
        return res

    # Overflow handling.
    if cost > state.cap - state.used:
        if saturating:
            if ns.used != state.cap or res.delta != state.cap - state.used or inv_id not in ns.charged_ids:
                raise AssertionError(f"saturating overflow violated: state={state}, cost={cost}, res={res}")
        else:
            if res.delta != 0 or ns != state or res.outcome != Outcome.REJECTED_BUDGET_OVERFLOW:
                raise AssertionError(f"strict overflow violated: state={state}, cost={cost}, res={res}")
        return res

    # Normal charge (both succeed and fail-after-start must charge exact cost once).
    expected_outcome = (
        Outcome.CHARGED_SUCCEEDED
        if event == EventKind.START_SUCCEED
        else Outcome.CHARGED_FAILED_AFTER_START
    )
    if res.delta != cost or ns.used != state.used + cost or inv_id not in ns.charged_ids or res.outcome != expected_outcome:
        raise AssertionError(f"charge contract violated: state={state}, cost={cost}, event={event}, res={res}")
    return res


def run_single_step_exhaustive() -> dict:
    strict_cases = 0
    saturating_cases = 0
    strict_outcomes: dict[str, int] = {}
    saturating_outcomes: dict[str, int] = {}

    inv_ids = (0, 1, 2)
    costs = (-1, 0, 1, 2, 3, 5, 7, 8, 9, 255)
    events = tuple(EventKind)

    for cap in range(0, 8):
        for used in range(0, cap + 1):
            for seen_flag in (False, True):
                for inv_id in inv_ids:
                    base_ids = frozenset({inv_id}) if seen_flag else frozenset()
                    state = BudgetState(cap=cap, used=used, charged_ids=base_ids)
                    for cost in costs:
                        for event in events:
                            rs = _check_single_step_invariants(
                                apply_strict, state, inv_id, cost, event, saturating=False
                            )
                            strict_cases += 1
                            strict_outcomes[rs.outcome.value] = (
                                strict_outcomes.get(rs.outcome.value, 0) + 1
                            )

                            rt = _check_single_step_invariants(
                                apply_saturating, state, inv_id, cost, event, saturating=True
                            )
                            saturating_cases += 1
                            saturating_outcomes[rt.outcome.value] = (
                                saturating_outcomes.get(rt.outcome.value, 0) + 1
                            )

    return {
        "caps_domain": [0, 7],
        "costs_domain": list(costs),
        "inv_ids_domain": list(inv_ids),
        "strict_cases_checked": strict_cases,
        "strict_outcome_counts": dict(sorted(strict_outcomes.items())),
        "saturating_cases_checked": saturating_cases,
        "saturating_outcome_counts": dict(sorted(saturating_outcomes.items())),
        "all_invariants_passed": True,
    }


def run_multistep_exhaustive() -> dict:
    """Enumerate all 3-step traces across small bounded domain for strict & saturating."""
    actions = list(
        itertools.product(
            (0, 1),                      # invocation_id
            (0, 1, 2, 5),                # cost (5 forces overflow on cap=4)
            tuple(EventKind),            # event
        )
    )
    # Wait: 2*4*3 = 24 actions -> 24^3 = 13,824 traces per cap; 3 caps = 41,472 traces (very fast!).
    caps = (0, 2, 4)
    trace_count = 0
    step_count = 0
    duplicate_replays_verified = 0
    fail_after_start_charges_verified = 0
    pre_start_zero_delta_verified = 0
    overflow_events_verified = 0

    for mode_name, fn, is_sat in (
        ("strict", apply_strict, False),
        ("saturating", apply_saturating, True),
    ):
        for cap in caps:
            for trace in itertools.product(actions, repeat=3):
                state = BudgetState(cap=cap, used=0, charged_ids=frozenset())
                charged_by_id: dict[int, int] = {}
                for inv_id, cost, event in trace:
                    prev = state
                    res = _check_single_step_invariants(
                        fn, prev, inv_id, cost, event, saturating=is_sat
                    )
                    if res.outcome == Outcome.DUPLICATE_IDEMPOTENT:
                        duplicate_replays_verified += 1
                    elif res.outcome == Outcome.CHARGED_FAILED_AFTER_START or res.outcome == Outcome.SATURATED_CHARGED_FAILED_AFTER_START:
                        fail_after_start_charges_verified += 1
                    elif res.outcome == Outcome.REJECTED_PRE_START:
                        pre_start_zero_delta_verified += 1
                    if cost > prev.cap - prev.used and inv_id not in prev.charged_ids and event != EventKind.PRE_START_REJECT:
                        overflow_events_verified += 1

                    if res.delta > 0 or (inv_id not in prev.charged_ids and inv_id in res.next_state.charged_ids):
                        if inv_id in charged_by_id:
                            raise AssertionError(f"[{mode_name}] double charge for id={inv_id} on {trace}")
                        charged_by_id[inv_id] = res.delta

                    if sum(charged_by_id.values()) != res.next_state.used:
                        raise AssertionError(f"[{mode_name}] sum ledger mismatch on {trace}")
                    state = res.next_state
                    step_count += 1
                trace_count += 1

    return {
        "modes": ["strict", "saturating"],
        "caps": list(caps),
        "trace_length": 3,
        "actions_per_step": len(actions),
        "traces_checked": trace_count,
        "steps_checked": step_count,
        "duplicate_replays_verified": duplicate_replays_verified,
        "fail_after_start_charges_verified": fail_after_start_charges_verified,
        "pre_start_zero_delta_verified": pre_start_zero_delta_verified,
        "overflow_events_verified": overflow_events_verified,
        "all_invariants_passed": True,
    }


def run_width_boundary_checks() -> dict:
    u8_max = (1 << 8) - 1
    i64_max = (1 << 63) - 1
    u64_max = (1 << 64) - 1

    vectors = [
        ("u8_cap_used_plus_1", BudgetState(u8_max, u8_max, frozenset()), 1, 1, EventKind.START_SUCCEED, 0, Outcome.REJECTED_BUDGET_OVERFLOW),
        ("u8_used_1_plus_max", BudgetState(u8_max, 1, frozenset()), 1, u8_max, EventKind.START_FAIL_AFTER_START, 0, Outcome.REJECTED_BUDGET_OVERFLOW),
        ("u8_exact_fill", BudgetState(u8_max, 200, frozenset()), 1, 55, EventKind.START_SUCCEED, 55, Outcome.CHARGED_SUCCEEDED),
        ("i64_used_max_plus_1", BudgetState(i64_max, i64_max, frozenset()), 2, 1, EventKind.START_SUCCEED, 0, Outcome.REJECTED_BUDGET_OVERFLOW),
        ("u64_used_max_plus_1", BudgetState(u64_max, u64_max, frozenset()), 3, 1, EventKind.START_SUCCEED, 0, Outcome.REJECTED_BUDGET_OVERFLOW),
        ("u64_used_1_plus_max", BudgetState(u64_max, 1, frozenset()), 4, u64_max, EventKind.START_FAIL_AFTER_START, 0, Outcome.REJECTED_BUDGET_OVERFLOW),
        ("u64_used_0_exact_max", BudgetState(u64_max, 0, frozenset()), 5, u64_max, EventKind.START_SUCCEED, u64_max, Outcome.CHARGED_SUCCEEDED),
        ("u64_duplicate_at_max", BudgetState(u64_max, u64_max, frozenset({5})), 5, u64_max, EventKind.START_SUCCEED, 0, Outcome.DUPLICATE_IDEMPOTENT),
        ("u64_pre_start_reject_at_max", BudgetState(u64_max, 0, frozenset()), 6, u64_max, EventKind.PRE_START_REJECT, 0, Outcome.REJECTED_PRE_START),
        ("negative_cost_rejected", BudgetState(10, 2, frozenset()), 7, -1, EventKind.START_SUCCEED, 0, Outcome.REJECTED_NEGATIVE_COST),
    ]

    results = []
    for name, st, inv_id, cost, event, exp_delta, exp_outcome in vectors:
        res = _check_single_step_invariants(apply_strict, st, inv_id, cost, event, saturating=False)
        if res.delta != exp_delta or res.outcome != exp_outcome:
            raise AssertionError(f"Boundary vector {name} mismatch: got {res}")
        results.append({"name": name, "delta": res.delta, "outcome": res.outcome.value, "passed": True})

    # Verify saturating mode at u64_max overflow too.
    sat_res = _check_single_step_invariants(
        apply_saturating,
        BudgetState(u64_max, u64_max - 5, frozenset()),
        9,
        u64_max,
        EventKind.START_FAIL_AFTER_START,
        saturating=True,
    )
    if sat_res.delta != 5 or sat_res.next_state.used != u64_max:
        raise AssertionError(f"Saturating u64_max failed: {sat_res}")
    results.append(
        {
            "name": "u64_saturating_fail_after_start",
            "delta": sat_res.delta,
            "outcome": sat_res.outcome.value,
            "passed": True,
        }
    )

    return {"vectors_passed": len(results), "vectors": results}


def run_mutation_tests() -> list[dict]:
    def mut_no_dedup(state: BudgetState, inv_id: int, cost: int, event: EventKind) -> StepResult:
        if event == EventKind.PRE_START_REJECT:
            return StepResult(state, 0, Outcome.REJECTED_PRE_START)
        if cost < 0 or cost > state.cap - state.used:
            return StepResult(state, 0, Outcome.REJECTED_BUDGET_OVERFLOW)
        return StepResult(
            BudgetState(state.cap, state.used + cost, state.charged_ids | {inv_id}),
            cost,
            Outcome.CHARGED_SUCCEEDED if event == EventKind.START_SUCCEED else Outcome.CHARGED_FAILED_AFTER_START,
        )

    def mut_charge_on_pre_start_reject(state: BudgetState, inv_id: int, cost: int, event: EventKind) -> StepResult:
        if inv_id in state.charged_ids:
            return StepResult(state, 0, Outcome.DUPLICATE_IDEMPOTENT)
        if cost < 0 or cost > state.cap - state.used:
            return StepResult(state, 0, Outcome.REJECTED_BUDGET_OVERFLOW)
        return StepResult(
            BudgetState(state.cap, state.used + cost, state.charged_ids | {inv_id}),
            cost,
            Outcome.CHARGED_SUCCEEDED,
        )

    def mut_skip_fail_after_start_charge(state: BudgetState, inv_id: int, cost: int, event: EventKind) -> StepResult:
        if inv_id in state.charged_ids:
            return StepResult(state, 0, Outcome.DUPLICATE_IDEMPOTENT)
        if event in (EventKind.PRE_START_REJECT, EventKind.START_FAIL_AFTER_START):
            return StepResult(state, 0, Outcome.REJECTED_PRE_START)
        if cost < 0 or cost > state.cap - state.used:
            return StepResult(state, 0, Outcome.REJECTED_BUDGET_OVERFLOW)
        return StepResult(
            BudgetState(state.cap, state.used + cost, state.charged_ids | {inv_id}),
            cost,
            Outcome.CHARGED_SUCCEEDED,
        )

    def mut_u8_wraparound_overflow(state: BudgetState, inv_id: int, cost: int, event: EventKind) -> StepResult:
        if inv_id in state.charged_ids:
            return StepResult(state, 0, Outcome.DUPLICATE_IDEMPOTENT)
        if event == EventKind.PRE_START_REJECT:
            return StepResult(state, 0, Outcome.REJECTED_PRE_START)
        if cost < 0:
            return StepResult(state, 0, Outcome.REJECTED_NEGATIVE_COST)
        wrapped = (state.used + cost) & 0xFF
        return StepResult(
            BudgetState(state.cap, wrapped, state.charged_ids | {inv_id}),
            wrapped - state.used,
            Outcome.CHARGED_SUCCEEDED,
        )

    probe_cases = [
        ("drop_duplicate_id_guard", mut_no_dedup, BudgetState(10, 3, frozenset({1})), 1, 2, EventKind.START_SUCCEED),
        ("charge_on_pre_start_reject", mut_charge_on_pre_start_reject, BudgetState(10, 3, frozenset()), 1, 2, EventKind.PRE_START_REJECT),
        ("skip_fail_after_start_charge", mut_skip_fail_after_start_charge, BudgetState(10, 3, frozenset()), 1, 2, EventKind.START_FAIL_AFTER_START),
        ("u8_wraparound_overflow", mut_u8_wraparound_overflow, BudgetState(255, 250, frozenset()), 1, 10, EventKind.START_SUCCEED),
    ]

    out = []
    for name, fn, state, inv_id, cost, event in probe_cases:
        caught_error = None
        try:
            _check_single_step_invariants(fn, state, inv_id, cost, event, saturating=False)
        except AssertionError as exc:
            caught_error = str(exc)
        if caught_error is None:
            raise AssertionError(f"Budget mutant {name} was NOT caught!")
        out.append({"name": name, "caught": True, "reason": caught_error})
    return out


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> int:
    parser = argparse.ArgumentParser(description="V01 Trial 2 budget monotonicity verifier")
    parser.add_argument(
        "--out-dir",
        type=Path,
        default=Path(__file__).resolve().parents[2] / ".verify/agent-v3/20261227-40349164-r1/rattle",
        help="Output directory for budget_mono_report.json",
    )
    args = parser.parse_args()
    out_dir: Path = args.out_dir
    out_dir.mkdir(parents=True, exist_ok=True)
    report_path = out_dir / "budget_mono_report.json"

    single_step = run_single_step_exhaustive()
    multistep = run_multistep_exhaustive()
    boundaries = run_width_boundary_checks()
    mutants = run_mutation_tests()

    report = {
        "spec": "budget_mono_v01_trial2",
        "proposal_ref": "docs/proposals/agent-3.0/05-rattle.md",
        "compiler_proof_status": "BLOCKED",
        "compiler_proof_note": (
            "Exhaustive bounded Python model check only; NOT an AnTT/Rattle compiler proof "
            "and NOT an equivalence proof against JVM/Kotlin runtime code."
        ),
        "script_path": str(Path(__file__).resolve()),
        "script_sha256": sha256_file(Path(__file__).resolve()),
        "single_step_exhaustive": single_step,
        "multistep_exhaustive": multistep,
        "width_boundary_checks": boundaries,
        "mutants": mutants,
    }

    report_path.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")

    print(json.dumps({
        "status": "PASS",
        "strict_single_step_cases": single_step["strict_cases_checked"],
        "saturating_single_step_cases": single_step["saturating_cases_checked"],
        "multistep_traces_checked": multistep["traces_checked"],
        "multistep_steps_checked": multistep["steps_checked"],
        "width_boundary_vectors_passed": boundaries["vectors_passed"],
        "mutants_caught": [m["name"] for m in mutants],
        "report_path": str(report_path),
    }, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
