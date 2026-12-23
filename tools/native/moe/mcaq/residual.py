"""Offline MCAQ residual pilot. A Q2_K base plus selected M4 channel deltas."""
import os
from pathlib import Path
import struct
import tempfile

import numpy as np
import torch
from torch.nn import functional as F

import overlay
from quant import expert, quantize

# Deliberately bounded to the small paired-expert experiment. No Android reader.
MAX_EXPERTS = 80
MAX_CHANNELS = 80
HEADER = struct.Struct("<8sI32s32s20s")
ENTRY = struct.Struct("<BBH")
MAGIC = b"MCAQR01\0"
# One input row of Gate or Up, or one transposed Down column. Scales then M4 planes.
ROW = 128 + 4 * 256
MAX_BYTES = HEADER.size + 32 + MAX_EXPERTS * (ENTRY.size + MAX_CHANNELS * (ROW + 2))


def scores(base, target, delta, x, route):
    """Reduction in squared output error for each single-channel correction."""
    if (x.ndim != 2 or x.shape[1] != 2048 or not len(x) or route.shape != (len(x),)
            or not torch.isfinite(route).all() or (route < 0).any() or (route > 1).any()):
        raise ValueError("Invalid calibration samples")
    g, u, d = base
    dg, du, dd = delta
    a, b = F.linear(x, g), F.linear(x, u)
    h = F.silu(a) * b
    err = expert(x, target) - F.linear(h, d)
    # A uniform prior keeps rare routes from being fitted to just one token.
    power = route.square()
    weight = 1 + (power / power.mean().clamp_min(1e-12)).clamp_max(8)

    def gain(step, direction):
        return (weight[:, None] * (2 * step * (err @ direction)
                                  - step.square() * direction.square().sum(0))).sum(0)

    result = torch.stack([
        gain((F.silu(a + F.linear(x, dg)) - F.silu(a)) * b, d),
        gain(F.silu(a) * F.linear(x, du), d),
        gain(h, dd),
    ])
    if not torch.isfinite(result).all():
        raise ValueError("Nonfinite channel scores")
    return result


def rows_from_planes(blob):
    if len(blob) != overlay.size(4):
        raise ValueError("Invalid M4 length")
    raw = np.frombuffer(blob, dtype=np.uint8)
    return np.concatenate((raw[:65536].reshape(512, 128),
                           raw[65536:].reshape(4, 512, 256).transpose(1, 0, 2).reshape(512, -1)), 1)


@torch.inference_mode()
def fit(base, target, x, route, budget=MAX_CHANNELS):
    if not isinstance(budget, int) or not 1 <= budget <= MAX_CHANNELS:
        raise ValueError("Invalid channel budget")
    if any(tuple(w.shape for w in mats) != overlay.SHAPES for mats in (base, target)):
        raise ValueError("Invalid expert shape")
    blobs, delta = [], []
    for i, (original, ref) in enumerate(zip(base, target)):
        change = ref - original
        packed = quantize(change.T if i == 2 else change, 4)
        decoded = torch.from_numpy(overlay.unpack(packed, 4, 0)).to(x.device)
        delta.append(decoded.T if i == 2 else decoded)
        blobs.append(rows_from_planes(packed))
    gain = scores(base, target, delta, x, route).flatten()
    order = torch.argsort(gain, descending=True, stable=True)[:budget]
    ids = order[gain[order] > 0].sort().values.cpu().numpy().astype("<u2")
    if not len(ids):
        raise ValueError("No useful residual")
    return ids.tobytes() + np.concatenate(blobs)[ids].tobytes()


def decode(payload):
    n, tail = divmod(len(payload), ROW + 2)
    if tail or not 1 <= n <= MAX_CHANNELS:
        raise ValueError("Invalid channel count")
    ids = np.frombuffer(payload, dtype="<u2", count=n).astype(np.int32)
    if ids[-1] >= 1536 or np.any(np.diff(ids) <= 0):
        raise ValueError("Invalid channel order")
    raw = np.frombuffer(payload, dtype=np.uint8, offset=n*2).reshape(n, ROW)
    scale = raw[:, :128].copy().view("<f2").astype(np.float32)
    if not np.isfinite(scale).all():
        raise ValueError("Nonfinite residual scale")
    planes = np.unpackbits(raw[:, 128:].reshape(n, 4, 256), axis=2, bitorder="little")
    codes = (planes * np.array([1, 2, 4, 8], np.int8)[None, :, None]).sum(1, dtype=np.int16)
    delta = ((codes - 8).reshape(n, 64, 32) * scale[:, :, None]).reshape(n, 2048)
    return tuple((ids[ids//512 == i] % 512, delta[ids//512 == i]) for i in range(3))


def read(path, hashes, revision):
    with Path(path).open("rb") as f:
        raw = f.read(MAX_BYTES + 1)
    if not HEADER.size + 32 <= len(raw) <= MAX_BYTES or overlay.digest(raw[:-32]) != raw[-32:]:
        raise ValueError("Invalid residual file or checksum")
    magic, count, *identity = HEADER.unpack_from(raw)
    if (magic != MAGIC or not 1 <= count <= MAX_EXPERTS
            or identity != overlay.binding(hashes, revision)):
        raise ValueError("Wrong version, base, teacher or expert count")
    pos = HEADER.size
    result = {}
    for _ in range(count):
        if pos + ENTRY.size > len(raw)-32:
            raise ValueError("Missing expert")
        layer, eid, n = ENTRY.unpack_from(raw, pos)
        overlay.key_ok(layer, eid)
        pos += ENTRY.size
        end = pos + n * (ROW + 2)
        if end > len(raw)-32 or (layer, eid) in result:
            raise ValueError("Duplicate or truncated expert")
        result[layer, eid] = decode(raw[pos:end])
        pos = end
    if pos != len(raw)-32:
        raise ValueError("Trailing residual data")
    return result


def write(path, hashes, revision, records):
    """Validate before publishing and never overwrite an existing experiment."""
    path = Path(path)
    if not 1 <= len(records) <= MAX_EXPERTS or path.exists():
        raise ValueError("Invalid record count or existing output")
    raw = bytearray(HEADER.pack(MAGIC, len(records), *overlay.binding(hashes, revision)))
    for (layer, eid), payload in sorted(records.items()):
        overlay.key_ok(layer, eid)
        decode(payload)
        raw.extend(ENTRY.pack(layer, eid, len(payload)//(ROW + 2)))
        raw.extend(payload)
    fd, name = tempfile.mkstemp(dir=path.parent)
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(raw)
            f.write(overlay.digest(raw))
            f.flush()
            os.fsync(f.fileno())
        read(name, hashes, revision)
        os.link(name, path)
    finally:
        Path(name).unlink(missing_ok=True)
