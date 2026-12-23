"""Strict post-hoc validation for MCAV3P03 layer-39 traces.

P03 (P03) layout (little endian): 24-byte ``<8s4i>`` header
``(MCAV3P03, 1, 2048, 20, 248320)``, then rows of ``<4i>``
``(task, step, chosen, count)`` followed by ``count`` ordered ``<if>``
support entries and 2048 FP16 feature values.  The header has no task
count; task counts come from manifests and completion logs.  P02 (P02)
is the existing five-layer target-only format read by :mod:`data`.
"""

from __future__ import annotations

import hashlib
import json
import re
import struct
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Iterable, Sequence

import numpy as np

try:
    from data import read as read_p02_raw
    from trace_validation import END_TOKENS
except ImportError:  # package-style import
    from .data import read as read_p02_raw
    from .trace_validation import END_TOKENS

HEADER = struct.Struct("<8s4i")
ROW = struct.Struct("<4i")
P03_HEADER = (b"MCAV3P03", 1, 2048, 20, 248320)
P02_HEADER = (b"MCAV3P02", 5, 2048, 20, 248320)
HIDDEN = 2048
MAX_SUPPORT = 20
VOCABULARY = 248_320
P03_LIMIT = 100
P02_LIMIT = 128
PROB_SUM_TOL = 2.0e-5
ABS_PROB_TOL = 1.0e-6
REL_PROB_TOL = 0.0
FEATURE_NORM_MIN = 1.0e-6
COMPLETION_RE = re.compile(r"task=(\d+) rows=(\d+) eog=([01]) total=(\d+)")
SPLITS = ("train", "dev")


class TraceValidationError(ValueError):
    """A trace, log, or manifest violates the strict format contract."""


class AlignmentMismatch(ValueError):
    """First P02/P03 disagreement, carrying machine-readable coordinates."""

    def __init__(
        self,
        *,
        split: str,
        task: int | None,
        step: int | None,
        field: str,
        expected: Any,
        actual: Any,
        index: int | None = None,
        abs_error: float | None = None,
        detail: str | None = None,
    ) -> None:
        self.split = split
        self.task = None if task is None else int(task)
        self.step = None if step is None else int(step)
        self.field = field
        self.expected = expected
        self.actual = actual
        self.index = None if index is None else int(index)
        self.abs_error = None if abs_error is None else float(abs_error)
        self.detail = detail
        super().__init__(
            "P02/P03 alignment mismatch: "
            + json.dumps(self.to_dict(), ensure_ascii=False, sort_keys=True)
        )

    def to_dict(self) -> dict[str, Any]:
        out: dict[str, Any] = {
            "split": self.split,
            "task": self.task,
            "step": self.step,
            "field": self.field,
            "expected": to_builtin(self.expected),
            "actual": to_builtin(self.actual),
        }
        if self.index is not None:
            out["support_index"] = self.index
        if self.abs_error is not None:
            out["abs_error"] = self.abs_error
        if self.detail is not None:
            out["detail"] = self.detail
        return out


@dataclass
class L39Task:
    """One task's validated P03 rows.  Supports are padded in memory only."""

    split: str
    task: int
    chosen: np.ndarray
    ids: np.ndarray
    probs: np.ndarray
    counts: np.ndarray
    steps: np.ndarray
    row_indices: np.ndarray
    features: np.ndarray
    features_f16: np.ndarray

    def __len__(self) -> int:
        return int(self.chosen.shape[0])


def to_builtin(value: Any) -> Any:
    if isinstance(value, dict):
        return {str(k): to_builtin(v) for k, v in value.items()}
    if isinstance(value, (list, tuple)):
        return [to_builtin(v) for v in value]
    if isinstance(value, Path):
        return str(value)
    if isinstance(value, np.ndarray):
        return to_builtin(value.tolist())
    if isinstance(value, (np.integer,)):
        return int(value)
    if isinstance(value, (np.floating,)):
        return float(value)
    if isinstance(value, (np.bool_,)):
        return bool(value)
    return value


def sha256_file(path: Path | str) -> str:
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def validate_split(split: str, *, allowed: Sequence[str] = SPLITS) -> str:
    if split not in allowed:
        raise TraceValidationError(
            f"invalid split {split!r}; allowed: {', '.join(allowed)}"
        )
    return split


