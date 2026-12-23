"""Load the frozen GGUF matrices for a training-only forward reference."""
import numpy as np
import torch

from calibrate import digest, require
import reranker
from backbone_model import Backbone


class CodeWeights:
    def __init__(self, path, device):
        import gguf
        require(digest(path) == reranker.BASE, "expected unmodified Code v2")
        model = gguf.GGUFReader(path)
        self.device = device
        self.v = {t.name: t for t in model.tensors}
        self.scale = float(model.get_field("dflash.logit_scale").contents())
        require(model.get_field("dflash.attention.causal").contents() and
                model.get_field("dflash.attention.sliding_window").contents() == 2048 and
                model.get_field("dflash.block_size").contents() == 8 and
                model.get_field("dflash.rope.freq_base").contents() == 10000000.,
                "incompatible Code v2 attention settings")
        self.mapping = self.v["d2t"].data.copy()
        require(len(self.mapping) == 32768 and len(np.unique(self.mapping)) == 32768 and
                self.mapping.min() >= 0 and self.mapping.max() < 248320, "invalid target mapping")
        self.local = np.full(248320, -1, dtype=np.int64)
        self.local[self.mapping] = np.arange(32768)

    def tensor(self, name, take=None):
        import gguf
        t = self.v[name]
        data = t.data if take is None else t.data[take]
        raw = gguf.dequantize(data, t.tensor_type)
        require(np.all(np.isfinite(raw)), "bad " + name)
        return torch.from_numpy(raw.copy() if not raw.flags.writeable else raw).to(self.device)

    @torch.no_grad()
    def backbone(self):
        with torch.device("meta"):
            full = Backbone()
        full.to_empty(device=self.device)
        full.fc.weight.copy_(self.tensor("fc.weight"))
        full.ctx_norm.copy_(self.tensor("enc.output_norm.weight"))
        full.output_norm.copy_(self.tensor("output_norm.weight"))
        for idx, layer in enumerate(full.blocks):
            for name, dest in layer.params.items():
                suffix = "" if name.endswith("_base") else ".weight"
                value = self.tensor(f"blk.{idx}.{name}{suffix}")
                require(value.shape == dest.shape, "wrong weight shape " + name)
                dest.copy_(value)
        return full.eval().requires_grad_(False)
