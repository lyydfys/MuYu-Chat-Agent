"""Audit isolated Java runs. Requires successful process exit in addition to this trace."""
import argparse
import json
from pathlib import Path
import re


def parse(text):
    done = re.findall(r"NB([GH]) DONE ([^\r\n]+)", text)
    if len(done) != 1:
        raise ValueError("missing or duplicate run")
    kind, metrics = done[0]
    result = dict(re.findall(r"(\w+)=([\d.]+)", metrics))
    regular = [int(x) for x in re.findall(r"NBG STEP pos=\d+ id=(\d+)", text)]
    rounds = [(int(a), int(b)) for a, b in re.findall(r"NBH verifyMs=[\d.]+ proposed=(\d+) rows=(\d+)", text)]
    if kind == "H":
        traces = re.findall(r"NBH ids=(\[[^\]]+\])", text)
        if len(traces) != 1:
            raise ValueError("missing or duplicate output")
        ids = json.loads(traces[0])
        if any(not 1 <= rows <= proposals + 1 <= 4 for proposals, rows in rounds):
            raise ValueError("invalid candidate count")
        observed = (len(rounds), sum(a for a, _ in rounds), sum(b-1 for _, b in rounds))
        if observed != tuple(int(result[k]) for k in ("rounds", "drafted", "accepted")):
            raise ValueError("inconsistent verification metrics")
    else:
        ids = regular
        if rounds:
            raise ValueError("unexpected verification")
    if not regular or len(ids) != int(result["tokens"]) or len(ids) != len(regular) + sum(b for _, b in rounds):
        raise ValueError("inconsistent output count")
    if ids[0] != regular[0] or any(type(x) is not int or not 0 <= x < 166144 for x in ids) or 166101 in ids[:-1]:
        raise ValueError("invalid output sequence")
    calls = text.count("QnnGraph_execute done. status 0x0")
    if calls != 33 * (len(regular) + len(rounds)):
        raise ValueError("inconsistent QNN execution count")
    return dict(result, ids=ids, qnn=calls)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("log", type=Path)
    parser.add_argument("--compare", type=Path)
    args = parser.parse_args()
    run = parse(args.log.read_text(encoding="utf8", errors="replace"))
    if args.compare:
        reference = parse(args.compare.read_text(encoding="utf8", errors="replace"))
        run["same_ids"] = reference["ids"] == run["ids"]
    print(json.dumps(run))
