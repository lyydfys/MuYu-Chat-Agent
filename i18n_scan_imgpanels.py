# -*- coding: utf-8 -*-
"""Read-only scan: list every line in ImageInputGenerationPanels.kt that holds CJK text."""
import io
import re
import sys

PATH = r"E:\MAC\feature\chat\src\main\java\com\muyuchat\feature\chat\ImageInputGenerationPanels.kt"
CJK = re.compile(r"[\u3000-\u303f\u3400-\u4dbf\u4e00-\u9fff\uff00-\uffef]")

with io.open(PATH, "r", encoding="utf-8") as handle:
    lines = handle.read().split("\n")

total = 0
for index, line in enumerate(lines, start=1):
    if CJK.search(line):
        total += 1
        print("%4d | %s" % (index, line.rstrip()))
print("---- lines with CJK: %d ----" % total)
