"""Unit tests for benchmark_v3_paired.py (no real models or holdout prompts)."""

from __future__ import annotations

import json
import struct
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import benchmark_v3_paired as paired  # noqa: E402


def write_prompt_binary(path: Path, prompts: list[str]) -> None:
    raw = bytearray(struct.pack("<i", len(prompts)))
    for text in prompts:
        data = text.encode("utf-8")
        raw += struct.pack("<i", len(data)) + data
    path.write_bytes(bytes(raw))


PROMPTS = [
    "Write a Python streaming binary patch applier with checksums.",
    "Implement a Rust lock-free read-mostly registry.",
    "Build a single-file HTML and SVG animation of a pelican riding a bicycle.",
    "Create a Kotlin incremental UTF-8 decoder.",
]


def make_row(kind: str, task: int, *, rounds: int, per_round: int, total: float) -> dict:
    """Build a consistent contest_wide row: eog=1, generated=rounds+accepted."""
    width = paired.WIDTH
    limit = paired.LIMIT
    accepted = rounds * per_round
    generated = rounds + accepted
    hist = [0] * (width + 1)
    hist[per_round] = rounds
    tokens = list(range(generated))
    return {
        "task": task,
        "kind": kind,
        "seed": paired.SEED,
        "limit": limit,
        "width": width,
        "prompt": 32 + task,
        "generated": generated,
        "rounds": rounds,
        "accepted": accepted,
        "drafted": width * rounds,
        "eog": 1,
        "partial": 0,
        "full": 0,
        "rollback": rounds,
        "ttft": 0.05,
        "decode": total * 0.9,
        "total": total,
        "propose": total * 0.05,
        "target": total * 0.8,
        "injection": total * 0.1,
        "sampling_and_rollback": total * 0.05,
        "hist": hist,
        "tokens": tokens,
    }


def p2_rows(count: int) -> list[dict]:
    return [make_row("dflash2", task, rounds=10, per_round=2, total=10.0) for task in range(count)]


def v3_rows(count: int, speed_factor: float = 1.0) -> list[dict]:
    # generated=32 over total=8/speed_factor -> 4.0*speed_factor tokens/s.
    return [make_row("prefix", task, rounds=8, per_round=3, total=8.0 / speed_factor)
            for task in range(count)]


