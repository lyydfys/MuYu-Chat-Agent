"""Protect the highest-energy expert triplets. Recalibrate the rest coherently."""
import argparse
import hashlib
import json
import math
from pathlib import Path

import numpy as np

from storage.pack_t1 import require, positions, STRIDE, PRIMARY, PLE, SIZE, digest

CAL = "124b498c6576248e6f44f6aa8fd688e81c7d35850f75bca31ed051bf93633e12"
FIT = "673b4756a969602cc6cc4254ae18c9ed4313350be7d0a5e6f1819fb0c77230ed"
DONOR = "7c84517f745844734af5d3d898318ec77838742021988e4df3870ac20cb78735"


def protect(energy):
    """Smallest stable prefix covering one quarter of the observed routing energy."""
    require(energy.shape == (256,) and np.isfinite(energy).all() and
            np.all(energy >= 0) and 0 < energy.sum() < math.inf, "Bad router statistics")
    rank = np.argsort(-energy, kind="stable")
    n = np.searchsorted(np.cumsum(energy[rank]), energy.sum()/4, side="left")+1
    return sorted(int(i) for i in rank[:n])


def select(cal, fit):
    import pilot
    require(digest(cal) == CAL and digest(fit) == FIT, "Wrong capture")
    traces = [pilot.load_trace(file, "cpu") for file in (cal, fit)]
    rows = []
    for layer in range(40):
        energy = sum(np.square(t[layer][1].numpy(), dtype=np.float64).sum(0) for t in traces)
        rows.append(protect(energy))
    return dict(version=1, policy="protect25", base=PRIMARY, ple=PLE, donor=DONOR,
                cal=CAL, fit=FIT, keep=rows)


def validate(config):
    meta = dict(config)
    rows = meta.pop("keep")
    require(meta == dict(version=1, policy="protect25", base=PRIMARY, ple=PLE,
                         donor=DONOR, cal=CAL, fit=FIT), "Invalid provenance")
    require(len(rows) == 40, "Incomplete routing table")
    for row in rows:
        require(1 <= len(row) <= 64 and all(type(x) is int and 0 <= x < 256 for x in row)
                and row == sorted(set(row)), "Bad expert IDs")
    return rows


def stream(base, donor, rows, emit, verify=None):
    """Both input streams are checked, including all excluded expert matrices."""
    hashes = [hashlib.sha256() for _ in range(3)]
    banks = {}
    written = 0

    def transfer(size, use_base, part=None):
        nonlocal written
        a, b = base.read(size), donor.read(size)
        require(len(a) == len(b) == size, "Short read")
        hashes[0].update(a)
        hashes[1].update(b)
        data = a if use_base else b
        if part is None:
            require(a == b, "Mismatched non-expert weights")
        elif verify is not None:
            verify(part, data)
        emit(data)
        hashes[2].update(data)
        written += size
        return data

    def copy_to(end):
        while written < end:
            transfer(min(4 << 20, end-written), True)

    for start, i in sorted((at, i) for i, at in enumerate(positions())):
        copy_to(start)
        require(written == start, "Overlapping banks")
        layer, part = divmod(i, 3)
        keep = set(rows[layer])
        sha = hashlib.sha256()
        for eid in range(256):
            sha.update(transfer(STRIDE, eid in keep, part))
        banks[f"{layer}.{part}"] = sha.hexdigest()
    copy_to(SIZE)
    require(written == SIZE and not base.read(1) and not donor.read(1) and
            hashes[0].hexdigest() == PRIMARY and hashes[1].hexdigest() == DONOR,
            "Source model mismatch")
    return dict(primary=hashes[2].hexdigest(), banks=banks, bytes=written,
                protected=sum(map(len, rows)), release=False)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cal", type=Path, required=True)
    parser.add_argument("--fit", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    config = select(args.cal, args.fit)
    validate(config)
    with args.out.open("x", encoding="utf8") as out:
        json.dump(config, out, indent=2)
