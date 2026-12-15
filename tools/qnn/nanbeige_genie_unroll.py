#!/usr/bin/env python3
"""Expand the looped Nanbeige4.3-3B checkpoint into a flat 44-layer Llama checkpoint.

Why this exists
---------------
Nanbeige4.3 executes its 22 physical decoder layers ``num_loops`` (=2) times over a
shared weight set. Every logical layer owns an independent KV cache. llama.cpp models
this with a dedicated ``nanbeige`` architecture, but QAIRT's Genie transformer
composer only understands a flat ``architecture.num_decoders`` stack, so the logical
layers have to be materialised as real weights before composition.

What this script does
---------------------
* reads the HF safetensors shards (original bf16 weights, never a GGUF dequant)
* writes ``model.layers.0..43`` where layer ``i + 22`` is a byte-identical copy of
  layer ``i`` (that is exactly the weight sharing the model performs)
* rewrites ``config.json`` as a plain ``llama`` config with 44 decoders
* copies the tokenizer assets the Genie bundle needs

What this script cannot do
--------------------------
When ``skip_loop_final_norm`` is false the real graph applies ``model.norm`` to the
residual stream *between* the two passes. The composer schema has no slot for a
mid-stack norm (one global ``operation.normalization``, one norm per block), so that
step is missing here. The output is therefore NOT bit-exact with the original model;
stage A of the runbook measures the divergence before anything is built. Never ship
this bundle while calling it equivalent.
"""

from __future__ import annotations

import argparse
import json
import shutil
import sys
from pathlib import Path

TOKENIZER_FILES = (
    "tokenizer.json",
    "tokenizer.model",
    "tokenizer_config.json",
    "special_tokens_map.json",
    "added_tokens.json",
    "generation_config.json",
)


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--src", type=Path, required=True, help="原始 HF 目录（22 层，bf16 safetensors）")
    parser.add_argument("--out", type=Path, required=True, help="展开后的输出目录（约 2 倍体积）")
    parser.add_argument("--shard-gb", type=float, default=4.0, help="输出单个 safetensors 分片上限，默认 4GB")
    parser.add_argument("--overwrite", action="store_true", help="输出目录已存在时清空重建")
    return parser.parse_args()


def read_shard_index(src: Path) -> dict[str, Path]:
    """name -> safetensors file that owns it."""
    index_path = src / "model.safetensors.index.json"
    if index_path.exists():
        weight_map = json.loads(index_path.read_text())["weight_map"]
        return {name: src / shard for name, shard in weight_map.items()}
    single = src / "model.safetensors"
    if not single.exists():
        raise SystemExit(f"{src} 下既没有 model.safetensors.index.json 也没有 model.safetensors")
    from safetensors import safe_open

    with safe_open(str(single), framework="pt") as handle:
        return {name: single for name in handle.keys()}


def split_layer_name(name: str) -> tuple[int | None, str]:
    """'model.layers.7.self_attn.q_proj.weight' -> (7, 'model.layers.{}.self_attn.q_proj.weight')."""
    marker = "model.layers."
    if not name.startswith(marker):
        return None, name
    rest = name[len(marker):]
    index_text, _, tail = rest.partition(".")
    if not index_text.isdigit():
        return None, name
    return int(index_text), f"{marker}{{}}.{tail}"


