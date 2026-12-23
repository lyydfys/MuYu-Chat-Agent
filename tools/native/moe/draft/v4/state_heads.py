"""Training-time read-only views of Qwen4's own two HC mixers and output head.

The vocabulary samples come from the audited training set. The frozen matrices
are never included in the checkpoint or the exported state correction.
"""
from __future__ import annotations

from pathlib import Path
import struct

import numpy as np
import torch
from torch.nn import functional as F

from state_adapter import normalized
from target_tables import TABLES, GGUF_LOCAL, gguf, table
from verify_target import validate_receipt, number, skip, string, ROOT, TARGET_FILES, digest

AUX = {
    "blk.40.nextn.hc_head_norm.weight": ([8192], "F32"),
    "blk.40.nextn.hc_head_down.weight": ([8192, 256], "Q4_K"),
    "blk.40.nextn.hc_head_up.weight": ([256, 8192], "Q4_K"),
}
LAYER = {
    "nextn.eh_proj": [4096, 2048],
    "nextn.enorm": [2048],
    "nextn.hnorm": [8192],
    "attn_q": [2048, 8192],
    "attn_q_norm": [256],
    "attn_k": [2048, 512],
    "attn_k_norm": [256],
    "attn_v": [2048, 512],
    "attn_output": [4096, 2048],
    "ffn_down_shexp": [512, 2048],
    "ffn_gate_shexp": [2048, 512],
    "ffn_up_shexp": [2048, 512],
    "ffn_gate_inp_shexp": [2048],
    "ffn_gate_inp": [2048, 256],
    "ffn_down_exps": [512, 2048, 256],
    "ffn_gate_exps": [2048, 512, 256],
    "ffn_up_exps": [2048, 512, 256],
}
for sublayer in ("attn", "ffn"):
    LAYER[f"hc_{sublayer}_down_inject"] = [8192, 260]
    LAYER[f"hc_{sublayer}_up"] = [256, 8192]
    LAYER[f"hc_{sublayer}_norm"] = [8192]


def index(path):
    """Bound offsets to authenticated tensor names, types and extents."""
    if not Path(gguf.__file__).resolve().is_relative_to(GGUF_LOCAL.resolve()):
        raise ValueError("expected the project GGUF reader")
    tensors = {**TABLES, **AUX}
    for name, dims in LAYER.items():
        kind = "F32" if len(dims) == 1 or name == "ffn_gate_inp" else "Q4_K"
        tensors[f"blk.40.{name}.weight"] = (dims, kind)
    entries = {}
    with path.open("rb") as stream:
        magic, version, n, metadata = struct.unpack("<4sIQQ", stream.read(24))
        if magic != b"GGUF" or version != 3 or not 0 < n < 65536 or not 0 < metadata < 65536:
            raise ValueError("header")
        alignment = 32
        for _ in range(metadata):
            name = string(stream).decode()
            kind = number(stream, "<I")
            if name == "general.alignment" and kind == 4:
                alignment = number(stream, "<I")
            else:
                skip(stream, kind)
        if alignment not in (16, 32, 64, 128, 256, 4096):
            raise ValueError("unexpected alignment")
        for _ in range(n):
            name = string(stream).decode()
            rank = number(stream, "<I")
            if not 1 <= rank <= 4:
                raise ValueError("tensor rank")
            dims = [number(stream, "<Q") for _ in range(rank)]
            typ, offset = struct.unpack("<IQ", stream.read(12))
            if name in tensors:
                quant = gguf.GGMLQuantizationType(typ)
                if (name in entries or tensors[name] != (dims, quant.name)
                        or offset % alignment or dims[0] % gguf.GGML_QUANT_SIZES[quant][0]):
                    raise ValueError("GGUF tensor " + name)
                entries[name] = (dims, quant, offset)
        start = (stream.tell() + alignment-1) // alignment * alignment
    if set(tensors) != set(entries):
        raise ValueError("missing target tensors")
    for dims, quant, offset in entries.values():
        block, size = gguf.GGML_QUANT_SIZES[quant]
        if start+offset+int(np.prod(dims))//block*size > path.stat().st_size:
            raise ValueError("tensor out of file")
    return {k: (dims, kind, offset+start) for k, (dims, kind, offset) in entries.items()}


class Frozen:
    """Stateless target references excluded from nn.Module registration."""
    def __init__(self, device):
        self.identity = validate_receipt(ROOT / "verified-target.json")
        self.path = Path(TARGET_FILES[0]["path"])
        self.index = index(self.path)
        self.device = device
        self.reader = digest(Path(gguf.__file__).resolve().with_name("quants.py"))

    def get(self, name, ids=None, dtype=torch.float32):
        spec = self.index[name]
        if len(spec[0]) > 2:
            raise ValueError("use explicit expert order")
        raw = table(self.path, spec, ids)
        tensor = torch.from_numpy(raw).to(device=self.device, dtype=dtype)
        return tensor.squeeze(0) if len(spec[0]) == 1 else tensor

    def expert_matrix(self, name):
        shape, kind, offset = self.index["blk.40." + name + ".weight"]
        if len(shape) != 3 or shape[-1] != 256:
            raise ValueError("expert shape")
        n, m, count = shape
        block, size = gguf.GGML_QUANT_SIZES[kind]
        stride = n*m//block*size
        result = torch.empty((count, m, n), device=self.device, dtype=torch.float16)
        for start in range(0, count, 4):
            data = table(self.path, ([n, m*4], kind, offset+stride*start))
            result[start:start+4].copy_(torch.from_numpy(data.reshape(4, m, n)))
        return result


class Mixer:
    def __init__(self, source, prefix):
        self.norm = source.get(prefix + "_norm.weight").view(4, 2048)
        self.down = source.get(prefix + "_down.weight")
        self.up = source.get(prefix + "_up.weight")

    def __call__(self, hidden):
        groups = normalized(hidden) * self.norm
        down = F.linear(groups.flatten(-2), self.down) * .25
        gate = F.linear(F.silu(down), self.up).unflatten(-1, (4, 2048))
        return (groups * gate.sigmoid()).mean(-2)


class Heads:
    def __init__(self, source, ids):
        if (not 32 <= len(ids) <= 65536 or ids.ndim != 1 or not np.all(np.diff(ids) > 0)
                or ids.min() < 0 or ids.max() >= 248320):
            raise ValueError("training vocabulary")
        self.main = Mixer(source, "output_hc")
        self.mtp = Mixer(source, "blk.40.nextn.hc_head")
        self.output = source.get("output.weight", ids)
        self.ids = torch.as_tensor(ids, device=source.device, dtype=torch.long)
        self.mapping = torch.full((248320,), -1, device=source.device, dtype=torch.long)
        self.mapping[self.ids] = torch.arange(len(ids), device=source.device)

    def logits(self, states, which):
        if which not in ("main", "mtp"):
            raise ValueError("unknown head")
        vectors = self.main(states) if which == "main" else self.mtp(states)
        return F.linear(vectors, self.output)

    def q(self, states):
        # Proposal sampler uses temperature and 10 candidates only.
        values, local = self.logits(states, "mtp").topk(10, dim=-1)
        return self.ids[local], torch.softmax(values/.6, -1)


def check_target(source):
    if (validate_receipt(ROOT / "verified-target.json") != source.identity
            or digest(Path(gguf.__file__).resolve().with_name("quants.py")) != source.reader):
        raise ValueError("target or GGUF reader drift")
