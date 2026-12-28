"""Rebuild the Android Node overlay from pinned Termux packages, or audit a release APK."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import runpy
import tarfile
import zipfile

ROOT = Path(__file__).resolve().parent
BASE = "5ae1a242eaf30b5a0137c0b42d77331e1d6e18b6a4c7fdecb71479e2f2dd32f9"
ENTRY = "runtime/bin/node"
DSH_PACKAGE = "dshroot/lib/node_modules/@deepseek-ai/dsh/package.json"


def sha(data):
    return hashlib.sha256(data).hexdigest()


def packages():
    return json.loads((ROOT / "termux-node-lock.json").read_text(encoding="utf8"))


def check_engine(version, engines):
    """Support the pinned kernel contract. A changed npm range requires a fresh review."""
    if engines != "^24.22.3 || >=26.13.1":
        raise ValueError(f"unreviewed DSH Node engine range {engines}")
    if not re.fullmatch(r"\d+\.\d+\.\d+", version):
        raise ValueError("expected a stable Node release")
    parts = tuple(map(int, version.split(".")))
    if not ((24, 22, 3) <= parts < (25, 0, 0) or parts >= (26, 13, 1)):
        raise ValueError(f"Node {version} does not satisfy {engines}")


def check_node(node, package):
    version = packages()["nodejs"]["version"].split("-")[0]
    check_engine(version, package["engines"]["node"])
    if (not node.startswith(b"\x7fELF\x02\x01") or node[18:20] != b"\xb7\x00"
            or b"\0v" + version.encode() + b"\0" not in node):
        raise ValueError(f"expected Android ARM64 Node {version}")


def read_packages(directory):
    entries = {}
    for name, pin in packages().items():
        deb = (directory / (name + ".deb")).read_bytes()
        if sha(deb) != pin["sha256"]:
            raise ValueError(f"invalid Termux package digest for {name}")
        # All pinned archives are ar packages containing a data.tar.xz member.
        start = deb.index(b"data.tar.xz/") + 60
        with tarfile.open(fileobj=io.BytesIO(deb[start:]), mode="r:xz") as tar:
            members = {m.name.removeprefix("./"): m for m in tar if m.isfile()}
            for dest, src in pin["files"].items():
                member = members["data/data/com.termux/files/usr/" + src]
                entries["runtime/" + dest] = tar.extractfile(member).read()
    return entries


def build(base, debs, out):
    if sha(base.read_bytes()) != BASE:
        raise ValueError("expected the original MCA v0.5.0 payload")
    if out.exists():
        raise ValueError("use a new output directory")
    overlay = read_packages(debs)
    with zipfile.ZipFile(base) as z:
        check_node(overlay[ENTRY], json.loads(z.read(DSH_PACKAGE)))
        entries = {n: z.read(n) for n in z.namelist() if n not in overlay}
    entries.update(overlay)
    out.mkdir(parents=True)
    writer = runpy.run_path(str(ROOT / "build-payload.py"))["write_archive"]
    writer(out / "payload.zip", sorted(entries.items()))
    (out / "libdshnode.so").write_bytes(entries[ENTRY])
    print("Candidate written to", out)


def verify(apk):
    lock = json.loads((ROOT / "payload-lock.json").read_text(encoding="utf-8-sig"))
    with zipfile.ZipFile(apk) as app:
        if "assets/dsh/payload.zip" in app.namelist():
            raw = app.read("assets/dsh/payload.zip")
        else:
            # Verify the exact sidecar against BOTH the APK manifest and the existing payload lock.
            assets = ROOT.parents[1] / "core/dsh-runtime/src/main/assets"
            if app.read("assets/dsh-release.der") != (assets / "dsh-release.der").read_bytes():
                raise ValueError("Component trust anchor mismatch")
            legacy = app.read("assets/dsh-legacy/v070.json")
            if sha(legacy) != "fdd9369e57af09942bad9f68d014e8da1b53222b70092e6235ec7ea6889421cc":
                raise ValueError("Unexpected v0.7.0 migration manifest")
            if json.loads(legacy)["node"]["sha256"] != sha(app.read("lib/arm64-v8a/libdshnode.so")):
                raise ValueError("Revalidate DSH migration before replacing Node")
            raw = (assets / "dsh/payload.zip").read_bytes()
        manifest = json.loads(app.read("assets/dsh/MANIFEST.json"))
        node = app.read("lib/arm64-v8a/libdshnode.so")
    if sha(raw) != lock["payloadSha256"] or sha(raw) != manifest["archive"]["sha256"]:
        raise ValueError("DSH archive digest mismatch")
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        check_node(node, json.loads(z.read(DSH_PACKAGE)))
        if node != z.read(ENTRY) or sha(node) != manifest["node"]["sha256"]:
            raise ValueError("Node JNI, payload and installer must agree")
        for pin in packages().values():
            for name in pin["files"]:
                if not z.getinfo("runtime/" + name).file_size:
                    raise ValueError("missing Node dependency " + name)
        for item in lock["criticalFiles"]:
            if sha(z.read(item["path"])) != item["sha256"]:
                raise ValueError("invalid critical file " + item["path"])
    print("DSH Node engine, JNI binary, dependencies and payload pins verified")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--apk", type=Path)
    mode.add_argument("--base", type=Path)
    parser.add_argument("--debs", type=Path)
    parser.add_argument("--out", type=Path)
    args = parser.parse_args()
    if args.apk:
        verify(args.apk)
    elif args.debs and args.out:
        build(args.base, args.debs, args.out)
    else:
        parser.error("--base requires --debs and --out")
