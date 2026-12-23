"""Freeze disjoint prompts and capture Qwen4 HEXQ2K training sequences for sliding-window drafts."""
from __future__ import annotations

import argparse
import importlib
from pathlib import Path
import re

from radix_model import ROOT, HERE, TARGET_FILES, digest, read_json, save_json
from audit_prompts import find_matches, verify_holdout
from teacher_data import base, bind, capture, check_questions, identity, verify, PANEL
from trace_validation import validate

OUTPUT = ROOT.parent / "exp27-joint/radix"
CAP = 3328
# Fixtures are authored before measurement. Blind features and labels may only enter final scoring.
SEQUENCES = {
    "train": [
        ("svg", "制作一个可交互的单文件 HTML，用 SVG 呈现工厂灌装果汁：空瓶排成队，依次注液、旋紧瓶盖，再被机械臂放进木箱。添加暂停和复位，循环不能跳帧。"),
        ("page", "请实现一份茶园采摘日志应用的前端，用纯 HTML/CSS/JS 汇总不同地块的进度，支持表格排序、日期过滤和日历视图切换，带有示例记录，交付一份可以直接运行的网页。"),
        ("svg", "设计一个灯塔在暴雨中扫过海面的二维动画。远处是起伏的云，近处有泡沫和礁石。请用内嵌矢量图和 CSS 动画写成完整的 HTML 源码。"),
        ("code", "用 Python 标准库实现一个旅行箱装箱规划器。物品不可重叠，允许水平旋转，有易碎品和重心约束。说明启发式算法、写出完整实现并用多个小数据集做可重复的单元测试。"),
        ("svg", "Generate a single web document in plain HTML for a side view of a spring-loaded pinball machine. Illustrate the machine in SVG and animate launch, collisions, lights and scoring. Controls should work by touch."),
        ("svg", "我想用 SVG 讲解地铁站台自动门的运行流程。列车进站、门对齐、警示灯闪烁、乘客上下车、关门离站都要看得清楚。把动画和调速功能放进一个离线网页里。"),
        ("page", "写一份自包含的 HTML，做一个可编辑的会议室排班表。可拖动预约卡片，冲突时显示原因并撤销。内置一周示例数据、搜索框和多种视图，封装好脚本与样式。"),
        ("svg", "请写出完整的 HTML 和内嵌 SVG，描绘夕阳下农田里的自动喷灌装置。水流按抛物线分散成水滴，田垄渐渐变绿，远处的风车缓慢旋转，整个场景随时间变化。"),
    ],
    "dev": [
        ("svg", "写一页 HTML 展示玻璃温度计在不同环境下的变化。用 SVG 动画展示刻度、液柱、冰块融化和水蒸气，支持拖动温度滑块。页面要有完整可执行的代码。"),
        ("page", "用原生 JavaScript 编写一个离线交互式座位选区工具，房间由网格表示，有过道、讲台和柱子。支持鼠标框选、键盘移动、取消选择和导出结果。请给出一个 HTML 文件。"),
    ],
    "blind": [
        ("svg", "把清晨港口的一艘帆船驶离码头画成循环的 SVG 动画，升帆、旗帜飘动和尾流需要有层次。只返回一个可直接打开的网页文件。"),
        ("svg", "用一个独立的 HTML 展示会自动走子的围棋复盘，内联 SVG 绘棋盘与棋子，最后落子闪烁，提子时渐隐。页面有上一手、下一手、进度条、自动播放和重新开始。请提供完整源代码。"),
        ("page", "Create a polished web app for organizing a library of paint swatches. Allow side-by-side comparison, grouping, rearranging and importing local JSON. Include a small starter palette and output all HTML, CSS and JavaScript in one file."),
        ("code", "用 Kotlin 编写一个航班时刻转换器，把跨午夜和多时区的联程航班转换为本地行程单。需要拆段、校验最短转机时间、处理夏令时冲突，给出完整代码及覆盖边界的可执行测试。"),
        ("svg", "实现一段面包师在柜台上揉面、切面并把面团送进烤箱的动画。请用 HTML 加 SVG 画出人物、手臂和道具，动作连贯自然，有暂停和重播按钮，不依赖外部图片。"),
        ("svg", "Show how a lock on a canal moves a floating barge from a lower river to a higher river. Draw a cutaway in animated inline SVG. Include water waves, gates, labels and a manual scrubber in one fully offline HTML page."),
    ],
}
SAMPLING = dict(target_only=True, temperature=.6, top_p=.9, top_k=20, min_p=0., repeat=1.05,
                repeat_last_n=64, seed=42, ctx=16384, thinking=False, feature_source="attn_mix",
                layer_inputs=[20, 24, 28, 32, 36])


