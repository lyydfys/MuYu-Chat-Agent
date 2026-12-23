"""Generate exact MCA candidate inputs using the native tokenizer and reranker feature code."""
from pathlib import Path
import argparse
import struct
import subprocess
import tempfile
import time

import numpy as np
import torch
from safetensors.torch import save_file, load_file

from radix_model import (RUNS, TARGET_FILES, HERE, TEMP, WIDTH, Q8, Q8_SHA, POOL_SHA, read_json, save_json,
                         require_hash, digest, scores, lexical, read_tensors)
from adapt import Adapter
from build_cache import predictions, report, key
from fit_backbone import dataset
from evaluate_q8 import panel, family
from teacher_data import metadata, binary, check_questions, PANEL


def check_build():
    info = read_json(RUNS / "host/build.json")
    if info["format"] != "MCA-RADIX-HOST-01":
        raise ValueError("unknown host build")
    for item in info["inputs"] + [info["binary"], info["runner"]]:
        require_hash(Path(item["Path"]), item["Hash"].lower())
    return info


def native(tool, mode, payload):
    with tempfile.TemporaryDirectory(dir=RUNS) as tmp:
        raw = Path(tmp) / "inputs.bin"
        out = Path(tmp) / "out.bin"
        raw.write_bytes(payload)
        r = subprocess.run([str(tool), str(mode), str(raw), str(out)], capture_output=True, timeout=120)
        if r.returncode:
            raise RuntimeError(r.stderr[-640:].decode(errors="replace"))
        return out.read_bytes()


def tokenize(tool, items, prefix):
    questions = metadata()
    questions.update({f"{name}-000": text for name, text in check_questions().items()})
    questions.update({f"panel-{i:03d}": text for i, (_, text) in enumerate(PANEL)})
    raw = native(tool, TARGET_FILES[0]["path"], binary([questions[key(t)] for t in items]))
    ids = {}
    start = 0
    for task in items:
        n, = struct.unpack_from("<i", raw, start)
        if n != len(prefix[key(task)]) + 1:
            raise ValueError("prompt tokenization differs")
        ids[key(task)] = np.frombuffer(raw, dtype="<i4", offset=start+4, count=n)
        start += 4 + 4*n
    if len(raw) != start:
        raise ValueError("bad token count")
    return ids


def record_payload(history, prefix_len, candidates, logits):
    rows, width, count = candidates.shape
    if count != 16 or width != WIDTH or len(history) != prefix_len + rows + 1:
        raise ValueError("wrong block geometry")
    # Each input ends with the observed predecessor. Invalid tail rows are masked in all losses.
    samples = np.empty((rows, width), dtype=[("end", "<i4"), ("step", "<i4"),
                                             ("ids", "<f4", (16,)), ("score", "<f4", (16,))])
    samples["step"] = np.arange(width)
    samples["end"] = np.minimum(prefix_len + np.arange(rows)[:, None] + 1 + samples["step"], len(history) - 1)
    samples["ids"] = candidates
    samples["score"] = logits
    payload = struct.pack("<ii", len(history), rows * width) + history.astype("<i4").tobytes() + samples.tobytes()
    return payload, samples


@torch.no_grad()
def build(args):
    start = time.monotonic()
    torch.set_num_threads(2)
    info = check_build()
    tool = info["binary"]["Path"]
    if args.panel:
        dev, prefix, proof = panel()
        groups = {"panel": dev}
    else:
        groups, prefix, proof = dataset(args.long_count)
        if args.extra_only:
            groups = {"train": [t for t in groups["train"] if t.split.startswith("train-")
                                and int(t.split.split("-")[1]) >= args.start]}
    items = sum(groups.values(), [])
    if not items:
        raise ValueError("empty input")
    tokens = tokenize(tool, items, prefix)
    if args.candidate:
        record = read_json(args.candidate / "model.json")
        path, sha = args.candidate / record["output"], record["sha256"]
    else:
        path, sha = Q8, Q8_SHA
    print("loading Q8", path, len(items), flush=True)
    lex = lexical(items)
    net, sel = read_tensors(path, sha=sha)
    model = Adapter(net, 1, (), False)
    args.out.mkdir(exist_ok=False, parents=True)
    receipt = dict(model=sha, corpus=POOL_SHA, data=proof, code=digest(Path(__file__)), build=digest(RUNS/"host/build.json"),
                   precision="Q8_0 weights dequantized to BF16, native MCA history features",
                   width=WIDTH, temperature=TEMP, batch=args.batch)
    for split, tasks in groups.items():
        rows = []
        for i, t in enumerate(tasks):
            name = key(t)
            result = predictions(model, sel, lex, t, args.batch, prefix=prefix[name])
            logits = scores(result["hidden"], result["unary"], result["previous"], result["candidates"], sel)
            result.pop("hidden")
            result.pop("unary")
            result["logits"] = logits
            history = np.concatenate([tokens[name], t.chosen])
            payload, samples = record_payload(history, len(tokens[name]), result["candidates"].cpu().numpy(),
                                               logits.cpu().numpy())
            inputs = native(tool, "features", payload)
            values = np.frombuffer(inputs, dtype="<f4").reshape(len(samples), WIDTH, 16, 16)
            if not np.isfinite(values).all():
                raise ValueError("non-finite native inputs")
            stats = report(result, result["base_q"])
            save = {k: v.cpu().contiguous() for k, v in result.items()}
            save["x"] = torch.from_numpy(values.copy())
            save["history"] = torch.from_numpy(history)
            save["end"] = torch.from_numpy(samples["end"].copy())
            f = args.out / (name + ".safetensors")
            save_file(save, f)
            category = "train_svg" if t.split.startswith("train-") else family(t)
            rows.append(dict(name=name, family=category, sha256=digest(f), **stats))
            if i % 10 == 0 or i+1 == len(tasks):
                print(split, i+1, name, category, stats["delivery"], "seconds", round(time.monotonic()-start, 1), flush=True)
            del result, inputs, save
        receipt[split] = rows
    save_json(args.out / "manifest.json", receipt)


def cached_history(folder, split, sha):
    doc = read_json(folder / "manifest.json")
    if (doc["model"] != sha or doc["corpus"] != POOL_SHA or doc["width"] != WIDTH
            or doc["temperature"] != TEMP or doc["build"] != digest(RUNS / "host/build.json")):
        raise ValueError("inconsistent inputs")
    for row in doc[split]:
        path = folder / (row["name"] + ".safetensors")
        require_hash(path, row["sha256"])
        values = load_file(path)
        if len(values["x"]) != row["origins"] or not torch.isfinite(values["x"]).all():
            raise ValueError("short or invalid example")
        yield row, values


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--candidate", type=Path)
    parser.add_argument("--panel", action="store_true")
    parser.add_argument("--long-count", type=int, default=1)
    parser.add_argument("--extra-only", action="store_true")
    parser.add_argument("--start", type=int, default=1)
    parser.add_argument("--batch", type=int, default=64)
    build(parser.parse_args())
