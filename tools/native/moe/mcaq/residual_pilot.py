"""Build a bounded MCAQ-R1 offline pilot from two independent calibration captures."""
import argparse
import hashlib
import json
from pathlib import Path

import torch

import pilot
import residual
import teacher


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


@torch.inference_mode()
def build(args):
    if args.output.exists():
        raise ValueError("Use a new output path")
    if digest(args.cal) == digest(args.fit):
        raise ValueError("Two distinct calibration captures required")
    chosen = teacher.choose(args.cal, 2)
    source = json.loads((args.sources / "selection.json").read_bytes())
    if source != dict(revision=teacher.REVISION, selection=chosen):
        raise ValueError("Teacher revision or calibration selection mismatch")
    first, hashes = pilot.assets(args.base)
    idx = pilot.base_index(first)
    cal = pilot.load_trace(args.cal, args.device)
    fit = pilot.load_trace(args.fit, args.device)
    records = {}
    for layer, ids in enumerate(chosen):
        x, w = [torch.cat(items) for items in zip(cal[layer], fit[layer])]
        for eid in ids:
            original = pilot.load_base(idx[layer], eid, args.device)
            target = pilot.read_teacher(args.sources, layer, eid, args.device)
            records[layer, eid] = residual.fit(original, target, x, w[:, eid])
    residual.write(args.output, hashes, teacher.REVISION, records)
    print(json.dumps(dict(sha256=digest(args.output), bytes=args.output.stat().st_size,
                          experts=len(records), base=hashes, teacher=teacher.REVISION,
                          calibration=[digest(args.cal), digest(args.fit)])))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("base", "sources", "cal", "fit", "output"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--device", choices=("cpu", "cuda"), default="cuda")
    torch.set_num_threads(2)
    torch.backends.cuda.matmul.allow_tf32 = False
    build(parser.parse_args())
