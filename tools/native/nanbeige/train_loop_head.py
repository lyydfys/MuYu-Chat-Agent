"""Train a small parallel three-token draft. No phone traces enter optimization."""
import argparse
import json
from pathlib import Path

import numpy as np
from safetensors import safe_open
from safetensors.torch import save_file
import torch
from torch import nn
import torch.nn.functional as F

from loop_replay import lookup, replay


def features(h0, h1, embedded):
    # After consuming t, only the sampled token t+1 is also available.
    return torch.cat([F.normalize(v.float(),dim=-1) for v in
                      (h0[:,:-1], h1[:,:-1], embedded[:,1:])],dim=-1)


def targets(ids):
    return ids[:,2:].unfold(1,3,1)


def evaluate(model, x, vocab, ids, teacher, tests, root):
    results = {}
    for name,(i,p,n) in tests.items():
        seq = ids[i,:n].tolist()
        log, = root.glob(f"hp-one-{name}-*.log")
        limit = int(log.stem.split("-")[-1])
        prob, index = model(x[i]).view(-1,3,len(vocab)).softmax(-1).max(-1)
        guesses = vocab[index].tolist()
        confidence = prob[:,0].tolist()

        def neural(prefix):
            row = guesses[len(prefix)-2]
            return row[:row.index(-1)] if -1 in row else row

        def hybrid(prefix):
            match = lookup(prefix)
            if match or confidence[len(prefix)-2] < 0.5:
                return match
            return neural(prefix)

        results[name] = dict(tokens=n-p, teacher_matches=int(
            (teacher[i,p-1:n-1] == ids[i,p:n]).sum()),
            lookup=replay(seq,p,lookup,limit), neural=replay(seq,p,neural,limit),
            hybrid=replay(seq,p,hybrid,limit))
    return results


def train(root, path, output, mode):
    torch.manual_seed(739)
    torch.set_float32_matmul_precision("high")
    with safe_open(str(path),framework="pt",device="cpu") as file:
        tests = json.loads(file.metadata()["test"])
        ids,h0,h1,teacher = [file.get_tensor(k).cuda() for k in ("ids","h0","h1","teacher")]
    boundary = min(i for i,_,_ in tests.values())
    train_idx = [i for i in range(boundary) if i%10]
    valid_idx = [i for i in range(boundary) if not i%10]
    emb = np.memmap(root/"embed.u8",mode="r",dtype=np.uint8,shape=(166144,3072))
    # Per-row scaling cancels under L2 normalization.
    x = features(h0,h1,torch.from_numpy(emb[ids.cpu().numpy()]).cuda().float()-128)
    if mode == "final":
        x = x[:,:,3072:]
    del h0,h1
    y = targets(ids)
    vocab = ids[train_idx].flatten().bincount(minlength=166144).topk(1024).indices
    labels = torch.full((166144,),1024,device="cuda",dtype=torch.long)
    labels[vocab] = torch.arange(1024,device="cuda")
    # An out-of-vocabulary class abstains rather than forcing a frequent token.
    vocab = torch.cat([vocab, vocab.new_tensor([-1])])
    tx = x[train_idx,:y.size(1)].flatten(0,1)
    ty = labels[y[train_idx]].flatten(0,1)
    if mode == "distill":
        ty[:,0] = labels[teacher[train_idx,1:1+y.size(1)]].flatten()
    vx = x[valid_idx,:y.size(1)].flatten(0,1)
    vy = y[valid_idx].flatten(0,1)
    model = nn.Sequential(nn.Linear(x.size(-1),256), nn.LayerNorm(256),
                          nn.SiLU(), nn.Dropout(0.1), nn.Linear(256,len(vocab)*3)).cuda()
    opt = torch.optim.AdamW(model.parameters(),lr=0.002)
    best = -1
    for epoch in range(16):
        model.train()
        for idx in torch.randperm(len(tx),device="cuda").split(512):
            logits = model(tx[idx]).view(-1,len(vocab))
            loss = F.cross_entropy(logits,ty[idx].reshape(-1),reduction="none").view(-1,3)
            loss = (loss[:,0]+0.5*loss[:,1]+0.25*loss[:,2]).mean()
            opt.zero_grad(set_to_none=True)
            loss.backward()
            opt.step()
        model.eval()
        with torch.no_grad():
            guesses = vocab[model(vx).view(-1,3,len(vocab)).argmax(-1)]
            score = (guesses==vy).cumprod(-1).sum(-1).float().mean().item()
            print(epoch,round(loss.item(),4),round(score,4),flush=True)
            if score > best:
                best = score
                state = {k:v.cpu() for k,v in model.state_dict().items()}
                selected = epoch
    model.load_state_dict(state)
    save_file(dict(state,vocab=vocab.cpu()),str(output),metadata={"mode":mode})
    with torch.no_grad():
        results = evaluate(model,x,vocab,ids,teacher,tests,root)
    report = dict(mode=mode,train=len(tx),validation=len(vx),epoch=selected,valid_prefix=best,
                  peak_bytes=torch.cuda.max_memory_allocated(),results=results)
    output.with_suffix(".json").write_text(json.dumps(report,indent=2))
    print(json.dumps(report))


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("features",type=Path)
    p.add_argument("output",type=Path)
    p.add_argument("--mode",choices=["both","final","distill"],default="both")
    args = p.parse_args()
    if args.output.exists() or args.output.with_suffix(".json").exists():
        raise FileExistsError(args.output)
    train(args.features.parent,args.features,args.output,args.mode)
