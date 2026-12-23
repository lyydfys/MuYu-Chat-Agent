"""Verified target-only trace selection and compact, memory-mapped training data."""
from __future__ import annotations

import json
import sys
from pathlib import Path

import numpy as np
import torch

from capture_teacher import ROOT, TARGET_FILES, digest
from verify_target import validate_receipt

HERE = Path(__file__).resolve().parent
V3 = HERE.parent / "v3"
sys.path[:0] = [str(V3), str(V3 / "training"), str(V3.parent)]
import fit_v3_mobile as base
from data import Task, mapping, coverage
from prefix_model import tap_norm
from prefix_objective import prepare
from trace_validation import validate as check_trace

SOURCES = ("dataset.py", "objective.py", "fit_v4.py", "make_config.py", "diagnostics.py", "verify_target.py",
           "audit_prompts.py", "capture_teacher.py", "prepare_corpus.py", "holdout.py",
           "pair_data.py", "attn_mix_teacher.cpp", "build_attn_mix.ps1")
CACHE_DTYPE = np.dtype([("chosen", "<i4"), ("ids", "<i4", (20,)), ("probs", "<f4", (20,)),
                        ("features", "<f2", (10240,))])


def hashes():
    return {**base.current_code_hashes(), **{
        (HERE / name).relative_to(base.REPO).as_posix(): digest(HERE / name) for name in SOURCES}}


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def build_manifest(out, completed, fresh_only=False):
    from audit_prompts import audit
    if out.exists():
        raise FileExistsError(out)
    if not 0 <= completed <= 4:
        raise ValueError("invalid wave count")
    audit_doc = audit(ROOT)
    verified = validate_receipt(ROOT / "verified-target.json")
    capture = read_json(ROOT / "teacher-capture.json")
    if capture["sampling"].get("feature_source", "stream_mean") != "stream_mean":
        raise ValueError("legacy wave aggregation requires mean-stream features")
    if (capture["target"] != TARGET_FILES or capture["prompts"]["sha256"] != audit_doc["prompts_sha256"]
            or capture["blind_used_for_capture"] or not capture["sampling"]["target_only"]
            or capture["teacher"]["sha256"] != digest(Path(capture["teacher"]["path"]))):
        raise ValueError("invalid fresh teacher inputs")
    legacy = None if fresh_only else read_json(base.DEFAULT_RUN_ROOT / "data/splits.json")
    doc = dict(format="MCA-V4-SPLITS-01", utc=base.utcnow(), code=hashes(), target=verified,
               historical_limitations=capture["teacher"]["limitation"] if fresh_only else base.LIMITATIONS,
               audit=audit_doc, fresh_only=fresh_only, feature_source="stream_mean",
               fresh={k: v for k, v in capture.items() if k != "runs"},
               included_runs={}, completed=completed, splits={})
    for split in ("train", "dev"):
        rows = []
        for name, path in (() if fresh_only else base.DEFAULT_WAVES[1:]):
            entry = base.manifest_entry(legacy, name, split)
            if Path(entry["path"]).resolve() != (path / (split + ".bin")).resolve():
                raise ValueError("legacy trace path changed")
            base.verify_entry_files(entry)
            base.verify_entry_structure(entry)
            rows.append(entry)
        for index in range(4 if fresh_only and split == "dev" else completed):
            key = f"{split}-{index:02d}"
            run = capture["runs"][key]
            name = f"v4-{index:02d}"
            if (run["split"] != split or run["returncode"] or run["validation"] != "PASS"
                    or digest(Path(run["prompt_input"])) != run["prompt_sha256"]):
                raise ValueError("unverified capture shard " + key)
            entry = base.scan_wave(name, Path(run["trace"]).parent, split)
            if (entry["sha256"] != run["trace_sha256"] or entry["tasks"] != run["tasks"]
                    or entry["tokens"] != run["tokens"] or entry["log_out"]["sha256"] != run["stdout_sha256"]
                    or entry["log_err"]["sha256"] != run["stderr_sha256"]):
                raise ValueError("capture receipt mismatch")
            doc["included_runs"][key] = run
            rows.append(entry)
        for entry in rows:
            mask = audit_doc["masks"][entry["name"] + "/" + split]
            if mask["count"] != entry["tasks"]:
                raise ValueError("source prompts differ from trace count")
            entry["include"] = mask["include"]
            entry["included_tokens"] = sum(entry["lengths"][i] for i in entry["include"])
        doc["splits"][split] = dict(waves=rows, tasks=sum(len(e["include"]) for e in rows),
                                    tokens=sum(e["included_tokens"] for e in rows))
    print("manifest", base.write_json_new(out, doc), flush=True)
    for name, group in doc["splits"].items():
        print(name, group["tasks"], "tasks", group["tokens"], "tokens", flush=True)


