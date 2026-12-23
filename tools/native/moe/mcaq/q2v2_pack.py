"""Verify all Q2V2 batches, then assemble either ordinary GGUF or verified T1 tiles."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import ctypes as c
import hashlib
import json
import os
from pathlib import Path
import shutil
import tempfile

import q2v2_batches as batches
from storage import pack_t1 as base
from teacher import REVISION, INDEX_SHA256


def catalog(folder, recipe_sha):
    data = (folder/"recipe.json").read_bytes()
    identity = hashlib.sha256(data).digest()
    cfg = json.loads(data)
    if (identity.hex() != recipe_sha or cfg["version"] != 2 or cfg["teacher"] != REVISION
            or cfg["primary"] != base.PRIMARY or cfg["ple"] != base.PLE
            or cfg["index"] != INDEX_SHA256 or type(cfg.get("adjustDown")) is not bool):
        raise ValueError("Incompatible conversion recipe")
    rows = {}
    for key in batches.keys():
        _, rows[key] = batches.read(folder, key, identity)
        if not cfg["adjustDown"] and rows[key]["mask"]:
            raise ValueError("Unexpected Down adjustment")
    return identity, rows


def projection(folder, layer, part, identity, rows):
    """Read in logical expert order, independent of the unusual layer order on disk."""
    if not 0 <= layer < 40 or not 0 <= part < 3:
        raise ValueError("Invalid projection")
    for start in range(0, 256, batches.COUNT):
        key = layer, start
        raw, info = batches.read(folder, key, identity)
        if info != rows[key]:
            raise ValueError("Batch changed during assembly")
        for i in range(batches.COUNT):
            at = (i*3 + part)*base.STRIDE
            yield raw[at:at+base.STRIDE]


def header_for(gguf_sha):
    # The layout and payload are T1, but the input digest MUST name the new Q2 model.
    data = bytearray(base.make_header(base.positions()))
    digest = bytes.fromhex(gguf_sha)
    if len(digest) != 32 or digest.hex() == base.PRIMARY:
        raise ValueError("Expected a distinct effective Q2_K identity")
    data[72:104] = digest
    return bytes(data)


class TileDigest:
    """Repeat assembly without a second physical volume, hashing the final header first."""
    def __init__(self, effective):
        self.header = header_for(effective)
        self.check = hashlib.sha256(self.header)
        self.pos = 0
        self.sealed = False

    def tell(self):
        return self.pos

    def seek(self, where):
        if where != 0 or self.pos != base.SIZE + base.HEADER:
            raise ValueError("Unexpected volume length or seek")
        self.pos = 0
        self.sealed = True

    def write(self, buf):
        if self.pos == 0:
            if buf != (self.header if self.sealed else bytes(base.HEADER)):
                raise ValueError("T1 header changed")
        elif self.sealed:
            raise ValueError("Unexpected bytes after header")
        else:
            self.check.update(buf)
        self.pos += len(buf)


def convert(primary, folder, identity, rows, codec, out, tiled):
    offsets = (c.c_uint64 * 120)()
    if (not codec.mcaq_offsets(os.fsencode(primary), offsets, 120)
            or tuple(offsets) != base.positions()):
        raise ValueError("Source projection directory mismatch")
    original, gguf = hashlib.sha256(), hashlib.sha256()
    banks = {}
    if tiled:
        out.write(bytes(base.HEADER))

    def pack(item):
        part, block = item
        tile = c.create_string_buffer(base.STRIDE)
        if len(block) != base.STRIDE or not codec.mcaq_pack(part, block, tile, len(block)):
            raise ValueError("Failed HTP roundtrip")
        return tile.raw

    with primary.open("rb") as f, ThreadPoolExecutor(4) as pool:
        def copy_until(end):
            while f.tell() < end:
                data = f.read(min(end-f.tell(), 4 << 20))
                if not data:
                    raise ValueError("Truncated primary")
                original.update(data)
                gguf.update(data)
                out.write(data)

        copy_until(base.FIRST)
        for index in sorted(range(120), key=offsets.__getitem__):
            layer, part = divmod(index, 3)
            if f.tell() != offsets[index]:
                raise ValueError("Unaligned source tensor")
            tile_sha = hashlib.sha256()
            reader = projection(folder, layer, part, identity, rows)
            for _ in range(256 // batches.COUNT):
                raw = [next(reader) for _ in range(batches.COUNT)]
                original.update(f.read(len(raw)*base.STRIDE))
                for matrix, tile in zip(raw, pool.map(pack, ((part, data) for data in raw))):
                    gguf.update(matrix)
                    tile_sha.update(tile)
                    out.write(tile if tiled else matrix)
            banks[f"{layer}.{part}"] = tile_sha.hexdigest()
        copy_until(base.SIZE)
        if f.read(1) or original.hexdigest() != base.PRIMARY:
            raise ValueError("Primary changed while packing")
    expected = base.SIZE + (base.HEADER if tiled else 0)
    if out.tell() != expected:
        raise ValueError("Incomplete expert bank")
    if tiled:
        out.seek(0)
        out.write(header_for(gguf.hexdigest()))
    return gguf.hexdigest(), banks


def build(args):
    folder = args.output
    if folder.exists() or folder.is_symlink():
        raise FileExistsError(folder)
    primary, ple = args.primary, args.ple
    identity, rows = catalog(args.batches, args.recipe)
    if shutil.disk_usage(folder.parent).free < base.SIZE + (512 << 20):
        raise OSError("Insufficient space for primary and reserve")
    if (primary.stat().st_size != base.SIZE or ple.stat().st_size != base.PLE_SIZE
            or base.digest(primary) != base.PRIMARY or base.digest(ple) != base.PLE):
        raise ValueError("Wrong HEXQ2K input pair")
    codec = base.load_codec(args.codec)
    with tempfile.TemporaryDirectory(dir=folder.parent, prefix=".q2v2-") as tmp:
        stage = Path(tmp) / "volume"
        stage.mkdir()
        pattern = "Qwen4-MCAQ-Q2V2-{:05}-of-00002.gguf"
        first = stage / ("model.mcaq" if args.tiled else pattern.format(1))
        second = stage / ("model.ple" if args.tiled else pattern.format(2))
        os.link(ple.resolve(strict=True), second)
        with first.open("xb") as out:
            effective, tiles = convert(primary, args.batches, identity, rows, codec, out, args.tiled)
            out.flush()
            os.fsync(out.fileno())
        written = base.digest(first)
        if args.tiled:
            with first.open("rb") as f:
                if f.read(base.HEADER) != header_for(effective):
                    raise ValueError("Unexpected T1 source binding")
            # Independently re-encode to a hash sink to catch output corruption.
            sink = TileDigest(effective)
            same, _ = convert(primary, args.batches, identity, rows, codec, sink, True)
            if same != effective or not sink.sealed or sink.check.hexdigest() != written:
                raise ValueError("Tile volume readback failed")
        elif written != effective:
            raise ValueError("GGUF readback failed")
        if not second.samefile(ple) or base.digest(second) != base.PLE:
            raise ValueError("Wrong PLE")
        result = dict(format="T1-Q2V2" if args.tiled else "GGUF-Q2V2", recipe=args.recipe,
                      primary=written, effectiveGGUF=effective, ple=base.PLE, base=base.PRIMARY,
                      experts=10240, projections=30720, codec=base.digest(args.codec),
                      adjusted=sum(row["mask"].bit_count() for row in rows.values()),
                      tiles=tiles, batches=list(rows.values()))
        with (stage/"manifest.json").open("x") as f:
            json.dump(result, f, indent=2)
            f.flush()
            os.fsync(f.fileno())
        if folder.exists() or folder.is_symlink():
            raise FileExistsError(folder)
        stage.rename(folder)
    return written


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("primary", "ple", "batches", "codec", "output"):
        parser.add_argument("--"+name, required=True, type=Path)
    parser.add_argument("--recipe", required=True)
    parser.add_argument("--tiled", action="store_true")
    print(build(parser.parse_args()))
