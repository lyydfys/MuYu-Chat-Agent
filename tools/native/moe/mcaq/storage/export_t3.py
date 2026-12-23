"""Materialize the no-spool prompt experiment against the exact hybrid source."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
HEADER = HERE.parents[4] / "core/native/src/main/cpp/mca/llm/t3_prompt.hpp"


def export(base, dest):
    if dest.exists():
        raise FileExistsError(dest)
    name = "llama-moe-cache.cpp"
    data = (base / name).read_text(encoding="utf8").encode()
    expected = json.loads((HERE / "sources.json").read_bytes())[name]["original"]
    if hashlib.sha256(data).hexdigest() != expected:
        raise ValueError("Unexpected hybrid baseline")
    with tempfile.TemporaryDirectory(dir=dest.parent) as temp:
        work = Path(temp) / "src"
        work.mkdir()
        (work / name).write_bytes(data)
        header = "t3_prompt.hpp"
        (work / header).write_bytes(HEADER.read_text(encoding="utf8").encode())
        # Keep the exported bytes identical on Windows and Linux, including
        # checkouts whose Git client converts text files to CRLF.
        diff = (HERE / "t3.patch").read_text(encoding="utf8").encode()
        subprocess.run(["git", "-c", "core.autocrlf=false", "apply", "--no-index",
                        "--whitespace=error", "-"], cwd=work, input=diff, check=True)
        hashes = json.loads((HERE / "t3_sources.json").read_bytes())
        for file in (name, header):
            if hashlib.sha256((work / file).read_bytes()).hexdigest() != hashes[file]:
                raise ValueError(f"Wrong result for {file}")
        work.rename(dest)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("hybrid_src", type=Path)
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()
    export(args.hybrid_src, args.destination)
