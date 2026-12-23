"""Read-only Qwen4 lexical features, kept outside the independent draft checkpoint."""
from __future__ import annotations

import argparse
import json
import struct
import sys
from pathlib import Path

import numpy as np

from capture_teacher import ROOT, TARGET_FILES, digest
from verify_target import validate_receipt, number, skip, string

HERE = Path(__file__).resolve().parent
GGUF_LOCAL = HERE.parents[4] / "third_party/llama.cpp/gguf-py"
sys.path.insert(0, str(GGUF_LOCAL))
import gguf

TABLES = {
    "token_embd.weight": ([2048, 248320], "IQ4_NL"),
    "output.weight": ([2048, 248320], "Q4_K"),
    "output_hc_norm.weight": ([8192], "F32"),
    "output_hc_down.weight": ([8192, 256], "Q8_0"),
    "output_hc_up.weight": ([256, 8192], "Q8_0"),
}


def index_tables(path):
    # Scan the scalar metadata once. Avoid retaining Python objects for
    # every token string and merge when RAM is shared with target capture.
    entries = {}
    with path.open("rb") as f:
        magic, version, tensors, fields = struct.unpack("<4sIQQ", f.read(24))
        if magic != b"GGUF" or version != 3 or not (0 < fields < 65536 and 0 < tensors < 65536):
            raise ValueError("invalid GGUF header")
        align = 32
        for _ in range(fields):
            name = string(f).decode("utf-8")
            kind = number(f, "<I")
            if name == "general.alignment":
                if kind != 4:
                    raise ValueError("GGUF alignment")
                align = number(f, "<I")
            else:
                skip(f, kind)
        for _ in range(tensors):
            name = string(f).decode("utf-8")
            n = number(f, "<I")
            if not 1 <= n <= 4:
                raise ValueError("invalid tensor rank")
            dims = list(struct.unpack("<" + str(n) + "Q", f.read(8 * n)))
            kind, offset = struct.unpack("<IQ", f.read(12))
            if name not in TABLES:
                continue
            qtype = gguf.GGMLQuantizationType(kind)
            if (dims, qtype.name) != TABLES[name]:
                raise ValueError(f"unsupported {name}: {dims}, {qtype}")
            entries[name] = (dims, qtype, offset)
        start = (f.tell() + align - 1) // align * align
    if entries.keys() != TABLES.keys():
        raise ValueError("incomplete target lexical tables")
    return {key: (shape, kind, offset + start) for key, (shape, kind, offset) in entries.items()}


def table(path, desc, ids=None):
    shape, kind, offset = desc
    rows = shape[1] if len(shape) == 2 else 1
    block, size = gguf.GGML_QUANT_SIZES[kind]
    stride = shape[0] // block * size
    raw = np.memmap(path, mode="r", dtype=np.uint8, offset=offset, shape=(rows, stride))
    indices = np.arange(rows) if ids is None else ids
    if indices.min() < 0 or indices.max() >= rows:
        raise ValueError("invalid target lexical IDs")
    out = np.empty((len(indices), shape[0]), dtype="<f4")
    for first in range(0, len(indices), 256):
        part = raw[indices[first:first + 256]]
        values = part.view("<f4") if kind.name == "F32" else gguf.dequantize(part, kind)
        if values.shape != (len(part), shape[0]) or not np.isfinite(values).all():
            raise ValueError("bad target rows")
        out[first:first+len(part)] = values
    return out


def extract(vocab_path, dest):
    verified = validate_receipt(ROOT / "verified-target.json")
    model = Path(TARGET_FILES[0]["path"])
    gguf_module = Path(gguf.__file__).resolve()
    if not gguf_module.is_relative_to(GGUF_LOCAL.resolve()):
        raise ValueError("expected local gguf implementation")
    ids = np.asarray(json.loads(vocab_path.read_text(encoding="utf-8"))["ids"], dtype="<i4")
    if ids.ndim != 1 or not (32 <= len(ids) <= 65536) or not (np.diff(ids) > 0).all():
        raise ValueError("invalid shortlist")
    dest.mkdir(exist_ok=False, parents=True)
    entries = index_tables(model)
    report = dict(format="MCA-V4-LOCAL-FROZEN-TARGET-01", source=verified,
                  vocab_sha256=digest(vocab_path), source_code=digest(Path(__file__)),
                  gguf_quants_sha256=digest(gguf_module.with_name("quants.py")),
                  usage="Local frozen Qwen4 operators. Excluded from trainable state and distribution.",
                  tables={})
    for name, desc in entries.items():
        values = table(model, desc, ids if name in ("output.weight", "token_embd.weight") else None)
        path = dest / (name + ".npy")
        np.save(path, values, allow_pickle=False)
        report["tables"][name] = dict(sha256=digest(path), shape=list(values.shape),
                                      rms=float(np.sqrt((values ** 2).mean())), offset=desc[2])
        print(name, values.shape, "rms", report["tables"][name]["rms"], flush=True)
    (dest / "tables.json").write_text(json.dumps(report, indent=2), encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--vocab", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    extract(args.vocab, args.out)
