"""Original evaluation topics with no captured teacher answers."""
from __future__ import annotations

import hashlib
import json
import struct
from pathlib import Path

from capture_teacher import ROOT, digest

QUESTIONS = [
    ("zh_python", "用 Python 给天文馆排座位。座位按半圆分成若干排，每个家庭要相邻，尽量减少空隙，给出算法、代码和两个具体例子。"),
    ("en_svg", "Draw a self-contained inline SVG animation of a submarine adjusting its ballast. Show the surface, bubbles, and two gauges. Provide playable HTML with a depth control."),
    ("zh_reason", "仓库收到三堆外观相同的砝码，只有一堆每枚轻一克。只有一台数字秤，怎样称一次就识别出这堆？说明推理和称量方案。"),
    ("en_cpp", "Code a C++ contour tracer for a pixel art editor. Return closed rings around connected foreground regions, retaining holes, and include small exact examples."),
    ("en_reason", "A flat road takes 24 minutes to ride east in a tailwind and 36 minutes to return against the same wind. Derive the calm trip time assuming the wind adds a fixed speed. Discuss the assumption."),
    ("zh_svg", "请用单文件 HTML 和内联 SVG 展示一颗种子发芽、长出子叶的过程，提供时间轴拖动、重新生长按钮，直接给出可运行代码。"),
    ("en_python", "Implement a pure Python musical chord transposer that handles slash chords, enharmonic spellings and configurable capo positions. Supply executable examples for two keys."),
    ("zh_kotlin", "用 Kotlin 写一个数独提示器，依次应用唯一候选和宫内隐性单数规则，返回可读的推导步骤，配一段测试。"),
    ("zh_reason", "一列火车匀速穿过 360 米的隧道花了 30 秒，经过一个路标花了 12 秒。请用两种方法求车长和速度，并解释容易混淆的地方。"),
    ("en_svg", "Write standalone HTML using animated SVG to show the difference between a lunar and solar eclipse. Make shadow cones legible and include a toggle for the observer's location."),
    ("zh_sql", "为社区花园设计 SQLite 表，按季节分配种植床位，成员可在轮换期间交换位置。给出约束、样例数据和统计空余床位的查询。"),
    ("en_rust", "Write idiomatic Rust that computes legal moves in a Reversi position by scanning eight directions. Include flips, a pass case and explicit board coordinates in tests."),
    ("zh_svg", "制作一个独立 HTML 页面，用 SVG 演示横波经过两根不同粗细绳子的交界处时的反射与透射，提供单步、振幅和重置控制。"),
    ("en_reason", "A library replaces one ninth of its books each spring, chosen uniformly at random. Explain how to estimate how many original books remain after five years, and the assumptions behind the estimate."),
    ("zh_python", "写一个 Python 函数计算几幅照片的最佳竖向拼接位置，输入为二维灰度数组，利用接缝重叠区域评分，包含一个手工构造的示例。"),
    ("en_typescript", "Implement a TypeScript typesetter that aligns verse to a fixed number of beats with optional rests. Return both the chosen alignment and its penalty, with runnable unit tests."),
]


def freeze(dest: Path):
    if len(QUESTIONS) != 16 or len(set(t for _, t in QUESTIONS)) != 16:
        raise ValueError("unexpected test set")
    dest.mkdir(parents=True, exist_ok=False)
    binary = dest / "questions.bin"
    tasks = []
    with binary.open("xb") as f:
        f.write(struct.pack("<i", len(QUESTIONS)))
        for i, (family, question) in enumerate(QUESTIONS):
            raw = question.encode("utf-8")
            if not (0 < len(raw) <= 8192) or b"<|" in raw:
                raise ValueError("invalid test question")
            tasks.append(dict(index=i, prompt=question, family=family, sha256=hashlib.sha256(raw).hexdigest()))
            f.write(struct.pack("<i", len(raw)))
            f.write(raw)
    manifest = dict(format="MCA-V4-HELD-OUT-01", split="blind", tasks=tasks,
                    protocol=dict(width=5, limit=192, seed=42, task_bootstrap_resamples=10000,
                                  primary="delivery and full-task throughput, means and pooled higher, both lower CI bounds above 0",
                                  order="ABBA by halves", use="one final paired benchmark after dev-only selection"),
                    binary_sha256=digest(binary), source_sha256=digest(Path(__file__)))
    record = dest / "questions.json"
    record.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(digest(record), digest(binary))


if __name__ == "__main__":
    freeze(ROOT / "holdout")
