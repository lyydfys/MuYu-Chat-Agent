"""Independent V4 CUDA training and development-only checkpoint selection."""
from __future__ import annotations

import argparse
import json
import math
import os
import random
import shutil
import time
from pathlib import Path

import numpy as np
import torch

from dataset import Corpus, base, build_manifest, hashes, read_json
from diagnostics import row_stats, summarize, top_mass
from make_config import validate
from objective import loss
from prefix_objective import predict

mm = base.mm


def save_pt(path, data):
    pending = path.with_suffix(".pending")
    torch.save(data, pending)
    os.replace(pending, path)
    return base.sha(path)


def set_seed(seed, options):
    torch.set_num_threads(options["num_threads"])
    torch.backends.cuda.matmul.allow_tf32 = False
    torch.backends.cudnn.allow_tf32 = False
    random.seed(seed)
    np.random.seed(seed)
    torch.manual_seed(seed)
    if not torch.cuda.is_available():
        raise RuntimeError("V4 training requires CUDA")
    torch.cuda.manual_seed_all(seed)


@torch.no_grad()
def replay(model, corpus, details=False):
    model.eval()
    rows = []
    for task in corpus.splits["dev"]:
        item = corpus.example(task, model.encode.weight.device)
        _, copy, q, survival, _, _ = predict(model, item)
        if details:
            record = row_stats(item, q)
            record["mean_copy"] = float((1 - copy[0, :, -1]).mean())
            record["delivery_top64"] = row_stats(item, top_mass(q, 64))["delivery"]
        else:
            from draft_renewal import evaluate
            values = survival.T.cpu().numpy()
            cost = evaluate(values).cost
            record = dict(task=item.name, tokens=len(values), steps=cost, delivery=len(values) / cost,
                          first_survival=float(values[:, 0].mean()))
        rows.append(record)
    return dict(summary=summarize(rows), tasks=rows)


def metadata(out, cfg, seed, corpus, model, shape):
    initial = mm.initial_state_summary(model)
    data = base.write_json_new(out / "data-manifest.json", corpus.doc)
    if data != corpus.digest:
        raise RuntimeError("manifest serialization changed")
    ids_hash = mm.vocab_digest(corpus.ids)
    vocab = base.write_json_new(out / "vocab.json", dict(format=mm.VOCAB_FORMAT,
                                ids=corpus.ids.tolist(), ids_sha256=ids_hash, coverage=corpus.coverage))
    deploy = mm.deployment_config(cfg["architecture"], shape, ids_hash, cfg["model"]["vocab"],
                                  {k: list(v.shape) for k, v in model.state_dict().items()})
    feature = cfg["features"].get("source", "stream_mean")
    deploy["context"]["feature_source"] = feature
    if feature == "attn_mix":
        deploy["export_format"] = "MCAPFX03"
    deploy.update(target_model_fingerprint=[x["sha256"] for x in corpus.doc["target"]["shards"]],
                  tokenizer_fingerprint=corpus.doc["target"]["tokenizer"]["sha256"],
                  fingerprint_note=corpus.doc["historical_limitations"])
    deploy_hash = base.write_json_new(out / "config.json", deploy)
    init = dict(format=mm.INIT_FORMAT, architecture=cfg["architecture"], seed=seed, mode="random",
                parent_checkpoint=None, initial_parameters=initial, manifest_sha256=data,
                options_sha256=base.write_json_new(out / "recipe.json", cfg),
                torch_version=str(torch.__version__), cuda=torch.version.cuda,
                gpu=torch.cuda.get_device_name(0), command=base.command_line(), utc=base.utcnow())
    init_hash = base.write_json_new(out / "init.json", init)
    return dict(format=mm.TRAIN_CARD_FORMAT, architecture=cfg["architecture"], seed=seed,
                model=cfg["name"], version_label="V4", initialization=mm.INITIALIZATION_TEXT,
                config=shape, parent_checkpoint=None, init_sha256=init_hash,
                data_manifest_sha256=data, deployment_config_sha256=deploy_hash,
                vocab_file_sha256=vocab, loss=cfg["loss"], recipe=cfg["recipe"],
                competitor_weights_used=False, competitor_trajectories_used=False,
                holdout_used=False, blind_used=False, selection=cfg["selection"],
                data_limitations=corpus.doc["historical_limitations"],
                feature_source=feature)


