"""Local RadixArk DFlash2 import and inference against the verified HEXQ2K teacher."""
from pathlib import Path
import json
import sys

import numpy as np
from safetensors import safe_open
import torch
import torch.nn.functional as F

HERE = Path(__file__).resolve().parent
sys.path[:0] = [str(HERE.parent / "v4"), str(HERE.parent)]
from backbone_model import Backbone
from capture_teacher import ROOT, TARGET_FILES, digest
from dataset import Corpus, read_json
from make_config import recipe
from target_tables import index_tables, table, gguf
from verify_target import validate_receipt

PARENT = ROOT.parent / "exp15-radix-dflash2/data/radixark"
BF16 = PARENT / "model.safetensors"
Q8 = PARENT.parent / "radixark-qwen4-dflash2-q8_0.gguf"
POOL = ROOT.parent / "exp18-v4-attn-mix-20261219/full/attn_mix.json"
RUNS = ROOT.parent / "exp25-radix-tune"
BF16_SHA = "50dd263ecee4e8e8ec26c1a7c3d3b9630450305483c35cad2f4b60cb7ad3dc9d"
Q8_SHA = "e738c27675318a72ce83ff8d38b0bd73cc4c59fd3c7d331533b09c4a84827384"
CONFIG_SHA = "62812584d0cb5a1824a8141d7996cd546a97df952fe785a8e6e0c07e96a0801f"
POOL_SHA = "20c5086054319086a774118cd4919f085a043475b8190a732f7a64b8ce495671"
MASK, VOCAB, WIDTH, TOP, TEMP = 248077, 248320, 5, 16, 0.6


def save_json(path, data):
    encoded = json.dumps(data, ensure_ascii=False, indent=2, allow_nan=False)
    with path.open("x", encoding="utf8") as f:
        f.write(encoded + "\n")


def require_hash(path, sha):
    if not path.is_file() or digest(path) != sha:
        raise ValueError(f"unexpected or missing file {path}")


def corpus():
    require_hash(POOL, POOL_SHA)
    return Corpus(POOL, recipe("rank", "attn_mix")).splits


def names():
    keys = {"fc.weight": ("fc.weight", "fc.weight"),
            "ctx_norm": ("hidden_norm.weight", "enc.output_norm.weight"),
            "output_norm": ("norm.weight", "output_norm.weight"),
            "gate": ("candidate_selector.hidden_projection.weight", "selector_hidden.weight"),
            "pred": ("candidate_selector.predecessor_codebook", "selector_predecessor.weight"),
            "succ": ("candidate_selector.successor_codebook", "selector_successor.weight")}
    suffix = {"attn_norm": "input_layernorm.weight", "ffn_norm": "post_attention_layernorm.weight",
              "attn_q_norm": "self_attn.q_norm.weight", "attn_k_norm": "self_attn.k_norm.weight",
              "attn_q": "self_attn.q_proj.weight", "attn_k": "self_attn.k_proj.weight",
              "attn_v": "self_attn.v_proj.weight", "attn_output": "self_attn.o_proj.weight",
              "ffn_gate": "mlp.gate_proj.weight", "ffn_up": "mlp.up_proj.weight",
              "ffn_down": "mlp.down_proj.weight"}
    for hf, key in (("attention_conv", "attn"), ("mlp_conv", "ffn")):
        suffix[key + "_conv_base"] = hf + ".base_kernel"
        suffix[key + "_conv_proj"] = hf + ".kernel_projection.weight"
    for i in range(5):
        for key, val in suffix.items():
            gg = f"blk.{i}." + key + ("" if key.endswith("_base") else ".weight")
            keys[f"blocks.{i}.params." + key] = (f"layers.{i}." + val, gg)
    return keys


