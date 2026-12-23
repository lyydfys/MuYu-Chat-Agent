"""Create split-locked synthetic fixtures and inspect MCADF2V3 CPU rejection traces."""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import re
import subprocess
import time
import unicodedata

import numpy as np
from scipy.special import softmax

from calibrate import K, TEMP, digest, require
from reranker import CODE
from shortlist import VOCAB

HEADER = b"MCADF2V3"
EXTRA = [(key, "<i4") for key in
         ("base", "width", "accepted", "first", "proposal", "final", "eog", "target_size")]
RECORD = np.dtype(CODE.descr + EXTRA + [
    ("target_ids", "<i4", 20), ("target_probs", "<f4", 20), ("q", "<f4", K)])
PLAN_HASH = "13367cdde893ffc2df0183e53fa50e77d6d0cbd07802245623c5364d4204645f"
FAMILIES = ("CN", "ALG", "WEB", "JSON", "EDIT", "TURN")


def identity(text):
    normalized = re.sub(r"[\W_]+", "", unicodedata.normalize("NFKC", text).casefold())
    return hashlib.sha256(normalized.encode()).hexdigest()


def fixtures(plan, blind_hash=None):
    expected = blind_hash or PLAN_HASH
    require(digest(plan) == expected.lower(), "unreviewed fixture list")
    with plan.open(encoding="utf-8-sig", newline="") as reader:
        rows = list(csv.DictReader(reader))
    historical = Path(__file__).with_name("code-prompts.txt").read_text(encoding="utf-8")
    seen = {identity(x) for x in historical.splitlines()}
    ids = set()
    groups = []
    for row in rows:
        task, family, split = row["id"], row["family"], row["split"]
        require(family in FAMILIES and task and task not in ids, "invalid ID or family")
        require(split in ({"blind"} if blind_hash else {"train", "dev"}), "unexpected split")
        ids.add(task)
        turns = [row.get(key, "") for key in ("prior_user", "prior_assistant", "prompt")]
        require(bool(turns[0]) == bool(turns[1]) == (family == "TURN"), "invalid prior turns")
        text = "\t".join(turns if turns[0] else turns[-1:])
        require(turns[-1] and not any(any(c in t for c in "\t\r\n") for t in turns)
                and "<|" not in text and len(text.encode()) <= 4096, "invalid prompt")
        key = identity(text)
        require(key not in seen and not re.search("鹈鹕|斐波那契|fibonacci|pelican", text, re.I),
                "duplicate, historical or reserved prompt")
        seen.add(key)
        groups.append((dict(id=task, family=family, split=split, fingerprint=key), text))
    for family in FAMILIES:
        splits = [row["split"] for row, _ in groups if row["family"] == family]
        require(sorted(splits) == (["blind"] * 2 if blind_hash else ["dev"] * 2 + ["train"] * 6),
                "missing family or split")
    # Round robin across families. First 6 are smoke train, next 6 dev, then
    # the remaining declared width-5 tasks, then the width-3-only remainder.
    if not blind_hash:
        order = ("01", "07", "02", "08", "03", "04", "05", "06")
        groups.sort(key=lambda item: order.index(item[0]["id"][-2:]))
    return groups


def prepare(plan, output, blind_hash=None):
    groups = fixtures(plan, blind_hash)
    if blind_hash:
        training = fixtures(Path(__file__).resolve().parents[4] /
                            "docs/proposals/qwen4-mobile-inference/data-plan.csv")
        for key in ("id", "fingerprint"):
            require({row[key] for row, _ in training}.isdisjoint(row[key] for row, _ in groups),
                    "blind task overlaps training or validation")
    with output.open("x", encoding="utf-8", newline="\n") as stream:
        for _, text in groups:
            stream.write(text + "\n")
    manifest = dict(source_sha256=(blind_hash or PLAN_HASH).lower(), fixture_sha256=digest(output),
                    groups=[entry for entry, _ in groups])
    with output.with_suffix(".json").open("x", encoding="utf-8") as stream:
        json.dump(manifest, stream, indent=2)