def train_epoch(model, corpus, optimizer, cfg, epoch):
    tasks = corpus.splits["train"]
    order = list(range(len(tasks)))
    random.shuffle(order)
    model.train()
    total = torch.zeros((), device="cuda")
    for i, index in enumerate(order):
        item = corpus.example(tasks[index], "cuda")
        optimizer.zero_grad(set_to_none=True)
        cost = loss(model, item, cfg["loss"], epoch, (i + 1) / len(tasks))
        cost.backward()
        torch.nn.utils.clip_grad_norm_(model.parameters(), cfg["train"]["gradient_clip"],
                                       error_if_nonfinite=True)
        optimizer.step()
        total += cost.detach()
    return float(total / len(tasks))


def train(options):
    cfg = validate(read_json(options.config))
    out, seed = options.out.resolve(), options.seed
    if seed not in cfg["seeds"] or options.init != "random":
        raise ValueError("V4 training requires a registered random seed")
    if out.exists():
        raise FileExistsError(out)
    tr, early = cfg["train"], cfg["early_stopping"]
    set_seed(seed, tr)
    corpus = Corpus(options.manifest, cfg)
    shape = mm.model_config(cfg, len(corpus.ids))
    model = mm.build_model(shape, cfg["architecture"]).to("cuda")
    out.mkdir(parents=True, exist_ok=False)
    card = metadata(out, cfg, seed, corpus, model, shape)
    print("GPU", torch.cuda.get_device_name(0), "config", shape, "coverage", corpus.coverage, flush=True)
    corpus.calibrate(model)
    optimizer = torch.optim.AdamW(model.parameters(), lr=tr["lr"], weight_decay=tr["weight_decay"],
                                  fused=tr["fused"])
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(
        optimizer, T_max=tr["epochs"], eta_min=tr["lr"] * tr["eta_min_ratio"])
    best = -math.inf
    selected = 0
    start = time.perf_counter()
    history = []
    for epoch in range(1, tr["epochs"] + 1):
        cost = train_epoch(model, corpus, optimizer, cfg, epoch)
        summary = replay(model, corpus)["summary"]
        score = summary["delivery"]
        if not (math.isfinite(score) and math.isfinite(cost)):
            raise ValueError("nonfinite development result")
        if score > best:
            best, selected = score, epoch
            payload = mm.folded_payload(model, corpus.ids, shape, epoch, seed, cfg["architecture"])
            payload["feature_source"] = corpus.source
            card.update(selected_epoch=epoch, weights_sha256=save_pt(out / "best.pt", payload),
                        dev_delivery_before_fold=score)
            base.write_json_replace(out / "best.json", card)
            del payload
        row = dict(epoch=epoch, cost=cost, dev=summary, best=best, selected=selected,
                   elapsed=time.perf_counter() - start, lr=scheduler.get_last_lr()[0],
                   peak_cuda_bytes=torch.cuda.max_memory_allocated())
        history.append(row)
        with (out / "train.jsonl").open("a", encoding="utf-8") as f:
            f.write(json.dumps(row, allow_nan=False) + "\n")
        print(f"epoch={epoch} dev={score:.5f} first={summary['first_survival']:.4f} "
              f"best={best:.5f}@{selected} loss={cost:.4f} elapsed={row['elapsed']:.1f}s", flush=True)
        scheduler.step()
        stop = epoch >= early["min_epoch"] and epoch - selected >= early["patience"]
        if stop or epoch == tr["epochs"]:
            save_pt(out / "last.pt", dict(format="MCA-V4-LAST-01", seed=seed, epoch=epoch, feature_source=corpus.source,
                    model=base.raw_training_state(model), center=model.center.cpu(), gain=model.gain.cpu(),
                    optimizer=optimizer.state_dict(), scheduler=scheduler.state_dict(),
                    config=cfg, manifest_sha256=corpus.digest, rng=base.capture_rng(True)))
            break
    if hashes() != corpus.doc["code"]:
        raise RuntimeError("source changed during training")
    del optimizer, scheduler, model
    folded, state, ids = mm.load_best(out / "best.pt")
    if state["feature_source"] != corpus.source or state["epoch"] != selected or not np.array_equal(ids, corpus.ids):
        raise ValueError("checkpoint selection mismatch")
    report = replay(folded.cuda(), corpus, details=True)
    after = report["summary"]["delivery"]
    if abs(after - best) > 0.01:
        raise RuntimeError("large delivery change after folding")
    card.update(dev_delivery=after, dev_summary=report["summary"])
    base.write_json_replace(out / "best.json", card)
    base.write_json_new(out / "dev.json", report)
    files = {p.name: base.sha(p) for p in sorted(out.iterdir()) if p.is_file()}
    base.write_json_new(out / "training.json", dict(format="MCA-V4-COMPLETE-01",
            utc=base.utcnow(), seed=seed, recipe=cfg, manifest_sha256=corpus.digest,
            selected_epoch=selected, dev_delivery=after, epochs=len(history), artifacts=files))
    print("completed", out, "folded delivery", after, "sha256", card["weights_sha256"], flush=True)


