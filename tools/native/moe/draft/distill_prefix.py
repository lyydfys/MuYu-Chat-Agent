"""Train existing R02 weights on accepted paths from the Code v2 policy.

All examples have the original top-16 support. Use an unconstrained
likelihood ratio for scoring, plus a forward KL penalty for fitting.
The selected Q12 model must improve both dev cohorts with stable weights.
"""
import numpy as np
from scipy.special import softmax

from calibrate import require, TEMP
from prefix_yield import PrefixYield
import reranker as rr

EOG = (248044, 248046, 248063, 248064, 248065)


class Policy:
    def __init__(self, rows):
        self.paths = PrefixYield(rows, EOG)
        self.x = rr.inputs(rows).astype("f8")
        self.start = rows["score"].astype("f8")
        self.base = softmax(self.start / TEMP, axis=1)
        require(np.max(abs(self.base - self.paths.q)) < 3.e-6, "expected unadjusted logits")
        self.first = self.paths.head

    def objective(self, weights, penalty):
        require(weights.shape == (rr.PARAMS,) and penalty > 0., "bad R02 setup")
        w = weights[:rr.FEATURES * rr.HIDDEN].reshape(rr.HIDDEN, rr.FEATURES)
        b, v = weights[w.size:-rr.HIDDEN], weights[-rr.HIDDEN:]
        hidden = np.tanh(self.x @ w.T + b)
        delta = np.tanh(hidden @ v / 1.5)
        q = softmax((self.start + 1.5 * delta) / TEMP, axis=1)
        change, direction = self.paths.value_gradient(q)
        cost = -change + penalty * (self.paths.weight @
                                    (self.base * np.log(self.base / q)).sum(1))
        grad = -q * (direction - (direction * q).sum(1, keepdims=True))
        grad += penalty * self.paths.weight[:, None] * (q - self.base)
        grad *= (1 - delta * delta) / TEMP
        dh = grad[..., None] * v * (1 - hidden * hidden)
        dw = dh.reshape(-1, rr.HIDDEN).T @ self.x.reshape(-1, rr.FEATURES)
        dv = (grad[..., None] * hidden).sum((0, 1))
        return float(cost), np.r_[dw.ravel(), dh.sum((0, 1)), dv]

    def evaluate(self, weights):
        logits = rr.predict(self.x, self.start, weights)
        q = softmax(logits / TEMP, axis=1)
        report = self.paths.report(q)
        first = self.first
        mass = np.minimum(q, self.paths.p) * self.paths.mask
        report["first_change"] = float(self.paths.weight[first] @
                                        (mass.sum(1) - self.paths.base_mass)[first])
        report["max_tv"] = float(.5 * abs(q - self.base).sum(1).max())
        report["min_ess_fraction"] = min(r["ess"] / r["rows"] for r in
                                          report["effective_counts"] if r["rows"])
        return report


def fit(train, dev, seed, penalty, epochs=60, lr=.004):
    rng = np.random.default_rng(seed)
    params = rng.uniform(-.22, .22, rr.PARAMS)
    params[-rr.HIDDEN:] = 0.
    m = np.zeros_like(params)
    v = np.zeros_like(params)
    variants = []
    for step in range(1, epochs + 1):
        _, g = train.objective(params, penalty)
        require(np.isfinite(g).all(), "invalid gradient")
        m = .9 * m + .1 * g
        v = .999 * v + .001 * g*g
        params -= lr * (m / (1 - .9**step)) / (np.sqrt(v / (1 - .999**step)) + 1.e-8)
        if step % 5:
            continue
        encoded = rr.encode(params, version="R02")
        weights = rr.decode(encoded, version="R02")
        reports = [policy.evaluate(weights) for policy in dev]
        # No dev path or final answer feeds the optimizer. Each cohort must
        # improve separately, without concentrating the score in a rare tail.
        allowed = all(r["delta"] > .002 and r["first_change"] >= -.002 and
                      r["min_ess_fraction"] >= .80 and r["max_tv"] <= .30
                      for r in reports)
        variants.append(dict(seed=seed, penalty=penalty, epoch=step, eligible=allowed,
                             min_delta=min(r["delta"] for r in reports),
                             dev=reports, encoded=encoded))
    return variants
