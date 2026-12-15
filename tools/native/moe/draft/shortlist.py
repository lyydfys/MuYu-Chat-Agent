"""Build a reduced DFlash2 output head from the training split only.

The target vocab and the selector tables keep their original target IDs. The
extra Q4_K rows are copied verbatim, without dequantization or requantization.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import struct
import tempfile

import numpy as np

from calibrate import SOURCE, digest, require, trace

TARGET = "e9e21a445df8efd4824ec5dc7c5a907cc9c84d17e48ed7760d698efbcf225089"
VOCAB = 248320
EOS = 248046
HIDDEN = 2048
ROW_BYTES = 1152
SIZES = (16384, 32768, 49152, 65536)


def select(data, size):
    require(size in SIZES, "unsupported shortlist size")
    train = data[(data["task"] >= 0) & (data["task"] < 12)]
    require(np.array_equal(np.unique(train["task"]), np.arange(12)), "expected 12 training tasks")
    # Preserve common byte tokens, teacher predecessors, observed proposal candidates and turn markers.
    ids = np.unique(np.r_[np.arange(1024), np.arange(EOS - 2, EOS + 9),
                          train["pred"], train["tokens"].ravel()])
    require(len(ids) <= size, "training vocabulary exceeds requested size")
    # Interleave the first BPE merges with a Chinese range in this tokenizer.
    # Neither the prompt text nor the labels of held-out tasks affect this order.
    base = np.arange(size, dtype=np.int64)
    order = np.column_stack((2 * base, 2 * base + 1, 96000 + base)).ravel()
    fill = order[~np.isin(order, ids)]
    result = np.sort(np.r_[ids, fill[:size - len(ids)]]).astype("<i8")
    require(result.size == size and result[0] >= 0 and result[-1] < VOCAB
            and np.all(np.diff(result) > 0), "non-injective or invalid d2t")
    return result


def coverage(data, ids):
    result = {}
    for name, start, stop in [("train", 0, 12), ("validation", 12, 15), ("test", 15, 18)]:
        x = data[(data["task"] >= start) & (data["task"] < stop)]
        p = x["p"].astype("f8")
        require(p.sum() > 0, "missing labels for " + name)
        result[name] = {
            "rows": len(x),
            "predecessors": float(np.mean(np.isin(x["pred"], ids))),
            "retained_teacher_mass_on_original_support":
                float(np.sum(p * np.isin(x["tokens"], ids)) / np.sum(p)),
        }
    return result


def descriptor(name, dims, kind, offset):
    name = name.encode("ascii")
    return (struct.pack("<Q", len(name)) + name + struct.pack("<I", len(dims)) +
            struct.pack("<" + "Q" * len(dims), *dims) + struct.pack("<IQ", kind, offset))


def write_extended(source, reader, out, ids, rows):
    import gguf
    align = reader.alignment
    end = max(t.field.offset + sum(p.nbytes for p in t.field.parts) for t in reader.tensors)
    start = int(reader.data_offset)
    require(align == 32 and 0 <= start - end < align, "unexpected tensor directory")
    tail = source.stat().st_size - start
    require(tail % align == ids.nbytes % align == rows.nbytes % align == 0, "unaligned payload")
    require(rows.dtype == np.uint8 and rows.shape == (len(ids), ROW_BYTES), "bad output rows")
    require(ids.dtype == np.dtype("<i8"), "expected I64 token IDs")
    with source.open("rb") as src, out.open("wb") as dst:
        header = bytearray(src.read(end))
        magic, version, count = struct.unpack_from("<4sIQ", header)
        require((magic, version, count) == (b"GGUF", 3, len(reader.tensors)), "GGUF v3 required")
        struct.pack_into("<Q", header, 8, count + 2)
        header += descriptor("d2t", [len(ids)], gguf.GGMLQuantizationType.I64, tail)
        header += descriptor("output.weight", [HIDDEN, len(ids)], gguf.GGMLQuantizationType.Q4_K,
                             tail + ids.nbytes)
        dst.write(header)
        dst.write(bytes(-len(header) % align))
        src.seek(start)
        shutil.copyfileobj(src, dst, 1 << 20)
        dst.write(ids.tobytes())
        dst.write(rows.tobytes())


def verify(reader, out, ids, rows):
    import gguf
    after = gguf.GGUFReader(out)
    new = {t.name: t for t in after.tensors}
    require(len(new) == len(reader.tensors) + 2, "tensor count")
    for tensor in reader.tensors:
        t = new[tensor.name]
        require(t.tensor_type == tensor.tensor_type and t.shape.tolist() == tensor.shape.tolist()
                and np.array_equal(t.data.view("u1"), tensor.data.view("u1")), tensor.name)
    mapping, head = new["d2t"], new["output.weight"]
    require(mapping.tensor_type.name == "I64" and np.array_equal(mapping.data, ids), "d2t mismatch")
    require(head.tensor_type.name == "Q4_K" and head.shape.tolist() == [HIDDEN, len(ids)]
            and np.array_equal(head.data, rows), "projection mismatch")


def build(target, draft, records, out, size):
    import gguf
    report = out.with_suffix(".json")
    require(out.suffix == ".gguf" and not out.exists() and not report.exists(), "choose new output")
    base = digest(draft)
    if base != SOURCE:
        meta = json.loads(draft.with_suffix(".json").read_text(encoding="utf8"))
        require(meta["base_sha256"] == SOURCE and meta["output_sha256"] == base
                and meta["trace_sha256"] == digest(records), "unmatched calibration report")
    require(digest(target) == TARGET, "expected HEXQ2K target shard 1")
    data = trace(records)
    ids = select(data, size)
    target_gguf = gguf.GGUFReader(target)
    head = next(t for t in target_gguf.tensors if t.name == "output.weight")
    require(head.tensor_type.name == "Q4_K" and head.shape.tolist() == [HIDDEN, VOCAB],
            "target output format")
    draft_gguf = gguf.GGUFReader(draft)
    require(all(t.name not in ("d2t", "output.weight") for t in draft_gguf.tensors),
            "draft already has an output head")
    for r in (draft_gguf, target_gguf):
        require(r.get_field("tokenizer.ggml.eos_token_id").contents() == EOS, "unexpected EOS")
    rows = np.ascontiguousarray(head.data[ids])
    metrics = coverage(data, ids)
    with tempfile.NamedTemporaryFile(dir=out.parent, delete=False) as stream:
        tmp = Path(stream.name)
    try:
        write_extended(draft, draft_gguf, tmp, ids, rows)
        verify(draft_gguf, tmp, ids, rows)
        os.link(tmp, out)
    finally:
        tmp.unlink(missing_ok=True)
    summary = dict(draft_sha256=base, target_shard1_sha256=TARGET, trace_sha256=digest(records),
                   d2t_sha256=hashlib.sha256(ids.tobytes()).hexdigest(), size=size, coverage=metrics,
                   output_sha256=digest(out), source="fengerhu1/Qwen4-35B-A3B-gguf-hexagon-q2k",
                   license_metadata="Apache-2.0", projection_bytes=rows.nbytes)
    with report.open("x", encoding="utf8") as stream:
        json.dump(summary, stream, indent=2, allow_nan=False)
    print(json.dumps(summary), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("target", "draft", "records", "out"):
        parser.add_argument(arg, type=Path)
    parser.add_argument("--size", type=int, choices=SIZES, default=32768)
    build(**vars(parser.parse_args()))
