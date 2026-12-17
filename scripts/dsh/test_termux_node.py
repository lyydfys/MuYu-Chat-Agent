import unittest
from termux_node import check_engine, check_node, packages

RANGE = "^24.22.3 || >=26.13.1"


class NodeCompatibilityTest(unittest.TestCase):
    def test_engine_boundaries(self):
        for version in ["24.22.3", "24.24.0", "26.13.1", "26.15.0", "27.0.0"]:
            with self.subTest(version=version):
                check_engine(version, RANGE)

    def test_rejects_previous_runtime_and_prereleases(self):
        for version in ["24.22.2", "25.9.0", "26.4.0", "26.13.0", "26.15.0-rc.1"]:
            with self.subTest(version=version), self.assertRaises(ValueError):
                check_engine(version, RANGE)

    def test_unreviewed_upstream_range(self):
        with self.assertRaises(ValueError):
            check_engine("26.15.0", ">=27")

    def test_rejects_old_binary_even_with_updated_lock(self):
        package = {"engines": {"node": RANGE}}
        header = b"\x7fELF\x02\x01" + bytes(12) + b"\xb7\x00"
        with self.assertRaises(ValueError):
            check_node(header + b"\0v26.4.0\0", package)

    def test_pinned_version_matches_engine(self):
        check_engine(packages()["nodejs"]["version"].split("-")[0], RANGE)


if __name__ == "__main__":
    unittest.main()
