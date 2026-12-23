"""Resumable offline Q2_K conversion. Each batch binds its inputs and model coordinates."""
import argparse
from concurrent.futures import ThreadPoolExecutor, wait, FIRST_COMPLETED
import hashlib
import json
import os
from pathlib import Path
import shutil
import struct
import tempfile
import time

import torch

import overlay
import pilot
import q2v2
import teacher
from storage import pack_t1 as layout

COUNT = 8
RECORD = struct.Struct("<8sBBH32s32s32s")
BODY = COUNT * 3 * layout.STRIDE
SIZE = RECORD.size + BODY + 32
MAGIC = b"MCAQ2B02"


def keys():
    return [(layer, start) for layer in range(40) for start in range(0, 256, COUNT)]


def path_for(directory, layer, start):
    if not 0 <= layer < 40 or not 0 <= start < 256 or start % COUNT:
        raise ValueError("Invalid batch coordinates")
    return directory / f"{layer:02}-{start:03}.q2"


def unpack(data, layer, start, identity):
    if len(data) != SIZE or overlay.digest(data[:-32]) != data[-32:]:
        raise ValueError(f"Bad batch length or checksum {layer}/{start}")
    magic, l, e, mask, tag, gu, down = RECORD.unpack_from(data)
    if ((magic, l, e, tag) != (MAGIC, layer, start, identity)
            or mask >= 1 << COUNT):
        raise ValueError("Incompatible recipe or coordinates")
    return data[RECORD.size:-32], dict(layer=l, start=e, mask=mask,
                                       gateUp=gu.hex(), down=down.hex(), sha=data[-32:].hex())


def read(directory, key, identity):
    f = path_for(directory, *key)
    if f.is_symlink():
        raise ValueError("Unexpected batch symlink")
    with f.open("rb") as stream:
        return unpack(stream.read(SIZE+1), *key, identity)


def publish(dest, data, check):
    if dest.exists() or dest.is_symlink():
        raise FileExistsError(dest)
    fd, name = tempfile.mkstemp(dir=dest.parent)
    try:
        with os.fdopen(fd, "wb") as stream:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
        check(Path(name).read_bytes())
        os.link(name, dest)
    finally:
        Path(name).unlink(missing_ok=True)


def fetch(index, key, cache=None):
    l, start = key
    parts = []
    for part, length in (("gate_up_proj", 2*COUNT*teacher.UNIT), ("down_proj", COUNT*teacher.UNIT)):
        src = cache / f"first-{l}-{start}-{part}.bf16" if cache else None
        if src and src.is_file():
            if src.stat().st_size != length:
                raise ValueError("Invalid range cache length")
            raw = src.read_bytes()
            if teacher.sha(raw) != src.with_suffix(".sha").read_text():
                raise ValueError("Corrupt range cache")
        else:
            raw = teacher.projection(index, l, part, start, COUNT)
        if len(raw) != length:
            raise ValueError("Invalid BF16 projection")
        parts.append(raw)
    return parts


def matrices(parts, start):
    gu, down = [torch.frombuffer(bytearray(b), dtype=torch.bfloat16).reshape(COUNT, -1)
                for b in parts]
    for i in range(COUNT):
        g, u = gu[i].float().reshape(2, 512, 2048)
        yield start+i, [g, u, down[i].float().reshape(2048, 512)]


def convert(key, parts, identity, cal, fit, pack, pool, device, adjust):
    l, start = key
    packed = bytearray()
    mask = 0
    for e, triplet, adjusted in q2v2.convert_batch(
            matrices(parts, start), cal[l], fit[l], pack, pool, device, adjust=adjust):
        if e != start + len(packed)//(3*layout.STRIDE):
            raise ValueError("Unexpected expert order")
        packed.extend(b"".join(triplet))
        mask |= int(adjusted) << (e-start)
    blob = RECORD.pack(MAGIC, l, start, mask, identity, *map(overlay.digest, parts)) + packed
    return blob + overlay.digest(blob)


