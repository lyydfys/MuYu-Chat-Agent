"""MCAQ-Speed: activation-aware Down fitting with the deployed Gate/Up pair."""
import argparse
import hashlib
import json
import math
from pathlib import Path

import torch
from torch.nn import functional as F

import pilot
import q2v2
import refit
import teacher
from quant import expert
from storage import pack_t1 as layout

CAL = "124b498c6576248e6f44f6aa8fd688e81c7d35850f75bca31ed051bf93633e12"
FIT = "673b4756a969602cc6cc4254ae18c9ed4313350be7d0a5e6f1819fb0c77230ed"
IDS = "a6cebf61c5c47e911d48d1bd628f22301cd330f1daa42808d82ae0f93a2814d0"
LIB = "bdebfc56888619e651a8942de0f1567bd18c9ec9b1a61cbc1a5b3f0c58a8020d"
DONOR = "7c84517f745844734af5d3d898318ec77838742021988e4df3870ac20cb78735"


def check(path, wanted):
    with path.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != wanted:
            raise ValueError(f"Unexpected input {path.name}")


def importance(hidden, route):
    """Half uniform prior, half normalized squared top-8 probabilities."""
    power = route.square()
    if not (torch.isfinite(hidden).all() and torch.isfinite(power).all()):
        raise ValueError("Non-finite calibration")
    if hidden.ndim != 2 or route.shape != (len(hidden),) or not len(hidden):
        raise ValueError("Invalid calibration dimensions")
    energy = hidden.square()
    mean = energy.mean(0)
    if not power.sum():
        return mean
    return (mean + power @ energy / power.sum()) / 2


def stable(before, after):
    # Only replace when the weighted error improves on both captures.
    return len(before) == len(after) == 4 and all(
        math.isfinite(old) and 0 <= new < old for old, new in zip(before, after))


def weights(stream, layer, part, eid):
    stream.seek(layout.positions()[3*layer+part] + eid*layout.STRIDE)
    raw = stream.read(layout.STRIDE)
    return raw, refit.decode(*refit.basis(raw, 512 if part == 2 else 2048, "cpu"))


@torch.inference_mode()
def fit(layer, eid, sources, traces, original, donor, pack):
    target = pilot.read_teacher(sources, layer, eid, "cpu")
    _, gate = weights(original, layer, 0, eid)
    _, up = weights(donor if layer >= 24 else original, layer, 1, eid)
    down_raw, down = weights(donor, layer, 2, eid)
    pairs = []
    for trace in traces:
        x, routes = trace[layer]
        route = routes[:, eid]
        hidden = F.silu(F.linear(x, gate)) * F.linear(x, up)
        pairs.append((hidden, route, expert(x, target)))
    # Fit on cal only. The separate fit capture is used solely for acceptance
    # of this change. The upstream Q2V2 already used both captures.
    energy = importance(*pairs[0][:2])
    raw = pack((target[2], energy))
    candidate = refit.decode(*refit.basis(raw, 512, "cpu"))

    def losses(matrix):
        values = []
        for hidden, route, answer in pairs:
            error = (F.linear(hidden, matrix) - answer).square().sum(1)
            values.extend([float(error.mean()), float(route.square() @ error)])
        return values

    before, after = losses(down), losses(candidate)
    method = "codes"
    if not stable(before, after):
        hidden, route, answer = pairs[0]
        raw, candidate, _ = refit.fit_projection(
            down_raw, target[2], hidden, answer, route, ridge=2.0, bound=0.04)
        after = losses(candidate)
        method = "scales"
    accepted = stable(before, after)
    return (raw if accepted else None), dict(layer=layer, expert=eid, before=before,
                                            after=after, accepted=accepted, method=method)


def train(args):
    for path, sha in [(args.base, layout.PRIMARY), (args.calibrated, DONOR),
                      (args.sources / "selection.json", IDS), (args.library, LIB),
                      (args.cal, CAL), (args.fit, FIT)]:
        check(path, sha)
    config = json.loads((args.sources / "selection.json").read_bytes())
    if config["revision"] != teacher.REVISION:
        raise ValueError("Wrong teacher revision")
    traces = [pilot.load_trace(f, "cpu") for f in (args.cal, args.fit)]
    output = args.out
    output.mkdir()
    pack = q2v2.quantizer(args.library)
    rows = []
    with args.base.open("rb") as original, args.calibrated.open("rb") as donor:
        for layer, ids in enumerate(config["selection"]):
            for eid in ids:
                raw, record = fit(layer, eid, args.sources, traces, original, donor, pack)
                if raw:
                    record["sha256"] = hashlib.sha256(raw).hexdigest()
                    (output / f"{layer}-{eid}.q2").write_bytes(raw)
                rows.append(record)
            print(layer, sum(r["accepted"] for r in rows), flush=True)
    manifest = dict(version=1, base=layout.PRIMARY, calibrated=DONOR, selection=IDS,
                    teacher=teacher.REVISION, cal=CAL, fit=FIT, library=LIB, records=rows)
    (output / "fit.json").write_text(json.dumps(manifest, allow_nan=False, indent=2), encoding="utf8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ("base", "calibrated", "cal", "fit", "sources", "library", "out"):
        parser.add_argument("--"+arg, type=Path, required=True)
    torch.set_num_threads(3)
    train(parser.parse_args())