def read_p03(
    path: Path | str,
    *,
    split: str = "",
    expected_tasks: int | None = None,
    expected_lengths: Sequence[int] | None = None,
    limit: int | None = None,
) -> list[L39Task]:
    """Parse one P03 shard, rejecting every malformed or stale row.

    ``expected_lengths`` (normally the rows recorded in the completion log)
    pins each task's length and turns a task switch into an explicit
    completeness check.  ``expected_tasks`` pins the task count when only the
    count is known.  ``limit`` rejects rows beyond the per-task capture cap.
    """
    if split not in ("", *SPLITS):
        raise TraceValidationError(f"invalid split {split!r} for P03 trace")
    path = Path(path)
    lengths = None
    if expected_lengths is not None:
        lengths = [int(v) for v in expected_lengths]
        if any(v < 1 for v in lengths):
            raise TraceValidationError("expected_lengths must be positive")
        if expected_tasks is None:
            expected_tasks = len(lengths)
        elif int(expected_tasks) != len(lengths):
            raise TraceValidationError("expected_tasks disagrees with expected_lengths")
    total_expected = None if lengths is None else sum(lengths)
    raw_tasks: list[dict[str, Any]] = []
    current: dict[str, Any] | None = None
    row_index = 0
    with path.open("rb") as stream:
        raw = stream.read(HEADER.size)
        if len(raw) != HEADER.size:
            raise TraceValidationError(
                f"invalid P03 header: expected 24 bytes, got {len(raw)}"
            )
        fields = HEADER.unpack(raw)
        if fields != P03_HEADER:
            raise TraceValidationError(
                f"invalid P03 header: expected {P03_HEADER!r}, got {fields!r}"
            )
        while True:
            if total_expected is not None and row_index >= total_expected:
                if stream.read(1):
                    raise TraceValidationError(
                        f"trailing bytes after {total_expected} expected P03 rows "
                        f"at row {row_index} offset {stream.tell() - 1}"
                    )
                break
            byte_offset = stream.tell()
            raw = stream.read(ROW.size)
            if not raw:
                break
            if len(raw) != ROW.size:
                raise TraceValidationError(
                    f"partial P03 row header at row {row_index} offset {byte_offset}: "
                    f"got {len(raw)} of 16 bytes"
                )
            task, step, chosen, count = ROW.unpack(raw)
            where = f"task={task} step={step} row={row_index} offset={byte_offset}"
            if task < 0:
                raise TraceValidationError(f"negative task index at {where}")
            if current is None:
                if task != 0:
                    raise TraceValidationError(
                        f"task ordering: first row must be task 0, got {task} at {where}"
                    )
                current = {"task": 0, "rows": []}
                raw_tasks.append(current)
            elif task != current["task"]:
                previous_task = current["task"]
                previous_rows = len(current["rows"])
                if task != previous_task + 1:
                    raise TraceValidationError(
                        f"task ordering: expected task {previous_task} or "
                        f"{previous_task + 1}, got {task} at {where}"
                    )
                if previous_rows < 1:
                    raise TraceValidationError(
                        f"task ordering: task {previous_task} is empty before task "
                        f"{task} at {where}"
                    )
                if lengths is not None and previous_task < len(lengths):
                    if previous_rows != lengths[previous_task]:
                        raise TraceValidationError(
                            f"task sequence: task {previous_task} ended at "
                            f"{previous_rows} rows before switching to task {task}, "
                            f"expected {lengths[previous_task]} at {where}"
                        )
                current = {"task": task, "rows": []}
                raw_tasks.append(current)
            expected_step = len(current["rows"])
            if step != expected_step:
                raise TraceValidationError(
                    f"task sequence: task {task} step {step} expected "
                    f"{expected_step} (gap, duplicate, or re-entry) at {where}"
                )
            if limit is not None and expected_step >= limit:
                raise TraceValidationError(
                    f"row limit: task {task} exceeds per-task limit {limit} at {where}"
                )
            if not (1 <= count <= MAX_SUPPORT):
                raise TraceValidationError(
                    f"support count {count} outside [1,{MAX_SUPPORT}] at {where}"
                )
            if not (0 <= chosen < VOCABULARY):
                raise TraceValidationError(
                    f"chosen token {chosen} outside [0,{VOCABULARY}) at {where}"
                )
            support_raw = stream.read(count * 8)
            if len(support_raw) != count * 8:
                raise TraceValidationError(
                    f"partial P03 support at {where}: got {len(support_raw)} of "
                    f"{count * 8} bytes"
                )
            pairs = np.frombuffer(support_raw, dtype=[("id", "<i4"), ("p", "<f4")])
            support_ids = pairs["id"].astype("<i4", copy=True)
            probs = pairs["p"].astype("<f4", copy=True)
            if len(np.unique(support_ids)) != count:
                raise TraceValidationError(f"duplicate support ID at {where}")
            if support_ids.min() < 0 or support_ids.max() >= VOCABULARY:
                raise TraceValidationError(
                    f"support ID outside [0,{VOCABULARY}) at {where}"
                )
            if not np.isfinite(probs).all():
                raise TraceValidationError(f"non-finite support probability at {where}")
            if (probs < 0).any() or (probs > 1).any():
                raise TraceValidationError(
                    f"support probability outside [0,1] at {where}"
                )
            probability_sum = float(probs.astype(np.float64).sum())
            if not abs(probability_sum - 1.0) < PROB_SUM_TOL:
                raise TraceValidationError(
                    f"support probability sum {probability_sum!r} differs from 1 by "
                    f"{abs(probability_sum - 1.0):.3g} (limit {PROB_SUM_TOL:g}) at {where}"
                )
            chosen_positions = np.flatnonzero(support_ids == chosen)
            if chosen_positions.size == 0:
                raise TraceValidationError(
                    f"chosen token {chosen} is outside support at {where}"
                )
            if not float(probs[chosen_positions[0]]) > 0.0:
                raise TraceValidationError(
                    f"chosen token {chosen} has zero probability at {where}"
                )
            feature_raw = stream.read(HIDDEN * 2)
            if len(feature_raw) != HIDDEN * 2:
                raise TraceValidationError(
                    f"partial P03 feature at {where}: got {len(feature_raw)} of "
                    f"{HIDDEN * 2} bytes"
                )
            feature_f16 = np.frombuffer(feature_raw, dtype="<f2").astype("<f2", copy=True)
            feature_f32 = feature_f16.astype("<f4")
            if not np.isfinite(feature_f32).all():
                raise TraceValidationError(
                    f"non-finite FP16->FP32 feature at {where}"
                )
            norm = float(np.linalg.norm(feature_f32.astype(np.float64)))
            if not norm > FEATURE_NORM_MIN:
                raise TraceValidationError(
                    f"zero or near-zero feature (norm {norm:.3g}) at {where}"
                )
            if current["rows"] and np.array_equal(
                feature_f32, current["rows"][-1]["x32"]
            ):
                raise TraceValidationError(f"stale adjacent duplicate feature at {where}")
            current["rows"].append(
                {
                    "chosen": int(chosen),
                    "ids": support_ids,
                    "p": probs,
                    "x32": feature_f32,
                    "f16": feature_f16,
                }
            )
            row_index += 1
    if not raw_tasks:
        raise TraceValidationError("empty P03 trace: no rows")
    if total_expected is not None and row_index != total_expected:
        got = [len(t["rows"]) for t in raw_tasks]
        raise TraceValidationError(
            f"incomplete P03 trace: read {row_index} rows, expected "
            f"{total_expected} (per task {got} vs {lengths})"
        )
    if expected_tasks is not None and len(raw_tasks) != int(expected_tasks):
        raise TraceValidationError(
            f"task count mismatch: expected {expected_tasks} tasks, "
            f"got {len(raw_tasks)}"
        )
    tasks: list[L39Task] = []
    row_base = 0
    for index, raw_task in enumerate(raw_tasks):
        rows = raw_task["rows"]
        count = len(rows)
        chosen = np.asarray([r["chosen"] for r in rows], dtype="<i4")
        counts = np.asarray([len(r["ids"]) for r in rows], dtype="<i4")
        ids = np.full((count, MAX_SUPPORT), -1, dtype="<i4")
        probs = np.zeros((count, MAX_SUPPORT), dtype="<f4")
        for j, row in enumerate(rows):
            ids[j, : len(row["ids"])] = row["ids"]
            probs[j, : len(row["p"])] = row["p"]
        tasks.append(
            L39Task(
                split=split,
                task=index,
                chosen=chosen,
                ids=ids,
                probs=probs,
                counts=counts,
                steps=np.arange(count, dtype="<i4"),
                row_indices=np.arange(row_base, row_base + count, dtype="<i4"),
                features=np.stack([r["x32"] for r in rows]).astype("<f4", copy=False),
                features_f16=np.stack([r["f16"] for r in rows]).astype("<f2", copy=False),
            )
        )
        row_base += count
    return tasks