def recipe(args):
    cal, fit = [layout.digest(path) for path in (args.cal, args.fit)]
    if cal == fit or layout.digest(args.index) != teacher.INDEX_SHA256:
        raise ValueError("Duplicate calibration or wrong teacher index")
    modules = (q2v2, q2v2.refit, pilot, teacher)
    sources = {m.__name__: layout.digest(Path(m.__file__)) for m in modules}
    return dict(version=2, primary=layout.PRIMARY, ple=layout.PLE, teacher=teacher.REVISION,
                index=teacher.INDEX_SHA256, cal=cal, fit=fit, ggml=layout.digest(args.library),
                device=args.device, adjustDown=args.adjust_down,
                torch=str(torch.__version__), sources=sources,
                converter=layout.digest(Path(__file__)), quant=layout.digest(Path(__file__).with_name("quant.py")))


def prepare(directory, config):
    directory.mkdir(exist_ok=True, parents=True)
    recipe_path = directory / "recipe.json"
    data = json.dumps(config, sort_keys=True, indent=2).encode()
    if not recipe_path.exists():
        publish(recipe_path, data, lambda b: json.loads(b))
    if recipe_path.read_bytes() != data:
        raise ValueError("Recipe changed, use a separate output directory")
    identity = overlay.digest(data)
    remaining = []
    for key in keys():
        if path_for(directory, *key).exists():
            read(directory, key, identity)
        else:
            remaining.append(key)
    return identity, remaining


def run(args):
    torch.set_num_threads(1)
    torch.backends.cuda.matmul.allow_tf32 = False
    cfg = recipe(args)
    folder = args.output
    identity, todo = prepare(folder, cfg)
    if shutil.disk_usage(folder).free < len(todo)*SIZE + (512 << 20):
        raise OSError("Insufficient disk space for remaining batches")
    print("recipe", identity.hex(), "remaining", len(todo)*COUNT, flush=True)
    if not todo:
        return
    raw = args.index.read_bytes()
    if teacher.sha(raw) != teacher.INDEX_SHA256:
        raise ValueError("Index changed")
    index = json.loads(raw)["weight_map"]
    cal = pilot.load_trace(args.cal, "cpu")
    fit = pilot.load_trace(args.fit, "cpu")
    pack = q2v2.quantizer(args.library)
    if recipe(args) != cfg:
        raise ValueError("Inputs changed before conversion")
    started = time.monotonic()
    total = len(todo)
    pending = {}
    failures = {}
    with ThreadPoolExecutor(args.workers) as cpu, ThreadPoolExecutor(args.downloads) as net:
        try:
            while todo or pending:
                if (folder/"STOP").exists():
                    print("Stopped between batches", flush=True)
                    return
                while todo and len(pending) < args.downloads + 2:
                    key = todo.pop(0)
                    pending[net.submit(fetch, index, key, args.cache)] = key
                jobs, _ = wait(pending, return_when=FIRST_COMPLETED)
                for job in jobs:
                    key = pending.pop(job)
                    try:
                        parts = job.result()
                    except RuntimeError as exc:
                        failures[key] = failures.get(key, 0)+1
                        print("retry", key, failures[key], type(exc).__name__, flush=True)
                        if failures[key] >= 5:
                            raise
                        todo.append(key)
                        continue
                    if shutil.disk_usage(folder).free < SIZE + (512 << 20):
                        raise OSError("Free space below reserve")
                    blob = convert(key, parts, identity, cal, fit, pack, cpu, args.device, args.adjust_down)
                    publish(path_for(folder, *key), blob, lambda b: unpack(b, *key, identity))
                    n = total - len(todo) - len(pending)
                    print("done", (len(keys())-total+n)*COUNT, "layer", key[0], "start", key[1],
                          "elapsed", round(time.monotonic()-started, 2), flush=True)
        finally:
            for job in pending:
                job.cancel()
    print("all batches complete", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("index", "cal", "fit", "output", "library"):
        parser.add_argument("--"+name, required=True, type=Path)
    parser.add_argument("--cache", type=Path)
    parser.add_argument("--device", choices=["cpu", "cuda"], default="cpu")
    parser.add_argument("--adjust-down", action="store_true", help="Experimental Down refit")
    parser.add_argument("--workers", type=int, choices=range(1, 9), default=6)
    parser.add_argument("--downloads", type=int, choices=range(1, 7), default=5)
    run(parser.parse_args())
