#!/usr/bin/env python3
"""S2：把 S1 的 dense 专家权重导出成单文件学生 GGUF。

教师 Qwen4-35B-A3B 共 41 块，只取前 40 层主干：
  - 主干张量（token_embd / output / output_hc_* / hc_* / attn_* / ssm_* / indexer.* /
    shared expert）按原始量化类型逐字节复制，不重新量化；
  - 每层 ffn_gate_inp 与 ffn_gate/up/down_exps 换成 S1 训练出的 1 个 4096 宽专家，
    默认量化成 Q8_0；
  - per_layer_token_embd、blk.N.ple_*、blk.40.*（MTP/nextn）与 split.* 都不导出；
  - 元数据覆盖成 40 层 dense 版本（expert=1/1、expert_ffn=4096、shared=512、
    feed_forward=4096、nextn=0、recurrent/compress 数组截到 40 项）。

产物是单文件学生 GGUF，可直接交给 validate_student_spec.py --gguf 与 llama-cli 冒烟。

用法：
  python export_student_gguf.py --teacher <教师分片1> --out <学生.gguf>
"""

from __future__ import annotations

import argparse
import json
import re
import shutil
import sys
from pathlib import Path

import numpy as np

_DEFAULT_GGUF_PY = Path(__file__).resolve().parents[2] / "third_party" / "llama.cpp" / "gguf-py"

# 每层被 dense 权重替换的四个张量
_REPLACED_SUFFIX = (
    "ffn_gate_inp.weight",
    "ffn_gate_exps.weight",
    "ffn_up_exps.weight",
    "ffn_down_exps.weight",
)
_META_DROP_PREFIX = ("GGUF.", "split.", "qwen4exp.ple.", "quantize.imatrix.")
_META_DROP_KEYS = {
    "general.architecture",
    "general.file_type",
    "general.quantized_by",
    "general.repo_url",
    "qwen4exp.embedding_length_per_layer_input",
}


def _load_gguf(gguf_py: Path):
    sys.path.insert(0, str(gguf_py))
    from gguf import (  # noqa: WPS433
        GGMLQuantizationType,
        GGUFReader,
        GGUFValueType,
        GGUFWriter,
        quants,
    )
    return GGUFReader, GGUFWriter, GGUFValueType, GGMLQuantizationType, quants


def _shard_paths(first: Path) -> list[Path]:
    match = re.search(r"-(\d{5})-of-(\d{5})\.gguf$", first.name)
    if not match:
        return [first]
    total = int(match.group(2))
    return [
        first.with_name(re.sub(r"-\d{5}-of-\d{5}\.gguf$", f"-{i:05d}-of-{total:05d}.gguf", first.name))
        for i in range(1, total + 1)
    ]


def _to_python(value):
    if isinstance(value, np.generic):
        return value.item()
    if isinstance(value, list):
        return [_to_python(v) for v in value]
    return value


def _metadata_plan(reader, spec: dict, value_type) -> list[tuple]:
    student = spec["student"]
    ffn = student["ffn"]
    layers = student["layer_count"]
    full = set(student["full_attention_layers"])
    ratio = student["indexer"]["compress_ratio"]
    # 学生不带 MTP：recurrent 与 compress 数组都要截掉教师末尾的 blk.40 项
    overrides = {
        "qwen4exp.block_count": (layers, value_type.UINT32, None),
        "qwen4exp.expert_count": (ffn["expert_count"], value_type.UINT32, None),
        "qwen4exp.expert_used_count": (ffn["expert_used_count"], value_type.UINT32, None),
        "qwen4exp.expert_feed_forward_length": (ffn["expert_ffn_length"], value_type.UINT32, None),
        "qwen4exp.expert_shared_feed_forward_length": (ffn["shared_expert_ffn_length"], value_type.UINT32, None),
        "qwen4exp.feed_forward_length": (ffn["feed_forward_length"], value_type.UINT32, None),
        "qwen4exp.nextn_predict_layers": (0, value_type.UINT32, None),
        "qwen4exp.attention.recurrent_layers": (
            [i not in full for i in range(layers)], value_type.ARRAY, value_type.BOOL,
        ),
        "qwen4exp.attention.compress_ratios": (
            [ratio if i in full else 0 for i in range(layers)], value_type.ARRAY, value_type.UINT32,
        ),
        "general.name": (spec["name"], value_type.STRING, None),
        "general.size_label": ("1x3B", value_type.STRING, None),
    }

    plan = []
    for key, field in reader.fields.items():
        if key in overrides or key in _META_DROP_KEYS or key.startswith(_META_DROP_PREFIX):
            continue
        types = field.types
        plan.append((
            key,
            _to_python(field.contents()),
            types[0],
            types[1] if len(types) > 1 else None,
        ))
    for key, (value, vtype, sub) in overrides.items():
        plan.append((key, value, vtype, sub))
    return plan


