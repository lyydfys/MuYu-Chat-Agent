"""Build matched feature sets from independently sampled Qwen4-only traces.

Restrict the comparison to pre-audited fresh examples. Teacher probabilities,
chosen tokens, training membership and token order must match byte for byte.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import struct
from pathlib import Path

import numpy as np

from capture_teacher import HERE, ROOT, MIXED, TARGET_FILES, digest, mixed_teacher
from verify_target import validate_receipt

TAPS = [20, 24, 28, 32, 36]
HEADER = struct.pack("<8s4i", b"MCAV3P02", 5, 2048, 20, 248320)
RECORD = struct.Struct("<4i")
MODES = ("stream_mean", "attn_mix")


def load(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def read_pair(left, right, lengths, selected):
    """Check identity on all rows, summarize features separately on eligible rows."""
    n, total = 0, 0
    cosine = np.zeros(5, dtype=np.float64)
    all_cosine = np.zeros_like(cosine)
    ids = hashlib.sha256()
    with left.open("rb") as a, right.open("rb") as b:
        if a.read(24) != HEADER or b.read(24) != HEADER:
            raise ValueError("invalid trace header")
        for task, rows in enumerate(lengths):
            for step in range(rows):
                hdr = a.read(RECORD.size)
                if len(hdr) != RECORD.size or b.read(RECORD.size) != hdr:
                    raise ValueError(f"teacher labels diverge at task {task}, step {step}")
                i, j, chosen, count = RECORD.unpack(hdr)
                if (i, j) != (task, step) or not 0 <= chosen < 248320 or not 1 <= count <= 20:
                    raise ValueError("invalid trace identifiers")
                support = a.read(8 * count)
                if len(support) != 8 * count or support != b.read(len(support)):
                    raise ValueError(f"teacher probabilities differ at task {task}, step {step}")
                f, g = [np.frombuffer(src.read(40960), dtype="<f4").reshape(5, 2048) for src in (a, b)]
                similarity = np.sum(f*g, axis=1) / (np.linalg.norm(f, axis=1)*np.linalg.norm(g, axis=1))
                if not np.isfinite(similarity).all() or (similarity > 1.00001).any():
                    raise ValueError("invalid input features")
                if task in selected:
                    ids.update(hdr + support)
                    n += 1
                    cosine += similarity
                total += 1
                all_cosine += similarity
        if a.read(1) or b.read(1):
            raise ValueError("trailing trace rows")
    if not total or np.any(all_cosine / total >= 0.99999) or (n and np.any(cosine / n >= 0.99999)):
        raise ValueError("missing or indistinguishable layer taps")
    return dict(rows=total, selected_rows=n, labels_sha256=ids.hexdigest(),
                cosine_per_layer=(cosine / n).tolist() if n else None, feature_taps=TAPS)


def capture_metadata(root, source, prompts):
    data = load(root / "teacher-capture.json")
    teacher = data["teacher"]
    sampling = data["sampling"].copy()
    if (data["format"] != "MCA-V4-TARGET-CAPTURE-01" or data["target"] != TARGET_FILES
            or data["blind_used_for_capture"] or data["prompts"]["sha256"] != prompts
            or sampling.pop("feature_source", "stream_mean") != source
            or sampling["feature_taps"] != TAPS or not sampling["target_only"]
            or sampling["mtp_loaded"] or sampling["draft_loaded"]
            or digest(Path(teacher["path"])) != teacher["sha256"]
            or digest(Path(teacher["source"])) != teacher["source_sha256"]):
        raise ValueError("unverified teacher inputs")
    if source == "attn_mix":
        build = Path(teacher["build"])
        if digest(build) != teacher["build_sha256"] or mixed_teacher(build) != Path(teacher["path"]):
            raise ValueError("invalid mixed teacher build")
    return data, sampling


def verify_run(root, record, split, key, question):
    path = Path(record["trace"]).resolve()
    if (not path.is_relative_to((root / "traces").resolve()) or record["split"] != split
            or question["name"] != key or record["tasks"] != question["count"]
            or record["prompt_sha256"] != question["sha256"]
            or record["validation"] != "PASS" or record["returncode"] != 0
            or record["cap"] != (512 if split == "train" else 256)
            or any(digest(Path(record[k])) != record[k + "_sha256"] for k in ("trace", "stdout", "stderr"))):
        raise ValueError(f"unverified {key}")
    marker = b"MCA_V4_FEATURES=attn_mix" in Path(record["stderr"]).read_bytes().splitlines()
    if marker != (root == MIXED):
        raise ValueError("unexpected feature marker")
    return path


def build(out, waves):
    from audit_prompts import audit
    from dataset import base, hashes
    from trace_validation import validate
    if out.exists() or waves not in range(1, 5):
        raise ValueError("new destination and 1..4 training waves required")
    membership = audit(ROOT)
    target = validate_receipt(ROOT / "verified-target.json")
    questions = load(ROOT / "prompts.json")["binary_shards"]
    roots = (ROOT, MIXED)
    captures = [capture_metadata(r, s, membership["prompts_sha256"])
                for r, s in zip(roots, MODES, strict=True)]
    if captures[0][1] != captures[1][1]:
        raise ValueError("sampling configuration differs")
    documents, proof = [], {}
    for (capture, _), mode in zip(captures, MODES, strict=True):
        documents.append(dict(format="MCA-V4-SPLITS-01", utc=base.utcnow(),
                              code=hashes(), target=target, feature_source=mode,
                              historical_limitations=capture["teacher"].get("limitation", "No legacy waves"),
                              audit=membership, fresh={k: v for k, v in capture.items() if k != "runs"},
                              included_runs={}, completed=waves, splits={}))
    for split, count in (("dev", 4), ("train", waves)):
        for doc in documents:
            doc["splits"][split] = dict(waves=[], tasks=0, tokens=0)
        for index in range(count):
            key, name = f"{split}-{index:02d}", f"v4-{index:02d}"
            select = membership["masks"][name + "/" + split]
            paths, lengths = [], []
            for root, (capture, _), doc in zip(roots, captures, documents, strict=True):
                run = capture["runs"][key]
                path = verify_run(root, run, split, key, questions[split][index])
                paths.append(path)
                seq = validate(path, run["tasks"], run["cap"], Path(run["stdout"]))
                lengths.append(seq)
                if len(seq) != select["count"] or sum(seq) != run["tokens"]:
                    raise ValueError("task count changed")
                entry = base.scan_wave(name, path.parent, split)
                if entry["sha256"] != run["trace_sha256"] or entry["lengths"] != seq:
                    raise ValueError("input changed during scan")
                entry["include"] = select["include"]
                entry["included_tokens"] = sum(seq[k] for k in entry["include"])
                bucket = doc["splits"][split]
                bucket["waves"].append(entry)
                bucket["tokens"] += entry["included_tokens"]
                bucket["tasks"] += len(entry["include"])
                doc["included_runs"][key] = run
            if lengths[0] != lengths[1]:
                raise ValueError(f"teacher sample length mismatch in {key}")
            proof[key] = read_pair(*paths, lengths[0], set(select["include"]))
            print(key, proof[key], flush=True)
    if hashes() != documents[0]["code"]:
        raise ValueError("source changed")
    out.mkdir(exist_ok=False, parents=True)
    comparison = dict(format="MCA-V4-FEATURE-PAIR-01", sampling=captures[0][1], waves=proof,
                      script=digest(Path(__file__)), prompts=membership["prompts_sha256"])
    for doc in documents:
        doc["pair"] = comparison
        dest = out / (doc["feature_source"] + ".json")
        print(dest, base.write_json_new(dest, doc), flush=True)
    base.write_json_new(out / "paired.json", comparison)
    print({k: (v["tasks"], v["tokens"]) for k, v in documents[0]["splits"].items()}, flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--waves", type=int, default=4)
    args = parser.parse_args()
    build(args.out, args.waves)
