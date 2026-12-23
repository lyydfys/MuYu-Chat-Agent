"""Build causal prompt histories and longer, disjoint target-only SVG traces."""
import argparse
import struct
import subprocess
from pathlib import Path

import numpy as np
import torch

from radix_model import (ROOT, RUNS, HERE, TARGET_FILES, POOL, POOL_SHA, read_json, save_json, digest,
                         require_hash, validate_receipt)
from dataset import base, selected_tasks
from trace_validation import validate
from build_cache import key
from audit_prompts import find_matches, verify_holdout
from feature_panel import PANEL

LONG = {
    "dev": [
        "编写离线网页，用矢量图形展示一朵蒲公英被风吹散，种子带着绒毛在空中摇曳，随后新芽破土而出。交付可运行的完整 HTML。",
        "只输出一个自包含 HTML 文档，用 SVG 做珊瑚礁里的章鱼变色并挥动触腕的二维循环动画。背景有缓慢游动的光斑。",
    ],
    "train": [
        "做一个单文件 HTML 动画，绘制一架水上飞机降落在湖面的全过程，用内嵌 SVG 呈现螺旋桨、倒影、浪花和远山。适配竖屏。",
        "我想要一只棕熊站在舞台上打鼓的卡通短片。把场景用 SVG 分层画好，双手握着鼓棒敲击，音符跟着节奏飘出去。请给完整网页源代码。",
        "用原生 HTML 和 SVG 画出自动包装生产线，纸盒经过折叠、贴标、封箱三个工位后离场，动画要能够循环。",
        "写一个手机上能运行的单页，演示老式蒸汽火车驶过拱桥的景象。侧视图，烟雾逐渐消散，连杆与轮子转动同步。用 SVG 和 CSS，不依赖网络。",
        "请用 HTML5 制作一个马戏团海狮顶球的二维动画。球、头部和尾鳍同步运动，背景有星星和幕布，图形全部用 SVG 手绘。只需完整代码。",
        "生成一份独立网页代码，内嵌矢量动画表现花店店员给花盆浇水。水珠沿弧线落下，花朵逐渐盛开，配色柔和。",
        "在 HTML 中用 SVG 实现一幅狐狸在雪地里追逐落叶的动态插画，需要连贯的跑步动作、飘雪和滚动的树林远景。",
        "制作一个纯前端的矢量动画，表现太空探测器展开太阳能帆板，随后飞过一颗有行星环的星球。带开始和暂停按钮。完整源码放到同一个 HTML 文件。",
    ],
}
CAP = 1856


def metadata():
    require_hash(POOL, POOL_SHA)
    manifest = read_json(POOL)
    source = ROOT / "prompts.json"
    require_hash(source, manifest["audit"]["prompts_sha256"])
    prompts = read_json(source)["splits"]
    questions = {}
    for group, length in (("dev", 4), ("train", 32)):
        for entry in manifest["splits"][group]["waves"]:
            for i in entry["include"]:
                label = f"{entry['name']}_{group}-{i:03d}"
                index = int(entry["name"].split("-")[1]) * length + i
                questions[label] = prompts[group][index]["prompt"]
    return questions


def tasks():
    require_hash(POOL, POOL_SHA)
    doc = read_json(POOL)
    groups = {}
    for group in ("dev", "train"):
        groups[group] = []
        for e in doc["splits"][group]["waves"]:
            groups[group] += selected_tasks(e, POOL.parent / "cache")
    return groups


def check_questions():
    import re
    questions = {f"{group}-{i}": p for group, items in LONG.items() for i, p in enumerate(items)}
    prior = {f"existing-{i}": row["prompt"] for i, row in enumerate(
        sum(read_json(ROOT / "prompts.json")["splits"].values(), []))}
    prior.update({f"panel-{i}": p for i, (_, p) in enumerate(PANEL)})
    prior.update({f"blind-{i}": p for i, p in enumerate(verify_holdout(ROOT / "holdout")["prompts"])})
    for name, question in questions.items():
        matches = find_matches({name: question}, prior)
        if matches or re.search(r"pelican|bicycl|tricycle|鹈鹕|自行车|<\|", question, re.I):
            raise ValueError(f"benchmark overlap {name} {matches}")
        prior[name] = question
    return questions


def binary(questions):
    payload = bytearray(struct.pack("<i", len(questions)))
    for text in questions:
        data = text.encode()
        payload.extend(struct.pack("<i", len(data)) + data)
    return bytes(payload)


