"""Generate original code fragments with the pinned target vocabulary only."""
from __future__ import annotations

import argparse
from hashlib import sha256
import random
from pathlib import Path
import struct
import subprocess
import sys

import numpy as np

from audit_prompts import paired, V3
from capture_teacher import ROOT, digest, TARGET_FILES
from pair_data import load
from verify_target import validate_receipt

SEED = 45152
SIZE = 12288
WORDS = ("stage panel pivot layer center border track ribbon dial sky wave scene switch "
         "canvas motion playground board sphere beam dot path marker light element cloud "
         "track button footer line card sky moon spring base bar trail pattern figure "
         "group grid root display field pathView particle background ray scale label "
         "shadow controls meter preview flow graph point badge detail page").split()
COLORS = ("#fff #FFFFFF #fff8f0 white #334155 #2c3e50 #4a90e2 #ffd700 #3498db #e74c3c "
          "#000 #333 #333333 #222 #64748b #f8fafc #f1c40f #2ecc71 #f39c12 #ecf0f1 "
          "#e0f7fa #ff6b6b #FF9800 #87CEEB #FFB74D #fafafa #111827 #0f172a").split()
SYNTAX = ("svg", "svg", "svg", "html", "css", "script", "script", "python", "cpp", "ts", "java", "data")
END = chr(96) * 3


def color(r):
    if r.random() < .68:
        return r.choice(COLORS)
    return "#{:06x}".format(r.randrange(0x1000000))


def svg(r, name, indent):
    lines = []
    spacing = r.choice((" ", "\n" + indent * 2))
    for i in range(r.randint(5, 13)):
        x, y = r.randrange(1, 510), r.randrange(1, 360)
        w, h = r.randint(3, 110), r.randint(3, 96)
        duration = round(r.uniform(.4, 9), 1)
        attrs = [f'fill="{r.choice(["none", color(r)])}"', f'stroke="{color(r)}"',
                 f'stroke-width="{r.randint(1, 8)}"', 'stroke-linecap="round"',
                 'stroke-linejoin="round"', f'opacity="0.{r.randint(1, 9)}"']
        style = spacing.join(r.sample(attrs, r.randint(1, 4)))
        curve = r.choice([f'M{x} {y} Q{x+w} {y-h} {x+w*2} {y}',
                          f'M {x},{y} C {x+3},{y-8} {x+w},{y-h} {x+w},{y} Z',
                          f'M{x},{y} L{x+w},{y+h} L{x-w},{y+h} Z',
                          f'M {x} {y} a {w} {h} 0 1 1 {w*2} 0'])
        tag = r.choice([f'circle cx="{x}" cy="{y}" r="{w}"', f'path d="{curve}"',
                        f'ellipse cx="{x}" cy="{y}" rx="{w}" ry="{h}"', f'path d="{curve}"',
                        f'line x1="{x}" y1="{y}" x2="{x+w}" y2="{y+h}"',
                        f'rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{min(w,h)//3}"'])
        start = f'<{tag}{spacing}{style}'
        if r.random() < .24:
            axis = r.choice(["rotate", "translate", "scale"])
            val = {"rotate": f"0 {x} {y};360 {x} {y}", "translate": f"0 0;0 {-h};0 0",
                   "scale": "1;1.2;1"}[axis]
            lines.extend([start + ">", indent + '<animateTransform attributeName="transform" '
                          f'type="{axis}" values="{val}" dur="{duration}s" repeatCount="indefinite" />',
                          "</" + tag.split()[0] + ">"])
        else:
            lines.append(start + r.choice([" />", "/>"]))
    return f'<g id="{name}" transform="translate({x}, {y})">\n' + "".join(indent + l + "\n" for l in lines) + "</g>"


def css(r, name, indent):
    rules = []
    for i in range(r.randint(4, 8)):
        selector = r.choice(["body", "html, body", "svg", "." + name, "#" + r.choice(WORDS),
                             ".container", "button", "button:hover", "*" , "." + r.choice(WORDS)])
        props = [("padding", f"{r.randint(3, 20)}px"), ("position", r.choice(["absolute", "relative"])),
                 ("background", f"linear-gradient({r.randint(0, 359)}deg, {color(r)}, {color(r)})"),
                 ("color", color(r)), ("display", r.choice(["flex", "grid", "block"])),
                 ("margin", r.choice(["0", "0 auto", "12px auto"])), ("align-items", "center"),
                 ("justify-content", "center"), ("height", r.choice(["100vh", "100%", "auto"])),
                 ("overflow", "hidden"), ("font-family", "'Segoe UI', sans-serif"),
                 ("width", r.choice(["100%", "100vw", "90%", f"{r.randint(200, 1000)}px"])),
                 ("border-radius", f"{r.randint(2,26)}px"), ("transform-origin", "center"),
                 ("box-shadow", "0 8px 24px rgba(0, 0, 0, 0.15)"),
                 ("animation", f"{name} {r.randint(1,12)}s linear infinite")]
        rules.append(selector + " {\n" + "".join(f"{indent}{k}: {v};\n" for k, v in r.sample(props, r.randint(4, 12))) + "}")
    angle = r.randint(-180, 180)
    rules.append(f"@keyframes {name} {{\n{indent}0%, 100% {{ transform: rotate(0deg); }}\n"
                 f"{indent}50% {{ transform: rotate({angle}deg); }}\n}}")
    return "\n".join(rules)


