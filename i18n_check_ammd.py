import re
import sys
import xml.etree.ElementTree as ET

ZH = r"E:\MAC\feature\chat\src\main\res\values\strings_chat_assistant_memory_manager_dialog.xml"
EN = r"E:\MAC\feature\chat\src\main\res\values-en\strings_chat_assistant_memory_manager_dialog.xml"
KT = r"E:\MAC\feature\chat\src\main\java\com\muyuchat\feature\chat\AssistantMemoryManagerDialog.kt"

CJK = re.compile(r"[\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff]")
PLACEHOLDER = re.compile(r"%(\d+)\$[sd]")

def load(path):
    root = ET.parse(path).getroot()
    out = []
    for el in root.findall("string"):
        out.append((el.get("name"), el.text or ""))
    return out

zh = load(ZH)
en = load(EN)

zh_names = [n for n, _ in zh]
en_names = [n for n, _ in en]
zh_map = dict(zh)
en_map = dict(en)

print("zhCount=%d" % len(zh))
print("enCount=%d" % len(en))
print("namesMatch=%s" % (zh_names == en_names))

problems = []

if len(set(zh_names)) != len(zh_names):
    problems.append("duplicate names in zh: %s" % sorted({n for n in zh_names if zh_names.count(n) > 1}))
if len(set(en_names)) != len(en_names):
    problems.append("duplicate names in en: %s" % sorted({n for n in en_names if en_names.count(n) > 1}))

for n in zh_names:
    if n not in en_map:
        problems.append("missing in en: %s" % n)
for n in en_names:
    if n not in zh_map:
        problems.append("extra in en: %s" % n)

for n, v in en:
    if CJK.search(v):
        problems.append("CJK in en value: %s -> %r" % (n, v))
    if not v.strip():
        problems.append("empty en value: %s" % n)

for n, v in zh:
    if not v.strip():
        problems.append("empty zh value: %s" % n)

# placeholder parity + ordering
for n in zh_names:
    if n in en_map:
        pz = sorted(PLACEHOLDER.findall(zh_map[n]))
        pe = sorted(PLACEHOLDER.findall(en_map[n]))
        if pz != pe:
            problems.append("placeholder mismatch: %s zh=%s en=%s" % (n, pz, pe))

# en value identical to zh value (true translation required)
for n in zh_names:
    if n in en_map and zh_map[n].strip() and zh_map[n].strip() == en_map[n].strip():
        problems.append("en identical to zh: %s -> %r" % (n, zh_map[n]))

# cross-check Kotlin references
src = open(KT, encoding="utf-8").read()
refs = set(re.findall(r"R\.string\.([A-Za-z0-9_]+)", src))
print("ktRefs=%d" % len(refs))
missing_ref = sorted(r for r in refs if r not in set(zh_names))
unused = sorted(n for n in zh_names if n not in refs)
print("refsMissingFromResources=%s" % missing_ref)
print("resourcesDefinedButUnused=%s" % unused)

# remaining Chinese in Kotlin, excluding comment lines
han_lines = []
for i, line in enumerate(src.splitlines(), 1):
    stripped = line.strip()
    if stripped.startswith("//"):
        continue
    if CJK.search(line):
        han_lines.append((i, line.strip()))
print("ktCjkNonCommentLines=%d" % len(han_lines))
for i, line in han_lines:
    print("  %d: %s" % (i, line))

print("problems=%d" % len(problems))
for p in problems:
    print("  ! " + p)

# stringResource callsite scopes: report any R.string usage inside remember{}/semantics{} blocks
for m in re.finditer(r"remember\s*(<[^>]*>)?\s*[\(\{]", src):
    start = m.start()
    window = src[start:start + 2000]
    if "R.string." in window:
        print("WARN remember near offset %d references R.string" % start)
