#!/usr/bin/env python3
"""qwen4exp 学生（dense FFN）的可微 PyTorch 前向。

用途：
  1. 与 llama.cpp 的逐节点 sum 做奇偶校验（`--compare`），确认移植的是同一个模型；
  2. 为 logits KL 蒸馏提供可微前向（主干冻结、只训指定层的 FFN）。

实现依据 fork 的 `src/models/qwen4exp.cpp`：
  - HC：逐流 RMSNorm → down+inject 合并 matmul（整体乘 1/hc）→ silu → up → sigmoid 门控后按流取均值；
    combine 侧用 2*sigmoid(inject) 广播到 4 条残差流；
  - QSA 层：q|gate 按头交错、q/k 逐头 RMSNorm、前 64 维 RoPE(θ=1e7)、因果 softmax、sigmoid 门控输出；
    序列不超过 indexer 预算（2048）时选择掩码等于普通因果掩码，indexer 权重不进入输出路径；
  - 线性层（SSM）：qkvz 12288 → 深度卷积(k=4, 因果) → silu → q/k 逐头 L2 → gated delta rule
    → RMSNormGated(z) → ssm_out；
  - FFN：单专家 top-1（softmax(1)=1）+ shared expert 的 sigmoid 门控。

内存策略：层权重按需反量化（fp32），embedding/output 行块流式，避免整表常驻。

奇偶校验现状（学生 GGUF，prompt "The capital of France is"）：
  - model.input_embed、hc_norm 与 llama.cpp 一致（相对误差 <1e-6）；
  - Q8_0 权重路径 matmul 一致（<1e-4）；
  - Q4_K 权重路径（hc_attn_up 等）仍有约 1.4% 相对误差，未解决，先不用于训练。
"""

from __future__ import annotations

import argparse
import math
import sys
from pathlib import Path

import numpy as np
import torch

_DEFAULT_GGUF_PY = Path(__file__).resolve().parents[2] / "third_party" / "llama.cpp" / "gguf-py"

EMBD = 2048
HC = 4
HC_DIM = HC * EMBD
HC_LR = 256
N_HEAD = 16
N_HEAD_KV = 2
HEAD_DIM = 256
N_K_HEAD = 16
N_V_HEAD = 32
SSM_STATE = 128
N_FF = 4096
SHARED_FF = 512
ROPE_NROT = 64
ROPE_BASE = 1e7
EPS = 1e-6
QSA_LAYERS = {3, 7, 11, 15, 19, 23, 27, 31, 35, 39}


class Store:
    """按需反量化的 GGUF 权重读取器（大表流式，小表整块）。"""

    def __init__(self, path: Path, gguf_py: Path = _DEFAULT_GGUF_PY):
        sys.path.insert(0, str(gguf_py))
        from gguf import GGUFReader, quants  # noqa: WPS433

        self.quants = quants
        self.reader = GGUFReader(str(path))
        self.index = {t.name: t for t in self.reader.tensors}
        self._file = open(path, "rb")

    def np_shape(self, name: str) -> tuple[int, ...]:
        return tuple(int(v) for v in self.index[name].shape)[::-1]

    def _dequant(self, name: str, start: int = 0, count: int | None = None) -> np.ndarray:
        tensor = self.index[name]
        shape = self.np_shape(name)
        count = shape[0] if count is None else count
        row_bytes = int(tensor.n_bytes) // shape[0]
        self._file.seek(int(tensor.data_offset) + start * row_bytes)
        raw = np.frombuffer(self._file.read(row_bytes * count), dtype=np.uint8).reshape(count, row_bytes)
        values = self.quants.dequantize(raw, tensor.tensor_type)
        return values.reshape(count, *shape[1:])

    def get(self, name: str, dtype=torch.float32) -> torch.Tensor:
        return torch.from_numpy(np.ascontiguousarray(self._dequant(name))).to(dtype)

    def gather_rows(self, name: str, ids: np.ndarray, dtype=torch.float32) -> torch.Tensor:
        uniq, inverse = np.unique(ids, return_inverse=True)
        rows = self._dequant(name, int(uniq[0]), int(uniq[-1] - uniq[0] + 1))[uniq - uniq[0]]
        return torch.from_numpy(np.ascontiguousarray(rows[inverse])).to(dtype)

    def matmul_rows(self, name: str, x: torch.Tensor, chunk: int = 16384, dtype=torch.float32) -> torch.Tensor:
        """x: (n_in, T) → (n_vocab, T)，按行块流式反量化。"""
        total = self.np_shape(name)[0]
        out = torch.empty(total, x.shape[1], dtype=dtype)
        for start in range(0, total, chunk):
            count = min(chunk, total - start)
            weight = torch.from_numpy(np.ascontiguousarray(self._dequant(name, start, count))).to(dtype)
            out[start:start + count] = weight @ x
        return out


