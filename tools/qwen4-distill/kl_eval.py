#!/usr/bin/env python3
"""比较两份 llama.cpp `result_output` dump 的 KL：KL(teacher‖student) 与 top-1 一致率。

两份 dump 必须是同一段文本（同 token 数、同 vocab），由 llama-eval-callback 的
`QWEN4_CAPTURE_DIR` 逐 token 落盘。

用法：
  python kl_eval.py --teacher a/result_output_000.bin --student b/result_output_000.bin
"""

from __future__ import annotations

import argparse
import json
from pathlib import Path

import numpy as np


def _load(bin_path: Path) -> np.ndarray:
    meta = json.loads(bin_path.with_suffix(".json").read_text(encoding="utf-8"))
    vocab, tokens = int(meta["ne"][0]), int(meta["ne"][1])
    data = np.fromfile(bin_path, dtype=np.float32)
    if data.size != vocab * tokens:
        raise SystemExit(f"{bin_path} 大小不符：{data.size} != {vocab}×{tokens}")
    return data.reshape(tokens, vocab)


def _per_token_kl(teacher: np.ndarray, student: np.ndarray, chunk: int = 32768) -> np.ndarray:
    tokens, vocab = teacher.shape
    teacher_max = teacher.max(axis=1)
    student_max = student.max(axis=1)
    sum_t = np.zeros(tokens, dtype=np.float64)
    sum_s = np.zeros(tokens, dtype=np.float64)
    for start in range(0, vocab, chunk):
        sl = slice(start, start + chunk)
        sum_t += np.exp(teacher[:, sl] - teacher_max[:, None], dtype=np.float64).sum(1)
        sum_s += np.exp(student[:, sl] - student_max[:, None], dtype=np.float64).sum(1)
    lse_t = np.log(sum_t) + teacher_max
    lse_s = np.log(sum_s) + student_max
    kl = np.zeros(tokens, dtype=np.float64)
    for start in range(0, vocab, chunk):
        sl = slice(start, start + chunk)
        logp_t = teacher[:, sl] - lse_t[:, None]
        logp_s = student[:, sl] - lse_s[:, None]
        kl += (np.exp(logp_t) * (logp_t - logp_s)).sum(1)
    return kl


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--teacher", required=True, type=Path)
    parser.add_argument("--student", required=True, type=Path)
    args = parser.parse_args()

    teacher = _load(args.teacher)
    student = _load(args.student)
    if teacher.shape != student.shape:
        raise SystemExit(f"形状不一致：{teacher.shape} vs {student.shape}")

    kl = _per_token_kl(teacher, student)
    top_t = teacher.argmax(axis=1)
    top_s = student.argmax(axis=1)
    print(f"token 数={teacher.shape[0]}  vocab={teacher.shape[1]}")
    print(f"KL(teacher‖student): mean={kl.mean():.4f} median={np.median(kl):.4f} "
          f"p90={np.percentile(kl, 90):.4f}")
    print(f"top-1 一致率={float((top_t == top_s).mean()):.4f}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

