"""Lossless MCAQ-T1 primary writer. The PLE volume is byte-compatible and reusable."""
from concurrent.futures import ThreadPoolExecutor
import argparse
import ctypes as c
import hashlib
import json
import os
from pathlib import Path
import struct
import tempfile

PRIMARY = "e9e21a445df8efd4824ec5dc7c5a907cc9c84d17e48ed7760d698efbcf225089"
PLE = "419b93856e79a6f2338160d98d3b6b75042c57786af92c3010405b7b808dc4b4"
T1_SHA256 = "75b39ef9d60d442ba938c83da6682e7a0044064b4b9455caea3c50756363fb11"
SIZE = 12922970208
PLE_SIZE = 11520258240
FIRST = 359859296
HEADER = (-FIRST) % 16384
STRIDE = 344064
TENSOR = 256 * STRIDE
MAGIC = b"MCAQT001"
FIELDS = struct.Struct("<8s8I4Q32s32s120Q")


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def positions():
    # Pinned to the two source hashes above. Gate/up alternate, down follows all pairs.
    # In this checkpoint logical layers 8 and 9 follow layer 15 on disk.
    order = (*range(8), 14, 15, *range(8, 14), *range(16, 40))
    return tuple(FIRST + TENSOR * (2*l + i if i < 2 else 80 + l)
                 for l in order for i in range(3))


def make_header(offsets):
    require(tuple(offsets) == positions(), "Unexpected tensor directory")
    fields = FIELDS.pack(MAGIC, HEADER, 1, 40, 256, 3, STRIDE, 336, 256,
                         SIZE + HEADER, PLE_SIZE, FIRST + HEADER, 120*TENSOR,
                         bytes.fromhex(PRIMARY), bytes.fromhex(PLE),
                         *(v + HEADER for v in offsets))
    return fields.ljust(HEADER, b"\0")


def check_header(header, size):
    require(size == SIZE + HEADER and header == make_header(positions()), "Bad T1 header or length")


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def verify_pair(primary, ple, trusted_sha):
    """Run on import, before either new volume is exposed to a model loader."""
    require(primary.stat().st_size == SIZE + HEADER and ple.stat().st_size == PLE_SIZE,
            "Incomplete T1 pair")
    with primary.open("rb") as f:
        check_header(f.read(HEADER), os.fstat(f.fileno()).st_size)
    require(digest(primary) == trusted_sha and digest(ple) == PLE, "T1 volume digest mismatch")


def load_codec(lib):
    dll = c.CDLL(str(lib.resolve()))
    dll.mcaq_offsets.argtypes = [c.c_char_p, c.POINTER(c.c_uint64), c.c_size_t]
    dll.mcaq_pack.argtypes = [c.c_uint, c.c_char_p, c.c_void_p, c.c_size_t]
    return dll


def encode(primary, ple, lib, emit, workers=4, progress=None):
    require(1 <= workers <= 8, "Invalid worker limit")
    require(primary.stat().st_size == SIZE and ple.stat().st_size == PLE_SIZE, "Invalid volume sizes")
    require(digest(primary) == PRIMARY and digest(ple) == PLE, "Mismatched source volumes")
    codec = load_codec(lib)
    offsets = (c.c_uint64 * 120)()
    require(codec.mcaq_offsets(os.fsencode(primary), offsets, len(offsets)), "Wrong Q2_K dimensions")
    header = make_header(offsets)
    out = hashlib.sha256()
    source = hashlib.sha256()
    written = 0

    def write(data):
        nonlocal written
        emit(data)
        out.update(data)
        written += len(data)

    def tile(job):
        part, data = job
        result = c.create_string_buffer(STRIDE)
        require(codec.mcaq_pack(part, data, result, len(data)), "HTP inverse mismatch")
        return result.raw

    with primary.open("rb") as f, ThreadPoolExecutor(max_workers=workers) as pool:
        def read(n):
            data = f.read(n)
            require(len(data) == n, "Source truncated")
            source.update(data)
            return data

        def copy_to(limit):
            while f.tell() < limit:
                write(read(min(4 << 20, limit - f.tell())))

        write(header)
        copy_to(FIRST)
        for j, (offset, index) in enumerate(sorted((off, i) for i, off in enumerate(offsets))):
            require(f.tell() == offset, "Noncontiguous expert bank")
            for _ in range(8):
                raw = [read(STRIDE) for _ in range(32)]
                for packed in pool.map(tile, ((index % 3, x) for x in raw)):
                    write(packed)
            if progress:
                progress(j+1, written)
        copy_to(SIZE)
        require(not f.read(1) and source.hexdigest() == PRIMARY, "Source changed during conversion")
    check_header(header, written)
    require(out.hexdigest() == T1_SHA256, "Unexpected HTP layout or output bytes")
    return dict(format="MCAQ-T1", bytes=written, sha256=out.hexdigest(), pleSHA256=PLE,
                pleBytes=PLE_SIZE, sourceSHA256=PRIMARY, projections=120*256,
                packedBytes=120*TENSOR, metadataOffset=HEADER)


def publish(primary, ple, lib, target, workers=4):
    return publish_verified(primary, ple, lib, target, workers, encode, verify_pair, T1_SHA256)


def publish_verified(primary, ple, lib, target, workers, encoder, verify, trusted_sha):
    # A failed write, interleaved publisher or corrupt readback never replaces an existing model.
    require(target.suffix == ".mcaq", "Choose a .mcaq primary")
    if target.exists() or target.is_symlink():
        raise FileExistsError(target)
    companion = target.with_suffix(".ple")
    if companion.is_symlink() or (companion.exists() and not companion.samefile(ple)):
        raise FileExistsError(companion)
    with tempfile.TemporaryDirectory(dir=target.parent, prefix=".mcaq-") as temp:
        stage = Path(temp) / "model.mcaq"
        with stage.open("xb") as f:
            info = encoder(primary, ple, lib, f.write, workers)
            f.flush()
            os.fsync(f.fileno())
        verify(stage, ple, trusted_sha)
        # Publish the immutable PLE by reference. If interrupted here a retry reuses
        # that same inode. The primary is the commit point for the two-volume set.
        if not companion.exists():
            os.link(ple.resolve(strict=True), companion)
        require(not companion.is_symlink() and companion.samefile(ple), "Wrong PLE binding")
        os.link(stage, target)
        return info


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    for key in ("primary", "ple", "codec", "destination"):
        cli.add_argument(key, type=Path)
    cli.add_argument("--workers", type=int, default=4)
    args = cli.parse_args()
    print(json.dumps(publish(args.primary, args.ple, args.codec, args.destination, args.workers), indent=2))
