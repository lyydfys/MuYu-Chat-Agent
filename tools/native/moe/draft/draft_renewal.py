"""Conditional replay of rejection sampling across changing block starts.

For observed output x and target distribution p, the accepted part of
the draw has conditional probability min(p(x), q(x)) / p(x). Given a
fixed target text, integrate over every compatible block segmentation.
Inputs must use only the context before each origin and already accepted
draft tokens. Never use the observed future to construct proposal scores.

The target's hidden states and p are treated as prefix functions. Backend
precision, changed batch shapes, seed-specific paths and wall-clock time
must be checked separately. The horizon counts *subsequent* target tokens
and excludes the initial anchor. It stops on reaching a fixed text length.
"""
from dataclasses import dataclass

import numpy as np

from calibrate import require


@dataclass
class Renewal:
    cost: float
    visits: np.ndarray
    remaining: np.ndarray
    gradient: np.ndarray
    stop_mass: np.ndarray


def conditional(proposal, target):
    """P(accepted | output=x) evaluated on a known reference continuation."""
    q = np.asarray(proposal, dtype=np.float64)
    p = np.asarray(target, dtype=np.float64)
    require(q.shape == p.shape and np.isfinite(q).all() and np.isfinite(p).all()
            and np.all((p > 0) & (p <= 1)) and np.all((q >= 0) & (q <= 1)),
            "expected probabilities of the observed token")
    return np.minimum(1., q / p)


def evaluate(survival, costs=None):
    """Compute expected additive cost and its derivative in transition probabilities.

    Row i holds the probabilities of accepting positions 1..W at origin i,
    conditional on that output prefix and reaching the position. A rejection
    emits one replacement. A full acceptance emits one additional token.
    All mass at or beyond the horizon is consolidated at the terminal state.
    """
    a = np.asarray(survival, dtype=np.float64)
    require(a.ndim == 2 and len(a) > 0 and 1 <= a.shape[1] <= 7 and
            np.isfinite(a).all() and ((a >= 0) & (a <= 1)).all(),
            "invalid conditional probabilities")
    n, width = a.shape
    cost = np.ones(n) if costs is None else np.asarray(costs, dtype=np.float64)
    require(cost.shape == (n,) and np.isfinite(cost).all() and np.all(cost >= 0),
            "invalid block costs")
    prefix = np.ones((n, width + 1), dtype=np.float64)
    np.cumprod(a, axis=1, out=prefix[:, 1:])
    pmf = prefix.copy()
    pmf[:, :-1] -= prefix[:, 1:]
    visits = np.zeros(n + width + 1, dtype=np.float64)
    visits[0] = 1.
    remaining = np.zeros_like(visits)
    for i in range(n):
        visits[i + 1:i + width + 2] += visits[i] * pmf[i]
    for i in reversed(range(n)):
        remaining[i] = cost[i] + pmf[i] @ remaining[i + 1:i + width + 2]
    require(np.isclose(visits[n:].sum(), 1., atol=1.e-10, rtol=0.) and
            np.isclose(visits[:n] @ cost, remaining[0], atol=1.e-10, rtol=1.e-12),
            "inconsistent block accounting")
    # Track the continuation if the next draft token is accepted instead
    # of replaced. Division by a would fail on an absent proposal token.
    future = remaining[width + 1:width + n + 1].copy()
    gradient = np.empty_like(a)
    for j in reversed(range(width)):
        stop = remaining[j + 1:j + n + 1]
        gradient[:, j] = visits[:n] * prefix[:, j] * (future - stop)
        future = stop + a[:, j] * (future - stop)
    return Renewal(float(remaining[0]), visits[:n], remaining[:n], gradient, pmf)


def oracle_steps(supported):
    """Minimum steps if an oracle could decide when to stop on this text.

    Even a perfect choice cannot cross an absent token without using the
    replacement. Do not assume the longest possible step is always best.
    """
    support = np.asarray(supported)
    require(support.dtype == np.bool_ and support.ndim == 2 and len(support) > 0
            and 1 <= support.shape[1] <= 7, "expected a boolean support table")
    reach = np.cumprod(support, axis=1).sum(1) + 1
    best = np.zeros(len(reach) + 1, dtype=np.int64)
    for i in reversed(range(len(reach))):
        best[i] = 1 + best[i + 1:i + 1 + reach[i]].min()
    return int(best[0])
