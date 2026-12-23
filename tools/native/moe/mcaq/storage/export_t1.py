from pathlib import Path
import hashlib, json, shutil, subprocess, tempfile, argparse
HERE = Path(__file__).resolve().parent


def export(base, dest):
    if dest.exists():
        raise FileExistsError(dest)
    sums = json.loads((HERE / "sources.json").read_bytes())
    with tempfile.TemporaryDirectory(dir=dest.parent) as temp:
        work = Path(temp) / "src"
        work.mkdir()
        for name, check in sums.items():
            data = (base / name).read_text(encoding="utf8").encode()
            if hashlib.sha256(data).hexdigest() != check["original"]:
                raise ValueError(f"Unexpected hybrid baseline for {name}")
            (work / name).write_bytes(data)
        subprocess.run(["git", "apply", "--no-index", "--whitespace=error",
                        str(HERE / "runtime.patch")], cwd=work, check=True)
        for name, check in sums.items():
            if hashlib.sha256((work / name).read_bytes()).hexdigest() != check["candidate"]:
                raise ValueError(f"Wrong result for {name}")
        shutil.copyfile(HERE / "t1.hpp", work / "t1.hpp")
        work.rename(dest)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description="Export isolated MCAQ-T1 diagnostic sources")
    cli.add_argument("hybrid_src", type=Path)
    cli.add_argument("destination", type=Path)
    a = cli.parse_args()
    export(a.hybrid_src, a.destination)
