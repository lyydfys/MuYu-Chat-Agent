"""Portable sparse Speed-Hot recipe. Materialize off-device with no inference hooks."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import struct
import tempfile

from storage import pack_t1 as layout
from storage.pack_t1 import digest, require

MAGIC = b"MCASPD01"
HEADER = struct.Struct("<8sI32s32s")
ENTRY = struct.Struct("<BBBB")
MAX_ENTRIES = 112  # 2 Down per layer, 2 additional Up in layers 24..39


def offset(key):
    layer, expert, part = key
    require(0 <= layer < 40 and 0 <= expert < 256 and
            (part == 2 or (layer >= 24 and part == 1)), "Illegal Speed-Hot coordinate")
    return layout.positions()[3*layer+part] + layout.STRIDE*expert


def validate(entries):
    require(0 < len(entries) <= MAX_ENTRIES, "Invalid number of patches")
    counts = [0]*40
    for (layer, expert, part), value in entries.items():
        offset((layer, expert, part))
        require(len(value) == layout.STRIDE, "Bad projection size")
        if part == 2:
            counts[layer] += 1
        if layer >= 24:
            require((layer, expert, 3-part) in entries, "Incomplete Up/Down pair")
    require(max(counts) <= 2, "Too many experts in layer")


def encode(entries):
    validate(entries)
    data = bytearray(HEADER.pack(MAGIC, len(entries), bytes.fromhex(layout.PRIMARY),
                                bytes.fromhex(layout.PLE)))
    for key in sorted(entries, key=offset):
        data.extend(ENTRY.pack(*key, 0))
        data.extend(entries[key])
    return bytes(data)


def decode(data, expected):
    require(hashlib.sha256(data).hexdigest() == expected and len(data) >= HEADER.size,
            "Speed-Hot patch checksum or header mismatch")
    magic, n, base, ple = HEADER.unpack_from(data)
    require(magic == MAGIC and base.hex() == layout.PRIMARY and ple.hex() == layout.PLE and
            0 < n <= MAX_ENTRIES and len(data) == HEADER.size+n*(ENTRY.size+layout.STRIDE),
            "Incompatible Speed-Hot patch")
    entries = {}
    last = -1
    cursor = HEADER.size
    for _ in range(n):
        layer, expert, part, reserved = ENTRY.unpack_from(data, cursor)
        key = layer, expert, part
        at = offset(key)
        require(not reserved and at > last, "Duplicate or unordered projection")
        last = at
        cursor += ENTRY.size
        entries[key] = data[cursor:cursor+layout.STRIDE]
        cursor += layout.STRIDE
    validate(entries)
    return entries


def apply(stream, entries, emit):
    """Hash the entire base including every replaced interval, and the whole result."""
    validate(entries)
    original = hashlib.sha256()
    effective = hashlib.sha256()
    position = 0

    def copy(end):
        nonlocal position
        require(position <= end <= layout.SIZE, "Bad patch extent")
        while position < end:
            block = stream.read(min(end-position, 4 << 20))
            require(block, "Short read")
            original.update(block)
            effective.update(block)
            emit(block)
            position += len(block)

    for key in sorted(entries, key=offset):
        copy(offset(key))
        raw = stream.read(layout.STRIDE)
        require(len(raw) == layout.STRIDE, "Incomplete matrix")
        original.update(raw)
        effective.update(entries[key])
        emit(entries[key])
        position += layout.STRIDE
    copy(layout.SIZE)
    require(not stream.read(1) and original.hexdigest() == layout.PRIMARY, "Unexpected base")
    return effective.hexdigest()


def materialize(base, ple, delta, trusted_patch, trusted_result, target):
    require(not target.exists() and not target.is_symlink(), "Target exists")
    require(delta.stat().st_size <= HEADER.size+MAX_ENTRIES*(ENTRY.size+layout.STRIDE),
            "Invalid patch length")
    entries = decode(delta.read_bytes(), trusted_patch)
    require(digest(ple) == layout.PLE, "Incorrect PLE")
    name = "Qwen4-35B-A3B-MCAQ-Speed-Hot"
    with tempfile.TemporaryDirectory(dir=target.parent) as scratch:
        root = Path(scratch) / name
        root.mkdir()
        first = root / (name+"-00001-of-00002.gguf")
        second = root / (name+"-00002-of-00002.gguf")
        with base.open("rb") as source, first.open("xb") as output:
            def write(data):
                require(output.write(data) == len(data), "Short write")
            require(apply(source, entries, write) == trusted_result, "Unexpected model")
            output.flush()
            os.fsync(output.fileno())
        require(digest(first) == trusted_result, "Readback mismatch")
        os.link(ple, second)
        require(digest(second) == layout.PLE, "Unexpected second volume")
        meta = dict(primary=trusted_result, ple=layout.PLE, delta=trusted_patch, base=layout.PRIMARY,
                    modified=len(entries), release=False)
        (root/"manifest.json").write_text(json.dumps(meta, indent=2), encoding="utf8")
        root.rename(target)


def extract(donor, fit):
    from speed_pack import changes, DONOR
    require(digest(donor) == DONOR, "Wrong calibrated donor")
    patches, _ = changes(fit)
    entries = {}
    with donor.open("rb") as src:
        for (layer, eid), raw in patches.items():
            entries[layer, eid, 2] = raw
            if layer >= 24:
                key = layer, eid, 1
                src.seek(offset(key))
                entries[key] = src.read(layout.STRIDE)
    return encode(entries)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="mode", required=True)
    create = sub.add_parser("extract")
    for flag in ("calibrated", "fit", "delta"):
        create.add_argument("--"+flag, type=Path, required=True)
    build = sub.add_parser("apply")
    for flag in ("base", "ple", "delta", "out"):
        build.add_argument("--"+flag, type=Path, required=True)
    for flag in ("patch-sha", "primary-sha"):
        build.add_argument("--"+flag, required=True)
    args = parser.parse_args()
    if args.mode == "extract":
        payload = extract(args.calibrated, args.fit)
        with args.delta.open("xb") as output:
            require(output.write(payload) == len(payload), "Short patch write")
        require(digest(args.delta) == hashlib.sha256(payload).hexdigest(), "Bad patch readback")
    else:
        materialize(args.base, args.ple, args.delta, args.patch_sha, args.primary_sha, args.out)
