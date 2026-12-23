"""Offline, deterministic expert ablation for the MCAQ-B1 overlay."""
import argparse
import hashlib
import json
import math
from pathlib import Path
import struct

import numpy as np
import torch
import torch.nn.functional as F

import overlay
from quant import evaluate, expert, quantize
from teacher import REVISION, UNIT, sha, choose

PROOF = Path(__file__).resolve().parents[1] / "baselines/qwen4-hybrid/measured.json"


def assets(folder):
    hashes = json.loads(PROOF.read_bytes())["assets"]
    expected = [hashes[k] for k in ("primary", "secondary")]
    sources = sorted(folder.glob("Qwen4-35B-A3B-HEXQ2K-*-of-00002.gguf"))
    if len(sources) != 2:
        raise ValueError("Expected both HEXQ2K shards")
    for file, digest in zip(sources, expected):
        with file.open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
                raise ValueError("Wrong base model")
    return sources[0], expected


def load_trace(path, device):
    rows = [[] for _ in range(40)]
    with path.open("rb") as trace:
        while header := trace.read(8):
            i, n = struct.unpack("<ii", header)
            if not 0 <= i < 40 or not 0 < n <= 512:
                raise ValueError("Unexpected capture header")
            x = np.fromfile(trace, "<f4", n*2048).reshape(n, 2048)
            logits = np.fromfile(trace, "<f4", n*256).reshape(n, 256)
            rows[i].append((x, logits))
    if any(not layer for layer in rows):
        raise ValueError("Missing layer capture")
    result = []
    for layer in rows:
        x, logits = (torch.from_numpy(np.concatenate(a)).to(device) for a in zip(*layer))
        if not x.isfinite().all() or not logits.isfinite().all() or not 16 <= len(x) <= 512:
            raise ValueError("Invalid trace values")
        if result and len(x) != len(result[0][0]):
            raise ValueError("Incomplete trace")
        vals, ids = torch.topk(logits, 8, dim=-1)
        weights = torch.zeros_like(logits).scatter_(1, ids, vals.softmax(-1))
        result.append((x, weights))
    return result


def base_index(file):
    from gguf import GGUFReader, GGMLQuantizationType
    tensors = {t.name: t for t in GGUFReader(file).tensors}
    rows = []
    for layer in range(40):
        items = [tensors[f"blk.{layer}.ffn_{name}_exps.weight"] for name in overlay.PROJECTIONS]
        for part, item in enumerate(items):
            shape = (*overlay.SHAPES[part][::-1], 256)
            if tuple(item.shape) != shape or item.tensor_type != GGMLQuantizationType.Q2_K:
                raise ValueError("Unexpected base expert descriptor")
        rows.append(items)
    return rows


def load_base(tensors, e, device):
    from gguf import quants, GGMLQuantizationType
    return [torch.from_numpy(quants.dequantize(t.data[e], GGMLQuantizationType.Q2_K)).to(device)
            for t in tensors]


def read_teacher(folder, layer, e, device):
    if (folder / "selection.json").is_file():
        target = folder / f"{layer:02}-{e:03}.bf16"
        data = bytearray(target.read_bytes())
        if len(data) != UNIT*3 or sha(data) != target.with_suffix(".sha256").read_text():
            raise ValueError(f"Damaged expert {layer}/{e}")
        mat = torch.frombuffer(data, dtype=torch.bfloat16).to(device).float()
        return [v.view(shape) for v, shape in zip(mat.chunk(3), overlay.SHAPES)]

    def part(name, stride):
        with (folder / f"layer{layer:02}-{name}.bf16").open("rb") as stream:
            stream.seek(e * stride)
            buf = bytearray(stream.read(stride))
            if len(buf) != stride:
                raise ValueError("Truncated BF16 source")
            return torch.frombuffer(buf, dtype=torch.bfloat16).to(device).float()
    a = part("gate_up_proj", UNIT*2).view(2, 512, 2048)
    return [a[0], a[1], part("down_proj", UNIT).view(2048, 512)]


def weights_for(w, x):
    gate, up, _ = w
    inner = F.silu(F.linear(x, gate)) * F.linear(x, up)
    ip = x.square().mean(0)
    return ip, ip, inner.square().mean(0)


