"""Single-position grouped attention. K and V contain valid positions only."""
from pathlib import Path
import sys

import flatbuffers
import numpy as np
import tflite as t


def reference(packed):
    count = (packed.shape[1] - 6) // 2
    q, k, v = np.split(packed, [6, 6 + count], axis=1)
    logits = (q @ k.transpose(0, 2, 1)) * np.float32(128 ** -0.5)
    exp = np.exp(logits - logits.max(axis=2, keepdims=True))
    return (exp / exp.sum(axis=2, keepdims=True)) @ v


def graph(count):
    b = flatbuffers.Builder(4096)

    def table(name, **fields):
        getattr(t, name + "Start")(b)
        for key, value in fields.items():
            getattr(t, name + "Add" + key)(b, value)
        return getattr(t, name + "End")(b)

    def vec(items):
        b.StartVector(4, len(items), 4)
        for item in reversed(items):
            b.PrependUOffsetTRelative(item)
        return b.EndVector()

    def ints(seq):
        return b.CreateNumpyVector(np.array(seq, dtype="<i4"))

    def const(data, dtype="<i4"):
        return table("Buffer", Data=b.CreateByteVector(np.array(data, dtype=dtype).tobytes()))

    buffers = vec([table("Buffer"), const([6, count, count]), const(1), const(128 ** -0.5, "<f4")])
    q = [8, 6, 128]
    kv = [8, count, 128]
    score = [8, 6, count]
    specs = [("packed", [8, 6 + count * 2, 128], 0), ("sizes", [3], 1), ("axis", [], 2),
             ("q", q, 0), ("k", kv, 0), ("v", kv, 0), ("qk", score, 0),
             ("scale", [], 3), ("scores", score, 0), ("probs", score, 0), ("out", q, 0)]
    tensors = []
    for name, shape, idx in specs:
        kind = t.TensorType.INT32 if idx in (1, 2) else t.TensorType.FLOAT32
        tensors.append(table("Tensor", Shape=ints(shape), Type=kind, Buffer=idx,
                             Name=b.CreateString(name), HasRank=True))
    codes = []
    ops = []

    def op(name, inputs, outputs, options, **fields):
        number = getattr(t.BuiltinOperator, name)
        codes.append(table("OperatorCode", BuiltinCode=number,
                           DeprecatedBuiltinCode=min(127, number), Version=1))
        ops.append(table("Operator", OpcodeIndex=len(codes)-1, Inputs=ints(inputs),
                         Outputs=ints(outputs), BuiltinOptionsType=getattr(t.BuiltinOptions, options),
                         BuiltinOptions=table(options, **fields)))

    op("SPLIT_V", [0, 1, 2], [3, 4, 5], "SplitVOptions", NumSplits=3)
    op("BATCH_MATMUL", [3, 4], [6], "BatchMatMulOptions", AdjY=True)
    op("MUL", [6, 7], [8], "MulOptions")
    op("SOFTMAX", [8], [9], "SoftmaxOptions", Beta=1.0)
    op("BATCH_MATMUL", [9, 5], [10], "BatchMatMulOptions")
    sg = table("SubGraph", Tensors=vec(tensors), Inputs=ints([0]), Outputs=ints([10]),
               Operators=vec(ops), Name=b.CreateString("gqa"))
    root = table("Model", Version=3, OperatorCodes=vec(codes), Subgraphs=vec([sg]), Buffers=buffers)
    b.Finish(root, file_identifier=b"TFL3")
    return b.Output()


if __name__ == "__main__":
    for length in (128, 1024):
        base = Path(sys.argv[1]) / f"gqa{length}"
        x = np.random.default_rng(length).standard_normal((8, 6 + 2*length, 128)).astype("<f4")
        x.tofile(base.with_suffix(".input"))
        reference(x).tofile(base.with_suffix(".ref"))
        base.with_suffix(".tflite").write_bytes(graph(length))
