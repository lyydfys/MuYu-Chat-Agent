"""Generate pretokenized workloads or audit a Nanbeige htp_decode.c run."""
import argparse
import json
import re
from pathlib import Path


def workload(cases, repeats, cap):
    if not cases or not 1 <= repeats <= 100:
        raise ValueError("empty or invalid experiment")
    names = list(cases)
    for rep in range(repeats):
        for j in range(len(names)):
            name = names[(j + 2*rep) % len(names)]
            ids = cases[name]["prompt"]
            budget = cases[name]["limit"] if cap is None else cap
            if not ids or budget < 2 or len(ids)+budget > 1024:
                raise ValueError("invalid context interval")
            if any(type(i) is not int or not 0 <= i < 166144 for i in ids):
                raise ValueError("invalid prompt token")
            yield name, ids, budget


def audit(requests, raw):
    if not all(marker in raw for marker in ("using device HTP0 (Hexagon)",
                                            "NBHTP layers=44 vocabulary=166144",
                                            "HTP0 model buffer size")):
        raise ValueError("missing target confirmation")
    lines = re.findall(r"^NBHTP (\d+ .+)", raw, re.M)
    rows = []
    for (name, prompt, limit), line in zip(requests, lines, strict=True):
        n, first, decode, *tokens = line.split()
        first, decode = float(first), float(decode)
        ids = list(map(int, tokens))
        if len(prompt) != int(n) or not 1 < len(ids) <= limit:
            raise ValueError("prompt length or output count")
        if not 0 < first < 3600 or not 0 < decode < 3600:
            raise ValueError("invalid timings")
        eos = ids[-1] == 166101
        if (not eos and len(ids) != limit) or 166101 in ids[:-1]:
            raise ValueError("unexpected termination")
        if any(not 0 <= i < 166144 for i in ids):
            raise ValueError("invalid generated token")
        rows.append(dict(name=name, ids=ids, eos=eos, first_s=first, decode_s=decode,
                         decode=(len(ids)-1)/decode, total=len(ids)/(first+decode),
                         excluding_eos=(len(ids)-int(eos))/(first+decode)))
    return rows


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("cases", type=Path)
    parser.add_argument("--repeats", type=int, default=1)
    parser.add_argument("--cap", type=int)
    parser.add_argument("--log", type=Path)
    args = parser.parse_args()
    batch = workload(json.loads(args.cases.read_text(encoding="utf8")), args.repeats, args.cap)
    if args.log:
        print(json.dumps(audit(batch, args.log.read_text(errors="replace")), indent=2))
    else:
        for _, prompt, limit in batch:
            print(len(prompt), limit, *prompt)