def script(r, name, indent):
    names = r.sample(sorted(set(WORDS) - {"switch", "scale", "angle", "point", "speed", "time"}), 5)
    x, y, size = r.randrange(500), r.randrange(300), r.randrange(5, 96)
    lines = [f"const {n} = document.getElementById('{n}');" for n in names]
    lines += ["let running = true;", "let start = null;", f"const speed = {r.uniform(.2, 5):.2f};",
              "function animate(timestamp) {", indent+"if (!start) start = timestamp;",
              indent+"const time = (timestamp - start) / 1000;",
              indent+"const angle = (time * 360 * speed) % 360;",
              indent+f"const x = {x} + Math.cos(time * speed) * {size};",
              indent+f"const y = {y} + Math.sin(time * speed) * {size};"]
    for n in names:
        val = r.choice(["'translate(' + x + ',' + y + ')'", f"'rotate(' + angle + ' {x} {y})'",
                        "'scale(' + (1 + 0.1 * Math.sin(time)) + ')'"])
        lines.append(indent + f"if ({n}) {n}.setAttribute('transform', {val});")
    lines += [indent+"if (running) requestAnimationFrame(animate);", "}",
              f"document.getElementById('{name}').addEventListener('click', () => {{",
              indent+"running = !running;", indent+"if (running) requestAnimationFrame(animate);",
              "});", "requestAnimationFrame(animate);"]
    return "\n".join(lines)


def html(r, name, indent):
    w, h = r.choice([640, 800, 960, 1024, 1200]), r.choice([360, 450, 480, 500, 600])
    lang, title, label = r.choice([("en", "Motion study", "Play / Pause"), ("zh-CN", "几何动画", "播放 / 暂停")])
    return "\n".join(["<!DOCTYPE html>", f'<html lang="{lang}">', "<head>", '<meta charset="UTF-8">',
                      '<meta name="viewport" content="width=device-width, initial-scale=1.0">',
                      f"<title>{title} {name}</title>", "<style>", css(r, name, indent), "</style>", "</head>",
                      "<body>", '<div class="container">', f'<svg viewBox="0 0 {w} {h}" xmlns="http://www.w3.org/2000/svg">',
                      f'<rect width="{w}" height="{h}" fill="{color(r)}"/>', svg(r, name + "-art", indent),
                      "</svg>", f'<button id="{name}">{label}</button>', "</div>", "<script>",
                      script(r, name, indent), "</script>", "</body>", "</html>"])


def algorithm(r, kind, indent):
    names = r.sample("values weights data counts scores marks readings sizes items samples nodes dates times codes".split(), 2)
    src, dst = names
    lo, hi = r.randint(-100, 55), r.randint(60, 500)
    a, b = r.randint(1, 30), r.randint(1, 50)
    fn = r.choice(["collect", "filter", "update", "select", "transform", "map"]) + dst.title()
    op = r.choice(["+", "-", "*"])
    calc = f"value {op} {a} + {b}"
    condition = f"value >= {lo} && value <= {hi}"
    values = ", ".join(str(r.randint(-120, 500)) for _ in range(r.randint(7, 27)))
    if kind == "python":
        return "\n".join([f"def {fn}({src}: list[int]) -> list[int]:", indent+f"{dst} = []",
                          indent+f"for i, value in enumerate({src}):", indent*2+f"if {lo} <= value <= {hi}:",
                          indent*3+f"{dst}.append({calc})", indent+f"return {dst}", "",
                          'if __name__ == "__main__":', indent+f"{src} = [{values}]", indent+f"print({fn}({src}))"])
    if kind == "data":
        import json
        rows = [{src: r.sample(range(500), 6), dst: r.randint(23, 607), "id": i,
                 "active": r.choice([True, False]), "name": r.choice(WORDS)} for i in range(10)]
        return json.dumps(rows, indent=len(indent))
    signature, init, loop, append = {
        "ts": (f"function {fn}({src}: number[]): number[]", f"const {dst}: number[] = [];",
               f"for (const value of {src})", "push"),
        "java": (f"public static List<Integer> {fn}(int[] {src})", f"List<Integer> {dst} = new ArrayList<>();",
                 f"for (int value : {src})", "add"),
        "cpp": (f"std::vector<int> {fn}(const std::vector<int>& {src})", f"std::vector<int> {dst};",
                f"for (int value : {src})", "push_back")
    }[kind]
    return "\n".join([signature+" {", indent+init, indent+loop+" {", indent*2+f"if ({condition}) {{",
                      indent*3+f"{dst}.{append}({calc});", indent*2+"}", indent+"}", indent+f"return {dst};",
                      "}", f"// Example input: {values}"])


