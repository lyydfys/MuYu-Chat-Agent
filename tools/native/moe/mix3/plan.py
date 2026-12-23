"""Generate routed-expert overrides for llama-quantize from measured errors."""
import argparse
import csv
import math
import sys
from pathlib import Path


# One [2048, 512, 256] projection has 2^20 blocks of 256 weights.
# Costs are GGUF MiB, before any backend-specific packing or alignment.
COST = {"Q2_K": 84, "Q3_K": 110, "Q4_0": 144}
NAMES = tuple(f"blk.{layer}.ffn_{op}_exps.weight"
              for layer in range(40) for op in ("gate", "up", "down"))
BASE = len(NAMES) * COST["Q2_K"]


def measure(path):
    errors = {}
    with path.open(encoding="utf-8-sig", newline="") as src:
        rows = csv.DictReader(src)
        if rows.fieldnames != ["tensor", *COST]:
            raise ValueError("expected tensor,Q2_K,Q3_K,Q4_0")
        for row in rows:
            name = row["tensor"]
            if name not in NAMES or name in errors or None in row:
                raise ValueError(f"unexpected or duplicate tensor: {name}")
            values = {key: float(row[key] or "nan") for key in COST}
            if not all(math.isfinite(x) and x >= 0 for x in values.values()):
                raise ValueError(f"missing or invalid calibration error: {name}")
            errors[name] = values
    if len(errors) != len(NAMES):
        raise ValueError("expected all 120 routed expert tensors")
    return errors


def allocate(errors, budget):
    if not BASE <= budget <= len(NAMES) * max(COST.values()):
        raise ValueError("expert budget must be 10080..17280 MiB")
    # Gate and up share a kernel. Require the same type within each pair.
    # Keep down independent. A state is dominated if a smaller one has
    # no more error. Minimize summed, activation-weighted error.
    states = {0: (0., ())}
    for i in range(0, len(NAMES), 3):
        for names in (NAMES[i:i+2], NAMES[i+2:i+3]):
            options = {}
            for kind, cost in COST.items():
                penalty = sum(errors[name][kind] for name in names)
                for used, (loss, types) in states.items():
                    extra = used + len(names) * (cost - COST["Q2_K"])
                    if extra > budget - BASE:
                        continue
                    candidate = loss + penalty
                    if candidate < options.get(extra, (math.inf,))[0]:
                        options[extra] = candidate, types + (kind,) * len(names)
            best = math.inf
            states = {}
            for extra, value in sorted(options.items()):
                if value[0] < best:
                    best = value[0]
                    states[extra] = value
            if not states:
                raise ValueError("non-finite aggregate calibration error")
    extra, (loss, kinds) = min(states.items(), key=lambda item: item[1][0])
    return BASE + extra, loss, dict(zip(NAMES, kinds))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--template", action="store_true")
    mode.add_argument("--errors", type=Path)
    parser.add_argument("--budget-mib", type=int, default=12000)
    args = parser.parse_args()
    if args.template:
        writer = csv.writer(sys.stdout, lineterminator="\n")
        writer.writerow(["tensor", *COST])
        writer.writerows((name, "", "", "") for name in NAMES)
        return
    try:
        used, loss, plan = allocate(measure(args.errors), args.budget_mib)
    except (OSError, ValueError) as exc:
        parser.error(str(exc))
    print(f"routed GGUF MiB={used} weighted_error={loss:.9g}", file=sys.stderr)
    for name, kind in plan.items():
        print("^" + name.replace(".", "[.]") + "$=" + kind)


if __name__ == "__main__":
    main()
