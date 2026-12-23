"""Compare packed KV policies on identical forced prefixes through all 44 layers."""
import argparse
from functools import partial
import json
import math
from pathlib import Path

import numpy as np
from safetensors import safe_open
import torch
import torch.nn.functional as F

from kv4_codec import attention
from loop_features import norm, quant, run_layer
from nb_checkpoint import Checkpoint


def load_matrix(cp,key,shape,limit):
    # Bound host commit even for 10,752 x 3,072 projections.
    result = torch.empty(shape,device="cuda",dtype=torch.float16)
    for j in range(0,shape[0],512):
        data = cp.read(key,shape,j,min(j+512,shape[0]))
        result[j:j+512] = quant(torch.from_numpy(data).cuda(),limit)
        del data
    return result


@torch.inference_mode()
def evaluate(root,out,long=False):
    with safe_open(str(root/"loop.safetensors"),framework="pt") as f:
        tests = json.loads(f.metadata()["test"])
        split = min(v[0] for v in tests.values())
        ids = f.get_tensor("ids")
    if split!=160:
        raise ValueError("need the 160-sequence split")
    ids = torch.cat([ids[:split:10],ids[split:]])
    stop = [128]*16
    start = [1]*16
    for i,p,n in sorted(tests.values()):
        start.append(p)
        stop.append(n)
    length = 1024 if long else 128
    if long:
        import sysconfig
        from tokenizers import Tokenizer
        tokenizer = Tokenizer.from_file(str(root/"tokenizer.json"))
        std = Path(sysconfig.get_path("stdlib"))
        sequences = [tokenizer.encode((std/"pathlib.py").read_text(encoding="utf8"),
                                      add_special_tokens=False).ids[:length]]
        if not sequences:
            raise ValueError("missing long code fixture")
        ids = torch.cat([torch.tensor(sequences),ids[8:16].reshape(1,length)])
        start,stop = [1]*len(ids),[length]*len(ids)
    cp = Checkpoint(root)
    emb = np.memmap(root/"embed.u8",mode="r",dtype=np.uint8,shape=(166144,3072))
    scale = np.fromfile(root/"embed.scales",dtype="<f4")
    tokens = ids.numpy()
    inputs = torch.from_numpy((emb[tokens].astype("f4")-128)*scale[tokens,None]).cuda()
    angles = torch.arange(length).double()[:,None]*120000000.**(-torch.arange(64).double()/64)
    c,s = [fn(angles).repeat(1,2).cuda().half() for fn in (torch.cos,torch.sin)]
    final = torch.from_numpy(cp.read("model.norm",(3072,))).cuda()
    states = {n:inputs.clone() for n in ((1024,64,128,256) if long else (128,0,32,64))}
    for layer in range(44):
        prefix = f"model.layers.{layer%22}."
        weights = {}
        for key,(_,_,meta) in cp.tensors.items():
            if key.startswith(prefix):
                shape = tuple(meta["shape"])
                weights[key[len(prefix):-7]] = (load_matrix(cp,key[:-7],shape,7) if len(shape)==2
                                                else torch.from_numpy(cp.read(key[:-7],shape)).cuda())
        for window,x in states.items():
            for j in range(0,len(x),4):
                batch = x[j:j+4]
                batch.copy_(run_layer(batch,weights,c,s,partial(attention,recent=window)))
            if layer%22==21:
                x.copy_(norm(x,final))
            if not torch.isfinite(x).all():
                raise ValueError((layer,window))
        del weights
        if layer%4==0:
            print("layer",layer,flush=True)
    rows = [(i,t) for i in range(len(ids)) for t in range(start[i],stop[i])]
    i,t = map(torch.tensor,zip(*rows))
    labels = ids[i,t].cuda()
    h = torch.stack([x[i,t-1] for x in states.values()]).half()
    best = torch.full(h.shape[:2],-torch.inf,device="cuda")
    top = torch.zeros_like(best,dtype=torch.long)
    lse = best.clone()
    truth = best.clone()
    for j in range(0,166144,1024):
        part = cp.read("lm_head",(166144,3072),j,min(j+1024,166144))
        logits = F.linear(h,quant(torch.from_numpy(part).cuda(),127)).float()
        val,idx = logits.max(-1)
        top = torch.where(val>best,idx+j,top)
        best = torch.maximum(val,best)
        lse = torch.logaddexp(lse,logits.logsumexp(-1))
        mask = (labels>=j)&(labels<j+logits.size(-1))
        truth[:,mask] = logits[:,mask,labels[mask]-j]
    nll = (lse-truth).cpu()
    if not torch.isfinite(nll).all():
        raise ValueError("invalid logits")
    top = top.cpu()
    result = {}
    groups = {"code":i<8,"synthetic":(i>=8)&(i<16),"phone":i>=16,"late":(i<16)&(t>=96)}
    if long:
        groups = {"code":i<len(ids)-1,"synthetic":i==len(ids)-1,"late":t>=768}
    for group,mask in groups.items():
        result[group] = {n:dict(tokens=int(mask.sum()),ppl=math.exp(nll[k,mask].mean().item()),
                              agreement=(top[k,mask]==top[0,mask]).float().mean().item())
                         for k,n in enumerate(states)}
    print(result,flush=True)
    out.write_text(json.dumps(result,indent=2))


if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("root",type=Path)
    parser.add_argument("out",type=Path)
    parser.add_argument("--long",action="store_true")
    args=parser.parse_args()
    if args.out.exists():
        raise FileExistsError(args.out)
    evaluate(args.root,args.out,args.long)
