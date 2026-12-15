#!/usr/bin/env python3
"""S1 冒烟：用教师真实 ffn_in / ffn_out 逐层回归训练 dense FFN。

这不是 200M token 的完整 S1，而是“冻结主干、只训 FFN”的最小可执行版本：
输入是 llama-eval-callback 捕获的每层 FFN 输入与输出，模型是 2048→4096→2048 的
SwiGLU MLP，初始权重来自 merge_experts.py 的 npz。每层独立训练，产出同格式 npz，
可直接被后续导出流程使用。

用法：
  python s1_layerwise.py --capture <dir> [<dir> ...] \
      --merged-dir <merge 输出> --out-dir <训练输出> --layers 0 --steps 60
"""

from __future__ import annotations

import argparse
import json
import re
from pathlib import Path

import numpy as np


def _load_pair(capture: Path, layer: int, seq: str) -> tuple[np.ndarray, np.ndarray] | None:
    in_meta = capture / f"ffn_in-{layer}_{seq}.json"
    out_meta = capture / f"ffn_out-{layer}_{seq}.json"
    if not in_meta.is_file() or not out_meta.is_file():
        return None
    in_meta_data = json.loads(in_meta.read_text(encoding="utf-8"))
    out_meta_data = json.loads(out_meta.read_text(encoding="utf-8"))
    ne_in = [int(v) for v in in_meta_data["ne"]]
    ne_out = [int(v) for v in out_meta_data["ne"]]
    if ne_in[1] != ne_out[1]:
        raise ValueError(f"{capture} 第 {layer} 层 token 数不一致：{ne_in} vs {ne_out}")
    x = _read_tensor(in_meta, ne_in[1], ne_in[0])
    y = _read_tensor(out_meta, ne_out[1], ne_out[0])
    return x, y


def _read_tensor(meta_path: Path, tokens: int, width: int) -> np.ndarray:
    f16_path = meta_path.with_suffix(".f16.bin")
    if f16_path.is_file():
        return np.fromfile(f16_path, dtype=np.float16).astype(np.float32).reshape(tokens, width)
    return np.fromfile(meta_path.with_suffix(".bin"), dtype=np.float32).reshape(tokens, width)


def _load_layer(captures: list[Path], layer: int) -> tuple[np.ndarray, np.ndarray]:
    xs, ys = [], []
    for capture in captures:
        for in_meta in sorted(capture.glob(f"ffn_in-{layer}_*.json")):
            match = re.search(r"_(\d{3})\.json$", in_meta.name)
            if match is None:
                continue
            pair = _load_pair(capture, layer, match.group(1))
            if pair is not None:
                xs.append(pair[0])
                ys.append(pair[1])
    if not xs:
        raise SystemExit(f"第 {layer} 层没有成对的 ffn_in/ffn_out 捕获")
    return np.concatenate(xs).astype(np.float32), np.concatenate(ys).astype(np.float32)


def _cosine(a, b) -> float:
    denom = float(np.linalg.norm(a) * np.linalg.norm(b))
    return float(np.dot(a, b) / denom) if denom > 0 else 0.0


_ROUTER_CACHE: dict = {}


def _router_index(gguf: Path, gguf_py: Path) -> dict:
    """教师 GGUF 只解析一次，按需取每层 router 权重。"""
    if "index" not in _ROUTER_CACHE:
        import sys as _sys

        _sys.path.insert(0, str(gguf_py))
        from gguf import GGUFReader  # noqa: WPS433

        reader = GGUFReader(str(gguf))
        _ROUTER_CACHE["index"] = {t.name: t for t in reader.tensors}
        used = 8
        field = reader.fields.get("qwen4exp.expert_used_count")
        if field is not None:
            values = field.contents()
            used = int(values[0] if isinstance(values, list) else values)
        _ROUTER_CACHE["used"] = used
    return _ROUTER_CACHE["index"]


