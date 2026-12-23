"""Candidate support diagnostics, conditional on frozen, nonterminal paths.

The look-ahead calculation uses the observed future after sampling. It is
only the achievable prefix for a perfect retrospective choice on these exact
block starts. Do not use it as a runtime selector or off-policy estimate.
"""
import numpy as np

from calibrate import require


def continuations(rows):
    require(len(rows)>0 and len(np.unique(rows["task"]))==1 and
            not rows["eog"].any() and (rows["width"]==5).all(),
            "expected one nonterminal width-five trace")
    idx = np.flatnonzero(rows["step"]==0)
    require(idx[0]==0, "missing initial anchor")
    seq = [int(rows[0]["first"])]
    offsets = []
    for pos, end in zip(idx, np.r_[idx[1:], len(rows)]):
        b = rows[pos:end]
        n = int(b["accepted"][0])
        require(0 <= n <= 5 and len(b)==min(n+1,5) and
                np.array_equal(b["step"],np.arange(len(b))) and int(b["first"][0])==seq[-1] and
                b["base"][0] == rows["base"][0]+len(seq)-1, "broken block alignment")
        offsets.append(len(seq))
        seq.extend(int(x) for x in b["proposal"][:n])
        seq.append(int(b["final"][0]))
    keep = np.flatnonzero(np.array(offsets)+6<=len(seq))
    require(len(keep)>0, "no complete reference continuation")
    futures = np.asarray([seq[offsets[i]:offsets[i]+5] for i in keep], dtype=np.int64)
    return keep, futures, len(seq)


def prefix_lengths(ranks, sizes):
    require(ranks.ndim==2 and ranks.shape[1]==5 and len(ranks)>0 and
            ranks.dtype.kind in "iu" and (ranks>0).all(), "invalid one-based rank")
    require(len(sizes)>0 and all(0<n<=32768 for n in sizes) and
            all(a<b for a,b in zip(sizes,sizes[1:])), "invalid support tiers")
    lengths = np.stack([1+(ranks<=k).cumprod(axis=1).sum(axis=1) for k in sizes])
    require((np.diff(lengths,axis=0)>=0).all(), "non-nested supports")
    return lengths


def summary(rows, ranks, target_ranks, sizes=(16,64,256,32768)):
    keep, future, tokens = continuations(rows)
    blocks = rows[rows["step"]==0]
    require(ranks.shape==(len(keep),5) and target_ranks.shape==rows["target_probs"].shape and
            (target_ranks>0).all(), "incorrect support shapes")
    lengths = prefix_lengths(ranks,sizes)
    original = 1 + blocks["accepted"][keep]
    first = rows["step"]==0
    sets = {}
    for n, v in zip(sizes,lengths):
        cov = (rows["target_probs"]*(target_ranks<=n)).sum(1)
        sets[str(n)] = dict(reached_mass=float(cov.mean()), first_mass=float(cov[first].mean()),
                            future_yield=float(v.mean()), counts=np.bincount(v,minlength=7)[1:].tolist(),
                            future_slot_coverage=(ranks<=n).mean(0).tolist())
    return dict(task=int(rows["task"][0]), blocks=len(blocks), retained=len(keep), delivered=tokens,
                reached=len(rows), baseline=float(original.mean()), supports=sets)
