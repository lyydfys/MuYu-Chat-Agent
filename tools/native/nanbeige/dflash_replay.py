"""Evaluate Nanbeige DFlash2 GGUF against fixed LiteRT phone trajectories."""
import argparse
import json
from pathlib import Path
import sys

import numpy as np
import torch
import torch.nn.functional as F
from safetensors import safe_open

from loop_features import norm, quant
from nb_checkpoint import Checkpoint
from dflash_tree import replay_tree

sys.path.insert(0,str(Path(__file__).resolve().parents[3]/"third_party/llama.cpp/gguf-py"))
import gguf


def load_weights(path):
    reader = gguf.GGUFReader(path)
    layers = reader.fields["dflash.target_layers"].contents()
    if list(layers) != [2,11,23,33,41]:
        raise ValueError("unexpected tap layout")
    weights = {}
    for t in reader.tensors:
        values = gguf.quants.dequantize(t.data,t.tensor_type)
        arr = np.array(values.reshape(tuple(reversed(t.shape))),dtype=np.float32,copy=True)
        weights[t.name.removesuffix(".weight")] = torch.from_numpy(arr).cuda().bfloat16()
    return weights


def rms(x,w):
    return norm(x.float(),w.float()).to(x.dtype)


def rope(x,pos):
    angle = pos[...,None,None].float()*120000000.**(-torch.arange(64,device=x.device)/64)
    a,b = x.float().chunk(2,-1)
    c,s = angle.cos(),angle.sin()
    return torch.cat((a*c-b*s,a*s+b*c),-1).to(x.dtype)


def conv(x,delta,base,side):
    coeff = delta.reshape(*x.shape[:2],2,2,192)[:,:,side].repeat_interleave(16,-1)+base[side]
    return x*coeff[:,:,0]+F.pad(x[:,:-1],(0,0,1,0))*coeff[:,:,1]


def predict_hidden(w,taps,emb,pos,capture=None):
    # Each block sees only the processed prefix and its own seven mask embeddings.
    ctx = rms(F.linear(taps,w["fc"]),w["enc.output_norm"])
    past = torch.arange(len(ctx),device=ctx.device)
    local = pos[:,None]+torch.arange(8,device=ctx.device)
    mask = F.pad(past[None,:]<pos[:,None],(0,8),value=True)[:,None,None,:]
    x = emb
    for i in range(5):
        def weight(key):
            return w[f"blk.{i}.{key}"]
        def linear(x,key):
            return F.linear(x,weight(key))
        def project(x,key,positions):
            y = linear(x,"attn_"+key).unflatten(-1,(-1,128))
            if key != "v":
                y = rope(rms(y,weight("attn_"+key+"_norm")),positions)
            return y
        def kv(key):
            cache = project(ctx,key,past).expand(len(pos),-1,-1,-1)
            if capture is not None:
                capture.append(cache.transpose(1,2))
            joined = torch.cat([cache,project(h,key,local)],1)
            return joined.repeat_interleave(6,2).transpose(1,2)
        h = rms(x,weight("attn_norm"))
        delta = linear(h,"attn_conv_proj")
        h = conv(h,delta,weight("attn_conv_base"),0)
        q = project(h,"q",local).transpose(1,2)
        y = F.scaled_dot_product_attention(q,kv("k"),kv("v"),attn_mask=mask)
        y = linear(y.transpose(1,2).flatten(2),"attn_output")
        x = x+conv(y,delta,weight("attn_conv_base"),1)
        h = rms(x,weight("ffn_norm"))
        delta = linear(h,"ffn_conv_proj")
        h = conv(h,delta,weight("ffn_conv_base"),0)
        y = linear(F.silu(linear(h,"ffn_gate"))*linear(h,"ffn_up"),"ffn_down")
        x = x+conv(y,delta,weight("ffn_conv_base"),1)
        if capture is not None:
            capture.append(x)
    return rms(x[:,1:],w["output_norm"])


def draft_vocab(size,device):
    # Reserve the character/byte/special tail. No held-out answers enter this mapping.
    if size not in (32768,65536,98304):
        raise ValueError("invalid draft vocabulary")
    return torch.cat([torch.arange(size-16384,device=device),
                      torch.arange(166144-16384,166144,device=device)])


