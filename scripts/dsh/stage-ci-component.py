"""Restore the external DSH archive for JVM contract tests in a fresh checkout."""

import hashlib
import json
from pathlib import Path
import struct
import subprocess
import sys
import tempfile


def stage(package: Path, assets: Path) -> None:
    lock = json.loads(Path(__file__).with_name("payload-lock.json").read_text(encoding="utf-8-sig"))
    target = assets / "dsh"
    target.mkdir(parents=True, exist_ok=True)
    with package.open("rb") as source, tempfile.TemporaryDirectory(dir=target) as tmp:
        size, = struct.unpack(">I", source.read(4))
        if not 1 <= size <= 65536:
            raise ValueError("Invalid DSH header size")
        header = source.read(size)
        signature = Path(tmp) / "signature"
        signature.write_bytes(source.read(384))
        subprocess.run(
            ["openssl", "dgst", "-sha256", "-keyform", "DER", "-verify",
             str(assets / "dsh-release.der"), "-signature", str(signature)],
            input=header, check=True
        )
        manifest = json.loads(header)["manifest"]
        archive = manifest["archive"]
        if archive["size"] != lock["payloadSize"] or archive["sha256"] != lock["payloadSha256"]:
            raise ValueError("Signed DSH release does not match the checkout")
        payload = Path(tmp) / "payload.zip"
        digest = hashlib.sha256()
        with payload.open("wb") as out:
            while block := source.read(1024 * 1024):
                digest.update(block)
                out.write(block)
        if payload.stat().st_size != archive["size"] or digest.hexdigest() != archive["sha256"]:
            raise ValueError("Invalid DSH archive")
        with (target / "MANIFEST.json").open("x", encoding="utf-8") as out:
            json.dump(manifest, out, indent=2)
        if (target / "payload.zip").exists():
            raise FileExistsError("DSH archive already staged")
        payload.rename(target / "payload.zip")


if __name__ == "__main__":
    stage(Path(sys.argv[1]), Path(__file__).resolve().parents[2] / "core/dsh-runtime/src/main/assets")
