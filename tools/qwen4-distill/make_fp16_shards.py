#!/usr/bin/env python3
"""把学生 GGUF 的 40 层主干预反量化成按层 fp16 分片，供 KL 训练免去每步反量化。

产物：<out-dir>/blk_XX.pt，内容是 {张量名: fp16 tensor}，用 torch.load(mmap=True) 读取，
页面按需加载，不需要整层常驻内存。

用法：
  python make_fp16_shards.py --gguf student.gguf --out-dir D:\\qwen4-work\\fp16
"""

from __future__ import annotations

import argparse
import time
from pathlib import Path

import torch

import qwen4exp_torch as qt


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gguf", required=True, type=Path)
    parser.add_argument("--out-dir", required=True, type=Path)
    parser.add_argument("--layers", default="0-39")
    args = parser.parse_args()

    args.out_dir.mkdir(parents=True, exist_ok=True)
    store = qt.Store(args.gguf)
    layers = []
    for part in args.layers.split(","):
        if "-" in part:
            start, end = part.split("-")
            layers.extend(range(int(start), int(end) + 1))
        elif part.strip():
            layers.append(int(part))

    total = 0
    for il in layers:
        prefix = f"blk.{il}."
        names = [n for n in store.index if n.startswith(prefix)]
        payload = {}
        for name in names:
            payload[name] = store.get(name, dtype=torch.float16).contiguous()
        path = args.out_dir / f"blk_{il:02d}.pt"
        torch.save(payload, path)
        size = sum(t.numel() * t.element_size() for t in payload.values())
        total += size
        del payload
        print(f"layer {il:02d}: {len(names)} 张量  {size / 2**20:.1f} MB", flush=True)
    print(f"完成 {len(layers)} 层，共 {total / 2**30:.2f} GB")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
