"""Apply an MCAQ overlay to writable CPU projection outputs for offline ablation."""
from collections import defaultdict

import numpy as np

from overlay import PROJECTIONS, SHAPES


class BaseControl:
    """Re-evaluate the same expert coordinates with FP32 matmul on base Q2_K weights."""

    def __init__(self, reader, first_shard):
        from gguf import GGUFReader, GGMLQuantizationType
        self.entries = frozenset(reader.entries)
        tensors = {t.name: t for t in GGUFReader(first_shard).tensors}
        self.layers = {}
        for layer in {layer for layer, _ in self.entries}:
            items = [tensors[f"blk.{layer}.ffn_{part}_exps.weight"] for part in PROJECTIONS]
            for item, shape in zip(items, SHAPES):
                if (tuple(item.shape) != (*shape[::-1], 256)
                        or item.tensor_type != GGMLQuantizationType.Q2_K):
                    raise ValueError("Expected Q2_K base experts")
            self.layers[layer] = items

    def read(self, layer, expert):
        from gguf import quants
        if (layer, expert) not in self.entries:
            return None
        return [quants.dequantize(item.data[expert], item.tensor_type)
                for item in self.layers[layer]]


class CPUOverlay:
    """A single CPU eval session. The caller owns the Reader and CPU tensor views."""

    def __init__(self, reader, cache_bytes=128 << 20):
        from collections import OrderedDict
        self.reader = reader
        self.cache = OrderedDict()
        self.capacity = cache_bytes // (3 * 2048 * 512 * 4)
        self.selected = defaultdict(list)
        if reader is not None:
            for layer, e in reader.entries:
                self.selected[layer].append(e)
        self.rows = np.zeros((40, 3), dtype=np.int64)
        self.hits = np.zeros_like(self.rows)

    def project(self, layer, kind, inputs, ids, out):
        """After MUL_MAT_ID. Each array includes the token axis, then expert slot."""
        part = PROJECTIONS.index(kind)
        rows, cols = SHAPES[part]
        if (not 0 <= layer < 40 or ids.ndim != 2 or ids.shape[1] != 8
                or ids.dtype != np.int32 or np.any(ids < 0) or np.any(ids >= 256)
                or inputs.shape != (len(ids), 8 if part == 2 else 1, cols)
                or inputs.dtype != np.float32 or out.dtype != np.float32
                or out.shape != (len(ids), 8, rows) or not out.flags.writeable):
            raise ValueError("Unexpected FFN view")
        self.rows[layer, part] += len(ids)
        for e in self.selected[layer]:
            tok, slot = np.nonzero(ids == e)
            if not len(tok):
                continue
            key = layer, e
            matrices = self.cache.pop(key, None)
            if matrices is None:
                matrices = self.reader.read(*key)
            if self.capacity > 0:
                self.cache[key] = matrices
                if len(self.cache) > self.capacity:
                    self.cache.popitem(last=False)
            data = inputs[tok, slot if part == 2 else 0]
            result = data @ matrices[part].T
            if not np.isfinite(result).all():
                raise ValueError("Nonfinite FFN projection")
            out[tok, slot] = result
            self.hits[layer, part] += len(tok)

    def finish(self, tokens):
        if (tokens <= 0 or not np.all(self.rows == tokens)
                or not np.all(self.hits == self.hits[:, :1])
                or (self.reader is not None and not self.hits.any())):
            raise ValueError("Incomplete or inactive overlay evaluation")
        return int(self.hits[:, 0].sum())
