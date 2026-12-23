"""Prepare causal fixed-width blocks for target-only draft training."""

from __future__ import annotations

import torch
from data import mapped, windows


def mapped_windows(tasks, target_map):
    block = windows(tasks, target_map, width=5)
    labels = mapped(target_map, block["ids"])
    return (
        torch.from_numpy(block["features"]),
        torch.from_numpy(block["tokens"].astype("<i8")),
        torch.from_numpy(labels.clip(min=0).astype("<i8")),
        torch.from_numpy(block["probs"]),
        torch.from_numpy(labels >= 0),
        torch.from_numpy(block["valid"]),
    )
