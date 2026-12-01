import re

KT = r"E:\MAC\feature\chat\src\main\java\com\muyuchat\feature\chat\AssistantMemoryManagerDialog.kt"
src = open(KT, encoding="utf-8").read()
lines = src.splitlines()

for off in (13996, 14070):
    line_no = src.count("\n", 0, off) + 1
    print("=== offset %d -> line %d ===" % (off, line_no))
    lo = max(0, line_no - 4)
    hi = min(len(lines), line_no + 6)
    for i in range(lo, hi):
        print("%5d: %s" % (i + 1, lines[i]))
    print()
