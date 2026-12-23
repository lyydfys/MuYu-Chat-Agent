"""MCAQ-B1 expert overlay. Unlisted projections are always served from the exact base."""
import hashlib
import os
from pathlib import Path
import struct
import tempfile

import numpy as np

MAGIC = b"MCAQB01\0"
HEADER = struct.Struct("<8sII32s32s20s32s")
ENTRY = struct.Struct("<HBBBB2xQ32s")
PAGE = 4096
SHAPES = ((512, 2048), (512, 2048), (2048, 512))
PROJECTIONS = ("gate", "up", "down")


def align(size):
    return ((size + PAGE - 1) // PAGE) * PAGE


def size(bits):
    if bits not in (3, 4):
        raise ValueError("Unsupported projection precision")
    return (1 << 15) * (2 + 4 * bits)


def digest(data):
    return hashlib.sha256(data).digest()


def key_ok(layer, expert):
    if not (0 <= layer < 40 and 0 <= expert < 256):
        raise ValueError("Invalid expert coordinates")


def unpack(data, bits, part):
    """32 weights per block. Signed offsets, FP16 scales then little-endian planes."""
    if len(data) != size(bits) or part not in (0, 1, 2):
        raise ValueError("Invalid projection size")
    n = 1 << 15
    scales = np.frombuffer(data, dtype="<f2", count=n).astype(np.float32)
    if not np.isfinite(scales).all():
        raise ValueError("Nonfinite quantization scales")
    values = np.zeros((n, 32), dtype=np.int8)
    for i in range(bits):
        plane = np.frombuffer(data, dtype=np.uint8, offset=n * (2 + 4*i), count=n*4)
        values |= np.unpackbits(plane, bitorder="little").reshape(n, 32).astype(np.int8) << i
    values -= 1 << (bits - 1)
    return (scales[:, None] * values).reshape(SHAPES[part])


def binding(hashes, revision):
    fields = [bytes.fromhex(s) for s in (*hashes, revision)]
    if list(map(len, fields)) != [32, 32, 20]:
        raise ValueError("Two base hashes and one teacher revision required")
    return fields


class Reader:
    def __init__(self, path, hashes, revision):
        self.file = open(path, "rb")
        self.entries = {}
        try:
            total = os.fstat(self.file.fileno()).st_size
            head = self.file.read(HEADER.size)
            if len(head) != HEADER.size:
                raise ValueError("Missing header")
            magic, count, start, a, b, rev, check = HEADER.unpack(head)
            if magic != MAGIC or [a, b, rev] != binding(hashes, revision):
                raise ValueError("Unexpected version, base or teacher")
            if not 1 <= count <= 10240 or start != align(HEADER.size + count*ENTRY.size):
                raise ValueError("Invalid index bounds")
            directory = self.file.read(start-HEADER.size)
            if (len(directory) != start-HEADER.size or digest(head[:-32]+directory) != check
                    or any(directory[count*ENTRY.size:])):
                raise ValueError("Damaged index")
            cursor = start
            for n in range(count):
                layer, expert, gate, up, down, offset, sha = ENTRY.unpack_from(directory, n*ENTRY.size)
                key_ok(layer, expert)
                key = layer, expert
                bits = gate, up, down
                if (gate != up or key in self.entries or offset != cursor
                        or any(directory[n*ENTRY.size+6:n*ENTRY.size+8])):
                    raise ValueError("Inconsistent projection directory")
                cursor += sum(map(size, bits))
                self.entries[key] = (offset, bits, sha)
            if cursor != total:
                raise ValueError("Incorrect file size")
        except BaseException:
            self.close()
            raise

    def packed(self, layer, expert):
        key_ok(layer, expert)
        entry = self.entries.get((layer, expert))
        if entry is None:
            return None
        offset, bits, sha = entry
        self.file.seek(offset)
        data = self.file.read(sum(map(size, bits)))
        if digest(data) != sha:
            raise ValueError("Damaged expert payload")
        cursor = 0
        parts = []
        for width in bits:
            end = cursor + size(width)
            parts.append(memoryview(data)[cursor:end])
            cursor = end
        return bits, parts

    def read(self, layer, expert):
        entry = self.packed(layer, expert)
        if entry is None:
            return None
        bits, blobs = entry
        return [unpack(blob, bits[i], i) for i, blob in enumerate(blobs)]

    def close(self):
        self.file.close()

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.close()


def write(path, hashes, revision, count, records):
    """Publish a complete new file only after verifying every record."""
    path = Path(path)
    if not 1 <= count <= 10240 or path.exists():
        raise ValueError("Invalid count or output already exists")
    start = align(HEADER.size + count * ENTRY.size)
    directory = bytearray(start-HEADER.size)
    fd, name = tempfile.mkstemp(dir=path.parent)
    try:
        with os.fdopen(fd, "w+b") as dst:
            dst.seek(start)
            seen = set()
            for layer, expert, bits, blobs in records:
                key_ok(layer, expert)
                if len(seen) >= count or (layer, expert) in seen or len(bits) != 3 or bits[0] != bits[1]:
                    raise ValueError("Duplicate or invalid projection")
                if list(map(len, blobs)) != list(map(size, bits)):
                    raise ValueError("Projection sizes mismatch")
                payload = b"".join(blobs)
                ENTRY.pack_into(directory, len(seen)*ENTRY.size, layer, expert, *bits,
                                dst.tell(), digest(payload))
                seen.add((layer, expert))
                dst.write(payload)
            if len(seen) != count:
                raise ValueError("Incomplete overlay")
            prefix = HEADER.pack(MAGIC, count, start, *binding(hashes, revision), bytes(32))[:-32]
            dst.seek(0)
            dst.write(prefix + digest(prefix+directory) + directory)
            dst.flush()
            os.fsync(dst.fileno())
        with Reader(name, hashes, revision) as reader:
            for key in reader.entries:
                reader.read(*key)
        os.link(name, path)
    finally:
        Path(name).unlink(missing_ok=True)
