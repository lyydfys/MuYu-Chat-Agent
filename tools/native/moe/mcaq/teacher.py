"""Read a bounded BF16 expert range from the pinned official checkpoint."""
import hashlib
import json
import re
import struct
import time
from functools import lru_cache
from pathlib import Path

import requests
import urllib3

REVISION = "c93e56b88723044caa5fb44d752795e41f7a0cc8"
INDEX_SHA256 = "0e83dee470bca51ebfd44394ac57cd7136e3ce497660af7c47c171348242e947"
ROOT = f"https://huggingface.co/Qwen/Qwen4-35B-A3B/resolve/{REVISION}/"
PREFIX = "model.language_model.layers."
UNIT = 2 * 2048 * 512


def sha(data):
    return hashlib.sha256(data).hexdigest()


def fetch(file, start, length):
    if not re.fullmatch(r"model-\d{5}-of-00033\.safetensors", file):
        raise ValueError("Unexpected model shard")
    stop = start + length - 1
    if start < 0 or not 0 < length <= 64 << 20:
        raise ValueError("Range outside transfer budget")
    for retry in range(3):
        try:
            with requests.get(ROOT + file, stream=True, timeout=(12, 45), headers={
                "Range": f"bytes={start}-{stop}", "Accept-Encoding": "identity"
            }) as response:
                content = response.headers.get("Content-Range", "")
                match = re.fullmatch(rf"bytes {start}-{stop}/(\d+)", content)
                if response.status_code != 206 or not match or int(match[1]) <= stop:
                    raise ValueError(f"Unexpected HTTP {response.status_code}, range {content[:70]}")
                buf = response.raw.read(length + 1)
                if len(buf) != length:
                    raise ValueError("Short or oversized range")
                return buf, int(match[1])
        except (requests.RequestException, urllib3.exceptions.HTTPError, ValueError, OSError) as err:
            if retry == 2:
                raise RuntimeError(f"{file} range {start}-{stop}: {type(err).__name__}") from None
            time.sleep(2 ** retry)


@lru_cache(maxsize=33)
def header(file):
    block, size = fetch(file, 0, 65536)
    n, = struct.unpack_from("<Q", block)
    if not 0 < n <= 65528:
        raise ValueError("Invalid safetensors header")
    return json.loads(block[8:8+n]), n + 8, size


def projection(index, layer, part, first, count):
    if not 0 <= layer < 40 or not 0 <= first < first + count <= 256:
        raise ValueError("Invalid expert interval")
    rows, cols = {"gate_up_proj": (1024, 2048), "down_proj": (2048, 512)}[part]
    key = f"{PREFIX}{layer}.mlp.experts.{part}"
    file = index[key]
    meta, offset, size = header(file)
    t = meta[key]
    lo, hi = t["data_offsets"]
    stride = rows * cols * 2
    if (t["dtype"] != "BF16" or t["shape"] != [256, rows, cols]
            or lo < 0 or hi - lo != 256 * stride or offset + hi > size):
        raise ValueError("Invalid BF16 tensor descriptor")
    buf, total = fetch(file, offset + lo + first * stride, count * stride)
    if total != size:
        raise ValueError("Changed shard length")
    return buf

def retrieve(directory, index, choices, workers=3):
    """Fetch only selected experts. Per-expert files are resumable across interrupted runs."""
    import concurrent.futures
    import os
    import tempfile
    if not 1 <= workers <= 6 or len(choices) != 40:
        raise ValueError("Expected 40 layers and 1..6 workers")
    directory = Path(directory)
    directory.mkdir(parents=True, exist_ok=True)
    if any(not row or len(row) > 256 or len(set(row)) != len(row)
           or any(not 0 <= i < 256 for i in row) for row in choices):
        raise ValueError("Invalid expert selection")
    config = {"revision": REVISION, "selection": choices}
    target = directory / "selection.json"
    if target.exists() and json.loads(target.read_bytes()) != config:
        raise ValueError("Use a separate directory for each selection")
    if not target.exists():
        target.write_text(json.dumps(config), encoding="utf8")

    def job(key):
        l, e = key
        name = directory / f"{l:02}-{e:03}.bf16"
        stamp = name.with_suffix(".sha256")
        if name.exists() and stamp.exists():
            if name.stat().st_size != UNIT*3 or stamp.read_text() != sha(name.read_bytes()):
                raise ValueError(f"Corrupt cache record {name.name}")
            return
        data = b"".join(projection(index, l, op, e, 1) for op in ("gate_up_proj", "down_proj"))
        with tempfile.NamedTemporaryFile(dir=directory, delete=False) as tmp:
            tmp.write(data)
        os.replace(tmp.name, name)
        stamp.write_text(sha(data), encoding="ascii")
        print("fetched", l, e, flush=True)

    # Cache record hashes are local integrity checks, not full upstream shard digests.
    with concurrent.futures.ThreadPoolExecutor(workers) as pool:
        list(pool.map(job, [(l, e) for l, row in enumerate(choices) for e in row]))


def choose(trace, count):
    """Rank only on calibration activations. Never read the held-out corpus."""
    import numpy as np
    if not 1 <= count <= 256:
        raise ValueError("Invalid number of experts per layer")
    importance = np.zeros((40, 256), dtype=np.float64)
    seen = [0] * 40
    with Path(trace).open("rb") as stream:
        while block := stream.read(8):
            i, n = struct.unpack("<ii", block)
            if not 0 <= i < 40 or not 0 < n <= 512:
                raise ValueError("Invalid trace")
            stream.seek(n*2048*4, 1)
            logits = np.fromfile(stream, "<f4", n*256).reshape(n, 256)
            if not np.isfinite(logits).all():
                raise ValueError("Nonfinite router")
            ids = np.argsort(-logits, axis=1, kind="stable")[:, :8]
            scores = np.take_along_axis(logits, ids, axis=1)
            weights = np.exp(scores - scores.max(1, keepdims=True))
            weights /= weights.sum(1, keepdims=True)
            np.add.at(importance[i], ids.ravel(), weights.ravel()**2)
            seen[i] += n
    if len(set(seen)) != 1 or min(seen) < 16:
        raise ValueError("Incomplete trace")
    return np.argsort(-importance, axis=1, kind="stable")[:, :count].tolist()


if __name__ == "__main__":
    import argparse
    ap = argparse.ArgumentParser()
    ap.add_argument("--cal", type=Path, required=True)
    ap.add_argument("--out", type=Path, required=True)
    ap.add_argument("--count", type=int, default=2)
    ap.add_argument("--workers", type=int, default=3)
    args = ap.parse_args()
    choices = choose(args.cal, args.count)
    response = requests.get(ROOT + "model.safetensors.index.json", timeout=30)
    response.raise_for_status()
    if sha(response.content) != INDEX_SHA256:
        raise ValueError("Pinned model index changed")
    retrieve(args.out, response.json()["weight_map"], choices, args.workers)
