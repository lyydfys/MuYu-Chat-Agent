"""Predict the token after the pending token from two HTP taps."""
import json
from pathlib import Path

import torch
import numpy as np
import torch.nn.functional as F
from safetensors.torch import save_file

from htp_zh import audit
from nb_checkpoint import Checkpoint

DIM, VOCAB = 3072, 166144


def align(states, ids):
    # Row j was captured before consuming ids[j]. Its logits selected ids[j].
    # The first speculative prediction therefore targets ids[j+1].
    if len(ids)<2 or len(states)!=len(ids)-1:
        raise ValueError('tap alignment')
    ids=np.asarray(ids,dtype=np.int64)
    return ids[:-1],ids[1:]


def read(root, split):
    x, pending, target = [], [], []
    files = sorted(root.glob(split+'_*.in'))
    if not files:
        raise ValueError('missing prompt chunks')
    for inp in files:
        name = inp.stem
        raw=(root/(name+'.log')).read_text(errors='replace')
        requests=[]
        for i,line in enumerate(inp.read_text().splitlines()):
            n,cap,*ids=map(int,line.split())
            if n!=len(ids):raise ValueError('prompt length')
            requests.append((str(i),ids,cap))
        rows=audit(requests,raw)
        path=root/(name+'.f32')
        if path.stat().st_size%(8*DIM):raise ValueError('partial tap')
        states=np.fromfile(path,'<f4').reshape(-1,2,DIM)
        if not np.isfinite(states).all():raise ValueError('nonfinite tap')
        offset=0
        for row in rows:
            if len(row['ids'])-1>states.shape[0]-offset:
                raise ValueError('short taps')
            current=states[offset:offset+len(row['ids'])-1]
            prior,labels=align(current,row['ids'])
            x.append(current)
            pending.append(prior)
            target.append(labels)
            offset+=len(labels)
        if offset!=len(states):raise ValueError('extra taps')
    return tuple(torch.as_tensor(np.concatenate(a),device='cuda') for a in
                 (x,pending,target))


def features(data, emb, mode):
    states,pending,_=data
    pieces=[emb]
    for i in mode:pieces.append(F.normalize(states[:,int(i)],dim=1))
    return torch.cat(pieces,dim=1)


def fit(x,y,reg):
    center=x.mean(0)
    u=x-center
    gram=u@u.T
    gram.diagonal().add_(reg)
    alpha=torch.linalg.solve(gram,y)
    return center,u,alpha


def evaluate(head,x,emb,targets,batch=32):
    center,u,alpha=head
    hit1=hit16=count=0
    for start in range(0,len(x),batch):
        end=min(start+batch,len(x))
        z=F.normalize(((x[start:end]-center)@u.T)@alpha,dim=1)
        # Process vocabulary chunks to bound temporary memory.
        bestval=torch.full((len(z),16),-torch.inf,device='cuda')
        bestidx=torch.zeros((len(z),16),dtype=torch.long,device='cuda')
        for j in range(0,len(emb),4096):
            scores=z@emb[j:j+4096].float().T
            val,idx=scores.topk(min(16,scores.shape[1]),dim=1)
            mergedval=torch.cat((bestval,val),1)
            mergedidx=torch.cat((bestidx,idx+j),1)
            bestval,order=mergedval.topk(16,dim=1)
            bestidx=mergedidx.gather(1,order)
        ids=targets[start:end]
        hit1+=int((bestidx[:,0]==ids).sum())
        hit16+=int((bestidx==ids[:,None]).any(1).sum())
        count+=len(ids)
    return {'n':count,'top1':hit1,'top16':hit16,'top1_rate':hit1/count,
            'top16_rate':hit16/count}


def main():
    p=Path(__import__('sys').argv[1])
    embfile=Path(__import__('sys').argv[2])
    if embfile.stat().st_size!=VOCAB*DIM:raise ValueError('embedding size')
    table=np.memmap(embfile,mode='c',dtype='u1',shape=(VOCAB,DIM))
    train,dev,test=[read(p,k) for k in ('train','dev','test')]
    pending=[F.normalize(torch.as_tensor(table[data[1].cpu().numpy()],device='cuda').float()-128,dim=1)
             for data in (train,dev,test)]
    emb=torch.empty((VOCAB,DIM),device='cuda')
    checkpoint=Checkpoint(embfile.parent)
    for i in range(0,VOCAB,4096):
        part=checkpoint.read('lm_head',(VOCAB,DIM),i,min(i+4096,VOCAB))
        emb[i:i+4096]=F.normalize(torch.from_numpy(part).cuda(),dim=1)
    print('samples',*[len(x[1]) for x in (train,dev,test)],torch.cuda.get_device_name(),flush=True)
    results={}
    for mode in ('','0','1','01'):
        xt,xv,xe=[features(data,vec,mode) for data,vec in zip((train,dev,test),pending,strict=True)]
        y=emb[train[2]]
        candidates=[]
        for reg in (0.1,1.,10.):
            head=fit(xt,y,reg)
            m=evaluate(head,xv,emb,dev[2])
            candidates.append((m['top16'],m['top1'],reg))
            print(mode,reg,m,flush=True)
            del head
        reg=max(candidates)[2]
        head=fit(xt,y,reg)
        results[mode or 'pending']={'reg':reg,'dev':evaluate(head,xv,emb,dev[2]),
            'test':evaluate(head,xe,emb,test[2])}
        name='large'+''.join(('_22','_43')[int(i)] for i in mode)
        save_file(dict(zip(('center','basis','alpha'),[v.detach().cpu().contiguous() for v in head])),
                  str(p/(name+'.safetensors')))
        del head,xt,xv,xe
    print(json.dumps(results,indent=2),flush=True)
    (p/'scores.json').write_text(json.dumps(results,indent=2),encoding='utf8')
    print('peak_bytes',torch.cuda.max_memory_allocated(),flush=True)


if __name__=='__main__':main()

