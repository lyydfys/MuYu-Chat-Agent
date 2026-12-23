"""Estimate downstream effect by layer group, then copy selected records losslessly."""
import argparse
import json
import math
from pathlib import Path

import overlay
from quality import compare


def region(layer):
    if not 0 <= layer < 40:
        raise ValueError("Layer out of range")
    return layer // 10


def score_groups(base, trials, minimum=0.001):
    """Use four contiguous spans to avoid selecting on one outlier token alone."""
    n = base["tokens"]
    if n < 32 or not 0 <= minimum < math.inf:
        raise ValueError("Insufficient data or invalid threshold")
    results = {}
    for tag, trial in trials.items():
        if trial["tag"] != tag:
            raise ValueError("Run tag mismatch")
        stats = compare(base, trial)
        delta = [b-a for a, b in zip(base["loss"], trial["loss"])]
        spans = [math.fsum(delta[n*i//4:n*(i+1)//4]) for i in range(4)]
        stats["spans"] = spans
        stats["eligible"] = stats["deltaNLL"] < -minimum and sum(x < 0 for x in spans) >= 3
        results[tag] = stats
    return results


def pick(results, candidates):
    selected = {}
    for i in range(4):
        tags = [f"{name}-{i}" for name in candidates]
        eligible = [(results[tag]["deltaNLL"], tag) for tag in tags if results[tag]["eligible"]]
        if eligible:
            selected[i] = min(eligible)[1].rsplit("-", 1)[0]
    return selected


def subset(path, sources, chosen, hashes, revision):
    if not chosen or any(i not in range(4) or name not in sources for i, name in chosen.items()):
        raise ValueError("Empty or invalid selection")
    from contextlib import ExitStack
    with ExitStack() as stack:
        readers = {name: stack.enter_context(overlay.Reader(sources[name], hashes, revision))
                   for name in set(chosen.values())}
        records = [(key, reader) for name, reader in readers.items()
                   for key in reader.entries if chosen.get(region(key[0])) == name]
        present = {region(k[0]) for k, _ in records}
        if present != set(chosen):
            raise ValueError("Missing layer group")

        def stream():
            for key, reader in sorted(records, key=lambda r: r[0]):
                bits, blobs = reader.packed(*key)
                yield *key, bits, blobs

        overlay.write(path, hashes, revision, len(records), stream())


def load_group(folder, names, split):
    def get(tag):
        run = json.loads((folder/f"{split}-{tag}.json").read_bytes())
        if run["split"] != split or run["tag"] != tag:
            raise ValueError("Unexpected search input")
        return run
    base = get("base")
    trials = {f"{name}-{i}": get(f"{name}-{i}") for name in names for i in range(4)}
    return base["sha"], score_groups(base, trials)


def consensus(panels):
    """Require independent support in every panel. Rank by the weakest improvement."""
    if not panels or len({sha for sha, _ in panels}) != len(panels):
        raise ValueError("Each search panel must use a different text")
    first = panels[0][1]
    if any(stats.keys() != first.keys() for _, stats in panels):
        raise ValueError("Incomplete search panel")
    return {tag: dict(eligible=all(stats[tag]["eligible"] for _, stats in panels),
                      deltaNLL=max(stats[tag]["deltaNLL"] for _, stats in panels))
            for tag in first}


def selection(folder, names, hashes, revision, extra=()):
    panels = [load_group(folder, names, split) for split in ("search", *extra)]
    results = consensus(panels)
    chosen = pick(results, names)
    output = {"results": panels[0][1], "chosen": chosen, "selectionSHA": panels[0][0]}
    if extra:
        output["additional"] = {sha: stats for sha, stats in panels[1:]}
        output["consensus"] = results
    with (folder/"selection.json").open("x") as f:
        json.dump(output, f, indent=2, allow_nan=False)
    if chosen:
        subset(folder/"selected.mcaq", names, chosen, hashes, revision)
    return output


if __name__ == "__main__":
    from teacher import REVISION
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--runs", type=Path, required=True)
    ap.add_argument("--balanced", type=Path, required=True)
    ap.add_argument("--routed", type=Path, required=True)
    ap.add_argument("--extra-search", action="append", default=[], metavar="SPLIT")
    args = ap.parse_args()
    proof = Path(__file__).resolve().parents[1]/"baselines/qwen4-hybrid/measured.json"
    assets = json.loads(proof.read_bytes())["assets"]
    sources = {"balanced": args.balanced, "routed": args.routed}
    result = selection(args.runs, sources, [assets["primary"], assets["secondary"]], REVISION,
                       args.extra_search)
    print(json.dumps(result["chosen"]))
