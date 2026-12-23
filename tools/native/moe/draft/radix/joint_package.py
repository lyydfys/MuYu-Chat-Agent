"""Package a full-vocabulary RadixArk draft with optional MCA cost-aware scheduling.

Keep the untagged source as the explicit fixed-width fallback. A tagged copy must
contain exactly the same tensor catalog and data, including any alignment padding.
"""
from __future__ import annotations

import argparse
from pathlib import Path
import shutil
import struct
import tempfile

import numpy as np

from radix_model import BF16_SHA, Q8_SHA, Q8, PARENT, digest, gguf, read_json, require_hash, save_json
from package_radix import validate

FIELD = "mca.draft.policy"
POLICY = "joint-v2"


def insert_policy(model, source, output):
    if model.get_field(FIELD) is not None:
        raise ValueError("draft already annotated")
    if model.get_field("general.architecture").contents() != "dflash":
        raise ValueError("expected dflash")
    begin = min(t.field.offset for t in model.tensors)
    end = max(t.field.offset + sum(x.nbytes for x in t.field.parts) for t in model.tensors)
    if not (model.alignment == 32 and 0 <= model.data_offset - end < 32):
        raise ValueError("unsupported alignment")
    key, label = FIELD.encode("ascii"), POLICY.encode("ascii")
    field = struct.pack("<Q", len(key)) + key + struct.pack("<IQ", int(gguf.GGUFValueType.STRING), len(label)) + label
    with source.open("rb") as src, output.open("xb") as dst:
        header = bytearray(src.read(end))
        magic, version, tensors, count = struct.unpack_from("<4sIQQ", header)
        if magic != b"GGUF" or version != 3 or tensors != len(model.tensors):
            raise ValueError("expected GGUF v3")
        struct.pack_into("<Q", header, 16, count + 1)
        header[begin:begin] = field
        dst.write(header)
        dst.write(bytes(-len(header) % model.alignment))
        src.seek(model.data_offset)
        shutil.copyfileobj(src, dst, 1 << 20)


def verify_tag(model, output):
    after = gguf.GGUFReader(output)
    if after.get_field(FIELD) is None or after.get_field(FIELD).contents() != POLICY:
        raise ValueError("invalid policy tag")
    if set(after.fields) != set(model.fields) | {FIELD}:
        raise ValueError("metadata keys changed")
    for key, field in model.fields.items():
        other = after.fields[key]
        if key != "GGUF.kv_count" and (field.types != other.types or field.contents() != other.contents()):
            raise ValueError("changed metadata " + key)
    for before, current in zip(model.tensors, after.tensors, strict=True):
        if (current.name != before.name or current.tensor_type != before.tensor_type
                or not np.array_equal(before.shape, current.shape)
                or before.data_offset - model.data_offset != current.data_offset - after.data_offset
                or not np.array_equal(before.data, current.data)):
            raise ValueError("tensor mismatch " + before.name)
    if not np.array_equal(model.data[model.data_offset:], after.data[after.data_offset:]):
        raise ValueError("payload mismatch")
    return len(after.tensors)


def annotate(dest, package=None):
    if package is None:
        source, sha = Q8, Q8_SHA
        provenance = dict(base="RadixArk/Qwen4-35B-A3B-Dflash2", license="Apache-2.0",
                          source=BF16_SHA, original_q8=Q8_SHA, modified=[])
    else:
        provenance = read_json(package / "model.json")
        if (provenance["source"] != BF16_SHA or provenance["original_q8"] != Q8_SHA or
                provenance["output"] != "mca-radix-tuned-q8_0.gguf" or not provenance["modified"]):
            raise ValueError("unexpected parent")
        source, sha = package / provenance["output"], provenance["sha256"]
        require_hash(package / "training.json", provenance["recipe"])
    require_hash(source, sha)
    model = gguf.GGUFReader(source)
    validate(model)
    dest.mkdir(parents=True, exist_ok=False)
    path = dest / "mca-radix-joint-q8_0.gguf"
    with tempfile.TemporaryDirectory(dir=dest) as folder:
        tmp = Path(folder) / path.name
        insert_policy(model, source, tmp)
        count = verify_tag(model, tmp)
        validate(gguf.GGUFReader(tmp))
        require_hash(source, sha)
        tmp.rename(path)
    shutil.copyfile(PARENT / "LICENSE", dest / "LICENSE")
    if package is not None:
        shutil.copyfile(package / "training.json", dest / "training.json")
    text = ("# MCA local RadixArk derivative\n\n"
            "Based on [RadixArk/Qwen4-35B-A3B-Dflash2](https://huggingface.co/RadixArk/Qwen4-35B-A3B-Dflash2), "
            "licensed under Apache-2.0. ")
    if package is not None:
        text += "Fine-tuned using local Qwen4 HEXQ2K teacher traces. "
    text += ("The Q8_0 payload is identical to the untagged file identified by fallback_sha256. "
             "The additional GGUF string mca.draft.policy selects joint-v2 when supported. "
             "Use the untagged file to revert the scheduling hint. No target weights are included.\n")
    (dest / "CHANGES.md").write_text(text, encoding="utf-8")
    info = dict(provenance, policy=POLICY, fallback_sha256=sha, tensors_verified=count,
                policy_script=digest(Path(__file__)), output=path.name, bytes=path.stat().st_size,
                sha256=digest(path))
    save_json(dest / "model.json", info)
    print(path, info["bytes"], info["sha256"], flush=True)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--out", type=Path, required=True)
    cli.add_argument("--package", type=Path, help="Omit to package the original Q8_0 as a policy-only control.")
    args = cli.parse_args()
    annotate(args.out, args.package)
