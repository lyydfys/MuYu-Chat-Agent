"""Replay the T2 variant into a separate tree. T1 remains available unchanged."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

import export_t1

HERE = Path(__file__).resolve().parent


def export(base, llm, dest):
    if dest.exists():
        raise FileExistsError(dest)
    sums = json.loads((HERE / "t2_sources.json").read_bytes())
    with tempfile.TemporaryDirectory(dir=dest.parent) as temp:
        work = Path(temp) / "src"
        export_t1.export(base, work)
        for name, check in sums.items():
            target = work / name
            source = target if target.is_file() else llm / name
            data = source.read_text(encoding="utf8").encode()
            if hashlib.sha256(data).hexdigest() != check["original"]:
                raise ValueError(f"Unexpected T2 input for {name}")
            target.write_bytes(data)
        subprocess.run(["git", "apply", "--no-index", "--whitespace=error",
                        str(HERE / "t2.patch")], cwd=work, check=True)
        for name, check in sums.items():
            if hashlib.sha256((work / name).read_bytes()).hexdigest() != check["candidate"]:
                raise ValueError(f"Wrong T2 result for {name}")
        work.rename(dest)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("hybrid_src", type=Path)
    cli.add_argument("llm_headers", type=Path)
    cli.add_argument("destination", type=Path)
    a = cli.parse_args()
    export(a.hybrid_src, a.llm_headers, a.destination)
