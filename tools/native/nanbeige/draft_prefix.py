"""Project eight committed target rows into the five draft layers' KV banks."""
import argparse
from pathlib import Path
import numpy as np
from decoder import Graph
from dflash_graph import Matrix, head_norm
from pair_v2 import transpose


def prefix(read,path):
    g=Graph(8)
    taps=g.input("taps",[8,15360])
    cos=g.input("cos",[8,1,128])
    sin=g.input("sin",[8,1,128])
    # Caller supplies taps/32 to avoid FP16 overflow at the activation boundary.
    x=g.norm(g.fc(taps,read("fc"),8),read("enc.output_norm"),1/32)
    outputs=[]
    for i in range(5):
        def w(key):
            return read(f"blk.{i}.attn_{key}")
        k=head_norm(g,g.fc(x,w("k"),8),w("k_norm"),8)
        shape=[8,8,128]
        half=[8,8,64]
        k=g.reshape(k,shape)
        lo,hi=g.op("SPLIT",[g.const(2,True),k],[half,half],"SplitOptions",NumSplits=2)
        rot=g.op("CONCATENATION",[g.mul(hi,g.const(-1),half),lo],shape,"ConcatenationOptions",Axis=2)
        k=g.add(g.mul(k,cos,shape),g.mul(rot,sin,shape),shape)
        v=g.reshape(g.fc(x,w("v"),8),shape)
        outputs.extend([transpose(g,k,shape),transpose(g,v,shape)])
    g.pack(outputs,path)
    return len(g.ops)


def export(draft,dest):
    import gguf
    reader=gguf.GGUFReader(draft)
    weights={t.name.removesuffix(".weight"):t for t in reader.tensors}
    def read(key):
        t=weights[key]
        if len(t.shape)==2:
            return Matrix(t)
        return gguf.quants.dequantize(t.data,t.tensor_type)
    count=prefix(read,dest/"prefix.tflite")
    (dest/"prefix.ops").write_text(str(count))
    g=Graph(8)
    x=g.input("hidden",[8,3072])
    g.pack([g.fc(x,read("selector_hidden"),8)],dest/"gate.tflite")
    for name in ("predecessor","successor"):
        mat=read("selector_"+name)
        if mat.shape!=(166144,256):
            raise ValueError("selector shape")
        with (dest/(name+".f32")).open("wb") as f:
            for j in range(0,166144,1024):
                mat[j:j+1024].astype("<f4").tofile(f)


if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("draft",type=Path)
    parser.add_argument("dest",type=Path)
    args=parser.parse_args()
    export(args.draft,args.dest)
