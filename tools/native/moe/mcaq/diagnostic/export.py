"""Reproduce the isolated native diagnostic delta from an exported hybrid baseline."""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent


def check(file, expected):
    text = file.read_text(encoding="utf8")
    if hashlib.sha256(text.encode()).hexdigest() != expected:
        raise ValueError(f"Source digest mismatch: {file.name}")
    return text


def export(base, output, binary, manifest):
    if output.exists():
        raise ValueError("Choose an unused output directory")
    assets = json.loads((ROOT.parent/"baselines/qwen4-hybrid/measured.json").read_bytes())["assets"]
    info = json.loads(manifest.read_bytes())
    size = binary.stat().st_size
    if (info.get("format") != "MCAQ-S1" or info["base"] != [assets["primary"], assets["secondary"]]
            or not 0 < size <= 240*16420 or size % 16420):
        raise ValueError("Incompatible diagnostic scales")
    payload = binary.read_bytes()
    digest = hashlib.sha256(payload).digest()
    if digest.hex() != info["patch"]:
        raise ValueError("Scale digest mismatch")
    files = json.loads((HERE/"source.json").read_bytes())
    with tempfile.TemporaryDirectory(dir=output.parent) as tmp:
        stage = Path(tmp)/"src"
        for name, sums in files.items():
            source = base/name if name != "wave_test.cpp" else ROOT.parent/"baselines/qwen4-hybrid"/name
            dest = stage/name
            dest.parent.mkdir(exist_ok=True, parents=True)
            dest.write_bytes(check(source, sums["original"]).encode())
        for patch in ("sampler.patch", "runtime.patch"):
            subprocess.run(["git", "apply", "--no-index", "--whitespace=error", str(HERE/patch)],
                           cwd=stage, check=True)
        for name, sums in files.items():
            check(stage/name, sums["candidate"])
        cpp = stage/"third_party/llama.cpp/src"
        for name in ("scale_bank.hpp", "dense_penalties.hpp"):
            shutil.copyfile(ROOT/name, cpp/name)
        (cpp/"weights.hpp").write_text('extern "C" const uint8_t mcaq_s1[];\n'
            f'constexpr size_t mcaq_s1_length = {size};\n'
            'constexpr mcaq::ScaleBank::Digest mcaq_s1_digest{'+','.join(map(str,digest))+'};\n')
        (cpp/"scales.bin").write_bytes(payload)
        (cpp/"patch.S").write_text('.section .rodata\n.balign 16\n.globl mcaq_s1\n.hidden mcaq_s1\n'
                                   'mcaq_s1:\n.incbin "scales.bin"\n')
        stage.rename(output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("base", "output", "binary", "manifest"):
        parser.add_argument(name, type=Path)
    export(**vars(parser.parse_args()))
