"""Packed reference codec for 128-wide KV heads. GPU correctness research only."""
from functools import lru_cache
import math

import torch


@lru_cache(maxsize=1)
def centroids():
    # Positive half of a symmetric 16-level Gaussian Lloyd-Max quantizer.
    values = [(i+.5)*.36 for i in range(8)]
    for _ in range(200):
        edges = [0.]+[(a+b)/2 for a,b in zip(values,values[1:])]+[math.inf]
        values = [math.sqrt(2/math.pi)*(math.exp(-a*a/2)-math.exp(-b*b/2))/
                  (math.erf(b/math.sqrt(2))-math.erf(a/math.sqrt(2)))
                  for a,b in zip(edges,edges[1:])]
    return [-x for x in reversed(values)]+values


@lru_cache(maxsize=4)
def tables(device):
    levels = torch.tensor(centroids(),device=device)
    h = torch.ones((1,1),device=device)
    for _ in range(7):
        h = torch.cat([torch.cat([h,h],1),torch.cat([h,-h],1)],0)
    return levels,(levels[1:]+levels[:-1])/2,h/math.sqrt(128)


def rotate_head(x):
    if x.shape[-1]!=128:
        raise ValueError("expected a 128-wide head")
    return x.float() @ tables(x.device)[2]


def pack(x,key):
    if x.shape[-1]!=128:
        raise ValueError("expected a 128-wide head")
    groups = (rotate_head(x) if key else x.float()).unflatten(-1,(-1,64 if key else 32))
    if key:
        scales = groups.square().mean(-1).sqrt()
    else:
        scales = groups.abs().amax(-1)/7
    scales = scales.clamp(2**-24,65504).half().contiguous()
    y = groups/scales.float().unsqueeze(-1)
    codes = torch.bucketize(y.contiguous(),tables(x.device)[1]) if key else y.round().clamp(-7,7)+8
    codes = codes.flatten(-2).byte()
    data = codes[...,::2] | (codes[...,1::2]<<4)
    return torch.cat((data,scales.view(torch.uint8)),-1)


def unpack(data,key):
    """Return rotated K or ordinary V. Apply the same transform to Q before dot."""
    if data.dtype!=torch.uint8 or data.shape[-1]!=(68 if key else 72):
        raise ValueError("invalid packed row")
    scales = data[...,64:].contiguous().view(torch.float16).float()
    raw = data[...,:64]
    codes = torch.stack([raw&15,raw>>4],-1).flatten(-2)
    values = tables(data.device)[0][codes.long()] if key else codes.float()-8
    return (values.unflatten(-1,(scales.shape[-1],-1))*scales.unsqueeze(-1)).flatten(-2)


def attention(q,k,v,recent):
    # Causal reference, never use a global last-N suffix for all query rows.
    if recent<0:
        raise ValueError("negative window")
    n = q.size(-2)
    pos = torch.arange(n,device=q.device)
    def repeat(x):
        return x.repeat_interleave(q.size(1)//k.size(1),1)
    def scores(a,b):
        return (a.float() @ repeat(b).float().transpose(-1,-2))/math.sqrt(128)
    cold_k = unpack(pack(k,True),True)
    cold_v = unpack(pack(v,False),False)
    chunks = []
    for start in range(0,n,128):
        age = pos[start:start+128,None]-pos[None,:]
        old = age>=recent
        part = q[:,:,start:start+128]
        cold = scores(rotate_head(part),cold_k)
        logits = torch.where(old,cold,scores(part,k))
        weights = logits.masked_fill(age<0,-torch.inf).softmax(-1)
        result = (weights*old) @ repeat(cold_v)
        result += (weights*~old) @ repeat(v.float())
        chunks.append(result.to(q.dtype))
    return torch.cat(chunks,dim=-2)