def select(w,h,head,prev,vocab=None):
    gates = F.linear(h,w["selector_hidden"]).float()
    logits = F.linear(h.flatten(0,1),head)
    candidates = logits.topk(16).indices.view(len(h),7,16)
    unary = (head[candidates].float()*h.float().unsqueeze(-2)).sum(-1)
    if vocab is not None:
        candidates = vocab[candidates]
    preds = []
    transitions = []
    for i in range(7):
        parents = prev[:,None] if i == 0 else candidates[:,i-1]
        gates_all = w["selector_predecessor"][parents].float()*gates[:,i,None]
        child = w["selector_successor"][candidates[:,i]].float()
        matrix = unary[:,i,None]+torch.bmm(gates_all,child.transpose(1,2))
        transitions.append(matrix.expand(-1,16,-1).log_softmax(-1))
        gate = w["selector_predecessor"][prev].float()*gates[:,i]
        scores = unary[:,i]+(w["selector_successor"][candidates[:,i]].float()*gate[:,None]).sum(-1)
        prev = candidates[:,i].gather(1,scores.argmax(-1,keepdim=True)).flatten()
        preds.append(prev)
    return torch.stack(preds,1), candidates.tolist(), torch.stack(transitions,1).tolist()


def measure(reply,proposals,width):
    if len(reply)<2 or len(proposals)!=len(reply)-1 or width not in range(1,8):
        raise ValueError("invalid trajectory")
    i = rounds = 0
    while i < len(reply)-1:
        hit = 0
        for candidate in proposals[i][:width]:
            if i+hit+2 >= len(reply) or candidate != reply[i+hit+1] or candidate == 166101:
                break
            hit += 1
        rounds += 1
        i += hit+1
    return dict(rounds=rounds,accepted=i-rounds,per_round=i/rounds,budget_ms=50*i/rounds)


@torch.inference_mode()
def run(root,draft,output,sweep=False):
    w = load_weights(draft)
    print("weights",len(w),flush=True)
    cp = Checkpoint(root)
    head = torch.empty(166144,3072,dtype=torch.bfloat16,device="cuda")
    for start in range(0,len(head),4096):
        data = cp.read("lm_head",tuple(head.shape),start,min(start+4096,len(head)))
        head[start:start+4096] = quant(torch.from_numpy(data).cuda(),127)
    emb = np.memmap(root/"embed.u8",mode="r",dtype=np.uint8,shape=(166144,3072))
    scales = np.fromfile(root/"embed.scales",dtype="<f4")
    results = {}
    heads = [(head,None)]
    if sweep:
        for size in (32768,65536,98304):
            ids_map = draft_vocab(size,head.device)
            heads.append((head[ids_map],ids_map))
    with safe_open(str(root/"taps.safetensors"),framework="pt") as file:
        tests = json.loads(file.metadata()["test"])
        taps = torch.cat([file.get_tensor(f"input_{i}") for i in (2,11,23,33,41)],-1).cuda().bfloat16()
        ids = file.get_tensor("ids")
        for key,(row,p,n) in tests.items():
            reply = ids[row,p:n].tolist()
            tokens = np.full((n-p-1,8),166143,dtype=np.int64)
            tokens[:,0] = reply[:-1]
            x = torch.from_numpy((emb[tokens].astype("f4")-128)*scales[tokens,None]).cuda().bfloat16()
            pos = torch.arange(p,n-1,device="cuda")
            h = predict_hidden(w,taps[row,:n-2],x,pos)
            if not torch.isfinite(h).all():
                raise ValueError("nonfinite hidden state")
            for draft_head,vocab in heads:
                probs,candidates,scores = select(w,h,draft_head,ids[row,p:n-1].cuda(),vocab)
                record = {str(k):measure(reply,probs.tolist(),k) for k in [3,7]}
                for budget in (7,15,31):
                    record[f"tree{budget}"] = replay_tree(reply,candidates,scores,budget)
                table = results.setdefault(str(len(draft_head)),{}) if sweep else results
                table[key] = record
                print(key,len(draft_head),record["tree7"]["rounds"],flush=True)
    output.write_text(json.dumps(results,indent=2))


if __name__=="__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--sweep",action="store_true")
    for arg in ("root","draft","output"):
        parser.add_argument(arg,type=Path)
    args = parser.parse_args()
    if args.output.exists():
        raise FileExistsError(args.output)
    run(args.root,args.draft,args.output,args.sweep)
