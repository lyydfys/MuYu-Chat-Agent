"""Select low-drift, fixed-width scale corrections on three independent activation captures."""
import argparse
import hashlib
import json
from pathlib import Path
from itertools import product

import numpy as np
import torch

import pilot
import quant
import refit
import scale_patch
import teacher


def mix(raw, fitted, fraction):
    base, corrected = [np.frombuffer(scale_patch.coefficients(item), "<f2").astype(np.float32)
                       for item in (raw, fitted)]
    scales = (base + fraction*(corrected-base)).astype("<f2")
    return scale_patch.replace(raw, hashlib.sha256(raw).digest(), scales.tobytes())


def select_expert(raw, reference, panels):
    """Penalize movement from the working model and require consistent downstream gains."""
    device = panels[0][0].device
    x, route = [torch.cat(items) for items in zip(*panels[:2])]
    fitted, new, old = refit.fit_expert(raw, reference, x, route)
    half = [mix(a, b, 0.5) for a, b in zip(raw, fitted)]
    middle = [refit.decode(*refit.basis(blob, ref.shape[1], device)) for blob, ref in zip(half, reference)]
    options = (old, middle, new)
    streams = (raw, half, fitted)
    probes = torch.cat([a for a, _ in panels])
    before = quant.expert(probes, old)
    target = quant.expert(probes, reference)
    lengths = [len(a) for a, _ in panels]
    factors = torch.cat([r.square()+1e-5 for _, r in panels])[:, None]

    def per_panel(data):
        return torch.stack([v.sum() for v in (data.square()*factors).split(lengths)])

    baseline = per_panel(before-target)
    if (baseline <= 0).any() or not baseline.isfinite().all():
        raise ValueError("Invalid base error")
    choices = []
    for gu, down in product(range(3), repeat=2):
        if not gu and not down:
            continue
        indices = (gu, gu, down)
        y = quant.expert(probes, [options[j][i] for i, j in enumerate(indices)])
        ratio = per_panel(y-target)/baseline
        drift = per_panel(y-before)/baseline
        if not torch.isfinite(ratio+drift).all():
            raise ValueError("Nonfinite response")
        if ratio.max() < 0.99 and drift.max() <= 0.06:
            score = float((ratio + 0.5*drift).max())
            choices.append((score, indices, ratio.tolist(), drift.tolist()))
    stats = dict(errors=baseline.tolist(), kept=bool(choices))
    if not choices:
        return {}, stats
    score, indices, ratio, drift = min(choices)
    stats.update(steps=indices, ratios=ratio, movement=drift, score=score)
    return {i: streams[j][i] for i, j in enumerate(indices) if j}, stats


@torch.inference_mode()
def build(base, sources, captures, destination, device="cuda"):
    if destination.exists() or destination.with_suffix(".json").exists():
        raise ValueError("Choose a new patch destination")
    torch.set_num_threads(2)
    torch.backends.cuda.matmul.allow_tf32 = False
    digests = []
    for path in captures:
        with path.open("rb") as f:
            digests.append(hashlib.file_digest(f, "sha256").hexdigest())
    if len(captures) != 3 or len(set(digests)) != 3:
        raise ValueError("Need three distinct captures")
    ids = teacher.choose(captures[0], 2)
    if json.loads((sources/"selection.json").read_bytes()) != dict(revision=teacher.REVISION, selection=ids):
        raise ValueError("Wrong teacher selection")
    traces = [pilot.load_trace(path, device) for path in captures]
    first, hashes = pilot.assets(base)
    tensors = pilot.base_index(first)
    data = bytearray()
    records = []
    for layer, group in enumerate(ids):
        for e in sorted(group):
            panels = [(trace[layer][0], trace[layer][1][:, e]) for trace in traces]
            if min(int((w > 0).sum()) for _, w in panels) < 2:
                continue
            reference = pilot.read_teacher(sources, layer, e, device)
            raw = [item.data[e].tobytes() for item in tensors[layer]]
            blobs, stats = select_expert(raw, reference, panels)
            records.append(dict(layer=layer, expert=e, keep=bool(blobs), **stats))
            for part, blob in blobs.items():
                data.extend(scale_patch.record(layer, e, part, raw[part], blob))
        print(layer, len(data)//scale_patch.RECORD.size, flush=True)
    digest = teacher.sha(data)
    scale_patch.parse(data, digest)
    manifest = dict(format="MCAQ-S1", patch=digest, base=hashes, captures=digests, teacher=teacher.REVISION,
                    entries=records, release=False)
    # A reader requires both the binary and the completed manifest.
    with destination.open("xb") as f:
        f.write(data)
    with destination.with_suffix(".json").open("x", encoding="utf8") as f:
        json.dump(manifest, f, indent=2, allow_nan=False)


if __name__ == "__main__":
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("base", type=Path)
    ap.add_argument("sources", type=Path)
    ap.add_argument("captures", nargs=3, type=Path)
    ap.add_argument("destination", type=Path)
    ap.add_argument("--device", choices=("cpu", "cuda"), default="cuda")
    args = ap.parse_args()
    build(**vars(args))
