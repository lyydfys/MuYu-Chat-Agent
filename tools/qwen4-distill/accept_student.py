#!/usr/bin/env python3
"""S1/S2 验收：结构校验 → 加载 smoke → 真实激活捕获 → 30 题门禁。

用法：
  python accept_student.py --student student.gguf \
      --capture-tool <llama-eval-callback.exe> --gate-script <pc_full30.py> \
      --out accept_report.json

每一步都可单独跳过（--skip-*），失败会写进报告并返回非 0。
"""

from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
from pathlib import Path

DEFAULT_SPEC = Path(__file__).with_name("student_qwen4_3b_a.json")
DEFAULT_VALIDATOR = Path(__file__).with_name("validate_student_spec.py")
DEFAULT_PROMPT = "The capital of France is"


def _run(cmd: list[str], env: dict | None = None) -> tuple[int, str]:
    proc = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8",
                          errors="replace", env=env)
    return proc.returncode, (proc.stdout or "") + (proc.stderr or "")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--student", required=True, type=Path)
    parser.add_argument("--spec", type=Path, default=DEFAULT_SPEC)
    parser.add_argument("--validator", type=Path, default=DEFAULT_VALIDATOR)
    parser.add_argument("--capture-tool", type=Path, default=None,
                        help="llama-eval-callback 可执行文件；不给则跳过加载 smoke")
    parser.add_argument("--capture-dir", type=Path, default=None)
    parser.add_argument("--gate-script", type=Path, default=None,
                        help="30 题门禁脚本（本地资产，不随仓库分发）")
    parser.add_argument("--gate-port", type=int, default=8099)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--skip-validate", action="store_true")
    parser.add_argument("--skip-smoke", action="store_true")
    parser.add_argument("--skip-gate", action="store_true")
    args = parser.parse_args()

    report: dict = {"student": str(args.student), "steps": {}}

    if not args.skip_validate:
        code, output = _run([sys.executable, str(args.validator),
                             "--spec", str(args.spec), "--gguf", str(args.student)])
        report["steps"]["validate"] = {
            "ok": code == 0,
            "detail": output.strip().splitlines()[-3:],
        }

    if not args.skip_smoke and args.capture_tool is not None:
        capture_dir = args.capture_dir or (args.student.parent / "accept-capture")
        capture_dir.mkdir(parents=True, exist_ok=True)
        env = dict(os.environ, QWEN4_CAPTURE_DIR=str(capture_dir))
        code, output = _run([
            str(args.capture_tool), "-m", str(args.student),
            "-p", DEFAULT_PROMPT, "-c", "128", "-ub", "128", "-ngl", "0", "-t", "8",
        ], env=env)
        layers = sorted({int(m.group(1)) for p in capture_dir.glob("ffn_in-*.json")
                         if (m := re.search(r"ffn_in-(\d+)", p.name))})
        report["steps"]["smoke"] = {
            "ok": code == 0 and len(layers) > 0,
            "layers_captured": len(layers),
            "detail": output.strip().splitlines()[-3:],
        }

    if not args.skip_gate and args.gate_script is not None:
        gate_out = args.out.with_suffix(".gate.jsonl")
        code, output = _run([sys.executable, str(args.gate_script), str(args.student),
                             str(args.gate_port), str(gate_out)])
        match = re.search(r"SCORE=([0-9.]+)/([0-9]+)", output)
        report["steps"]["gate"] = {
            "ok": code == 0 and match is not None,
            "score": float(match.group(1)) if match else None,
            "total": int(match.group(2)) if match else None,
            "detail": output.strip().splitlines()[-5:],
        }

    ok = all(step.get("ok", False) for step in report["steps"].values()) if report["steps"] else False
    report["ok"] = ok
    args.out.parent.mkdir(parents=True, exist_ok=True)
    args.out.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
