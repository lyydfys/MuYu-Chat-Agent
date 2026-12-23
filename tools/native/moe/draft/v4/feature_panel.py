"""Freeze and collect a separate bilingual panel for measuring feature transfer."""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import importlib
from pathlib import Path
import struct
import subprocess
import sys

from audit_prompts import audit, find_matches, paired, verify_holdout, V3
from capture_teacher import ROOT, TARGET_FILES, digest, mixed_teacher
from compare_v4_p2 import check_build
from pair_data import MODES, load, read_pair
from verify_target import validate_receipt

sys.path.insert(0, str(V3 / "training"))
from trace_validation import validate

PANEL = (
    ("zh_svg", "制作一个可以独立打开的 HTML，内联 SVG 画一座天文钟，三根指针按各自速率转动，整点时有小鸟探出。只给完整代码。"),
    ("en_code", "Implement a Rust parser for guitar tablature bars with dotted durations and tied notes. Include errors carrying the bar index and unit tests."),
    ("en_svg", "Animate an overhead view of an automatic loom weaving a plaid scarf in inline SVG. Supply a standalone HTML document with a slider for the shuttle speed."),
    ("zh_code", "用 Python 实现一个温室灌溉系统的排程函数，水泵之间有互斥关系，每个水泵有一个最短连续运行时间。附两组可执行测试和分析。"),
    ("en_svg", "Produce a complete HTML document with SVG motion. Animate a firefly tracing a cursive word with a fading dotted trail and a switch to hide the guide."),
    ("zh_code", "写一个 TypeScript 函数，将外卖订单按配送地址归并并计算各人的满减分摊。每笔款都要准确到分。给出实现与测试。"),
    ("zh_svg", "写出完整单页 HTML，使用 SVG 展示磁铁接近装有铁粉的透明盒时铁粉的运动过程，提供拖动磁铁和复位功能。"),
    ("en_code", "Build a Kotlin classifier for the phases of a high jump from timestamped height and force readings. Show a sample sequence and runnable checks for noisy signals."),
    ("zh_code", "用 C++ 实现一个国际象棋棋谱的坐标转换器，读取棋盘朝向，将鼠标像素坐标转换成格子名称。处理边缘、留白和翻转，附断言。"),
    ("en_svg", "Create an animated SVG inside a self-contained HTML page showing a grandfather clock escapement. Synchronize the rocking anchor and advancing gear teeth."),
    ("zh_svg", "用内联 SVG 做一个老式唱片机落针、播放、抬针的动画，唱盘持续旋转，唱臂缓慢内移。输出含播放按钮的完整 HTML。"),
    ("en_code", "Write Python to align two drum performances from ordered beat timestamps, allowing an occasional missing or extra beat. Give the algorithm, implementation and tests."),
    ("en_code", "Implement a small C++ compiler that emits stack instructions for a calculator with parentheses and unary minus. Include a step-by-step trace and error cases."),
    ("zh_svg", "请直接生成可运行的 HTML，内嵌 SVG 绘制一只变色龙从树枝上伸舌捕捉飞虫的循环动画，要求眼球跟随飞虫移动。"),
    ("en_svg", "Draw a rotating optical illusion of nested broken rings that appear to breathe. Use animated inline SVG with a reverse switch in one HTML file."),
    ("zh_code", "用 Kotlin 写一个工具，读取一组书法练习的落笔与抬笔时间，合并误触并统计每个字的笔画数，提供样例和可运行测试。"),
)
LIMIT = 256
SEEDS = [4101, 4102, 4103]


def utc():
    return datetime.now(timezone.utc).isoformat()


def guard(questions):
    """Reject duplicates against all recorded partitions, including masked examples."""
    if len(questions) != 16 or any([f for f, _ in questions].count(family) != 4
                                   for family in ("zh_svg", "zh_code", "en_svg", "en_code")):
        raise ValueError("panel is unbalanced")
    prior = {}
    for split, rows in load(ROOT / "prompts.json")["splits"].items():
        for i, row in enumerate(rows):
            prior[f"v4-{split}-{i}"] = row["prompt"]
    for name in ("wave2", "wave3", "wave4", "wave4_blind"):
        module = importlib.import_module("prompts_" + name)
        for split in ("TRAIN", "DEV", "BLIND"):
            for i, prompt in enumerate(getattr(module, split, [])):
                prior[f"{name}-{split}-{i}"] = prompt
    for i, prompt in enumerate(verify_holdout(ROOT / "holdout")["prompts"]):
        prior[f"final-{i}"] = prompt
    for i, (_, prompt) in enumerate(questions):
        if not 0 < len(prompt.encode()) <= 8192 or "<|" in prompt:
            raise ValueError("invalid text")
        matches = find_matches({str(i): prompt}, prior)
        if matches:
            raise ValueError(f"overlapping topics {matches}")
        prior[f"panel-{i}"] = prompt


