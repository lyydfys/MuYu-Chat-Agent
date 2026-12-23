"""Screen proposed verifier + draft combinations against real App wall time.

Keep fixed per-request overhead and derive the allowed critical-path cost.
Use jointly observed blocks for a forecast, never sum overlapping DMA timers.
This is for experiment selection only. It does not affect device admission.
"""
import argparse
import json
import math
from pathlib import Path


def budget(run, goal=20., proposals=None):
    t, r = run["native"], run["result"]
    n, wall, decode = t["completionTokens"], r["elapsedMs"], t["decodeMs"]
    steps = t["speculative"]["steps"]
    if not (math.isfinite(goal) and goal > 0 and n == r["tokens"] and
            n >= steps > 0 and wall >= decode > 0 and
            t["generationStopReason"] == "normal_finished" and
            run["events"]["stableFrames"] == 2 and run["terminal"]["instrumentation_ok"]):
        raise ValueError("expected a completed, timed frontend run")
    fixed = wall - decode
    available = 1000 * n / goal - fixed
    verify = t["decodeTiming"]["targetUs"] / (1000 * steps)
    other = decode / steps - verify
    if other < 0 or verify <= 0:
        raise ValueError("invalid verification timing")

    def limit(length):
        blocks = math.ceil(n / length)
        return dict(tokens_per_step=length, steps=blocks, total_ms_below=available / blocks,
                    verify_ms_below=available / blocks - other)

    result = dict(goal=goal, wall_tps=n * 1000 / wall, tokens=n, fixed_ms=fixed,
                  step_ms=decode / steps, verify_ms=verify, other_ms=other,
                  baseline_length=n / steps, required_saved_ms=wall - n * 1000 / goal,
                  budgets=[limit(x) for x in (n / steps, 4., 4.5, 5., 6.)],
                  projections=[])
    for p in proposals or []:
        # Time and useful output must be paired for each proposed design.
        length, step = p["tokens_per_step"], p["step_ms"]
        if not (math.isfinite(length) and 1 <= length <= 1 + p["max_drafts"] and
                0 < step and math.isfinite(step)):
            raise ValueError("unphysical block length or time")
        estimate = 1000 * n / (fixed + math.ceil(n / length) * step)
        result["projections"].append(dict(**p, projected_tps=estimate,
                                           clears_budget=estimate > goal))
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", type=Path)
    parser.add_argument("--goal", type=float, default=20.)
    parser.add_argument("--scenarios", type=Path, help="JSON list of paired step estimates")
    args = parser.parse_args()
    data = json.loads(args.run.read_text(encoding="utf-8"))
    scenarios = json.loads(args.scenarios.read_text(encoding="utf-8")) if args.scenarios else []
    print(json.dumps(budget(data, args.goal, scenarios), indent=2, allow_nan=False))
