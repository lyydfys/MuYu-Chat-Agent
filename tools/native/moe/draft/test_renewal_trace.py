from pathlib import Path
import tempfile
import unittest
import numpy as np

import renewal_trace as rt
import rejection_trace as tr


class TraceTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.path = Path(temp.name) / "demo"
        rows = self.rows = np.zeros(5, dtype=tr.RECORD)
        rows["width"] = rows["accepted"] = 5
        rows["base"] = 9
        rows["first"] = 3
        rows["step"] = np.arange(5)
        rows["tokens"] = np.arange(16)
        rows["pred"] = np.arange(3, 8)
        rows["proposal"] = np.arange(4, 9)
        rows["final"] = 21
        rows["target_size"] = 1
        rows["target_ids"][:, 0] = rows["proposal"]
        rows["target_probs"][:, 0] = 1
        rows["q"] = 1./16
        for i in range(5):
            rows["p"][i, 4+i] = 1.
            rows["prefix"][i] = -1
            rows["prefix"][i, -1-i:] = np.arange(3, 4+i)
        b = self.bonus = np.zeros(1, dtype=rt.BONUS)
        for k in ("width", "accepted", "base", "first", "final"):
            b[k] = rows[k][0]
        b["proposal"] = 21
        b["target_size"] = 2
        b["target_ids"][0, :2] = [21, 31]
        b["target_probs"][0, :2] = [.1, .9]

    def raw(self):
        return rt.HEADER + self.rows.tobytes() + self.bonus.tobytes()

    def test_extracts_v3_without_modification(self):
        self.path.write_bytes(self.raw())
        rows, extra = rt.parse(self.path)
        self.assertEqual(rows.tobytes(), self.rows.tobytes())
        self.assertEqual(extra.tobytes(), self.bonus.tobytes())

    def test_damaged_or_mismatched_records(self):
        data = self.raw()
        for blob in (data[:-1], data[1:], data+b'x', tr.HEADER + data[8:]):
            self.path.write_bytes(blob)
            with self.assertRaises(ValueError):
                rt.parse(self.path)
        for k, value in (("first", 2), ("target_size", 0), ("final", 7), ("q", 1),
                         ("target_probs", np.nan), ("target_ids", 0)):
            old = self.bonus.copy()
            self.bonus[k] = value
            self.path.write_bytes(self.raw())
            with self.assertRaises(ValueError):
                rt.parse(self.path)
            self.bonus = old


if __name__ == "__main__":
    unittest.main()
