"""Check compiled phone proposals against the independent full-distribution reader."""
from __future__ import annotations

import argparse
import json
import subprocess
import tempfile
from pathlib import Path

from capture_teacher import digest
from pair_data import load
from test_feature_export import fixture
from export_v4 import TAGS, export_prefix, verify_candidate
from compare_v4_p2 import check_build


def compiled(path):
    doc = load(path)
    if doc["format"] != "MCA-V4-MOBILE-CHECK-01":
        raise ValueError("unexpected mobile proof")
    for entry in doc["inputs"] + doc["binaries"]:
        if digest(Path(entry["Path"])) != entry["Hash"].lower():
            raise ValueError("mobile binary or input changed")
    return {Path(r["Path"]).stem: Path(r["Path"]) for r in doc["binaries"]}


def run(exes, binary, mode, steps, work):
    rows = {}
    for name, exe in exes.items():
        dest = work / f"{name}-{mode}.bin"
        data = subprocess.run([str(exe), str(binary), str(int(mode == "attn_mix")), str(steps), str(dest)],
                              capture_output=True, timeout=300, check=False)
        if data.returncode != 0:
            raise ValueError((name, data.stderr.decode(errors="replace")))
        raw = dest.read_bytes()
        if not raw or len(raw) % 2 or raw[:len(raw)//2] != raw[len(raw)//2:]:
            raise ValueError("reset did not reproduce the same draws")
        rows[name] = dict(sha256=digest(dest), log=data.stdout.decode("utf8").splitlines())
    if len(set(item["sha256"] for item in rows.values())) != 1:
        raise ValueError("candidate IDs, probabilities or draws changed")
    return rows


def check(build, host, candidate=None):
    exes = compiled(build)
    result = dict(build=digest(build), host=digest(host), modes={})
    checker = check_build(host.resolve(), "check_v4.exe")
    with tempfile.TemporaryDirectory(dir=build.parent) as tmp:
        work = Path(tmp)
        if candidate:
            mode, model, ids, _ = verify_candidate(candidate)
            binary = candidate / "candidate.mca"
            card = load(candidate / "export.json")
            if digest(binary) != card["output_sha256"] or card["feature_source"] != mode:
                raise ValueError("export drift")
            result["candidate"] = digest(binary)
            result["modes"][mode] = run(exes, binary, mode, 12, work)
        else:
            for mode in TAGS:
                _, binary, model, ids = fixture(work, mode)
                parity = export_prefix.parity(checker, binary, model, ids)
                if not parity["top_equal"] or parity["distributions"] != 100:
                    raise ValueError("bad full distribution parity")
                result["modes"][mode] = dict(full=parity, mobile=run(exes, binary, mode, 340, work))
                raw = binary.read_bytes()
                for index, bad in enumerate([b"MCAPFX99" + raw[8:], raw[:-1], raw + b"!", raw[:32] + bytes(8) + raw[40:]]):
                    corrupt = work / f"invalid-{mode}-{index}"
                    corrupt.write_bytes(bad)
                    proc = subprocess.run([str(exes["current"]), str(corrupt), "0", "1", str(work / "bad-output")],
                                          capture_output=True, timeout=15)
                    if proc.returncode != 1 or (work / "bad-output").exists():
                        raise ValueError("corrupt model reached proposal")
                result["modes"][mode]["invalid_rejected"] = 4
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build", type=Path, required=True)
    parser.add_argument("--host", type=Path, required=True)
    parser.add_argument("--candidate", type=Path)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    report = check(args.build, args.host, args.candidate)
    with args.out.open("x", encoding="utf8") as stream:
        json.dump(report, stream, indent=2)
    print(json.dumps(report, indent=2))
