"""Guard paired unit identity and the pre-registered primary endpoint."""
import unittest

from compare_features import METRICS
from feature_panel import SEEDS
from score_panel import effects


def result(seed, delta):
    def entry(amount):
        return dict(rows=[dict(task=f"panel-{i}", tokens=10, **{
            k: 2 + (amount if k == "delivery_top64" else -amount) for k in METRICS
        }) for i in range(4)])
    return dict(seed=seed, stream_mean=entry(0), attn_mix=entry(delta))


class PanelTests(unittest.TestCase):
    def test_opposite_full_and_deployed_rankings(self):
        rows = [result(s, 0.4) for s in SEEDS]
        report = effects(rows, range(4))
        self.assertEqual(report["verdict"], "attn_mix")
        self.assertTrue(report["changes"]["delivery"]["upper_lt_zero"])
        self.assertEqual(report["changes"]["delivery_top64"]["tasks"], 4)
        rows[1] = result(SEEDS[1], -0.01)
        self.assertEqual(effects(rows, range(4))["verdict"], "unresolved")

    def test_seed_and_prompt_integrity(self):
        rows = [result(s, 0.1) for s in SEEDS]
        with self.assertRaises(ValueError):
            effects(rows[:-1], range(4))
        with self.assertRaises(ValueError):
            effects(rows, [1, 1])
        rows[0]["attn_mix"]["rows"][2]["tokens"] -= 1
        with self.assertRaises(ValueError):
            effects(rows, range(4))


if __name__ == "__main__":
    unittest.main()
