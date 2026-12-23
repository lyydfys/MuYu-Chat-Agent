"""Nanbeige4.3-3B first-layer K/V AOT probe. No model or runtime downloads."""
import argparse
import hashlib
from pathlib import Path

import flatbuffers
import numpy as np
import tflite as t

# BF16 ranges from model-00001-of-00002.safetensors at upstream 2840e39d.
HASHES = {
    "k": "aabf591e240f9ece3d54c2045fede90a13b778ffacc8ee79179c5a8645d5959c",
    "v": "f735a8badf3ca4f745e268aa34c56a1a8e9e1ca5e96108636ba5b1d4b20a69a3",
}


def weights(folder):
    rows = []
    for name, digest in HASHES.items():
        data = (folder / (name + ".bf16")).read_bytes()
        if hashlib.sha256(data).hexdigest() != digest:
            raise ValueError(f"{name} weight mismatch")
        u = np.frombuffer(data, "<u2").astype("<u4")
        rows.append((u << 16).view("<f4").reshape(1024, 3072))
    return np.concatenate(rows)


def quantize(w, bits):
    if bits == 32:
        return w.tobytes(), None, w
    limit = (1 << (bits - 1)) - 1
    scales = np.max(np.abs(w), axis=1).clip(min=1e-12) / limit
    values = np.rint(w / scales[:, None]).clip(-limit, limit).astype(np.int8)
    ref = values * scales[:, None]
    if bits == 4:
        values = (values[:, ::2] & 15) | (values[:, 1::2] << 4)
    return values.tobytes(), scales, ref


def build(w, tokens, bits=32, pair=False):
    builder = flatbuffers.Builder(w.nbytes + 4096)

    def table(name, **fields):
        getattr(t, name + "Start")(builder)
        for key, value in fields.items():
            getattr(t, name + "Add" + key)(builder, value)
        return getattr(t, name + "End")(builder)

    def offsets(items):
        builder.StartVector(4, len(items), 4)
        for item in reversed(items):
            builder.PrependUOffsetTRelative(item)
        return builder.EndVector()

    def indices(seq):
        return builder.CreateNumpyVector(np.array(seq, dtype="<i4"))

    data, scales, ref = quantize(w, bits)
    raw = [table("Buffer"), table("Buffer", Data=builder.CreateByteVector(data))]
    if pair:
        raw.append(table("Buffer", Data=builder.CreateByteVector(bytes(4))))
    buffers = offsets(raw)
    tensors = []
    rows = tokens * (2 if pair else 1)
    specs = [("hidden", [rows, 3072], 0), ("kv_weight", w.shape, 1), ("kv", [rows, 2048], 0)]
    if pair:
        specs.extend([("axis", [], 2), ("first", [tokens, 3072], 0),
                      ("second", [tokens, 3072], 0), ("kv_first", [tokens, 2048], 0),
                      ("kv_second", [tokens, 2048], 0)])
    for name, shape, buf in specs:
        kind = t.TensorType.INT32 if buf == 2 else t.TensorType.FLOAT32
        opts = {}
        if buf == 1 and scales is not None:
            kind = t.TensorType.INT4 if bits == 4 else t.TensorType.INT8
            opts["Quantization"] = table("QuantizationParameters",
                Scale=builder.CreateNumpyVector(scales.astype("<f4")),
                ZeroPoint=builder.CreateNumpyVector(np.zeros(len(scales), dtype="<i8")),
                QuantizedDimension=0)
        tensors.append(table("Tensor", Shape=indices(shape), Type=kind,
                             Buffer=buf, Name=builder.CreateString(name), HasRank=True, **opts))
    fc = t.BuiltinOperator.FULLY_CONNECTED
    def code(number, version=1):
        return table("OperatorCode", BuiltinCode=number, DeprecatedBuiltinCode=number, Version=version)

    def op(index, inputs, outputs, options, **fields):
        return table("Operator", OpcodeIndex=index, Inputs=indices(inputs), Outputs=indices(outputs),
                     BuiltinOptionsType=getattr(t.BuiltinOptions, options),
                     BuiltinOptions=table(options, **fields))

    kinds = [code(fc, {32: 1, 8: 9, 4: 10}[bits])]
    if pair:
        kinds.extend([code(t.BuiltinOperator.SPLIT), code(t.BuiltinOperator.CONCATENATION)])
        # Both projection ops reference tensor 1. Independent activations model
        # the two loop inputs. This probe does not implement attention or KV writes.
        operations = [op(1, [3, 0], [4, 5], "SplitOptions", NumSplits=2),
                      op(0, [4, 1, -1], [6], "FullyConnectedOptions"),
                      op(0, [5, 1, -1], [7], "FullyConnectedOptions"),
                      op(2, [6, 7], [2], "ConcatenationOptions", Axis=0)]
    else:
        operations = [op(0, [0, 1, -1], [2], "FullyConnectedOptions")]
    codes, ops = offsets(kinds), offsets(operations)
    graph = table("SubGraph", Tensors=offsets(tensors), Inputs=indices([0]), Outputs=indices([2]),
                  Operators=ops, Name=builder.CreateString("kv_projection"))
    model = table("Model", Version=3, OperatorCodes=codes, Subgraphs=offsets([graph]), Buffers=buffers)
    builder.Finish(model, file_identifier=b"TFL3")
    return builder.Output(), ref


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("folder", type=Path)
    parser.add_argument("--bits", type=int, choices=[4, 8, 32], default=32)
    parser.add_argument("--pair", action="store_true")
    args = parser.parse_args()
    w = weights(args.folder)
    for tokens in (1, 16):
        count = tokens * (2 if args.pair else 1)
        x = np.random.default_rng(43 + tokens).standard_normal((count, 3072)).astype("<f4")
        prefix = "pair" if args.pair else "kv"
        path = args.folder / f"{prefix}{tokens}_w{args.bits}"
        model, ref = build(w, tokens, args.bits, args.pair)
        x.tofile(path.with_suffix(".input"))
        target = x @ w.T
        quantized = x @ ref.T
        print(path, "weight quantization relative L2", np.linalg.norm(quantized-target)/np.linalg.norm(target))
        quantized.tofile(path.with_suffix(".ref"))
        path.with_suffix(".tflite").write_bytes(model)


if __name__ == "__main__":
    main()
