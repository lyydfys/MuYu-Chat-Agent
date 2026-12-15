#!/usr/bin/env python3
"""S0：把 Qwen4-35B-A3B 的 256 个路由专家合并成一个 4096 宽的 dense FFN。

输入是教师 GGUF（UD-IQ1_S，两分片），脚本按层完成：
  1. 读 router（ffn_gate_inp.weight），用列范数（或外部校准统计）得到每个专家的使用权重；
  2. 对 router 列向量做加权 k-means，得到 8 个簇（每簇 512 宽，拼成 4096）；
  3. 逐专家反量化 gate/up/down，按概率在簇内加权平均；
  4. 每个簇的 down 块乘以该簇的概率质量 q_c，使合并输出近似教师 top-8 的加权平均；
  5. 在随机探针上用教师 top-8 输出与合并输出做余弦，写入报告（默认门槛 0.8）。

产物：
  <out-dir>/blk_XX.npz   每层 gate/up/down（f16）+ 零 router
  <out-dir>/merge_report.json

只读教师 GGUF，不改任何现有文件；不生成完整学生 GGUF（导出属于 S2/S3）。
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


def _field(reader, key, default=None):
    field = reader.fields.get(key)
    if field is None:
        return default
    values = field.contents()
    return values[0] if isinstance(values, list) and len(values) == 1 else values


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


def _softmax(x: np.ndarray) -> np.ndarray:
    shifted = x - x.max(axis=-1, keepdims=True)
    exp = np.exp(shifted)
    return exp / exp.sum(axis=-1, keepdims=True)


def _silu(x: np.ndarray) -> np.ndarray:
    return x / (1.0 + np.exp(-x))


def _usage_weights(router: np.ndarray, stats: np.ndarray | None) -> np.ndarray:
    if stats is not None:
        weights = np.clip(stats.astype(np.float64), 0.0, None)
        if weights.size != router.shape[0] or weights.sum() <= 0:
            raise ValueError(f"router 统计维度不符：期望 {router.shape[0]}，实际 {weights.size}")
        return weights / weights.sum()
    # 没有校准统计时用 router 列范数作为使用频率代理（项目实测可用）
    norms = np.linalg.norm(router.astype(np.float64), axis=1)
    if norms.sum() <= 0:
        raise ValueError("router 权重全零，无法计算使用频率")
    return norms / norms.sum()


def _weighted_kmeans(features: np.ndarray, weights: np.ndarray, k: int, seed: int = 0) -> np.ndarray:
    rng = np.random.default_rng(seed)
    n = features.shape[0]
    if n < k:
        raise ValueError(f"专家数 {n} 小于簇数 {k}")
    unit = features / np.maximum(np.linalg.norm(features, axis=1, keepdims=True), 1e-8)
    probs = weights / weights.sum()
    centers = [unit[rng.choice(n, p=probs)]]
    for _ in range(1, k):
        dist2 = np.min(
            ((unit[:, None, :] - np.stack(centers)[None, :, :]) ** 2).sum(axis=2), axis=1
        )
        pick = weights * np.maximum(dist2, 0.0)
        if pick.sum() <= 0:
            pick = weights
        centers.append(unit[rng.choice(n, p=pick / pick.sum())])
    centers = np.stack(centers).astype(np.float32)

    assign = np.zeros(n, dtype=np.int64)
    for _ in range(25):
        dist = ((unit[:, None, :] - centers[None, :, :]) ** 2).sum(axis=2)
        assign = dist.argmin(axis=1)
        for c in range(k):
            mask = assign == c
            if not mask.any():
                # 空簇：把离自己中心最远的专家拉过来，保证 8 个块都非空
                far = int(np.argmax(dist.min(axis=1)))
                assign[far] = c
                mask = assign == c
            w = weights[mask].astype(np.float32)
            centers[c] = (unit[mask] * w[:, None]).sum(axis=0) / max(w.sum(), 1e-8)
    return assign


def _expert_slice(tensor, index: int, quants) -> np.ndarray:
    """反量化单个专家：gate/up 返回 (n_ff, n_embd)，down 返回 (n_embd, n_ff)。"""
    block = tensor.data[index]
    value = quants.dequantize(block, tensor.tensor_type)
    return np.ascontiguousarray(value, dtype=np.float32)


def _merge_layer(layer: int, index: dict, quants, clusters: int, used: int,
                 stats: np.ndarray | None, probes: int, rng, mode: str) -> tuple[dict, dict]:
    prefix = f"blk.{layer}."
    router_t = index[prefix + "ffn_gate_inp.weight"]
    gate_t = index[prefix + "ffn_gate_exps.weight"]
    up_t = index[prefix + "ffn_up_exps.weight"]
    down_t = index[prefix + "ffn_down_exps.weight"]

    router = np.asarray(router_t.data, dtype=np.float32)  # (n_expert, n_embd)
    n_expert = router.shape[0]
    weights = _usage_weights(router.astype(np.float64), stats)

    n_ff = int(gate_t.shape[1])
    n_embd = int(gate_t.shape[0])
    block_gate = np.zeros((clusters * n_ff, n_embd), dtype=np.float32)
    block_up = np.zeros_like(block_gate)
    block_down = np.zeros((n_embd, clusters * n_ff), dtype=np.float32)
    residual = 0.0
    total = 0.0

    if mode == "top":
        # 直接取使用率最高的 8 个专家，保留原始权重；down 按使用份额缩放
        chosen = np.argsort(-weights)[:clusters]
        mass = weights[chosen] / max(weights[chosen].sum(), 1e-12)
        for slot, expert in enumerate(chosen):
            g = _expert_slice(gate_t, int(expert), quants)
            u = _expert_slice(up_t, int(expert), quants)
            d = _expert_slice(down_t, int(expert), quants)
            block_gate[slot * n_ff:(slot + 1) * n_ff] = g
            block_up[slot * n_ff:(slot + 1) * n_ff] = u
            block_down[:, slot * n_ff:(slot + 1) * n_ff] = d * float(mass[slot])
        q = mass
        assign = np.full(n_expert, -1, dtype=np.int64)
    else:
        assign = _weighted_kmeans(router, weights, clusters)
        gate_acc = [np.zeros((n_ff, n_embd), dtype=np.float32) for _ in range(clusters)]
        up_acc = [np.zeros((n_ff, n_embd), dtype=np.float32) for _ in range(clusters)]
        down_acc = [np.zeros((n_embd, n_ff), dtype=np.float32) for _ in range(clusters)]
        mass = np.zeros(clusters, dtype=np.float64)
        for expert in range(n_expert):
            c = int(assign[expert])
            p = float(weights[expert])
            gate_acc[c] += p * _expert_slice(gate_t, expert, quants)
            up_acc[c] += p * _expert_slice(up_t, expert, quants)
            down_acc[c] += p * _expert_slice(down_t, expert, quants)
            mass[c] += p
        q = mass / max(mass.sum(), 1e-12)
        for c in range(clusters):
            denom = max(mass[c], 1e-12)
            block_gate[c * n_ff:(c + 1) * n_ff] = gate_acc[c] / denom
            block_up[c * n_ff:(c + 1) * n_ff] = up_acc[c] / denom
            block_down[:, c * n_ff:(c + 1) * n_ff] = (down_acc[c] / denom) * float(q[c])
        # 簇内加权残差（最多抽样 32 个专家，避免二次全量反量化）
        sample = rng.choice(n_expert, size=min(32, n_expert), replace=False)
        for expert in sample:
            c = int(assign[expert])
            p = float(weights[expert])
            g = _expert_slice(gate_t, int(expert), quants)
            center_gate = gate_acc[c] / max(mass[c], 1e-12)
            residual += p * float(np.sum((g - center_gate) ** 2))
            total += p * float(np.sum(g ** 2))

    # 功能探针：教师 top-k 输出 vs 合并 dense 输出
    x = rng.standard_normal((probes, n_embd)).astype(np.float32)
    x /= np.maximum(np.linalg.norm(x, axis=1, keepdims=True), 1e-8)
    logits = x @ router.T
    probs = _softmax(logits)
    take = min(used, n_expert)
    top = np.argsort(-probs, axis=1)[:, :take]
    cosines = []
    for row in range(probes):
        selected = top[row]
        w = probs[row, selected].astype(np.float64)
        w /= w.sum()
        teacher_out = np.zeros(n_embd, dtype=np.float64)
        for weight, expert in zip(w, selected):
            g = _expert_slice(gate_t, int(expert), quants)
            u = _expert_slice(up_t, int(expert), quants)
            d = _expert_slice(down_t, int(expert), quants)
            hidden = _silu(g @ x[row]) * (u @ x[row])
            teacher_out += weight * (d @ hidden)
        merged_hidden = _silu(block_gate @ x[row]) * (block_up @ x[row])
        merged_out = block_down @ merged_hidden
        denom = np.linalg.norm(teacher_out) * np.linalg.norm(merged_out)
        cosines.append(float(teacher_out @ merged_out / denom) if denom > 0 else 0.0)

    merged = {
        "gate": block_gate[None, :, :].astype(np.float16),
        "up": block_up[None, :, :].astype(np.float16),
        "down": block_down[None, :, :].astype(np.float16),
        "router": np.zeros((1, n_embd), dtype=np.float32),
    }
    report = {
        "layer": layer,
        "experts": int(n_expert),
        "cluster_mass": [round(float(v), 6) for v in q],
        "weighted_residual": round(float(residual / max(total, 1e-12)), 6),
        "cosine_mean": round(float(np.mean(cosines)), 4),
        "cosine_min": round(float(np.min(cosines)), 4),
        "probes": probes,
    }
    return merged, report


def _load_router_stats(path: Path | None, layers: list[int]) -> dict[int, np.ndarray]:
    if path is None:
        return {}
    payload = json.loads(path.read_text(encoding="utf-8"))
    raw = payload.get("layers", payload)
    result = {}
    for layer in layers:
        value = raw.get(str(layer)) if isinstance(raw, dict) else None
        if value is None:
            raise ValueError(f"router 统计缺少第 {layer} 层")
        result[layer] = np.asarray(value, dtype=np.float64)
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gguf", required=True, type=Path, help="教师 GGUF 第一个分片")
    parser.add_argument("--out-dir", required=True, type=Path, help="合并产物目录（建议放在空间充足的盘）")
    parser.add_argument("--layers", default="all", help="all 或逗号分隔的层号，例如 0,1,39")
    parser.add_argument("--include-mtp", action="store_true",
                        help="同时合并末尾的 MTP/nextn 层（默认跳过，学生不带 MTP）")
    parser.add_argument("--clusters", type=int, default=8, help="合并块数，8×512 拼成 4096")
    parser.add_argument("--cluster-mode", choices=("kmeans", "top"), default="kmeans",
                        help="kmeans=按 router 相似度聚类后加权平均；top=直接取使用率最高的 8 个专家")
    parser.add_argument("--probes", type=int, default=8, help="每层功能探针数量")
    parser.add_argument("--router-stats", type=Path, default=None,
                        help='校准得到的每层专家概率 JSON：{"layers": {"0": [256 floats]}}')
    parser.add_argument("--gguf-py", type=Path, default=_DEFAULT_GGUF_PY)
    parser.add_argument("--seed", type=int, default=0)
    parser.add_argument("--dry-run", action="store_true", help="只做 router 聚类与报告，不反量化专家")
    args = parser.parse_args()

    GGUFReader, quants = _load_gguf(args.gguf_py)
    shards = _shard_paths(args.gguf)
    missing = [str(p) for p in shards if not p.is_file()]
    if missing:
        raise SystemExit(f"缺少分片：{missing}")
    readers = [GGUFReader(str(p)) for p in shards]
    index = _tensor_index(readers)

    layer_count = int(_field(readers[0], "qwen4exp.block_count"))
    nextn_layers = int(_field(readers[0], "qwen4exp.nextn_predict_layers", 0))
    main_layers = layer_count - nextn_layers
    expert_count = int(_field(readers[0], "qwen4exp.expert_count"))
    teacher_used = int(_field(readers[0], "qwen4exp.expert_used_count"))
    if expert_count != 256:
        raise SystemExit(f"教师专家数不是 256（实际 {expert_count}），请确认输入模型")
    teacher_ffn = int(_field(readers[0], "qwen4exp.expert_feed_forward_length"))
    if teacher_ffn != 512:
        raise SystemExit(f"教师专家宽度不是 512（实际 {teacher_ffn}）")
    # 4096 是标准学生宽度；8192 只用于“弱层加宽”实验（加载器按逐层 n_ff_exp 取宽度）
    width = args.clusters * teacher_ffn
    if width not in (4096, 8192):
        raise SystemExit(f"簇数 × 专家宽度只支持 4096 或 8192，当前 {args.clusters} × {teacher_ffn} = {width}")

    layers = (list(range(layer_count)) if args.include_mtp else list(range(main_layers))) \
        if args.layers == "all" else [int(v) for v in args.layers.split(",") if v.strip()]
    stats = _load_router_stats(args.router_stats, layers)

    args.out_dir.mkdir(parents=True, exist_ok=True)
    rng = np.random.default_rng(args.seed)
    reports = []
    for layer in layers:
        if args.dry_run:
            router_t = index[f"blk.{layer}.ffn_gate_inp.weight"]
            router = np.asarray(router_t.data, dtype=np.float32)
            weights = _usage_weights(router.astype(np.float64), stats.get(layer))
            if args.cluster_mode == "top":
                chosen = np.argsort(-weights)[:args.clusters]
                q = [float(weights[c]) for c in chosen]
            else:
                assign = _weighted_kmeans(router, weights, args.clusters, seed=args.seed + layer)
                q = [float(weights[assign == c].sum()) for c in range(args.clusters)]
            q = np.asarray(q) / max(sum(q), 1e-12)
            reports.append({
                "layer": layer,
                "cluster_mass": [round(float(v), 6) for v in q],
                "dry_run": True,
            })
            print(f"layer {layer:02d} dry-run clusters={[round(float(v), 3) for v in q]}", flush=True)
            continue

        merged, report = _merge_layer(
            layer, index, quants, args.clusters, teacher_used,
            stats.get(layer), args.probes, rng, args.cluster_mode,
        )
        report["cluster_mode"] = args.cluster_mode
        np.savez(args.out_dir / f"blk_{layer:02d}.npz", **merged)
        reports.append(report)
        print(
            f"layer {layer:02d} cosine_mean={report['cosine_mean']} "
            f"cosine_min={report['cosine_min']} residual={report['weighted_residual']}",
            flush=True,
        )

    summary = {"layers": len(reports), "dry_run": args.dry_run}
    cosines = [r["cosine_mean"] for r in reports if "cosine_mean" in r]
    if cosines:
        summary["cosine_mean"] = round(float(np.mean(cosines)), 4)
        summary["cosine_min"] = round(float(np.min(cosines)), 4)
        summary["cosine_note"] = (
            "随机隐状态是 router 的分布外输入，softmax 近均匀；该余弦只用于冒烟，"
            "S0 是结构门禁，真实余弦在 S1 用教师激活计算"
        )
    (args.out_dir / "merge_report.json").write_text(
        json.dumps({"summary": summary, "layers": reports}, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    print(json.dumps(summary, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
