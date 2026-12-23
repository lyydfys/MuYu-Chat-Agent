import json
from pathlib import Path
import tempfile
import unittest

import numpy as np

import distill_rejection as distill
import rejection_trace as trace
import reranker
import score_rejection


class RejectionTraceTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name) / "fixture.bin"
        # One two-row partial accept, followed by an out-of-support EOG.
        x = self.rows = np.zeros(3, dtype=trace.RECORD)
        x["width"] = 5
        x["step"] = [0, 1, 0]
        x["base"] = [2, 2, 4]
        x["accepted"] = [1, 1, 0]
        x["tokens"] = np.arange(16)
        x["q"] = 1 / 16
        x["target_size"] = 2
        x["target_ids"][:, :2] = [2, 20]
        x["target_probs"][:, :2] = [.75, .25]
        x["p"][:, 2] = .75
        x["first"] = [1, 1, 20]
        x["pred"] = [1, 2, 20]
        x["proposal"] = [2, 4, 3]
        x["final"] = 20
        x["eog"] = [0, 0, 1]
        x["prefix"] = -1
        for i in range(3):
            x["prefix"][i, -3 - i:] = [8, 9, 1, 2, 20][:3 + i]

    def read(self, rows):
        self.path.write_bytes(trace.HEADER + rows.tobytes())
        return trace.read(self.path)

    def test_off_candidate_mass_preserved(self):
        values = trace.metrics(self.read(self.rows))
        self.assertEqual(values["histogram"], [1, 1, 0, 0, 0, 0])
        self.assertEqual(values["coverage"], .75)
        self.assertEqual(values["overlap"], 1 / 16)
        self.assertEqual(values["delivered"], 3)
        self.assertEqual(values["eog_blocks"], 1)
        self.assertEqual(values["reached_by_position"], [2, 1, 0, 0, 0])
        steps = score_rejection.step_summary(self.rows)
        self.assertEqual(steps[0]["conditional"], .5)
        self.assertEqual(steps[1]["conditional"], 0.)
        self.assertIsNone(steps[2]["conditional"])
        self.assertEqual(steps[2]["calculated_unreached"], 2)
        self.assertEqual(sum(s["survival"] for s in steps), values["mean_accepted"])

    def test_corruption_rejected(self):
        for field, idx, value in [
                ("p", (0, 2), 1), ("tokens", (0, 1), 0), ("q", (1, 2), .125),
                ("target_size", 0, 1), ("target_ids", (1, 1), 2),
                ("target_probs", (0, 0), np.nan), ("score", (0, 4), np.inf),
                ("prefix", (1, -3), 6), ("prefix", (2, -3), 7),
                ("proposal", 2, 2), ("final", 2, 25), ("eog", 0, 1),
                ("step", 1, 4), ("base", 2, 5), ("task", 2, -1), ("accepted", 1, 2)]:
            with self.subTest(field=field, idx=idx), self.assertRaises(ValueError):
                bad = self.rows.copy()
                bad[field][idx] = value
                self.read(bad)
        with self.assertRaises(ValueError):
            self.read(self.rows[:1])

    def test_manifest_cannot_reassign_split(self):
        fixture = self.path.with_suffix(".txt")
        trace.prepare(distill.PLAN, fixture)
        manifest = self.path.with_suffix(".json")
        data = json.loads(manifest.read_text())
        self.assertEqual(len(data["groups"]), 48)
        data["groups"][7]["split"] = "train"
        manifest.write_text(json.dumps(data))
        with self.assertRaisesRegex(ValueError, "reviewed"):
            distill.training_data(fixture, [])

    def test_r02_encoding_requires_explicit_version(self):
        weights = np.linspace(-1., 1., reranker.PARAMS)
        value = reranker.encode(weights, version="R02")
        with self.assertRaises(ValueError):
            reranker.decode(value)
        with self.assertRaises(ValueError):
            reranker.decode(reranker.encode(weights), version="R02")
        out = reranker.decode(value, version="R02")
        np.testing.assert_allclose(out, weights, atol=1 / 8192)

    def test_task_balance_with_first_weight(self):
        self.rows["task"] = [0, 0, 1]
        np.testing.assert_allclose(distill.task_weights(self.rows, 1.5), [.9, .6, 1.5])

    def test_bootstrap_preserves_task_pairs_and_families(self):
        groups = [dict(family=family) for family in trace.FAMILIES for _ in range(2)]
        x = {i: dict(v=i * i) for i in range(12)}
        y = {i: dict(v=i * i + i // 2) for i in range(12)}
        result = score_rejection.paired_summary(x, y, ["v"], groups)["v"]
        self.assertEqual(result["delta"], 2.5)
        self.assertEqual(result["paired_bootstrap_95"], [2.5, 2.5])
        self.assertEqual(result["tie"], 2)
        self.assertEqual(result["positive"], 10)
        with self.assertRaises(ValueError):
            score_rejection.paired_summary(x, y, ["v"], groups[:-1])

    def test_native_replay_checks_only_same_inputs(self):
        base = self.rows
        candidate = base.copy()
        candidate["unary"][1, 3] = 2.
        candidate["q"][1] = 0
        features = reranker.inputs(base)
        zeros = np.zeros(reranker.PARAMS)
        check = score_rejection.compare_native(base, candidate, features, zeros)
        self.assertEqual(check["identical_inputs"], 2)
        self.assertEqual(check["max_q_error"], 0.)
        candidate["q"][0] = 0
        with self.assertRaisesRegex(ValueError, "mismatch"):
            score_rejection.compare_native(base, candidate, features, zeros)

    def test_full_accept_bonus_and_accepted_eog(self):
        full = self.rows[[0, 0, 0]].copy()
        full["width"] = 3
        full["step"] = np.arange(3)
        full["accepted"] = 3
        full["final"] = 999
        for i in range(1, 3):
            full["prefix"][i, :-1] = full["prefix"][i - 1, 1:]
            full["pred"][i] = full["prefix"][i, -1] = 2
        self.assertEqual(trace.metrics(self.read(full))["histogram"], [0, 0, 0, 1])
        full["accepted"] = 2
        full["final"] = 2
        full["eog"] = 1
        self.assertEqual(trace.metrics(self.read(full))["delivered"], 3)

    def test_gradient_matches_finite_differences_and_zero_support(self):
        rng = np.random.default_rng(4)
        x = rng.normal(size=(3, 16, 16))
        w = rng.normal(scale=.2, size=reranker.PARAMS)
        p = self.rows["p"].astype(float)
        scores = rng.normal(size=p.shape)
        for ce in (0., .2):
            def evaluate(params):
                return distill.objective(x, scores, p, np.ones(len(p)), params, ce)
            _, g = evaluate(w)
            for i in [1, 33, 257, 273, 287]:
                h = np.zeros_like(w)
                h[i] = 1.e-6
                num = (evaluate(w + h)[0] - evaluate(w - h)[0]) / (2.e-6)
                self.assertAlmostEqual(num, g[i], places=7)
        loss, grad = distill.objective(x, scores, np.zeros_like(p), np.ones(3), w)
        self.assertEqual(loss, 1.)
        np.testing.assert_array_equal(grad, np.zeros_like(w))


if __name__ == "__main__":
    unittest.main()
