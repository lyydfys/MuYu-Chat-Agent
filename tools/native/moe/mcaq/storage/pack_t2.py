"""MCAQ-T2 lossless expert-major primary, with the original byte-compatible PLE."""
import argparse
import ctypes as c
import hashlib
import json
import os
import struct
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import pack_t1 as base

BEGIN = base.HEADER + base.FIRST
END = BEGIN + 120 * base.TENSOR
MAGIC = b"MCAQT002"
T2_SHA256 = "486c2ef54ab075204b39f4a28c7de515d6c48064de078b0b37f966afe015ae5b"


def offset(layer, expert, part):
    base.require(0 <= layer < 40 and 0 <= expert < 256 and 0 <= part < 3, "Invalid expert key")
    return BEGIN + ((layer * 256 + expert) * 3 + part) * base.STRIDE


def make_header():
    data = bytearray(base.make_header(base.positions()))
    data[:8] = MAGIC
    struct.pack_into("<I", data, 12, 2)
    for i in range(120):
        struct.pack_into("<Q", data, 136 + i*8, offset(i//3, 0, i%3))
    return bytes(data)


def encode(primary, ple, lib, emit, workers=4, progress=None):
    base.require(1 <= workers <= 8, "Invalid worker limit")
    base.require(primary.stat().st_size == base.SIZE and ple.stat().st_size == base.PLE_SIZE,
                 "Wrong source lengths")
    base.require(base.digest(primary) == base.PRIMARY and base.digest(ple) == base.PLE,
                 "Wrong source pair")
    codec = base.load_codec(lib)
    directory = (c.c_uint64 * 120)()
    base.require(codec.mcaq_offsets(os.fsencode(primary), directory, 120), "Wrong tensor shapes")
    base.require(tuple(directory) == base.positions(), "Unexpected source offsets")
    digest = hashlib.sha256()
    written = 0

    def write(data):
        nonlocal written
        emit(data)
        digest.update(data)
        written += len(data)

    def convert(item):
        part, data = item
        dst = c.create_string_buffer(base.STRIDE)
        base.require(codec.mcaq_pack(part, data, dst, len(data)), "Inverse check failed")
        return dst.raw

    with primary.open("rb") as source, ThreadPoolExecutor(max_workers=workers) as pool:
        def read_at(at, size):
            source.seek(at)
            chunk = source.read(size)
            base.require(len(chunk) == size, "Truncated input")
            return chunk

        def unchanged(end):
            while written < end:
                write(read_at(written - base.HEADER, min(4 << 20, end - written)))

        write(make_header())
        unchanged(BEGIN)
        # Reorder only bounded strips. Every input projection is inverted and compared in the codec.
        for layer in range(40):
            for first in range(0, 256, 16):
                banks = [read_at(directory[layer*3+p] + first*base.STRIDE, 16*base.STRIDE)
                         for p in range(3)]
                jobs = ((p, bank[e*base.STRIDE:(e+1)*base.STRIDE])
                        for e in range(16) for p, bank in enumerate(banks))
                for i, data in enumerate(pool.map(convert, jobs)):
                    base.require(written == offset(layer, first+i//3, i%3), "Bad destination offset")
                    write(data)
            if progress:
                progress(layer+1, written)
        base.require(written == END, "Incomplete expert data")
        unchanged(base.SIZE + base.HEADER)
    base.require(base.digest(primary) == base.PRIMARY, "Source changed during conversion")
    base.require(digest.hexdigest() == T2_SHA256, "Unexpected T2 layout or output bytes")
    return dict(format="MCAQ-T2", bytes=written, sha256=digest.hexdigest(), pleSHA256=base.PLE,
                pleBytes=base.PLE_SIZE, sourceSHA256=base.PRIMARY, projections=120*256,
                packedBytes=120*base.TENSOR, metadataOffset=base.HEADER)


def verify_pair(primary, ple, trusted_sha=T2_SHA256):
    base.require(primary.stat().st_size == base.SIZE + base.HEADER and
                 ple.stat().st_size == base.PLE_SIZE, "Incomplete T2 pair")
    with primary.open("rb") as f:
        base.require(f.read(base.HEADER) == make_header(), "Invalid T2 directory")
    base.require(base.digest(primary) == trusted_sha and base.digest(ple) == base.PLE,
                 "T2 volume digest mismatch")


def publish(primary, ple, lib, target, workers=4):
    return base.publish_verified(primary, ple, lib, target, workers, encode, verify_pair, T2_SHA256)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    for key in ("primary", "ple", "codec", "destination"):
        cli.add_argument(key, type=Path)
    cli.add_argument("--workers", type=int, default=4)
    args = cli.parse_args()
    print(json.dumps(publish(args.primary, args.ple, args.codec, args.destination, args.workers), indent=2))
