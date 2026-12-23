"""Learn R02 proposal residuals on all origins of a fixed target sequence.

No draft state from the original segmentation is used for new origins.
Each example contains causal full-precision replay logits for each origin
and successor position. The target labels never enter the feature builder.
"""
import numpy as np
from scipy.special import softmax

from calibrate import TEMP, require
from draft_renewal import conditional, evaluate
import reranker as rr


def causal_inputs(prefix, tokens, candidates, scores):
    """Build features of drawing at j after exactly j accepted proposals."""
    n, width, size = scores.shape
    require(width == 5 and size == 16 and n > 0 and scores.shape == candidates.shape
            and tokens.shape == (n+1,) and prefix.shape == (rr.RECENT,)
            and prefix[-1] == tokens[0] and np.isfinite(scores).all(),
            "bad R02 origin data")
    history = np.r_[prefix, tokens[1:-1]]
    windows = np.lib.stride_tricks.sliding_window_view(history, rr.RECENT)
    offset = np.arange(n)[:, None] + np.arange(width)
    valid = offset < n
    view = np.zeros(valid.sum(), dtype=rr.CODE)
    view["prefix"] = windows[offset[valid]]
    view["step"] = np.nonzero(valid)[1]
    view["tokens"] = candidates[valid]
    view["score"] = scores[valid]
    x = np.zeros((*scores.shape, rr.FEATURES), dtype="f4")
    x[valid] = rr.inputs(view)
    return x


class Sequence:
    def __init__(self, prefix, tokens, ids, probs, candidates, scores):
        self.x = causal_inputs(prefix, tokens, candidates, scores)
        self.start = scores.astype("f8")
        self.base = softmax(self.start / TEMP, axis=-1)
        n, width = self.start.shape[:2]
        require(ids.shape == probs.shape and len(ids) == n and probs.ndim == 2
                and np.isfinite(probs).all() and (probs >= 0.).all()
                and np.all(abs(probs.sum(-1)-1.) < 1.e-5)
                and (np.diff(np.sort(candidates, axis=-1), axis=-1) > 0).all(),
                "inconsistent labels or duplicate candidates")
        row = np.arange(n)[:, None] + np.arange(width)
        live = row < n
        pos = row.clip(max=n-1)
        p = np.sum(probs * (ids == tokens[1:, None]), axis=1)
        require((p > 0.).all() and (p <= 1.).all(), "missing target token probability")
        self.prob = p[pos].astype("f8")
        self.match = (candidates == tokens[pos+1, None]) & live[..., None]
        self.labels = ((ids[pos][..., None, :] == candidates[..., None])
                       * probs[pos][..., None, :]).sum(-1)
        self.weight = live / live.sum()
        self.ref = self.trace(self.base)[0].cost

    def trace(self, q):
        measured = (q * self.match).sum(-1)
        return evaluate(conditional(measured, self.prob)), measured

    def value_gradient(self, q, divergence, auxiliary):
        """Gradient with respect to temperature-scaled proposal logits."""
        require(divergence >= 0. and auxiliary >= 0. and q.shape == self.start.shape
                and np.isfinite(q).all() and np.all(q > 0.)
                and np.all(abs(q.sum(-1)-1.) < 1.e-6), "bad draft distribution")
        result, observed = self.trace(q)
        d = result.gradient / self.ref * (observed < self.prob) / self.prob
        gradient = d[..., None] * q * (self.match - observed[..., None])
        reg = self.weight[..., None] * (divergence * self.base + auxiliary * self.labels)
        gradient += q * reg.sum(-1, keepdims=True) - reg
        cost = result.cost / self.ref + (reg * (np.log(self.base) - np.log(q))).sum()
        return float(cost), gradient

    def measure(self, q):
        result, _ = self.trace(q)
        overlap = np.minimum(self.labels, q).sum(-1)
        return dict(steps=result.cost, base=self.ref, delivery=len(q)/result.cost,
                    gain=self.ref/result.cost-1., first=float(overlap[:, 0].mean()),
                    average=float((self.weight * overlap).sum()),
                    max_tv=float(.5*abs(q-self.base).sum(-1).max()))


class Batch:
    def __init__(self, sequences):
        require(len(sequences) > 0, "empty training batch")
        self.items = sequences
        self.x = np.concatenate([s.x for s in sequences]).astype("f8")
        self.start = np.concatenate([s.start for s in sequences])
        self.splits = np.cumsum([len(s.x) for s in sequences])[:-1]

    def objective(self, params, divergence, auxiliary):
        require(params.shape == (rr.PARAMS,) and np.isfinite(params).all(), "invalid residual")
        w = params[:rr.FEATURES*rr.HIDDEN].reshape(rr.HIDDEN, rr.FEATURES)
        b, v = params[w.size:-rr.HIDDEN], params[-rr.HIDDEN:]
        x = self.x.reshape(-1, rr.FEATURES)
        hidden = np.tanh(x @ w.T + b)
        change = np.tanh(hidden @ v / 1.5).reshape(self.start.shape)
        q = softmax((self.start + 1.5*change) / TEMP, axis=-1)
        parts = [s.value_gradient(part, divergence, auxiliary)
                 for s, part in zip(self.items, np.split(q, self.splits))]
        loss = float(np.mean([t for t, _ in parts]))
        g = np.concatenate([d for _, d in parts]) * (1.-change**2) / (TEMP*len(parts))
        dv = g.ravel() @ hidden
        dh = g.reshape(-1, 1) * v * (1.-hidden**2)
        return loss, np.r_[(dh.T @ x).ravel(), dh.sum(0), dv]

    def measure(self, params):
        logits = rr.predict(self.x, self.start, params)
        q = softmax(logits / TEMP, axis=-1)
        records = [s.measure(r) for s, r in zip(self.items, np.split(q, self.splits))]
        baseline = np.mean([len(s.x)/s.ref for s in self.items])
        macro = np.mean([r["delivery"] for r in records])
        return dict(records=records, delivery=float(macro), base_delivery=float(baseline),
                    gain=float(macro/baseline-1.), worst_tv=max(r["max_tv"] for r in records),
                    wins=sum(r["gain"] > 0 for r in records))


def train(batch, seed, divergence, auxiliary, steps=60):
    rng = np.random.default_rng(seed)
    params = rng.uniform(-.22, .22, rr.PARAMS)
    params[-rr.HIDDEN:] = 0.
    m, v = np.zeros_like(params), np.zeros_like(params)
    for i in range(1, steps+1):
        loss, g = batch.objective(params, divergence, auxiliary)
        require(np.isfinite(loss) and np.isfinite(g).all(), "nonfinite training")
        m = .9*m + .1*g
        v = .999*v + .001*g*g
        params -= .004*(m/(1.-.9**i))/(np.sqrt(v/(1.-.999**i))+1.e-8)
        if i % 10 == 0:
            yield i, rr.encode(params, version="R02")
