"""Assemble a standard two-shard MCAQ-Speed model without modifying its inputs."""
import argparse
import ctypes as c
import hashlib
import json
import os
from pathlib import Path
import tempfile

from storage import pack_t1 as layout
from storage.pack_t1 import require, digest
from speed_fit import DONOR, CAL, FIT, LIB, IDS, stable
from teacher import REVISION

NAME = "Qwen4-35B-A3B-MCAQ-Speed"


def use_calibrated(layer, part):
    require(0 <= layer < 40 and 0 <= part < 3, "Invalid bank")
    return part == 2 or (part == 1 and layer >= 24)


def changes(directory):
    meta = directory / "fit.json"
    data = meta.read_bytes()
    config = json.loads(data)
    expected = dict(version=1, base=layout.PRIMARY, calibrated=DONOR, teacher=REVISION,
                    selection=IDS, cal=CAL, fit=FIT, library=LIB)
    rows = config.pop("records")
    require(config == expected and len(rows) == 80, "Wrong fitting provenance")
    seen = set()
    ids = [[] for _ in range(40)]
    patches = {}
    for row in rows:
        layer, eid = row["layer"], row["expert"]
        key = layer, eid
        require(type(layer) is int and type(eid) is int and 0 <= layer < 40 and
                0 <= eid < 256 and key not in seen, "Invalid expert record")
        seen.add(key)
        ids[layer].append(eid)
        require(len(row["before"]) == len(row["after"]) == 4 and
                row["accepted"] is stable(row["before"], row["after"]), "Invalid decision")
        if row["accepted"]:
            raw = (directory / f"{layer}-{eid}.q2").read_bytes()
            require(len(raw) == layout.STRIDE and hashlib.sha256(raw).hexdigest() == row["sha256"],
                    "Bad fitted projection")
            patches[key] = raw
    selection = json.dumps(dict(revision=REVISION, selection=ids)).encode()
    require(hashlib.sha256(selection).hexdigest() == IDS, "Wrong expert sequence")
    return patches, hashlib.sha256(data).hexdigest()


def stream(base, donor, patches, emit, verify_tile=None, *, hot=False):
    """Use absolute GGUF offsets. Do not assume disk order equals layer order."""
    result = hashlib.sha256()
    written = 0
    corrected = set()
    banks = {}

    def write(block):
        nonlocal written
        emit(block)
        result.update(block)
        written += len(block)

    def copy_to(stop):
        base.seek(written)
        while written < stop:
            data = base.read(min(4 << 20, stop-written))
            require(data, "Truncated non-expert weights")
            write(data)

    copy_to(layout.FIRST)
    for offset, idx in sorted((v, i) for i, v in enumerate(layout.positions())):
        require(written == offset, "Unexpected expert extent")
        layer, part = divmod(idx, 3)
        calibrated = use_calibrated(layer, part)
        base.seek(offset)
        if calibrated:
            donor.seek(offset)
        bank = hashlib.sha256()
        for eid in range(256):
            source = donor if calibrated and (not hot or (layer, eid) in patches) else base
            if hot and calibrated:
                source.seek(offset + eid * layout.STRIDE)
            raw = source.read(layout.STRIDE)
            require(len(raw) == layout.STRIDE, "Truncated expert projection")
            if part == 2 and (layer, eid) in patches:
                raw = patches[layer, eid]
                require(len(raw) == layout.STRIDE, "Wrong Down size")
                corrected.add((layer, eid))
            if verify_tile is not None:
                verify_tile(part, raw)
            bank.update(raw)
            write(raw)
        banks[f"{layer}.{part}"] = bank.hexdigest()
    copy_to(layout.SIZE)
    require(written == layout.SIZE and len(banks) == 120 and corrected == patches.keys(),
            "Incomplete model")
    return dict(primary=result.hexdigest(), bytes=written, banks=banks)