def matrix_options(w, x):
    importance = weights_for(w, x)
    options = {}
    for b in (3, 4):
        packed = [quantize(mat, b, imp) for mat, imp in zip(w, importance)]
        decoded = [torch.from_numpy(overlay.unpack(buf, b, i)).to(x.device)
                   for i, buf in enumerate(packed)]
        options[b] = packed, decoded
    return options


def allocate(losses, extra):
    """Exact multiple-choice budget, in 128 KiB steps. Gate and up stay paired."""
    if not losses or not 0 <= extra <= len(losses)*3:
        raise ValueError("Invalid extra-plane budget")
    costs = {0: 0.0}
    parents = []
    for choices in losses:
        next_cost, prev = {}, {}
        for spent, loss in costs.items():
            for bits, error in choices.items():
                if bits not in ((3, 3, 3), (3, 3, 4), (4, 4, 3), (4, 4, 4)):
                    raise ValueError("Invalid allocation type")
                if not math.isfinite(error) or error < 0:
                    raise ValueError("Invalid allocation loss")
                cost = spent + sum(bits) - 9
                if cost <= extra and loss + error < next_cost.get(cost, math.inf):
                    next_cost[cost] = loss + error
                    prev[cost] = (spent, bits)
        if not next_cost:
            raise ValueError("No feasible allocation below the base error")
        costs = next_cost
        parents.append(prev)
    chosen = []
    cost = min(costs, key=lambda i: (costs[i], i))
    for prev in reversed(parents):
        cost, bits = prev[cost]
        chosen.append(bits)
    return chosen[::-1]


def scores(w, base, x, options, routing):
    y = expert(x, w)
    # Frequency-weighted squared error with a small uniform prior for rare experts.
    factors = 1.0 if routing is None else (routing[:, None].square() + 1e-5)
    def loss(z):
        return (z.square() * factors).sum().item()
    signal = loss(y)
    before = loss(expert(x, base)-y)
    if not 0 < signal < math.inf or not 0 < before < math.inf:
        raise ValueError("Invalid baseline activation")
    trials = {}
    for gu, down in ((3, 3), (3, 4), (4, 3), (4, 4)):
        bits = (gu, gu, down)
        decoded = [options[b][1][i] for i, b in enumerate(bits)]
        err = loss(expert(x, decoded) - y)
        if err < before:
            trials[bits] = err
    return signal, before, trials