def select(options):
    dest = options.out.resolve()
    if dest.exists():
        raise FileExistsError(dest)
    candidates, datasets = [], set()
    for source in options.runs:
        proof = read_json(source / "training.json")
        if proof["format"] != "MCA-V4-COMPLETE-01":
            raise ValueError("not a complete V4 seed")
        for name, expected in proof["artifacts"].items():
            if Path(name).name != name or base.sha(source / name) != expected:
                raise ValueError(f"training artifact drift: {name}")
        card = read_json(source / "best.json")
        cfg = validate(proof["recipe"])
        if (cfg != read_json(source / "recipe.json") or card.get("lexical") or
                card["feature_source"] != cfg["features"].get("source", "stream_mean") or
                card["parent_checkpoint"] is not None or card["competitor_weights_used"] is not False or
                card["competitor_trajectories_used"] is not False or card["blind_used"] is not False):
            raise ValueError("only independent checkpoints with matching feature provenance can be retained")
        if (card["weights_sha256"] != proof["artifacts"]["best.pt"]
                or card["dev_delivery"] != proof["dev_delivery"]
                or card["data_manifest_sha256"] != proof["manifest_sha256"]):
            raise ValueError("inconsistent seed provenance")
        datasets.add(proof["manifest_sha256"])
        candidates.append(dict(path=str(source.resolve()), delivery=proof["dev_delivery"],
                               seed=proof["seed"], epoch=proof["selected_epoch"],
                               weights_sha256=card["weights_sha256"]))
    if len(datasets) != 1:
        raise ValueError("use the same data across runs")
    candidates.sort(key=lambda x: (-x["delivery"], x["seed"], x["path"]))
    winner = Path(candidates[0]["path"])
    dest.mkdir(parents=True, exist_ok=False)
    for name in ("best.pt", "best.json", "last.pt", "config.json", "recipe.json", "init.json",
                 "data-manifest.json", "training.json", "vocab.json", "dev.json", "train.jsonl"):
        path = dest / name.replace("best.", "candidate.")
        shutil.copyfile(winner / name, path)
        if base.sha(path) != base.sha(winner / name):
            raise RuntimeError("retention failed")
    base.write_json_new(dest / "selection.json", dict(metric="folded mean task delivery", runs=candidates))
    print("retained", dest, candidates[0])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="cmd", required=True)
    manifest = sub.add_parser("manifest")
    manifest.add_argument("--completed", type=int, default=4)
    manifest.add_argument("--fresh-only", action="store_true")
    training = sub.add_parser("train")
    training.add_argument("--init", choices=["random"], required=True)
    training.add_argument("--manifest", type=Path, required=True)
    training.add_argument("--config", type=Path, required=True)
    training.add_argument("--seed", type=int, required=True)
    training.add_argument("--device", choices=["cuda"], default="cuda")
    selection = sub.add_parser("select")
    selection.add_argument("--runs", nargs="+", type=Path, required=True)
    for command in (manifest, training, selection):
        command.add_argument("--out", type=Path, required=True)
    options = parser.parse_args()
    if options.cmd == "manifest":
        build_manifest(options.out, options.completed, options.fresh_only)
    elif options.cmd == "train":
        train(options)
    else:
        select(options)


if __name__ == "__main__":
    main()