def prefixes(path, count):
    with path.open("rb") as f:
        if f.read(12) != struct.pack("<8si", b"MCA-RP01", count):
            raise ValueError("bad prefix header or count")
        for _ in range(count):
            n, = struct.unpack("<i", f.read(4))
            if not 2 <= n <= 512:
                raise ValueError("invalid prompt length")
            data = np.fromfile(f, dtype="<f4", count=n * 10240).reshape(n, 10240)
            if not np.isfinite(data).all() or (np.linalg.norm(data.reshape(-1, 2048), axis=-1) <= 1.e-6).any():
                raise ValueError("invalid attention stream")
            yield data.astype("<f2")
        if f.read(1):
            raise ValueError("extra context")


def bind(rows, prefix):
    if not np.array_equal(prefix[-1], rows.features[0]):
        raise ValueError(f"misaligned prompt: {key(rows)}")
    if not np.isfinite(prefix).all():
        raise ValueError("overflowing prefix")
    return torch.from_numpy(prefix[:-1].copy())


def identity():
    proof = RUNS / "native/build.json"
    record = read_json(proof)
    if record["format"] != "MCA-RADIX-CAPTURE-01":
        raise ValueError("bad build record")
    for row in record["inputs"] + [record["binary"]]:
        require_hash(Path(row["Path"]), row["Hash"].lower())
    validate_receipt(ROOT / "verified-target.json")
    return record["binary"]["Path"], digest(proof)


def capture(dest, inputs, limit):
    exe, build = identity()
    dest.mkdir(exist_ok=False, parents=True)
    path = dest / "tasks.bin"
    path.write_bytes(binary(inputs.values()))
    trace = dest / "trace.bin"
    out, err = dest / "stdout.txt", dest / "stderr.txt"
    cmd = [exe, TARGET_FILES[0]["path"], str(path), str(trace), str(limit)]
    print("capture", dest.name, len(inputs), limit, flush=True)
    with out.open("xb") as stdout, err.open("xb") as stderr:
        subprocess.run(cmd, stdout=stdout, stderr=stderr, check=True, timeout=14400)
    lengths = validate(trace, len(inputs), limit, out) if limit else []
    files = [trace, out, err, path, dest / "trace.bin.prefix"]
    features = list(prefixes(files[-1], len(inputs)))
    if limit:
        rows = base.read(trace, dest.name)
        for task, prefix in zip(rows, features, strict=True):
            bind(task, prefix)
    elif dest.name == "panel-prefix":
        panel = ROOT.parent / "exp18-v4-attn-mix-20261219/panel"
        rows = base.read(panel / "attn_mix.bin", "panel")
        for t, prefix in zip(rows, features, strict=True):
            bind(t, prefix)
    else:
        rows = {key(t): t for t in sum(tasks().values(), [])}
        for k, prefix in zip(inputs, features, strict=True):
            bind(rows[k], prefix)
    info = dict(build=build, target=TARGET_FILES, limit=limit, questions=list(inputs), lengths=lengths,
                files={f.name: digest(f) for f in files}, source=digest(Path(__file__)))
    save_json(dest / "receipt.json", info)
    print("verified", dest.name, lengths, flush=True)


def verify(dest, inputs, limit):
    receipt = read_json(dest / "receipt.json")
    if (receipt["questions"] != list(inputs) or receipt["limit"] != limit or receipt["target"] != TARGET_FILES
            or receipt["build"] != digest(RUNS / "native/build.json")
            or (dest / "tasks.bin").read_bytes() != binary(inputs.values())):
        raise ValueError("wrong task membership or source")
    for name in ("tasks.bin", "trace.bin", "trace.bin.prefix", "stdout.txt", "stderr.txt"):
        require_hash(dest / name, receipt["files"][name])
    return list(prefixes(dest / "trace.bin.prefix", len(inputs)))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=["prefix", "long", "audit", "panel"])
    parser.add_argument("--start", type=int, default=0)
    parser.add_argument("--end", type=int, default=10)
    args = parser.parse_args()
    if args.mode == "prefix":
        capture(RUNS / "prefix", metadata(), 0)
    elif args.mode == "panel":
        capture(RUNS / "panel-prefix", {f"panel-{i:03d}": text for i, (_, text) in enumerate(PANEL)}, 0)
    else:
        for i, (name, text) in enumerate(check_questions().items()):
            if args.mode == "long" and args.start <= i < args.end:
                capture(RUNS / "long" / name, {name: text}, CAP)
            print(name, "ok", flush=True)
