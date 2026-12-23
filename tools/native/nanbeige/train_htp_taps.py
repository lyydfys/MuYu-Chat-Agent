"""Train a low-rank next-token retrieval head from single-step Nanbeige HTP traces."""
import argparse
import json
import re
from pathlib import Path

import torch
import torch.nn.functional as F
import numpy as np
from safetensors.torch import save_file

from fit_htp_lattice import read_split

DIM = 3072
VOCAB = 166144


def read_taps(root, source, key):
    tasks = []
    for i, line in enumerate((source / (key+'.in')).read_text().splitlines()):
        n, limit, *prompt = map(int, line.split())
        if len(prompt) != n:
            raise ValueError("invalid prompt")
        tasks.append((str(i), prompt, limit))
    raw = (root / ('replay-'+key+'.log')).read_text(errors='replace')
    if 'NBHTP layers=44 vocabulary=166144' not in raw or 'using device HTP0' not in raw:
        raise ValueError('missing HTP confirmation')
    refs = (root / (key+'.ref')).read_text().splitlines()
    rows = re.findall(r'^REPLAY_LOGITS (\d+) \S+ \S+ (.+)', raw, re.M)
    path = root / ('replay-'+key+'.f32')
    if path.stat().st_size % (8*DIM):
        raise ValueError('partial tap')
    states = np.fromfile(path, dtype='<f4').reshape(-1, 2, DIM)
    if not np.isfinite(states).all() or np.any(np.linalg.norm(states, axis=-1) == 0):
        raise ValueError("invalid hidden state")
    x, token, target, candidates = [], [], [], []
    offset = 0
    agree = 0
    for task, ref, (n_prompt, predicted), (lattice, ids) in zip(
            tasks, refs, rows, read_split(source, key), strict=True):
        size, *tokens = map(int, ref.split())
        if tokens != ids or size != len(ids) or int(n_prompt) != len(task[1]):
            raise ValueError(f"teacher divergence at {key}/{task[0]}")
        agree += sum(a == b for a, b in zip(ids, map(int, predicted.split()), strict=True))
        n = len(lattice)
        # The last decision at a truncated limit has no lattice in the teacher.
        x.append(states[offset:offset+n])
        offset += len(ids)-1
        token.extend(ids[:n])
        target.extend(ids[1:n+1])
        ranks = np.argsort(-lattice[:, 0, 16:32], axis=1, kind='stable')
        candidates.append(np.take_along_axis(lattice[:, 0, :16], ranks, axis=1).astype('int64'))
    if offset != len(states) or sum(map(len, x)) != len(token):
        raise ValueError("hidden state count")
    print(key, 'forced agreement', agree, '/', offset+len(tasks), flush=True)
    return tuple(torch.as_tensor(a) for a in
                 (np.concatenate(x), token, target, np.concatenate(candidates)))


def features(data, emb, mode):
    states, pending, _, _ = data
    blocks = [emb[pending]]
    for i in mode:
        blocks.append(F.normalize(states[:, int(i)], dim=1))
    return torch.cat(blocks, dim=1)


def solve(x, y, regularizer):
    # Dual ridge regression avoids a dense 9216 x 166144 classifier.
    center = x.mean(0)
    u = x-center
    gram = u @ u.T
    gram.diagonal().add_(regularizer)
    alpha = torch.linalg.solve(gram, y)
    return center, u, alpha


def score(head, x, emb, data, train_labels=None):
    center, u, alpha = head
    z = F.normalize(((x-center) @ u.T) @ alpha, dim=1)
    # Compare with the entire vocabulary in chunks, including unseen tokens.
    best = (z @ emb.T).topk(16).indices
    target, draft = data[2], data[3]
    match = best == target[:, None]
    base = draft == target[:, None]
    # Keep 12 draft entries, then fill the remaining slots without duplicates.
    novel = ~(best[:, :, None] == draft[:, None, :12]).any(2)
    combined = base[:, :12].any(1) | (match & novel & (novel.cumsum(1) <= 4)).any(1)
    metrics = dict(n=len(x), top1=int(match[:, 0].sum()), top16=int(match.any(1).sum()),
                draft1=int(base[:, 0].sum()),
                draft16=int(base.any(1).sum()),
                combined16=int(combined.sum()),
                extra=int((match.any(1) & ~base.any(1)).sum()))
    if train_labels is not None:
        seen = torch.isin(target, train_labels)
        metrics.update(seen=int(seen.sum()), seen16=int((match.any(1) & seen).sum()),
                       draft_seen16=int((base.any(1) & seen).sum()))
    return metrics


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('root', type=Path)
    parser.add_argument('source', type=Path)
    parser.add_argument('embedding', type=Path)
    args = parser.parse_args()
    torch.set_float32_matmul_precision('highest')
    if args.embedding.stat().st_size != VOCAB*DIM:
        raise ValueError("embedding shape")
    table = np.memmap(args.embedding, mode='c', dtype='u1', shape=(VOCAB, DIM))
    emb = torch.empty(VOCAB, DIM, device='cuda')
    for i in range(0, VOCAB, 8192):
        emb[i:i+8192] = F.normalize(torch.as_tensor(table[i:i+8192], device='cuda').float()-128, dim=1)
    train, dev, test = [tuple(v.cuda() for v in read_taps(args.root, args.source, key))
                        for key in ('train','dev','test')]
    print(torch.cuda.get_device_name(), flush=True)
    results = {}
    for mode in ('', '0', '1', '01'):
        x, valid = features(train, emb, mode), features(dev, emb, mode)
        trials = []
        for reg in (0.1, 1., 10.):
            head = solve(x, emb[train[2]], reg)
            metrics = score(head, valid, emb, dev)
            trials.append((metrics['top16'], metrics['top1'], reg))
        reg = max(trials)[2]
        head = solve(x, emb[train[2]], reg)
        name = 'pending'+''.join(('_22','_43')[int(i)] for i in mode)
        results[name] = dict(reg=reg, dev=score(head, valid, emb, dev, train[2]),
                             test=score(head, features(test, emb, mode), emb, test, train[2]))
        print(name, results[name], flush=True)
        save_file(dict(zip(('center','basis','alpha'), [v.contiguous().cpu() for v in head])),
                  str(args.root/(name+'.safetensors')))
    print('peak bytes', torch.cuda.max_memory_allocated())
    (args.root/'scores.json').write_text(json.dumps(results, indent=2), encoding='utf8')


if __name__ == '__main__':
    main()