def rms_norm(x: torch.Tensor, weight: torch.Tensor, eps: float = EPS) -> torch.Tensor:
    return x * torch.rsqrt(x.pow(2).mean(dim=-1, keepdim=True) + eps) * weight


def silu(x: torch.Tensor) -> torch.Tensor:
    return x * torch.sigmoid(x)


def softplus(x: torch.Tensor) -> torch.Tensor:
    return torch.log1p(torch.exp(-x.abs())) + torch.clamp(x, min=0)


def rope_partial(x: torch.Tensor, positions: torch.Tensor, n_rot: int = ROPE_NROT,
                 base: float = ROPE_BASE) -> torch.Tensor:
    """x: (T, heads, head_dim)；只旋转前 n_rot 维，交错配对（llama.cpp 的权重布局）。"""
    tokens, heads, _ = x.shape
    half = n_rot // 2
    inv_freq = base ** (-torch.arange(0, half, dtype=torch.float32, device=x.device) / half)
    angles = positions.float()[:, None] * inv_freq[None, :]
    cos = angles.cos()[:, None, :].to(x.dtype)
    sin = angles.sin()[:, None, :].to(x.dtype)
    pair = x[..., :n_rot].reshape(tokens, heads, half, 2)
    even, odd = pair[..., 0], pair[..., 1]
    rotated = torch.stack([even * cos - odd * sin, even * sin + odd * cos], dim=-1)
    return torch.cat([rotated.reshape(tokens, heads, n_rot), x[..., n_rot:]], dim=-1)


