# -*- coding: utf-8 -*-
import re, io, sys
import xml.etree.ElementTree as ET

zh_path = r"E:\MAC\feature\chat\src\main\res\values\strings_chat_chat_generated_image_views.xml"
en_path = r"E:\MAC\feature\chat\src\main\res\values-en\strings_chat_chat_generated_image_views.xml"
kt_path = r"E:\MAC\feature\chat\src\main\java\com\muyuchat\feature\chat\ChatGeneratedImageViews.kt"

def load(p):
    tree = ET.parse(p)
    root = tree.getroot()
    out = []
    for el in root:
        if el.tag != "string":
            print("UNEXPECTED TAG", el.tag)
            continue
        name = el.get("name")
        text = "".join(el.itertext())
        out.append((name, text))
    return out

zh = load(zh_path)
en = load(en_path)
print("zh count:", len(zh))
print("en count:", len(en))
zn = [n for n, _ in zh]
en_n = [n for n, _ in en]
print("names match (ordered):", zn == en_n)
print("order diff:", [ (a,b) for a,b in zip(zn, en_n) if a != b ])
print("dup names zh:", len(zn) != len(set(zn)), "dup names en:", len(en_n) != len(set(en_n)))

ph = re.compile(r"%\d+\$[sd]|%[sd]")
zph = {n: set(ph.findall(t)) for n, t in zh}
eph = {n: set(ph.findall(t)) for n, t in en}
bad = [(n, zph[n], eph[n]) for n in zn if zph[n] != eph[n]]
print("placeholder mismatches:", bad)

cjk = re.compile(r"[\u4e00-\u9fff\u3000-\u303f\uff00-\uffef]")
bad_en = [(n, t) for n, t in en if cjk.search(t)]
print("en with CJK chars:", bad_en)
same = [(n, t) for (n, t), (_, t2) in zip(zh, en) if t == t2]
print("identical zh/en:", same)

# unescaped percent not part of placeholder
for n, t in zh + en:
    stripped = ph.sub("", t)
    if "%" in stripped:
        print("RAW PERCENT", n, t)

# prefix check
print("prefix ok:", all(n.startswith("chat_generated_image_views_") for n in zn + en_n))

# Kotlin: find Chinese string literals outside comments
src = io.open(kt_path, encoding="utf-8").read()
lines = src.split("\n")
in_block_comment = False
for i, line in enumerate(lines, 1):
    stripped = line.lstrip()
    is_comment = in_block_comment or stripped.startswith("//") or stripped.startswith("*") or stripped.startswith("/*")
    if "/*" in line and "*/" not in line:
        in_block_comment = True
    if "*/" in line:
        in_block_comment = False
    if cjk.search(line) and not is_comment:
        print("CJK REMAIN line %d: %s" % (i, line.strip()))
    if cjk.search(line) and is_comment:
        print("CJK in comment line %d: %s" % (i, line.strip()))
print("done")
