"""Causal feature extraction for a three-position Nanbeige lookup alternative.

Reproduce row-wise quantization in float32. The GPU uses half matmuls with
float residuals and is a simulator, not a bit-exact Qualcomm reference.
"""
import argparse
from pathlib import Path
import random
import sysconfig

import numpy as np
from nb_checkpoint import Checkpoint
from safetensors.torch import save_file
from tokenizers import Tokenizer
import torch
import torch.nn.functional as F

from trace_hp import parse


def samples(root, count):
    tokenizer = Tokenizer.from_file(str(root/"tokenizer.json"))
    rng = random.Random(9481)
    examples = []
    # Explicit public Python standard-library files only. Never read chat databases.
    std = Path(sysconfig.get_path("stdlib"))
    for name in ["heapq", "statistics", "textwrap", "fractions", "functools", "bisect",
                 "ipaddress", "calendar", "colorsys", "difflib", "enum"]:
        data = (std/(name+".py")).read_text(encoding="utf8")
        ids = tokenizer.encode(data, add_special_tokens=False).ids
        examples.extend(ids[i:i+128] for i in range(0,len(ids)-127,128))
    rng.shuffle(examples)
    if len(examples)<count:
        raise ValueError("not enough code")
    examples = examples[:count]
    nouns = "河流 山谷 风景 海岸 城市 雨水 夜空 湖面 阳光 云层 光线 森林 湿地 月亮 校园 田野 街道 山峰 沙漠 草地 港口 竹林 公园 树叶".split()
    verbs = "观察 介绍 描述 分析 记录 比较 讨论 解释 总结 研究 探索 说明".split()
    attrs = "形状 颜色 变化 特点 位置 温度 结构 作用 差异 特征 规律 形成过程".split()
    for _ in range(count):
        words = []
        for i in range(1,9):
            a,b,c = rng.sample(nouns,3)
            u,v = rng.sample(attrs,2)
            verb = rng.choice(verbs)
            words.append(rng.choice([
                f"{i}. **{a}的{u}**：我们可以通过{verb}{b}的{v}，进一步了解{a}。",
                f"在{a}附近，{b}与{c}相互映衬，让人感到十分安静。",
                f"如何{verb}{a}？首先，需要注意它的{u}，然后再考虑{v}。",
                f"### {i}、{verb}{a}和{b}\n\n- {u}：{a}的{v}可能会受到{c}的影响。",
                f"如果想要{verb}{a}，建议从以下几个方面入手：\n1. {u}\n2. {v}\n",
            ]))
        ids = tokenizer.encode("\n\n".join(words)).ids
        if len(ids)<128:
            raise ValueError("short example")
        examples.append(ids[:128])
    test = {}
    for name in ("story","code","repeat","tags","para","list","html"):
        prompt = list(map(int,(root/(name+".ids")).read_text().split()))
        run, = root.glob(f"hp-one-{name}-*.log")
        reply = parse(run.read_text(errors="replace"))["ids"]
        ids = prompt+reply
        if len(ids)>128:
            raise ValueError(name)
        test[name] = [len(examples),len(prompt),len(ids)]
        examples.append(ids+[0]*(128-len(ids)))
    return torch.tensor(examples,device="cuda"),test


def norm(x,w):
    return x*torch.rsqrt(x.square().mean(-1,keepdim=True)+1e-5)*w


def quant(w,limit):
    scale=w.abs().amax(1,keepdim=True).clamp_min(1e-12)/limit
    return (w/scale).round().mul_(scale).half()


def rotate(x,c,s):
    a,b=x.chunk(2,dim=-1)
    return x*c+torch.cat((-b,a),dim=-1)*s


def run_layer(x, weights, c, s, attention_fn=None):
    def linear(y,name):
        return F.linear(y,weights[name])
    y=norm(x,weights["input_layernorm"]).half()
    def proj(name,h):
        return linear(y,"self_attn."+name+"_proj").view(len(x),x.size(1),h,128).transpose(1,2)
    q=rotate(proj("q",48),c,s)
    k=rotate(proj("k",8),c,s)
    v=proj("v",8)
    if attention_fn is None:
        ctx=F.scaled_dot_product_attention(q,k.repeat_interleave(6,1),v.repeat_interleave(6,1),is_causal=True)
    else:
        ctx=attention_fn(q,k,v)
    x=x+linear(ctx.transpose(1,2).reshape(len(x),x.size(1),6144),"self_attn.o_proj").float()
    y=norm(x,weights["post_attention_layernorm"]).half()
    z=F.silu(linear(y,"mlp.gate_proj"))*linear(y,"mlp.up_proj")
    return x+linear(z,"mlp.down_proj").float()


@torch.no_grad()
def extract(root,out,count,trace_only=False):
    import json
    ids,test=samples(root,count)
    print("samples",ids.shape,test,flush=True)
    checkpoint=Checkpoint(root)
    files=checkpoint.tensors
    def read(k):
        shape=tuple(files[k+".weight"][2]["shape"])
        return torch.from_numpy(checkpoint.read(k,shape)).cuda()
    emb=np.memmap(root/"embed.u8",mode="r",dtype=np.uint8,shape=(166144,3072))
    scale=np.fromfile(root/"embed.scales",dtype="<f4")
    tokens=ids.cpu().numpy()
    x=torch.from_numpy((emb[tokens].astype("f4")-128)*scale[tokens,None]).cuda()
    angles=torch.arange(128).double()[:,None]*120000000.**(-torch.arange(64).double()/64)
    c,s=[fn(angles).repeat(1,2).cuda().half() for fn in (torch.cos,torch.sin)]
    result={"ids":ids.cpu()}
    final=read("model.norm")
    for loop in range(2):
        for i in range(22):
            layer=loop*22+i
            if trace_only and layer in (2,11,23,33,41):
                result[f"input_{layer}"]=x.half().cpu()
            prefix=f"model.layers.{i}."
            weights={}
            for k in files:
                if k.startswith(prefix):
                    w=read(k[:-7])
                    weights[k[len(prefix):-7]]=quant(w,7) if w.ndim==2 else w
                    del w
            for j in range(0,len(x),8):
                x[j:j+8]=run_layer(x[j:j+8],weights,c,s)
            del weights
            if i%5==0:
                print(loop,i,float(x.abs().max()),flush=True)
        x=norm(x,final)
        if not torch.isfinite(x).all():
            raise ValueError("nonfinite activations")
        if not trace_only:
            result[f"h{loop}"]=x.half().cpu()
    # Compute greedy teacher token at each position without storing full logits.
    best=torch.full(ids.shape,-torch.inf,device="cuda")
    teacher=torch.zeros_like(ids)
    flat=x.half()
    for j in range(0,166144,4096):
        part=checkpoint.read("lm_head",(166144,3072),j,min(j+4096,166144))
        w=quant(torch.from_numpy(part).cuda(),127)
        val,index=F.linear(flat,w).max(-1)
        teacher=torch.where(val>best,index+j,teacher)
        best=torch.maximum(val,best)
    result["teacher"]=teacher.cpu()
    save_file(result,str(out),metadata={"test":json.dumps(test)})
    print("saved",out,torch.cuda.max_memory_allocated(),flush=True)


if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("root",type=Path)
    p.add_argument("output",type=Path)
    p.add_argument("--count",type=int,default=80)
    p.add_argument("--trace-only",action="store_true")
    args=p.parse_args()
    if args.output.exists():
        raise FileExistsError(args.output)
    extract(args.root,args.output,0 if args.trace_only else args.count,args.trace_only)
