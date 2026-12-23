"""Replay the lab selector and diagnose history copies on existing synthetic CPU traces.

No model writes or device calls. A reached teacher position is not
an on-policy mobile observation. History matches exclude the prompt and use
only the known past. Miss cooldown is omitted to expose all eligible blocks.
"""
import argparse
import hashlib
import json
from pathlib import Path

import numpy as np
from scipy.special import softmax

from calibrate import K, RANK, TEMP, digest, require
from reranker import BASE, SPLITS, read
from selector import BLOCKS, decode, layout, table
from shortlist import VOCAB


def horizon_table(p, q):
    """Estimate P(accept | sampled q-bin) by integrating over each possible draw."""
    require(p.shape == q.shape and p.ndim == 2 and len(p), "incomplete calibration")
    require(np.isfinite(p).all() and np.isfinite(q).all() and
            (p >= 0).all() and (q >= 0).all() and
            np.allclose(q.sum(axis=1), 1, atol=1.e-6) and
            (p.sum(axis=1) <= 1.00001).all(), "invalid probabilities")
    edges = [.01, .035, .09, .16, .26, .4, .56, .72, .85, .93, .98, .995, .9999]
    bins = np.searchsorted(edges, q.ravel(), side="right")
    mass = np.bincount(bins, weights=q.ravel(), minlength=len(edges) + 1)
    keep = np.bincount(bins, weights=np.minimum(p, q).ravel(), minlength=len(edges) + 1)
    return dict(rows=len(q), edges=edges, mean=float(keep.sum() / len(q)),
                rates=[float(a / b) if b else None for a, b in zip(keep, mass)],
                mass=mass.tolist())


def horizon_splits(data):
    # Only the first 16 tasks define the table. The other two splits report
    # calibration error on unseen prompts without changing the estimates.
    q = softmax(data["score"].astype(np.float64) / TEMP, axis=1)
    out = {}
    for name, low, high in SPLITS:
        selected = (data["task"] >= low) & (data["task"] < high)
        row = horizon_table(data["p"][selected], q[selected])
        if out:
            prior = out["train"]["rates"]
            row["weighted_bin_error"] = sum(
                w * abs(p - v) for p, v, w in zip(prior, row["rates"], row["mass"])
                if p is not None and v is not None
            ) / row["rows"]
        out[name] = row
    return out


def inverse(mapping, vocab):
    require(mapping.ndim == 1 and mapping.dtype == np.dtype("<i8"), "expected I64 d2t")
    require(0 < len(mapping) <= vocab <= 2**24, "invalid vocabulary shape")
    require(np.all((mapping >= 0) & (mapping < vocab)), "invalid d2t ID")
    lookup = np.full(vocab, -1, dtype=np.int32)
    lookup[mapping] = np.arange(len(mapping))
    require(np.array_equal(lookup[mapping], np.arange(len(mapping))), "duplicate d2t ID")
    return lookup