def read_p02(
    path: Path | str,
    split: str = "",
    *,
    expected_tasks: int | None = None,
) -> list[Any]:
    """Read a P02 shard through the unchanged five-layer reader."""
    tasks = read_p02_raw(Path(path), split or "wave4")
    if expected_tasks is not None and len(tasks) != int(expected_tasks):
        raise TraceValidationError(
            f"P02 task count mismatch: expected {expected_tasks}, got {len(tasks)}"
        )
    for task in tasks:
        if tuple(task.ids.shape[1:]) != (MAX_SUPPORT,) or task.probs.shape != task.ids.shape:
            raise TraceValidationError(
                f"P02 task {task.task}: support arrays must be (rows,{MAX_SUPPORT})"
            )
    return tasks


def _p02_shapes(task: Any, task_index: int, split: str) -> tuple[np.ndarray, np.ndarray, int]:
    try:
        ids = np.asarray(task.ids)
        probs = np.asarray(task.probs)
        n_rows = len(task.chosen)
    except Exception as exc:  # malformed caller-created task
        raise TraceValidationError(f"P02 task {task_index}: malformed task ({exc})") from exc
    if ids.shape != (n_rows, MAX_SUPPORT) or probs.shape != (n_rows, MAX_SUPPORT):
        raise AlignmentMismatch(
            split=split,
            task=task_index,
            step=None,
            field="p02_shape",
            expected=[n_rows, MAX_SUPPORT],
            actual=[list(ids.shape), list(probs.shape)],
        )
    return ids, probs, n_rows


