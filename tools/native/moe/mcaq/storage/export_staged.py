"""Export a staged prefetch experiment on top of an unmodified MCAQ-T2 replay."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

import export_t2

HERE = Path(__file__).resolve().parent


def export(base, llm, destination):
    if destination.exists():
        raise FileExistsError(destination)
    with tempfile.TemporaryDirectory(dir=destination.parent) as temp:
        work = Path(temp) / "src"
        export_t2.export(base, llm, work)
        subprocess.run(["git", "apply", "--no-index", "--whitespace=error",
                        str(HERE / "staged.patch")], cwd=work, check=True)
        checks = json.loads((HERE / "staged_sources.json").read_bytes())
        for name, sha in checks.items():
            if hashlib.sha256((work / name).read_bytes()).hexdigest() != sha:
                raise ValueError(f"Incorrect staged output for {name}")
        work.rename(destination)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("hybrid_src", type=Path)
    cli.add_argument("llm_headers", type=Path)
    cli.add_argument("destination", type=Path)
    args = cli.parse_args()
    export(args.hybrid_src, args.llm_headers, args.destination)
