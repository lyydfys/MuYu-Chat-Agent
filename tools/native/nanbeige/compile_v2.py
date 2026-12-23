"""Compile standalone V2 graphs to distinct output files on Linux."""
import argparse
from pathlib import Path

from compile_decoder import compile_graph
from decoder import Checkpoint, Graph
from pair_v2 import pair

PROJECTIONS = {"tap":"none", "zip":"both", "kvp":"kv", "ffp":"ffn"}


def build(root, dest, name, bits):
    cp = Checkpoint(root)
    path = dest / (name + ".tflite")
    if name=="draft8_tail":
        g = Graph(8)
        x = g.input("hidden", [8,3072])
        w = cp.read("lm_head",(166144,3072),166144-16384,166144)
        g.pack([g.fc(x,w,bits)],path)
    elif name.startswith(("head", "vhd4", "tree8_", "tree16_")):
        i = int(name.split('_')[1] if name.startswith('tree') else name[4:])
        if not 0 <= i < 11:
            raise ValueError(name)
        g = Graph(int(name[4:].split("_")[0]) if name.startswith("tree") else
                  (4 if name.startswith("vhd4") else 1))
        x = g.input("hidden", [g.batch, 3072])
        start = i * 16384
        w = cp.read("lm_head", (166144, 3072), start, min(start + 16384, 166144))
        g.pack([g.fc(x, w, bits)], path)
    elif name[:3] in PROJECTIONS:
        count, batch, index = map(int, name[3:].split("_"))
        pair(cp, index, batch, path, bits, count=count, capture=True, packed=PROJECTIONS[name[:3]])
    else:
        batch, index = name.split("_")
        pair(cp, int(index), int(batch[1:]), path, bits)
    compile_graph(path)


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("root", type=Path)
    p.add_argument("dest", type=Path)
    p.add_argument("name", choices=["draft8_tail"] + [f"{key}{i}" for key in ("head", "vhd4", "tree8_", "tree16_") for i in range(11)] +
                   [f"b{b}_{i}" for b in (1, 4, 8, 16, 64, 128) for i in range(0, 22, 2)] +
                   [f"{prefix}{c}_{b}_{i}" for prefix in PROJECTIONS
                    for c in (2, 4) for b in (8, 16) for i in range(0, 23-c, 2)])
    p.add_argument("--bits", type=int, choices=[4, 8], default=8)
    args = p.parse_args()
    build(args.root, args.dest, args.name, args.bits)
