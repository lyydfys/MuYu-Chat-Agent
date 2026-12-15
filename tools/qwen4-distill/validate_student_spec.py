#!/usr/bin/env python3
"""校验 Qwen4-3B（A 路线）学生规格，并可选对照一个真实学生 GGUF。

无 --gguf 时只做规格自检：层数、层型、SSM 约束、专家写法、FFN 宽度、张量清单。
带 --gguf 时额外读取 GGUF 元数据与张量形状，逐项比对，并检查：
  - 不得带 split.* 元数据（单文件导出）
  - 阶段 1 不得出现 qwen4exp.ple.* 或 per_layer_token_embd
  - 不得出现 hc_head_*（加载器只认 output_hc_*）

退出码 0 表示全部通过；任何不一致返回 1。
"""

from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

_DEFAULT_GGUF_PY = Path(__file__).resolve().parents[2] / "third_party" / "llama.cpp" / "gguf-py"

SSM_TENSOR_NAMES = (
    "attn_qkv_gate.weight",
    "ssm_conv1d.weight",
    "ssm_dt.bias",
    "ssm_a",
    "ssm_beta_alpha.weight",
    "ssm_norm.weight",
    "ssm_out.weight",
)
QSA_TENSOR_NAMES = (
    "attn_q.weight",
    "attn_k.weight",
    "attn_v.weight",
    "attn_output.weight",
    "attn_q_norm.weight",
    "attn_k_norm.weight",
    "indexer.q_proj.weight",
    "indexer.k_proj.weight",
    "indexer.q_norm.weight",
    "indexer.k_norm.weight",
)
FFN_TENSOR_NAMES = (
    "ffn_gate_inp.weight",
    "ffn_gate_exps.weight",
    "ffn_up_exps.weight",
    "ffn_down_exps.weight",
    "ffn_gate_inp_shexp.weight",
    "ffn_gate_shexp.weight",
    "ffn_up_shexp.weight",
    "ffn_down_shexp.weight",
)


def _expected_metadata(spec: dict) -> dict:
    student = spec["student"]
    attention = student["attention"]
    indexer = student["indexer"]
    ssm = student["ssm"]
    hc = student["hyper_connection"]
    ffn = student["ffn"]
    layers = student["layer_count"]
    full = set(student["full_attention_layers"])
    return {
        "general.architecture": "qwen4exp",
        "qwen4exp.block_count": layers,
        "qwen4exp.embedding_length": student["hidden_size"],
        "qwen4exp.attention.head_count": attention["head_count"],
        "qwen4exp.attention.head_count_kv": attention["head_count_kv"],
        "qwen4exp.attention.key_length": attention["key_length"],
        "qwen4exp.attention.value_length": attention["value_length"],
        "qwen4exp.attention.indexer.head_count": indexer["head_count"],
        "qwen4exp.attention.indexer.key_length": indexer["key_length"],
        "qwen4exp.attention.indexer.top_k": indexer["top_k"],
        "qwen4exp.attention.compress_ratios": [
            indexer["compress_ratio"] if i in full else 0 for i in range(layers)
        ],
        "qwen4exp.attention.recurrent_layers": [i not in full for i in range(layers)],
        "qwen4exp.expert_count": ffn["expert_count"],
        "qwen4exp.expert_used_count": ffn["expert_used_count"],
        "qwen4exp.expert_feed_forward_length": ffn["expert_ffn_length"],
        "qwen4exp.expert_shared_feed_forward_length": ffn["shared_expert_ffn_length"],
        "qwen4exp.feed_forward_length": ffn["feed_forward_length"],
        "qwen4exp.hyper_connection.count": hc["count"],
        "qwen4exp.hyper_connection.low_rank": hc["low_rank"],
        "qwen4exp.ssm.conv_kernel": ssm["conv_kernel"],
        "qwen4exp.ssm.inner_size": ssm["inner_size"],
        "qwen4exp.ssm.state_size": ssm["state_size"],
        "qwen4exp.ssm.time_step_rank": ssm["time_step_rank"],
        "qwen4exp.ssm.group_count": ssm["group_count"],
        "qwen4exp.nextn_predict_layers": student["nextn_predict_layers"],
    }


