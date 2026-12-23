"""Failure-oriented tests for strict P03 parsing, P02 alignment, and L39 CLI."""

from __future__ import annotations

import json
import struct
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

import numpy as np

import l39_trace as lt
from data import read as read_p02_raw

V3_DIR = Path(__file__).resolve().parent.parent
CAPTURE = V3_DIR / "capture_layer39.py"
REPO_ROOT = V3_DIR.parents[3]
EOG = 248044


def support(chosen: int, count: int = 2) -> list[tuple[int, float]]:
    if count < 1:
        raise ValueError("count")
    if count == 1:
        return [(chosen, 1.0)]
    others = [chosen + 1 + i for i in range(count - 1)]
    first = 1.0 - 0.05 * (count - 1)
    return [(chosen, first)] + [(token, 0.05) for token in others]


def row_bytes(
    task: int,
    step: int,
    chosen: int,
    pairs: list[tuple[int, float]],
    feature,
    *,
    declared_count: int | None = None,
) -> bytes:
    count = len(pairs) if declared_count is None else declared_count
    arr = np.asarray(pairs, dtype=[("id", "<i4"), ("p", "<f4")])
    if isinstance(feature, (bytes, bytearray)):
        encoded = bytes(feature)
    elif isinstance(feature, np.ndarray):
        encoded = np.asarray(feature, dtype="<f2").tobytes()
    else:
        encoded = np.full(2048, float(feature), dtype="<f2").tobytes()
    return struct.pack("<4i", task, step, chosen, count) + arr.tobytes() + encoded


def p03_bytes(rows: list[bytes], header=lt.P03_HEADER) -> bytes:
    return struct.pack("<8s4i", *header) + b"".join(rows)


def default_feature(task: int, step: int) -> np.ndarray:
    return np.full(2048, 1.0 + task * 100 + step, dtype="<f2")


def task_rows(
    task: int,
    steps: int = 3,
    count: int = 2,
    chosen_tokens: list[int] | None = None,
    features: list | None = None,
    pairs_list: list | None = None,
) -> list[bytes]:
    rows = []
    for step in range(steps):
        chosen = (
            chosen_tokens[step]
            if chosen_tokens is not None
            else 100 + task * 1000 + step
        )
        pairs = pairs_list[step] if pairs_list is not None else support(chosen, count)
        feature = features[step] if features is not None else default_feature(task, step)
        rows.append(row_bytes(task, step, chosen, pairs, feature))
    return rows


def p02_bytes(
    spec: list[list[tuple[int, list[tuple[int, float]]]]],
    *,
    header=lt.P02_HEADER,
    layers: int = 5,
) -> bytes:
    out = bytearray(struct.pack("<8s4i", *header))
    for task, rows in enumerate(spec):
        for step, (chosen, pairs) in enumerate(rows):
            arr = np.asarray(pairs, dtype=[("id", "<i4"), ("p", "<f4")])
            out.extend(struct.pack("<4i", task, step, chosen, len(pairs)))
            out.extend(arr.tobytes())
            value = 1.0 + task * 1000 + step * 0.25
            feature = np.full((layers, 2048), value, dtype="<f4")
            out.extend(feature.tobytes())
    return bytes(out)


def p03_spec_to_bytes(spec) -> bytes:
    rows = []
    row_index = 0
    for task, task_spec in enumerate(spec):
        for step, (chosen, pairs) in enumerate(task_spec):
            rows.append(
                row_bytes(task, step, chosen, pairs, 1.0 + row_index * 0.25)
            )
            row_index += 1
    return p03_bytes(rows)


def aligned_spec(
    task_count: int = 5,
    p02_rows: int = 3,
    p03_rows: int = 2,
    counts: int = 2,
):
    old = []
    new = []
    for task in range(task_count):
        old_rows = []
        new_rows = []
        for step in range(p02_rows):
            chosen = 100 + task * 100 + step
            pairs = support(chosen, counts)
            old_rows.append((chosen, pairs))
            if step < p03_rows:
                new_rows.append((chosen, pairs))
        old.append(old_rows)
        new.append(new_rows)
    return old, new


def write(path: Path, data: bytes) -> Path:
    path.write_bytes(data)
    return path


