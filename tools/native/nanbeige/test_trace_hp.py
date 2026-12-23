import unittest
from trace_hp import parse


class TraceTest(unittest.TestCase):
    def setUp(self):
        self.log = ("QnnGraph_execute done. status 0x0\n" * 66 +
                    "NBG STEP pos=46 id=42\nNBH verifyMs=105.2 proposed=3 rows=2\n"
                    "NBH ids=[42, 7, 166101]\nNBH DONE tokens=3 rounds=1 drafted=3 accepted=1\n")

    def test_partial_acceptance(self):
        self.assertEqual(parse(self.log)["ids"], [42, 7, 166101])

    def test_reject_broken_runs(self):
        for old, new in [("accepted=1", "accepted=3"), ("proposed=3", "proposed=0"),
                         ("status 0x0", "status 0x1"), ("7, 166101", "166101, 7"),
                         ("tokens=3", "tokens=2"), ("NBH DONE", "interrupted")]:
            with self.subTest(old=old), self.assertRaises(ValueError):
                parse(self.log.replace(old, new, 1))
