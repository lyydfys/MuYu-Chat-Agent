"""Package and independently reread the specialized Q4_0 draft with and without its scheduling hint."""
from __future__ import annotations

import argparse
from collections import Counter
import hashlib
from pathlib import Path
import shutil
import struct
import tempfile

import numpy as np
from safetensors import safe_open
import torch

from radix_model import (PARENT, BF16, BF16_SHA, Q8, Q8_SHA, CONFIG_SHA, names, digest,
                         require_hash, read_json, save_json, gguf)
from joint_package import FIELD
from package_radix import validate
from q40_fit import script_hashes
from q40_model import PILOT_SHA, PILOT_RECIPE
from shortlist import descriptor

POLICY = "sustain-v1"
FIXED = "mca-radix-fixed-q4_0.gguf"
CANDIDATE = "mca-radix-sustain-q4_0.gguf"
Q4 = gguf.GGMLQuantizationType.Q4_0
FLOAT = gguf.GGMLQuantizationType.F32
TYPE = int(gguf.LlamaFileType.MOSTLY_Q4_0)
REVISION = "162f0a55c9d0649a91eaf7d4514df15f6c5c95c8"


def metadata(original):
    """Keep all tokenizer bytes, including the original chat template, unmodified."""
    validate(original)
    field = original.get_field("general.file_type")
    if (field.types != [gguf.GGUFValueType.UINT32] or original.alignment != 32
            or field.contents() != int(gguf.LlamaFileType.MOSTLY_Q8_0)
            or original.get_field(FIELD) is not None):
        raise ValueError("unrecognized metadata template")
    start = min(t.field.offset for t in original.tensors)
    header = bytearray(original.data[:start])
    magic, version, count, _ = struct.unpack_from("<4sIQQ", header)
    if (magic, version, count) != (b"GGUF", 3, 81):
        raise ValueError("bad GGUF template")
    offset = field.offset + sum(p.nbytes for p in field.parts[:-1])
    if struct.unpack_from("<I", header, offset)[0] != field.contents():
        raise ValueError("wrong file type offset")
    struct.pack_into("<I", header, offset, TYPE)
    return bytes(header)


def tagged(header):
    out = bytearray(header)
    count, = struct.unpack_from("<Q", header, 16)
    struct.pack_into("<Q", out, 16, count + 1)
    key, value = FIELD.encode("ascii"), POLICY.encode("ascii")
    out += struct.pack("<Q", len(key)) + key
    out += struct.pack("<IQ", int(gguf.GGUFValueType.STRING), len(value)) + value
    return bytes(out)


def expected_shape(dims, kind):
    shape = tuple(reversed(dims))
    if kind == Q4 and len(shape) == 2 and shape[1] % 32 == 0:
        return shape[0], shape[1] // 32 * 18
    if kind == FLOAT and len(shape) in (1, 3):
        return shape
    raise ValueError("unexpected quantization or rank")


def layout(original):
    items = []
    for t in original.tensors:
        if t.tensor_type not in (gguf.GGMLQuantizationType.Q8_0, FLOAT):
            raise ValueError("unknown template type")
        kind = Q4 if t.tensor_type != FLOAT else FLOAT
        dims = t.shape.tolist()
        items.append((t.name, dims, kind))
    if Counter(k for _, _, k in items) != {Q4: 49, FLOAT: 32}:
        raise ValueError("unexpected matrix count")
    return items


def write_file(path, header, items, payload):
    directory = bytearray(header)
    offset = 0
    for name, dims, kind in items:
        data = payload.get_tensor(name)
        dtype = torch.uint8 if kind == Q4 else torch.float32
        if data.dtype != dtype or tuple(data.shape) != expected_shape(dims, kind) or data.nbytes % 32:
            raise ValueError("bad serialized block " + name)
        directory += descriptor(name, dims, kind, offset)
        offset += data.nbytes
    with path.open("xb") as stream:
        stream.write(directory)
        stream.write(bytes(-len(directory) % 32))
        for name, _, _ in items:
            array = payload.get_tensor(name).contiguous().numpy()
            stream.write(memoryview(array).cast("B"))