class P03ReaderTest(unittest.TestCase):
    def test_accepts_valid_p03_beyond_four_tasks_and_preserves_indices(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            rows = []
            counts = [1, 2, 3, 4, 5, 20]
            row_index = 0
            for task in range(6):
                for step in range(3):
                    chosen = 1000 + task * 100 + step
                    pairs = support(chosen, counts[task])
                    encoded = np.float16(0.25 * (row_index + 1))
                    rows.append(
                        row_bytes(task, step, chosen, pairs, np.full(2048, encoded))
                    )
                    row_index += 1
            path = write(root / "tiny.bin", p03_bytes(rows))
            tasks = lt.read_p03(
                path,
                split="train",
                expected_tasks=6,
                expected_lengths=[3] * 6,
                limit=100,
            )
            self.assertEqual(len(tasks), 6)
            self.assertEqual([t.task for t in tasks], list(range(6)))
            seen = 0
            for task in tasks:
                self.assertEqual(len(task), 3)
                self.assertEqual(task.steps.tolist(), [0, 1, 2])
                self.assertEqual(task.row_indices.tolist(), [seen, seen + 1, seen + 2])
                self.assertEqual(task.chosen.dtype, np.dtype("<i4"))
                self.assertEqual(task.features.dtype, np.dtype("<f4"))
                self.assertEqual(task.features_f16.dtype, np.dtype("<f2"))
                for step in range(3):
                    count = counts[task.task]
                    self.assertEqual(int(task.counts[step]), count)
                    expected_ids = [p[0] for p in support(int(task.chosen[step]), count)]
                    self.assertEqual(task.ids[step, :count].tolist(), expected_ids)
                    self.assertTrue((task.ids[step, count:] == -1).all())
                    self.assertTrue((task.probs[step, count:] == 0.0).all())
                    expected = np.float16(0.25 * (seen + 1)).astype(np.float32)
                    self.assertTrue(
                        np.all(task.features[step] == expected),
                        "FP16 storage must be converted to exact FP32 values",
                    )
                    seen += 1
            stats = lt.summarize_p03(tasks)
            self.assertEqual(stats["tasks"], 6)
            self.assertEqual(stats["rows"], 18)
            self.assertEqual(stats["support_count_max"], 20)
            self.assertEqual(stats["adjacent_duplicate_features_within_tasks"], 0)
            self.assertTrue(stats["row_indices_contiguous"])
            self.assertLess(stats["max_prob_sum_error"], lt.PROB_SUM_TOL)

    def test_rejects_cross_use_of_p02_and_p03_readers(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            old_spec = [[(100, support(100, 2)), (101, support(101, 2))]]
            old_path = write(root / "p02.bin", p02_bytes(old_spec))
            new_path = write(
                root / "p03.bin", p03_bytes(task_rows(0, steps=2, count=2))
            )
            with self.assertRaisesRegex(ValueError, "invalid P03 header"):
                lt.read_p03(old_path)
            with self.assertRaisesRegex(ValueError, "invalid teacher record header"):
                lt.read_p02(new_path)
            with self.assertRaisesRegex(ValueError, "invalid teacher record header"):
                read_p02_raw(new_path, "test")
            self.assertEqual(len(lt.read_p02(old_path)), 1)
            self.assertEqual(len(lt.read_p03(new_path)), 1)

    def test_rejects_wrong_header_fields_and_short_header(self):
        base_header = list(lt.P03_HEADER)
        cases = {
            "magic": [b"MCAV3P02", *base_header[1:]],
            "layers": [base_header[0], 5, *base_header[2:]],
            "hidden": [base_header[0], 1, 1024, *base_header[3:]],
            "support": [base_header[0], 1, 2048, 16, base_header[4]],
            "vocab": [base_header[0], 1, 2048, 20, 248321],
        }
        good = p03_bytes(task_rows(0, steps=1))
        for name, header in cases.items():
            with self.subTest(header=name), tempfile.TemporaryDirectory() as directory:
                path = write(Path(directory) / "bad.bin", struct.pack("<8s4i", *header) + good[24:])
                with self.assertRaisesRegex(ValueError, "invalid P03 header"):
                    lt.read_p03(path)
        with tempfile.TemporaryDirectory() as directory:
            path = write(Path(directory) / "short.bin", good[:23])
            with self.assertRaisesRegex(ValueError, "expected 24 bytes, got 23"):
                lt.read_p03(path)
            empty = write(Path(directory) / "empty.bin", b"")
            with self.assertRaisesRegex(ValueError, "expected 24 bytes, got 0"):
                lt.read_p03(empty)

    def test_rejects_task_out_of_order_skip_regression_and_negative(self):
        cases = {
            "first_not_zero": [row_bytes(1, 0, 100, support(100), 1.0)],
            "skip": [
                row_bytes(0, 0, 100, support(100), 1.0),
                row_bytes(2, 0, 200, support(200), 2.0),
            ],
            "regression": [
                row_bytes(0, 0, 100, support(100), 1.0),
                row_bytes(1, 0, 200, support(200), 2.0),
                row_bytes(0, 1, 101, support(101), 3.0),
            ],
            "repeat_task0_after_switch": [
                row_bytes(0, 0, 100, support(100), 1.0),
                row_bytes(1, 0, 200, support(200), 2.0),
                row_bytes(0, 0, 100, support(100), 3.0),
            ],
            "negative_task": [row_bytes(-1, 0, 100, support(100), 1.0)],
        }
        expected = {
            "first_not_zero": "first row must be task 0",
            "skip": "expected task 0 or 1",
            "regression": "expected task 1 or 2",
            "repeat_task0_after_switch": "expected task 1 or 2",
            "negative_task": "negative task index",
        }
        for name, rows in cases.items():
            with self.subTest(case=name), tempfile.TemporaryDirectory() as directory:
                path = write(Path(directory) / "bad.bin", p03_bytes(rows))
                with self.assertRaisesRegex(ValueError, expected[name]):
                    lt.read_p03(path)

    def test_rejects_step_gap_duplicate_negative_and_nonmonotonic(self):
        cases = {
            "gap": [
                row_bytes(0, 0, 100, support(100), 1.0),
                row_bytes(0, 2, 101, support(101), 2.0),
            ],
            "duplicate": [
                row_bytes(0, 0, 100, support(100), 1.0),
                row_bytes(0, 0, 101, support(101), 2.0),
            ],
            "negative_step": [row_bytes(0, -1, 100, support(100), 1.0)],
            "task_switch_nonzero_step": [
                row_bytes(0, 0, 100, support(100), 1.0),
                row_bytes(1, 1, 200, support(200), 2.0),
            ],
        }
        for name, rows in cases.items():
            with self.subTest(case=name), tempfile.TemporaryDirectory() as directory:
                path = write(Path(directory) / "bad.bin", p03_bytes(rows))
                with self.assertRaisesRegex(ValueError, "task sequence"):
                    lt.read_p03(path)

    def test_rejects_task_switch_before_expected_length_and_incomplete_trace(self):
        rows = [
            row_bytes(0, 0, 100, support(100), 1.0),
            row_bytes(1, 0, 200, support(200), 2.0),
        ]
        with tempfile.TemporaryDirectory() as directory:
            path = write(Path(directory) / "bad.bin", p03_bytes(rows))
            with self.assertRaisesRegex(ValueError, "task 0 ended at 1 rows"):
                lt.read_p03(path, expected_lengths=[2, 1])
            good = p03_bytes(task_rows(0, steps=2))
            short = write(Path(directory) / "short.bin", good)
            with self.assertRaisesRegex(ValueError, "incomplete P03 trace"):
                lt.read_p03(short, expected_lengths=[2, 2])
            with self.assertRaisesRegex(ValueError, "task count mismatch"):
                lt.read_p03(short, expected_tasks=2)

    def test_rejects_partial_header_support_and_feature(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            header = struct.pack("<8s4i", *lt.P03_HEADER)
            good_row = task_rows(0, steps=2)
            cases = {
                "header_then_eof": (header, "empty P03 trace"),
                "partial_row_header": (header + b"\x00" * 9, "partial P03 row header"),
                "partial_support": (
                    header + struct.pack("<4i", 0, 0, 100, 2) + b"\x00" * 12,
                    "partial P03 support",
                ),
                "partial_feature": (
                    header
                    + struct.pack("<4i", 0, 0, 100, 2)
                    + np.asarray(support(100, 2), dtype=[("id", "<i4"), ("p", "<f4")]).tobytes()
                    + b"\x00" * 100,
                    "partial P03 feature",
                ),
                "truncated_second_row": (
                    p03_bytes(good_row)[:-1],
                    "partial P03 feature",
                ),
            }
            for name, (blob, needle) in cases.items():
                with self.subTest(case=name):
                    path = write(root / f"{name}.bin", blob)
                    with self.assertRaisesRegex(ValueError, needle):
                        lt.read_p03(path)

    def test_rejects_support_count_outside_range(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for count in (0, 21, -1):
                with self.subTest(count=count):
                    feature = np.ones(2048, dtype="<f2").tobytes()
                    blob = (
                        struct.pack("<8s4i", *lt.P03_HEADER)
                        + struct.pack("<4i", 0, 0, 100, count)
                        + feature
                    )
                    path = write(root / f"count{count}.bin", blob)
                    with self.assertRaisesRegex(ValueError, "support count"):
                        lt.read_p03(path)

    def test_rejects_duplicate_negative_and_out_of_range_support_ids(self):
        cases = {
            "duplicate": ([(100, 0.9), (100, 0.1)], "duplicate support ID"),
            "negative": ([(-1, 0.9), (101, 0.1)], "support ID outside"),
            "too_large": ([(248320, 0.9), (101, 0.1)], "support ID outside"),
        }
        for name, (pairs, needle) in cases.items():
            with self.subTest(case=name), tempfile.TemporaryDirectory() as directory:
                path = write(
                    Path(directory) / "bad.bin",
                    p03_bytes([row_bytes(0, 0, 100, pairs, 1.0)]),
                )
                with self.assertRaisesRegex(ValueError, needle):
                    lt.read_p03(path)

    def test_rejects_bad_probabilities(self):
        cases = {
            "negative": ([(100, -0.1), (101, 1.1)], "probability outside"),
            "above_one": ([(100, 1.1), (101, 0.1)], "probability outside"),
            "sum_low": ([(100, 0.5), (101, 0.4)], "probability sum"),
            "sum_high": ([(100, 0.7), (101, 0.4)], "probability sum"),
            "nan": ([(100, float("nan")), (101, 0.5)], "non-finite support"),
            "inf": ([(100, float("inf")), (101, 0.5)], "non-finite support"),
        }
        for name, (pairs, needle) in cases.items():
            with self.subTest(case=name), tempfile.TemporaryDirectory() as directory:
                path = write(
                    Path(directory) / "bad.bin",
                    p03_bytes([row_bytes(0, 0, 100, pairs, 1.0)]),
                )
                with self.assertRaisesRegex(ValueError, needle):
                    lt.read_p03(path)

    def test_rejects_chosen_outside_support_or_zero_probability(self):
        cases = {
            "outside_support": (102, support(100, 2), "outside support"),
            "negative": (-1, support(100, 2), "chosen token -1 outside"),
            "too_large": (248320, support(100, 2), "chosen token 248320 outside"),
            "zero_probability": (100, [(100, 0.0), (101, 1.0)], "zero probability"),
        }
        for name, (chosen, pairs, needle) in cases.items():
            with self.subTest(case=name), tempfile.TemporaryDirectory() as directory:
                path = write(
                    Path(directory) / "bad.bin",
                    p03_bytes([row_bytes(0, 0, chosen, pairs, 1.0)]),
                )
                with self.assertRaisesRegex(ValueError, needle):
                    lt.read_p03(path)

    def test_rejects_nonfinite_zero_and_stale_features(self):
        nan = np.full(2048, np.nan, dtype="<f2")
        inf = np.full(2048, np.inf, dtype="<f2")
        zero = np.zeros(2048, dtype="<f2")
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            cases = {
                "nan": ([row_bytes(0, 0, 100, support(100), nan)], "non-finite FP16->FP32"),
                "inf": ([row_bytes(0, 0, 100, support(100), inf)], "non-finite FP16->FP32"),
                "zero": ([row_bytes(0, 0, 100, support(100), zero)], "zero or near-zero"),
                "stale": (
                    [
                        row_bytes(0, 0, 100, support(100), 2.0),
                        row_bytes(0, 1, 101, support(101), 2.0),
                    ],
                    "stale adjacent duplicate",
                ),
            }
            for name, (rows, needle) in cases.items():
                with self.subTest(case=name):
                    path = write(root / f"{name}.bin", p03_bytes(rows))
                    with self.assertRaisesRegex(ValueError, needle):
                        lt.read_p03(path)

    def test_rejects_trailing_bytes_and_extra_rows(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            base = p03_bytes(task_rows(0, steps=2))
            cases = {
                "one_byte": (base + b"\x00", [2], "trailing bytes"),
                "five_bytes": (base + b"\x00" * 5, [2], "trailing bytes"),
                "extra_full_row": (
                    base + task_rows(1, steps=1)[0],
                    [2],
                    "trailing bytes",
                ),
                "extra_same_task_row": (
                    base + row_bytes(0, 2, 102, support(102), 9.0),
                    [2],
                    "trailing bytes",
                ),
            }
            for name, (blob, lengths, needle) in cases.items():
                with self.subTest(case=name):
                    path = write(root / f"{name}.bin", blob)
                    with self.assertRaisesRegex(ValueError, needle):
                        lt.read_p03(path, expected_lengths=lengths)
            # Without expected lengths trailing junk is still a malformed row.
            junk = write(root / "junk.bin", base + b"\x00" * 5)
            with self.assertRaisesRegex(ValueError, "partial P03 row header"):
                lt.read_p03(junk)

    def test_rejects_bad_split_label(self):
        with tempfile.TemporaryDirectory() as directory:
            path = write(Path(directory) / "ok.bin", p03_bytes(task_rows(0, steps=1)))
            with self.assertRaisesRegex(ValueError, "invalid split"):
                lt.read_p03(path, split="blind")
            with self.assertRaisesRegex(ValueError, "invalid split"):
                lt.read_p03(path, split="test")


class CompletionLogTest(unittest.TestCase):
    def test_accepts_log_matching_trace(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            p03 = write(root / "p03.bin", p03_bytes(task_rows(0, steps=2) + task_rows(1, steps=2)))
            log = root / "p03.out"
            log.write_text(
                "task=0 rows=2 eog=0 total=2\ntask=1 rows=2 eog=0 total=4\n",
                encoding="utf-8",
            )
            tasks = lt.read_p03(p03)
            records = lt.validate_completion_log(log, tasks, limit=2)
            self.assertEqual([r["rows"] for r in records], [2, 2])
            self.assertEqual(records[-1]["total"], 4)

    def test_accepts_early_eog_only_when_flagged(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            rows = task_rows(0, steps=1, chosen_tokens=[EOG])
            p03 = write(root / "p03.bin", p03_bytes(rows))
            log = root / "p03.out"
            log.write_text("task=0 rows=1 eog=1 total=1\n", encoding="utf-8")
            tasks = lt.read_p03(p03)
            self.assertEqual(lt.validate_completion_log(log, tasks, limit=100)[0]["eog"], 1)

    def test_rejects_eog_flag_mismatch_and_midtask_eog(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            eog_one = write(
                root / "eog1.bin",
                p03_bytes(task_rows(0, steps=1, chosen_tokens=[EOG])),
            )
            tasks = lt.read_p03(eog_one)
            log = root / "eog0.out"
            log.write_text("task=0 rows=1 eog=0 total=1\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "disagrees with final chosen"):
                lt.validate_completion_log(log, tasks, limit=1)
            non_eog = write(
                root / "plain.bin", p03_bytes(task_rows(0, steps=1, chosen_tokens=[100]))
            )
            tasks = lt.read_p03(non_eog)
            log.write_text("task=0 rows=1 eog=1 total=1\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "disagrees with final chosen"):
                lt.validate_completion_log(log, tasks, limit=1)
            mid = write(
                root / "mid.bin",
                p03_bytes(
                    task_rows(
                        0,
                        steps=2,
                        chosen_tokens=[EOG, 100],
                        features=[1.0, 2.0],
                    )
                ),
            )
            tasks = lt.read_p03(mid)
            log.write_text("task=0 rows=2 eog=0 total=2\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "EOG token before its final row"):
                lt.validate_completion_log(log, tasks, limit=2)

    def test_rejects_malformed_log_lines_order_totals_and_limits(self):
        good = "task=0 rows=2 eog=0 total=2\ntask=1 rows=2 eog=0 total=4\n"
        cases = {
            "empty": ("", "empty completion log"),
            "unexpected": (good + "garbage\n", "unexpected completion line"),
            "order": ("task=1 rows=2 eog=0 total=2\n", "out of order"),
            "zero_rows": ("task=0 rows=0 eog=1 total=0\n", "outside"),
            "too_many_rows": ("task=0 rows=4 eog=0 total=4\n", "outside"),
            "early_without_eog": ("task=0 rows=1 eog=0 total=1\n", "stopped at 1 rows"),
            "wrong_total": ("task=0 rows=2 eog=0 total=3\n", "total 3 != expected 2"),
            "second_total": (
                "task=0 rows=2 eog=0 total=2\ntask=1 rows=2 eog=0 total=5\n",
                "total 5 != expected 4",
            ),
            "negative": ("task=0 rows=-1 eog=1 total=-1\n", "unexpected completion line"),
        }
        for name, (text, needle) in cases.items():
            with self.subTest(case=name), tempfile.TemporaryDirectory() as directory:
                log = Path(directory) / "bad.out"
                log.write_text(text, encoding="utf-8")
                with self.assertRaisesRegex(ValueError, needle):
                    lt.parse_completion_log(log, limit=2)

    def test_rejects_log_task_count_and_row_mismatch(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            p03 = write(root / "p03.bin", p03_bytes(task_rows(0, steps=2)))
            tasks = lt.read_p03(p03)
            log = root / "x.out"
            log.write_text("task=0 rows=2 eog=0 total=2\ntask=1 rows=1 eog=1 total=3\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "has 2 tasks, trace has 1"):
                lt.validate_completion_log(log, tasks, limit=2)
            log.write_text("task=0 rows=1 eog=1 total=1\n", encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "rows 1 != 2 trace rows"):
                lt.validate_completion_log(log, tasks, limit=2)


class AlignmentTest(unittest.TestCase):
    def _write_pair(self, root: Path, old_spec, new_spec):
        old_path = write(root / "old.bin", p02_bytes(old_spec))
        new_path = write(root / "new.bin", p03_spec_to_bytes(new_spec))
        return lt.read_p02(old_path, "dev"), lt.read_p03(new_path, split="dev")

    def test_accepts_exact_alignment_across_five_tasks(self):
        with tempfile.TemporaryDirectory() as directory:
            old_spec, new_spec = aligned_spec(task_count=5, p02_rows=3, p03_rows=2)
            old, new = self._write_pair(Path(directory), old_spec, new_spec)
            result = lt.align_p02_p03(old, new, split="dev")
            self.assertEqual(result["status"], "MATCH")
            self.assertEqual(result["tasks"], 5)
            self.assertEqual(result["rows_compared"], 10)
            self.assertEqual(result["max_abs_p_error"], 0.0)
            self.assertEqual(result["p02_rows_per_task"], [3] * 5)
            self.assertEqual(result["p03_rows_per_task"], [2] * 5)
            self.assertEqual(result["p02_padding_slots_checked"], 5 * 2 * 18)
            self.assertTrue(result["p02_padding_checked"])
            self.assertEqual(len(result["per_task"]), 5)

    def test_accepts_probability_within_one_micro_tolerance(self):
        with tempfile.TemporaryDirectory() as directory:
            old_spec, new_spec = aligned_spec(task_count=2, p02_rows=2, p03_rows=2)
            token, _ = new_spec[0][0]
            new_spec[0][0] = (
                token,
                [(token, 0.95 - 5e-7), (token + 1, 0.05 + 5e-7)],
            )
            old, new = self._write_pair(Path(directory), old_spec, new_spec)
            result = lt.align_p02_p03(old, new, split="dev")
            self.assertEqual(result["status"], "MATCH")
            self.assertGreater(result["max_abs_p_error"], 0.0)
            self.assertLessEqual(result["max_abs_p_error"], 1e-6)

    def test_first_chosen_mismatch_reports_all_coordinates(self):
        with tempfile.TemporaryDirectory() as directory:
            old_spec, new_spec = aligned_spec(task_count=4, p02_rows=2, p03_rows=2)
            old_token = old_spec[2][1][0]
            new_spec[2][1] = (7777, support(7777, 2))
            old, new = self._write_pair(Path(directory), old_spec, new_spec)
            with self.assertRaises(lt.AlignmentMismatch) as caught:
                lt.align_p02_p03(old, new, split="dev")
            exc = caught.exception
            self.assertEqual(
                (exc.split, exc.task, exc.step, exc.field, exc.expected, exc.actual),
                ("dev", 2, 1, "chosen", old_token, 7777),
            )
            text = str(exc)
            for fragment in ('"split": "dev"', '"task": 2', '"step": 1', '"expected":', '"actual":'):
                self.assertIn(fragment, text)

    def test_support_count_ordered_id_and_probability_mismatches(self):
        old_spec, new_spec = aligned_spec(task_count=5, p02_rows=2, p03_rows=2)
        cases = [
            ("count", 1, 0, (200, support(200, 3)), "support_count", None),
            (
                "order",
                3,
                1,
                (401, list(reversed(support(401, 2)))),
                "support_id",
                0,
            ),
            (
                "probability",
                0,
                0,
                (100, [(100, 0.95 - 2e-6), (101, 0.05 + 2e-6)]),
                "p",
                0,
            ),
        ]
        for name, task, step, replacement, field, index in cases:
            with self.subTest(case=name), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                old_path = write(root / "old.bin", p02_bytes(old_spec))
                old = lt.read_p02(old_path, "dev")
                # Rebuild P03 only so the replacement is parsed cleanly.
                chosen, pairs = replacement
                new_spec2 = [list(rows) for rows in new_spec]
                new_spec2[task][step] = (chosen, pairs)
                new_path = write(root / "new.bin", p03_spec_to_bytes(new_spec2))
                new = lt.read_p03(new_path, split="dev")
                with self.assertRaises(lt.AlignmentMismatch) as caught:
                    lt.align_p02_p03(old, new, split="dev")
                exc = caught.exception
                self.assertEqual((exc.task, exc.step, exc.field), (task, step, field))
                self.assertEqual(exc.index, index)
                if field == "p":
                    self.assertGreater(exc.abs_error, 1e-6)
                if field == "support_id":
                    self.assertEqual((exc.expected, exc.actual), (401, 402))
                if field == "support_count":
                    self.assertEqual((exc.expected, exc.actual), (2, 3))

    def test_ordered_support_id_reordered_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            old_spec, new_spec = aligned_spec(
                task_count=1, p02_rows=2, p03_rows=2, counts=3
            )
            chosen = old_spec[0][1][0]
            pairs = support(chosen, 3)
            reordered = [pairs[1], pairs[0], pairs[2]]
            old, _ = self._write_pair(Path(directory), old_spec, new_spec)
            path = write(
                Path(directory) / "reordered.bin",
                p03_bytes(
                    [
                        row_bytes(0, 0, old_spec[0][0][0], old_spec[0][0][1], 1.0),
                        row_bytes(0, 1, chosen, reordered, 2.0),
                    ]
                ),
            )
            new = lt.read_p03(path, split="dev")
            with self.assertRaises(lt.AlignmentMismatch) as caught:
                lt.align_p02_p03(old, new, split="dev")
            exc = caught.exception
            self.assertEqual((exc.task, exc.step, exc.field, exc.index), (0, 1, "support_id", 0))
            self.assertEqual(exc.expected, chosen)
            self.assertEqual(exc.actual, chosen + 1)

    def test_p02_padding_is_checked_separately(self):
        with tempfile.TemporaryDirectory() as directory:
            old_spec, new_spec = aligned_spec(task_count=2, p02_rows=2, p03_rows=2)
            old, new = self._write_pair(Path(directory), old_spec, new_spec)
            old[0].ids[1, 19] = 777
            with self.assertRaises(lt.AlignmentMismatch) as caught:
                lt.align_p02_p03(old, new, split="dev")
            exc = caught.exception
            self.assertEqual((exc.task, exc.step, exc.field, exc.index), (0, 1, "p02_padding", 19))
            self.assertEqual((exc.expected, exc.actual), (-1, 777))
            old, new = self._write_pair(Path(directory), old_spec, new_spec)
            old[0].probs[1, 18] = 1e-7
            with self.assertRaises(lt.AlignmentMismatch) as caught:
                lt.align_p02_p03(old, new, split="dev")
            self.assertEqual(caught.exception.field, "p02_padding")
            self.assertEqual((caught.exception.expected, caught.exception.actual), (0.0, float(np.float32(1e-7))))

    def test_task_count_short_p02_and_log_row_mismatch(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            old_spec, new_spec = aligned_spec(task_count=5, p02_rows=3, p03_rows=2)
            old_path = write(root / "old.bin", p02_bytes(old_spec))
            new_path = write(root / "new.bin", p03_spec_to_bytes(new_spec[:4]))
            old = lt.read_p02(old_path)
            new = lt.read_p03(new_path)
            with self.assertRaises(lt.AlignmentMismatch) as caught:
                lt.align_p02_p03(old, new, split="train")
            exc = caught.exception
            self.assertEqual((exc.split, exc.field, exc.expected, exc.actual), ("train", "task_count", 5, 4))
            old_one = [[(100, support(100, 2))]]
            new_one = [[(100, support(100, 2)), (101, support(101, 2))]]
            old = lt.read_p02(write(root / "old1.bin", p02_bytes(old_one)))
            new = lt.read_p03(write(root / "new1.bin", p03_spec_to_bytes(new_one)))
            with self.assertRaises(lt.AlignmentMismatch) as caught:
                lt.align_p02_p03(old, new, split="dev")
            exc = caught.exception
            self.assertEqual((exc.task, exc.step, exc.field, exc.expected, exc.actual), (0, 1, "p02_row_count", 2, 1))
            old_spec, new_spec = aligned_spec(task_count=1, p02_rows=2, p03_rows=2)
            old, new = self._write_pair(root, old_spec, new_spec)
            with self.assertRaises(lt.AlignmentMismatch) as caught:
                lt.align_p02_p03(old, new, split="dev", p02_log=[{"rows": 3, "eog": 0}], p03_log=[{"rows": 2, "eog": 0}])
            self.assertEqual(caught.exception.field, "p02_log_rows")

    def test_eog_termination_mismatches_are_reported(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            old_spec = [[(EOG, support(EOG, 2)), (101, support(101, 2))]]
            new_spec = [[(EOG, support(EOG, 2)), (101, support(101, 2))]]
            old_path = write(root / "old.bin", p02_bytes(old_spec))
            new_path = write(root / "new.bin", p03_spec_to_bytes(new_spec))
            old = lt.read_p02(old_path)
            new = lt.read_p03(new_path, split="dev")
            with self.assertRaises(lt.AlignmentMismatch) as caught:
                lt.align_p02_p03(
                    old,
                    new,
                    split="dev",
                    p02_log=[{"rows": 2, "eog": 0}],
                    p03_log=[{"rows": 2, "eog": 1}],
                )
            exc = caught.exception
            self.assertEqual((exc.task, exc.step, exc.field, exc.expected, exc.actual), (0, 1, "eog_flag", 1, 0))
            # P03 stops at EOG after one row while P02 continues.
            old2 = [[(EOG, support(EOG, 2)), (101, support(101, 2))]]
            new2 = [[(EOG, support(EOG, 2))]]
            old = lt.read_p02(write(root / "old2.bin", p02_bytes(old2)))
            new = lt.read_p03(write(root / "new2.bin", p03_spec_to_bytes(new2)), split="dev")
            with self.assertRaises(lt.AlignmentMismatch) as caught:
                lt.align_p02_p03(
                    old,
                    new,
                    split="dev",
                    p02_log=[{"rows": 2, "eog": 0}],
                    p03_log=[{"rows": 1, "eog": 1}],
                )
            exc = caught.exception
            self.assertEqual((exc.task, exc.step, exc.field, exc.expected, exc.actual), (0, 0, "eog_rows", 1, 2))
            # P02 ends at the same EOG row but P03 claims eog=0.
            new3 = [[(EOG, support(EOG, 2))]]
            with self.assertRaises(lt.AlignmentMismatch) as caught:
                lt.align_p02_p03(
                    lt.read_p02(write(root / "old3.bin", p02_bytes([[ (EOG, support(EOG, 2)) ]]))),
                    lt.read_p03(write(root / "new3.bin", p03_spec_to_bytes(new3)), split="dev"),
                    split="dev",
                    p02_log=[{"rows": 1, "eog": 1}],
                    p03_log=[{"rows": 1, "eog": 0}],
                )
            self.assertEqual(caught.exception.field, "eog_flag")

    def test_alignment_rejects_bad_split(self):
        with tempfile.TemporaryDirectory() as directory:
            old_spec, new_spec = aligned_spec(task_count=1, p02_rows=1, p03_rows=1)
            old, new = self._write_pair(Path(directory), old_spec, new_spec)
            with self.assertRaisesRegex(ValueError, "invalid split"):
                lt.align_p02_p03(old, new, split="blind")

    def test_p02_reader_rejects_p03_header_and_p03_reader_rejects_p02(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            old_spec, new_spec = aligned_spec(task_count=1, p02_rows=1, p03_rows=1)
            old_path = write(root / "old.bin", p02_bytes(old_spec))
            new_path = write(root / "new.bin", p03_spec_to_bytes(new_spec))
            with self.assertRaisesRegex(ValueError, "invalid teacher record header"):
                lt.read_p02(new_path)
            with self.assertRaisesRegex(ValueError, "invalid P03 header"):
                lt.read_p03(old_path)


class SummaryAndPromptTest(unittest.TestCase):
    def test_summaries_report_expected_statistics(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            new = lt.read_p03(write(root / "new.bin", p03_bytes(task_rows(0, steps=2, count=3))))
            stats = lt.summarize_p03(new)
            self.assertEqual(stats["rows"], 2)
            self.assertEqual(stats["support_count_histogram"], {"3": 2})
            self.assertTrue(stats["all_features_finite"])
            self.assertTrue(stats["all_features_nonzero"])
            self.assertEqual(stats["adjacent_duplicate_features_within_tasks"], 0)
            old = lt.read_p02(write(root / "old.bin", p02_bytes([[(100, support(100, 2)), (101, support(101, 2))]])))
            old_stats = lt.summarize_p02(old)
            self.assertEqual(old_stats["rows"], 2)
            self.assertEqual(old_stats["support_count_histogram"], {"2": 2})
            self.assertTrue(old_stats["p02_padding_checked"])

    def test_prompt_group_encoding_round_trips_and_detects_tampering(self):
        values = ["Implement a parser.", "实现一个解析器。"]
        text, binary, manifest = lt.encode_prompt_group(values, "dev")
        self.assertEqual(json.loads(text), manifest)
        self.assertEqual(struct.unpack_from("<i", binary)[0], 2)
        result = lt.verify_prompt_binary(
            manifest, binary, expected_split="dev", expected_count=2
        )
        self.assertEqual(result["count"], 2)
        self.assertEqual(len(result["prompt_sha256"]), 2)
        bad_manifest = json.loads(text)
        bad_manifest["tasks"][1]["sha256"] = "0" * 64
        with self.assertRaisesRegex(ValueError, "prompt hash mismatch"):
            lt.verify_prompt_binary(bad_manifest, binary)
        with self.assertRaisesRegex(ValueError, "trailing bytes"):
            lt.verify_prompt_binary(manifest, binary + b"x")
        with self.assertRaisesRegex(ValueError, "split"):
            lt.verify_prompt_binary(manifest, binary, expected_split="train")
        with self.assertRaisesRegex(ValueError, "count"):
            lt.verify_prompt_binary(manifest, binary, expected_count=3)
        with self.assertRaisesRegex(ValueError, "invalid prompt manifest"):
            lt.verify_prompt_binary({"format": "other"}, binary)
        with self.assertRaisesRegex(ValueError, "truncated"):
            lt.verify_prompt_binary(manifest, binary[: len(binary) - 1])
        with self.assertRaisesRegex(ValueError, "reserved template marker"):
            lt.encode_prompt_group(["bad<|prompt"], "dev")
        with self.assertRaisesRegex(ValueError, "empty"):
            lt.encode_prompt_group([], "dev")
        with self.assertRaisesRegex(ValueError, "unsupported prompt split"):
            lt.encode_prompt_group(["x"], "blind")


class CaptureCliTest(unittest.TestCase):
    def _run(self, *args: str):
        return subprocess.run(
            [sys.executable, "-B", str(CAPTURE), *args],
            cwd=str(REPO_ROOT),
            capture_output=True,
            text=True,
            timeout=60,
        )

    def test_capture_missing_rejects_wrong_split_before_writing(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            out = root / "out"
            result = self._run(
                "capture-missing",
                "--split",
                "train",
                "--base",
                str(root / "base"),
                "--train-audit",
                str(root / "audit.json"),
                "--out",
                str(out),
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("dev", (result.stdout + result.stderr).lower())
            self.assertFalse(out.exists())

    def test_audit_existing_rejects_holdout_split(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            out = root / "audit.json"
            result = self._run(
                "audit-existing",
                "--split",
                "blind",
                "--source",
                str(root / "src"),
                "--base",
                str(root / "base"),
                "--out",
                str(out),
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("split", (result.stdout + result.stderr).lower())
            self.assertFalse(out.exists())

    def test_capture_missing_requires_train_audit_and_new_out(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            out = root / "out"
            result = self._run(
                "capture-missing",
                "--split",
                "dev",
                "--base",
                str(root / "base"),
                "--train-audit",
                str(root / "missing-audit.json"),
                "--out",
                str(out),
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("train audit", (result.stdout + result.stderr).lower())
            self.assertFalse(out.exists())
            out.mkdir()
            (out / "keep.txt").write_text("existing evidence", encoding="utf-8")
            result = self._run(
                "capture-missing",
                "--split",
                "dev",
                "--base",
                str(root / "base"),
                "--train-audit",
                str(root / "missing-audit.json"),
                "--out",
                str(out),
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertEqual((out / "keep.txt").read_text(encoding="utf-8"), "existing evidence")
            self.assertEqual(sorted(p.name for p in out.iterdir()), ["keep.txt"])


if __name__ == "__main__":
    unittest.main()