def selected_tasks(entry, dest):
    """Reuse only a local, hashed cache derived from the exact selected rows."""
    base.verify_entry_files(entry)
    base.verify_entry_structure(entry)
    indices = entry["include"]
    if not indices:
        return []
    if indices != sorted(set(indices)) or indices[0] < 0 or indices[-1] >= entry["tasks"]:
        raise ValueError("invalid include indices")
    name = entry["name"] + "_" + entry["split"]
    dest.mkdir(parents=True, exist_ok=True)
    path = dest / (name + "-" + entry["sha256"][:16] + ".bin")
    proof = path.with_suffix(".json")
    if not proof.exists():
        tasks = base.read(entry["path"], name)
        base.check_tasks_against_entry(tasks, entry)
        tmp = path.with_suffix(".pending")
        with tmp.open("wb") as stream:
            for i in indices:
                t = tasks[i]
                rows = np.empty(len(t.chosen), dtype=CACHE_DTYPE)
                for field in CACHE_DTYPE.names:
                    rows[field] = getattr(t, field)
                rows.tofile(stream)
        del tasks
        tmp.replace(path)
        base.write_json_new(proof, {"raw": entry["sha256"], "include": indices, "sha256": digest(path)})
    info = read_json(proof)
    if info != {"raw": entry["sha256"], "include": indices, "sha256": digest(path)}:
        raise ValueError("trace cache identity changed")
    cache = np.memmap(path, dtype=CACHE_DTYPE, mode="r")
    tasks, offset = [], 0
    for i in indices:
        n = entry["lengths"][i]
        view = cache[offset:offset+n]
        tasks.append(Task(name, i, view["chosen"].copy(), view["ids"].copy(), view["probs"].copy(), view["features"]))
        offset += n
    if len(cache) != offset or offset != entry["included_tokens"]:
        raise ValueError("truncated cache or excess tokens")
    return tasks