def _raw_entry(path: Path, reader, tensor, quants) -> dict:
    np_shape = tuple(int(v) for v in tensor.shape)[::-1]
    byte_shape = quants.quant_shape_to_byte_shape(np_shape, tensor.tensor_type)
    nbytes = int(np.prod(byte_shape))
    if nbytes != int(tensor.n_bytes):
        raise SystemExit(
            f"{tensor.name} 字节数不符：按形状算 {nbytes}，文件记录 {tensor.n_bytes}"
        )
    return {
        "kind": "raw",
        "name": tensor.name,
        "shape": byte_shape,
        "dtype": tensor.tensor_type,
        "nbytes": nbytes,
        "path": path,
        "abs_offset": int(tensor.data_offset),
    }


def _npz_path(layer: int, npz_dir: Path, fallback_dir: Path) -> tuple[Path | None, str]:
    name = f"blk_{layer:02d}.npz"
    first = npz_dir / name
    if first.is_file():
        return first, "s1"
    second = fallback_dir / name
    if second.is_file():
        return second, "s0"
    return None, "missing"


def _dense_entries(layer: int, npz_dir: Path, fallback_dir: Path, spec: dict,
                   qtype, ggml_type, quants) -> tuple[list[dict], str]:
    path, origin = _npz_path(layer, npz_dir, fallback_dir)
    if path is None:
        raise SystemExit(f"第 {layer} 层缺少 dense 权重（{npz_dir} 与 {fallback_dir} 都没有）")
    student = spec["student"]
    hidden = student["hidden_size"]
    n_ff = student["ffn"]["expert_ffn_length"]
    prefix = f"blk.{layer}."
    layout = (
        ("ffn_gate_inp.weight", "router", (1, hidden), ggml_type.F32),
        ("ffn_gate_exps.weight", "gate", (1, n_ff, hidden), qtype),
        ("ffn_up_exps.weight", "up", (1, n_ff, hidden), qtype),
        ("ffn_down_exps.weight", "down", (1, hidden, n_ff), qtype),
    )
    entries = []
    for suffix, key, shape, dtype in layout:
        byte_shape = quants.quant_shape_to_byte_shape(shape, dtype)
        entries.append({
            "kind": "dense",
            "name": prefix + suffix,
            "shape": byte_shape,
            "dtype": dtype,
            "nbytes": int(np.prod(byte_shape)),
            "npz": path,
            "key": key,
            "expect": shape,
            "origin": origin,
        })
    return entries, origin


def _tensor_plan(paths: list[Path], readers, spec: dict, npz_dir: Path, fallback_dir: Path,
                 qtype, ggml_type, quants) -> tuple[list[dict], dict[int, str]]:
    layers = spec["student"]["layer_count"]
    plan: list[dict] = []
    dense_layers: set[int] = set()
    origins: dict[int, str] = {}
    for path, reader in zip(paths, readers):
        for tensor in reader.tensors:
            name = tensor.name
            if name.startswith("per_layer_token_embd") or ".ple_" in name:
                continue
            if not name.startswith("blk."):
                plan.append(_raw_entry(path, reader, tensor, quants))
                continue
            layer = int(name.split(".")[1])
            if layer >= layers:
                continue
            suffix = name.split(".", 2)[2]
            if suffix in _REPLACED_SUFFIX:
                if layer not in dense_layers:
                    dense_layers.add(layer)
                    entries, origin = _dense_entries(layer, npz_dir, fallback_dir, spec,
                                                     qtype, ggml_type, quants)
                    plan.extend(entries)
                    origins[layer] = origin
                continue
            plan.append(_raw_entry(path, reader, tensor, quants))
    missing = sorted(set(range(layers)) - dense_layers)
    if missing:
        raise SystemExit(f"缺少 dense FFN 层：{missing}")
    return plan, origins


class _NpzCache:
    """按层顺序写盘，同一层的四个张量只读一次 npz。"""

    def __init__(self) -> None:
        self.path: Path | None = None
        self.data: dict[str, np.ndarray] = {}

    def get(self, path: Path) -> dict[str, np.ndarray]:
        if self.path != path:
            with np.load(path) as npz:
                self.data = {key: np.array(npz[key]) for key in npz.files}
            self.path = path
        return self.data