class PromptTests(unittest.TestCase):
    def test_prompt_binary_round_trip_and_families(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "prompts.bin"
            write_prompt_binary(path, PROMPTS)
            loaded = paired.load_prompts(path)
            self.assertEqual(loaded["prompts"], PROMPTS)
            self.assertEqual(loaded["families"][2], "english_pelican")
            self.assertEqual(loaded["families"][0], "other")

    def test_prompt_manifest_hash_mismatch_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "prompts.json"
            manifest = {"tasks": [{"prompt": PROMPTS[0], "sha256": "0" * 64, "family": "code"}]}
            path.write_text(json.dumps(manifest), encoding="utf-8")
            with self.assertRaises(paired.PairedError):
                paired.load_prompts(path)

    def test_prompt_manifest_override_family(self):
        with tempfile.TemporaryDirectory() as tmp:
            binary = Path(tmp) / "prompts.bin"
            write_prompt_binary(binary, PROMPTS)
            manifest = Path(tmp) / "manifest.json"
            manifest.write_text(json.dumps({"tasks": [{"prompt": p, "family": "family-x"} for p in PROMPTS]}),
                                encoding="utf-8")
            loaded = paired.load_prompts(binary, manifest)
            self.assertEqual(set(loaded["families"]), {"family-x"})


class RowValidationTests(unittest.TestCase):
    def test_valid_row_metrics(self):
        row = make_row("prefix", 0, rounds=8, per_round=3, total=8.0)
        metrics = paired.row_metrics(row, expected_kind="prefix", task=0)
        self.assertAlmostEqual(metrics["delivery"], 31 / 8)
        self.assertAlmostEqual(metrics["full_tokens_per_second"], 4.0)
        self.assertTrue(metrics["eog"])

    def test_accounting_tamper_rejected(self):
        row = make_row("prefix", 0, rounds=8, per_round=3, total=8.0)
        row["accepted"] += 1
        with self.assertRaises(paired.PairedError):
            paired.row_metrics(row, expected_kind="prefix", task=0)

    def test_protocol_fields_enforced(self):
        for field, value in (("width", 4), ("limit", 191), ("seed", 7), ("kind", "dflash2")):
            row = make_row("prefix", 0, rounds=8, per_round=3, total=8.0)
            row[field] = value
            with self.assertRaises(paired.PairedError, msg=field):
                paired.row_metrics(row, expected_kind="prefix", task=0)

    def test_stop_before_limit_without_eog_rejected(self):
        row = make_row("prefix", 0, rounds=8, per_round=3, total=8.0)
        row["eog"] = 0
        with self.assertRaises(paired.PairedError):
            paired.row_metrics(row, expected_kind="prefix", task=0)

    def test_token_count_mismatch_rejected(self):
        row = make_row("prefix", 0, rounds=8, per_round=3, total=8.0)
        row["tokens"] = row["tokens"][:-1]
        with self.assertRaises(paired.PairedError):
            paired.row_metrics(row, expected_kind="prefix", task=0)


class BootstrapTests(unittest.TestCase):
    def test_positive_ci_and_determinism(self):
        values = [0.5, 0.75, 1.0, 0.6, 0.9, 0.8]
        first = paired.bootstrap_ci(values, resamples=10000, seed=42)
        second = paired.bootstrap_ci(values, resamples=10000, seed=42)
        self.assertEqual(first, second)
        self.assertGreater(first["ci95"][0], 0.0)
        self.assertTrue(first["lower_gt_zero"])
        self.assertEqual(first["point_mean_diff"], sum(values) / len(values))

    def test_symmetric_values_ci_crosses_zero(self):
        result = paired.bootstrap_ci([-1.0, -0.5, 0.0, 0.5, 1.0], resamples=10000, seed=42)
        self.assertLess(result["ci95"][0], 0.0)
        self.assertGreater(result["ci95"][1], 0.0)
        self.assertFalse(result["lower_gt_zero"])

    def test_not_enough_tasks(self):
        with self.assertRaises(paired.PairedError):
            paired.bootstrap_ci([])


class SummaryTests(unittest.TestCase):
    def test_stable_advantage_and_pelican_sensitivity(self):
        families = ["code", "code", "english_pelican", "code"]
        result = paired.analyze(p2_rows(4), v3_rows(4), families)
        self.assertEqual(result["verdict"], "STABLE_ADVANTAGE")
        self.assertTrue(result["paired"]["both_ci95_lower_gt_zero"])
        self.assertGreater(result["paired"]["mean_delivery_diff"], 0)
        self.assertGreater(result["paired"]["mean_speed_diff"], 0)
        sensitivity = result["sensitivity_excluding_english_pelican"]
        self.assertEqual(sensitivity["excluded_task_indices"], [2])
        self.assertEqual(sensitivity["remaining_tasks"], 3)
        self.assertEqual(sensitivity["verdict"], "STABLE_ADVANTAGE")
        self.assertEqual(result["paired"]["per_task_wins"]["delivery"]["v3"], 4)

    def test_no_improvement_verdict(self):
        families = ["code", "code", "english_pelican", "code"]
        worse = [make_row("prefix", task, rounds=16, per_round=1, total=16.0) for task in range(4)]
        result = paired.analyze(p2_rows(4), worse, families)
        self.assertEqual(result["verdict"], "NO_IMPROVEMENT")
        self.assertFalse(result["paired"]["means_and_pooled_both_higher"])

    def test_mismatched_task_sets_rejected(self):
        with self.assertRaises(paired.PairedError):
            paired.analyze(p2_rows(4), v3_rows(3), ["code"] * 4)

    def test_execution_plan_alternates_halves(self):
        plan = paired.execution_plan(8, "alternating")
        self.assertEqual(plan, [("p2", 0, 4), ("v3", 0, 4), ("v3", 4, 8), ("p2", 4, 8)])
        self.assertEqual(paired.execution_plan(4, "p2-v3"), [("p2", 0, 4), ("v3", 0, 4)])
        self.assertEqual(paired.execution_plan(1, "v3-p2"), [("v3", 0, 1), ("p2", 0, 1)])


class HoldoutGateTests(unittest.TestCase):
    def test_holdout_locked_without_flag(self):
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp) / "summary.json"
            code = paired.main([
                "--target", str(Path(tmp) / "missing-target"),
                "--draft-p2", str(Path(tmp) / "missing-p2"),
                "--draft-v3", str(Path(tmp) / "missing-v3"),
                "--prompts", str(Path(tmp) / "missing-prompts"),
                "--out", str(out),
            ])
            self.assertEqual(code, paired.HOLDOUT_LOCKED_EXIT)
            self.assertFalse(out.exists())

    def test_both_flags_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            code = paired.main([
                "--target", "t", "--draft-p2", "p", "--draft-v3", "v", "--prompts", "x",
                "--out", str(Path(tmp) / "s.json"), "--allow-holdout", "--frozen", "f.json",
            ])
            self.assertEqual(code, paired.HOLDOUT_LOCKED_EXIT)