def validate_feature_source(doc):
    source = doc.get("feature_source", "stream_mean")
    if source != doc["fresh"]["sampling"].get("feature_source", "stream_mean"):
        raise ValueError("feature source differs from the capture receipt")
    if "pair" not in doc:
        if source != "stream_mean":
            raise ValueError("mixed data needs a paired manifest")
        if doc.get("fresh_only"):
            from pair_data import capture_metadata, verify_run
            from audit_prompts import audit
            if doc["audit"] != audit(ROOT) or not 1 <= doc["completed"] <= 4:
                raise ValueError("unapproved pre-pair cohort")
            capture, _ = capture_metadata(ROOT, source, doc["audit"]["prompts_sha256"])
            prompts = read_json(ROOT / "prompts.json")["binary_shards"]
            for split, n in (("train", doc["completed"]), ("dev", 4)):
                entries = doc["splits"][split]["waves"]
                if len(entries) != n:
                    raise ValueError("incomplete control")
                for i, entry in enumerate(entries):
                    key = f"{split}-{i:02d}"
                    run = capture["runs"][key]
                    path = verify_run(ROOT, run, split, key, prompts[split][i])
                    if (entry["name"] != f"v4-{i:02d}" or entry["sha256"] != run["trace_sha256"]
                            or Path(entry["path"]).resolve() != path or run != doc["included_runs"][key]):
                        raise ValueError("unexpected control trace")
        return source
    from pair_data import capture_metadata, verify_run, MODES, MIXED, read_pair
    from audit_prompts import audit
    if (source not in MODES or doc["pair"]["format"] != "MCA-V4-FEATURE-PAIR-01" or
            doc["pair"]["script"] != digest(HERE / "pair_data.py") or doc["audit"] != audit(ROOT)):
        raise ValueError("unexpected feature pair or corpus membership")
    root = MIXED if source == "attn_mix" else ROOT
    capture, sampling = capture_metadata(root, source, doc["audit"]["prompts_sha256"])
    other_source = MODES[1 - MODES.index(source)]
    other_root = ROOT if source == "attn_mix" else MIXED
    other, other_sampling = capture_metadata(other_root, other_source, doc["audit"]["prompts_sha256"])
    if doc["pair"]["sampling"] != sampling or capture["teacher"] != doc["fresh"]["teacher"]:
        raise ValueError("teacher mismatch")
    if (other_sampling != sampling or doc["fresh"]["sampling"] != capture["sampling"]
            or doc["pair"]["prompts"] != doc["audit"]["prompts_sha256"]):
        raise ValueError("unmatched teacher sampling")
    questions = read_json(ROOT / "prompts.json")["binary_shards"]
    for split, count in (("train", doc["completed"]), ("dev", 4)):
        entries = doc["splits"][split]["waves"]
        if not 1 <= count <= 4 or len(entries) != count:
            raise ValueError("unexpected paired wave count")
        for i, entry in enumerate(entries):
            key = f"{split}-{i:02d}"
            run = capture["runs"][key]
            path = verify_run(root, run, split, key, questions[split][i])
            counterpart = verify_run(other_root, other["runs"][key], split, key, questions[split][i])
            pair = [path, counterpart] if source == "stream_mean" else [counterpart, path]
            proof = read_pair(*pair, entry["lengths"], set(entry["include"]))
            if (entry["name"] != f"v4-{i:02d}" or entry["sha256"] != run["trace_sha256"]
                    or Path(entry["path"]).resolve() != path or run != doc["included_runs"][key]
                    or proof != doc["pair"]["waves"][key]
                    or entry["included_tokens"] != doc["pair"]["waves"][key]["selected_rows"]):
                raise ValueError("cross-source or historical features in paired corpus")
    return source


class Corpus:
    def __init__(self, path, cfg):
        doc = read_json(path)
        if doc["format"] != "MCA-V4-SPLITS-01" or doc["code"] != hashes():
            raise ValueError("data manifest source fingerprints changed")
        if doc["target"] != validate_receipt(ROOT / "verified-target.json"):
            raise ValueError("target fingerprint changed")
        self.source = validate_feature_source(doc)
        if cfg["features"].get("source", "stream_mean") != self.source:
            raise ValueError("recipe differs from teacher feature source")
        self.doc = doc
        self.digest = digest(path)
        self.splits = {}
        self.cfg = cfg
        for split in ("train", "dev"):
            items = []
            seen = set()
            for entry in doc["splits"][split]["waves"]:
                key = entry["name"] + "/" + split
                if key in seen or entry["split"] != split or entry["include"] != doc["audit"]["masks"][key]["include"]:
                    raise ValueError("unapproved data selection")
                seen.add(key)
                items.extend(selected_tasks(entry, path.parent / "cache"))
            if not items or len(items) != doc["splits"][split]["tasks"]:
                raise ValueError("no examples or incorrect task count")
            self.splits[split] = items
        self.ids, self.mapping, train_coverage = mapping(self.splits["train"], cfg["model"]["vocab"])
        self.coverage = dict(train=float(train_coverage.mean()),
                             dev=float(coverage(self.splits["dev"], self.mapping).mean()))

    def example(self, task, device):
        x = Task(task.split, task.task, task.chosen, task.ids, task.probs,
                 np.array(task.features, copy=True, order="C"))
        return prepare(x, self.mapping, len(self.ids), device)

    @torch.no_grad()
    def calibrate(self, model):
        device = model.encode.weight.device
        moment = torch.zeros(10240, dtype=torch.float64, device=device)
        square = torch.zeros_like(moment)
        count = 0
        for item in self.splits["train"]:
            x = tap_norm(torch.as_tensor(item.features.copy(), device=device))
            moment += x.sum(0)
            square += x.square().sum(0)
            count += len(x)
        mean = moment / count
        model.center = mean.float()
        model.gain = ((square / count - mean.square()).clamp_min(0) + 0.15).rsqrt().float()
