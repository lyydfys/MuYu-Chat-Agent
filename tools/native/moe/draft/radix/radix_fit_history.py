"""Train the MCA R02 residual on full-vocabulary RadixArk Q8_0 predictions."""
import argparse
import math
from pathlib import Path
import struct

import numpy as np
import torch
from torch import nn

from radix_model import RUNS, TEMP, HERE, digest, save_json, read_json, require_hash
from radix_history_data import check_build, native, cached_history
from fit_backbone import paired_result
from build_cache import report, summarize
from reranker import encode, decode, predict
from draft_renewal import evaluate as renew


def sample_weights(d):
    offered = (d["candidates"] == d["observed"].unsqueeze(-1)) * d["base_q"]
    a = ((offered.sum(-1) / d["truth"]).clamp_max(1.) * d["valid"]).double().numpy()
    rc = renew(a)
    # Magnitude of the expected step count derivative. Conditional resampling on
    # the current label would bias the loss, so use the visit and reach factors.
    visits = torch.from_numpy(rc.visits).float()
    reached = torch.ones_like(d["truth"])
    reached[:, 1:] = torch.from_numpy(a[:, :-1].cumprod(1)).float()
    scale = .25 + .75 * visits[:, None] * len(a) / rc.cost
    return scale * (.25 + .75 * reached) * d["valid"]


def training_set(folders, sha, svg_boost):
    samples, names = [], []
    for folder in folders:
        for row, d in cached_history(folder, "train", sha):
            weight = sample_weights(d)
            if row["family"] in ("train_svg", "svg"):
                weight *= svg_boost
            records = {k: d[k] for k in ("x", "mass", "logits", "base_q")}
            records["weight"] = weight
            samples.append(records)
            names.append(row["name"])
    if len(names) != len(set(names)) or not names:
        raise ValueError("empty or duplicate task membership")
    return {k: torch.cat([r[k] for r in samples]).cuda() for k in samples[0]}, names


def corrected(model, data):
    change = 1.5 * torch.tanh(model(data["x"]).squeeze(-1) / 1.5)
    return data["logits"] + change, change


def loss_fn(model, d, args):
    logits, delta = corrected(model, d)
    logq = (logits / TEMP).log_softmax(-1)
    q, p, base = logq.exp(), d["mass"], d["base_q"]
    err = .5 * torch.sqrt((q - p).square() + 1.e-6).sum(-1)
    ce = -(p * logq).sum(-1)
    kl = (base * (base.clamp_min(1.e-20).log() - logq)).sum(-1)
    penalty = .002 * delta.square().mean(-1)
    weights = d["weight"]
    return ((err + args.ce * ce + args.anchor * kl + penalty) * weights).sum() / weights.sum().clamp_min(1.)


def encoded_weights(model):
    weights = np.concatenate([w.detach().cpu().numpy().ravel() for w in model.parameters()])
    return encode(weights, version="R02")


