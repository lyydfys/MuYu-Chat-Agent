"""Measure proposals against the full target support at recorded prefixes.

If the candidate list changes, an old predecessor may itself become
unreachable. Conditional rows are diagnostic. The first row of each block
does not depend on that assumption.
"""
import numpy as np
import torch
import torch.nn.functional as F

from calibrate import require, TEMP


def proposal_overlap(local, scores, mapping, target_ids, target_probs):
    require(local.shape == scores.shape and local.ndim == 2 and
            target_ids.shape == target_probs.shape and len(target_ids) == len(local),
            "unaligned candidate rows")
    ids = mapping[local]
    weights = torch.softmax(scores.float() / TEMP, dim=1)
    target = ((ids[:, :, None] == target_ids[:, None]) *
              target_probs[:, None]).sum(dim=-1)
    return torch.minimum(weights, target).sum(-1), target.sum(-1)


class Heads:
    def __init__(self, weights):
        self.head = weights.tensor("output.weight") * weights.scale
        self.gate = weights.tensor("selector_hidden.weight")
        self.mapping = torch.tensor(weights.mapping.astype(np.int64), device=self.head.device)
        self.inverse = torch.tensor(weights.local, device=self.head.device)
        self.succ = weights.tensor("selector_successor.weight", weights.mapping)
        self.weights = weights

    def sample(self, task):
        x = Example(task, self.head.device)
        x.prev = self.weights.tensor("selector_predecessor.weight", task.rows["pred"].copy())
        return x

    @torch.no_grad()
    def folded(self, recover):
        return self.head @ recover.T, self.gate @ recover.T

    @torch.no_grad()
    def score(self, item, h, projected=None):
        head, gate = projected or (self.head, self.gate)
        row = h[item.blocks, item.steps+1]
        unary, local = F.linear(row.float(), head).topk(16, dim=1)
        pair = item.prev * F.linear(row.float(), gate)
        logits = unary + torch.einsum("nr,nkr->nk", pair, self.succ[local])
        overlap, coverage = proposal_overlap(local, logits, self.mapping, item.ids, item.probs)
        require(bool(torch.isfinite(overlap).all()), "nonfinite overlap")
        return item.summary(overlap, coverage)


class Example:
    def __init__(self, task, device):
        def tensor(values):
            return torch.from_numpy(np.array(values, copy=True)).to(device)
        self.x = tensor(task.noise)
        self.ctx = tensor(task.context)
        self.pos = tensor(task.starts).long()
        self.out = tensor(task.outputs)
        self.blocks = tensor(task.row_block).long()
        self.steps = tensor(task.rows["step"]).long()
        self.ids = tensor(task.rows["target_ids"]).long()
        self.probs = tensor(task.rows["target_probs"])
        self.original = tensor(task.rows["p"])
        self.q = tensor(task.rows["q"])
        self.prev = None
        self.task = task.id

    def summary(self, overlaps, coverage):
        return dict(rows=len(overlaps), blocks=len(self.x), task=self.task,
                    overlap=float(overlaps.mean()), coverage=float(coverage.mean()),
                    first=float(overlaps[self.steps == 0].mean()))

    def reference(self):
        return self.summary(torch.minimum(self.original, self.q).sum(-1),
                            self.original.sum(-1))

    def apply(self, net, batch=16):
        return torch.cat([net(self.x[i:i+batch], self.ctx, self.pos[i:i+batch])
                          for i in range(0, len(self.x), batch)])


def quantize(x, bits=4):
    """GGUF reference pack and unpack, leaving the source tensor unchanged."""
    import gguf
    require(bits in (4, 8) and x.ndim == 2 and x.shape[1] % 32 == 0,
            "invalid row quantization")
    qt = gguf.GGMLQuantizationType
    kind = qt.Q4_0 if bits == 4 else qt.Q8_0
    decoded = torch.empty_like(x)
    count = 0
    for start in range(0, len(x), 1024):
        sl = slice(start, start+1024)
        value = x[sl].detach().cpu().contiguous().float().numpy()
        raw = gguf.quantize(value, kind)
        count += raw.nbytes
        decoded[sl].copy_(torch.from_numpy(gguf.dequantize(raw, kind)))
    require(bool(torch.isfinite(decoded).all()), "quantization overflow")
    return decoded, count
