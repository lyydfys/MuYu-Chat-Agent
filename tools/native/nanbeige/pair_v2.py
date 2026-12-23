"""Fused physical layer pairs. Prefill starts at zero, decode appends one KV row."""
import argparse
from pathlib import Path

from decoder import Checkpoint, Graph


def transpose(g, x, shape):
    return g.op("TRANSPOSE", [x, g.const([1, 0, 2], True)], shape, "TransposeOptions")


def attention(g, q, k, v, cos, sin, mask, length, index):
    n = g.batch

    def rotate(x, heads):
        if n == 1:
            return g.rotate(x, cos, sin, heads)
        dims = [n, heads, 128]
        half = [n, heads, 64]
        x = g.reshape(x, dims)
        lo, hi = g.op("SPLIT", [g.const(2, True), x], [half, half], "SplitOptions", NumSplits=2)
        rot = g.op("CONCATENATION", [g.mul(hi, g.const(-1), half), lo],
                   dims, "ConcatenationOptions", Axis=2)
        return g.add(g.mul(x, cos, dims), g.mul(rot, sin, dims), dims)

    # Within each KV group, the six query heads for token t are adjacent.
    def grouped(x, heads):
        if n == 1:
            return g.reshape(x, [8, heads, 128])
        rows = transpose(g, g.reshape(x, [n, 8, heads * 128]), [8, n, heads * 128])
        return g.reshape(rows, [8, n * heads, 128]) if heads != 1 else rows

    q = grouped(rotate(q, 48), 6)
    k = grouped(rotate(k, 8), 1)
    v = grouped(v, 1)

    def keys(cur, label):
        if n == length:
            return cur
        old = g.input(label + str(index), [8, length - n, 128])
        return g.op("CONCATENATION", [old, cur], [8, length, 128], "ConcatenationOptions", Axis=1)

    score = [8, n * 6, length]
    logits = g.op("BATCH_MATMUL", [q, keys(k, "k")], score, "BatchMatMulOptions", AdjY=True)
    scaled = g.add(g.mul(logits, g.const(128 ** -0.5), score), mask, score)
    probs = g.op("SOFTMAX", [scaled], score, "SoftmaxOptions", Beta=1.)
    ctx = g.op("BATCH_MATMUL", [probs, keys(v, "v")], [8, n * 6, 128], "BatchMatMulOptions")
    if n > 1:
        ctx = transpose(g, g.reshape(ctx, [8, n, 768]), [n, 8, 768])
    return g.reshape(ctx, [n, 6144]), k, v


TAP_LAYERS = (2, 11, 23, 33, 41)


def internal_taps(start, count):
    # Share the graph across both loops. Boundary taps come from graph inputs.
    return sorted({i % 22 for i in TAP_LAYERS if start < i % 22 < start + count})


def dual_projection(g, x, w, names, rows, bits, packed):
    if not packed:
        return [g.fc(x,w(key,rows,3072),bits) for key in names]
    import numpy as np
    # Per-output-row scales remain independent after stacking.
    stacked = np.concatenate([w(key,rows,3072) for key in names],axis=0)
    out = g.fc(x,stacked,bits)
    return g.op("SPLIT",[g.const(1,True),out],[[g.batch,rows]]*2,"SplitOptions",NumSplits=2)


def pair(cp, start, n, dest, attn_bits=8, *, count=2, capture=False, packed="none"):
    if packed not in ("none","kv","ffn","both"):
        raise ValueError("unknown packed projections")
    if count not in (2, 4) or start not in range(0, 23-count, 2) or n not in (1, 4, 8, 16, 64, 128):
        raise ValueError("pair or batch")
    if count == 4 and not capture:
        raise ValueError("fused groups must preserve draft features")
    g = Graph(n)
    dims = [n, 3072]
    x = g.input("hidden", dims)
    trig = [1, 128] if n == 1 else [n, 1, 128]
    cos = g.input("cos", trig)
    sin = g.input("sin", trig)
    length = 128 + n if n in (8, 16) else (128 if n in (1, 4) else n)
    mask = g.input("bias", [1, 1 if n == 1 else n * 6, length])
    outputs = []
    taps = []
    wanted = internal_taps(start,count) if capture else []
    for i in range(start, start + count):
        if i in wanted:
            taps.append(x)
        def w(name, *shape):
            return cp.read(f"model.layers.{i}.{name}", shape)

        a = g.norm(x, w("input_layernorm", 3072))
        q = g.fc(a,w("self_attn.q_proj",6144,3072),attn_bits)
        k,v = dual_projection(g,a,w,("self_attn.k_proj","self_attn.v_proj"),1024,attn_bits,
                              packed in ("kv","both"))
        ctx, k, v = attention(g, q, k, v, cos, sin, mask, length, i)
        outputs.extend([k, v])
        x = g.add(x, g.fc(ctx, w("self_attn.o_proj", 3072, 6144), attn_bits), dims)
        a = g.norm(x, w("post_attention_layernorm", 3072))
        wide = [n, 10752]
        gate,up = dual_projection(g,a,w,("mlp.gate_proj","mlp.up_proj"),10752,4,
                                  packed in ("ffn","both"))
        act = g.mul(gate, g.op("LOGISTIC", [gate], wide), wide)
        x = g.add(x, g.fc(g.mul(act, up, wide), w("mlp.down_proj", 3072, 10752), 4), dims)
    g.pack([x, *outputs, *taps], dest)
    return len(g.ops)


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("root", type=Path)
    p.add_argument("out", type=Path)
    p.add_argument("index", type=int)
    p.add_argument("batch", type=int)
    p.add_argument("--attn-bits", type=int, choices=(4, 8), default=8)
    args = p.parse_args()
    pair(Checkpoint(args.root), args.index, args.batch, args.out, args.attn_bits)
