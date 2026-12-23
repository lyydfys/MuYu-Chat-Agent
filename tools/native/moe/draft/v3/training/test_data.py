import struct
import tempfile
import unittest
from pathlib import Path

import numpy as np
from data import Task, read, windows


def write_trace(
    path: Path, repeated_feature: bool = False, nearby_features: bool = False
) -> None:
    with path.open("wb") as output:
        output.write(struct.pack("<8s4i", b"MCAV3P02", 5, 2048, 20, 248320))
        for step, token in enumerate((100, 101, 102)):
            output.write(struct.pack("<4i", 0, step, token, 2))
            pairs = np.asarray(
                [(token, 0.8), (token + 1, 0.2)],
                dtype=[("id", "<i4"), ("p", "<f4")],
            )
            output.write(pairs.tobytes())
            if repeated_feature:
                scalar = 1.0
            elif nearby_features:
                scalar = 1.0 + step * 0.0001
            else:
                scalar = step + 1
            value = np.full((5, 2048), scalar, dtype="<f4")
            output.write(value.tobytes())


class TeacherDataTest(unittest.TestCase):
    def test_reader_rejects_features_unchanged_after_fp16_storage(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "trace.bin"
            write_trace(path, repeated_feature=True)
            with self.assertRaisesRegex(ValueError, "stale feature"):
                read(path, "test")

    def test_reader_accepts_distinct_features(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "trace.bin"
            write_trace(path)
            self.assertEqual(len(read(path, "test")[0].chosen), 3)

    def test_reader_compares_original_feature_precision_before_fp16_storage(self):
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "trace.bin"
            write_trace(path, nearby_features=True)

            tasks = read(path, "test")

            self.assertEqual(len(tasks[0].chosen), 3)
            self.assertTrue(np.array_equal(tasks[0].features[0], tasks[0].features[1]))

    def test_windows_use_teacher_forcing_prefix_and_mask_missing_targets(self):
        chosen = np.asarray([10, 11, 12, 13, 14, 15], dtype="<i4")
        ids = np.repeat(chosen[:, None], 2, axis=1)
        probs = np.zeros((6, 2), dtype="<f4")
        probs[:, 0] = 0.75
        probs[:, 1] = 0.25
        features = np.arange(6 * 10240, dtype="<f2").reshape(6, 10240)
        task = Task("test", 0, chosen, ids, probs, features)
        local = np.full(256, -1, dtype="<i4")
        local[10:16] = np.arange(6)
        result = windows([task], local, width=5)
        self.assertEqual(result["features"].shape[0], 5)
        self.assertEqual(result["tokens"][0].tolist(), [10, 11, 12, 13, 14])
        self.assertEqual(result["tokens"][-1].tolist(), [14, 15, 15, 15, 15])
        self.assertEqual(result["valid"][-1].tolist(), [True, False, False, False, False])
        self.assertEqual(result["ids"][-1, 0, 0], 15)

    def test_windows_do_not_mix_task_boundaries(self):
        tasks = []
        for task_id, start in enumerate((10, 30)):
            chosen = np.arange(start, start + 4, dtype="<i4")
            ids = np.repeat(chosen[:, None], 2, axis=1)
            probs = np.zeros((4, 2), dtype="<f4")
            probs[:, 0] = 0.75
            probs[:, 1] = 0.25
            features = np.full((4, 10240), task_id + 1, dtype="<f2")
            tasks.append(Task("test", task_id, chosen, ids, probs, features))
        local = np.full(64, -1, dtype="<i4")
        local[10:14] = np.arange(4)
        local[30:34] = np.arange(4, 8)

        result = windows(tasks, local, width=5)

        self.assertEqual(result["tokens"][0].tolist(), [10, 11, 12, 13, 13])
        self.assertEqual(result["tokens"][3].tolist(), [30, 31, 32, 33, 33])
        self.assertEqual(result["features"][3, 0], 2)
        self.assertEqual(result["valid"][2].tolist(), [True, False, False, False, False])


if __name__ == "__main__":
    unittest.main()
