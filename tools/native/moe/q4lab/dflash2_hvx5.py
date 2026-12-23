"""Reproduce the isolated HVX5 + DFlash2 experiment without modifying the checkout.

Run from a patched MCA tree. Pass the archived 0x48563502 mobile MoE patch
and a new output filename. The generated delta applies only to the matching
historical llama.cpp tree, never to the production patch stack.
"""
import argparse
import hashlib
import os
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
LLAMA = ROOT / "third_party/llama.cpp"
HEX = Path("ggml/src/ggml-hexagon")
HEAD = "1579b02545274244eb159d204218d8dfab37baf0"
HISTORICAL = "e942a377969e8fce00ea3bc4698733e612c2278b"
CANDIDATE = "0d0e3376ff7de2f5124d9a9aece4daaca173bf55"
OLD_PATCH = "2ae25073092cd6d6127e4ca414200d204f08398a26dab638b47cc7d6e1bd7a03"


def read(path):
    return path.read_bytes().replace(b"\r\n", b"\n")


def matcher():
    # The newer verification header also defines unrelated solver helpers.
    # Borrow just its tensor identity check for the old layout.
    helper = read(LLAMA / HEX / "htp-mca-verify.h")
    start = helper.index(b"static inline bool exact_lowering")
    end = helper.index(b"static inline bool verify_shape", start)
    header = read(LLAMA / HEX / "htp-mca-dflash2.h")
    header = header.replace(b'#include "htp-mca-verify.h"', b'#include "htp-common.h"\n#include <cstring>')
    return header.replace(b"namespace df2 {", b"namespace df2 {\n\n" + helper[start:end].rstrip())


def generate(archive, tmp):
    mobile = read(archive)
    if hashlib.sha256(mobile).hexdigest() != OLD_PATCH:
        raise ValueError("Expected the archived HVX5 mobile MoE patch")
    objects = subprocess.check_output(
        ["git", "rev-parse", "--path-format=absolute", "--git-path", "objects"],
        cwd=LLAMA, text=True,
    ).strip()
    (tmp / "objects").mkdir()
    env = dict(os.environ, GIT_INDEX_FILE=str(tmp / "index"),
               GIT_OBJECT_DIRECTORY=str(tmp / "objects"), GIT_ALTERNATE_OBJECT_DIRECTORIES=objects)

    def git(*args, data=None):
        return subprocess.check_output(["git", "-c", "core.autocrlf=false", *args],
                                       cwd=LLAMA, env=env, input=data)

    def require_tree(expected):
        if git("write-tree").decode().strip() != expected:
            raise ValueError(f"Tree differs from the benchmark input {expected}")

    def apply(patch):
        git("apply", "--cached", "--whitespace=error", "-", data=patch)

    git("read-tree", HEAD)
    for name in ("stq1_0", "kleidiai-kquant-fallback", "hexagon-prebuilt"):
        apply(read(ROOT / "vendor/llama" / f"llama-{name}.patch"))
    apply(mobile)
    require_tree(HISTORICAL)
    apply(read(HERE / "dflash2-hvx5.patch"))
    for name in ("htp-mca-dflash2.h", "htp/dflash2-conv.h", "htp/dflash2-conv.c", "htp/hvx-dflash2-conv.h"):
        path = HEX / name
        contents = matcher() if name == "htp-mca-dflash2.h" else read(LLAMA / path)
        obj = git("hash-object", "-w", "--stdin", data=contents).decode().strip()
        git("update-index", "--add", "--cacheinfo", "100644", obj, path.as_posix())
    require_tree(CANDIDATE)
    git("diff", "--check", HISTORICAL, CANDIDATE)
    delta = git("diff", "--binary", "--full-index", HISTORICAL, CANDIDATE)
    git("read-tree", HISTORICAL)
    apply(delta)
    require_tree(CANDIDATE)
    return delta


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(dir=args.output.parent.resolve()) as folder:
        result = generate(args.archive, Path(folder))
    with args.output.open("xb") as out:
        out.write(result)
    print(hashlib.sha256(result).hexdigest())