def read(path):
    with path.open("rb") as stream:
        require(stream.read(8) == HEADER, "expected MCADF2V3 trace")
    size = path.stat().st_size - 8
    require(0 < size <= 128 << 20 and size % RECORD.itemsize == 0, "bad trace length")
    data = np.memmap(path, mode="r", offset=8, dtype=RECORD)
    validate(data)
    return data


def validate(data):
    for field in ("score", "unary", "p", "q", "gate", "target_probs"):
        require(np.isfinite(data[field]).all(), "invalid " + field)
    for field in ("pred", "first", "proposal", "final", "tokens", "target_ids"):
        require(((data[field] >= 0) & (data[field] < VOCAB)).all(), "out-of-range " + field)
    require(((data["prefix"] >= -1) & (data["prefix"] < VOCAB)).all() and
            not ((data["prefix"][:, 1:] == -1) & (data["prefix"][:, :-1] != -1)).any(),
            "malformed history")
    require((data["prefix"][:, -1] == data["pred"]).all(), "bad predecessor")
    require((np.diff(np.sort(data["tokens"], axis=1), axis=1) > 0).all(), "duplicate ID")
    for name in ("q", "target_probs"):
        p = data[name]
        require((p >= 0).all() and (p <= 1).all() and
                (abs(p.sum(axis=1) - 1) < 1.e-5).all(), "invalid probability mass")
    require((abs(softmax(data["score"] / TEMP, axis=1) - data["q"]) < 2.e-6).all(),
            "q disagrees with conditional scores")
    require((((data["tokens"] == data["proposal"][:, None]) & (data["q"] > 0)).any(axis=1)).all(),
            "missing proposal")
    require(np.all(np.isin(data["eog"], (0, 1))) and np.all(np.isin(data["width"], (3, 5))),
            "invalid EOG or width")
    for row in data:
        count = int(row["target_size"])
        require(0 < count <= 20 and not row["target_probs"][count:].any(), "invalid target support")
        support = dict(zip(row["target_ids"][:count], row["target_probs"][:count]))
        require(len(support) == count and all(support.get(t, 0.) == p for t, p in zip(row["tokens"], row["p"])),
                "inconsistent projection")
    validate_blocks(data)


def validate_blocks(data):
    require(((data["task"] >= 0) & (data["task"] < 4096)).all() and
            (np.diff(data["task"]) >= 0).all(), "tasks out of order")
    for task in np.unique(data["task"]):
        rows = data[data["task"] == task]
        pos = 0
        while pos < len(rows):
            head = rows[pos]
            accepted = int(head["accepted"])
            width = int(head["width"])
            n = min(width, accepted + 1)
            block = rows[pos:pos+n]
            require(0 <= accepted <= width and len(block) == n and head["base"] > 0,
                    "invalid acceptance length")
            require(np.array_equal(block["step"], np.arange(n)), "missing or unreached proposal")
            for field in ("accepted", "base", "first", "width", "final", "eog"):
                require((block[field] == head[field]).all(), "inconsistent block " + field)
            require(head["first"] == head["pred"], "missing pending token")
            require(np.array_equal(block["pred"][1:], block["proposal"][:-1]), "wrong conditional prefix")
            require(np.array_equal(block["prefix"][1:, :-1], block["prefix"][:-1, 1:]),
                    "history changed within block")
            accepted_rows = block[:accepted]
            proposed = accepted_rows["tokens"] == accepted_rows["proposal"][:, None]
            require((accepted_rows["p"][proposed] > 0).all(), "impossible acceptance")
            if accepted < width:
                last = block[-1]
                chosen = last["tokens"] == last["proposal"]
                replacement = last["target_ids"] == last["final"]
                mass = last["target_probs"][replacement].sum()
                require(mass > 0, "replacement missing from target")
                # An accepted EOG ends the block before a bonus token is visible.
                if not (head["eog"] and last["proposal"] == last["final"]):
                    require(last["p"][chosen][0] < last["q"][chosen][0] and
                            mass > last["q"][last["tokens"] == last["final"]].sum(),
                            "impossible rejection or replacement")
            pos += n
            if pos < len(rows):
                following = rows[pos]
                require(not head["eog"] and following["base"] == head["base"] + accepted + 1 and
                        following["first"] == head["final"], "incorrect target rollback or EOG")
                tail = np.r_[head["prefix"], block["proposal"][:accepted], head["final"]]
                require(np.array_equal(following["prefix"], tail[-CODE["prefix"].shape[0]:]),
                        "uncommitted history")


