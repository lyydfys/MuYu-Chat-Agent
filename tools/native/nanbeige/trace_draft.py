"""Validate isolated draft logs and aggregate per-process medians."""
import argparse
import json
import math
from pathlib import Path
import re
from statistics import median


def parse(text):
    if text.count("QnnGraph_execute done. status 0x0")!=390:
        raise ValueError("missing or unexpected NPU calls")
    result = {}
    chunks = text.split("NBD sample=")[1:]
    if len(chunks)!=3:
        raise ValueError("incomplete run")
    for name,chunk in zip(("code","story","tags"),chunks):
        if chunk.splitlines()[0].strip()!=name:
            raise ValueError("sample order")
        rows = re.findall(r"NBD layer=(\d+) l2=(\S+) cosine=(\S+)",chunk)
        if [int(r[0]) for r in rows]!=list(range(5)):
            raise ValueError("incomplete layers")
        errors = [float(r[1]) for r in rows]
        cosine = [float(r[2]) for r in rows]
        if not all(math.isfinite(e) and e>=0 for e in errors) or not all(-1.00001<=c<=1.00001 for c in cosine):
            raise ValueError("invalid numeric output")
        timing, = re.findall(r"NBD layers=5 medianMs=(\S+) p90Ms=(\S+)",chunk)
        mid,high = map(float,timing)
        if not 0<mid<=high<math.inf:
            raise ValueError("invalid time")
        result[name] = dict(median_ms=mid,p90_ms=high,l2=errors,cosine=cosine)
    return result


if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("logs",type=Path,nargs=3)
    args=parser.parse_args()
    if len({path.resolve() for path in args.logs})!=3:
        raise ValueError("duplicate logs")
    runs=[parse(path.read_text(errors="replace")) for path in args.logs]
    print(json.dumps(dict(median_ms=median(median(row["median_ms"] for row in r.values()) for r in runs),
                          runs=runs),indent=2))