def p02_row_counts(task: Any) -> np.ndarray:
    """Return each P02 row's effective support length and validate padding."""
    n_rows = len(task.chosen)
    ids = np.asarray(task.ids)
    probs = np.asarray(task.probs)
    if ids.shape != (n_rows, MAX_SUPPORT) or probs.shape != (n_rows, MAX_SUPPORT):
        raise TraceValidationError(
            f"P02 task {task.task}: expected ({n_rows},{MAX_SUPPORT}) support arrays"
        )
    valid = ids >= 0
    counts = valid.sum(axis=1).astype(np.int64)
    for j in range(n_rows):
        count = int(counts[j])
        if not valid[j, :count].all() or valid[j, count:].any():
            raise TraceValidationError(
                f"P02 task {task.task} row {j}: support IDs are not a contiguous prefix"
            )
        if not np.array_equal(ids[j, count:], np.full(MAX_SUPPORT - count, -1, dtype=ids.dtype)):
            raise TraceValidationError(f"P02 task {task.task} row {j}: padding ID is not -1")
        if not np.all(probs[j, count:] == 0.0):
            raise TraceValidationError(
                f"P02 task {task.task} row {j}: padding probability is not zero"
            )
    return counts


def _check_p02_padding_row(
    ids_row: np.ndarray,
    probs_row: np.ndarray,
    count: int,
    *,
    split: str,
    task: int,
    step: int,
) -> int:
    """Validate non-support slots separately and return slots checked."""
    for k in range(count, MAX_SUPPORT):
        if int(ids_row[k]) != -1:
            raise AlignmentMismatch(
                split=split,
                task=task,
                step=step,
                field="p02_padding",
                expected=-1,
                actual=int(ids_row[k]),
                index=k,
                detail="P02 padding ID must be -1",
            )
        if float(probs_row[k]) != 0.0:
            raise AlignmentMismatch(
                split=split,
                task=task,
                step=step,
                field="p02_padding",
                expected=0.0,
                actual=float(probs_row[k]),
                index=k,
                detail="P02 padding probability must be zero",
            )
    return MAX_SUPPORT - count


