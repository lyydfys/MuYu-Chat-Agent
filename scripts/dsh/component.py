"""Produce an independently signed, streamable MCA DSH package (requires cryptography)."""
import argparse
import hashlib
import json
import os
import shutil
import struct
from pathlib import Path
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import padding, rsa

ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / "core/dsh-runtime/src/main/assets"
PUBLIC = ASSETS / "dsh-release.der"
PRIVATE = Path(os.getenv("MCA_DSH_SIGNING_KEY", Path.home() / ".mca-signing/dsh-release.pem"))


def init_key():
    if PUBLIC.exists() or PRIVATE.exists():
        raise ValueError("Never overwrite the pinned signing identity")
    key = rsa.generate_private_key(public_exponent=65537, key_size=3072)
    PRIVATE.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    with PRIVATE.open("xb") as stream:
        os.chmod(PRIVATE, 0o600)
        stream.write(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                       serialization.NoEncryption()))
    PUBLIC.write_bytes(key.public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo))


def export(out, channel, revision):
    key = serialization.load_pem_private_key(PRIVATE.read_bytes(), password=None)
    payload = ASSETS / "dsh/payload.zip"
    manifest = json.loads((ASSETS / "dsh/MANIFEST.json").read_text(encoding="utf-8-sig"))
    with payload.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    if digest != manifest["archive"]["sha256"] or payload.stat().st_size != manifest["archive"]["size"]:
        raise ValueError("Invalid staged DSH payload")
    if revision < 1 or (channel == "stable" and "-rc" in manifest["payloadVersion"]):
        raise ValueError("Invalid revision or prerelease channel")
    meta = json.dumps(dict(format="MCA-DSH-1", channel=channel, revision=revision,
                           hostApi=1, manifest=manifest), separators=(",", ":")).encode()
    sig = key.sign(meta, padding.PKCS1v15(), hashes.SHA256())
    serialization.load_der_public_key(PUBLIC.read_bytes()).verify(sig, meta, padding.PKCS1v15(), hashes.SHA256())
    if len(meta) > 65536 or len(sig) != 384:
        raise ValueError("Unexpected header size")
    header = struct.pack(">I", len(meta)) + meta + sig
    out.mkdir(parents=True, exist_ok=True)
    target = out / (hashlib.sha256(header).hexdigest() + ".mcadsh")
    with target.with_suffix(".tmp").open("wb") as stream, payload.open("rb") as data:
        stream.write(header)
        shutil.copyfileobj(data, stream)
    target.with_suffix(".tmp").replace(target)
    (out / (channel + ".index")).write_bytes(header)
    print(manifest["payloadVersion"], target.name, target.stat().st_size)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--init", action="store_true")
    parser.add_argument("--out", type=Path)
    parser.add_argument("--channel", choices=["stable", "preview"], default="preview")
    parser.add_argument("--revision", type=int)
    args = parser.parse_args()
    if args.init:
        init_key()
    elif args.out and args.revision:
        export(args.out, args.channel, args.revision)
    else:
        parser.error("specify --out and --revision")
