"""Reconstruct the measured native sources without touching either working tree."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[4]
LLAMA = Path("third_party/llama.cpp")
META = json.loads((HERE / "source.json").read_bytes())


def check(data, digest, name):
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError(f"SHA-256 mismatch for {name}")
    return data


def patch(name):
    return check((HERE / name).read_bytes(), META["patches"][name], name)


def isolated_git(repo, tmp):
    env = os.environ.copy()
    for key in ("GIT_DIR", "GIT_WORK_TREE", "GIT_INDEX_FILE", "GIT_OBJECT_DIRECTORY",
                "GIT_ALTERNATE_OBJECT_DIRECTORIES", "GIT_COMMON_DIR"):
        env.pop(key, None)

    def git(*args, data=None):
        return subprocess.check_output(
            ["git", "-c", "core.autocrlf=false", *args], cwd=repo, env=env, input=data
        )

    objects = git("rev-parse", "--path-format=absolute", "--git-path", "objects")
    env["GIT_ALTERNATE_OBJECT_DIRECTORIES"] = os.fsdecode(objects).strip()
    (tmp / "objects").mkdir(parents=True)
    env["GIT_OBJECT_DIRECTORY"] = str(tmp / "objects")
    env["GIT_INDEX_FILE"] = str(tmp / "index")
    return git


def replay(tmp, output):
    mca = isolated_git(ROOT, tmp / "mca")
    llama = isolated_git(ROOT / LLAMA, tmp / "llama")
    mca("read-tree", META["mca"])
    if mca("rev-parse", ":" + LLAMA.as_posix()).decode().strip() != META["llama"]:
        raise ValueError("Unexpected llama.cpp submodule revision")
    mca("apply", "--cached", "--whitespace=error", "-", data=patch("mca.patch"))
    for path, digest in META["inputs"].items():
        check(mca("show", ":" + path), digest, path)

    llama("read-tree", META["llama"])
    for name in ("stq1_0", "kleidiai-kquant-fallback", "hexagon-prebuilt", "mobile-moe"):
        vendor = mca("show", f":vendor/llama/llama-{name}.patch")
        llama("apply", "--cached", "--whitespace=nowarn", "-", data=vendor.replace(b"\r\n", b"\n"))
    llama("apply", "--cached", "--whitespace=error", "-", data=patch("llama.patch"))
    if llama("write-tree").decode().strip() != META["patchedLlamaTree"]:
        raise ValueError("Unexpected patched llama.cpp tree")

    if output:
        output = output.resolve()
        output.mkdir(parents=True, exist_ok=False)
        mca("checkout-index", "--prefix=" + output.as_posix() + "/", "--", *META["inputs"])
        llama("checkout-index", "--prefix=" + (output / LLAMA).as_posix() + "/", "--all")
    print("PASS", META["patchedLlamaTree"])


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--export", type=Path, help="New directory for native sources and tests")
    with tempfile.TemporaryDirectory() as work:
        replay(Path(work), parser.parse_args().export)
