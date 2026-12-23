"""Compile the physical layers and vocabulary shards one at a time."""
import argparse
import hashlib
from pathlib import Path
import subprocess
import sys
import time

from decoder import Checkpoint, Graph, layer

SHA256 = (
    "77c7bb12fccd97c6a8df862029a2433519b4d183222450f8f0627dcd7420fe5f",
    "eb7d0fdba95d4491c6da9473099b5143964d398a0c68510def3ac0c3027b2405",
)


def verify(root):
    for i, expected in enumerate(SHA256, 1):
        with (root/f"model-{i:05d}-of-00002.safetensors").open("rb") as f:
            if hashlib.file_digest(f,"sha256").hexdigest() != expected:
                raise ValueError(f"corrupt checkpoint shard {i}")


def head(cp, index, dest):
    g = Graph()
    x = g.input("hidden",[1,3072])
    start = index * 16384
    rows = cp.read("lm_head",(166144,3072),start,min(start+16384,166144))
    g.pack([g.fc(x,rows,8)],dest)


def compile_graph(dest, expected=None):
    compiler = Path(__file__).with_name("compile.sh")
    if sys.platform == "win32":
        command = ["wsl.exe","--","bash",compiler.relative_to(Path.cwd()).as_posix(),dest.as_posix()]
    else:
        command = ["bash",str(compiler),str(dest)]
    if expected is not None:
        if type(expected)!=int or expected<1:
            raise ValueError("invalid graph size")
        command.extend(["--draft-ops",str(expected)])
    subprocess.run(command,check=True,timeout=300)
    dest.unlink()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("root",type=Path)
    args = parser.parse_args()
    verify(args.root)
    cp = Checkpoint(args.root)
    for i in range(22):
        dest = args.root/f"layer{i}.tflite"
        layer(cp,i,128,dest,4)
        compile_graph(dest)
    for i in range(11):
        dest = args.root/f"head{i}.tflite"
        head(cp,i,dest)
        compile_graph(dest)


if __name__ == "__main__":
    main()