def conditional(rows, pred, short_next, lookup):
    """Model the eight independent FP32 partial sums in DraftSelector::score."""
    require(np.all((rows["pred"] >= 0) & (rows["pred"] < len(pred))), "invalid anchor")
    require(np.all((rows["tokens"] >= 0) & (rows["tokens"] < len(lookup))), "invalid successor")
    local = lookup[rows["tokens"]]
    require((local >= 0).all(), "candidate outside d2t")
    condition = decode(pred[rows["pred"]]) * rows["gate"]
    product = decode(short_next[local]) * condition[:, None, :]
    partial = np.cumsum(product.reshape(len(rows), K, RANK // 8, 8), axis=2)[:, :, -1, :]
    scores = rows["unary"] + np.cumsum(partial, axis=2)[:, :, -1]
    require(np.isfinite(scores).all(), "nonfinite conditional scores")
    return scores


def proposal(committed, pending, width):
    """Independent definition of a conflict-free prior continuation."""
    require(1 <= width <= 7, "unsupported proposal width")
    history = committed[-4096:]
    prefix = history + [pending]
    minimum = 4 + width
    matches = {}
    for end in range(minimum, len(history) - width + 1):
        if history[end - 1] != pending:
            continue
        length = 1
        while length < min(end, 48) and history[end - 1 - length] == prefix[-1 - length]:
            length += 1
        if length >= minimum:
            key = tuple(history[end:end + width])
            matches.setdefault(key, []).append(length)
    if not matches:
        return None
    best = max(matches, key=lambda key: max(matches[key]))
    strength = max(matches[best])
    if strength < minimum + 4 and len(matches[best]) < 2:
        return None
    if any(key != best and max(values) + 2 >= strength for key, values in matches.items()):
        return None
    return best


def generated(rows):
    """Restore generated tokens, including unlabelled bonuses, from adjacent prefixes."""
    require(len(rows) > 0 and rows[0]["step"] == 0, "missing start of task")
    tokens = [int(rows[0]["pred"])]
    offsets = [0]
    for prev, cur in zip(rows, rows[1:]):
        require(cur["task"] == prev["task"], "mixed task prefixes")
        require(cur["step"] == 0 or cur["step"] == prev["step"] + 1, "orphaned step")
        a, b = prev["prefix"], cur["prefix"]
        shifts = (1, 2) if prev["step"] == 2 else (1,)
        eligible = [s for s in shifts if np.array_equal(a[s:], b[:-s])]
        require(len(eligible) == 1, "ambiguous or disconnected prefix")
        tokens.extend(map(int, b[-eligible[0]:]))
        offsets.append(len(tokens) - 1)
    return tokens, offsets


def diagnose_history(data, width=3):
    eligible = reached = known = matches = full = in_support = 0
    base = copy_mass = unknown_mass = 0.
    for task in np.unique(data["task"]):
        rows = data[data["task"] == task]
        tokens, offsets = generated(rows)
        for row, pos in zip(rows, offsets):
            if row["step"] != 0:
                continue
            reached += 1
            copied = proposal(tokens[:pos], tokens[pos], width)
            if copied is None:
                continue
            eligible += 1
            base += float(np.minimum(row["p"], softmax(row["score"] / TEMP)).sum())
            in_row = row["tokens"] == copied[0]
            if np.any(in_row):
                in_support += 1
                copy_mass += float(row["p"][in_row][0])
            else:
                unknown_mass += max(0., 1. - float(row["p"].sum()))
            future = tokens[pos + 1:pos + 1 + width]
            if len(future) != width:
                continue
            known += 1
            for i, (x, y) in enumerate(zip(copied, future)):
                if x != y:
                    break
                matches += 1
                full += int(i + 1 == width)
    return dict(teacher_first_rows=reached, eligible_without_cooldown=eligible,
                candidate_in_teacher_support=in_support,
                base_first_overlap=base / eligible if eligible else None,
                copy_first_overlap_bounds=[copy_mass / eligible, (copy_mass + unknown_mass) / eligible]
                if eligible else None,
                known_continuations=known, full_copies=full, matched_tokens=matches,
                mean_matched_prefix=matches / known if known else None)


def audit(model, trace):
    import gguf
    offsets = layout(model)
    reader = gguf.GGUFReader(model)
    field = reader.get_field
    require(field("dflash.selector_top_k").contents() == K and
            field("dflash.selector_rank").contents() == RANK and
            field("dflash.block_size").contents() == 8, "unexpected selector shape")
    require(not field("dflash.selector_softcap_after_correction"), "post-softcap fixture unsupported")
    d2t = next(t for t in reader.tensors if t.name == "d2t")
    require(d2t.tensor_type.name == "I64" and d2t.shape.tolist() == [32768], "unexpected mapping shape")
    mapping = d2t.data
    lookup = inverse(mapping, VOCAB)
    prev, nxt = (table(model, offset) for offset in offsets)
    short = np.ascontiguousarray(nxt[mapping])
    require(short.shape == (len(mapping), BLOCKS, 34), "unexpected successor row layout")
    for i, target in enumerate(mapping):
        require(short[i].tobytes() == nxt[target].tobytes(), "changed quantized row")
    data = read(trace)
    require(np.array_equal(np.unique(data["task"]), np.arange(24)), "expected historical synthetic trace")
    scores = np.concatenate([conditional(data[i:i+256], prev, short, lookup)
                             for i in range(0, len(data), 256)])
    baseline = softmax(data["score"] / TEMP, axis=1)
    proposal_q = softmax(scores / TEMP, axis=1)
    score_error = float(abs(scores - data["score"]).max())
    q_error = float(abs(proposal_q - baseline).max())
    require(score_error < 1.e-4 and q_error < 1.e-4, "unexpected proposal drift")
    return dict(model_sha256=BASE, trace_sha256=digest(trace), rows=len(data),
                d2t_sha256=hashlib.sha256(mapping.tobytes()).hexdigest(),
                successor_rows_checked=len(short), successor_bytes_full=nxt.nbytes,
                successor_bytes_short=short.nbytes, anchor_rows_outside_shortlist=int(
                    np.count_nonzero(lookup[data["pred"]] < 0)),
                max_abs_score_error=score_error, max_abs_q_error=q_error,
                baseline_overlap=float(np.minimum(data["p"], baseline).sum(axis=1).mean()),
                replay_overlap=float(np.minimum(data["p"], proposal_q).sum(axis=1).mean()),
                history_width3=diagnose_history(data), horizon=horizon_splits(data))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path)
    parser.add_argument("trace", type=Path)
    args = parser.parse_args()
    print(json.dumps(audit(args.model, args.trace), indent=2, allow_nan=False))