class Qwen4Exp(torch.nn.Module):
    def __init__(self, gguf_path: Path, store: Store | None = None, device: str = "cpu",
                 dtype=torch.float32):
        super().__init__()
        self.store = store or Store(gguf_path)
        self.device = device
        self.dtype = dtype
        self._cache: dict[str, torch.Tensor] = {}

    def w(self, name: str) -> torch.Tensor:
        tensor = self._cache.get(name)
        if tensor is None:
            tensor = self.store.get(name, dtype=self.dtype).to(self.device)
            self._cache[name] = tensor
        return tensor

    def release_layer(self, il: int) -> None:
        prefix = f"blk.{il}."
        for key in [k for k in self._cache if k.startswith(prefix)]:
            del self._cache[key]

    # ---- HC ----
    def _hc_mix(self, res_hc: torch.Tensor, w_norm: str, w_up: str, w_down_inject: str,
                debug: dict | None = None, tag: str = "") -> tuple[torch.Tensor, torch.Tensor]:
        """res_hc: (HC, T, EMBD) → mixed (T, EMBD), inject (T, HC)。"""
        hc, tokens, embd = res_hc.shape
        xn = res_hc * torch.rsqrt(res_hc.pow(2).mean(dim=-1, keepdim=True) + EPS)
        xn = xn * self.w(w_norm).reshape(hc, embd)[:, None, :]
        xn_flat = xn.permute(0, 2, 1).reshape(hc * embd, tokens)
        if debug is not None and tag:
            debug[f"hc_norm-{tag}"] = float(xn_flat.sum())
        lo_inject = self.w(w_down_inject) @ xn_flat * (1.0 / hc)  # (HC_LR + HC, T)
        inject = lo_inject[HC_LR:].transpose(0, 1)
        gate_raw = self.w(w_up) @ silu(lo_inject[:HC_LR])
        if debug is not None and tag:
            debug[f"hc_gate-{tag}"] = float(gate_raw.sum())
        gate = gate_raw.reshape(hc, embd, tokens).permute(2, 1, 0)
        mixed = (xn.permute(1, 2, 0) * torch.sigmoid(gate)).mean(dim=2)
        return mixed, inject

    def _hc_mix_plain(self, res_hc: torch.Tensor, w_norm: str, w_down: str, w_up: str) -> torch.Tensor:
        hc, tokens, embd = res_hc.shape
        xn = res_hc * torch.rsqrt(res_hc.pow(2).mean(dim=-1, keepdim=True) + EPS)
        xn = xn * self.w(w_norm).reshape(hc, embd)[:, None, :]
        lo = self.w(w_down) @ xn.permute(0, 2, 1).reshape(hc * embd, tokens) * (1.0 / hc)
        gate = (self.w(w_up) @ silu(lo)).reshape(hc, embd, tokens).permute(2, 1, 0)
        return (xn.permute(1, 2, 0) * torch.sigmoid(gate)).mean(dim=2)

    def hc_combine(self, res_hc: torch.Tensor, block_out: torch.Tensor, inject: torch.Tensor) -> torch.Tensor:
        weight = 2.0 * torch.sigmoid(inject).transpose(0, 1)[:, :, None]  # (HC, T, 1)
        return res_hc + block_out[None, :, :] * weight

    # ---- SSM（线性注意力）层 ----
    def ssm_attention(self, x: torch.Tensor, il: int, debug: dict | None = None) -> torch.Tensor:
        prefix = f"blk.{il}."
        tokens = x.shape[0]
        x = x.to(self.w(prefix + "attn_qkv_gate.weight").dtype)
        qkvz = (self.w(prefix + "attn_qkv_gate.weight") @ x.T).T
        if debug is not None:
            debug[f"linear_attn_qkvz-{il}"] = float(qkvz.sum())
        split_qkv = N_K_HEAD * SSM_STATE * 2
        q_raw = qkvz[:, :split_qkv // 2]
        k_raw = qkvz[:, split_qkv // 2:split_qkv]
        v_raw = qkvz[:, split_qkv:split_qkv + N_V_HEAD * SSM_STATE]
        z = qkvz[:, split_qkv + N_V_HEAD * SSM_STATE:]

        conv_in = torch.cat([q_raw, k_raw, v_raw], dim=1)  # (T, 8192)
        conv_w = self.w(prefix + "ssm_conv1d.weight")  # (8192, 4)
        padded = torch.cat([torch.zeros(3, conv_in.shape[1], device=conv_in.device, dtype=conv_in.dtype), conv_in], dim=0)
        conv_out = torch.zeros_like(conv_in)
        for j in range(4):
            conv_out += padded[j:j + tokens] * conv_w[:, j]
        if debug is not None:
            debug[f"conv_output_raw-{il}"] = float(conv_out.sum())
        conv_out = silu(conv_out)

        q = conv_out[:, :split_qkv // 2].reshape(tokens, N_K_HEAD, SSM_STATE)
        k = conv_out[:, split_qkv // 2:split_qkv].reshape(tokens, N_K_HEAD, SSM_STATE)
        v = conv_out[:, split_qkv:].reshape(tokens, N_V_HEAD, SSM_STATE)
        # build_gdn_l2_norm: rms_norm(x, eps/n) * 1/sqrt(n)
        q = rms_norm(q, torch.ones(SSM_STATE, device=q.device), EPS / SSM_STATE) * (1.0 / math.sqrt(SSM_STATE))
        k = rms_norm(k, torch.ones(SSM_STATE, device=k.device), EPS / SSM_STATE) * (1.0 / math.sqrt(SSM_STATE))
        if debug is not None:
            debug[f"q_conv_predelta-{il}"] = float(q.sum())

        ba = (self.w(prefix + "ssm_beta_alpha.weight") @ x.T).T
        if debug is not None:
            debug[f"beta_alpha-{il}"] = float(ba.sum())
        beta = torch.sigmoid(ba[:, :N_V_HEAD])
        alpha = softplus(ba[:, N_V_HEAD:] + self.w(prefix + "ssm_dt.bias"))
        decay_gate = alpha * self.w(prefix + "ssm_a")  # 负值
        if debug is not None:
            debug[f"gate-{il}"] = float(decay_gate.sum())

        # 状态按 ggml 的转置布局存 M[j][i] = S[i][j]（j 为 v 维、i 为 k 维）
        states = torch.zeros(N_V_HEAD, SSM_STATE, SSM_STATE, device=x.device, dtype=x.dtype)
        # 统一到状态的精度，避免 fp16 主干与 fp32 标量混算时被提升
        decay_gate = decay_gate.to(states.dtype)
        beta = beta.to(states.dtype)
        q, k, v = q.to(states.dtype), k.to(states.dtype), v.to(states.dtype)
        outs = []
        scale = 1.0 / math.sqrt(SSM_STATE)
        head_idx = torch.arange(N_V_HEAD, device=x.device) % N_K_HEAD  # v head h 用 q/k head h % n_k_head
        for t in range(tokens):
            states = states * torch.exp(decay_gate[t])[:, None, None]
            k_sel = k[t][head_idx]
            q_sel = q[t][head_idx]
            pred = (states @ k_sel[:, :, None]).squeeze(-1)  # (32, 128)
            delta = (v[t] - pred) * beta[t][:, None]
            states = states + delta[:, :, None] * k_sel[:, None, :]
            outs.append((states @ q_sel[:, :, None]).squeeze(-1) * scale)
        out = torch.stack(outs, dim=0)  # (T, 32, 128)
        if debug is not None:
            debug[f"attn_output_dn-{il}"] = float(out.sum())
        # build_norm_gated：RMSNorm 之后乘 sigmoid(z)（不是 silu）
        normed = rms_norm(out, self.w(prefix + "ssm_norm.weight")) * torch.sigmoid(
            z.reshape(tokens, N_V_HEAD, SSM_STATE))
        flat = normed.reshape(tokens, N_V_HEAD * SSM_STATE)
        if debug is not None:
            debug[f"final_output-{il}"] = float(flat.sum())
        y = (self.w(prefix + "ssm_out.weight") @ flat.T).T
        if debug is not None:
            debug[f"linear_attn_out-{il}"] = float(y.sum())
        return y

    # ---- QSA（全注意力）层 ----
    def qsa_attention(self, x: torch.Tensor, il: int, positions: torch.Tensor,
                      debug: dict | None = None) -> torch.Tensor:
        prefix = f"blk.{il}."
        tokens = x.shape[0]
        x = x.to(self.w(prefix + "attn_q.weight").dtype)
        q_full = (self.w(prefix + "attn_q.weight") @ x.T).T.reshape(tokens, N_HEAD, HEAD_DIM * 2)
        q = rms_norm(q_full[..., :HEAD_DIM], self.w(prefix + "attn_q_norm.weight"))
        gate = q_full[..., HEAD_DIM:]
        k = (self.w(prefix + "attn_k.weight") @ x.T).T.reshape(tokens, N_HEAD_KV, HEAD_DIM)
        v = (self.w(prefix + "attn_v.weight") @ x.T).T.reshape(tokens, N_HEAD_KV, HEAD_DIM)
        k = rms_norm(k, self.w(prefix + "attn_k_norm.weight"))
        q = rope_partial(q, positions)
        k = rope_partial(k, positions)
        repeat = N_HEAD // N_HEAD_KV
        qx = q.permute(1, 0, 2)
        kx = k.repeat_interleave(repeat, dim=1).permute(1, 0, 2)
        vx = v.repeat_interleave(repeat, dim=1).permute(1, 0, 2)
        scores = qx @ kx.transpose(1, 2) * (1.0 / math.sqrt(HEAD_DIM))
        mask = torch.triu(torch.ones(tokens, tokens, dtype=torch.bool, device=qx.device), diagonal=1)
        probs = scores.masked_fill(mask, float("-inf")).softmax(dim=-1)
        attn = (probs.to(vx.dtype) @ vx) * torch.sigmoid(gate.permute(1, 0, 2)).to(vx.dtype)
        flat = attn.permute(1, 0, 2).reshape(tokens, N_HEAD * HEAD_DIM)
        y = (self.w(prefix + "attn_output.weight") @ flat.T).T
        if debug is not None:
            debug[f"attn_output-{il}"] = float(y.sum())
        return y

    # ---- FFN ----
    def ffn(self, x: torch.Tensor, il: int, debug: dict | None = None) -> torch.Tensor:
        prefix = f"blk.{il}."
        x = x.to(self.w(prefix + "ffn_gate_exps.weight").dtype)
        gate_exps = self.w(prefix + "ffn_gate_exps.weight")[0]
        up_exps = self.w(prefix + "ffn_up_exps.weight")[0]
        down_exps = self.w(prefix + "ffn_down_exps.weight")[0]
        hidden = silu(x @ gate_exps.T) * (x @ up_exps.T)
        moe = hidden @ down_exps.T
        shexp_gate = torch.sigmoid(x @ self.w(prefix + "ffn_gate_inp_shexp.weight"))
        s_hidden = silu(x @ self.w(prefix + "ffn_gate_shexp.weight").T) * (
            x @ self.w(prefix + "ffn_up_shexp.weight").T)
        shared = (s_hidden @ self.w(prefix + "ffn_down_shexp.weight").T) * shexp_gate[:, None]
        out = moe + shared
        if debug is not None:
            debug[f"ffn_out-{il}"] = float(out.sum())
        return out

    # ---- 单层 ----
    def layer(self, res_hc: torch.Tensor, il: int, positions: torch.Tensor,
              debug: dict | None = None) -> torch.Tensor:
        prefix = f"blk.{il}."
        x, inject = self._hc_mix(res_hc, prefix + "hc_attn_norm.weight", prefix + "hc_attn_up.weight",
                                 prefix + "hc_attn_down_inject.weight", debug, f"{il}#1")
        if debug is not None:
            debug[f"hc_mixed-{il}"] = float(x.sum())
        attn = (self.qsa_attention(x, il, positions, debug) if il in QSA_LAYERS
                else self.ssm_attention(x, il, debug))
        res_hc = self.hc_combine(res_hc, attn, inject)

        x, inject = self._hc_mix(res_hc, prefix + "hc_ffn_norm.weight", prefix + "hc_ffn_up.weight",
                                 prefix + "hc_ffn_down_inject.weight", debug, f"{il}#2")
        if debug is not None:
            debug[f"ffn_in-{il}"] = float(x.sum())
        res_hc = self.hc_combine(res_hc, self.ffn(x, il, debug), inject)
        return res_hc

    # ---- 全模型 ----
    def forward(self, ids: np.ndarray, debug: dict | None = None, max_layers: int = 40) -> torch.Tensor:
        tokens = len(ids)
        positions = torch.arange(tokens)
        embd = self.store.gather_rows("token_embd.weight", ids, dtype=self.dtype)
        if debug is not None:
            debug["model.input_embed"] = float(embd.sum())
        res_hc = embd[:, None, :].repeat(1, HC, 1).permute(1, 0, 2).contiguous()
        for il in range(max_layers):
            res_hc = self.layer(res_hc, il, positions, debug)
            self.release_layer(il)
        head = self._hc_mix_plain(res_hc[:, -1:, :], "output_hc_norm.weight", "output_hc_down.weight",
                                  "output_hc_up.weight")
        if debug is not None:
            debug["result_norm"] = float(head.sum())
        logits = self.store.matmul_rows("output.weight", head.T, dtype=self.dtype).T
        if debug is not None:
            debug["result_output"] = float(logits.sum())
        return logits


def _parse_node_sums(path: Path) -> dict[str, list[float]]:
    import re

    name_re = re.compile(r"common_debug_cb_eval:\s+(.+?)\s+=\s+\(")
    sum_re = re.compile(r"sum\s*=\s*(-?[\d.eE+]+)")
    sums: dict[str, list[float]] = {}
    current = None
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        match = name_re.search(line)
        if match:
            current = match.group(1).strip()
            continue
        value = sum_re.search(line)
        if value and current is not None:
            sums.setdefault(current, []).append(float(value.group(1)))
            current = None
    return sums


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gguf", required=True, type=Path)
    parser.add_argument("--tokens", default="760,6511,314,9338,369")
    parser.add_argument("--compare", type=Path, default=None, help="llama.cpp 逐节点 sum 日志")
    parser.add_argument("--max-layers", type=int, default=40)
    args = parser.parse_args()

    ids = np.asarray([int(v) for v in args.tokens.split(",")], dtype=np.int64)
    debug: dict = {}
    logits = Qwen4Exp(args.gguf).forward(ids, debug, args.max_layers)
    print("logits 形状:", tuple(logits.shape), "最后一 token 前 5 个:", [round(float(v), 4) for v in logits[-1, :5]])

    if args.compare is None:
        return 0
    sums = _parse_node_sums(args.compare)
    print(f"{'节点':22s} {'torch':>14s} {'llama':>14s} {'相对误差':>10s}")
    for key, value in debug.items():
        name, _, index = key.partition("#")
        values = sums.get(name)
        position = int(index) - 1 if index else 0
        reference = values[position] if values and len(values) > position else None
        rel = abs(value - reference) / max(abs(reference), 1e-9) if reference is not None else float("nan")
        ref_text = "无基准" if reference is None else f"{reference:.4f}"
        print(f"{key:22s} {value:14.4f} {ref_text:>14s} {rel:10.4f}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())