def generate(size=SIZE):
    rng = random.Random(SEED)
    known = set()
    for i in range(size):
        kind = SYNTAX[i % len(SYNTAX)]
        indent, name = rng.choice(["  ", "    "]), rng.choice(WORDS)
        parts = {"svg": svg, "css": css, "script": script, "html": html}
        if kind in parts:
            source = parts[kind](rng, name, indent)
        else:
            source = "\n\n".join(algorithm(rng, kind, indent) for _ in range(rng.randint(1, 4)))
        if rng.random() < .55:
            language = {"script": "javascript", "data": "json", "svg": "xml", "ts": "typescript"}.get(kind, kind)
            source = END + language + "\n" + source + "\n" + END
        data = source.encode()
        key = sha256(data).digest()
        if key in known or not 0 < len(data) <= 65536 or b"<|" in data:
            raise ValueError("duplicate or invalid source fragment")
        known.add(key)
        yield struct.pack("<i", len(data)) + data


def verify_encoder(build):
    proof = load(build)
    if proof["format"] != "MCA-V4-ENCODE-01" or proof["program"] != "encode":
        raise ValueError("invalid encoder")
    if not any(Path(r["Path"]).resolve() == V3 / "encode.cpp" for r in proof["inputs"]):
        raise ValueError("unexpected tokenizer")
    for row in proof["inputs"] + [proof["binary"]]:
        if digest(Path(row["Path"])) != row["Hash"].lower():
            raise ValueError("encoder input changed")
    return Path(proof["binary"]["Path"])


def streams(path):
    with path.open("rb") as f:
        if f.read(12) != struct.pack("<8si", b"MCAV3IDS", 248320):
            raise ValueError("wrong vocabulary")
        for _ in range(SIZE):
            n, = struct.unpack("<i", f.read(4))
            if not 1 <= n <= 65568:
                raise ValueError("wrong snippet length")
            ids = np.frombuffer(f.read(4*n), dtype="<i4")
            if len(ids) != n or ids.min() < 0 or ids.max() >= 248320:
                raise ValueError("invalid token")
            yield ids
        if f.read(1):
            raise ValueError("trailing tokens")


def verify(folder, build):
    receipt = load(folder / "corpus.json")
    if (receipt["format"] != "MCA-V4-GRAMMAR-01" or receipt["size"] != SIZE or receipt["seed"] != SEED
            or receipt["code"] != digest(Path(__file__)) or receipt["build"] != digest(build)
            or receipt["encoder"] != digest(verify_encoder(build))
            or receipt["target"] != validate_receipt(ROOT / "verified-target.json")
            or receipt["ids"] != digest(folder / "syntax.ids") or receipt["source"] != digest(folder / "text.bin")):
        raise ValueError("grammar provenance")
    with (folder / "text.bin").open("rb") as f:
        for item in generate():
            if f.read(len(item)) != item:
                raise ValueError("source differs from reproducible generator")
        if f.read(1):
            raise ValueError("source tail")
    if receipt["tokens"] != sum(map(len, streams(folder / "syntax.ids"))):
        raise ValueError("token count mismatch")
    return receipt


def main(folder, build):
    exe = verify_encoder(build)
    target = validate_receipt(ROOT / "verified-target.json")
    folder.mkdir(parents=True, exist_ok=False)
    text, ids = folder / "text.bin", folder / "syntax.ids"
    with text.open("xb") as out:
        out.writelines(generate())
    with (folder / "run.out").open("xb") as out, (folder / "run.err").open("xb") as err:
        subprocess.run([str(exe), TARGET_FILES[0]["path"], str(text), str(ids)], check=True,
                       stdout=out, stderr=err, timeout=1800)
    count = sum(map(len, streams(ids)))
    if (folder / "run.out").read_text().splitlines()[-1] != f"done {SIZE} records, {count} tokens":
        raise ValueError("wrong completion count")
    doc = dict(format="MCA-V4-GRAMMAR-01", size=SIZE, seed=SEED, target=target, build=digest(build),
               encoder=digest(exe), code=digest(Path(__file__)), ids=digest(ids), tokens=count,
               source=digest(text), utc=paired.utc_now(), purpose="Synthetic syntax fragments only, no teacher replies.")
    paired.write_new_json(folder / "corpus.json", doc)
    verify(folder, build)
    print(SIZE, count, doc["ids"])


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--folder", type=Path, required=True)
    p.add_argument("--build", type=Path, required=True)
    args = p.parse_args()
    main(args.folder, args.build)
