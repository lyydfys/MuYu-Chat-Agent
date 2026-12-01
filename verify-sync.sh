#!/usr/bin/env bash
# Verify the release fields in index.html are correct and internally consistent.
#
# Earlier verification used `grep -o 'rel:size-->[^<]*'`, which also matched unrelated text
# containing the word "size" (the #faq-size anchor, the 为什么这么大 link) because `[^<]*`
# happily crosses newlines. That produced false "page corrupted" readings.
#
# This uses python with a strict marker regex so only real fields are read.
set -euo pipefail
python3 - <<'PY'
import re, pathlib, json, hashlib

idx = pathlib.Path("/opt/mca-site/html/index.html")
s = idx.read_text(encoding="utf-8")

fields = {}
for m in re.finditer(r"<!--rel:(version|size|published|sha256)-->([^<]*)<!--/rel:\1-->", s):
    fields.setdefault(m.group(1), set()).add(m.group(2))

print("=== marked text fields ===")
for k in ("version", "size", "published", "sha256"):
    vals = fields.get(k, set())
    print(f"  {k:10s} {sorted(vals) if vals else 'MISSING'}")

opens = len(re.findall(r"<!--rel:", s))
closes = len(re.findall(r"<!--/rel:", s))
print(f"\n=== marker balance ===\n  open {opens}  close {closes}  {'OK' if opens==closes else 'MISMATCH'}")

urls = sorted(set(re.findall(r"downloads/MCA-v[^-]+-arm64-v8a\.apk", s)))
print(f"\n=== download urls ===\n  {urls}")

# The page and the manifest must agree on version and checksum.
man = json.loads(pathlib.Path("/opt/mca-site/html/downloads/manifest.json").read_text())
ver_ok = fields.get("version") == {"v" + man["version"]}
sha_ok = fields.get("sha256") == {man["sha256"]}
size_ok = fields.get("size") == {man["size_label"]}
url_ok = urls == ["downloads/" + man["asset"]]

print(f"\n=== agreement with manifest ===")
print(f"  version   page={fields.get('version')} manifest=v{man['version']}  {'OK' if ver_ok else 'MISMATCH'}")
print(f"  size      page={fields.get('size')} manifest={man['size_label']}  {'OK' if size_ok else 'MISMATCH'}")
print(f"  sha256    {'OK (same)' if sha_ok else 'MISMATCH'}")
print(f"  url       {'OK' if url_ok else 'MISMATCH'}")

rel = json.loads(pathlib.Path("/opt/mca-site/html/data/releases.json").read_text())
print(f"\n=== changelog data ===\n  releases {rel['count']}  newest {rel['releases'][0]['tag']}")

print("\nRESULT:", "PASS" if all([ver_ok, sha_ok, size_ok, url_ok]) else "FAIL")
PY
