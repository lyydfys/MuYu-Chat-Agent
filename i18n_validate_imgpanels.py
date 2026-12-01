# -*- coding: utf-8 -*-
"""Validate the image_input_generation_panels resources and their Kotlin references."""
import io
import re
import sys
import xml.etree.ElementTree as ET

ROOT = r"E:\MAC"
ZH = ROOT + r"\feature\chat\src\main\res\values\strings_chat_image_input_generation_panels.xml"
EN = ROOT + r"\feature\chat\src\main\res\values-en\strings_chat_image_input_generation_panels.xml"
KT = ROOT + r"\feature\chat\src\main\java\com\muyuchat\feature\chat\ImageInputGenerationPanels.kt"

CJK = re.compile(r"[\u3000-\u303f\u3400-\u4dbf\u4e00-\u9fff\uff00-\uffef]")
PH = re.compile(r"%(\d+)\$[sd]")

problems = []


def load(path):
    tree = ET.parse(path)
    entries = []
    for node in tree.getroot().findall("string"):
        entries.append((node.get("name"), node.text or ""))
    return entries


zh = load(ZH)
en = load(EN)

print("zh count: %d" % len(zh))
print("en count: %d" % len(en))

zh_names = [n for n, _ in zh]
en_names = [n for n, _ in en]

if zh_names != en_names:
    problems.append("name lists differ: zh=%s en=%s" % (zh_names, en_names))

for name in zh_names:
    if not name.startswith("image_input_generation_panels_"):
        problems.append("bad prefix: %s" % name)

if len(set(zh_names)) != len(zh_names):
    problems.append("duplicate names in zh")

zh_map = dict(zh)
en_map = dict(en)
for name, zh_value in zh:
    if name not in en_map:
        continue
    en_value = en_map[name]
    if sorted(PH.findall(zh_value)) != sorted(PH.findall(en_value)):
        problems.append("placeholder mismatch: %s zh=%s en=%s" % (name, PH.findall(zh_value), PH.findall(en_value)))
    if CJK.search(en_value):
        problems.append("CJK left in EN: %s -> %s" % (name, en_value))
    if en_value.strip() == zh_value.strip():
        problems.append("EN identical to ZH: %s" % name)

# Kotlin references
with io.open(KT, "r", encoding="utf-8") as handle:
    kt = handle.read()

refs = re.findall(r"R\.string\.(image_input_generation_panels_[A-Za-z0-9_]+)", kt)
unknown = sorted(set(refs) - set(zh_names))
unused = sorted(set(zh_names) - set(refs))
print("kotlin refs: %d distinct %d" % (len(refs), len(set(refs))))
if unknown:
    problems.append("kotlin references unknown resources: %s" % unknown)
if unused:
    problems.append("resources never referenced: %s" % unused)

# comment hazards
for index, line in enumerate(kt.split("\n"), start=1):
    stripped = line.strip()
    if stripped.startswith("//") and "*/" in stripped:
        problems.append("comment contains */ at line %d" % index)
if kt.count("/*") != kt.count("*/"):
    problems.append("unbalanced block comments: /*=%d */=%d" % (kt.count("/*"), kt.count("*/")))

# remaining CJK outside comments
for index, line in enumerate(kt.split("\n"), start=1):
    if CJK.search(line) and not line.strip().startswith("//"):
        problems.append("CJK outside comment at line %d: %s" % (index, line.strip()))

if problems:
    print("\nPROBLEMS (%d):" % len(problems))
    for item in problems:
        print(" - %s" % item)
    sys.exit(1)
print("\nOK: names match, placeholders match, EN clean, Kotlin refs all resolve.")