def verify_file(path, header, items, payload, policy):
    after = gguf.GGUFReader(path)
    validate(after)
    key = after.get_field(FIELD)
    if ((key.contents() if key is not None else None) != policy
            or after.get_field("general.file_type").contents() != TYPE
            or after.get_field("general.architecture").contents() != "dflash"
            or after.get_field("dflash.target_layers").contents() != [20, 24, 28, 32, 36]
            or after.get_field("dflash.attention.sliding_window").contents() != 2048
            or after.data[:min(t.field.offset for t in after.tensors)].tobytes() != header):
        raise ValueError("bad output metadata")
    sha = hashlib.sha256()
    offset = after.data_offset
    for t, (name, dims, kind) in zip(after.tensors, items, strict=True):
        if (t.name != name or t.tensor_type != kind or t.shape.tolist() != dims or t.data_offset != offset
                or not np.array_equal(t.data, payload.get_tensor(name).numpy())):
            raise ValueError("tensor mismatch " + name)
        for block in range(0, t.data.shape[0], 512):
            values = gguf.dequantize(t.data[block:block + 512], kind)
            if not np.isfinite(values).all():
                raise ValueError("nonfinite DFlash tensor " + name)
        sha.update(memoryview(t.data).cast("B"))
        offset += t.n_bytes
    if offset != path.stat().st_size:
        raise ValueError("trailing data")
    return dict(output=path.name, bytes=offset, sha256=digest(path), policy=policy,
                payload_sha256=sha.hexdigest(), tensors_verified=len(items))


def make_files(model, out):
    original = gguf.GGUFReader(Q8)
    header, items = metadata(original), layout(original)
    del original
    with safe_open(model, framework="pt", device="cpu") as payload:
        if (payload.metadata() != {"source": BF16_SHA, "specialization": PILOT_SHA}
                or set(payload.keys()) != {gg for _, gg in names().values()}):
            raise ValueError("unrecognized checkpoint")
        files = []
        for file, meta, policy in [(FIXED, header, None), (CANDIDATE, tagged(header), POLICY)]:
            path = out / file
            write_file(path, meta, items, payload)
            files.append(verify_file(path, meta, items, payload, policy))
            print("read back", files[-1], flush=True)
    if files[0]["payload_sha256"] != files[1]["payload_sha256"]:
        raise ValueError("different model payloads")
    return files


def export(directory, dest):
    require_hash(BF16, BF16_SHA)
    require_hash(PARENT / "config.json", CONFIG_SHA)
    require_hash(Q8, Q8_SHA)
    best, config = [read_json(directory / name) for name in ("best.json", "config.json")]
    if (config["source"] != BF16_SHA or config["parent_update"] != PILOT_SHA
            or config["pilot_recipe"] != PILOT_RECIPE or config["scripts"] != script_hashes()
            or best["file"] != "blocks.safetensors" or best["score"] <= 0
            or best["original_q40"]["delta"] <= 0):
        raise ValueError("unexpected source or failed development criterion")
    model = directory / best["file"]
    require_hash(model, best["sha256"])
    if dest.exists():
        raise FileExistsError(dest)
    dest.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=dest.parent) as scratch:
        out = Path(scratch) / "package"
        out.mkdir()
        fixed, tagged_file = make_files(model, out)
        require_hash(model, best["sha256"])
        shutil.copyfile(PARENT / "LICENSE", out / "LICENSE")
        shutil.copyfile(directory / "config.json", out / "training.json")
        receipt = dict(base="RadixArk/Qwen4-35B-A3B-Dflash2", revision=REVISION, license="Apache-2.0",
                       source=BF16_SHA, original_q8=Q8_SHA, pilot=PILOT_SHA, checkpoint=best,
                       recipe=digest(out / "training.json"), script=digest(Path(__file__)),
                       types={"Q4_0": 49, "F32": 32}, fallback=fixed, **tagged_file)
        save_json(out / "model.json", receipt)
        (out / "CHANGES.md").write_text(
            "# MCA local Q4_0 derivative\n\n"
            "Derived from [RadixArk/Qwen4-35B-A3B-Dflash2](https://huggingface.co/RadixArk/"
            "Qwen4-35B-A3B-Dflash2), licensed under Apache-2.0. "
            "The original BF16 weights received projection and selector updates using Qwen4 HEXQ2K traces. "
            "After fitting signed Q4_0 codes, a second adaptation tuned FP16 scales against the same training split. "
            "All 49 weight matrices use Q4_0. The 22 normalization tensors and 10 convolution bases remain F32. "
            "The target supplies embeddings and the full-vocabulary output head. "
            "Both GGUF files have identical model tensors. Only the sustain version adds the optional "
            "mca.draft.policy=sustain-v1 hint. The fixed version omits that hint. "
            "See model.json for hashes and training.json for the optimization recipe. "
            "Development estimates use frozen trajectories and cannot establish on-device throughput.\n",
            encoding="utf-8")
        out.rename(dest)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("directory", type=Path)
    cli.add_argument("--out", type=Path, required=True)
    args = cli.parse_args()
    torch.set_num_threads(2)
    export(args.directory, args.out)