def fixture():
    result = bytearray(struct.pack("<i", len(PANEL)))
    for _, prompt in PANEL:
        raw = prompt.encode()
        result.extend(struct.pack("<i", len(raw)))
        result.extend(raw)
    return bytes(result)


def inputs(host, mixed):
    identity = validate_receipt(ROOT / "verified-target.json")
    cohort = audit()
    guard(PANEL)
    binaries = (check_build(host.resolve(), "teacher_v4.exe"), mixed_teacher(mixed.resolve()))
    return dict(format="MCA-V4-PANEL-01", prompts=[list(p) for p in PANEL], limit=LIMIT, seeds=SEEDS,
                sampling=paired.SAMPLING, sources={mode: paired.file_info(exe) for mode, exe in zip(MODES, binaries)},
                audit=cohort, target=identity, host=digest(host), mixed=digest(mixed),
                source=digest(Path(__file__)), purpose="independent paired replay after dev checkpoint selection",
                primary="mean of task differences for deployed top64, averaged across seeds before bootstrap",
                secondary="full-support delivery, first token survival, per-language and per-task-type diagnostics")


def freeze(folder, host, mixed):
    doc = inputs(host, mixed)
    folder.mkdir(exist_ok=False, parents=True)
    path = folder / "panel.bin"
    path.write_bytes(fixture())
    doc.update(created=utc(), binary=digest(path))
    paired.write_new_json(folder / "panel.json", doc)
    print("frozen", digest(folder / "panel.json"))


def verify_panel(folder, host, mixed):
    doc = load(folder / "panel.json")
    expected = inputs(host, mixed)
    path = folder / "panel.bin"
    if (path.read_bytes() != fixture() or doc != dict(expected, created=doc["created"], binary=digest(path))):
        raise ValueError("panel or teacher drift")
    return doc


def check_traces(folder, doc):
    lengths, files, paths = [], {}, []
    for mode in MODES:
        traces = [folder / f"{mode}.{ext}" for ext in ("bin", "out", "err")]
        paths.append(traces[0])
        lengths.append(validate(traces[0], len(PANEL), LIMIT, traces[1]))
        marker = [s for s in traces[2].read_bytes().splitlines() if s.startswith(b"MCA_V4_FEATURES=")]
        if marker != ([b"MCA_V4_FEATURES=attn_mix"] if mode == "attn_mix" else []):
            raise ValueError("capture source drift")
        files[mode] = {path.name: digest(path) for path in traces}
    if lengths[0] != lengths[1] or min(lengths[0]) < 2:
        raise ValueError("different continuations")
    return dict(inputs=digest(folder / "panel.json"), files=files, lengths=lengths[0],
                sources=doc["sources"], match=read_pair(*paths, lengths[0], set(range(len(PANEL)))))


def capture(folder, host, mixed):
    doc = verify_panel(folder, host, mixed)
    for mode in MODES:
        trace, out, err = (folder / f"{mode}.{ext}" for ext in ("bin", "out", "err"))
        if trace.exists():
            validate(trace, len(PANEL), LIMIT, out)
            if load(folder / f"{mode}.json") != stamp(folder, (trace, out, err), mode):
                raise ValueError("partial or modified capture")
            continue
        print("start", mode, utc(), flush=True)
        cmd = [doc["sources"][mode]["path"], TARGET_FILES[0]["path"], str(folder / "panel.bin"),
               str(trace), str(LIMIT), "0", str(len(PANEL)), str(LIMIT)]
        with out.open("xb") as stdout, err.open("xb") as stderr:
            subprocess.run(cmd, check=True, stdout=stdout, stderr=stderr, timeout=10800)
        validate(trace, len(PANEL), LIMIT, out)
        paired.write_new_json(folder / f"{mode}.json", stamp(folder, (trace, out, err), mode))
    result = check_traces(folder, verify_panel(folder, host, mixed))
    paired.write_new_json(folder / "traces.json", result)
    print("verified", result["match"], flush=True)


def stamp(folder, paths, mode):
    return dict(panel=digest(folder / "panel.json"), mode=mode, files={p.name: digest(p) for p in paths})


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("operation", choices=["freeze", "capture"])
    p.add_argument("--folder", type=Path, required=True)
    p.add_argument("--host", type=Path, required=True)
    p.add_argument("--mixed", type=Path, required=True)
    args = p.parse_args()
    (freeze if args.operation == "freeze" else capture)(args.folder, args.host, args.mixed)
