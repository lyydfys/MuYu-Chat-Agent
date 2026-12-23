"""Random-init lexical V4 ablation using the pinned V4 corpus and replay."""
from __future__ import annotations

import argparse
import json
import math
import time
from pathlib import Path

import numpy as np
import torch

from dataset import Corpus, HERE, base, read_json
from fit_v4 import metadata, replay, save_pt, set_seed, train_epoch
from lexical import LexicalTransition, independent_payload, load_independent, read_tables
from make_config import recipe


def fit(options):
    cfg = recipe("control")
    cfg["recipe"] = "lexical"
    cfg["lexical"] = dict(method="frozen lexical projection plus trainable residuals",
                           lr_multiplier=0.25, source="target GGUF only", normalized=True)
    cfg["train"]["lr"] = 0.0005
    cfg["train"]["epochs"] = 32
    cfg["train"]["weight_decay"] = 0.035
    cfg["model"]["dropout"] = 0.24
    cfg["lexical"]["sources"] = {p: base.sha(HERE / p) for p in
                                  ("lexical.py", "fit_lexical.py", "target_tables.py")}
    out = options.out.resolve()
    if out.exists():
        raise FileExistsError(out)
    tr, seed = cfg["train"], options.seed
    if seed not in cfg["seeds"]:
        raise ValueError("unknown seed")
    set_seed(seed, tr)
    corpus = Corpus(options.manifest, cfg)
    shape = base.mm.model_config(cfg, len(corpus.ids))
    vocab = read_json(options.vocab)
    if not np.array_equal(corpus.ids, np.asarray(vocab["ids"], dtype=np.int32)):
        raise ValueError("target table selection must equal training vocabulary")
    cfg["lexical"]["tables_sha256"] = base.sha(options.tables / "tables.json")
    tables = read_tables(options.tables, base.sha(options.vocab), len(corpus.ids))
    model = LexicalTransition(shape, tables).cuda()
    out.mkdir(parents=True, exist_ok=False)
    card = metadata(out, cfg, seed, corpus, model, shape)
    card.update(lexical=cfg["lexical"], independent_artifact="independent.pt",
                deployment="Local materialization depends on frozen target rows. Do not redistribute as independent weights.")
    model_info = read_json(out / "init.json")
    print("lexical", shape, "trainable parameters", model_info["initial_parameters"]["parameter_count"],
          "GPU", torch.cuda.get_device_name(0), flush=True)
    corpus.calibrate(model)
    optimizer = torch.optim.AdamW(model.optimizer_groups(tr["lr"]), weight_decay=tr["weight_decay"], fused=True)
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, T_max=tr["epochs"],
                                                         eta_min=tr["lr"] * tr["eta_min_ratio"])
    best, epoch_selected = -math.inf, 0
    start = time.perf_counter()
    early = cfg["early_stopping"]
    for epoch in range(1, tr["epochs"] + 1):
        cost = train_epoch(model, corpus, optimizer, cfg, epoch)
        dev = replay(model, corpus)["summary"]
        score = dev["delivery"]
        if not (math.isfinite(score) and math.isfinite(cost)):
            raise RuntimeError("nonfinite lexical result")
        if score > best:
            best, epoch_selected = score, epoch
            payload = independent_payload(model, cfg, corpus, epoch, seed)
            card.update(selected_epoch=epoch, dev_delivery_before_fold=score,
                        independent_sha256=save_pt(out / "independent.pt", payload))
            del payload
        row = dict(epoch=epoch, cost=cost, dev=dev, best=best, selected=epoch_selected,
                   elapsed=time.perf_counter() - start, lr=scheduler.get_last_lr(),
                   peak_cuda_bytes=torch.cuda.max_memory_allocated())
        with (out / "train.jsonl").open("a", encoding="utf-8") as f:
            f.write(json.dumps(row, allow_nan=False) + "\n")
        print(f"epoch={epoch} dev={score:.5f} first={dev['first_survival']:.4f} "
              f"best={best:.5f}@{epoch_selected} elapsed={row['elapsed']:.1f}s", flush=True)
        scheduler.step()
        if epoch >= early["min_epoch"] and epoch - epoch_selected >= early["patience"]:
            break
    save_pt(out / "last.pt", independent_payload(model, cfg, corpus, epoch, seed))
    del optimizer, model, scheduler
    loaded, state = load_independent(out / "independent.pt", tables)
    if state["epoch"] != epoch_selected or state["manifest"] != corpus.digest:
        raise ValueError("independent checkpoint differs")
    compiled = loaded.cuda().compile_local()
    deploy = base.mm.folded_payload(compiled, corpus.ids, shape, epoch_selected, seed, cfg["architecture"])
    card["weights_sha256"] = save_pt(out / "best.pt", deploy)
    del compiled, loaded, deploy, tables, state
    model = base.mm.load_best(out / "best.pt")[0].cuda()
    report = replay(model, corpus, details=True)
    after = report["summary"]["delivery"]
    if abs(after - best) > 0.01:
        raise RuntimeError("lexical compile drift")
    card.update(dev_delivery=after, dev_summary=report["summary"])
    base.write_json_new(out / "best.json", card)
    base.write_json_new(out / "dev.json", report)
    files = {p.name: base.sha(p) for p in sorted(out.iterdir()) if p.is_file()}
    base.write_json_new(out / "training.json", dict(format="MCA-V4-COMPLETE-01",
            utc=base.utcnow(), seed=seed, recipe=cfg, manifest_sha256=corpus.digest,
            selected_epoch=epoch_selected, dev_delivery=after, epochs=epoch, artifacts=files))
    print("completed", out, "local folded", after, "independent", card["independent_sha256"], flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, required=True)
    parser.add_argument("--tables", type=Path, required=True)
    parser.add_argument("--vocab", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--seed", type=int, default=4101)
    fit(parser.parse_args())
