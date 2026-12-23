"""Mark an immutable Code v2 tensor payload for the W01 recall experiment."""
import argparse
import hashlib
import os
from pathlib import Path
import shutil
import struct
import tempfile

import reranker as rr
from calibrate import digest, require

KEY = b"mca.draft.recall"
VERSION = b"W01/64/16/256/32768/248320/1"


def metadata(residual=None):
    fields = [(KEY, VERSION)]
    if residual is not None:
        rr.decode(residual, version="R02")
        fields.extend([(rr.KEY.encode(), residual.encode()), (b"mca.draft.variant", b"W01-R02-student01")])
    payload = b"".join(struct.pack("<Q", len(k)) + k + struct.pack("<IQ", 8, len(v)) + v
                       for k, v in fields)
    require(len(payload) % 32 == 0, "invalid recall metadata alignment")
    return payload, len(fields)


def export(source, out, residual=None):
    require(out.suffix == ".gguf" and not out.exists(), "choose new GGUF")
    require(digest(source) == rr.BASE, "expected original Code v2")
    # Aligned metadata preserves every original tensor and its relative offset.
    entry, fields = metadata(residual)
    with tempfile.TemporaryDirectory(dir=out.parent) as tmp:
        dst = Path(tmp) / "recall.gguf"
        with source.open("rb") as src, dst.open("xb") as stream:
            magic, v, n, m = struct.unpack("<4sIQQ", src.read(24))
            require(magic == b"GGUF" and v == 3, "expected GGUF v3")
            stream.write(struct.pack("<4sIQQ", magic, v, n, m + fields))
            stream.write(entry)
            shutil.copyfileobj(src, stream, 1 << 20)
        with source.open("rb") as src, dst.open("rb") as after:
            src.seek(24)
            after.seek(24 + len(entry))
            require(hashlib.file_digest(src, "sha256").digest() ==
                    hashlib.file_digest(after, "sha256").digest(), "tensor payload changed")
        os.link(dst, out)
    return digest(out)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("out", type=Path)
    print(export(**vars(parser.parse_args())))