def main() -> int:
    args = parse_args()
    try:
        import torch  # noqa: F401  (framework for safetensors bf16 support)
        from safetensors import safe_open
        from safetensors.torch import save_file
    except ImportError as error:
        raise SystemExit(f"需要 torch 与 safetensors：{error}")

    src, out = args.src.resolve(), args.out.resolve()
    source_config = json.loads((src / "config.json").read_text())
    physical_layers = int(source_config["num_hidden_layers"])
    loops = int(source_config.get("num_loops", 1) or 1)
    logical_layers = physical_layers * loops
    if loops < 2:
        raise SystemExit(f"{src} 的 num_loops={loops}，不需要展开")

    if out.exists():
        if not args.overwrite:
            raise SystemExit(f"{out} 已存在；确认要重建请加 --overwrite")
        shutil.rmtree(out)
    out.mkdir(parents=True)

    owners = read_shard_index(src)
    handles: dict[Path, object] = {}

    def load(name: str):
        shard = owners[name]
        if shard not in handles:
            handles[shard] = safe_open(str(shard), framework="pt")
        return handles[shard].get_tensor(name)

    layer_tensors: dict[int, list[str]] = {index: [] for index in range(physical_layers)}
    global_tensors: list[str] = []
    for name in owners:
        index, _ = split_layer_name(name)
        if index is None:
            global_tensors.append(name)
        else:
            if index >= physical_layers:
                raise SystemExit(f"{name} 的层号 {index} 超过 num_hidden_layers={physical_layers}")
            layer_tensors[index].append(name)

    shard_limit = int(args.shard_gb * (1 << 30))
    pending: dict[str, object] = {}
    pending_bytes = 0
    written_shards: list[str] = []
    written_bytes = 0

    def log(message: str) -> None:
        # flush 是必须的：stdout 被重定向到文件或管道时是块缓冲，不 flush 会整轮无输出。
        print(message, flush=True)

    def flush() -> None:
        nonlocal pending, pending_bytes, written_bytes
        if not pending:
            return
        # Provisional name; QAIRT's load_some_model only globs model-00001-of-*.safetensors,
        # so the final rename fixes both the prefix and the shard count.
        shard_name = f"part-{len(written_shards) + 1:05d}.safetensors"
        save_file(pending, str(out / shard_name), metadata={"format": "pt"})
        written_bytes += pending_bytes
        log(f"[shard] {shard_name}  {pending_bytes / (1 << 30):.2f} GB  "
            f"({len(pending)} tensors)  累计 {written_bytes / (1 << 30):.2f} GB")
        written_shards.append(shard_name)
        pending = {}
        pending_bytes = 0

    def emit(name: str, tensor) -> None:
        nonlocal pending_bytes
        # clone() is required: the duplicated loop layers read the same source tensor, and
        # safetensors refuses to write two names that share one storage.
        pending[name] = tensor.detach().clone()
        pending_bytes += tensor.numel() * tensor.element_size()
        if pending_bytes >= shard_limit:
            flush()

    log(f"[plan] 原始 {src}")
    log(f"[plan] 输出 {out}")
    log(f"[plan] {physical_layers} 物理层 x {loops} loops = {logical_layers} 逻辑层，"
        f"分片上限 {args.shard_gb:.1f} GB")

    for name in sorted(global_tensors):
        log(f"[global] 读取 {name}")
        emit(name, load(name))

    for physical in range(physical_layers):
        log(f"[layer] 读取物理层 {physical}/{physical_layers - 1}")
        for name in layer_tensors[physical]:
            tensor = load(name)
            _, template = split_layer_name(name)
            for loop in range(loops):
                emit(template.format(physical + loop * physical_layers), tensor)
        log(f"[layer] 物理层 {physical} -> 逻辑层 "
            f"{physical} .. {physical + (loops - 1) * physical_layers}")
    flush()

    weight_map: dict[str, str] = {}
    total_bytes = 0
    for index, provisional in enumerate(written_shards, start=1):
        final = f"model-{index:05d}-of-{len(written_shards):05d}.safetensors"
        (out / provisional).rename(out / final)
        total_bytes += (out / final).stat().st_size
        with safe_open(str(out / final), framework="pt") as handle:
            for key in handle.keys():
                weight_map[key] = final
    (out / "model.safetensors.index.json").write_text(
        json.dumps({"metadata": {"total_size": total_bytes}, "weight_map": weight_map}, indent=2)
    )

    flat_config = dict(source_config)
    flat_config["architectures"] = ["LlamaForCausalLM"]
    flat_config["model_type"] = "llama"
    flat_config["num_hidden_layers"] = logical_layers
    flat_config["auto_map"] = {}
    for key in ("num_loops", "skip_loop_final_norm", "loop_loss_weights"):
        flat_config.pop(key, None)
    (out / "config.json").write_text(json.dumps(flat_config, indent=2))

    for name in TOKENIZER_FILES:
        source = src / name
        if source.exists():
            shutil.copy2(source, out / name)

    log("")
    log(f"完成：{out}")
    log(f"  物理层 {physical_layers} x num_loops {loops} = 逻辑层 {logical_layers}")
    log(f"  分片 {len(written_shards)} 个，张量 {len(weight_map)} 个，"
        f"共 {total_bytes / (1 << 30):.2f} GB")
    log("  注意：loop 边界的 model.norm 未复现，先跑 runbook 的 Stage A 数值对齐再继续。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
