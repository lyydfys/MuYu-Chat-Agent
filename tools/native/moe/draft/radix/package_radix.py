"""Write a local Q8_0 derivative without touching the official draft or the teacher."""
import argparse
from pathlib import Path
import shutil

import numpy as np
from safetensors.torch import load_file
from safetensors import safe_open
import torch

from radix_model import (PARENT, BF16, Q8, BF16_SHA, Q8_SHA, ROOT, TARGET_FILES, VOCAB, names, digest, gguf,
                         require_hash, read_json, save_json, index_tables, validate_receipt)
from shortlist import write_extended, verify as verify_extended


def updates(directory):
    info = read_json(directory / "best.json")
    config = read_json(directory / "config.json")
    if config.get("source", config.get("parent")) != BF16_SHA:
        raise ValueError("unverified model source")
    path = (directory / info["file"]).resolve()
    if path.parent != directory.resolve():
        raise ValueError("invalid checkpoint path")
    require_hash(path, info["sha256"])
    with safe_open(path, framework="pt", device="cpu") as f:
        if f.metadata().get("parent") != BF16_SHA or f.metadata().get("type") != "RadixArk-derived":
            raise ValueError("not a RadixArk derivative")
    weights = load_file(path)
    indices = weights.pop("ids", None)
    if indices is not None:
        if (indices.ndim != 1 or not len(indices) or indices.dtype != torch.int64
                or int(indices.min()) < 0 or int(indices.max()) >= VOCAB or not (indices.diff() > 0).all()
                or "pred" not in weights or "succ" not in weights):
            raise ValueError("invalid modified rows")
    if not weights or not set(weights).issubset(names()):
        raise ValueError("no known modified tensors")
    return weights, indices, info


def encoded(tensor, dst):
    w = tensor.float().contiguous().numpy()
    if tensor.dtype != torch.bfloat16 or not np.isfinite(w).all():
        raise ValueError("invalid source precision or values")
    if dst.tensor_type.name == "F32":
        return w
    if dst.tensor_type.name != "Q8_0":
        raise ValueError("expected Q8_0")
    return gguf.quantize(w, dst.tensor_type)


def validate(reader):
    tensors = {t.name: t for t in reader.tensors}
    if set(tensors) != {gg for hf, gg in names().values()} or len(reader.tensors) != 81:
        raise ValueError("not a full-vocab RadixArk draft")
    checks = {"dflash.target.feature_source": "attn_mix", "dflash.attention.causal": True,
              "dflash.block_size": 8, "dflash.selector_rank": 256, "dflash.selector_top_k": 16,
              "tokenizer.ggml.mask_token_id": 248077}
    for key, expected in checks.items():
        if reader.get_field(key).contents() != expected:
            raise ValueError("invalid field " + key)
    return tensors


