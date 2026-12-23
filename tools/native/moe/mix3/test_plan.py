import tempfile
import unittest
from pathlib import Path

from plan import BASE, COST, NAMES, allocate, measure


class MixPlan(unittest.TestCase):
    def test_gate_up_pair_and_exact_budget(self):
        errors = {name: dict.fromkeys(COST, 1.) for name in NAMES}
        errors[NAMES[0]]["Q3_K"] = .1
        errors[NAMES[2]]["Q3_K"] = .2
        used, _, result = allocate(errors, BASE + 52)
        self.assertEqual(BASE + 52, used)
        self.assertEqual(120, len(result))
        self.assertEqual(["Q3_K", "Q3_K", "Q2_K"], [result[n] for n in NAMES[:3]])
        self.assertEqual(BASE, allocate(errors, BASE)[0])
        self.assertEqual(BASE + 26, allocate(errors, BASE + 26)[0])
        with self.assertRaises(ValueError):
            allocate(errors, BASE - 1)

    def test_reject_missing_nonfinite_and_duplicate(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "errors.csv"
            for rows in ["", "1,2,3", "1,2,nan", "1,-2,3", "1,2,3\n" + NAMES[0] + ",1,2,3"]:
                path.write_text("tensor,Q2_K,Q3_K,Q4_0\n" + NAMES[0] + "," + rows)
                with self.assertRaises(ValueError):
                    measure(path)


if __name__ == "__main__":
    unittest.main()
