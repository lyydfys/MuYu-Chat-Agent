"""Compare paired teacher-forced CPU runs. A smoke test cannot qualify a release."""
import argparse
import json
import math
from pathlib import Path


def compare(base, candidate, *, reference="base"):
    if (reference not in ("base", "control") or base["tag"] != reference
            or not base["sha"] or base["sha"] != candidate["sha"]
            or candidate["tag"] in ("base", reference) or base["split"] != candidate["split"]
            or base["tokens"] != candidate["tokens"]
            or (base["hits"] != 0 if reference == "base" else base["hits"] <= 0)
            or candidate["hits"] <= 0):
        raise ValueError("Unmatched samples or inactive expert overlay")
    n = base["tokens"]
    for row in (base, candidate):
        if (not isinstance(n, int) or n <= 0 or len(row["top"]) != n or len(row["loss"]) != n
                or any(not isinstance(i, int) or not 0 <= i < 248320 for i in row["top"])
                or not all(0 <= v < math.inf for v in row["loss"])):
            raise ValueError("Invalid per-token results")
    left, right = [math.fsum(row["loss"])/n for row in (base, candidate)]
    return dict(tokens=n, basePPL=math.exp(left), candidatePPL=math.exp(right),
                top1Matches=sum(x == y for x, y in zip(base["top"], candidate["top"])),
                occurrences=candidate["hits"], deltaNLL=right-left,
                pplChangePercent=math.expm1(right-left)*100)


def summarize(folder, name, splits, *, reference="base", excluded=()):
    if not splits or len(set(splits)) != len(splits):
        raise ValueError("Need distinct held-out corpora")
    results, seen = {}, set(excluded)
    for split in splits:
        base, candidate = [json.loads((folder/f"{split}-{tag}.json").read_bytes())
                           for tag in (reference, name)]
        if base["sha"] in seen or base["split"] != split or candidate["tag"] != name:
            raise ValueError("Mismatched run identity")
        seen.add(base["sha"])
        results[split] = compare(base, candidate, reference=reference)
    n = sum(x["tokens"] for x in results.values())
    delta = sum(x["deltaNLL"]*x["tokens"] for x in results.values())/n
    return dict(reference=reference, candidate=name, samples=results, predictions=n,
                pplChangePercent=math.expm1(delta)*100,
                release=False, answerQuality="NOT_RUN", android="NOT_RUN")


if __name__ == "__main__":
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("folder", type=Path)
    ap.add_argument("name")
    ap.add_argument("splits", nargs="+")
    ap.add_argument("--control", action="store_true", help="Compare to Q2_K via FP32 projection")
    ap.add_argument("--selection", type=Path, help="Exclude the layer search text by digest")
    args = ap.parse_args()
    excluded = []
    if args.selection:
        selected = json.loads(args.selection.read_bytes())
        excluded = [selected["selectionSHA"], *selected.get("additional", {})]
    result = summarize(args.folder, args.name, args.splits, excluded=excluded,
                       reference="control" if args.control else "base")
    print(json.dumps(result, indent=2, allow_nan=False))