def export(directory, dest):
    require_hash(BF16, BF16_SHA)
    require_hash(Q8, Q8_SHA)
    weights, indices, info = updates(directory)
    parent = gguf.GGUFReader(Q8)
    original = validate(parent)
    output = dest / "mca-radix-tuned-q8_0.gguf"
    dest.mkdir(parents=True, exist_ok=False)
    shutil.copyfile(Q8, output)
    actual_changes = []
    with output.open("r+b") as stream, safe_open(BF16, framework="pt", device="cpu") as source:
        for key, w in weights.items():
            hf, gg = names()[key]
            t = original[gg]
            idx = indices.numpy() if key in ("pred", "succ") and indices is not None else None
            before = source.get_tensor(hf)
            if idx is not None:
                before = before[indices]
            if list(before.shape) != list(w.shape):
                raise ValueError("invalid changed tensor " + hf)
            packed = encoded(w, t)
            reference = encoded(before, t)
            raw = t.data if idx is None else t.data[idx]
            if not np.array_equal(reference, raw):
                raise ValueError("quantizer parity failed " + gg)
            if not np.array_equal(packed, raw):
                actual_changes.append(gg)
            if idx is None:
                stream.seek(t.data_offset)
                stream.write(packed.tobytes())
            else:
                for i, row in zip(idx, packed, strict=True):
                    stream.seek(int(t.data_offset) + int(i) * row.nbytes)
                    stream.write(row.tobytes())
    after = gguf.GGUFReader(output)
    result = validate(after)
    if (not actual_changes or output.stat().st_size != Q8.stat().st_size
            or not np.array_equal(after.data[:after.data_offset], parent.data[:parent.data_offset])):
        raise ValueError("unchanged model or modified metadata")
    for key, (_, gg) in names().items():
        t = original[gg]
        expected = t.data
        if key in weights:
            packed = encoded(weights[key], t)
            if key in ("pred", "succ") and indices is not None:
                expected = expected.copy()
                expected[indices.numpy()] = packed
            else:
                expected = packed
        if not np.array_equal(expected, result[gg].data):
            raise ValueError("read-back mismatch " + gg)
    require_hash(Q8, Q8_SHA)
    receipt = dict(base="RadixArk/Qwen4-35B-A3B-Dflash2", revision="162f0a55c9d0649a91eaf7d4514df15f6c5c95c8",
                   license="Apache-2.0", source=BF16_SHA, original_q8=Q8_SHA, modified=actual_changes,
                   checkpoint=info, recipe=digest(directory / "config.json"), script=digest(Path(__file__)),
                   output=output.name, sha256=digest(output), bytes=output.stat().st_size)
    shutil.copyfile(PARENT / "LICENSE", dest / "LICENSE")
    shutil.copyfile(directory / "config.json", dest / "training.json")
    (dest / "CHANGES.md").write_text(
        "# MCA local derivative\n\nModified weights based on [RadixArk/Qwen4-35B-A3B-Dflash2]"
        "(https://huggingface.co/RadixArk/Qwen4-35B-A3B-Dflash2). "
        "Fine-tuned with local Qwen4 HEXQ2K teacher traces and quantized to Q8_0. "
        "See model.json for the exact parent, checkpoint, and changed tensors. "
        "Requires the separate target model for embeddings, vocabulary and verification.\n",
        encoding="utf8")
    save_json(dest / "model.json", receipt)
    print("verified", output, len(actual_changes), "changed", receipt["sha256"], flush=True)


def compact(directory, ids):
    receipt = read_json(directory / "model.json")
    full = directory / receipt["output"]
    require_hash(full, receipt["sha256"])
    reader = gguf.GGUFReader(full)
    validate(reader)
    validate_receipt(ROOT / "verified-target.json")
    path = Path(TARGET_FILES[0]["path"])
    if (len(ids) not in (16384, 32768, 49152, 65536, 81920, 98304, 131072)
            or ids.dtype != np.dtype("<i8") or ids.ndim != 1 or not (np.diff(ids) > 0).all()
            or ids[0] < 0 or ids[-1] >= VOCAB):
        raise ValueError("invalid shortlist")
    output = directory / f"mca-radix-tuned-q8_0-{len(ids)}.gguf"
    if output.exists():
        raise FileExistsError(output)
    _, kind, offset = index_tables(path)["output.weight"]
    if kind.name != "Q4_K":
        raise ValueError("unexpected head")
    head = np.memmap(path, mode="r", dtype=np.uint8, offset=offset, shape=(VOCAB, 1152))
    rows = np.ascontiguousarray(head[ids])
    write_extended(full, reader, output, ids, rows)
    verify_extended(reader, output, ids, rows)
    info = dict(base=receipt["sha256"], teacher=TARGET_FILES[0], teacher_source="fengerhu1/Qwen4-35B-A3B-gguf-hexagon-q2k",
                modification="Includes unchanged target Q4_K rows and a draft-only d2t table. No target model changes.",
                count=len(ids), sha256=digest(output), output=output.name, bytes=output.stat().st_size)
    save_json(output.with_suffix(".json"), info)
    print("verified", output, info["sha256"], flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("directory", type=Path)
    p.add_argument("--out", type=Path)
    p.add_argument("--ids", type=Path)
    args = p.parse_args()
    torch.set_num_threads(2)
    if args.ids:
        compact(args.directory, np.load(args.ids, allow_pickle=False))
    else:
        export(args.directory, args.out)
