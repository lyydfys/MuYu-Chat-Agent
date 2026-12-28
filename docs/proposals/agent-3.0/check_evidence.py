"""Validate the Agent 3.0 work graph and one homogeneous real-device T01-T30 run."""
import argparse
import csv
import hashlib
import json
import re
import sys
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parent


def require(ok, message):
    if not ok:
        raise ValueError(message)


def table(name):
    with (ROOT / (name + ".csv")).open(encoding="utf-8-sig", newline="") as src:
        rows = list(csv.DictReader(src))
    require(rows and all(None not in row and None not in row.values() for row in rows), name)
    keys = [r["id"] for r in rows]
    require(len(keys) == len(set(keys)), "duplicate IDs in " + name)
    return {r["id"]: r for r in rows}


def check_plan():
    graph = table("work")
    ready = set()
    for key, row in graph.items():
        require(set(row["depends"].split()) <= ready, "unknown or non-prior dependency " + key)
        ready.add(key)
    for name, groups in [("tasks", [("T", 30)]), ("regression", [("D", 120), ("K", 24)]),
                         ("cases", [("M", 40)])]:
        expected = {f"{prefix}{i:02d}" for prefix, n in groups for i in range(1, n + 1)}
        require(set(table(name)) == expected, "ID mismatch " + name)
    for name, prefix, count in [("adversarial", "X", 20), ("capabilities", "P", 17)]:
        entries = table(name)
        require(set(entries) == {f"{prefix}{i:02d}" for i in range(1, count + 1)}, name)
        if name == "adversarial":
            require(all(r["package"] in graph for r in entries.values()), "unowned case")
    for doc in ROOT.glob("*.md"):
        for link in re.findall(r"\]\(([^)]+)\)", doc.read_text(encoding="utf-8")):
            if not link.startswith(("https://", "#")):
                require((ROOT / link.split("#")[0]).is_file(), f"{doc.name}: {link}")
    print("Plan OK:", len(graph), "work packages, D120 K24 T30 M40 X20 P17. No product checks implied.")


def digest(file):
    sha = hashlib.sha256()
    with file.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            sha.update(block)
    return sha.hexdigest()


def audit(source, apk):
    tasks = table("tasks")
    sha = digest(apk)
    cohort = None
    runs, cases, outputs = set(), set(), set()
    contents = set()
    counts = Counter()
    for i, line in enumerate(source.read_text(encoding="utf-8-sig").splitlines(), 1):
        row = json.loads(line)
        key = row["id"]
        require(key in tasks and key not in cases, f"bad case at {i}")
        cases.add(key)
        require(row["apk_sha256"].lower() == sha, key + " APK")
        require(row["prompt"] == tasks[key]["goal"], key + " changed task")
        for k in ("device", "model", "backend", "config_sha256", "run", "route", "reason"):
            require(isinstance(row[k], str) and row[k].strip(), key + " missing " + k)
        require(re.fullmatch("[a-f0-9]{64}", row["config_sha256"]), key + " config")
        current = tuple(row[k] for k in ("device", "model", "backend", "config_sha256", "lane"))
        require(row["lane"] in ("local", "cloud"), key + " lane")
        require(cohort is None or cohort == current, key + " mixed cohorts")
        cohort = current
        require(row["run"] not in runs, key + " duplicate run")
        runs.add(row["run"])
        require(row["status"] in ("PASS", "FAIL", "BLOCKED", "NOT_RUN"), key + " status")
        counts[row["status"]] += 1
        if row["status"] in ("NOT_RUN", "BLOCKED"):
            continue
        ms, plan = row["elapsed_ms"], row["plan_ms"]
        require(type(ms) is int and ms > 0, key + " elapsed")
        require(plan is None or (type(plan) is int and 0 <= plan <= ms), key + " plan time")
        for k in ("verified", "claimed_success", "human_help", "preset"):
            require(type(row[k]) is bool, key + " expected boolean " + k)
        ev = (source.parent / row["evidence"]).resolve()
        require(source.parent.resolve() in ev.parents and ev.is_file(), key + " evidence path")
        require(ev not in outputs and ev != source.resolve(), key + " reused evidence")
        outputs.add(ev)
        hashed = digest(ev)
        require(hashed not in contents and hashed == row["evidence_sha256"], key + " evidence hash")
        contents.add(hashed)
        raw = json.loads(ev.read_text(encoding="utf-8-sig"))
        for k in ("id", "run", "apk_sha256", "model", "backend", "lane", "device",
                  "config_sha256", "elapsed_ms", "plan_ms", "claimed_success",
                  "prompt", "route", "preset", "human_help"):
            require(type(raw[k]) is type(row[k]) and raw[k] == row[k], key + " raw mismatch " + k)
        if row["claimed_success"] and not row["verified"]:
            counts["false_success"] += 1
        if row["status"] == "PASS":
            require(row["verified"] and row["claimed_success"] and not row["human_help"]
                    and not row["preset"] and isinstance(raw["proof_refs"], list)
                    and raw["proof_refs"] and all(isinstance(r, str) and r.strip() for r in raw["proof_refs"])
                    and isinstance(raw["reviewer"], str) and raw["reviewer"].strip(),
                    key + " missing independent completion")
            counts["pass_" + row["route"]] += 1
    require(cases == set(tasks), "incomplete manifest, missing " + str(sorted(set(tasks) - cases)))
    print(dict(counts), f"verified {counts['PASS']}/30")
    require(not counts["false_success"] and counts["PASS"] >= 21, "T30 goal gate failed")
    print("T30 numeric gate only. Review evidence contents and other gates separately.")


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--results", type=Path)
    p.add_argument("--apk", type=Path)
    args = p.parse_args()
    check_plan()
    if args.results or args.apk:
        require(args.results and args.apk, "provide --results and --apk together")
        audit(args.results, args.apk)


if __name__ == "__main__":
    try:
        main()
    except (KeyError, ValueError, OSError, TypeError) as exc:
        print("FAIL:", exc, file=sys.stderr)
        sys.exit(1)
