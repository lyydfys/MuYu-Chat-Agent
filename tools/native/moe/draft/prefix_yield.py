"""Counterfactual accepted length on logged DFlash2 block starts.

The accepted edge for token x has mass min(p(x), q(x)), not q(x).
Each row in a V3 trace has already survived all earlier rejections.  At
that row marginalize the next draw, and weight the result by the ratio
of accepted path masses *before* that draw.  This estimator compares
drafts with identical supports at the same starting states.  It does
not simulate later block starts, device latency or the bonus token.
"""
import numpy as np
from calibrate import require


class PrefixYield:
    """Input rows must already have passed rejection_trace.validate."""

    def __init__(self, rows, eog):
        require(len(rows) > 0, "empty trace")
        self.p = rows["p"].astype("f8")
        self.q = rows["q"].astype("f8")
        self.width = int(rows["width"][0])
        require(self.width in range(1, 8) and (rows["width"] == self.width).all(), "width mismatch")
        self.step = rows["step"].astype("i8")
        self.head = np.flatnonzero(self.step == 0)
        require(self.head.size and self.head[0] == 0, "missing block start")
        count = np.diff(np.r_[self.head, len(rows)])
        n = np.minimum(self.width, rows["accepted"][self.head] + 1)
        require(np.array_equal(count, n) and np.all(count > 0), "incomplete accepted prefix")
        self.block = np.repeat(np.arange(len(count)), count)
        require(np.array_equal(self.step, np.arange(len(rows)) - self.head[self.block]),
                "missing or unordered step")
        self.groups, by_block = np.unique(rows["task"][self.head], return_inverse=True)
        require(np.array_equal(rows["task"], self.groups[by_block[self.block]]), "mixed task")
        self.by_block = by_block
        self.weight = 1. / (len(self.groups) * np.bincount(by_block)[by_block[self.block]])
        self.mask = ~np.isin(rows["tokens"], tuple(eog))
        chosen = rows["tokens"] == rows["proposal"][:, None]
        require((chosen.sum(1) == 1).all(), "missing or duplicate draw")
        self.draw = np.argmax(chosen, axis=1)
        self.row = np.arange(len(rows))
        self.runs = [np.flatnonzero(self.step == i) for i in range(self.width)]
        self.parents = np.flatnonzero(self.step[1:] > 0)
        self.base_edge = self._edge(self.q)
        self.base_mass = self.base_edge.sum(1)
        self.logged = self.base_edge[self.parents, self.draw[self.parents]]
        require((self.logged > 0).all(), "zero mass or terminal in accepted prefix")
        self._check(self.q)

    def _check(self, q):
        require(q.shape == self.p.shape and np.isfinite(q).all() and
                (q >= 0.).all() and (q <= 1.).all() and (abs(q.sum(1) - 1) < 1.e-5).all(),
                "invalid proposal probabilities")
        require(not ((q > 0.) & (self.q <= 0.) & (self.p > 0.) & self.mask).any(),
                "new accepted support cannot be estimated from these draws")

    def _edge(self, q):
        return np.minimum(self.p, q) * self.mask

    def _forward(self, q):
        self._check(q)
        edge = self._edge(q)
        ratio = np.ones(len(q))
        ix = self.parents
        ratio[ix] = edge[ix, self.draw[ix]] / self.logged
        reach = np.ones(len(q))
        for at in self.runs[1:]:
            reach[at] = reach[at - 1] * ratio[at - 1]
        require(np.isfinite(reach).all(), "invalid likelihood ratio")
        return edge.sum(1), ratio, reach

    def value_gradient(self, q):
        """Macro change and exact subgradient with respect to candidate probabilities."""
        mass, ratio, reach = self._forward(q)
        change = (reach * mass - self.base_mass) @ self.weight
        grad = (reach * self.weight)[:, None] * np.ones_like(self.p)
        tail = mass.copy()
        for at in reversed(self.runs[1:]):
            parent = at - 1
            tail[parent] += ratio[parent] * tail[at]
        ix = self.parents
        grad[ix, self.draw[ix]] += self.weight[ix] * reach[ix] * tail[ix + 1] / self.logged
        grad *= (q < self.p) & self.mask
        return float(change), grad

    def report(self, q):
        mass, _, reach = self._forward(q)
        base = np.add.reduceat(self.base_mass, self.head)
        alt = np.add.reduceat(mass * reach, self.head)
        stats = []
        for ix in self.runs:
            w = reach[ix]
            stats.append(dict(rows=int(len(w)), ess=float(w.sum() ** 2 / (w @ w)) if w @ w else 0.,
                              max_weight=float(w.max()) if len(w) else None))
        def macro(v):
            return np.bincount(self.by_block, v) / np.bincount(self.by_block)
        per = macro(alt - base)
        return dict(blocks=len(base), base=float(macro(base).mean()),
                    estimate=float(macro(alt).mean()), delta=float(per.mean()),
                    per_group_delta=per.tolist(), effective_counts=stats)
