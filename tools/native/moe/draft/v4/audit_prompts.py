"""Build a reproducible training inclusion mask before looking at dev outcomes."""
from __future__ import annotations

import argparse
import hashlib
import importlib
import json
import re
import sys
from difflib import SequenceMatcher
from pathlib import Path

from capture_teacher import ROOT, digest
from prepare_corpus import norm

V3 = Path(__file__).resolve().parents[1] / "v3"
sys.path.insert(0, str(V3))
import benchmark_v3_paired as paired

# Matched manually by task semantics. Train-to-train variants are harmless
# when all versions stay on the same side of the split.
EXCLUDE = {
    "wave2": {13, 26, 35, 42, 46},
    "wave3": {0, 2, 6, 9, 11},
    "wave4": {9, 18, 21, 23},
    "v4-train": {17, 20, 21, 32, 34, 37, 40, 41, 42, 44, 47, 48, 53, 57, 60, 63,
                 67, 71, 73, 74, 77, 83, 84, 85, 86, 89, 90, 91, 92, 93, 117, 120},
}
# Only one version of topic-near-duplicates contributes to dev selection.
DEV_EXCLUDE = {
    "wave3": {4},
    "wave4": {6},
    "v4-dev": {0, 1, 2, 3, 4, 5, 6, 12, 13},
}
HOLDOUT = "8a647e63e4f19b88d8f8f4bf01083a3f6158e5698845cfbc3bc2312a9707af02"
QUESTION_BYTES = "1aaa4966e4247861fdff0a3ee059d8ea2a3a6e2554fbdcc7e20cd01626a39ce4"


def verify_holdout(directory):
    doc = directory / "questions.json"
    binary = directory / "questions.bin"
    if digest(doc) != HOLDOUT or digest(binary) != QUESTION_BYTES:
        raise ValueError("held-out questions differ from the frozen set")
    return paired.load_prompts(binary, doc)


def words(text):
    return set(re.findall(r"[a-z0-9]+|[\u4e00-\u9fff]", text.lower())) - {
        "a", "the", "and", "an", "of", "with", "for", "or", "to", "in", "that",
        "implement", "create", "build", "write", "single", "file", "using", "offline",
    }


def find_matches(left, right):
    findings = []
    candidates = [(key, text, words(text)) for key, text in right.items()]
    for key, text in left.items():
        features = words(text)
        for other, other_text, other_features in candidates:
            exact = norm(text) == norm(other_text)
            score = len(features & other_features) / max(1, len(features | other_features))
            if score < 0.18 and not exact:
                continue
            ratio = SequenceMatcher(None, norm(text), norm(other_text), autojunk=False).ratio()
            if exact or score >= 0.30 or ratio >= 0.59:
                findings.append(dict(train=key, test=other, exact=exact,
                                     jaccard=round(score, 4), ratio=round(ratio, 4)))
    return findings


def audit(root=ROOT):
    prompts = json.loads((root / "prompts.json").read_text(encoding="utf-8"))
    sources = {}
    for i in (2, 3, 4):
        module = importlib.import_module(f"prompts_wave{i}")
        sources[f"wave{i}"] = {s: getattr(module, s.upper(), []) for s in ("train", "dev", "blind")}
    fresh = {}
    for split in ("train", "dev", "blind"):
        fresh[split] = []
        for shard in prompts["binary_shards"][split]:
            path = Path(shard["path"])
            if digest(path) != shard["sha256"]:
                raise ValueError("prompt bytes differ")
            fresh[split] += paired.read_prompt_binary(path)
        if fresh[split] != [x["prompt"] for x in prompts["splits"][split]]:
            raise ValueError("prompt mismatch")
    sources["v4"] = fresh
    sources["final"] = {"blind": verify_holdout(root / "holdout")["prompts"]}
    sources["legacy"] = {"blind": importlib.import_module("prompts_wave4_blind").BLIND}
    masks = {}
    partitions = {"train": {}, "dev": {}, "blind": {}}
    for source, splits in sources.items():
        for split, questions in splits.items():
            for i, question in enumerate(questions):
                key = f"{source}:{split}:{i}"
                partitions[split][key] = question
                if split == "blind":
                    continue
                mask = EXCLUDE if split == "train" else DEV_EXCLUDE
                cap = 32 if split == "train" else 4
                wave = f"v4-{i // cap:02d}" if source == "v4" else source
                select = masks.setdefault(f"{wave}/{split}", dict(count=0, include=[], excluded={}))
                select["count"] += 1
                local = i % cap if source == "v4" else i
                if i in mask.get(f"v4-{split}" if source == "v4" else source, set()):
                    select["excluded"][str(local)] = "reserved or repeated evaluation topic"
                else:
                    select["include"].append(local)
    held = {**partitions["dev"], **partitions["blind"]}
    matches = find_matches(partitions["train"], held)
    for item in matches:
        source, _, num = item["train"].split(":")
        idx = int(num)
        wave = f"v4-{idx // 32:02d}" if source == "v4" else source
        local = idx % 32 if source == "v4" else idx
        selection = masks[wave + "/train"]
        if local in selection["include"]:
            selection["include"].remove(local)
            selection["excluded"][str(local)] = "lexical cross-split match " + item["test"]
    for source, items in sources.items():
        for index, text in enumerate(items.get("train", [])):
            if re.search(r"pelican|bicycl|tricycle|鹈鹕|自行车", text, re.I):
                wave = f"v4-{index // 32:02d}" if source == "v4" else source
                if (index % 32 if source == "v4" else index) in masks[wave + "/train"]["include"]:
                    raise ValueError("unfiltered animation benchmark topic")
    final = {k: t for k, t in held.items() if k.startswith("final:")}
    if find_matches({k: t for k, t in held.items() if not k.startswith("final:")}, final):
        raise ValueError("held-out prompt near duplicate")
    return dict(format="MCA-V4-INCLUSION-01", masks=masks, lexical_matches=matches,
                holdout_sha256=HOLDOUT, prompts_sha256=digest(root / "prompts.json"),
                policy="Exclude wave1 (missing prompt source), manually related topics and lexical matches. Only unmasked training tasks feed vocabulary, calibration and gradients.",
                limitation="Wave2-4 source prompts are reconstructed from local scripts. Historical capture and original prompt/target receipts missing.",
                source_sha256={name: digest(V3 / (name + ".py")) for name in
                               ("prompts_wave2", "prompts_wave3", "prompts_wave4", "prompts_wave4_blind")},
                script_sha256=digest(Path(__file__)))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path)
    options = parser.parse_args()
    result = audit()
    if options.out:
        with options.out.open("x", encoding="utf-8") as f:
            json.dump(result, f, indent=2)
    print("lexical flags", len(result["lexical_matches"]))
    for key, mask in result["masks"].items():
        print(key, len(mask["include"]), "/", mask["count"], mask["excluded"].keys())
