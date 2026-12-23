"""Export the selected Code v2 rank-128 selector in standard DFlash2 GGUF.

Keep the complete target-indexed codebooks so existing readers do not need
a new index convention. Compact successor byte counts are a separate study.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import struct
import tempfile

import numpy as np

from calibrate import digest, require, TENSORS
import reranker
from selector_rank import TRAIN_SHA
from shortlist import descriptor

RANK = 128


def factors(report):
    meta = json.loads(report.read_text(encoding="utf-8"))
    arrays = report.with_suffix(".npz")
    require(meta["source_sha"] == reranker.BASE and meta["trace_sha"] == TRAIN_SHA and
            meta["factors_sha256"] == digest(arrays), "unexpected selector inputs")
    with np.load(arrays, allow_pickle=False) as stored:
        columns = stored["channels_128"]
        gate = stored["gate_128"].astype("f4")
    require(columns.dtype.kind == "i" and columns.shape == (RANK,) and
            columns.min() >= 0 and columns.max() < 256 and len(np.unique(columns)) == RANK,
            "bad selector channels")
    require(gate.shape == (256, RANK) and np.isfinite(gate).all(), "bad gate")
    return columns, gate


def replace_tensors(reader, channels, matrix):
    import gguf
    qt = gguf.GGMLQuantizationType
    tensors = {t.name: t for t in reader.tensors}
    changes = {}
    for name in TENSORS:
        t = tensors[name]
        require(t.tensor_type == qt.Q8_0, "expected Q8_0 input")
        if name == TENSORS[0]:
            require(t.shape.tolist() == [2048, 256], "bad selector projection")
            raw = gguf.dequantize(t.data, qt.Q8_0)
            folded = matrix.T @ raw
            require(np.isfinite(folded).all(), "nonfinite fold")
            packed = gguf.quantize(np.ascontiguousarray(folded), qt.Q8_0)
            changes[name] = ([2048, RANK], qt.Q8_0, packed)
        else:
            require(t.shape.tolist() == [256, 248320], "bad codebook")
            packed = np.empty((248320, RANK // 32 * 18), dtype="u1")
            for start in range(0, len(packed), 4096):
                sl = slice(start, start + 4096)
                f = gguf.dequantize(t.data[sl], qt.Q8_0)
                packed[sl] = gguf.quantize(np.ascontiguousarray(f[:, channels]), qt.Q4_0)
            changes[name] = ([RANK, 248320], qt.Q4_0, packed)
    return changes


def write_file(source, reader, changes, path):
    # Keep every tokenizer, architecture and quantization key verbatim except rank.
    first = min(t.field.offset for t in reader.tensors)
    with source.open("rb") as stream:
        header = bytearray(stream.read(first))
    field = reader.get_field("dflash.selector_rank")
    offset = field.offset + sum(p.nbytes for p in field.parts[:-1])
    require(reader.alignment == 32 and field.parts[-1].nbytes == 4 and
            struct.unpack_from("<I", header, offset) == (256,), "expected rank 256")
    struct.pack_into("<I", header, offset, RANK)
    data = []
    position = 0
    for t in reader.tensors:
        shape, kind, payload = changes.get(t.name, (t.shape.tolist(), t.tensor_type, t.data))
        require(payload.flags.c_contiguous and payload.nbytes % 32 == 0, "bad alignment")
        header += descriptor(t.name, shape, kind, position)
        data.append(payload)
        position += payload.nbytes
    with path.open("xb") as dst:
        dst.write(header)
        dst.write(bytes(-len(header) % 32))
        for payload in data:
            dst.write(memoryview(payload).cast("B"))


def check(reader, changes, path):
    import gguf
    after = gguf.GGUFReader(path)
    require(len(reader.tensors) == len(after.tensors) and
            after.get_field("dflash.selector_rank").contents() == RANK, "bad exported rank")
    require(set(reader.fields) == set(after.fields), "changed metadata keys")
    for key, before in reader.fields.items():
        if key == "dflash.selector_rank":
            continue
        new = after.fields[key]
        require(before.offset == new.offset, "metadata shifted")
        end = before.offset + sum(p.nbytes for p in before.parts)
        require(np.array_equal(reader.data[before.offset:end], after.data[new.offset:end]), key)
    hashes = {}
    for t, new in zip(reader.tensors, after.tensors):
        dims, kind, payload = changes.get(t.name, (t.shape.tolist(), t.tensor_type, t.data))
        require(t.name == new.name and new.shape.tolist() == dims and new.tensor_type == kind
                and np.array_equal(new.data, payload), t.name)
        if t.name in changes:
            require(np.isfinite(gguf.dequantize(new.data, kind)).all(), "nonfinite exported tensor")
            hashes[t.name] = hashlib.sha256(new.data).hexdigest()
    return hashes


def export(source, report, output):
    import gguf
    card = output.with_suffix(".json")
    require(output.suffix == ".gguf" and not output.exists() and not card.exists(), "choose new output")
    require(digest(source) == reranker.BASE, "expected original Code v2")
    channels, gate = factors(report)
    reader = gguf.GGUFReader(source)
    changes = replace_tensors(reader, channels, gate)
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        path = Path(tmp) / "student.gguf"
        write_file(source, reader, changes, path)
        updated = check(reader, changes, path)
        result = dict(variant="MCA-Qwen4-DFlash2-Code-v2-S128-Q4", rank=RANK,
                      base_sha256=reranker.BASE, factors=digest(report.with_suffix(".npz")),
                      exporter_sha256=digest(Path(__file__)), tensors=len(reader.tensors),
                      changed_tensor_sha256=updated, output_sha256=digest(path),
                      bytes=path.stat().st_size, saved_bytes=source.stat().st_size-path.stat().st_size,
                      train_trace_sha256=TRAIN_SHA, deployed=False)
        os.link(path, output)
    with card.open("x", encoding="utf8") as stream:
        json.dump(result, stream, indent=2)
    print(json.dumps(result, indent=2))


if __name__ == "__main__":
    ap = argparse.ArgumentParser(description=__doc__)
    for name in ("source", "report", "output"):
        ap.add_argument(name, type=Path)
    export(**vars(ap.parse_args()))
