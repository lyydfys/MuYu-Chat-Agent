"""Fetch only the two pinned attention tensors, never the entire checkpoint."""
import hashlib
from pathlib import Path
import sys
from urllib.request import Request, urlopen

from kv_probe import HASHES


REVISION = "2840e39d4ab71e0b7fc34c9ee2b3acfcae134a12"
URL = ("https://huggingface.co/Nanbeige/Nanbeige4.3-3B/resolve/"
       + REVISION + "/model-00001-of-00002.safetensors")


def fetch(folder):
    folder.mkdir(parents=True, exist_ok=True)
    for name, offset in (("k", 198193152), ("v", 279982080)):
        start = 18536 + offset
        length = 1024 * 3072 * 2
        span = f"{start}-{start + length - 1}"
        dest = folder / (name + ".bf16")
        if dest.exists():
            if dest.stat().st_size != length or hashlib.sha256(dest.read_bytes()).hexdigest() != HASHES[name]:
                raise ValueError(f"Existing weight mismatch at {dest}")
            continue
        with urlopen(Request(URL, headers={"Range": "bytes=" + span}), timeout=90) as response:
            if response.status != 206 or response.headers["Content-Range"] != f"bytes {span}/4998795368":
                raise ValueError("Unexpected response range")
            data = response.read(length + 1)
        if len(data) != length or hashlib.sha256(data).hexdigest() != HASHES[name]:
            raise ValueError("Unexpected tensor contents")
        with dest.open("xb") as output:
            output.write(data)


if __name__ == "__main__":
    fetch(Path(sys.argv[1]))