def align_p02_p03(
    p02_tasks: Sequence[Any],
    p03_tasks: Sequence[L39Task],
    *,
    split: str,
    p02_log: Sequence[dict[str, Any]] | None = None,
    p03_log: Sequence[dict[str, Any]] | None = None,
    limit: int = P03_LIMIT,
) -> dict[str, Any]:
    """Compare P03 to P02 row-by-row on chosen, ordered IDs, count, and p.

    Raises :class:`AlignmentMismatch` at the first disagreement, reporting
    split, task, step, field, expected and actual values.  Relative tolerance
    is zero; only absolute probability error up to ``1e-6`` is allowed.
    """
    if split not in SPLITS:
        raise TraceValidationError(f"invalid split {split!r}; allowed: {', '.join(SPLITS)}")
    p02_list = list(p02_tasks)
    p03_list = list(p03_tasks)
    if len(p02_list) != len(p03_list):
        raise AlignmentMismatch(
            split=split,
            task=min(len(p02_list), len(p03_list)),
            step=None,
            field="task_count",
            expected=len(p02_list),
            actual=len(p03_list),
            detail="P02 and P03 task counts differ",
        )
    if not p02_list:
        raise AlignmentMismatch(
            split=split,
            task=0,
            step=None,
            field="task_count",
            expected=">0",
            actual=0,
            detail="empty P02/P03 traces",
        )
    if p02_log is not None and len(p02_log) != len(p02_list):
        raise AlignmentMismatch(
            split=split,
            task=min(len(p02_log), len(p02_list)),
            step=None,
            field="p02_log_tasks",
            expected=len(p02_list),
            actual=len(p02_log),
        )
    if p03_log is not None and len(p03_log) != len(p03_list):
        raise AlignmentMismatch(
            split=split,
            task=min(len(p03_log), len(p03_list)),
            step=None,
            field="p03_log_tasks",
            expected=len(p03_list),
            actual=len(p03_log),
        )

    per_task: list[dict[str, Any]] = []
    total_rows = 0
    total_padding = 0
    max_abs_error = 0.0
    for task_index, (old, new) in enumerate(zip(p02_list, p03_list)):
        old_ids, old_probs, n_old = _p02_shapes(old, task_index, split)
        n_new = len(new)
        if n_new > limit:
            raise AlignmentMismatch(
                split=split,
                task=task_index,
                step=limit,
                field="p03_row_count",
                expected=f"<={limit}",
                actual=n_new,
                detail="P03 task has more rows than the per-task comparison limit",
            )
        if n_new < 1:
            raise AlignmentMismatch(
                split=split,
                task=task_index,
                step=0,
                field="p03_row_count",
                expected=">=1",
                actual=0,
            )
        if n_new > n_old:
            raise AlignmentMismatch(
                split=split,
                task=task_index,
                step=n_old,
                field="p02_row_count",
                expected=n_new,
                actual=n_old,
                detail="P02 shard ends before the P03 rows to compare",
            )
        if len(old.chosen) != n_old or n_old < 1:
            raise AlignmentMismatch(
                split=split,
                task=task_index,
                step=None,
                field="p02_row_count",
                expected=">=1",
                actual=n_old,
            )
        task_max_error = 0.0
        for step in range(n_new):
            old_chosen = int(old.chosen[step])
            new_chosen = int(new.chosen[step])
            if old_chosen != new_chosen:
                raise AlignmentMismatch(
                    split=split,
                    task=task_index,
                    step=step,
                    field="chosen",
                    expected=old_chosen,
                    actual=new_chosen,
                )
            old_row_ids = old_ids[step]
            old_row_probs = old_probs[step]
            valid = old_row_ids >= 0
            negatives = np.flatnonzero(~valid)
            old_count = int(negatives[0]) if negatives.size else MAX_SUPPORT
            if valid[old_count:].any():
                bad = old_count + int(np.flatnonzero(valid[old_count:])[0])
                raise AlignmentMismatch(
                    split=split,
                    task=task_index,
                    step=step,
                    field="p02_padding",
                    expected=-1,
                    actual=int(old_row_ids[bad]),
                    index=bad,
                    detail="P02 support IDs must form a contiguous prefix",
                )
            new_count = int(new.counts[step])
            if old_count != new_count:
                raise AlignmentMismatch(
                    split=split,
                    task=task_index,
                    step=step,
                    field="support_count",
                    expected=old_count,
                    actual=new_count,
                )
            for k in range(new_count):
                old_id = int(old_row_ids[k])
                new_id = int(new.ids[step, k])
                if old_id != new_id:
                    raise AlignmentMismatch(
                        split=split,
                        task=task_index,
                        step=step,
                        field="support_id",
                        expected=old_id,
                        actual=new_id,
                        index=k,
                        detail="ordered support ID differs",
                    )
                old_p = float(old_row_probs[k])
                new_p = float(new.probs[step, k])
                abs_error = abs(new_p - old_p)
                if abs_error > max_abs_error:
                    max_abs_error = abs_error
                if abs_error > task_max_error:
                    task_max_error = abs_error
                if abs_error > ABS_PROB_TOL:
                    raise AlignmentMismatch(
                        split=split,
                        task=task_index,
                        step=step,
                        field="p",
                        expected=old_p,
                        actual=new_p,
                        index=k,
                        abs_error=abs_error,
                        detail=(
                            f"probability error {abs_error:.9g} exceeds "
                            f"atol={ABS_PROB_TOL:g}, rtol={REL_PROB_TOL:g}"
                        ),
                    )
            total_padding += _check_p02_padding_row(
                old_row_ids,
                old_row_probs,
                old_count,
                split=split,
                task=task_index,
                step=step,
            )
            total_rows += 1
        old_eog = None
        new_eog = None
        if p02_log is not None:
            record = p02_log[task_index]
            if int(record["rows"]) != n_old:
                raise AlignmentMismatch(
                    split=split,
                    task=task_index,
                    step=None,
                    field="p02_log_rows",
                    expected=n_old,
                    actual=int(record["rows"]),
                )
            old_eog = int(record["eog"])
        if p03_log is not None:
            record = p03_log[task_index]
            if int(record["rows"]) != n_new:
                raise AlignmentMismatch(
                    split=split,
                    task=task_index,
                    step=None,
                    field="p03_log_rows",
                    expected=n_new,
                    actual=int(record["rows"]),
                )
            new_eog = int(record["eog"])
        if old_eog is not None and new_eog is not None:
            if new_eog == 1:
                if n_old != n_new:
                    raise AlignmentMismatch(
                        split=split,
                        task=task_index,
                        step=n_new - 1,
                        field="eog_rows",
                        expected=n_new,
                        actual=n_old,
                        detail="P03 ends on EOG but P02 continues or ends elsewhere",
                    )
                if old_eog != 1:
                    raise AlignmentMismatch(
                        split=split,
                        task=task_index,
                        step=n_new - 1,
                        field="eog_flag",
                        expected=1,
                        actual=old_eog,
                        detail="P03 eog=1 but P02 eog=0 at the same final row",
                    )
            elif n_old == n_new and old_eog == 1:
                raise AlignmentMismatch(
                    split=split,
                    task=task_index,
                    step=n_new - 1,
                    field="eog_flag",
                    expected=1,
                    actual=0,
                    detail="P02 ends on EOG at the same row but P03 eog=0",
                )
        per_task.append(
            {
                "task": task_index,
                "p02_rows": n_old,
                "p03_rows": n_new,
                "rows_compared": n_new,
                "max_abs_p_error": task_max_error,
                "p02_eog": old_eog,
                "p03_eog": new_eog,
            }
        )
    return {
        "split": split,
        "status": "MATCH",
        "tasks": len(p02_list),
        "rows_compared": total_rows,
        "p02_rows_per_task": [p["p02_rows"] for p in per_task],
        "p03_rows_per_task": [p["p03_rows"] for p in per_task],
        "p02_eog": [p["p02_eog"] for p in per_task],
        "p03_eog": [p["p03_eog"] for p in per_task],
        "max_abs_p_error": max_abs_error,
        "abs_tolerance": ABS_PROB_TOL,
        "rel_tolerance": REL_PROB_TOL,
        "chosen_equal": True,
        "support_lengths_equal": True,
        "ordered_support_ids_equal": True,
        "p02_padding_checked": True,
        "p02_padding_slots_checked": total_padding,
        "per_task": per_task,
    }