def _router_weights(gguf: Path, layer: int, x_np: np.ndarray, gguf_py: Path,
                    mode: str = "mass") -> np.ndarray:
    """用教师 router 给每个 token 算置信度权重（均值 1）。

    captured ffn_in 就是 router 的输入（qwen4exp 图里 cb(cur, "ffn_in") 之后直接进
    build_moe_ffn），离线 softmax(x @ W_router^T) 与教师运行时的概率一致。
    mode=mass：top-k 概率质量；mode=ratio：top-1 相对 top-k 均值的集中度。
    """
    index = _router_index(gguf, gguf_py)
    weight = np.asarray(index[f"blk.{layer}.ffn_gate_inp.weight"].data, dtype=np.float32)
    used = _ROUTER_CACHE["used"]
    logits = x_np @ weight.T
    logits -= logits.max(axis=1, keepdims=True)
    probs = np.exp(logits)
    probs /= probs.sum(axis=1, keepdims=True)
    top = np.sort(probs, axis=1)
    mass = top[:, -used:].sum(axis=1)
    if mode == "ratio":
        raw = top[:, -1] / np.maximum(mass / used, 1e-12)
    else:
        raw = mass
    return (raw / max(float(raw.mean()), 1e-12)).astype(np.float32)


def _train_layer(layer: int, captures: list[Path], merged_dir: Path, out_dir: Path,
                 steps: int, batch: int, lr: float, holdout: float, device: str,
                 router_gguf: Path | None = None, router_alpha: float = 1.0,
                 gguf_py: Path = Path(), router_mode: str = "mass") -> dict:
    import torch
    import torch.nn.functional as F

    x_np, y_np = _load_layer(captures, layer)
    total = x_np.shape[0]
    if total < 4:
        return {"layer": layer, "skipped": f"仅 {total} 个 token", "tokens": total}

    rng = np.random.default_rng(0)
    order = rng.permutation(total)
    split = max(1, int(total * (1.0 - holdout)))
    train_idx, val_idx = order[:split], order[split:]
    if len(val_idx) == 0:
        val_idx = order[:1]

    npz = np.load(merged_dir / f"blk_{layer:02d}.npz")
    gate = npz["gate"][0].astype(np.float32)
    up = npz["up"][0].astype(np.float32)
    down = npz["down"][0].astype(np.float32)

    class DenseFFN(torch.nn.Module):
        def __init__(self):
            super().__init__()
            self.gate = torch.nn.Parameter(torch.from_numpy(gate))
            self.up = torch.nn.Parameter(torch.from_numpy(up))
            self.down = torch.nn.Parameter(torch.from_numpy(down))

        def forward(self, x):
            return F.linear(F.silu(F.linear(x, self.gate)) * F.linear(x, self.up), self.down)

    dev = torch.device(device)
    model = DenseFFN().to(dev)
    optimizer = torch.optim.AdamW(model.parameters(), lr=lr, weight_decay=0.01)
    x_train = torch.from_numpy(x_np[train_idx]).to(dev)
    y_train = torch.from_numpy(y_np[train_idx]).to(dev)
    x_val = torch.from_numpy(x_np[val_idx]).to(dev)
    y_val = torch.from_numpy(y_np[val_idx]).to(dev)

    sample_w = None
    if router_gguf is not None:
        # 教师 router 对这些 token 的 top-k 概率质量：越“确定”的 token 权重越大
        raw = _router_weights(router_gguf, layer, x_np, gguf_py, router_mode)
        raw = 1.0 + router_alpha * (raw - 1.0)
        sample_w = torch.from_numpy(raw[train_idx].astype(np.float32)).to(dev)
        print(
            f"layer {layer:02d} router 权重 mode={router_mode} alpha={router_alpha} "
            f"mean={float(raw.mean()):.3f} "
            f"p10={float(np.percentile(raw, 10)):.3f} p90={float(np.percentile(raw, 90)):.3f}",
            flush=True,
        )

    with torch.no_grad():
        before = float(np.mean([
            _cosine(y_val[i].cpu().numpy(), model(x_val[i:i + 1])[0].cpu().numpy())
            for i in range(y_val.shape[0])
        ]))

    for step in range(steps):
        pick = torch.randint(0, x_train.shape[0], (min(batch, x_train.shape[0]),), device=dev)
        pred = model(x_train[pick])
        target = y_train[pick]
        per = ((pred - target) ** 2).mean(dim=-1)
        cos_i = F.cosine_similarity(pred, target, dim=-1)
        if sample_w is None:
            loss = per.mean() + 0.1 * (1.0 - cos_i).mean()
        else:
            wb = sample_w[pick]
            loss = (per * wb).mean() + 0.1 * ((1.0 - cos_i) * wb).mean()
        optimizer.zero_grad(set_to_none=True)
        loss.backward()
        optimizer.step()
        if (step + 1) % 20 == 0:
            print(f"layer {layer:02d} step {step + 1}/{steps} loss={loss.item():.6f}", flush=True)

    with torch.no_grad():
        after = float(np.mean([
            _cosine(y_val[i].cpu().numpy(), model(x_val[i:i + 1])[0].cpu().numpy())
            for i in range(y_val.shape[0])
        ]))

    out_dir.mkdir(parents=True, exist_ok=True)
    np.savez(
        out_dir / f"blk_{layer:02d}.npz",
        gate=model.gate.detach().cpu().numpy()[None].astype(np.float16),
        up=model.up.detach().cpu().numpy()[None].astype(np.float16),
        down=model.down.detach().cpu().numpy()[None].astype(np.float16),
        router=np.zeros((1, x_np.shape[1]), dtype=np.float32),
    )
    return {
        "layer": layer,
        "tokens": int(total),
        "train_tokens": int(len(train_idx)),
        "val_tokens": int(len(val_idx)),
        "steps": steps,
        "cosine_before": round(before, 4),
        "cosine_after": round(after, 4),
        "router_alpha": router_alpha if router_gguf is not None else 0.0,
    }


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--capture", required=True, nargs="+", type=Path)
    parser.add_argument("--merged-dir", required=True, type=Path)
    parser.add_argument("--out-dir", required=True, type=Path)
    parser.add_argument("--layers", default="0", help="all 或逗号分隔层号")
    parser.add_argument("--steps", type=int, default=60)
    parser.add_argument("--batch", type=int, default=64)
    parser.add_argument("--lr", type=float, default=3e-4)
    parser.add_argument("--holdout", type=float, default=0.2)
    parser.add_argument("--device", default="cpu")
    parser.add_argument("--router-gguf", type=Path, default=None,
                        help="教师 GGUF；给出后按每 token 的 router top-k 概率质量加权损失")
    parser.add_argument("--router-alpha", type=float, default=1.0,
                        help="权重强度：0 等于不加权，1 为完整权重")
    parser.add_argument("--router-mode", choices=("mass", "ratio"), default="mass",
                        help="mass=top-k 概率质量，ratio=top-1 相对集中度")
    parser.add_argument("--gguf-py", type=Path,
                        default=Path(__file__).resolve().parents[2] / "third_party" / "llama.cpp" / "gguf-py")
    args = parser.parse_args()

    layers = list(range(40)) if args.layers == "all" else [
        int(v) for v in args.layers.split(",") if v.strip()
    ]
    args.out_dir.mkdir(parents=True, exist_ok=True)
    reports = []
    for layer in layers:
        report = _train_layer(layer, args.capture, args.merged_dir, args.out_dir,
                              args.steps, args.batch, args.lr, args.holdout, args.device,
                              args.router_gguf, args.router_alpha, args.gguf_py, args.router_mode)
        reports.append(report)
        print(json.dumps(report, ensure_ascii=False), flush=True)
    (args.out_dir / "s1_report.json").write_text(
        json.dumps({"layers": reports}, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
