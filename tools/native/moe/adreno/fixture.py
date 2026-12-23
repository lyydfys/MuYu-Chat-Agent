"""Extract the fixed layer-one probe fixture from a local Q3_gud-LCO file."""
import argparse
import hashlib
from pathlib import Path
import random
import struct

PARTS = {
    "table": (224514048, 150405120, "d2c5acc406de58540320f6e78bb2e7a0d20e0d7aaf00bc76ce2ea7204bc06f3e"),
    "head": (5165056, 219340800, "24e1b0c07b4da8e407f83ee8c8d09a3b4c923802c9dc48caee6cc538b8627606"),
    "weights": (980353024, 216268800, "fb2aeb918fac41da2476149dbdbeee53282e32538578b73042d075ac8ce37e72"),
    "gate": (438206464, 1310720, "92de4d65745ce448f3b3ab40ccbd3b7366110187b0883cbab1ab9b219f9ace71"),
    "bias": (437342208, 640, "8d648f660cc8d1fc3905d3f720017bc843b0def398805eaa003c10e67af76f8e"),
}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("gguf", type=Path)
    parser.add_argument("out", type=Path, help="New directory outside the source tree")
    parser.add_argument("--pipeline", action="store_true", help="Also extract the Q6_K projection and Q4_K embedding")
    args = parser.parse_args()
    with args.gguf.open("rb") as src:
        if src.read(4) != b"GGUF" or args.gguf.stat().st_size != 6819610624:
            parser.error("Expected the 6819610624-byte Q3_gud-LCO GGUF")
        data = {}
        for name, (offset, length, digest) in PARTS.items():
            if name in ("head", "table") and not args.pipeline:
                continue
            src.seek(offset)
            data[name] = src.read(length)
            if hashlib.sha256(data[name]).hexdigest() != digest:
                parser.error(f"Unexpected {name} bytes for this release")
    rng = random.Random(42)
    data["input"] = struct.pack("<73728f", *(rng.gauss(0, 0.1) for _ in range(36 * 2048)))
    args.out.mkdir(exist_ok=False)
    for name, buf in data.items():
        (args.out / name).write_bytes(buf)


if __name__ == "__main__":
    main()
