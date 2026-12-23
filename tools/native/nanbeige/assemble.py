"""Assemble Nano decoder AOT blocks into a LiteRT-LM container, streaming external data."""
from pathlib import Path
import hashlib
import shutil
import struct
import sys

import flatbuffers
from flatbuffers import flexbuffers
import numpy as np
import schema_py_generated as t

from decoder import Checkpoint

PREFIX_HASH = "6b92a8ee667c5a89ed72dcb2a512f1d53a0fc3990ea32119c94b3411d46d13f8"
ALIGN = 16384


def obj(cls, **values):
    instance = cls()
    for key, value in values.items():
        if not hasattr(instance, key):
            raise ValueError(key)
        setattr(instance, key, value)
    return instance


def align(n):
    return (n+ALIGN-1)//ALIGN*ALIGN


class Assembly:
    def __init__(self, root, cp):
        self.root = root
        self.model = obj(t.ModelT, version=3, operatorCodes=[], buffers=[t.BufferT()],
                         signatureDefs=[], subgraphs=[], metadata=[])
        self.address = 2*1024*1024
        self.blocks = {}
        self.codes = {}
        self.embedding = self.buffer(offset=self.address, size=166144*3072)
        self.address += 166144*3072
        self.norm = cp.read("model.norm",(3072,))
        self.scales = np.fromfile(root/"embed.scales","<f4").reshape(-1,1)
        if self.scales.shape != (166144,1):
            raise ValueError("embedding")

    def buffer(self, **kwargs):
        self.model.buffers.append(obj(t.BufferT, **kwargs))
        return len(self.model.buffers)-1

    def tensor(self, shape, name=None, kind=0, buffer=0):
        idx = len(self.g.tensors)
        self.g.tensors.append(obj(t.TensorT, shape=list(shape), type=kind, buffer=buffer,
                                  name=(name or f"v{idx}").encode(),hasRank=True))
        return idx

    def const(self, data, dtype="<f4"):
        arr = np.asarray(data, dtype=dtype)
        return self.tensor(arr.shape, kind={"<f4":0,"<i4":2,"?":6}[dtype],
                           buffer=self.buffer(data=np.frombuffer(arr.tobytes(),np.uint8)))

    def code(self, name):
        if name not in self.codes:
            number = getattr(t.BuiltinOperator, name)
            self.codes[name] = len(self.model.operatorCodes)
            self.model.operatorCodes.append(obj(t.OperatorCodeT, builtinCode=number,
                deprecatedBuiltinCode=0 if name=="CUSTOM" else min(127,number),version=1,
                customCode=b"DISPATCH_OP" if name=="CUSTOM" else None))
        return self.codes[name]

    def op(self, name, args, shape, opt=None, kind=0, **fields):
        out = self.tensor(shape,kind=kind)
        op = obj(t.OperatorT, opcodeIndex=self.code(name), inputs=args, outputs=[out])
        if opt:
            op.builtinOptionsType = getattr(t.BuiltinOptions,opt)
            op.builtinOptions = obj(getattr(t,opt+"T"),**fields)
        self.g.operators.append(op)
        return out

    def reshape(self, x, shape):
        return self.op("RESHAPE",[x,self.const(shape,"<i4")],shape,"ReshapeOptions")

    def lookup(self, table, idx, shape, kind=0):
        return self.op("GATHER",[table,idx],shape,"GatherOptions",kind=kind)

    def dispatch(self, name, args):
        if name not in self.blocks:
            with (self.root/(name+".aot")).open("rb") as src:
                model = t.ModelT.InitFromPackedBuf(src.read(65536))
            g = model.subgraphs[0]
            if len(g.operators)!=1 or model.operatorCodes[g.operators[0].opcodeIndex].customCode!=b"DISPATCH_OP":
                raise ValueError("partial partition: "+name)
            if not self.model.metadata:
                stamp = model.buffers[model.metadata[0].buffer].data
                self.model.metadata.append(obj(t.MetadataT,name=b"LiteRtStamp",buffer=self.buffer(data=stamp)))
            opts = bytearray(g.operators[0].customOptions)
            meta = flexbuffers.Loads(opts)
            dest = align(self.address)
            if not flexbuffers.GetRoot(opts).AsMap["bytecode_offset"].MutateInt(dest):
                raise OverflowError(name)
            self.blocks[name] = (dest,meta["bytecode_offset"],meta["bytecode_size"],g,opts)
            self.address = dest+meta["bytecode_size"]
        _,_,_,g,opts = self.blocks[name]
        op = g.operators[0]
        mapping = dict(zip(g.inputs,args,strict=True))
        for k,v in mapping.items():
            if list(g.tensors[k].shape)!=self.g.tensors[v].shape:
                raise ValueError((name,k,g.tensors[k].shape,self.g.tensors[v].shape))
        for k in op.outputs:
            mapping[k] = self.tensor(g.tensors[k].shape)
        self.g.operators.append(obj(t.OperatorT,opcodeIndex=self.code("CUSTOM"),
            inputs=[mapping[i] for i in op.inputs],outputs=[mapping[i] for i in op.outputs],
            customOptions=np.frombuffer(opts,np.uint8)))
        return [mapping[i] for i in g.outputs]

    def normalized(self, x):
        dims = [1,3072]
        square = self.op("MUL",[x,x],dims,"MulOptions")
        mean = self.op("MEAN",[square,self.const([1],"<i4")],[1,1],"ReducerOptions",keepDims=True)
        eps = self.op("ADD",[mean,self.const(1e-5)],[1,1],"AddOptions")
        inv = self.op("RSQRT",[eps],[1,1])
        scaled = self.op("MUL",[x,inv],dims,"MulOptions")
        return self.op("MUL",[scaled,self.const(self.norm)],dims,"MulOptions")

    def signature(self, name):
        g = self.g = obj(t.SubGraphT, tensors=[],operators=[],inputs=[],outputs=[],name=name.encode())
        inputs, outputs = {}, {}
        inputs["tokens"] = self.tensor([1,1],"tokens",2)
        pos = inputs["input_pos"] = self.tensor([1],"input_pos",2)
        token = self.op("RESHAPE",[inputs["tokens"],self.const([1],"<i4")],[1],"ReshapeOptions",kind=2)
        # Signed bytes stored as raw uint8 with a bias of 128.
        emb = self.lookup(self.tensor([166144,3072],kind=3,buffer=self.embedding),token,[1,3072],3)
        fp = self.op("CAST",[emb],[1,3072],"CastOptions",inDataType=3,outDataType=0)
        signed = self.op("SUB",[fp,self.const(128.)],[1,3072],"SubOptions")
        scale = self.lookup(self.const(self.scales),token,[1,1])
        x = self.op("MUL",[signed,scale],[1,3072],"MulOptions")
        angles = np.outer(np.arange(128), np.tile(120000000.**(-np.arange(64)/64.),2))
        cos = self.lookup(self.const(np.cos(angles)),pos,[1,128])
        sin = self.lookup(self.const(np.sin(angles)),pos,[1,128])
        masks = np.triu(np.full((128,128),-10000.))
        masks[:,-1] = 0
        bias = self.lookup(self.const(masks[:,None,:]),pos,[1,1,128])
        update = self.lookup(self.const(np.eye(128,127)[:,None,:,None],"?"),pos,[1,1,127,1],6)
        for i in range(44):
            keys = [f"kv_cache_{c}_{i}" for c in "kv"]
            old = []
            for key in keys:
                inputs[key] = self.tensor([1,8,127,128],key)
                old.append(self.reshape(inputs[key],[8,127,128]))
            x,k,v = self.dispatch(f"layer{i%22}",[x,cos,sin,bias,*old])
            for key,cur in zip(keys,[k,v]):
                outputs[key] = self.op("SELECT_V2",[update,cur,inputs[key]],[1,8,127,128],"SelectV2Options")
            if i%22==21:
                x = self.normalized(x)
        if name=="decode":
            shards = [self.dispatch(f"head{i}",[x])[0] for i in range(11)]
            logits = self.op("CONCATENATION",shards,[1,166144],"ConcatenationOptions",axis=1)
            outputs["logits"] = self.reshape(logits,[1,1,166144])
        g.inputs = list(inputs.values())
        g.outputs = list(outputs.values())

        def maps(data):
            return [obj(t.TensorMapT,name=k.encode(),tensorIndex=v) for k,v in data.items()]
        self.model.signatureDefs.append(obj(t.SignatureDefT,signatureKey=g.name,inputs=maps(inputs),
            outputs=maps(outputs),subgraphIndex=len(self.model.subgraphs)))
        self.model.subgraphs.append(g)

    def write(self, path):
        prefix = bytearray((self.root/"template.bin").read_bytes())
        if hashlib.sha256(prefix).hexdigest()!=PREFIX_HASH:
            raise ValueError("wrong tokenizer or template")
        self.signature("prefill_1")
        self.signature("decode")
        b = flatbuffers.Builder(1024**2)
        b.Finish(self.model.Pack(b),file_identifier=b"TFL3")
        if len(b.Output())>self.model.buffers[self.embedding].offset:
            raise ValueError("header overlaps embedding")
        old = struct.unpack_from("<Q",prefix,96)[0]
        if old!=2577995008:
            raise ValueError("bad section")
        struct.pack_into("<Q",prefix,96,len(prefix)+self.address)
        with path.open("xb") as output:
            output.write(prefix)
            output.write(b.Output())
            output.seek(len(prefix)+self.model.buffers[self.embedding].offset)
            with (self.root/"embed.u8").open("rb") as source:
                shutil.copyfileobj(source,output)
            for name,(dest,offset,size,_,_) in self.blocks.items():
                output.seek(len(prefix)+dest)
                with (self.root/(name+".aot")).open("rb") as src:
                    src.seek(offset)
                    while size:
                        data = src.read(min(size,1024**2))
                        if not data:
                            raise EOFError(name)
                        output.write(data)
                        size -= len(data)
            if output.tell()!=len(prefix)+self.address:
                raise ValueError("bad file length")


if __name__ == "__main__":
    root = Path(sys.argv[1])
    Assembly(root,Checkpoint(root)).write(root/"Nanbeige4.3-3B-SM8750.litertlm")

