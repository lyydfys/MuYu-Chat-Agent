"""Audit T3-specific counters for one historical Qwen4 pelican trial."""

import argparse
import json
from pathlib import Path
import re

from pack_t1 import PRIMARY, PLE, STRIDE, require

CODE_V3 = "e738c27675318a72ce83ff8d38b0bd73cc4c59fd3c7d331533b09c4a84827384"


def counters(log):
    def one(pattern):
        rows = re.findall(pattern, log)
        require(len(rows) == 1, f"Expected exactly one record matching {pattern}")
        match = rows[0]
        return [int(match)] if isinstance(match, str) else list(map(int, match))

    require("MCA wave: init=" not in log, "Legacy staging attempted")
    workers, = one(r"MCAQ T3: rolling prefill workers=(\d+)")
    batches, pieces, packed, fallback = one(
        r"MCAQ T3: batches=(\d+) pieces=(\d+) bytes=(\d+) fallback=(\d+)")
    switched, = one(r"MCA hybrid: switch prompt_bytes=(\d+)")
    rows, calls, verify_rows, verify_calls, pairs, prompt_bytes = one(
        r"MCA hybrid: prompt_rows=(\d+) prompt_calls=(\d+) verify_rows=(\d+) "
        r"verify_calls=(\d+) pairs=(\d+) prompt_bytes=(\d+)")
    wave = one(r"MCA wave: layers=(\d+) grouped=(\d+) bytes=(\d+) direct=(\d+) "
               r"parts=(\d+) failed=(\d+) faults=(\d+)")
    require(not any(wave), "Unexpected staged traffic")
    require(workers > 0 and 0 < batches <= calls and not fallback, "Incomplete T3 path")
    require(pieces % 3 == 0 and 3*batches <= pieces <= 768*batches, "Invalid projection count")
    require(packed == switched == prompt_bytes == pieces*STRIDE, "Prompt byte mismatch")
    require(verify_rows >= verify_calls >= pairs > 0, "Missing split verification")
    return dict(workers=workers, batches=batches, projections=pieces, packedBytes=packed,
                promptRows=rows, promptCalls=calls, verifyCalls=verify_calls, pairs=pairs)


def audit(run, log):
    stats = counters(log)
    assets = run["assets"]
    require([assets[k]["sha256"] for k in ("primary", "secondary", "draft")] ==
            [PRIMARY, PLE, CODE_V3], "Unexpected model pair")
    native = run["native"]
    cache = native["moeCache"]
    require(cache["layers"] == 40 and cache["verify"]["protocol"] == 0x48563502,
            "Expected HVX5 cache")
    require(all(cache[k] == 0 for k in ("tiledLayers", "tiledBytes", "tiledFaults")),
            "Unexpected tile cache")
    require(native["prefillTokens"] == 101 and run["spec"]["cap"] == 32 and
            stats["promptRows"] == 39*101+1 and stats["promptCalls"] == 39*4+1,
            "Unexpected prompt shape")
    htp = native["htpExecutionEvidence"]
    require(htp["batchesSubmitted"] == htp["batchesCompleted"] > 0, "Incomplete HTP work")
    require(native["generationStopReason"] == "normal_finished", "Incomplete answer")
    return stats


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("round", type=Path)
    args = parser.parse_args()
    result = audit(json.loads((args.round / "run.json").read_bytes()),
                   (args.round / "lock.log").read_text(encoding="utf8"))
    print(json.dumps(result, indent=2))