def _expected_tensors(spec: dict) -> dict:
    student = spec["student"]
    attention = student["attention"]
    indexer = student["indexer"]
    ssm = student["ssm"]
    hc = student["hyper_connection"]
    ffn = student["ffn"]
    layers = student["layer_count"]
    hidden = student["hidden_size"]
    vocab = student["vocab_size"]
    full = set(student["full_attention_layers"])

    hc_dim = hc["count"] * hidden
    hc_lr = hc["low_rank"]
    head_dim = attention["key_length"]
    n_head = attention["head_count"]
    n_head_kv = attention["head_count_kv"]
    q_dim = head_dim * n_head * 2
    kv_dim = head_dim * n_head_kv
    idx_dim = indexer["key_length"]

    key_dim = ssm["state_size"] * ssm["group_count"]
    value_dim = ssm["state_size"] * ssm["time_step_rank"]
    conv_dim = key_dim * 2 + value_dim
    expert_ffn = ffn["expert_ffn_length"]
    shared_ffn = ffn["shared_expert_ffn_length"]

    tensors = {
        "token_embd.weight": (hidden, vocab),
        "output.weight": (hidden, vocab),
        "output_hc_norm.weight": (hc_dim,),
        "output_hc_down.weight": (hc_dim, hc_lr),
        "output_hc_up.weight": (hc_lr, hc_dim),
    }
    for layer in range(layers):
        prefix = f"blk.{layer}."
        tensors.update({
            prefix + "hc_attn_norm.weight": (hc_dim,),
            prefix + "hc_attn_up.weight": (hc_lr, hc_dim),
            prefix + "hc_attn_down_inject.weight": (hc_dim, hc_lr + hc["count"]),
            prefix + "hc_ffn_norm.weight": (hc_dim,),
            prefix + "hc_ffn_up.weight": (hc_lr, hc_dim),
            prefix + "hc_ffn_down_inject.weight": (hc_dim, hc_lr + hc["count"]),
            prefix + "ffn_gate_inp.weight": (hidden, ffn["expert_count"]),
            prefix + "ffn_gate_exps.weight": (hidden, expert_ffn, ffn["expert_count"]),
            prefix + "ffn_up_exps.weight": (hidden, expert_ffn, ffn["expert_count"]),
            prefix + "ffn_down_exps.weight": (expert_ffn, hidden, ffn["expert_count"]),
            prefix + "ffn_gate_inp_shexp.weight": (hidden,),
            prefix + "ffn_gate_shexp.weight": (hidden, shared_ffn),
            prefix + "ffn_up_shexp.weight": (hidden, shared_ffn),
            prefix + "ffn_down_shexp.weight": (shared_ffn, hidden),
        })
        if layer in full:
            # 教师与学生都用分开的 q/k/v（q 里含 per-head gate），不是融合的 attn_qkv
            tensors.update({
                prefix + "attn_q.weight": (hidden, q_dim),
                prefix + "attn_k.weight": (hidden, kv_dim),
                prefix + "attn_v.weight": (hidden, kv_dim),
                prefix + "attn_output.weight": (head_dim * n_head, hidden),
                prefix + "attn_q_norm.weight": (head_dim,),
                prefix + "attn_k_norm.weight": (head_dim,),
                prefix + "indexer.q_proj.weight": (hidden, indexer["head_count"] * idx_dim),
                prefix + "indexer.k_proj.weight": (hidden, idx_dim),
                prefix + "indexer.q_norm.weight": (idx_dim,),
                prefix + "indexer.k_norm.weight": (idx_dim,),
            })
        else:
            tensors.update({
                prefix + "attn_qkv_gate.weight": (hidden, 2 * key_dim + 2 * value_dim),
                prefix + "ssm_conv1d.weight": (ssm["conv_kernel"], conv_dim),
                prefix + "ssm_dt.bias": (ssm["time_step_rank"],),
                prefix + "ssm_a": (ssm["time_step_rank"],),
                prefix + "ssm_beta_alpha.weight": (hidden, 2 * ssm["time_step_rank"]),
                prefix + "ssm_norm.weight": (ssm["state_size"],),
                prefix + "ssm_out.weight": (value_dim, hidden),
            })
    return tensors


