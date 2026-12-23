"""Collect paired residuals for local Qwen4 MTP calibration on fresh V4 data only."""
from __future__ import annotations

import argparse
from dataclasses import dataclass
from hashlib import sha256
from pathlib import Path
import struct
import subprocess

import numpy as np

from audit_prompts import paired
from capture_teacher import ROOT, TARGET_FILES, digest
from pair_data import HEADER, RECORD, load
from verify_target import validate_receipt

DIM = 8192
# The width-32 teacher changed earlier HC states when a later token was
# replaced in the same batch. Keep the reference solely for measuring drift.
# Consume one known token per call for all production training examples.
CAPTURE_WIDTH = 1
DT = np.dtype([("token", "<i4"), ("pred", "<f2", DIM), ("actual", "<f2", DIM)])
HEAD = struct.Struct("<8siii")
PAIR = struct.Struct("<ii")


@dataclass
class Sample:
    name: str
    prompt: str
    tokens: np.ndarray

    def freeze(self):
        return dict(name=self.name, prompt_sha256=sha256(self.prompt.encode()).hexdigest(),
                    sequence_sha256=sha256(self.tokens.tobytes()).hexdigest(), length=len(self.tokens))


def verified_exe(proof, program):
    doc = load(proof)
    expected = (proof.parent / (program + ".exe")).resolve()
    if (doc["format"] != "MCA-V4-STATE-BUILD-01" or doc["program"] != program
            or Path(doc["binary"]["Path"]).resolve() != expected
            or not {program + ".cpp", "host-build.json", "build_late.ps1"}.issubset(
                {Path(i["Path"]).name for i in doc["inputs"]})):
        raise ValueError("invalid state harness receipt")
    for record in doc["inputs"] + [doc["binary"]]:
        if digest(Path(record["Path"])) != record["Hash"].lower():
            raise ValueError("state harness changed")
    return expected


def tokens_by_task(entry):
    """Read the sampled continuation only. The trace digest was verified upstream."""
    with Path(entry["path"]).open("rb") as stream:
        if stream.read(len(HEADER)) != HEADER:
            raise ValueError("invalid teacher file")
        for index, n in enumerate(entry["lengths"]):
            ids = np.empty(n, dtype="<i4")
            for row in range(n):
                t, i, tok, k = RECORD.unpack(stream.read(RECORD.size))
                if t != index or row != i or not 1 <= k <= 20 or not 0 <= tok < 248320:
                    raise ValueError("malformed teacher row")
                support = np.frombuffer(stream.read(8 * k), dtype=[("id", "<i4"), ("p", "<f4")])
                if len(support) != k or not np.any((support["id"] == tok) & (support["p"] > 0)):
                    raise ValueError("missing teacher label")
                ids[row] = tok
                stream.seek(40960, 1)
            yield ids
        if stream.tell() != entry["bytes"] or stream.read(1):
            raise ValueError("incomplete or trailing rows")


def samples(manifest, split):
    from dataset import hashes, validate_feature_source
    doc = load(manifest)
    if (split not in {"train", "dev"} or doc["format"] != "MCA-V4-SPLITS-01"
            or doc["code"] != hashes() or not doc.get("fresh_only") or doc["completed"] != 4
            or doc["target"] != validate_receipt(ROOT / "verified-target.json")
            or validate_feature_source(doc) != "stream_mean"):
        raise ValueError("fresh complete V4 cohort required")
    permitted = doc["splits"][split]
    questions = load(ROOT / "prompts.json")["splits"][split]
    result = []
    for index, entry in enumerate(permitted["waves"]):
        key = f"{split}-{index:02d}"
        recorded = doc["included_runs"][key]
        mask = doc["audit"]["masks"][entry["name"] + "/" + split]
        prompt_file = Path(recorded["prompt_input"])
        prompts = paired.read_prompt_binary(prompt_file)
        if (entry["include"] != mask["include"] or len(prompts) != mask["count"]
                or digest(prompt_file) != recorded["prompt_sha256"] or len(prompts) != len(entry["lengths"])):
            raise ValueError("untrusted selection or prompt shard")
        for i, ids in enumerate(tokens_by_task(entry)):
            if i not in entry["include"]:
                continue
            q = questions[index * (32 if split == "train" else 4) + i]
            if (q["prompt"] != prompts[i] or sha256(prompts[i].encode()).hexdigest() != q["sha256"]
                    or not 2 <= len(ids) <= (512 if split == "train" else 256)):
                raise ValueError("prompt or continuation mismatch")
            result.append(Sample(f"{key}-{i}", prompts[i], ids))
    if len(result) != permitted["tasks"] or sum(len(s.tokens) for s in result) != permitted["tokens"]:
        raise ValueError("cohort counts")
    return result


