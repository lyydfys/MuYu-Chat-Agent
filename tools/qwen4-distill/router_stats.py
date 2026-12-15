#!/usr/bin/env python3
"""把教师真实前向捕获的 ffn_in 激活转成每层 router 概率统计。

输入：
  - QWEN4_CAPTURE_DIR 产生的 ffn_in-<layer>_<seq>.bin / .json
    （由 llama-eval-callback 在设置 QWEN4_CAPTURE_DIR 后写出）
  - 教师 GGUF 第一个分片（读 ffn_gate_inp.weight）

输出：
  - router_stats.json：{"layers": {"0": [256 个平均概率]}}，可直接喂给
    merge_experts.py --router-stats
  - router_report.json：每层 top-1 概率、熵、top-8 质量、与列范数 top-8 的重叠

可选 --cosine-samples N：用真实激活比较教师 top-8 输出与已合并 dense FFN 的余弦，
用来替代随机探针（随机探针在 router 上是分布外输入）。
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

import numpy as np

_DEFAULT_GGUF_PY = Path(__file__).resolve().parents[2] / "third_party" / "llama.cpp" / "gguf-py"


def _load_gguf(gguf_py: Path):
    sys.path.insert(0, str(gguf_py))
    from gguf import GGUFReader, quants  # noqa: WPS433
    return GGUFReader, quants


def _shard_paths(first: Path) -> list[Path]:
    match = re.search(r"-(\d{5})-of-(\d{5})\.gguf$", first.name)
    if not match:
        return [first]
    total = int(match.group(2))
    return [
        first.with_name(re.sub(r"-\d{5}-of-\d{5}\.gguf$", f"-{i:05d}-of-{total:05d}.gguf", first.name))
        for i in range(1, total + 1)
    ]


def _tensor_index(readers) -> dict:
    index = {}
    for reader in readers:
        for tensor in reader.tensors:
            index.setdefault(tensor.name, tensor)
    return index


def _field(reader, key, default=None):
    field = reader.fields.get(key)
    if field is None:
        return default
    values = field.contents()
    return values[0] if isinstance(values, list) and len(values) == 1 else values


def _softmax(x: np.ndarray) -> np.ndarray:
    shifted = x - x.max(axis=0, keepdims=True)
    exp = np.exp(shifted)
    return exp / exp.sum(axis=0, keepdims=True)


def _silu(x: np.ndarray) -> np.ndarray:
    return x / (1.0 + np.exp(-x))


def _load_layer_capture(captures: list[Path], layer: int) -> np.ndarray | None:
    rows = []
    for capture in captures:
        for meta_path in sorted(capture.glob(f"ffn_in-{layer}_*.json")):
            meta = json.loads(meta_path.read_text(encoding="utf-8"))
            bin_path = meta_path.with_suffix(".bin")
            if not bin_path.is_file():
                continue
            ne = [int(v) for v in meta["ne"]]
            data = np.fromfile(bin_path, dtype=np.float32)
            if data.size != ne[0] * ne[1]:
                raise ValueError(f"{bin_path} 大小与元数据不符：{data.size} != {ne[0] * ne[1]}")
            rows.append(data.reshape(ne[1], ne[0]))  # (tokens, n_embd)
    if not rows:
        return None
    return np.concatenate(rows, axis=0).astype(np.float32)


def _expert_slice(tensor, index: int, quants) -> np.ndarray:
    value = quants.dequantize(tensor.data[index], tensor.tensor_type)
    return np.ascontiguousarray(value, dtype=np.float32)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--capture", required=True, nargs="+", type=Path,
                        help="QWEN4_CAPTURE_DIR 目录，可给多个以合并不同批次")
    parser.add_argument("--gguf", required=True, type=Path, help="教师 GGUF 第一个分片")
    parser.add_argument("--out-dir", required=True, type=Path)
    parser.add_argument("--merged-dir", type=Path, default=None,
                        help="merge_experts.py 的输出目录，用于真实激活余弦")
    parser.add_argument("--cosine-samples", type=int, default=0,
                        help="每层用多少个真实 token 计算余弦，0 表示跳过")
    parser.add_argument("--gguf-py", type=Path, default=_DEFAULT_GGUF_PY)
    args = parser.parse_args()

    GGUFReader, quants = _load_gguf(args.gguf_py)
    readers = [GGUFReader(str(p)) for p in _shard_paths(args.gguf)]
    index = _tensor_index(readers)
    layer_count = int(_field(readers[0], "qwen4exp.block_count")) - int(
        _field(readers[0], "qwen4exp.nextn_predict_layers", 0)
    )

    args.out_dir.mkdir(parents=True, exist_ok=True)
    layers_out: dict[str, list[float]] = {}
    report = []
    for layer in range(layer_count):
        layer_capture = _load_layer_capture(args.capture, layer)
        if layer_capture is None:
            raise SystemExit(f"缺少第 {layer} 层的 ffn_in 捕获；请检查 QWEN4_CAPTURE_DIR")
        router = np.asarray(index[f"blk.{layer}.ffn_gate_inp.weight"].data, dtype=np.float32)
        if router.shape[0] < 2:
            raise SystemExit(f"第 {layer} 层不是多专家教师（router 行数 {router.shape[0]}）")
        probs = _softmax(router @ layer_capture.T)  # (n_expert, tokens)
        mean_probs = probs.mean(axis=1)
        layers_out[str(layer)] = [round(float(v), 8) for v in mean_probs]

        entropy = float(-np.sum(mean_probs * np.log(np.maximum(mean_probs, 1e-12))))
        top1 = float(mean_probs.max())
        top8_mass = float(np.sort(probs, axis=0)[-8:].sum(axis=0).mean())
        norms = np.linalg.norm(router.astype(np.float64), axis=1)
        chosen = set(np.argsort(-norms)[:8].tolist())
        overlap = []
        for token in range(probs.shape[1]):
            top = set(np.argsort(-probs[:, token])[:8].tolist())
            overlap.append(len(top & chosen) / 8.0)
        entry = {
            "layer": layer,
            "tokens": int(probs.shape[1]),
            "mean_top1_prob": round(top1, 6),
            "mean_entropy": round(entropy, 4),
            "mean_top8_mass": round(top8_mass, 6),
            "column_norm_top8_overlap": round(float(np.mean(overlap)), 4),
        }

        if args.cosine_samples > 0:
            if args.merged_dir is None:
                raise SystemExit("--cosine-samples 需要 --merged-dir")
            npz_path = args.merged_dir / f"blk_{layer:02d}.npz"
            if not npz_path.is_file():
                raise SystemExit(f"缺少合并层：{npz_path}")
            merged = np.load(npz_path)
            gate = merged["gate"][0].astype(np.float32)
            up = merged["up"][0].astype(np.float32)
            down = merged["down"][0].astype(np.float32)
            gate_t = index[f"blk.{layer}.ffn_gate_exps.weight"]
            up_t = index[f"blk.{layer}.ffn_up_exps.weight"]
            down_t = index[f"blk.{layer}.ffn_down_exps.weight"]
            step = max(1, layer_capture.shape[0] // args.cosine_samples)
            cosines = []
            for token in range(0, layer_capture.shape[0], step)[: args.cosine_samples]:
                x = layer_capture[token]
                p = probs[:, token]
                top = np.argsort(-p)[:8]
                w = p[top].astype(np.float64)
                w /= w.sum()
                teacher = np.zeros(x.shape[0], dtype=np.float64)
                for weight, expert in zip(w, top):
                    g = _expert_slice(gate_t, int(expert), quants)
                    u = _expert_slice(up_t, int(expert), quants)
                    d = _expert_slice(down_t, int(expert), quants)
                    teacher += weight * (d @ (_silu(g @ x) * (u @ x)))
                student = down @ (_silu(gate @ x) * (up @ x))
                denom = np.linalg.norm(teacher) * np.linalg.norm(student)
                cosines.append(float(teacher @ student / denom) if denom > 0 else 0.0)
            entry["real_activation_cosine_mean"] = round(float(np.mean(cosines)), 4)
            entry["real_activation_cosine_min"] = round(float(np.min(cosines)), 4)

        report.append(entry)
        print(json.dumps(entry, ensure_ascii=False), flush=True)

    (args.out_dir / "router_stats.json").write_text(
        json.dumps({"layers": layers_out}, ensure_ascii=False), encoding="utf-8"
    )
    (args.out_dir / "router_report.json").write_text(
        json.dumps({"layers": report}, ensure_ascii=False, indent=2), encoding="utf-8"
    )
    print(f"wrote {args.out_dir / 'router_stats.json'} and router_report.json")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
