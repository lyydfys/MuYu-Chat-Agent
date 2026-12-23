"""Fixed eight-row DFlash2 draft graphs, with externally supplied prefix KV."""
import argparse
from pathlib import Path
import numpy as np

from decoder import Graph
from pair_v2 import attention
from compile_decoder import compile_graph


class Matrix:
    """Decoder.Graph.fc consumes 256-row slices, never expand an entire GGUF matrix."""
    def __init__(self,tensor):
        self.tensor = tensor
        self.shape = tuple(map(int,reversed(tensor.shape)))

    def __getitem__(self,rows):
        import gguf
        return gguf.quants.dequantize(self.tensor.data[rows],self.tensor.tensor_type)


def coefficients(g,h,base,proj):
    delta = g.fc(h,proj,8)
    parts = g.op("SPLIT",[g.const(1,True),delta],[[8,192]]*4,"SplitOptions",NumSplits=4)
    return [g.add(g.reshape(part,[8,192,1]),g.const(b.reshape(1,192,16)),[8,192,16])
            for part,b in zip(parts,base.reshape(4,3072))]


def convolution(g,x,coeff,side):
    shape = [8,192,16]
    rows = g.reshape(x,shape)
    # Shift by one inside this draft block only. First row has zero predecessor.
    prev = g.op("SLICE",[x,g.const([0,0],True),g.const([7,3072],True)],[7,3072],"SliceOptions")
    prev = g.op("CONCATENATION",[g.const(np.zeros((1,3072))),prev],[8,3072],"ConcatenationOptions",Axis=0)
    a = g.mul(rows,coeff[2*side],shape)
    b = g.mul(g.reshape(prev,shape),coeff[2*side+1],shape)
    return g.reshape(g.add(a,b,shape),[8,3072])


def head_norm(g,x,w,heads):
    shape = [8*heads,128]
    x = g.reshape(x,shape)
    scalar = [8*heads,1]
    peak = g.op("REDUCE_MAX",[g.op("ABS",[x],shape),g.const([1],True)],scalar,
                "ReducerOptions",KeepDims=True)
    divisor = g.add(peak,g.const(1.),scalar)
    x = g.op("DIV",[x,divisor],shape,"DivOptions")
    eps = g.op("DIV",[g.const(1e-5**0.5),divisor],scalar,"DivOptions")
    mean = g.op("MEAN",[g.mul(x,x,shape),g.const([1],True)],[8*heads,1],"ReducerOptions",KeepDims=True)
    inv = g.op("RSQRT",[g.add(mean,g.mul(eps,eps,scalar),scalar)],scalar)
    return g.reshape(g.mul(g.mul(x,inv,shape),g.const(w),shape),[8,heads*128])


def block(read,i,path,bits):
    if i not in range(5):
        raise ValueError("invalid draft layer")
    g = Graph(8)
    dims = [8,3072]
    x = g.input("hidden",dims)
    cos = g.input("cos",[8,1,128])
    sin = g.input("sin",[8,1,128])
    bias = g.input("mask",[1,48,136])

    def w(key):
        return read(f"blk.{i}."+key)
    # Some residual coordinates exceed FP16. Store x/32 across graph boundaries.
    scale = 1/32
    def pre(x,kind):
        h = g.norm(x,w(kind+"_norm"),1. if i==0 and kind=="attn" else scale)
        coeff = coefficients(g,h,w(kind+"_conv_base"),w(kind+"_conv_proj"))
        return convolution(g,h,coeff,0),coeff
    h,coeff = pre(x,"attn")
    q = head_norm(g,g.fc(h,w("attn_q"),bits),w("attn_q_norm"),48)
    k = head_norm(g,g.fc(h,w("attn_k"),bits),w("attn_k_norm"),8)
    v = g.fc(h,w("attn_v"),bits)
    ctx,_,_ = attention(g,q,k,v,cos,sin,bias,136,i)
    if i==0:
        x = g.mul(x,g.const(scale),dims)
    out = g.mul(g.fc(ctx,w("attn_output"),bits),g.const(scale),dims)
    x = g.add(x,convolution(g,out,coeff,1),dims)
    h,coeff = pre(x,"ffn")
    gate = g.fc(h,w("ffn_gate"),bits)
    up = g.fc(h,w("ffn_up"),bits)
    wide = [8,10752]
    act = g.mul(gate,g.op("LOGISTIC",[gate],wide),wide)
    down = g.fc(g.mul(g.mul(act,g.const(scale),wide),up,wide),w("ffn_down"),bits)
    x = g.add(x,convolution(g,down,coeff,1),dims)
    if i==4:
        x = g.norm(x,read("output_norm"),scale)
    g.pack([x],path)
    return len(g.ops)


def build(draft,dest,index,bits,emit_only=False):
    import gguf
    reader = gguf.GGUFReader(draft)
    if list(reader.fields["dflash.target_layers"].contents()) != [2,11,23,33,41]:
        raise ValueError("incompatible layers")
    weights = {t.name.removesuffix(".weight"):t for t in reader.tensors}
    def read(key):
        t = weights[key]
        if len(t.shape)==2 and t.tensor_type!=gguf.GGMLQuantizationType.F32:
            return Matrix(t)
        return gguf.quants.dequantize(t.data,t.tensor_type).reshape(tuple(reversed(t.shape)))
    path = dest/f"df{bits}_{index}.tflite"
    count = block(read,index,path,bits)
    if emit_only:
        path.with_suffix(".ops").write_text(str(count))
    else:
        compile_graph(path,expected=count)


if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("draft",type=Path)
    p.add_argument("dest",type=Path)
    p.add_argument("index",type=int)
    p.add_argument("--bits",type=int,choices=[4,8],default=8)
    p.add_argument("--emit-only",action="store_true")
    args=p.parse_args()
    build(args.draft,args.dest,args.index,args.bits,args.emit_only)