class FreezeTests(unittest.TestCase):
    def test_freeze_checks_and_mismatch(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            target = root / "target.gguf"
            target.write_bytes(b"TARGET")
            p2 = root / "p2.gguf"
            p2.write_bytes(b"P2")
            v3 = root / "candidate.mca"
            v3.write_bytes(b"V3")
            prompts = root / "blind.json"
            prompts.write_text(json.dumps({"tasks": [{"prompt": PROMPTS[0]}]}), encoding="utf-8")
            protocol = root / "protocol.json"
            protocol.write_text('{"protocol":"mca-q4-mobile-v1"}', encoding="utf-8")
            freeze = root / "freeze.json"
            freeze.write_text(json.dumps({
                "draft_sha256": paired.sha256_file(v3),
                "target_sha256": paired.sha256_file(target),
                "width": 5,
                "p2_sha256": paired.sha256_file(p2),
                "runner_sha256": paired.sha256_file(p2),
                "prompts_sha256": paired.sha256_file(prompts),
                "protocol_sha256": paired.sha256_file(protocol),
                "seed": 42,
                "limit": 8192,
                "cache_mib": 3072,
                "cap": 32,
                "draft_kind": "draft-mca-v3",
                "spec_type": "draft-mca-v3",
                "comparison": {"width": 5, "seed": 42, "limit": 192, "threads": 6, "context": 16384},
            }), encoding="utf-8")
            release = paired.verify_frozen(
                freeze, target=target, draft_p2=p2, draft_v3=v3, runner=p2,
                prompts_path=prompts, manifest_path=None, protocol_path=protocol, p2_source=None,
            )
            self.assertTrue(release["blind_eligible"])
            self.assertTrue(all(item["ok"] for item in release["checks"]))

            frozen = json.loads(freeze.read_text(encoding="utf-8"))
            frozen["draft_sha256"] = "1" * 64
            bad = root / "bad-freeze.json"
            bad.write_text(json.dumps(frozen), encoding="utf-8")
            with self.assertRaises(paired.PairedError):
                paired.verify_frozen(
                    bad, target=target, draft_p2=p2, draft_v3=v3, runner=p2,
                    prompts_path=prompts, manifest_path=None, protocol_path=protocol, p2_source=None,
                )

            frozen = json.loads(freeze.read_text(encoding="utf-8"))
            frozen["comparison"]["width"] = 3
            bad_width = root / "bad-width.json"
            bad_width.write_text(json.dumps(frozen), encoding="utf-8")
            with self.assertRaises(paired.PairedError):
                paired.verify_frozen(
                    bad_width, target=target, draft_p2=p2, draft_v3=v3, runner=p2,
                    prompts_path=prompts, manifest_path=None, protocol_path=protocol, p2_source=None,
                )

            frozen = json.loads(freeze.read_text(encoding="utf-8"))
            missing = root / "missing.json"
            frozen.pop("target_sha256")
            missing.write_text(json.dumps(frozen), encoding="utf-8")
            with self.assertRaises(paired.PairedError):
                paired.verify_frozen(
                    missing, target=target, draft_p2=p2, draft_v3=v3, runner=p2,
                    prompts_path=prompts, manifest_path=None, protocol_path=protocol, p2_source=None,
                )


FAKE_RUNNER = '''\
import json, sys
kind, target, draft, prompts, out = sys.argv[1:6]
width, limit, seed, begin, end = map(int, sys.argv[6:11])
tasks = list(range(begin, end))
with open(out, "w", encoding="utf-8") as stream:
    for task in tasks:
        if kind == "dflash2":
            rounds, per_round, total = 10, 2, 10.0
        else:
            rounds, per_round, total = 8, 3, 8.0
        accepted = rounds * per_round
        generated = rounds + accepted
        hist = [0] * (width + 1)
        hist[per_round] = rounds
        row = {
            "task": task, "kind": kind, "seed": seed, "limit": limit, "width": width,
            "prompt": 32 + task, "generated": generated, "rounds": rounds,
            "accepted": accepted, "drafted": width * rounds, "eog": 1,
            "partial": 0, "full": 0, "rollback": rounds, "ttft": 0.05,
            "decode": total * 0.9, "total": total, "propose": total * 0.05,
            "target": total * 0.8, "injection": total * 0.1,
            "sampling_and_rollback": total * 0.05, "hist": hist,
            "tokens": list(range(generated)),
        }
        stream.write(json.dumps(row) + "\\n")
'''


class EndToEndFakeRunnerTests(unittest.TestCase):
    def _inputs(self, root: Path):
        target = root / "target.gguf"
        target.write_bytes(b"TARGET-MODEL")
        p2 = root / "p2.gguf"
        p2.write_bytes(b"P2-DRAFT")
        v3 = root / "candidate.mca"
        v3.write_bytes(b"MCAPFX02-V3-DRAFT")
        prompts = root / "prompts.json"
        prompts.write_text(json.dumps({"tasks": [{"prompt": text} for text in PROMPTS]}), encoding="utf-8")
        runner = root / "fake_runner.py"
        runner.write_text(FAKE_RUNNER, encoding="utf-8")
        return target, p2, v3, prompts, runner

    def test_allow_holdout_override_runs_and_marks_non_blind(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            target, p2, v3, prompts, runner = self._inputs(root)
            out = root / "out" / "paired.json"
            code = paired.main([
                "--target", str(target), "--draft-p2", str(p2), "--draft-v3", str(v3),
                "--runner", str(runner), "--prompts", str(prompts), "--out", str(out),
                "--allow-holdout", "--allow-holdout-reason", "unit-test",
            ])
            self.assertEqual(code, 0)
            summary = json.loads(out.read_text(encoding="utf-8"))
            self.assertEqual(summary["format"], paired.FORMAT)
            self.assertEqual(summary["verdict"], "STABLE_ADVANTAGE")
            self.assertFalse(summary["blind_eligible"])
            self.assertEqual(summary["holdout_release"]["mode"], "development_override")
            self.assertEqual(summary["holdout_release"]["reason"], "unit-test")
            self.assertEqual(summary["paired"]["p2"]["tasks"], 4)
            self.assertEqual(summary["paired"]["per_task_wins"]["speed"]["v3"], 4)
            self.assertEqual(summary["sensitivity_excluding_english_pelican"]["excluded_task_indices"], [2])
            # Alternating halves: p2 0-1, v3 0-1, v3 2-3, p2 2-3.
            self.assertEqual([c["model"] for c in summary["execution"]["commands"]],
                             ["p2", "v3", "v3", "p2"])
            self.assertEqual(len((out.parent / "paired.jsonl").read_text(encoding="utf-8").splitlines()), 4)
            self.assertEqual(len((out.parent / "paired.p2.jsonl").read_text(encoding="utf-8").splitlines()), 4)
            self.assertEqual(len((out.parent / "paired.v3.jsonl").read_text(encoding="utf-8").splitlines()), 4)
            rows = [json.loads(line) for line in (out.parent / "paired.jsonl").read_text(encoding="utf-8").splitlines()]
            self.assertTrue(all(row["delivery_diff"] > 0 for row in rows))
            # A second run must refuse to overwrite the frozen evidence.
            code = paired.main([
                "--target", str(target), "--draft-p2", str(p2), "--draft-v3", str(v3),
                "--runner", str(runner), "--prompts", str(prompts), "--out", str(out),
                "--allow-holdout",
            ])
            self.assertEqual(code, 1)

    def test_frozen_run_is_blind_eligible(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            target, p2, v3, prompts, runner = self._inputs(root)
            protocol = root / "protocol.json"
            protocol.write_text('{"protocol":"mca-q4-mobile-v1"}', encoding="utf-8")
            freeze = root / "freeze.json"
            freeze.write_text(json.dumps({
                "draft_sha256": paired.sha256_file(v3),
                "target_sha256": paired.sha256_file(target),
                "width": 5,
                "runner_sha256": paired.sha256_file(runner),
                "prompts_sha256": paired.sha256_file(prompts),
                "protocol_sha256": paired.sha256_file(protocol),
                "seed": 42,
                "limit": 192,
                "spec_type": "draft-mca-v3",
            }), encoding="utf-8")
            out = root / "out" / "frozen.json"
            code = paired.main([
                "--target", str(target), "--draft-p2", str(p2), "--draft-v3", str(v3),
                "--runner", str(runner), "--prompts", str(prompts), "--out", str(out),
                "--frozen", str(freeze), "--protocol", str(protocol),
            ])
            self.assertEqual(code, 0)
            summary = json.loads(out.read_text(encoding="utf-8"))
            self.assertTrue(summary["blind_eligible"])
            self.assertEqual(summary["holdout_release"]["mode"], "frozen")
            self.assertTrue(summary["holdout_release"]["checks"])
            self.assertTrue(all(c["ok"] for c in summary["holdout_release"]["checks"]))

    def test_require_win_exit_code(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            target, p2, v3, prompts, runner = self._inputs(root)
            slow = root / "fake_slow.py"
            slow.write_text(FAKE_RUNNER.replace("rounds, per_round, total = 8, 3, 8.0",
                                                "rounds, per_round, total = 8, 3, 30.0"),
                            encoding="utf-8")
            out = root / "out" / "lose.json"
            code = paired.main([
                "--target", str(target), "--draft-p2", str(p2), "--draft-v3", str(v3),
                "--runner", str(slow), "--prompts", str(prompts), "--out", str(out),
                "--allow-holdout", "--order", "v3-p2", "--require-win",
            ])
            self.assertEqual(code, paired.REQUIRE_WIN_EXIT)
            summary = json.loads(out.read_text(encoding="utf-8"))
            self.assertEqual(summary["verdict"], "IMPROVEMENT_INSUFFICIENT_EVIDENCE")


if __name__ == "__main__":
    unittest.main()