def encode(items):
    raw = bytearray(struct.pack("<i", len(items)))
    if not 1 <= len(items) <= 4096:
        raise ValueError("task count")
    for sample in items:
        q, tokens = sample.prompt.encode(), sample.tokens
        if (not 0 < len(q) <= 8192 or b"<|" in q or not 2 <= len(tokens) <= 512
                or tokens.ndim != 1 or tokens.dtype != np.dtype("<i4") or tokens.min() < 0 or tokens.max() >= 248320):
            raise ValueError("invalid state fixture")
        raw.extend(struct.pack("<i", len(q)) + q + struct.pack("<i", len(tokens)) + tokens.tobytes())
    return bytes(raw)


def verify_values(rows):
    for first in range(0, len(rows), 64):
        x = rows[max(0, first-1):first+64].astype(np.float32)
        if (not np.isfinite(x).all() or np.any(np.linalg.norm(x, axis=-1) < 1e-7)
                or np.any((x[:-1] == x[1:]).all(axis=-1))):
            raise ValueError("missing, stale or invalid residual")


def read(path, items, width):
    """Return views grouped by prompt to prevent cross-prompt state shifts."""
    data = np.memmap(path, mode="r", dtype=np.uint8)
    if HEAD.unpack_from(data) != (b"MCAHC401", len(items), DIM, width):
        raise ValueError("wrong capture header")
    offset, result = HEAD.size, []
    for i, sample in enumerate(items):
        n = len(sample.tokens) - 1
        if PAIR.unpack_from(data, offset) != (i, n):
            raise ValueError("wrong task order")
        offset += PAIR.size
        first = np.frombuffer(data, "<f2", DIM, offset)
        offset += DIM * 2
        rows = np.frombuffer(data, DT, n, offset)
        offset += n * DT.itemsize
        if not np.array_equal(rows["token"], sample.tokens[:-1]):
            raise ValueError("wrong state shift")
        verify_values(first[None])
        for field in ("pred", "actual"):
            verify_values(rows[field])
        if np.array_equal(rows["actual"][0], first) or np.any((rows["actual"] == rows["pred"]).all(1)):
            raise ValueError("identity or stale residual")
        result.append((first, rows))
    if offset != len(data):
        raise ValueError("trailing capture")
    return result


def capture(dest, items, width, exe):
    dest.mkdir(parents=True, exist_ok=False)
    source, result, stdout, stderr = [dest / name for name in ("prompt.bin", "states.bin", "run.out", "run.err")]
    source.write_bytes(encode(items))
    command = [str(exe), TARGET_FILES[0]["path"], str(source), str(result), str(width)]
    with stdout.open("xb") as log, stderr.open("xb") as err:
        subprocess.run(command, check=True, stdout=log, stderr=err, timeout=21600)
    expected = [f"task={i} transitions={len(s.tokens)-1}" for i, s in enumerate(items)]
    if stdout.read_text().splitlines() != expected or source.read_bytes() != encode(items):
        raise ValueError("native task completion mismatch")
    values = read(result, items, width)
    files = {p.name: digest(p) for p in [source, result, stdout, stderr]}
    receipt = dict(width=width, files=files, tasks=[s.freeze() for s in items], argv=command)
    paired.write_new_json(dest / "capture.json", receipt)
    print(dest.name, len(items), "tasks", sum(len(r) for _, r in values), "transitions", flush=True)
    return values, receipt


def cosines(x, y):
    x, y = x.astype(np.float32), y.astype(np.float32)
    return np.sum(x*y, axis=-1) / (np.linalg.norm(x, axis=-1) * np.linalg.norm(y, axis=-1))