def entries():
    return {f"joint-{group}-{i:02d}": dict(group=group, category=category, text=text)
            for group, rows in SEQUENCES.items() for i, (category, text) in enumerate(rows)}


def prior_questions():
    prior = dict(check_questions())
    for split, rows in read_json(ROOT / "prompts.json")["splits"].items():
        prior.update({f"v4-{split}-{i}": row["prompt"] for i, row in enumerate(rows)})
    for name in ("wave2", "wave3", "wave4", "wave4_blind"):
        module = importlib.import_module("prompts_" + name)
        for group in ("TRAIN", "DEV", "BLIND"):
            prior.update({f"{name}-{group}-{i}": text for i, text in enumerate(getattr(module, group, []))})
    prior.update({f"panel-{i}": text for i, (_, text) in enumerate(PANEL)})
    prior.update({f"holdout-{i}": p for i, p in enumerate(verify_holdout(ROOT / "holdout")["prompts"])})
    return prior


def audit(rows, prior):
    seen = prior.copy()
    for name, row in rows.items():
        text = row["text"]
        if (not 0 < len(text.encode()) <= 8192 or name in seen or
                re.search(r"pelican|bicycl|tricycl|bike|cyclist|鹈鹕|自行车|单车|脚踏车|<\|", text, re.I)):
            raise ValueError(f"invalid or reserved topic {name}")
        matches = find_matches({name: text}, seen)
        if matches:
            raise ValueError(f"overlapping topics {matches}")
        seen[name] = text


def plan():
    rows = entries()
    prior = prior_questions()
    audit(rows, prior)
    _, build = identity()
    return dict(format="MCA-RADIX-JOINT-01", tasks=rows, limit=CAP, target=TARGET_FILES, sampling=SAMPLING,
                teacher=build, compared_with=len(prior), capture_code=digest(HERE / "teacher_data.py"),
                corpus_code=digest(Path(__file__)),
                primary="Equal task mean of paired delivery at widths 5 and 7. Held-out once after selection.")


def manifest(root):
    doc = read_json(root / "plan.json")
    if doc != plan():
        raise ValueError("frozen plan drift")
    return doc


def read_one(root, name, row):
    folder = root / "traces" / name
    receipt = read_json(folder / "receipt.json")
    if receipt["source"] != digest(HERE / "teacher_data.py"):
        raise ValueError("capture script changed")
    prefix, = verify(folder, {name: row["text"]}, CAP)
    trace = folder / "trace.bin"
    if receipt["lengths"] != validate(trace, 1, CAP, folder / "stdout.txt"):
        raise ValueError("invalid length")
    task, = base.read(trace, name)
    return task, bind(task, prefix), digest(folder / "receipt.json")


def collect(root, group):
    doc = manifest(root)
    for name, row in doc["tasks"].items():
        if group != "all" and group != row["group"]:
            continue
        if (root / "PAUSE").exists():
            print("stopping before", name, flush=True)
            return
        dest = root / "traces" / name
        if not dest.exists():
            capture(dest, {name: row["text"]}, CAP)
        task, _, sha = read_one(root, name, row)
        print(name, len(task.chosen), sha, flush=True)
        del task


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("command", choices=["freeze", "collect"])
    cli.add_argument("--root", type=Path, default=OUTPUT)
    cli.add_argument("--group", choices=[*SEQUENCES, "all"], default="all")
    args = cli.parse_args()
    if args.command == "freeze":
        info = plan()
        args.root.mkdir(parents=True, exist_ok=True)
        save_json(args.root / "plan.json", info)
        print("frozen", len(info["tasks"]), info["compared_with"], digest(args.root / "plan.json"))
    else:
        collect(args.root, args.group)
