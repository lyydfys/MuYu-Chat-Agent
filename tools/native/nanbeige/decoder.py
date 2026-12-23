"""Single-step Nanbeige 4.3 decoder graphs, with separate KV slots per logical layer."""
import argparse
from pathlib import Path

import flatbuffers
import numpy as np
import tflite as t

from nb_checkpoint import Checkpoint
from kv_probe import quantize


class Graph:
    def __init__(self, batch=1):
        self.batch = batch
        self.b = flatbuffers.Builder(1024*1024)
        self.buffers = [self.table("Buffer")]
        self.tensors, self.codes, self.ops, self.inputs = [], [], [], []
        self.code_map = {}

    def table(self, name, **fields):
        getattr(t, name+"Start")(self.b)
        for k, v in fields.items():
            getattr(t, name+"Add"+k)(self.b, v)
        return getattr(t, name+"End")(self.b)

    def vec(self, items):
        self.b.StartVector(4, len(items), 4)
        for x in reversed(items):
            self.b.PrependUOffsetTRelative(x)
        return self.b.EndVector()

    def ints(self, items):
        return self.b.CreateNumpyVector(np.array(items, dtype="<i4"))

    def tensor(self, shape, data=None, kind=t.TensorType.FLOAT32, scales=None, name=None):
        index = len(self.tensors)
        buf = 0
        if data is not None:
            buf = len(self.buffers)
            self.buffers.append(self.table("Buffer", Data=self.b.CreateByteVector(data)))
        opts = {}
        if scales is not None:
            opts["Quantization"] = self.table("QuantizationParameters",
                Scale=self.b.CreateNumpyVector(scales.astype("<f4")),
                ZeroPoint=self.b.CreateNumpyVector(np.zeros(len(scales), dtype="<i8")),
                QuantizedDimension=0)
        self.tensors.append(self.table("Tensor", Shape=self.ints(shape), Type=kind, Buffer=buf,
                            Name=self.b.CreateString(name or f"t{index}"), HasRank=True, **opts))
        return index

    def input(self, name, shape):
        idx = self.tensor(shape, name=name)
        self.inputs.append(idx)
        return idx

    def const(self, value, integer=False):
        data = np.asarray(value, dtype="<i4" if integer else "<f4")
        return self.tensor(data.shape, data.tobytes(), t.TensorType.INT32 if integer else t.TensorType.FLOAT32)

    def op(self, name, inputs, shape, option=None, version=1, **kwargs):
        code = getattr(t.BuiltinOperator, name)
        key = (code, version)
        if key not in self.code_map:
            self.code_map[key] = len(self.codes)
            self.codes.append(self.table("OperatorCode", BuiltinCode=code,
                              DeprecatedBuiltinCode=min(127, code), Version=version))
        opts = {}
        if option:
            opts["BuiltinOptionsType"] = getattr(t.BuiltinOptions, option)
            opts["BuiltinOptions"] = self.table(option, **kwargs)
        outputs = [self.tensor(s) for s in shape] if name=="SPLIT" else [self.tensor(shape)]
        self.ops.append(self.table("Operator", OpcodeIndex=self.code_map[key],
                        Inputs=self.ints(inputs), Outputs=self.ints(outputs), **opts))
        return outputs if name=="SPLIT" else outputs[0]

    def pack(self, outputs, dest):
        g = self.table("SubGraph", Tensors=self.vec(self.tensors), Inputs=self.ints(self.inputs),
                       Outputs=self.ints(outputs), Operators=self.vec(self.ops),
                       Name=self.b.CreateString("decode"))
        root = self.table("Model", Version=3, OperatorCodes=self.vec(self.codes),
                          Subgraphs=self.vec([g]), Buffers=self.vec(self.buffers))
        self.b.Finish(root, file_identifier=b"TFL3")
        dest.write_bytes(self.b.Output())
        print(dest, len(self.ops), "ops", flush=True)

    def fc(self, x, w, bits):
        limit = (1 << (bits-1)) - 1
        scales = np.empty(w.shape[0],dtype="<f4")
        data = bytearray()
        for start in range(0,w.shape[0],256):
            data_chunk, scale_chunk, _ = quantize(w[start:start+256],bits)
            data.extend(data_chunk)
            scales[start:start+len(scale_chunk)] = scale_chunk
        kind = {4:t.TensorType.INT4, 8:t.TensorType.INT8}[bits]
        weight = self.tensor(w.shape, data, kind, scales)
        return self.op("FULLY_CONNECTED", [x, weight, -1], [self.batch, w.shape[0]],
                       "FullyConnectedOptions", version=10 if bits == 4 else 9)

    def mul(self, x, y, shape):
        return self.op("MUL", [x,y], shape, "MulOptions")

    def add(self, x, y, shape):
        return self.op("ADD", [x,y], shape, "AddOptions")

    def reshape(self, x, shape):
        return self.op("RESHAPE", [x, self.const(shape, True)], shape, "ReshapeOptions")

    def norm(self, x, w, residual_scale=1.):
        dims = [self.batch, 3072]
        # Rescale before squaring. A single activation can reach 30k on BOS.
        peak = self.op("REDUCE_MAX", [self.op("ABS", [x], dims), self.const([1],True)],
                       [self.batch,1], "ReducerOptions", KeepDims=True)
        divisor = self.add(peak,self.const(1.),[self.batch,1])
        safe = self.op("DIV", [x,divisor], dims, "DivOptions")
        eps = self.op("DIV", [self.const(1e-5**0.5*residual_scale),divisor], [self.batch,1], "DivOptions")
        square = self.mul(safe, safe, dims)
        mean = self.op("MEAN", [square, self.const([1], True)], [self.batch,1], "ReducerOptions", KeepDims=True)
        inv = self.op("RSQRT", [self.add(mean, self.mul(eps,eps,[self.batch,1]), [self.batch,1])], [self.batch,1])
        return self.mul(self.mul(safe, inv, dims), self.const(w), dims)

    def rotate(self, x, cos, sin, heads):
        shape = [heads, 128]
        x = self.reshape(x, shape)
        half = [heads, 64]
        lo, hi = self.op("SPLIT", [self.const(1, True), x], [half,half], "SplitOptions", NumSplits=2)
        rot = self.op("CONCATENATION", [self.mul(hi, self.const(-1), half),lo],
                      shape, "ConcatenationOptions", Axis=1)
        return self.add(self.mul(x, cos, shape), self.mul(rot, sin, shape), shape)


