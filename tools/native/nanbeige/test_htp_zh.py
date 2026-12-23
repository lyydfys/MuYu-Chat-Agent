import unittest
from htp_zh import audit, workload


class DecodeTest(unittest.TestCase):
    cases = {"x": {"prompt": [1, 2], "limit": 3}}
    header = "using device HTP0 (Hexagon)\nNBHTP layers=44 vocabulary=166144\nHTP0 model buffer size\n"

    def test_eos(self):
        row, = audit(workload(self.cases, 1, None), self.header+"NBHTP 2 0.1 0.1 3 166101")
        self.assertEqual((row["decode"], row["total"], row["excluding_eos"]), (10, 10, 5))

    def test_refuse_incomplete_or_invalid(self):
        for sample in ("", "2 1 1 3 4", "2 1 1 166101 4 5", "1 1 1 2 166101",
                       "2 1 0 1 166101", "2 1 1 -1 166101"):
            with self.assertRaises(ValueError):
                audit(workload(self.cases, 1, None), self.header+"NBHTP "+sample)
        with self.assertRaises(ValueError):
            list(workload(self.cases, 1, 1024))

    def test_cap(self):
        row, = audit(workload(self.cases, 1, 2), self.header+"NBHTP 2 1 1 3 4")
        self.assertFalse(row["eos"])
