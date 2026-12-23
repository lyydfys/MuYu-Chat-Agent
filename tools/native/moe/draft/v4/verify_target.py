"""Verify the complete local target and fingerprint raw GGUF tokenizer metadata."""
from __future__ import annotations

import argparse
import hashlib
import json
import struct
from datetime import datetime, timezone
from pathlib import Path

from capture_teacher import TARGET_FILES, ROOT, digest


def number(stream, fmt):
    return struct.unpack(fmt, stream.read(struct.calcsize(fmt)))[0]


def string(stream):
    count = number(stream, "<Q")
    if count > 2**26:
        raise ValueError("invalid GGUF string size")
    data = stream.read(count)
    if len(data) != count:
        raise ValueError("truncated GGUF string")
    return data


def skip(stream, kind, count=1):
    sizes = {0: 1, 1: 1, 2: 2, 3: 2, 4: 4, 5: 4, 6: 4, 7: 1, 10: 8, 11: 8, 12: 8}
    if count > 2**26:
        raise ValueError("invalid array size")
    if kind in sizes:
        stream.seek(count * sizes[kind], 1)
    elif kind == 8:
        for _ in range(count):
            string(stream)
    elif kind == 9 and count == 1:
        element, length = struct.unpack("<IQ", stream.read(12))
        if element == 9:
            raise ValueError("nested GGUF arrays are unsupported")
        skip(stream, element, length)
    else:
        raise ValueError(f"unexpected GGUF type {kind}")


def tokenizer(path):
    fields = {}
    fingerprint = hashlib.sha256()
    with path.open("rb") as f:
        magic, version, tensors, fields_count = struct.unpack("<4sIQQ", f.read(24))
        if magic != b"GGUF" or version != 3 or not (0 < fields_count < 65536 and tensors):
            raise ValueError("invalid target GGUF header")
        for _ in range(fields_count):
            start = f.tell()
            name = string(f).decode("utf-8")
            kind = number(f, "<I")
            skip(f, kind)
            end = f.tell()
            if name.startswith("tokenizer."):
                if name in fields:
                    raise ValueError("duplicate GGUF tokenizer field")
                f.seek(start)
                data = f.read(end - start)
                if len(data) != end - start:
                    raise ValueError("truncated metadata")
                fingerprint.update(data)
                fields[name] = hashlib.sha256(data).hexdigest()
    if not {"tokenizer.ggml.tokens", "tokenizer.ggml.merges"} <= set(fields):
        raise ValueError("incomplete tokenizer")
    return dict(algorithm="SHA256 of concatenated raw tokenizer.* entries in GGUF order",
                sha256=fingerprint.hexdigest(), fields=fields)


def verify(out):
    if out.exists():
        raise FileExistsError(out)
    checked = []
    for expected in TARGET_FILES:
        path = Path(expected["path"])
        stamp = path.stat()
        if stamp.st_size != expected["bytes"] or digest(path) != expected["sha256"]:
            raise ValueError(f"target identity mismatch {path}")
        if path.stat().st_mtime_ns != stamp.st_mtime_ns:
            raise RuntimeError("target changed during verification")
        checked.append({**expected, "mtime_ns": stamp.st_mtime_ns})
        print(path.name, "PASS", flush=True)
    record = dict(shards=checked, tokenizer=tokenizer(Path(checked[0]["path"])),
                  verified_utc=datetime.now(timezone.utc).isoformat(),
                  verifier_sha256=digest(Path(__file__)))
    with out.open("x", encoding="utf-8") as f:
        json.dump(record, f, indent=2)
    print("tokenizer", record["tokenizer"]["sha256"], flush=True)


def validate_receipt(receipt):
    obj = json.loads(receipt.read_text(encoding="utf-8"))
    if len(obj["shards"]) != len(TARGET_FILES):
        raise ValueError("incorrect target shard count")
    for entry, expected in zip(obj["shards"], TARGET_FILES, strict=True):
        stamp = Path(expected["path"]).stat()
        if (entry != {**expected, "mtime_ns": stamp.st_mtime_ns}
                or stamp.st_size != expected["bytes"]):
            raise ValueError("target changed since full verification")
    if obj["tokenizer"] != tokenizer(Path(TARGET_FILES[0]["path"])):
        raise ValueError("tokenizer changed")
    return obj


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=ROOT / "verified-target.json")
    verify(parser.parse_args().out)