def check_smoke(a, b, changed, change_at):
    if not a or not len(a) == len(b) == len(changed) or change_at < 1:
        raise ValueError("missing or misaligned causality test")
    report = {}
    for key in ("pred", "actual"):
        aligned = np.concatenate([cosines(x[1][key], y[1][key]) for x, y in zip(a, b, strict=True)])
        report[key] = dict(mean=float(aligned.mean()), minimum=float(aligned.min()))
        if not np.isfinite(aligned).all() or aligned.mean() < 0.95:
            raise ValueError(f"batch width mismatch {report}")
        for (first, left), (other, right) in zip(a, changed, strict=True):
            if len(left) != len(right) or change_at >= len(left):
                raise ValueError("wrong modification location")
            if (not np.array_equal(first, other) or not np.array_equal(left[key][:change_at], right[key][:change_at])
                    or np.array_equal(left[key][change_at], right[key][change_at])):
                raise ValueError("future leakage or ignored input")
    return dict(batch_cosine=report, future_invariance="PASS", unchanged_rows_per_task=change_at)


def causal_receipt(doc):
    if (doc.get("format") != "MCA-V4-MTP-PAIRS-02" or doc.get("operation") != "smoke"
            or doc.get("capture_width") != CAPTURE_WIDTH
            or doc["smoke"]["future_invariance"] != "PASS"
            or doc["smoke"]["unchanged_rows_per_task"] != 23
            or any(doc["runs"][key]["width"] != n for key, n in
                   (("batch_reference", 32), ("single", CAPTURE_WIDTH), ("modified_single", CAPTURE_WIDTH)))):
        raise ValueError("verified sequential capture required")


def main(args):
    exe = verified_exe(args.build, "state_teacher")
    doc = dict(format="MCA-V4-MTP-PAIRS-02", capture_width=CAPTURE_WIDTH,
               manifest=digest(args.manifest), code=digest(Path(__file__)),
               build=digest(args.build), target=validate_receipt(ROOT / "verified-target.json"),
               role="local target internal MTP. No external drafts, weights or completions.",
               operation=args.operation, runs={})
    args.out.mkdir(exist_ok=False, parents=True)
    if args.operation == "smoke":
        tasks = [Sample(t.name, t.prompt, t.tokens[:32]) for t in samples(args.manifest, "dev")[:2]]
        alt = [Sample(t.name, t.prompt, t.tokens.copy()) for t in tasks]
        for r in alt:
            r.tokens[23] = (r.tokens[23] + 7) % 20000
        a, doc["runs"]["single"] = capture(args.out / "single", tasks, CAPTURE_WIDTH, exe)
        b, doc["runs"]["batch_reference"] = capture(args.out / "batch_reference", tasks, 32, exe)
        c, doc["runs"]["modified_single"] = capture(args.out / "modified_single", alt, CAPTURE_WIDTH, exe)
        doc["smoke"] = check_smoke(a, b, c, 23)
        causal_receipt(doc)
        print(doc["smoke"])
    else:
        prior = load(args.smoke / "receipt.json")
        causal_receipt(prior)
        if (any(doc[k] != prior[k] for k in ("manifest", "code", "build", "target"))
                or prior["operation"] != "smoke" or prior["smoke"]["future_invariance"] != "PASS"):
            raise ValueError("successful matching smoke required")
        doc["smoke_receipt"] = digest(args.smoke / "receipt.json")
        for split in ("dev", "train"):
            items = samples(args.manifest, split)
            for start in range(0, len(items), 16):
                name = f"{split}-{start//16:02d}"
                _, doc["runs"][name] = capture(args.out / name, items[start:start+16], CAPTURE_WIDTH, exe)
    if (doc["target"] != validate_receipt(ROOT / "verified-target.json") or doc["manifest"] != digest(args.manifest)
            or doc["build"] != digest(args.build) or doc["code"] != digest(Path(__file__))
            or verified_exe(args.build, "state_teacher") != exe):
        raise ValueError("state inputs changed")
    paired.write_new_json(args.out / "receipt.json", dict(doc, utc=paired.utc_now()))


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("operation", choices=["smoke", "collect"])
    for arg in ("manifest", "build", "out"):
        p.add_argument("--" + arg, type=Path, required=True)
    p.add_argument("--smoke", type=Path)
    args = p.parse_args()
    if args.operation == "collect" and args.smoke is None:
        p.error("provide --smoke for collection")
    main(args)
