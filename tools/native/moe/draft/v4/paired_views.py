"""Matched training views from the same pre-anchor Qwen4 trajectory.

The branch draws feature views only on the training split. Each deployment
sees exactly one feature kind. No second encoder or external weights are
needed at inference.
"""
from __future__ import annotations

from dataclasses import replace
from pathlib import Path

import numpy as np
import torch
from torch.nn import functional as F

from dataset import Corpus, base, hashes, read_json, tap_norm
from diagnostics import row_stats, summarize, top_mass
from make_config import recipe
from pair_data import MODES
from prefix_objective import predict

VIEWS = ("mean", "mix", "paired")


def verify_identity(a, b):
    if ((a.split, a.task) != (b.split, b.task) or
            a.features.shape != b.features.shape or a.features.shape != (len(a.chosen), 10240)
            or any(not np.array_equal(getattr(a, x), getattr(b, x)) for x in ("chosen", "ids", "probs"))):
        raise ValueError("different task, sampled token, or target distribution")


def paired_corpora(root: Path, waves=4):
    proof = read_json(root / "paired.json")
    corpora = {}
    for mode in MODES:
        path = root / (mode + ".json")
        doc = read_json(path)
        if (doc["pair"] != proof or doc["completed"] != waves or doc["feature_source"] != mode
                or doc["code"] != hashes() or not doc["fresh"]["sampling"]["target_only"]
                or doc["fresh"]["sampling"]["draft_loaded"] or doc["fresh"]["sampling"]["mtp_loaded"]):
            raise ValueError("unmatched or unverified training views")
        corpora[mode] = Corpus(path, recipe("rank", mode))
    a, b = corpora.values()
    if (not np.array_equal(a.ids, b.ids) or a.doc["target"] != b.doc["target"]
            or a.doc["audit"] != b.doc["audit"] or a.source == b.source):
        raise ValueError("inconsistent vocabulary or cohort")
    for name in ("train", "dev"):
        for left, right in zip(a.splits[name], b.splits[name], strict=True):
            verify_identity(left, right)
    return corpora


def select_views(a, b, mask):
    """Choose an entire causal row, never condition the choice on its labels."""
    if (a.shape != b.shape or a.ndim != 2 or a.size(1) != 10240
            or mask.dtype != torch.bool or mask.shape != (len(a),)):
        raise ValueError("bad row mask or features")
    return torch.where(mask[:, None], b, a)


def calibration(corpus, model):
    corpus.calibrate(model)
    result = model.center.detach(), model.gain.detach()
    model.center, model.gain = None, None
    if not all(torch.isfinite(x).all() for x in result) or (result[1] <= 0).any():
        raise ValueError("invalid feature calibration")
    return result


def regularizer(model, left, right):
    """Align the two views of this token without using its successor."""
    if model.center is not None or model.gain is not None or left.shape != right.shape:
        raise ValueError("alignment expects calibrated pairs")
    a, b = model.norm(model.encode(torch.cat((left, right)))).chunk(2)
    return (1 - F.cosine_similarity(a, b, dim=-1)).mean()


def normalized_pair(a, b, stats):
    return tuple((tap_norm(x) - stats[key][0]) * stats[key][1]
                 for key, x in zip(MODES, (a, b), strict=True))


class CalibratedEncoder(base.mm.MobileTransitionGRU):
    """Use training vectors after calibration without normalizing a second time.

    PrefixGRU normalizes five taps in its forward. Passing already standardized
    values directly would change both amplitude and direction. Instead the
    encoder accepts raw features and performs the original normalization,
    followed by the appropriate affine map for each row.
    """
    def __init__(self, **shape):
        super().__init__(**shape)
        self.register_buffer("_row_center", None, persistent=False)
        self.register_buffer("_row_gain", None, persistent=False)

    def rows(self, stats, mask):
        if self.center is not None or self.gain is not None:
            raise ValueError("clear export calibration before training")
        if mask.ndim != 1 or mask.dtype != torch.bool:
            raise ValueError("invalid training rows")
        a, b = (stats[key] for key in MODES)
        self._row_center = torch.where(mask[:, None], b[0], a[0])
        self._row_gain = torch.where(mask[:, None], b[1], a[1])

    def forward(self, features, *args, **kwargs):
        if self._row_center is None:
            return super().forward(features, *args, **kwargs)
        try:
            if self._row_center.shape != features.shape:
                raise ValueError("missing or stale calibration")
            self.center, self.gain = self._row_center, self._row_gain
            return super().forward(features, *args, **kwargs)
        finally:
            self._row_center = self._row_gain = None
            self.center = self.gain = None


def train_row(model, left, right, stats, which, selector):
    if which not in VIEWS or model.center is not None or model.gain is not None:
        raise ValueError("unexpected training state")
    if which != "paired":
        selector = torch.full_like(selector, which == "mix")
    chosen = select_views(left.features, right, selector)
    if which == "paired":
        cost = regularizer(model, *normalized_pair(left.features, right, stats))
    else:
        cost = chosen.new_zeros((), dtype=torch.float32)
    model.rows(stats, selector)
    return replace(left, features=chosen), cost


def fold(model, shape, ids, stats, mode, epoch, seed):
    if mode not in MODES or model._row_center is not None or model.center is not None:
        raise ValueError("incomplete feature rows or invalid export mode")
    model.center, model.gain = stats[mode]
    try:
        entry = base.mm.folded_payload(model, ids, shape, epoch, seed, base.mm.TRANSITION_ARCH)
        entry["feature_source"] = mode
        return entry
    finally:
        model.center = model.gain = None


@torch.no_grad()
def score(model, items, stats=None):
    if not items:
        raise ValueError("empty evaluation")
    model.eval()
    if stats is not None:
        model.center, model.gain = stats
    try:
        records = []
        for item in items:
            q = predict(model, item)[2]
            row = row_stats(item, top_mass(q, 64))
            records.append(row)
        return dict(summary=summarize(records), tasks=records)
    finally:
        model.center = model.gain = None