def metrics(rows):
    """Only real draws have an acceptance length or a committed output."""
    overlap = np.minimum(rows["p"], rows["q"]).sum(axis=1)
    first = rows["step"] == 0
    blocks = rows[first]
    width = int(rows["width"][0])
    require((rows["width"] == width).all(), "mixed widths")
    accepted = blocks["accepted"]
    counts = np.bincount(accepted, minlength=width + 1)
    return dict(rows=len(rows), blocks=len(blocks), width=width, histogram=counts.tolist(),
                eog_blocks=int(blocks["eog"].sum()),
                delivered=int((1 + accepted - blocks["eog"]).sum() + len(np.unique(rows["task"]))),
                reached_by_position=np.bincount(rows["step"], minlength=width).tolist(),
                mean_accepted=float(accepted.mean()),
                delivered_per_block=float((1 + accepted - blocks["eog"]).mean()),
                coverage=float(rows["p"].sum(axis=1).mean()), overlap=float(overlap.mean()),
                first_overlap=float(overlap[first].mean()),
                by_position=[float(overlap[rows["step"] == i].mean()) if np.any(rows["step"] == i)
                             else None for i in range(width)])


def collect(exe, target, draft, fixture, output, width, limit, start, stop):
    manifest = json.loads(fixture.with_suffix(".json").read_text(encoding="utf-8"))
    require(digest(fixture) == manifest["fixture_sha256"], "changed fixture")
    require(0 <= start < stop <= len(manifest["groups"]) and width in (3, 5) and 8 <= limit <= 512,
            "invalid task range")
    require((stop - start) * limit * RECORD.itemsize + 8 <= 128 << 20, "split the trace")
    require(not any(output.with_suffix(s).exists() for s in (".json", ".bin", ".out", ".err")),
            "refusing to overwrite existing run")
    cmd = [str(x) for x in (exe, target, draft, fixture, output, limit, start, stop, "--rejection-" + str(width))]
    started = time.monotonic()
    with output.with_suffix(".out").open("xb") as stdout, output.with_suffix(".err").open("xb") as stderr:
        subprocess.run(cmd, check=True, stdout=stdout, stderr=stderr,
                       creationflags=getattr(subprocess, "BELOW_NORMAL_PRIORITY_CLASS", 0))
    elapsed = time.monotonic() - started
    data = read(output)
    require(np.array_equal(np.unique(data["task"]), np.arange(start, stop)) and
            (data["width"] == width).all(), "missing task or wrong width")
    tasks = {manifest["groups"][i]["id"]: metrics(data[data["task"] == i]) for i in range(start, stop)}
    summary = dict(width=width, limit=limit, start=start, stop=stop, elapsed_s=elapsed,
                   fixture_sha256=digest(fixture), draft_sha256=digest(draft), teacher_sha256=digest(exe),
                   trace_sha256=digest(output), tasks=tasks, pooled=metrics(data))
    with output.with_suffix(".json").open("x", encoding="utf-8") as stream:
        json.dump(summary, stream, indent=2, allow_nan=False)
    print(json.dumps(summary["pooled"], allow_nan=False), flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(dest="action", required=True)
    fixture = actions.add_parser("prepare")
    fixture.add_argument("plan", type=Path)
    fixture.add_argument("output", type=Path)
    fixture.add_argument("--blind-hash")
    runner = actions.add_parser("collect")
    for name in ("exe", "target", "draft", "fixture", "output"):
        runner.add_argument(name, type=Path)
    for name in ("width", "limit", "start", "stop"):
        runner.add_argument(name, type=int)
    options = vars(parser.parse_args())
    action = options.pop("action")
    (prepare if action == "prepare" else collect)(**options)
