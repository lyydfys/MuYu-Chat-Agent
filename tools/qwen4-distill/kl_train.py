#!/usr/bin/env python3
"""S2 冒烟：用教师逐 token logits 做 KL 蒸馏（主干冻结、只训指定层的 dense FFN）。

思路：
  - 教师 logits 由 llama.cpp 捕获（`result_output` dump，逐 token）；
  - 学生前向用 `qwen4exp_torch`，主干权重按层从 GGUF 流式加载、fp16 常驻、用激活检查点
    在反传时重算，因此显存只需一层主干 + 被训 FFN 的参数与优化器状态；
  - 损失是逐 token 的 KL(teacher‖student)，温度 T 可调。

这是“链路可用”的冒烟，不是完整 S2：数据只有一篇语料、步数很少，用于确认
梯度能穿过 40 层主干落到 FFN 上、损失能下降。

用法：
  python kl_train.py --student student.gguf --teacher-logits result_output_000.bin \
      --tokens <ids.txt> --layers 13,17,22,30 --steps 20
"""

from __future__ import annotations

import argparse
import json
import time
from pathlib import Path

import numpy as np
import torch
import torch.nn.functional as F
from torch.utils.checkpoint import checkpoint

import qwen4exp_torch as qt


class KLStudent(torch.nn.Module):
    def __init__(self, gguf: Path, train_layers: list[int], device: str = "cuda",
                 args_dtype: str = "fp32", shard_dir: Path | None = None, init_npz: Path | None = None):
        super().__init__()
        weight_dtype = torch.float16 if args_dtype == "fp16" else torch.float32
        self.base = qt.Qwen4Exp(gguf, device=device, dtype=weight_dtype)
        self.device = device
        self.shard_dir = shard_dir
        self._shards: dict[int, dict] = {}
        self.train_layers = set(train_layers)
        self.ffn = torch.nn.ParameterDict()
        for il in train_layers:
            for name in ("ffn_gate_exps", "ffn_up_exps", "ffn_down_exps"):
                tensor = self.weight(f"blk.{il}.{name}.weight")
                if init_npz is not None:
                    path = init_npz / f"blk_{il:02d}.npz"
                    if path.is_file():
                        key = {"ffn_gate_exps": "gate", "ffn_up_exps": "up", "ffn_down_exps": "down"}[name]
                        saved = np.load(path)[key]
                        tensor = torch.from_numpy(np.ascontiguousarray(saved)).to(device, torch.float32)
                self.ffn[f"{il}_{name}"] = torch.nn.Parameter(tensor)
        # 主干权重优先走预反量化分片，省掉每步的 GGUF 反量化
        self.base.w = self.weight

    def weight(self, name: str) -> torch.Tensor:
        if self.shard_dir is not None and name.startswith("blk."):
            il = int(name.split(".")[1])
            payload = self._shards.get(il)
            if payload is None:
                payload = torch.load(self.shard_dir / f"blk_{il:02d}.pt", map_location="cpu", mmap=True)
                self._shards[il] = payload
            tensor = payload.get(name)
            if tensor is not None:
                return tensor.to(self.device, dtype=self.base.dtype)
        return self.base.store.get(name, dtype=self.base.dtype).to(self.device)

    def _ffn_trainable(self, x: torch.Tensor, il: int) -> torch.Tensor:
        gate = self.ffn[f"{il}_ffn_gate_exps"][0]
        up = self.ffn[f"{il}_ffn_up_exps"][0]
        down = self.ffn[f"{il}_ffn_down_exps"][0]
        hidden = qt.silu(x @ gate.T) * (x @ up.T)
        moe = hidden @ down.T
        shexp_gate = torch.sigmoid(x @ self.base.w(f"blk.{il}.ffn_gate_inp_shexp.weight").to(self.device))
        s_hidden = qt.silu(x @ self.base.w(f"blk.{il}.ffn_gate_shexp.weight").T.to(self.device)) * (
            x @ self.base.w(f"blk.{il}.ffn_up_shexp.weight").T.to(self.device))
        shared = (s_hidden @ self.base.w(f"blk.{il}.ffn_down_shexp.weight").T.to(self.device)) * shexp_gate[:, None]
        return moe + shared

    def _layer(self, res_hc: torch.Tensor, il: int, positions: torch.Tensor) -> torch.Tensor:
        base = self.base
        prefix = f"blk.{il}."
        w = lambda name: self.weight(prefix + name)
        norm_gamma = w("hc_attn_norm.weight").reshape(qt.HC, qt.EMBD)
        hc, tokens, embd = res_hc.shape
        xn = res_hc * torch.rsqrt(res_hc.pow(2).mean(dim=-1, keepdim=True) + qt.EPS) * norm_gamma[:, None, :]
        xn_flat = xn.permute(0, 2, 1).reshape(hc * embd, tokens)
        lo_inject = w("hc_attn_down_inject.weight") @ xn_flat * (1.0 / hc)
        inject = lo_inject[qt.HC_LR:].transpose(0, 1)
        gate_raw = w("hc_attn_up.weight") @ qt.silu(lo_inject[:qt.HC_LR])
        mixed = (xn.permute(1, 2, 0) * torch.sigmoid(
            gate_raw.reshape(hc, embd, tokens).permute(2, 1, 0))).mean(dim=2)
        attn = (base.qsa_attention(mixed, il, positions) if il in qt.QSA_LAYERS
                else base.ssm_attention(mixed, il))
        res_hc = res_hc + attn[None, :, :] * (2.0 * torch.sigmoid(inject).transpose(0, 1)[:, :, None])

        norm_gamma2 = w("hc_ffn_norm.weight").reshape(qt.HC, qt.EMBD)
        xn = res_hc * torch.rsqrt(res_hc.pow(2).mean(dim=-1, keepdim=True) + qt.EPS) * norm_gamma2[:, None, :]
        xn_flat = xn.permute(0, 2, 1).reshape(hc * embd, tokens)
        lo_inject = w("hc_ffn_down_inject.weight") @ xn_flat * (1.0 / hc)
        inject = lo_inject[qt.HC_LR:].transpose(0, 1)
        gate_raw = w("hc_ffn_up.weight") @ qt.silu(lo_inject[:qt.HC_LR])
        mixed = (xn.permute(1, 2, 0) * torch.sigmoid(
            gate_raw.reshape(hc, embd, tokens).permute(2, 1, 0))).mean(dim=2)
        out = self._ffn_trainable(mixed, il) if il in self.train_layers else base.ffn(mixed, il)
        res_hc = res_hc + out[None, :, :] * (2.0 * torch.sigmoid(inject).transpose(0, 1)[:, :, None])
        base.release_layer(il)
        return res_hc

    def forward(self, ids: np.ndarray) -> torch.Tensor:
        tokens = len(ids)
        positions = torch.arange(tokens, device=self.device)
        embd = self.base.store.gather_rows("token_embd.weight", ids, dtype=self.base.dtype).to(self.device)
        res_hc = embd[:, None, :].repeat(1, qt.HC, 1).permute(1, 0, 2).contiguous()
        first_train = min(self.train_layers) if self.train_layers else 0
        for il in range(40):
            if il < first_train:
                # 被训层之前的梯度用不到，跳过建图与重算，直接前向
                with torch.no_grad():
                    res_hc = self._layer(res_hc, il, positions)
            else:
                res_hc = checkpoint(self._layer, res_hc, il, positions, use_reentrant=False)
        head_norm = self.base.store.get("output_hc_norm.weight", dtype=self.base.dtype).to(self.device).reshape(qt.HC, qt.EMBD)
        xn = res_hc * torch.rsqrt(res_hc.pow(2).mean(dim=-1, keepdim=True) + qt.EPS) * head_norm[:, None, :]
        lo = self.base.store.get("output_hc_down.weight", dtype=self.base.dtype).to(self.device) @ xn.permute(0, 2, 1).reshape(
            qt.HC * qt.EMBD, tokens) * (1.0 / qt.HC)
        gate = self.base.store.get("output_hc_up.weight", dtype=self.base.dtype).to(self.device) @ qt.silu(lo)
        head = (xn.permute(1, 2, 0) * torch.sigmoid(
            gate.reshape(qt.HC, qt.EMBD, tokens).permute(2, 1, 0))).mean(dim=2)
        return self.base.store.matmul_rows("output.weight", head.T.cpu()).to(self.device).T


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--student", required=True, type=Path)
    parser.add_argument("--teacher-logits", required=True, type=Path)
    parser.add_argument("--ids", required=True, type=Path, help="token id，每行一个")
    parser.add_argument("--layers", default="13,17,22,30")
    parser.add_argument("--steps", type=int, default=20)
    parser.add_argument("--lr", type=float, default=1e-5)
    parser.add_argument("--temperature", type=float, default=1.0)
    parser.add_argument("--device", default="cuda")
    parser.add_argument("--weight-dtype", default="fp32", choices=("fp32", "fp16"))
    parser.add_argument("--shards", type=Path, default=None, help="预反量化 fp16 分层目录")
    parser.add_argument("--save-npz", type=Path, default=None, help="把训练后的层存成 s1_layerwise 同格式 npz")
    parser.add_argument("--init-npz", type=Path, default=None, help="从已有 npz 热启动可训层")
    args = parser.parse_args()

    ids = np.asarray([int(v) for v in args.ids.read_text(encoding="utf-8").split()], dtype=np.int64)
    tokens = len(ids)
    rows = json.loads(args.teacher_logits.with_suffix(".json").read_text(encoding="utf-8"))
    vocab = int(rows["ne"][0])
    teacher = torch.from_numpy(np.fromfile(args.teacher_logits, dtype=np.float32).reshape(tokens, vocab))
    teacher = teacher.cpu()  # 教师 logits 常驻 CPU，分块搬 GPU

    layers = [int(v) for v in args.layers.split(",") if v.strip()]
    model = KLStudent(args.student, layers, args.device, args.weight_dtype, args.shards, args.init_npz).to(args.device)
    optimizer = torch.optim.AdamW([p for p in model.ffn.parameters()], lr=args.lr, weight_decay=0.0)

    temp = args.temperature
    print(f"tokens={tokens} vocab={vocab} 训练层={layers} 可训参数="
          f"{sum(p.numel() for p in model.ffn.parameters()) / 1e6:.1f}M")
    history = []
    for step in range(1, args.steps + 1):
        started = time.time()
        logits = model(ids)
        student_logp = F.log_softmax(logits / temp, dim=-1)
        teacher_logp = F.log_softmax(teacher.to(args.device) / temp, dim=-1)
        kl = F.kl_div(student_logp, teacher_logp, log_target=True, reduction="batchmean") * (temp ** 2)
        optimizer.zero_grad(set_to_none=True)
        kl.backward()
        torch.nn.utils.clip_grad_norm_([p for p in model.ffn.parameters()], 1.0)
        optimizer.step()
        peak = torch.cuda.max_memory_allocated() / 2**30 if args.device == "cuda" else 0.0
        history.append(float(kl))
        print(f"step {step:3d}  KL={float(kl):.4f}  用时={time.time() - started:.1f}s  "
              f"显存峰值={peak:.2f} GB", flush=True)
        if args.device == "cuda":
            torch.cuda.empty_cache()

    if args.save_npz is not None:
        args.save_npz.mkdir(parents=True, exist_ok=True)
        for il in layers:
            np.savez(
                args.save_npz / f"blk_{il:02d}.npz",
                gate=model.ffn[f"{il}_ffn_gate_exps"].detach().cpu().numpy()[None].astype(np.float16),
                up=model.ffn[f"{il}_ffn_up_exps"].detach().cpu().numpy()[None].astype(np.float16),
                down=model.ffn[f"{il}_ffn_down_exps"].detach().cpu().numpy()[None].astype(np.float16),
                router=np.zeros((1, 2048), dtype=np.float32),
            )
        print(f"已保存 {len(layers)} 层 npz 到 {args.save_npz}")
    print(f"KL: 首步 {history[0]:.4f} → 末步 {history[-1]:.4f}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())