def _check_spec(spec: dict) -> list[str]:
    errors = []
    student = spec["student"]
    ffn = student["ffn"]
    ssm = student["ssm"]
    attention = student["attention"]
    indexer = student["indexer"]
    hc = student["hyper_connection"]
    layers = student["layer_count"]
    full = student["full_attention_layers"]

    if ffn["expert_count"] != 1 or ffn["expert_used_count"] != 1:
        errors.append("expert_count/expert_used_count 必须都为 1（dense via top-1）")
    if ffn["expert_ffn_length"] != 4096:
        errors.append("expert_ffn_length 必须是 4096")
    if ffn["shared_expert_ffn_length"] % 1 != 0 or ffn["shared_expert_ffn_length"] <= 0:
        errors.append("shared_expert_ffn_length 必须为正")
    if ssm["inner_size"] != ssm["state_size"] * ssm["time_step_rank"]:
        errors.append("ssm.inner_size 必须等于 state_size × time_step_rank")
    if hc["count"] <= 1:
        errors.append("hyper_connection.count 必须大于 1")
    if sorted(set(full)) != sorted(full):
        errors.append("full_attention_layers 不能重复")
    if len(full) == 0 or len(full) >= layers:
        errors.append("必须同时存在 SSM 层与 QSA 层")
    if max(full) >= layers:
        errors.append("full_attention_layers 超出层数范围")
    if student["nextn_predict_layers"] != 0:
        errors.append("学生不带 MTP，nextn_predict_layers 必须为 0")
    if student["ple"]["enabled"]:
        errors.append("阶段 1 不允许启用 PLE；阶段 2 请另建规格文件")
    if attention["key_length"] % 2 != 0:
        errors.append("attention.key_length 必须是偶数（RoPE 分段）")

    hf = spec.get("hf_config_expect", {})
    full_set = set(full)
    expected_types = [
        "full_attention" if i in full_set else "linear_attention" for i in range(layers)
    ]
    if "layer_types" in hf and hf["layer_types"] != expected_types:
        errors.append("hf_config_expect.layer_types 与 full_attention_layers 不一致")
    pairs = {
        "hidden_size": student["hidden_size"],
        "num_hidden_layers": layers,
        "num_experts": ffn["expert_count"],
        "num_experts_per_tok": ffn["expert_used_count"],
        "moe_intermediate_size": ffn["expert_ffn_length"],
        "shared_expert_intermediate_size": ffn["shared_expert_ffn_length"],
        "hc_count": hc["count"],
        "hc_lowrank": hc["low_rank"],
        "indexer_n_heads": indexer["head_count"],
        "indexer_head_dim": indexer["key_length"],
        "indexer_budget": indexer["top_k"],
    }
    for key, expected in pairs.items():
        if key in hf and hf[key] != expected:
            errors.append(f"hf_config_expect.{key} 与 student 不一致：{hf[key]} != {expected}")
    return errors


def _read_gguf(path: Path, gguf_py: Path):
    sys.path.insert(0, str(gguf_py))
    from gguf import GGUFReader  # noqa: WPS433
    return GGUFReader(str(path))


def _field(reader, key, default=None):
    field = reader.fields.get(key)
    if field is None:
        return default
    values = field.contents()
    return values[0] if isinstance(values, list) and len(values) == 1 else values


def _check_gguf(spec: dict, path: Path, gguf_py: Path) -> list[str]:
    reader = _read_gguf(path, gguf_py)
    errors = []
    expected_meta = _expected_metadata(spec)
    for key, expected in expected_meta.items():
        actual = _field(reader, key)
        if isinstance(expected, list):
            actual_list = list(actual) if isinstance(actual, list) else actual
            if actual_list != expected:
                errors.append(f"元数据不一致 {key}: 期望 {expected[:4]}… 实际 {actual_list[:4] if isinstance(actual_list, list) else actual_list}")
        elif actual != expected:
            errors.append(f"元数据不一致 {key}: 期望 {expected} 实际 {actual}")

    for key in reader.fields:
        if key.startswith("split."):
            errors.append(f"单文件导出不允许 split 元数据：{key}")
        if key.startswith("qwen4exp.ple."):
            errors.append(f"阶段 1 不允许 PLE 元数据：{key}")

    actual_tensors = {t.name: tuple(int(v) for v in t.shape) for t in reader.tensors}
    expected_tensors = _expected_tensors(spec)
    missing = sorted(set(expected_tensors) - set(actual_tensors))
    extra = sorted(set(actual_tensors) - set(expected_tensors))
    if missing:
        errors.append(f"缺少张量（{len(missing)}）：{missing[:8]}")
    if extra:
        errors.append(f"多余张量（{len(extra)}）：{extra[:8]}")
    for name, shape in expected_tensors.items():
        if name in actual_tensors and actual_tensors[name] != shape:
            errors.append(f"张量形状不一致 {name}: 期望 {shape} 实际 {actual_tensors[name]}")
    if any(name.startswith("blk.") and ".hc_head_" in name for name in actual_tensors):
        errors.append("不应出现 blk.*.hc_head_*；HC 输出只认 output_hc_*")
    return errors


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--spec", type=Path,
                        default=Path(__file__).with_name("student_qwen4_3b_a.json"))
    parser.add_argument("--gguf", type=Path, default=None)
    parser.add_argument("--gguf-py", type=Path, default=_DEFAULT_GGUF_PY)
    args = parser.parse_args()

    spec = json.loads(args.spec.read_text(encoding="utf-8"))
    errors = _check_spec(spec)
    if args.gguf is not None:
        errors += _check_gguf(spec, args.gguf, args.gguf_py)

    tensors = _expected_tensors(spec)
    print(f"spec={args.spec}")
    print(f"layers={spec['student']['layer_count']} tensors={len(tensors)} "
          f"expert={spec['student']['ffn']['expert_count']}x{spec['student']['ffn']['expert_ffn_length']}")
    if errors:
        print("FAIL")
        for error in errors:
            print("  -", error)
        return 1
    print("PASS")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