def parity(dev, encoded):
    """Compare score and normalized proposal against the actual native apply() path."""
    cases, expected, lengths = [], [], []
    weights = decode(encoded, version="R02")
    for row, d in dev:
        n = len(d["x"])
        for i in (0, n//3, n-6):
            if i < 0 or i+5 > n:
                continue
            for step in range(5):
                end = int(d["end"][i, step])
                ids = d["candidates"][i, step].numpy().astype("<f4")
                values = d["logits"][i, step].numpy().astype("<f4")
                payload = struct.pack("<ii", end, step) + d["history"][:end].numpy().astype("<i4").tobytes()
                cases.append(payload + ids.tobytes() + values.tobytes())
                expected.append(predict(d["x"][i, step].numpy(), values, weights))
                lengths.append(end)
    if not 100 <= len(cases) <= 1024:
        raise ValueError("insufficient parity cases")
    raw = encoded.encode() + struct.pack("<i", len(cases)) + b"".join(cases)
    tool = check_build()["binary"]["Path"]
    actual = np.frombuffer(native(tool, "parity", raw), dtype="<f4").reshape(len(cases), 16)
    expected = np.asarray(expected)
    error = float(np.max(np.abs(expected - actual)))
    prob_error = float((torch.tensor(actual / TEMP).softmax(-1) - torch.tensor(expected / TEMP).softmax(-1)).abs().max())
    if not np.isfinite([error, prob_error]).all() or max(error, prob_error) > 1.e-5:
        raise ValueError("native history mismatch")
    return dict(rows=len(cases), max_prefix=max(lengths), max_score_error=error, max_prob_error=prob_error)


@torch.no_grad()
def assess(dev, encoded=None):
    weights = decode(encoded, version="R02") if encoded else None
    rows = []
    for row, d in dev:
        if weights is None:
            q = d["base_q"]
        else:
            x = d["x"].numpy()
            logits = predict(x, d["logits"].numpy(), weights)
            q = (torch.from_numpy(logits) / TEMP).softmax(-1)
        rows.append(dict(name=row["name"], family=row["family"], **report(d, q)))
    return dict(rows=rows, **summarize(rows))


def compare(result, baseline):
    result.update(paired_result(result, baseline))
    families = sorted(set(r["family"] for r in baseline["rows"]))
    result["groups"] = {}
    for group in families:
        select = lambda doc: [r for r in doc["rows"] if r["family"] == group]
        a, b = select(result), select(baseline)
        result["groups"][group] = dict(n=len(a), delivery=summarize(a)["delivery"],
                                        delta=summarize(a)["delivery"] - summarize(b)["delivery"])
    return result


def run(args):
    torch.set_num_threads(2)
    torch.manual_seed(args.seed)
    sha = read_json(args.model / "model.json")["sha256"]
    require_hash(args.model / read_json(args.model / "model.json")["output"], sha)
    dev = list(cached_history(args.data[0], "dev", sha))
    train, names = training_set(args.data, sha, args.svg)
    if set(names) & {r["name"] for r, d in dev} or not dev:
        raise ValueError("mixed splits")
    baseline = assess(dev)
    args.out.mkdir(exist_ok=False, parents=True)
    save_json(args.out / "baseline.json", baseline)
    save_json(args.out / "config.json", dict(base=sha, code=digest(Path(__file__)), seed=args.seed,
                                            epochs=args.epochs, lr=args.lr, batch=args.batch, ce=args.ce,
                                            anchor=args.anchor, svg=args.svg, rows=len(train["x"]),
                                            gpu=torch.cuda.get_device_name(), torch=str(torch.__version__),
                                            data=[digest(p / "manifest.json") for p in args.data], tasks=names))
    model = nn.Sequential(nn.Linear(16, 16), nn.Tanh(), nn.Linear(16, 1, bias=False)).cuda()
    nn.init.zeros_(model[-1].weight)
    opt = torch.optim.AdamW(model.parameters(), lr=args.lr, weight_decay=.01, fused=True)
    steps = args.epochs * math.ceil(len(train["x"]) / args.batch)
    scheduler = torch.optim.lr_scheduler.CosineAnnealingLR(opt, steps, eta_min=args.lr * .12)
    best = None
    for epoch in range(1, args.epochs+1):
        losses = []
        for idx in torch.randperm(len(train["x"]), device="cuda").split(args.batch):
            batch = {k: v.index_select(0, idx) for k, v in train.items()}
            opt.zero_grad(set_to_none=True)
            loss = loss_fn(model, batch, args)
            loss.backward()
            nn.utils.clip_grad_norm_(model.parameters(), 1., error_if_nonfinite=True)
            opt.step()
            scheduler.step()
            losses.append(loss.detach())
        if epoch % 3 and epoch != args.epochs and epoch != 1:
            continue
        encoded = encoded_weights(model)
        result = compare(assess(dev, encoded), baseline)
        loss = float(torch.stack(losses).mean())
        result.update(epoch=epoch, loss=loss, encoded=encoded)
        save_json(args.out / f"epoch-{epoch:02d}.json", result)
        print(epoch, round(loss, 5), round(result["delivery"], 6), round(result["delta"], 6),
              {g: round(v["delta"], 5) for g, v in result["groups"].items()}, flush=True)
        if best is None or best["delivery"] < result["delivery"]:
            best = result
    best["native"] = parity(dev, best["encoded"])
    save_json(args.out / "best.json", best)
    print("best", best["epoch"], best["delivery"], best["ci"]["ci95"], best["native"], flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--model", type=Path, required=True)
    p.add_argument("--data", type=Path, nargs="+", required=True)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--seed", type=int, default=5203)
    p.add_argument("--epochs", type=int, default=18)
    p.add_argument("--lr", type=float, default=.012)
    p.add_argument("--ce", type=float, default=.12)
    p.add_argument("--anchor", type=float, default=.15)
    p.add_argument("--svg", type=float, default=2.)
    p.add_argument("--batch", type=int, default=512)
    run(p.parse_args())