@torch.inference_mode()
def run(args):
    torch.set_num_threads(2)
    torch.backends.cuda.matmul.allow_tf32 = False
    device = args.device
    print("device", torch.cuda.get_device_name() if device == "cuda" else "cpu", flush=True)
    file, hashes = assets(args.base)
    index = base_index(file)
    if args.cal:
        if not args.dev or sha(args.cal.read_bytes()) == sha(args.dev.read_bytes()):
            raise ValueError("Separate calibration and evaluation inputs required")
        cal, dev = (load_trace(f, device) for f in (args.cal, args.dev))
    else:
        if args.dev:
            raise ValueError("Missing calibration")
        rng = torch.Generator(device=device).manual_seed(1729)
        cal, dev = ([(torch.randn(64, 2048, generator=rng, device=device), None)
                     for _ in range(40)] for _ in range(2))
    choices = [list(range(args.count)) for _ in range(40)]
    manifest = args.sources / "selection.json"
    if manifest.is_file():
        if not args.cal:
            raise ValueError("Selected experts need their original calibration trace")
        choices = choose(args.cal, args.count)
        if json.loads(manifest.read_bytes()) != {"revision": REVISION, "selection": choices}:
            raise ValueError("Calibration does not match BF16 selection")
    keys = [(layer, e) for layer, row in enumerate(choices) for e in row]
    stats = {"revision": REVISION, "probes": "real" if args.cal else "synthetic",
             "covered": len(keys), "total": 10240, "release": False, "rows": []}

    stats.update(baseHashes=hashes, selection="router" if manifest.is_file() else "ordinal",
                 calSHA=sha(args.cal.read_bytes()) if args.cal else None,
                 devSHA=sha(args.dev.read_bytes()) if args.dev else None)

    # Solve in groups of at most 80 experts to bound host memory.
    def records():
        for begin in range(0, len(keys), 80):
            group = keys[begin:begin+80]
            measurements = []
            for layer, e in group:
                w = read_teacher(args.sources, layer, e, device)
                base = load_base(index[layer], e, device)
                rel = [(a-b).norm().item()/a.norm().item() for a, b in zip(w, base)]
                if not all(0 < x < 0.8 for x in rel):
                    raise ValueError(f"Misaligned expert {layer}/{e}: {rel}")
                x, coeff = cal[layer]
                routed = None if coeff is None else coeff[:, e]
                probe = x if routed is None else torch.cat((x, x[routed > 0]))
                opts = matrix_options(w, probe)
                signal, before, losses = scores(w, base, x, opts, routed)
                measurements.append((signal, before, losses, rel))
                if e == choices[layer][0]:
                    print("scored", layer, flush=True)
            budget = int(args.q4_fraction * 3 * len(group))
            chosen = allocate([row[2] for row in measurements], budget)
            for (layer, e), (signal, before, losses, rel), bits in zip(group, measurements, chosen):
                w = read_teacher(args.sources, layer, e, device)
                x, coeff = cal[layer]
                probe = x if coeff is None else torch.cat((x, x[coeff[:, e] > 0]))
                blobs = [quantize(mat, b, imp) for mat, b, imp in
                         zip(w, bits, weights_for(w, probe))]
                stats["rows"].append(dict(layer=layer, expert=e, bits=bits,
                                          calBase=before/signal, calMixed=losses[bits]/signal,
                                          weightErrors=rel))
                yield layer, e, bits, blobs

    overlay.write(args.output, hashes, REVISION, len(keys), records())
    sums = np.zeros(3)
    routed = np.zeros(3)
    hits = 0
    with overlay.Reader(args.output, hashes, REVISION) as reader:
        for row in stats["rows"]:
            l, e = row["layer"], row["expert"]
            w = read_teacher(args.sources, l, e, device)
            base = load_base(index[l], e, device)
            candidate = [torch.from_numpy(m).to(device) for m in reader.read(l, e)]
            x, coeff = dev[l]
            a, signal = evaluate(x, w, base)
            b, _ = evaluate(x, w, candidate)
            row.update(devBase=a/signal, devMixed=b/signal)
            sums += [a, b, signal]
            if coeff is not None:
                a, b, y = [expert(x, matrices) for matrices in (base, candidate, w)]
                scale = coeff[:, e:e+1]
                hits += int((scale > 0).sum().item())
                routed += [((v*scale)**2).sum().item() for v in (a-y, b-y, y)]
    stats.update(baseNMSE=sums[0]/sums[2], mixedNMSE=sums[1]/sums[2],
                 improved=sum(r["devMixed"] < r["devBase"] for r in stats["rows"]),
                 routedHits=hits, bytes=args.output.stat().st_size)
    stats["q4Projections"] = sum(row["bits"].count(4) for row in stats["rows"])
    stats["q4Limit"] = args.q4_fraction
    if args.dev:
        stats["routedTotal"] = sum(len(x)*8 for x, _ in dev)
    if routed[2] > 0:
        stats.update(routedBaseNMSE=routed[0]/routed[2], routedMixedNMSE=routed[1]/routed[2])
    with args.output.open("rb") as packed:
        stats["overlaySHA256"] = hashlib.file_digest(packed, "sha256").hexdigest()
    stats["localGate"] = ("NOT_RUN" if not args.cal else
                          "PASS" if (hits and routed[2] > 0 and routed[1] < routed[0]
                                     and stats["improved"] == len(keys)) else "FAIL")
    print({k:v for k,v in stats.items() if k != "rows"})
    with args.output.with_suffix(".json").open("x", encoding="utf8") as output:
        json.dump(stats, output, indent=2, allow_nan=False)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    for key in ("base", "sources", "output", "cal", "dev"):
        p.add_argument("--" + key, type=Path, required=key not in ("cal", "dev"))
    p.add_argument("--count", type=int, choices=range(1, 257), default=2)
    p.add_argument("--device", choices=("cpu", "cuda"), default="cuda")
    p.add_argument("--q4-fraction", type=float, default=0.25)
    args = p.parse_args()
    if (args.output.suffix != ".mcaq" or args.output.exists() or not 0 <= args.q4_fraction <= 1
            or args.output.with_suffix(".json").exists()):
        p.error("Use a new output and a Q4 fraction within [0,1]")
    run(args)
