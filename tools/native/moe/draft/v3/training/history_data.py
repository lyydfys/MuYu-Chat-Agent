"""Build target-only histories for independent masked block training."""

from __future__ import annotations

import numpy as np
import torch


class HistoryWindows:
    """Index fixed target trajectories without materializing overlapping windows."""

    def __init__(self, tasks, target_map, context_window=8, block=5):
        if not tasks or context_window < 1 or block != 5:
            raise ValueError("unsupported history dataset dimensions")
        self.tasks = tasks
        self.target_map = np.asarray(target_map, dtype="<i4")
        self.context_window = context_window
        self.block = block
        self.lengths = np.asarray([len(task.chosen) - 1 for task in tasks], dtype="<i8")
        if np.any(self.lengths < 1):
            raise ValueError("trajectory has no target continuation")
        self.offsets = np.cumsum(self.lengths)

    def __len__(self):
        return int(self.offsets[-1])

    def task_batch(self, task_index: int) -> dict[str, torch.Tensor]:
        task = self.tasks[task_index]
        count = int(self.lengths[task_index])
        starts = np.arange(count, dtype=np.int64)
        context_pos = starts[:, None] + np.arange(
            1 - self.context_window, 1, dtype=np.int64
        )[None, :]
        context_valid = context_pos >= 0
        context_clipped = np.clip(context_pos, 0, len(task.chosen) - 1)
        context_features = task.features[context_clipped]
        context_tokens = task.chosen[context_clipped].astype("<i8")
        context_tokens[~context_valid] = -1

        target_pos = starts[:, None] + np.arange(1, self.block + 1)[None, :]
        valid = target_pos < len(task.chosen)
        target_clipped = np.minimum(target_pos, len(task.chosen) - 1)
        teacher_ids = task.ids[target_clipped]
        local_ids = np.where(
            teacher_ids >= 0,
            self.target_map[teacher_ids.clip(min=0)],
            -1,
        ).astype("<i8")
        target_probs = task.probs[target_clipped]
        chosen = task.chosen[target_clipped].astype("<i8")
        chosen_local = self.target_map[chosen].astype("<i8")
        chosen_probability = (
            target_probs * (teacher_ids == chosen[..., None])
        ).sum(axis=-1)
        return {
            "features": torch.from_numpy(np.ascontiguousarray(context_features)),
            "tokens": torch.from_numpy(np.ascontiguousarray(context_tokens)),
            "context_valid": torch.from_numpy(np.ascontiguousarray(context_valid)),
            "labels": torch.from_numpy(np.ascontiguousarray(local_ids)),
            "target_probs": torch.from_numpy(np.ascontiguousarray(target_probs)),
            "chosen": torch.from_numpy(np.ascontiguousarray(chosen)),
            "chosen_local": torch.from_numpy(np.ascontiguousarray(chosen_local)),
            "chosen_probability": torch.from_numpy(
                np.ascontiguousarray(chosen_probability.astype("<f4"))
            ),
            "valid": torch.from_numpy(np.ascontiguousarray(valid)),
        }
