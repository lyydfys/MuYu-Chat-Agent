"""Causal suffix retrieval over earlier generated tokens, per request only."""
from collections import defaultdict
import numpy as np

from calibrate import require


class History:
    def __init__(self, max_order=12):
        require(1 <= max_order <= 64, "invalid order")
        self.max_order = max_order
        self.tokens = []
        self.table = defaultdict(list)

    def accept(self, token):
        require(isinstance(token,(int,np.integer)) and 0 <= token < 248320, "invalid token")
        pos = len(self.tokens)
        for k in range(1, min(pos,self.max_order)+1):
            self.table[tuple(self.tokens[-k:])].append(pos)
        self.tokens.append(int(token))

    def propose(self, suffix, minimum):
        require(1 <= minimum <= self.max_order, "invalid minimum")
        # Reached, within-block prefixes are queries, never inserted until commit.
        current = self.tokens[-self.max_order:] + list(suffix)
        for k in range(min(self.max_order,len(current)),minimum-1,-1):
            positions = self.table.get(tuple(current[-k:]))
            if positions:
                return k, [self.tokens[p] for p in positions[-16:]]
        return 0, []


def features(rows, minimum):
    """One causal feature per reached proposal, even if it later gets rejected."""
    out = []
    require(len(rows)>0 and len(np.unique(rows["task"]))==1, "one nonempty task required")
    h = History()
    initial = int(rows[0]["base"])
    i = 0
    while i < len(rows):
        a = rows[i]
        accepted, width = int(a["accepted"]), int(a["width"])
        require(a["step"] == 0 and a["base"] == initial+len(h.tokens) and
                0 <= accepted <= width, "incorrect commit boundary")
        n = min(accepted+1,width)
        block = rows[i:i+n]
        require(np.array_equal(block["step"],np.arange(n)), "incomplete reached prefix")
        suffix = [int(a["first"])]
        for j, row in enumerate(block):
            require(row["pred"] == suffix[-1], "predecessor mismatch")
            order, support = h.propose(suffix, minimum)
            out.append((order, support))
            if j < accepted:
                suffix.append(int(row["proposal"]))
        for t in suffix:
            h.accept(t)
        i += n
    return out


def stats(rows, hints, strength, min_order=2):
    """Mix the empirical suffix distribution without renormalizing target mass."""
    require(len(rows)==len(hints) and 0 <= strength <= 1, "invalid hints or mixture")
    base = np.minimum(rows["p"],rows["q"]).sum(-1)
    delta, first, optimistic = [], [], []
    rescued = used = 0
    for i,(k,s) in enumerate(hints):
        r = rows[i]
        if k < min_order or not s:
            diff = 0.
            oracle = 0.
        else:
            used += 1
            n = r["target_size"]
            ids, p = r["target_ids"][:n], r["target_probs"][:n]
            q = ((ids[:,None] == r["tokens"]) * r["q"]).sum(1)
            aux = (ids[:,None] == np.array(s)[None,:]).mean(1)
            rescued += int(np.any((q==0)&(aux>0)&(p>0)))
            diff = float(np.minimum(p, (1-strength)*q + strength*aux).sum() -
                         np.minimum(p, q.astype(np.float64)).sum()) if strength else 0.
            # Only an optimistic ceiling for this support; uses future p.
            oracle = float(p[(q>0)|(aux>0)].sum()-r["p"].sum())
        delta.append(diff)
        optimistic.append(oracle)
        if not r["step"]:
            first.append(diff)
    return dict(rows=len(rows), blocks=len(first), hints=used, rescued=rescued,
                coverage_ceiling_delta=float(np.mean(optimistic)), overlap_delta=float(np.mean(delta)),
                first_delta=float(np.mean(first)), overlap=float(np.mean(base)))
