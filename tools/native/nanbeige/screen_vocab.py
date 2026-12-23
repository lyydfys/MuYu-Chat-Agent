"""Combine isolated Top-16 timings and fixed trace rounds. No end-to-end claims."""
import argparse
import json
from pathlib import Path
import re
import statistics


def timings(paths):
    samples = {str(n):[] for n in (32768,65536,98304,166144)}
    if len(paths)<3:
        raise ValueError("need at least three trials")
    for path in paths:
        text = path.read_text(encoding="utf8",errors="replace")
        if text.count("QnnGraph_execute done. status 0x0") != 3+24*(11+2+4+6):
            raise ValueError(f"unexpected NPU execution count in {path}")
        rows = re.findall(r"NBV size=(\d+) medianMs=([\d.]+) p90Ms=([\d.]+)",text)
        tails = re.findall(r"NBV tailL2=(\S+)",text)
        if len(tails)!=1 or not 0<=float(tails[0])<0.02 or len(rows)!=len(samples):
            raise ValueError(f"invalid run {path}")
        if {r[0] for r in rows} != samples.keys():
            raise ValueError(f"missing vocabulary in {path}")
        for n,med,p90 in rows:
            if not 0<float(med)<=float(p90):
                raise ValueError("inconsistent timing")
            samples[n].append(float(med))
    return {n:statistics.median(v) for n,v in samples.items()}


def screen(data,ms):
    result = {}
    for size,elapsed in ms.items():
        rows = [case["tree7"] for case in data[size].values()]
        rounds = sum(row["rounds"] for row in rows)
        tokens = sum(row["accepted"]+row["rounds"] for row in rows)
        result[size] = dict(head_ms=elapsed,rounds=rounds,decode_tokens=tokens,
                            remaining_ms_at_20=50*tokens/rounds-elapsed,
                            cost_ms={base:rounds*(base+elapsed) for base in (120,140,160,180)})
    if len({row["decode_tokens"] for row in result.values()})!=1:
        raise ValueError("different trace lengths")
    return result


if __name__=="__main__":
    p = argparse.ArgumentParser()
    p.add_argument("root",type=Path)
    args = p.parse_args()
    data = json.loads((args.root/"vocab-sweep.json").read_text())
    if data["166144"]!=json.loads((args.root/"df-tree.json").read_text()):
        raise ValueError("baseline mismatch")
    ms = timings(sorted(args.root.glob("vocab20-[0-9].log")))
    print(json.dumps(screen(data,ms),indent=2))