def parse_completion_log(
    path: Path | str, *, limit: int, label: str | None = None
) -> list[dict[str, int]]:
    """Parse the teacher's ``task=N rows=K eog=0|1 total=T`` log."""
    label = label or str(path)
    text = Path(path).read_text(encoding="utf-8")
    lines = text.splitlines()
    if not lines:
        raise TraceValidationError(f"{label}: empty completion log")
    records: list[dict[str, int]] = []
    running_total = 0
    for line_number, line in enumerate(lines, 1):
        match = COMPLETION_RE.fullmatch(line)
        if match is None:
            raise TraceValidationError(
                f"{label}:{line_number}: unexpected completion line {line!r}"
            )
        task, rows, eog, logged_total = (int(v) for v in match.groups())
        if task != len(records):
            raise TraceValidationError(
                f"{label}:{line_number}: task {task} out of order, expected {len(records)}"
            )
        if not (1 <= rows <= limit):
            raise TraceValidationError(
                f"{label}:{line_number}: rows {rows} outside [1,{limit}] for task {task}"
            )
        if rows < limit and eog != 1:
            raise TraceValidationError(
                f"{label}:{line_number}: task {task} stopped at {rows} rows with eog=0"
            )
        expected_total = running_total + rows
        if logged_total != expected_total:
            raise TraceValidationError(
                f"{label}:{line_number}: total {logged_total} != expected {expected_total}"
            )
        running_total = logged_total
        records.append(
            {"task": task, "rows": rows, "eog": eog, "total": logged_total}
        )
    return records


