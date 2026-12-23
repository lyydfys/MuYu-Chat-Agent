"""Three-position draft trained from synthetic HTP traces, with an abstain class."""
import argparse
import copy
import json
from pathlib import Path

import torch
import torch.nn.functional as F
from torch import nn
import numpy as np

from train_htp_large import DIM, VOCAB, read

H, N, D = 256, 1024, 3


def windows(target, lengths):
    if sum(lengths) != len(target):
        raise ValueError("trace lengths")
    return torch.cat([F.pad(row, (0, D-1), value=-100).unfold(0,D,1)
                      for row in target.split(lengths)])


def dataset(root, split):
    import re
    x, pending, target = read(root,split)
    lengths = []
    for path in sorted(root.glob(split+'_*.in')):
        raw = path.with_suffix('.log').read_text(errors='replace')
        lengths.extend(len(row.split())-1 for row in re.findall(r'^NBHTP \d+ \S+ \S+ (.+)',raw,re.M))
    return F.normalize(x,dim=2).flatten(1)*DIM**0.5, pending, windows(target,lengths)


def quantize(w):
    scale = w.abs().amax(1).clamp_min(1e-9)/127
    q = (w/scale[:,None]).round().clamp(-127,127).to(torch.int8)
    return q, scale


def evaluate(net, batch, vocab):
    x, y = batch
    logits = net(x).view(-1,D,N+1)
    pred = F.pad(vocab,(0,1),value=-1)[logits.argmax(-1)]
    top = F.pad(vocab,(0,1),value=-1)[logits[:,0].topk(16).indices]
    good = (pred==y).int().cumprod(1)
    return {'n':len(x),'top1':int(good[:,0].sum()), 'top16':int((top==y[:,0,None]).any(1).sum()),
            'prefix':good.sum(0).tolist(), 'delivery':1+float(good.sum(1).float().mean())}


def train(root, output):
    torch.manual_seed(481)
    torch.set_float32_matmul_precision('high')
    tr, dv, te = [dataset(root,k) for k in ('train','dev','test')]
    vocab = tr[2][:,0].bincount(minlength=VOCAB).topk(N).indices
    index = torch.full((VOCAB,),N,device='cuda',dtype=torch.long)
    index[vocab] = torch.arange(N,device='cuda')
    table = np.memmap(root.parent/'embed.u8',mode='r',dtype='u1',shape=(VOCAB,DIM))
    emb = torch.tensor(table[vocab.cpu().numpy()],device='cuda').float()-128
    emb = F.pad(emb,(0,0,0,1))
    def inputs(data):
        x,pending,y = data
        e = F.normalize(emb[index[pending]],dim=1)*DIM**0.5
        return torch.cat([x,e],1),y
    (x,y), dev, test = map(inputs,(tr,dv,te))
    labels = index[y.clamp_min(0)].masked_fill(y<0,-100)
    net = nn.Sequential(nn.Linear(DIM*3,H),nn.ReLU(),nn.Dropout(0.2),nn.Linear(H,D*(N+1))).cuda()
    opt = torch.optim.AdamW(net.parameters(),lr=0.0006)
    best = (-1,-1)
    for epoch in range(20):
        net.train()
        for idx in torch.randperm(len(x),device='cuda').split(256):
            logits = net(x[idx]).view(-1,D,N+1)
            loss = sum(w*F.cross_entropy(logits[:,j],labels[idx,j]) for j,w in enumerate((1,.5,.25)))
            opt.zero_grad(set_to_none=True)
            loss.backward()
            opt.step()
        net.eval()
        with torch.no_grad():
            m = evaluate(net,dev,vocab)
            key = (sum(m['prefix']),m['top1'])
            if key>best:
                best,chosen,state = key,epoch,copy.deepcopy(net.state_dict())
    net.load_state_dict(state)
    with torch.no_grad(), (output/'draft.bin').open('wb') as out:
        metrics = dict(epoch=chosen,dev=evaluate(net,dev,vocab),float_test=evaluate(net,test,vocab))
        out.write(b'NBT1')
        vocab.cpu().numpy().astype('<i4').tofile(out)
        emb[:-1].cpu().numpy().astype('i1').tofile(out)
        for layer in (net[0],net[3]):
            q, scale = quantize(layer.weight)
            q.cpu().numpy().tofile(out)
            scale.cpu().numpy().astype('<f4').tofile(out)
            layer.bias.cpu().numpy().astype('<f4').tofile(out)
            layer.weight.copy_(q*scale[:,None])
        metrics['int8_test'] = evaluate(net,test,vocab)
        metrics['device'] = torch.cuda.get_device_name()
        metrics['peak'] = torch.cuda.max_memory_allocated()
    print(metrics)
    (output/'scores.json').write_text(json.dumps(metrics,indent=2),encoding='utf8')


if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('root',type=Path)
    parser.add_argument('output',type=Path)
    args=parser.parse_args()
    train(args.root,args.output)