def _payload(entry: dict, cache: _NpzCache, quants) -> np.ndarray:
    if entry["kind"] == "raw":
        return np.memmap(
            entry["path"], dtype=np.uint8, mode="r",
            offset=entry["abs_offset"], shape=(entry["nbytes"],),
        )
    array = cache.get(entry["npz"]).get(entry["key"])
    if array is None:
        raise SystemExit(f"{entry['npz']} 缺少键 {entry['key']}")
    if tuple(array.shape) != tuple(entry["expect"]):
        raise SystemExit(f"{entry['name']} 形状不符：{array.shape} != {entry['expect']}")
    dtype = entry["dtype"]
    if dtype.name in ("F32", "F16"):
        cast = np.float32 if dtype.name == "F32" else np.float16
        return np.ascontiguousarray(array.astype(cast)).view(np.uint8).reshape(-1)
    return quants.quantize(array.astype(np.float32), dtype).reshape(-1)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--teacher", required=True, type=Path, help="教师 GGUF 第一个分片")
    parser.add_argument("--out", required=True, type=Path, help="学生 GGUF 输出路径（单文件）")
    parser.add_argument("--spec", type=Path,
                        default=Path(__file__).with_name("student_qwen4_3b_a.json"))
    parser.add_argument("--npz-dir", type=Path, required=True, help="S1 逐层 dense 权重目录")
    parser.add_argument("--fallback-dir", type=Path, default=None,
                        help="S1 缺层时回退的 S0 合并目录（默认与 --npz-dir 相同）")
    parser.add_argument("--ffn-quant", default="Q8_0", choices=["Q8_0", "Q4_0", "F16"])
    parser.add_argument("--gguf-py", type=Path, default=_DEFAULT_GGUF_PY)
    parser.add_argument("--force", action="store_true", help="允许覆盖已存在的输出文件")
    args = parser.parse_args()

    reader_cls, writer_cls, value_type, ggml_type, quants = _load_gguf(args.gguf_py)
    spec = json.loads(args.spec.read_text(encoding="utf-8"))
    qtype = getattr(ggml_type, args.ffn_quant)

    paths = _shard_paths(args.teacher)
    missing_shards = [str(p) for p in paths if not p.is_file()]
    if missing_shards:
        raise SystemExit(f"教师分片缺失：{missing_shards}")
    readers = [reader_cls(str(p)) for p in paths]

    if args.out.exists() and not args.force:
        raise SystemExit(f"{args.out} 已存在；确认覆盖请加 --force")
    args.out.parent.mkdir(parents=True, exist_ok=True)

    fallback_dir = args.fallback_dir or args.npz_dir
    plan, origins = _tensor_plan(paths, readers, spec, args.npz_dir, fallback_dir,
                                 qtype, ggml_type, quants)
    metadata = _metadata_plan(readers[0], spec, value_type)

    total_bytes = sum(entry["nbytes"] for entry in plan)
    dense_bytes = sum(e["nbytes"] for e in plan if e["kind"] == "dense")
    free = shutil.disk_usage(args.out.parent).free
    if free < total_bytes * 1.05:
        raise SystemExit(f"磁盘空间不足：需要约 {total_bytes / 2**30:.2f} GB，可用 {free / 2**30:.2f} GB")

    name_counts: dict[str, int] = {}
    for entry in plan:
        name_counts[entry["kind"]] = name_counts.get(entry["kind"], 0) + 1
    print(f"教师分片：{[p.name for p in paths]}")
    print(f"张量：{len(plan)}（复制 {name_counts.get('raw', 0)}，dense {name_counts.get('dense', 0)}）"
          f"  预计 {total_bytes / 2**30:.2f} GB（dense {dense_bytes / 2**30:.2f} GB，{args.ffn_quant}）")
    print(f"元数据：{len(metadata)} 项")
    fallback_layers = sorted(layer for layer, origin in origins.items() if origin != "s1")
    if fallback_layers:
        print(f"注意：第 {fallback_layers} 层用 S0 合并权重（S1 未训练该层），不是蒸馏结果")

    writer = writer_cls(args.out, "qwen4exp", use_temp_file=False)
    for key, value, vtype, sub in metadata:
        writer.add_key_value(key, value, vtype, sub)
    for entry in plan:
        writer.add_tensor_info(entry["name"], entry["shape"], np.uint8,
                               entry["nbytes"], raw_dtype=entry["dtype"])
    writer.write_header_to_file()
    writer.write_kv_data_to_file()
    writer.write_ti_data_to_file()

    cache = _NpzCache()
    written = 0
    for index, entry in enumerate(plan, 1):
        data = _payload(entry, cache, quants)
        if data.nbytes != entry["nbytes"]:
            raise SystemExit(f"{entry['name']} 写入字节数不符：{data.nbytes} != {entry['nbytes']}")
        writer.write_tensor_data(data)
        del data
        written += entry["nbytes"]
        if index % 50 == 0 or index == len(plan):
            print(f"  写入 {index}/{len(plan)}，{written / 2**30:.2f} GB", flush=True)
    writer.close()

    size = args.out.stat().st_size
    print(f"完成：{args.out}  {size / 2**30:.2f} GB  张量 {len(plan)}  元数据 {len(metadata)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