def layer(cp, index, length, dest, ffn_bits):
    g = Graph()
    dims = [1,3072]
    x = g.input("hidden", dims)
    cos = g.input("cos", [1,128])
    sin = g.input("sin", [1,128])
    mask = g.input("bias", [1,1,length])
    oldk = g.input("keys", [8,length-1,128])
    oldv = g.input("values", [8,length-1,128])
    prefix = f"model.layers.{index}."

    def weight(key, *shape):
        return cp.read(prefix+key, shape)

    norm = g.norm(x, weight("input_layernorm", 3072))
    q = g.fc(norm, weight("self_attn.q_proj", 6144,3072), 8)
    k = g.fc(norm, weight("self_attn.k_proj", 1024,3072), 8)
    v = g.fc(norm, weight("self_attn.v_proj", 1024,3072), 8)
    q = g.reshape(g.rotate(q, cos, sin, 48), [8,6,128])
    k = g.reshape(g.rotate(k, cos, sin, 8), [8,1,128])
    v = g.reshape(v, [8,1,128])

    def append(old, cur):
        return g.op("CONCATENATION", [old,cur], [8,length,128], "ConcatenationOptions", Axis=1)

    score = [8,6,length]
    logits = g.op("BATCH_MATMUL", [q,append(oldk,k)], score, "BatchMatMulOptions", AdjY=True)
    scaled = g.add(g.mul(logits,g.const(128**-0.5),score),mask,score)
    probs = g.op("SOFTMAX", [scaled], score, "SoftmaxOptions", Beta=1.)
    context = g.op("BATCH_MATMUL", [probs,append(oldv,v)], [8,6,128], "BatchMatMulOptions")
    out = g.fc(g.reshape(context, [1,6144]), weight("self_attn.o_proj",3072,6144), 8)
    residual = g.add(x, out, dims)
    norm = g.norm(residual, weight("post_attention_layernorm",3072))
    gate = g.fc(norm, weight("mlp.gate_proj",10752,3072), ffn_bits)
    up = g.fc(norm, weight("mlp.up_proj",10752,3072), ffn_bits)
    wide = [1,10752]
    activated = g.mul(gate, g.op("LOGISTIC",[gate],wide),wide)
    down = g.fc(g.mul(activated,up,wide), weight("mlp.down_proj",3072,10752), ffn_bits)
    g.pack([g.add(residual, down, dims), k, v], dest)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("root", type=Path)
    parser.add_argument("index", type=int, choices=range(22))
    parser.add_argument("--length", type=int, default=128)
    parser.add_argument("--ffn-bits", type=int, choices=[4,8], default=4)
    args = parser.parse_args()
    layer(Checkpoint(args.root), args.index, args.length,
          args.root / f"layer{args.index}.tflite", args.ffn_bits)