def validate_completion_log(
    path: Path | str,
    tasks: Sequence[Any],
    *,
    limit: int,
    label: str | None = None,
    check_eog_tokens: bool = True,
) -> list[dict[str, int]]:
    """Bind completion records to parsed task lengths and final EOG tokens."""
    label = label or str(path)
    records = parse_completion_log(path, limit=limit, label=label)
    if len(records) != len(tasks):
        raise TraceValidationError(
            f"{label}: completion log has {len(records)} tasks, trace has {len(tasks)}"
        )
    eog_tokens = {int(v) for v in END_TOKENS}
    for record, task in zip(records, tasks):
        task_id = int(getattr(task, "task", record["task"]))
        task_rows = len(task.chosen) if hasattr(task, "chosen") else len(task)
        if record["task"] != task_id:
            raise TraceValidationError(
                f"{label}: completion task {record['task']} != trace task {task_id}"
            )
        if record["rows"] != task_rows:
            raise TraceValidationError(
                f"{label}: task {task_id} rows {record['rows']} != {task_rows} trace rows"
            )
        if check_eog_tokens:
            chosen = [int(v) for v in task.chosen]
            flags = [v in eog_tokens for v in chosen]
            if any(flags[:-1]):
                raise TraceValidationError(
                    f"{label}: task {task_id} contains an EOG token before its final row"
                )
            if flags[-1] != bool(record["eog"]):
                raise TraceValidationError(
                    f"{label}: task {task_id} eog={record['eog']} disagrees with final "
                    f"chosen token {chosen[-1]}"
                )
    return records


def summarize_p03(tasks: Sequence[L39Task]) -> dict[str, Any]:
    """Aggregate post-parse properties recorded in an audit receipt."""
    tasks = list(tasks)
    if not tasks:
        raise TraceValidationError("no P03 tasks to summarize")
    counts_all = np.concatenate([t.counts for t in tasks]).astype(np.int64)
    values, frequencies = np.unique(counts_all, return_counts=True)
    histogram = {str(int(v)): int(f) for v, f in zip(values, frequencies)}
    norms: list[float] = []
    sum_errors: list[float] = []
    min_probability = 1.0
    max_probability = 0.0
    min_chosen_probability = 1.0
    duplicates = 0
    row_indices: list[int] = []
    for task in tasks:
        features = task.features.astype(np.float64)
        task_norms = np.linalg.norm(features, axis=1)
        norms.extend(float(v) for v in task_norms)
        row_indices.extend(int(v) for v in task.row_indices)
        for j in range(len(task)):
            if j and np.array_equal(task.features[j], task.features[j - 1]):
                duplicates += 1
            count = int(task.counts[j])
            row_probs = task.probs[j, :count].astype(np.float64)
            sum_errors.append(abs(float(row_probs.sum()) - 1.0))
            min_probability = min(min_probability, float(row_probs.min()))
            max_probability = max(max_probability, float(row_probs.max()))
            chosen_pos = int(np.flatnonzero(task.ids[j, :count] == int(task.chosen[j]))[0])
            min_chosen_probability = min(
                min_chosen_probability, float(task.probs[j, chosen_pos])
            )
    return {
        "tasks": len(tasks),
        "rows": int(sum(len(t) for t in tasks)),
        "rows_per_task": [len(t) for t in tasks],
        "support_count_min": int(counts_all.min()),
        "support_count_max": int(counts_all.max()),
        "support_count_histogram": histogram,
        "max_support_count_allowed": MAX_SUPPORT,
        "feature_dim": HIDDEN,
        "feature_storage": "float16",
        "feature_checked_as": "float32",
        "feature_norm_min": float(min(norms)),
        "feature_norm_max": float(max(norms)),
        "all_features_finite": True,
        "all_features_nonzero": bool(min(norms) > FEATURE_NORM_MIN),
        "adjacent_duplicate_features_within_tasks": int(duplicates),
        "max_prob_sum_error": float(max(sum_errors)),
        "prob_sum_tolerance": PROB_SUM_TOL,
        "probability_min": float(min_probability),
        "probability_max": float(max_probability),
        "chosen_probability_min": float(min_chosen_probability),
        "row_indices_contiguous": bool(
            row_indices == list(range(len(row_indices)))
        ),
    }


