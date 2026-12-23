"""Calibrate DFlash tree probabilities against greedy HTP teacher decisions."""
import argparse
import heapq
import json
from pathlib import Path

import numpy as np
from scipy.optimize import minimize
from scipy.special import logsumexp

from htp_zh import audit

DEPTH, K, EOS = 7, 16, 166101
ROW = K + K*K


def read_split(folder, key):
    tasks = []
    for i, line in enumerate((folder / (key+'.in')).read_text().splitlines()):
        n, cap, *ids = map(int, line.split())
        if n != len(ids):
            raise ValueError("prompt length")
        tasks.append((str(i), ids, cap))
    results = audit(tasks, (folder / (key+'.log')).read_text(errors='replace'))
    path = folder / (key+'.f32')
    if path.stat().st_size % (4*ROW*DEPTH):
        raise ValueError("partial lattice")
    data = np.fromfile(path, '<f4').reshape(-1, DEPTH, ROW)
    ids = data[:, :, :K]
    if not np.isfinite(data).all() or not ((ids >= 0) & (ids < 166144) & (ids == np.floor(ids))).all():
        raise ValueError("invalid lattice")
    offset, cases = 0, []
    for result, (_, _, cap) in zip(results, tasks, strict=True):
        tokens = result['ids']
        size = min(len(tokens)-1, cap-2)
        cases.append((data[offset:offset+size], tokens))
        offset += size
    if offset != len(data):
        raise ValueError("trace and teacher length differ")
    return cases


def labels(cases):
    # Conditional scores are indexed by the previous true candidate's rank.
    # Once a target falls outside top K no deeper path is reachable.
    rows = []
    for data, tokens in cases:
        for i, lattice in enumerate(data):
            parent = 0
            for d, token in enumerate(tokens[i+1:i+1+DEPTH]):
                row = lattice[d]
                ranks = np.flatnonzero(row[:K] == token)
                scores = row[K+K*parent:K+K*(parent+1)]
                parent = int(ranks[0]) if len(ranks) else K
                rows.append((d, scores, parent))
                if parent == K:
                    break
    if not rows:
        raise ValueError("empty teacher")
    return tuple(np.asarray(a) for a in zip(*rows))


def fit(batch):
    d, x, y = batch
    coeff = np.ones(DEPTH)
    penalty = np.zeros(DEPTH)
    for i in range(DEPTH):
        mask = (d == i) & (y < K)
        if not mask.any():
            continue
        s, target = x[mask].astype(float), y[mask]
        def loss(w):
            z = s*w[0]
            return (logsumexp(z, axis=1)-z[np.arange(len(z)), target]).sum() + 3*(w[0]-1)**2
        result = minimize(loss, [1.], bounds=[(.25, 3.)], method='L-BFGS-B')
        if not result.success:
            raise ValueError(result.message)
        coeff[i] = result.x[0]
        # Reserve probability for transitions missing from the selector.
        penalty[i] = -np.log((mask.sum()+1)/((d == i).sum()+2))
    return coeff, penalty


def delivery(lattice, future, coeff, penalty):
    queue, selected = [], set()
    path, parent, cost = (), 0, 0.
    for _ in range(DEPTH):
        depth = len(path)
        if depth < DEPTH and (not path or path[-1] != EOS):
            row = lattice[depth]
            z = row[K+K*parent:K+K*(parent+1)].astype(float)*coeff[depth]
            costs = cost + logsumexp(z) - z + penalty[depth]
            for rank in range(K):
                heapq.heappush(queue, (costs[rank], path+(int(row[rank]),), rank))
        if not queue:
            break
        cost, path, parent = heapq.heappop(queue)
        selected.add(path)
    return min(len(future), 1+sum(tuple(future[:j]) in selected
                                  for j in range(1, min(len(future), DEPTH)+1)))


def best_rounds(limits):
    """Fewest rounds if every tree can include the exact reachable future."""
    costs = [0]*(len(limits)+1)
    for i in reversed(range(len(limits))):
        costs[i] = 1 + min(costs[i+1:i+1+limits[i]])
    return costs[0]


def evaluate(cases, params):
    d, x, y = labels(cases)
    # First decision, before any candidate choice changes the path.
    first = d == 0
    lengths, rounds, total, ceiling = [], 0, 0, []
    oracle_rounds = 0
    for data, tokens in cases:
        steps = []
        limits = []
        for i, lattice in enumerate(data):
            future = tokens[i+1:]
            steps.append(delivery(lattice, future, *params))
            possible = 1
            for row, token in zip(lattice, future):
                if token not in row[:K]:
                    break
                possible += 1
            limits.append(min(possible, len(future)))
        ceiling.extend(limits)
        oracle_rounds += best_rounds(limits+[1]*(len(tokens)-1-len(limits)))
        lengths.extend(steps)
        pos = 0
        while pos < len(tokens)-1:
            pos += steps[pos] if pos < len(steps) else 1
            rounds += 1
        total += pos
    return dict(samples=len(lengths), top1=float(np.mean(x[first].argmax(1)==y[first])),
                top16=float(np.mean(y[first]<K)), mean=float(np.mean(lengths)),
                oracle_mean=float(np.mean(ceiling)), oracle_delivery=total/oracle_rounds,
                simulated=total/rounds)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('folder', type=Path)
    parser.add_argument('--test', action='store_true')
    p = parser.parse_args()
    cases = {k: read_split(p.folder, k) for k in ('train', 'dev')}
    base = np.ones(DEPTH), np.zeros(DEPTH)
    model = fit(labels(cases['train']))
    if p.test:
        cases['test'] = read_split(p.folder, 'test')
    result = {key: {'base': evaluate(data, base), 'fit': evaluate(data, model)}
              for key, data in cases.items()}
    print(json.dumps(result, indent=2))
    np.savetxt(p.folder/'calibration.txt', np.stack(model).T, fmt='%.9g')


if __name__ == '__main__':
    main()

