"""Learn a causal code prior from original fragments before fitting Qwen4 traces."""
from __future__ import annotations

import argparse
from pathlib import Path
import time
import math
import json

import numpy as np
import torch
from torch import nn
from torch.nn import functional as F

from dataset import Corpus, base, hashes, read_json
from fit_v4 import metadata, replay, save_pt, set_seed, train_epoch
from grammar_corpus import verify, streams, digest
from make_config import recipe
from prefix_model import TEMPERATURE

WINDOW = 48
BATCH = 32
LR = 0.0016
STEPS = 5600


def windows(snippets, mapping, vocab):
    """Independent snippets, no new vocabulary rows selected by evaluation data."""
    parts = []
    for row in snippets:
        if len(row) <= WINDOW:
            continue
        local = mapping[row]
        local[local < 0] = vocab
        view = np.lib.stride_tricks.sliding_window_view(local, WINDOW+1)[::WINDOW]
        parts.append(view[(view[:, 1:] != vocab).sum(1) >= WINDOW//2])
    if not parts or not sum(map(len, parts)):
        raise ValueError("no usable windows")
    return np.concatenate(parts)


def share_cell(model):
    rnn = nn.GRU(model.embed.embedding_dim, model.cell.hidden_size, batch_first=True).to(model.embed.weight.device)
    for name, p in model.cell.named_parameters():
        setattr(rnn, f"{name}_l0", p)
    rnn.flatten_parameters()
    return rnn


def prior_loss(model, rnn, batch):
    seq, _ = rnn(model.embed(batch[:, :-1]))
    decoded = model.post(seq)
    with torch.autocast("cuda", dtype=torch.bfloat16, enabled=decoded.is_cuda):
        logits = model.output(decoded)
    return F.cross_entropy(logits.float().flatten(0, 1) / TEMPERATURE, batch[:, 1:].flatten(), ignore_index=model.vocab)


def warmup(model, corpus, directory, out):
    raw = windows(streams(directory / "syntax.ids"), corpus.mapping, len(corpus.ids))
    data = torch.as_tensor(raw, device="cuda", dtype=torch.long)
    summary = dict(examples=len(data), covered_fraction=float(np.mean(raw[:, 1:] < len(corpus.ids))),
                   visible_positions=STEPS * BATCH * WINDOW, window=WINDOW, batch=BATCH, steps=STEPS,
                   precision="FP32 GRU and loss with BF16 output projection", lr=LR)
    print("grammar", summary, flush=True)
    model.train()
    rnn = share_cell(model)
    opt = torch.optim.AdamW(model.parameters(), lr=LR, weight_decay=0.02, fused=True)
    start = time.perf_counter()
    loss_sum = torch.zeros((), device="cuda")
    for step in range(1, STEPS+1):
        opt.param_groups[0]["lr"] = LR * min(step/160, 1) * (0.15 + 0.85 * (1+math.cos(step*math.pi/STEPS))/2)
        index = torch.randint(len(data), (BATCH,), device="cuda")
        opt.zero_grad(set_to_none=True)
        cost = prior_loss(model, rnn, data[index])
        cost.backward()
        nn.utils.clip_grad_norm_(model.parameters(), 1, error_if_nonfinite=True)
        opt.step()
        loss_sum += cost.detach()
        if step % 200 == 0:
            avg = float(loss_sum / 200)
            print(f"syntax {step} loss={avg:.5f} elapsed={time.perf_counter()-start:.1f}s", flush=True)
            loss_sum.zero_()
            with (out / "prior.jsonl").open("a", encoding="utf8") as f:
                f.write(json.dumps(dict(step=step, ce=avg, elapsed=time.perf_counter()-start))+"\n")
    summary["seconds"] = time.perf_counter()-start
    summary["prior_digest"] = base.mm.initial_state_summary(model)["digest_sha256"]
    summary["prior_checkpoint"] = save_pt(out / "prior.pt", dict(format="MCA-V4-PRIOR-01",
            parameters=base.raw_training_state(model), seed=corpus.cfg["prior"]["seed"], data=corpus.cfg["prior"],
            vocab=torch.from_numpy(corpus.ids.copy())))
    return summary


def settings(source, data, seed):
    cfg = recipe("rank", source)
    cfg["prior"] = dict(format="MCA-V4-SYNTAX-01", seed=seed, corpus=digest(data / "corpus.json"),
                        code=digest(Path(__file__)), window=WINDOW, batch=BATCH, steps=STEPS)
    cfg["recipe"] = "syntax-rank"
    cfg["train"]["epochs"] = 32
    cfg["train"]["lr"] = .00058
    cfg["train"]["prior_scale"] = 0.36
    cfg["loss"]["anchor_weight"] = .18
    cfg["model"]["dropout"] = .12
    return cfg


def tune(model, corpus, cfg, out, shape, seed, card):
    # Protect the token prior while learning the map from initially unrelated HC inputs.
    groups = {"prior": [], "other": []}
    for name, param in model.named_parameters():
        group = "prior" if name.startswith(("cell.", "embed.", "post.", "output.")) else "other"
        groups[group].append(param)
    tr = cfg["train"]
    opt = torch.optim.AdamW([dict(params=groups["prior"], lr=tr["lr"]*tr["prior_scale"]),
                             dict(params=groups["other"], lr=tr["lr"])], weight_decay=.02, fused=True)
    schedule = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=tr["epochs"], eta_min=.000022)
    early = cfg["early_stopping"]
    best, selected = -math.inf, 0
    start = time.perf_counter()
    for epoch in range(1, tr["epochs"]+1):
        cost = train_epoch(model, corpus, opt, cfg, epoch)
        dev = replay(model, corpus)["summary"]
        score = dev["delivery"]
        if not (math.isfinite(cost) and math.isfinite(score)):
            raise ValueError("nonfinite training")
        if score > best:
            selected, best = epoch, score
            payload = base.mm.folded_payload(model, corpus.ids, shape, epoch, seed, cfg["architecture"])
            payload["feature_source"] = corpus.source
            card.update(selected_epoch=epoch, weights_sha256=save_pt(out / "best.pt", payload),
                        dev_delivery_before_fold=score)
            del payload
        info = dict(epoch=epoch, cost=cost, dev=dev, best=best, selected=selected, lr=schedule.get_last_lr(),
                    seconds=time.perf_counter()-start, peak_cuda_bytes=torch.cuda.max_memory_allocated())
        with (out / "train.jsonl").open("a", encoding="utf8") as f:
            f.write(json.dumps(info, allow_nan=False)+"\n")
        print(f"epoch={epoch} dev={score:.5f} first={dev['first_survival']:.5f} "
              f"best={best:.5f}@{selected} elapsed={info['seconds']:.1f}s", flush=True)
        schedule.step()
        if epoch >= early["min_epoch"] and epoch-selected >= early["patience"]:
            break
    save_pt(out / "last.pt", dict(format="MCA-V4-GRAMMAR-LAST-01", model=base.raw_training_state(model),
            center=model.center.cpu(), gain=model.gain.cpu(), optimizer=opt.state_dict(), scheduler=schedule.state_dict(),
            epoch=epoch, config=cfg, manifest_sha256=corpus.digest, rng=base.capture_rng(True)))
    return epoch


def fit(args):
    out = args.out.resolve()
    if out.exists():
        raise FileExistsError(out)
    proof = verify(args.data, args.build)
    cfg = settings(args.source, args.data, args.seed)
    set_seed(args.seed, cfg["train"])
    corpus = Corpus(args.manifest, cfg)
    if not (corpus.doc.get("fresh_only") or "pair" in corpus.doc) or corpus.doc["completed"] != 4:
        raise ValueError("only the full audited fresh cohort")
    shape = base.mm.model_config(cfg, len(corpus.ids))
    model = base.mm.build_model(shape).cuda()
    out.mkdir(exist_ok=False, parents=True)
    card = metadata(out, cfg, args.seed, corpus, model, shape)
    print("GPU", torch.cuda.get_device_name(0), shape, flush=True)
    card["syntax"] = warmup(model, corpus, args.data, out)
    corpus.calibrate(model)
    epochs = tune(model, corpus, cfg, out, shape, args.seed, card)
    del model
    if (hashes() != corpus.doc["code"] or verify(args.data, args.build) != proof
            or settings(args.source, args.data, args.seed) != cfg or digest(args.manifest) != corpus.digest):
        raise ValueError("input drift")
    model, state, ids = base.mm.load_best(out / "best.pt")
    if (state["feature_source"] != corpus.source or state["epoch"] != card["selected_epoch"]
            or not np.array_equal(corpus.ids, ids)):
        raise ValueError("folded selection")
    report = replay(model.cuda(), corpus, details=True)
    score = report["summary"]["delivery"]
    if abs(score-card["dev_delivery_before_fold"]) > .01:
        raise ValueError("fold drift")
    card.update(dev_delivery=score, dev_summary=report["summary"])
    base.write_json_new(out / "best.json", card)
    base.write_json_new(out / "dev.json", report)
    files = {p.name: digest(p) for p in sorted(out.iterdir()) if p.is_file()}
    base.write_json_new(out / "training.json", dict(format="MCA-V4-GRAMMAR-COMPLETE-01", recipe=cfg,
        manifest_sha256=corpus.digest, seed=args.seed, epochs=epochs, selected_epoch=card["selected_epoch"],
        dev_delivery=score, artifacts=files, utc=base.utcnow()))
    print("completed", out, "folded delivery", score, "sha256", card["weights_sha256"], flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    for field in ("out", "manifest", "data", "build"):
        p.add_argument("--"+field, type=Path, required=True)
    p.add_argument("--source", choices=["attn_mix", "stream_mean"], required=True)
    p.add_argument("--seed", type=int, choices=[4101, 4102, 4103], default=4101)
    fit(p.parse_args())