def assemble(base, ple, donor, directory, emit, codec=None, *, hot=False):
    for file, sha in [(base, layout.PRIMARY), (donor, DONOR), (ple, layout.PLE)]:
        require(digest(file) == sha, f"Mismatched {file.name}")
    patches, fit = changes(directory)
    verify_tile = None
    if codec is not None:
        lib = layout.load_codec(codec)
        result = c.create_string_buffer(layout.STRIDE)
        for file in (base, donor):
            offsets = (c.c_uint64 * 120)()
            require(lib.mcaq_offsets(os.fsencode(file), offsets, len(offsets)) and
                    tuple(offsets) == layout.positions(), "Wrong Q2_K directory")

        def verify_tile(part, raw):
            require(lib.mcaq_pack(part, raw, result, len(raw)), "Failed HTP inverse")

    with base.open("rb") as a, donor.open("rb") as b:
        manifest = stream(a, b, patches, emit, verify_tile, hot=hot)
    count = sum(1 + (layer >= 24) for layer, _ in patches) if hot else 14336
    manifest.update(name=NAME, version=1, base=layout.PRIMARY, ple=layout.PLE, calibrated=DONOR,
                    corrected=len(patches), fit=fit, experts=10240, calibratedProjections=count,
                    policy="hot" if hot else "full",
                    codec=digest(codec) if codec else None, release=False)
    return manifest


def publish(args):
    name = NAME + ("-Hot" if args.hot else "-Route" if getattr(args, "route", None) else "")
    target = args.out
    require(not target.exists() and not target.is_symlink(), "Destination exists")
    with tempfile.TemporaryDirectory(dir=target.parent) as temp:
        root = Path(temp) / name
        root.mkdir()
        first = root / (name + "-00001-of-00002.gguf")
        second = root / (name + "-00002-of-00002.gguf")
        with first.open("xb") as file:
            def emit(block):
                require(file.write(block) == len(block), "Short write")
            manifest = build(args, emit)
            file.flush()
            os.fsync(file.fileno())
        require(digest(first) == manifest["primary"], "Bad primary readback")
        os.link(args.ple, second)
        require(digest(second) == manifest["ple"], "Bad PLE readback")
        (root / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf8")
        root.rename(target)


def build(args, emit):
    if not getattr(args, "route", None):
        return assemble(args.base, args.ple, args.calibrated, args.fit, emit, args.codec, hot=args.hot)
    import speed_route

    require(not args.hot and not args.fit, "Route policy excludes Hot and Full")
    require(digest(args.ple) == layout.PLE, "Mismatched PLE")
    raw = args.route.read_bytes()
    rows = speed_route.validate(json.loads(raw))
    lib = layout.load_codec(args.codec)
    result = c.create_string_buffer(layout.STRIDE)

    def check(part, data):
        require(lib.mcaq_pack(part, data, result, len(data)), "Failed HTP inverse")

    with args.base.open("rb") as base, args.calibrated.open("rb") as calibrated:
        info = speed_route.stream(base, calibrated, rows, emit, check)
    info.update(name=NAME+"-Route", version=1, base=layout.PRIMARY, ple=layout.PLE,
                donor=DONOR, policy="protect25", route=hashlib.sha256(raw).hexdigest(),
                codec=digest(args.codec))
    return info


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--hot", action="store_true", help="Limit the policy to accepted hot experts")
    for name in ("base", "ple", "calibrated", "codec"):
        parser.add_argument("--"+name, type=Path, required=True)
    input_type = parser.add_mutually_exclusive_group(required=True)
    input_type.add_argument("--fit", type=Path)
    input_type.add_argument("--route", type=Path)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--audit", type=Path, help="Hash and verify all weights, save manifest only")
    mode.add_argument("--out", type=Path, help="New directory on PLE filesystem")
    args = parser.parse_args()
    if args.audit:
        require(not args.audit.exists(), "Audit exists")
        info = build(args, lambda block: None)
        with args.audit.open("x", encoding="utf8") as file:
            json.dump(info, file, indent=2)
    else:
        publish(args)
