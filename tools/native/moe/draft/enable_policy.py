"""Attach the optional MCA width policy to an existing calibrated draft."""
import argparse
import json
import os
from pathlib import Path
import shutil
import struct
import tempfile

from calibrate import digest, require
from reranker import BASE

KEY = "mca.draft.policy"
VALUE = "window-v1"
POLICIES = (VALUE, "joint-v1")


def annotate(source, out, policy=VALUE):
    import gguf
    require(policy in POLICIES, "unsupported draft policy")
    report = out.with_suffix(".json")
    require(out.suffix == ".gguf" and not out.exists() and not report.exists(), "choose a new output")
    original_hash = digest(source)
    if original_hash != BASE:
        provenance = json.loads(source.with_suffix(".json").read_text(encoding="utf8"))
        require(provenance["output_sha256"] == original_hash and provenance["base_sha256"] == BASE,
                "expected Code v2 or its direct descendant")
    model = gguf.GGUFReader(source)
    require(model.get_field(KEY) is None and model.get_field("general.architecture").contents() == "dflash"
            and model.get_field("dflash.block_size").contents() == 8, "unexpected policy or architecture")
    start = min(t.field.offset for t in model.tensors)
    end = max(t.field.offset + sum(x.nbytes for x in t.field.parts) for t in model.tensors)
    require(model.alignment == 32 and 0 <= model.data_offset - end < model.alignment, "unaligned tensor section")
    tag = struct.pack("<Q", len(KEY)) + KEY.encode() + struct.pack("<IQ", int(gguf.GGUFValueType.STRING), len(policy))
    with tempfile.NamedTemporaryFile(dir=out.parent, delete=False) as stream:
        tmp = Path(stream.name)
    try:
        with source.open("rb") as inp, tmp.open("wb") as dst:
            head = bytearray(inp.read(end))
            count = struct.unpack_from("<Q", head, 16)[0]
            struct.pack_into("<Q", head, 16, count + 1)
            head[start:start] = tag + policy.encode()
            dst.write(head)
            dst.write(bytes(-len(head) % model.alignment))
            inp.seek(model.data_offset)
            shutil.copyfileobj(inp, dst, 1 << 20)
        updated = gguf.GGUFReader(tmp)
        require(updated.get_field(KEY).contents() == policy, "policy tag did not survive roundtrip")
        require(len(model.tensors) == len(updated.tensors), "changed tensor count")
        with source.open("rb") as a, tmp.open("rb") as b:
            a.seek(model.data_offset)
            b.seek(updated.data_offset)
            while part := a.read(1 << 20):
                require(b.read(len(part)) == part, "weights changed")
            require(not b.read(1), "unexpected tail")
        del updated
        os.link(tmp, out)
    finally:
        tmp.unlink(missing_ok=True)
    summary = dict(policy=policy, input_sha256=original_hash, output_sha256=digest(out),
                   source="fengerhu1/Qwen4-35B-A3B-gguf-hexagon-q2k", license_metadata="Apache-2.0")
    with report.open("x", encoding="utf8") as f:
        json.dump(summary, f, indent=2)
    print(json.dumps(summary))


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("source", type=Path)
    cli.add_argument("out", type=Path)
    cli.add_argument("--policy", choices=POLICIES, default=VALUE,
                     help="window-v1 preserves the existing width policy; joint-v1 is an experimental candidate")
    annotate(**vars(cli.parse_args()))
