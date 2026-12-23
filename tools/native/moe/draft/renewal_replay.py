"""Rebuild the Code v2 proposal at each possible origin of a short output."""
import argparse
import json
from pathlib import Path

import numpy as np
from scipy.special import softmax

from calibrate import TEMP, digest, require
from draft_renewal import evaluate, conditional, oracle_steps
from distill_renewal import Sequence
from renewal_trace import sequences
from reranker import decode


def projection(model_path):
    """The original Code v2 drafter uses the target token embedding."""
    import gguf
    reader = gguf.GGUFReader(model_path)
    table, = [t for t in reader.tensors if t.name == "token_embd.weight"]
    require(reader.get_field("general.architecture").contents() == "qwen4exp" and
            table.tensor_type.name == "IQ4_NL" and table.data.shape == (248320, 1152),
            "expected the first Qwen4 HEXQ2K shard with IQ4_NL input embeddings")
    return lambda ids: gguf.dequantize(table.data[ids], table.tensor_type)


def rebuild(item, embed, model, heads, k=16):
    """Generate distributions before accessing labels, one task at a time."""
    import torch
    from torch.nn import functional as F
    t, tokens = item.task, item.tokens
    n = len(tokens)-1
    device = heads.head.device
    require(1 <= n and len(t.context)+6 <= 2048 and k in (16, 64, 256),
            "expected short nonterminal task with supported shortlist")
    origin = t.starts-t.starts[0]
    noise = np.broadcast_to(t.noise[:1], (n, 6, 2048)).copy()
    noise[:, 0] = embed(tokens[:-1])
    require(np.array_equal(noise[origin], t.noise), "misaligned target embedding")
    context = torch.tensor(t.context, device=device)
    starts = torch.arange(n, device=device) + int(t.starts[0])
    x = torch.tensor(noise, device=device)
    pos = np.minimum(np.arange(n)[:, None] + np.arange(5), n-1)
    prev = heads.weights.tensor("selector_predecessor.weight", tokens[pos].reshape(-1)).view(n, 5, -1)
    ids, scores, cos = [], [], []
    for i in range(0, n, 12):
        sl = slice(i, i+12)
        # Attention masks exclude target states at and beyond the origin.
        h = model(x[sl], context, starts[sl])[:, 1:]
        keep = (origin >= i) & (origin < i+len(h))
        if keep.any():
            ref = torch.tensor(t.outputs[keep, 1:], device=device)
            cos.append(F.cosine_similarity(h[origin[keep]-i], ref, dim=-1).cpu().numpy())
        unary, local = F.linear(h, heads.head).topk(k, dim=-1)
        pair = torch.einsum("nwr,nwkr->nwk", prev[sl] * F.linear(h, heads.gate), heads.succ[local])
        scores.append((unary+pair).cpu().numpy())
        ids.append(heads.mapping[local].cpu().numpy())
    cosine = float(np.concatenate(cos).mean())
    require(cosine > .97, "wrong Code v2 forward reconstruction")
    return np.concatenate(ids), np.concatenate(scores), cosine


def describe(item, candidates, scores):
    n = len(item.tokens)-1
    positions = np.arange(n)[:, None] + np.arange(5)
    live = positions < n
    col = np.minimum(positions, n-1)
    ids = item.tokens[1:]
    observed = (candidates == ids[col, None]) & live[..., None]
    p = (item.probs * (item.ids == ids[:, None])).sum(1)
    q = softmax(scores.astype("f8") / TEMP, axis=-1)
    result = evaluate(conditional((q * observed).sum(-1), p[col]))
    return dict(steps=result.cost, delivery=n/result.cost,
                hindsight_steps=oracle_steps(observed.any(-1)))


def examples(trace, target, draft, device="cpu", wide=False):
    """Yield training inputs and metrics. The application never opens a trace."""
    import torch
    from backbone_eval import Heads
    from backbone_weights import CodeWeights
    weights = CodeWeights(draft, device)
    model, heads = weights.backbone(), Heads(weights)
    embed = projection(target)
    for item in sequences(trace):
        with torch.no_grad():
            ids, scores, cosine = rebuild(item, embed, model, heads, 256 if wide else 16)
        seq = Sequence(item.task.rows[0]["prefix"], item.tokens, item.ids, item.probs,
                       ids[..., :16], scores[..., :16])
        metrics = {str(k): describe(item, ids[..., :k], scores[..., :k])
                   for k in ((16, 64, 256) if wide else (16,))}
        require(abs(seq.ref-metrics["16"]["steps"]) < 1.e-6, "inconsistent expected steps")
        yield seq, dict(task=item.task.id, origins=len(item.tokens)-1, cosine=cosine, sizes=metrics)


def main():
    import torch
    import reranker
    parser = argparse.ArgumentParser(description=__doc__)
    for path in ("trace", "target", "draft", "output"):
        parser.add_argument(path, type=Path)
    parser.add_argument("--device", choices=("cpu", "cuda"), default="cpu")
    parser.add_argument("--wide", action="store_true")
    parser.add_argument("--weights", type=Path, help="plain R02 Q12 text, optional")
    options = parser.parse_args()
    require(not options.output.exists(), "output exists")
    torch.set_num_threads(2)
    torch.backends.cuda.matmul.allow_tf32 = False
    params = decode(options.weights.read_text(encoding="ascii").strip(), version="R02") if options.weights else None
    tasks = []
    for seq, record in examples(options.trace, options.target, options.draft, options.device, options.wide):
        if params is not None:
            score = reranker.predict(seq.x.astype("f8"), seq.start, params)
            record["candidate"] = seq.measure(softmax(score/TEMP, axis=-1))
        tasks.append(record)
    require(tasks, "no tasks")
    card = dict(scope="conditional on fixed target outputs, no wall-clock measurement", tasks=tasks,
                trace=digest(options.trace), features=digest(Path(str(options.trace)+".features")),
                draft=digest(options.draft), target_shard=digest(options.target),
                weights=digest(options.weights) if options.weights else None, device=options.device)
    with options.output.open("x", encoding="utf8") as stream:
        json.dump(card, stream, indent=2, allow_nan=False)


if __name__ == "__main__":
    main()
