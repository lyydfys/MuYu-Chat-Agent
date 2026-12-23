"""Export V4 using the feature source sealed by training. Never re-tag an old checkpoint."""
from __future__ import annotations

import argparse
import tempfile
from pathlib import Path

import torch

from capture_teacher import ROOT, digest
from compare_v4_p2 import check_build
from dataset import base, read_json
from make_config import validate
from verify_target import validate_receipt

import export_prefix
from export_v3_mobile import inspect_mca

TAGS = {"stream_mean": "MCAPFX02", "attn_mix": "MCAPFX03"}


def verify_candidate(folder):
    proof = read_json(folder / "training.json")
    if proof["format"] != "MCA-V4-COMPLETE-01":
        raise ValueError("unrecognized training record")
    artifacts = proof["artifacts"]
    for name in ("best.pt", "best.json", "init.json", "config.json", "vocab.json",
                 "data-manifest.json", "recipe.json", "dev.json", "last.pt", "train.jsonl"):
        actual = folder / name.replace("best.", "candidate.")
        if artifacts[name] != digest(actual):
            raise ValueError(f"training artifact changed: {actual.name}")
    card = read_json(folder / "candidate.json")
    cfg = validate(read_json(folder / "recipe.json"))
    manifest = read_json(folder / "data-manifest.json")
    deploy = read_json(folder / "config.json")
    init = read_json(folder / "init.json")
    mode = cfg["features"].get("source", "stream_mean")
    if (card["format"] != base.mm.TRAIN_CARD_FORMAT or card.get("lexical") or
            card["version_label"] != "V4" or card["architecture"] != base.mm.TRANSITION_ARCH
            or card["parent_checkpoint"] is not None or init["parent_checkpoint"] is not None
            or init["mode"] != "random" or init["seed"] != card["seed"]
            or card["competitor_weights_used"] is not False or card["competitor_trajectories_used"] is not False
            or card["holdout_used"] is not False or card["blind_used"] is not False
            or proof["recipe"] != cfg or init["options_sha256"] != artifacts["recipe.json"]
            or init["manifest_sha256"] != proof["manifest_sha256"]
            or proof["manifest_sha256"] != artifacts["data-manifest.json"]
            or manifest["target"] != validate_receipt(ROOT / "verified-target.json")
            or manifest["fresh"]["sampling"].get("feature_source", "stream_mean") != mode
            or manifest["fresh"]["sampling"]["target_only"] is not True
            or manifest["fresh"]["sampling"]["draft_loaded"] or manifest["fresh"]["sampling"]["mtp_loaded"]
            or manifest["feature_source"] != mode or card["feature_source"] != mode
            or (mode == "attn_mix" and "pair" not in manifest)
            or deploy["context"]["feature_source"] != mode or deploy["export_format"] != TAGS[mode]
            or deploy["context"]["feature_taps"] != cfg["features"]["taps"]
            or deploy["target_model_fingerprint"] != [s["sha256"] for s in manifest["target"]["shards"]]
            or deploy["tokenizer_fingerprint"] != manifest["target"]["tokenizer"]["sha256"]):
        raise ValueError("candidate feature, initialization or target binding failed")
    for key, name in (("init_sha256", "init.json"), ("weights_sha256", "best.pt"),
                      ("data_manifest_sha256", "data-manifest.json"),
                      ("deployment_config_sha256", "config.json"), ("vocab_file_sha256", "vocab.json")):
        if card[key] != artifacts[name]:
            raise ValueError("card inconsistent with training metadata: " + name)
    model, ids, _ = export_prefix.load_prefix(folder / "candidate.pt", feature_source=mode)
    if (read_json(folder / "vocab.json")["ids"] != ids.tolist()
            or deploy["vocab"]["ids_sha256"] != base.mm.vocab_digest(ids)):
        raise ValueError("vocabulary changed")
    return mode, model, ids, card


def export(folder, build):
    output = folder / "candidate.mca"
    receipt = folder / "export.json"
    if output.exists() or receipt.exists():
        raise FileExistsError("use an unexported selection")
    checker = check_build(build.resolve(), "check_v4.exe")
    torch.set_num_threads(1)
    mode, model, ids, card = verify_candidate(folder)
    with tempfile.TemporaryDirectory(dir=folder) as work:
        staged = Path(work) / "candidate.mca"
        export_prefix.encode(staged, model, ids)
        inspection = inspect_mca(staged, model, ids, TAGS[mode])
        parity = export_prefix.parity(checker, staged, model, ids)
        if (parity["distributions"] != 100 or not parity["top_equal"]
                or parity["max_abs"] > 1e-4 or parity["rejected"] != 4):
            raise ValueError("native parity failure")
        if digest(staged) != inspection["file_sha256"]:
            raise RuntimeError("export changed during validation")
        doc = dict(format="MCA-V4-EXPORT-01", export_format=TAGS[mode], feature_source=mode,
                   output_sha256=inspection["file_sha256"], output_bytes=inspection["file_bytes"],
                   checkpoint_sha256=card["weights_sha256"], seed=card["seed"], epoch=card["selected_epoch"],
                   validation=parity, inspection=inspection, build_sha256=digest(build),
                   checker_sha256=digest(checker), exporter_sha256=digest(Path(__file__)),
                   manifest_sha256=card["data_manifest_sha256"], training_sha256=digest(folder / "training.json"))
        proof = Path(work) / "export.json"
        base.write_json_new(proof, doc)
        staged.rename(output)
        proof.rename(receipt)
    print(output, mode, doc["output_sha256"], parity, flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--folder", type=Path, required=True)
    p.add_argument("--build", type=Path, required=True)
    args = p.parse_args()
    export(args.folder, args.build)