def read_tensors(path=BF16, device="cuda", selector_only=False, sha=None):
    require_hash(PARENT / "config.json", CONFIG_SHA)
    state = {}
    keys = names()
    if path == BF16:
        require_hash(path, BF16_SHA)
        with safe_open(path, framework="pt", device="cpu") as src:
            if set(src.keys()) != {hf for hf, _ in keys.values()}:
                raise ValueError("incorrect RadixArk state")
            for key, (hf, _) in keys.items():
                if not selector_only or key in ("gate", "pred", "succ"):
                    state[key] = src.get_tensor(hf).to(device)
    else:
        require_hash(path, Q8_SHA if path == Q8 else sha)
        reader = gguf.GGUFReader(str(path))
        src = {t.name: t for t in reader.tensors}
        if set(src) != {gg for _, gg in keys.values()}:
            raise ValueError("incorrect Q8 layout")
        for key, (_, gg) in keys.items():
            if not selector_only or key in ("gate", "pred", "succ"):
                w = src[gg]
                values = gguf.dequantize(w.data, w.tensor_type)
                state[key] = torch.tensor(values, dtype=torch.bfloat16, device=device)
    selector = {k: state.pop(k) for k in ("gate", "pred", "succ")}
    for key, shape in (("gate", (256, 2048)), ("pred", (VOCAB, 256)), ("succ", (VOCAB, 256))):
        if selector[key].shape != shape:
            raise ValueError("bad selector")
    if selector_only:
        return selector
    with torch.device("meta"):
        net = Backbone()
    net.load_state_dict(state, strict=True, assign=True)
    net.eval().requires_grad_(False)
    return net, selector


def lexical(tasks, device="cuda"):
    validate_receipt(ROOT / "verified-target.json")
    path = Path(TARGET_FILES[0]["path"])
    desc = index_tables(path)
    tokens = np.unique(np.concatenate([t.chosen for t in tasks] + [np.array([MASK])]))
    ids = torch.full((VOCAB,), -1, dtype=torch.long, device=device)
    ids[tokens] = torch.arange(len(tokens), device=device)
    emb = torch.tensor(table(path, desc["token_embd.weight"], tokens), device=device, dtype=torch.bfloat16)
    head = torch.empty((VOCAB, 2048), dtype=emb.dtype, device=device)
    for i in range(0, VOCAB, 4096):
        values = table(path, desc["output.weight"], np.arange(i, min(i + 4096, VOCAB)))
        head[i:i + len(values)].copy_(torch.from_numpy(values))
    return ids, emb, head


def noise(ids, emb, anchors, width=WIDTH):
    rows = ids[anchors]
    if (rows < 0).any() or ids[MASK] < 0:
        raise ValueError("unknown anchor")
    block = ids[MASK].expand(len(anchors), width + 1).clone()
    block[:, 0] = rows
    return emb[block]


def scores(hidden, unary, previous, candidates, selector):
    gate = F.linear(hidden.float(), selector["gate"].float())
    condition = selector["pred"][previous].float() * gate
    successor = selector["succ"][candidates].float()
    return unary.float() + (condition.unsqueeze(-2) * successor).sum(-1)


def targets(task, origins, candidates):
    """Only for the conditional loss. No labels enter the transformer."""
    device = candidates.device
    step = origins[:, None] + torch.arange(1, candidates.shape[1] + 1, device=device)
    chosen = torch.as_tensor(task.chosen, device=device, dtype=torch.long)
    valid = step < len(chosen)
    step = step.clamp_max(len(chosen) - 1)
    ids = torch.as_tensor(task.ids, device=device)[step]
    p = torch.as_tensor(task.probs, device=device)[step]
    observed = chosen[step]
    truth = (p * (ids == observed.unsqueeze(-1))).sum(-1)
    mass = ((ids.unsqueeze(-2) == candidates.unsqueeze(-1)) * p.unsqueeze(-2)).sum(-1)
    if (truth[valid] <= 0).any():
        raise ValueError("observed token missing from teacher")
    return dict(previous=chosen[step-1], mass=mass * valid.unsqueeze(-1), observed=observed,
                truth=truth, valid=valid)


def delivery(q, data):
    from draft_renewal import evaluate
    hit = data["candidates"] == data["observed"].unsqueeze(-1)
    accepted = ((q * hit).sum(-1) / data["truth"]).clamp_max(1.) * data["valid"]
    n = len(q)
    a = accepted.detach().double().cpu().numpy()
    return n / evaluate(a).cost, a
