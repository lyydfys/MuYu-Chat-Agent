"""Read-only, per-token diagnostic of fixed training-only vocabulary masks."""
from collections import Counter
import re
import struct
import argparse
from pathlib import Path

import numpy as np
from radix_model import RUNS, VOCAB, ROOT, TARGET_FILES, read_json, save_json, digest, require_hash, validate_receipt
from build_cache import cached
from verify_target import skip, string, number


def decode_table(path):
    # GPT-2 byte alphabet used by the Qwen BPE tokenizer.
    alphabet = list(range(33, 127)) + list(range(161, 173)) + list(range(174, 256))
    missing = sorted(set(range(256)) - set(alphabet))
    inverse = {chr(i): i for i in alphabet}
    inverse.update({chr(i+256): b for i, b in enumerate(missing)})
    with path.open("rb") as f:
        magic, version, _, fields = struct.unpack("<4sIQQ", f.read(24))
        if magic != b"GGUF" or version != 3:
            raise ValueError("invalid tokenizer")
        for _ in range(fields):
            name = string(f)
            kind = number(f, "<I")
            if name != b"tokenizer.ggml.tokens":
                skip(f, kind)
                continue
            if kind != 9 or struct.unpack("<IQ", f.read(12)) != (8, VOCAB):
                raise ValueError("incorrect vocabulary size")
            result = []
            for i in range(VOCAB):
                s = string(f).decode()
                if all(c in inverse for c in s):
                    s = bytes(inverse[c] for c in s).decode(errors="replace")
                result.append(s)
            return result
    raise ValueError("missing vocabulary")


def classify(s):
    if not s.strip():
        return "space"
    if re.search(r"[\u3400-\u9fff]", s):
        return "CJK"
    if not s.isascii():
        return "other_unicode_or_fragment"
    if re.search("[A-Za-z]", s):
        return "latin_or_identifier"
    if re.search("[0-9]", s):
        return "number"
    return "punctuation"


def audit(args):
    validate_receipt(ROOT / "verified-target.json")
    labels = decode_table(Path(TARGET_FILES[0]["path"]))
    doc = read_json(args.vocab / "selection.json")
    manifest = read_json(args.data / "manifest.json")
    dev = {r["name"]: r["family"] for r in manifest["dev"]}
    if set(dev) & set(doc["tasks"]) or not set(doc["tasks"]) <= {r["name"] for r in manifest["train"]}:
        raise ValueError("unexpected vocabulary fit split")
    counts = {}
    for name, d in cached(args.data, "dev"):
        g = dev[name]
        counts.setdefault(g, Counter()).update(d["observed"][:, 0].tolist())
    output = dict(teacher=TARGET_FILES[0]["sha256"], selection=digest(args.vocab / "selection.json"),
                  cache=digest(args.data / "manifest.json"), code=digest(Path(__file__)), results={})
    for name, sha in doc["files"].items():
        path = args.vocab / name
        require_hash(path, sha)
        ids = np.load(path, allow_pickle=False)
        if ids.ndim != 1 or ids.min() < 0 or ids.max() >= VOCAB or not (np.diff(ids) > 0).all():
            raise ValueError("bad vocabulary mask")
        use = set(ids.tolist())
        results = {}
        for family, all_ids in counts.items():
            lost = Counter({i: c for i, c in all_ids.items() if i not in use})
            groups = Counter()
            for token, n in lost.items():
                groups[classify(labels[token])] += n
            results[family] = dict(tokens=all_ids.total(), missing=lost.total(), categories=groups,
                                   most_common=[(t, labels[t], n) for t, n in lost.most_common(12)])
        output["results"][name] = results
        print(name, results.get("long_svg"), flush=True)
    save_json(args.out, output)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--data", type=Path, default=RUNS / "aligned01")
    p.add_argument("--vocab", type=Path, default=RUNS / "ids")
    p.add_argument("--out", type=Path, default=RUNS / "coverage-audit.json")
    audit(p.parse_args())