def summarize_p02(tasks: Sequence[Any]) -> dict[str, Any]:
    """Aggregate P02 properties without changing the five-layer reader."""
    tasks = list(tasks)
    if not tasks:
        raise TraceValidationError("no P02 tasks to summarize")
    counts = []
    max_sum_error = 0.0
    for task in tasks:
        per_row = p02_row_counts(task)
        counts.extend(int(v) for v in per_row)
        probs = np.asarray(task.probs, dtype=np.float64)
        for j, count in enumerate(per_row):
            max_sum_error = max(
                max_sum_error, abs(float(probs[j, : int(count)].sum()) - 1.0)
            )
    values, frequencies = np.unique(np.asarray(counts), return_counts=True)
    return {
        "tasks": len(tasks),
        "rows": len(counts),
        "rows_per_task": [len(t.chosen) for t in tasks],
        "support_count_min": int(min(counts)),
        "support_count_max": int(max(counts)),
        "support_count_histogram": {
            str(int(v)): int(f) for v, f in zip(values, frequencies)
        },
        "max_prob_sum_error": max_sum_error,
        "p02_padding_checked": True,
    }


def encode_prompt_group(values: Iterable[str], split: str) -> tuple[str, bytes, dict[str, Any]]:
    """Reproduce ``prompts_wave4.write_group`` serialization without writing."""
    if split not in SPLITS:
        raise TraceValidationError(f"unsupported prompt split {split!r}")
    items = list(values)
    if not items:
        raise TraceValidationError("prompt group is empty")
    manifest: dict[str, Any] = {
        "format": "MCAV3PROMPTS01",
        "source": "MCA authored; held-out prompt text kept outside training manifest",
        "split": split,
        "tasks": [],
    }
    binary = bytearray(struct.pack("<i", len(items)))
    for index, prompt in enumerate(items):
        if not isinstance(prompt, str) or not prompt:
            raise TraceValidationError(f"invalid prompt at index {index}")
        encoded = prompt.encode("utf-8")
        if b"<|" in encoded:
            raise TraceValidationError(
                f"prompt {index} contains reserved template marker '<|'"
            )
        manifest["tasks"].append(
            {"index": index, "sha256": hashlib.sha256(encoded).hexdigest()}
        )
        binary.extend(struct.pack("<i", len(encoded)))
        binary.extend(encoded)
    return json.dumps(manifest, indent=2) + "\n", bytes(binary), manifest


def verify_prompt_binary(
    manifest: dict[str, Any],
    binary: bytes,
    *,
    expected_split: str | None = None,
    expected_count: int | None = None,
) -> dict[str, Any]:
    """Verify a wave-4 prompt binary against its manifest without trailing data."""
    if manifest.get("format") != "MCAV3PROMPTS01":
        raise TraceValidationError("invalid prompt manifest format")
    split = manifest.get("split")
    if expected_split is not None and split != expected_split:
        raise TraceValidationError(
            f"prompt manifest split {split!r} != expected {expected_split!r}"
        )
    tasks = manifest.get("tasks")
    if not isinstance(tasks, list) or not tasks:
        raise TraceValidationError("prompt manifest has no tasks")
    if expected_count is not None and len(tasks) != int(expected_count):
        raise TraceValidationError(
            f"prompt manifest count {len(tasks)} != expected {expected_count}"
        )
    if len(binary) < 4:
        raise TraceValidationError("prompt binary is missing its count")
    count = struct.unpack_from("<i", binary, 0)[0]
    if count != len(tasks):
        raise TraceValidationError(
            f"prompt binary count {count} != manifest count {len(tasks)}"
        )
    cursor = 4
    hashes: list[str] = []
    for index, item in enumerate(tasks):
        if int(item.get("index", -1)) != index:
            raise TraceValidationError(f"prompt manifest task index {index} is invalid")
        if cursor + 4 > len(binary):
            raise TraceValidationError(f"prompt binary is truncated at task {index}")
        length = struct.unpack_from("<i", binary, cursor)[0]
        cursor += 4
        if not (1 <= length <= 8192) or cursor + length > len(binary):
            raise TraceValidationError(
                f"prompt binary is truncated or has an invalid length {length} at task {index}"
            )
        encoded = binary[cursor : cursor + length]
        cursor += length
        digest = hashlib.sha256(encoded).hexdigest()
        if digest != item.get("sha256"):
            raise TraceValidationError(f"prompt hash mismatch at task {index}")
        if b"<|" in encoded:
            raise TraceValidationError(f"prompt {index} contains reserved '<|'")
        hashes.append(digest)
    if cursor != len(binary):
        raise TraceValidationError(
            f"prompt binary has {len(binary) - cursor} trailing bytes"
        )
    return {
        "split": split,
        "count": count,
        "binary_bytes": len(binary),
        "binary_sha256": hashlib.sha256(binary).hexdigest(),
        "prompt_sha256": hashes,
    }
