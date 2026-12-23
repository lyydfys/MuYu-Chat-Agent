"""Independent, non-fused NumPy decoder for checking exported layer outputs."""
from pathlib import Path
import sys

import numpy as np

from decoder import Checkpoint


def rotate(x, cos, sin):
    lo, hi = np.split(x, 2, axis=-1)
    return x*cos + np.concatenate((-hi,lo), axis=-1)*sin


def norm(x, weight):
    return x / np.sqrt(np.mean(x*x, axis=-1, keepdims=True) + 1e-5) * weight


def evaluate(cp, index, inputs, ffn_bits=4):
    x, cos, sin, mask, keys, values = inputs
    prefix = f"model.layers.{index}."

    def linear(x, name, rows, bits=8):
        w = cp.read(prefix+name, (rows,x.shape[-1]))
        limit = (1 << (bits-1)) - 1
        scales = np.abs(w).max(axis=1).clip(min=1e-12)/limit
        w /= scales[:,None]
        np.rint(w,out=w)
        return (x @ w.T)*scales

    h = norm(x, cp.read(prefix+"input_layernorm",(3072,)))
    q = rotate(linear(h,"self_attn.q_proj",6144).reshape(48,128),cos,sin)
    k = rotate(linear(h,"self_attn.k_proj",1024).reshape(8,128),cos,sin)
    v = linear(h,"self_attn.v_proj",1024).reshape(8,128)
    ctx = []
    for head in range(48):
        g = head//6
        allk = np.vstack([keys[g], k[g]])
        allv = np.vstack([values[g], v[g]])
        scores = allk @ q[head] / np.float32(128**0.5) + mask.ravel()
        probs = np.exp(scores - scores.max())
        ctx.append((probs / probs.sum()) @ allv)
    residual = x + linear(np.asarray(ctx).reshape(1,6144),"self_attn.o_proj",3072)
    h = norm(residual, cp.read(prefix+"post_attention_layernorm",(3072,)))
    gate = linear(h,"mlp.gate_proj",10752,ffn_bits)
    up = linear(h,"mlp.up_proj",10752,ffn_bits)
    return residual + linear(up*gate/(1+np.exp(-gate)),"mlp.down_proj",3072,ffn_bits), k, v


def inputs(position, length):
    rng = np.random.default_rng(position + 302)
    angles = np.tile(position * 120000000.**(-np.arange(64)/64.), 2)
    bias = np.full(length,-10000.)
    bias[:position] = 0
    bias[-1] = 0
    return [v.astype("<f4") for v in (
        rng.standard_normal((1,3072))*0.05, np.cos(angles), np.sin(angles), bias,
        rng.standard_normal((8,length-1,128)), rng.standard_normal((8,length-1,128)))]


if __name__ == "__main__":
    root = Path(sys.argv[1])
    cp = Checkpoint(root)
    for pos in [0, 7, 127]:
        data = inputs(pos, 128)
        for i, x in enumerate(data):
            x.tofile(root / f"pos{pos}.in{i}")
        for i, x in enumerate(evaluate(cp, 0, data)):
            x.astype("<f4").tofile(root / f"pos{pos}.out{i}")
