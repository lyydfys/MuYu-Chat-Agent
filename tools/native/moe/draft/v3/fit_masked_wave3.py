"""Train the independent masked block V3 on all three target trace waves."""

from __future__ import annotations

import argparse, gc, json, os, random, sys, time
from pathlib import Path
import numpy as np
import torch
from torch.nn import functional as F

HERE=Path(__file__).resolve().parent
sys.path.insert(0,str(HERE/'training'))
from data import coverage, mapping, windows
from fit_wave2 import wave2
from fit_wave3_renewal import ROOT,ROOT12,WORK12,WORK2,WORK3,wave3
from masked_metrics import score_masked
from masked_model import MaskedBlockDraft
from provenance import require_new,sha,verified

TEMP=.6
def tasks(split): return verified(ROOT12,WORK12,split)+wave2(split)+wave3(split)
def freeze(model): return {k:v.detach().to('cpu',dtype=torch.float16 if v.is_floating_point() else v.dtype,copy=True) for k,v in model.state_dict().items()}

def train(a):
    if not torch.cuda.is_available(): raise RuntimeError('CUDA required')
    torch.manual_seed(a.seed); np.random.seed(a.seed); random.seed(a.seed); torch.cuda.manual_seed_all(a.seed)
    output=a.output.resolve(); require_new(output)
    tr=tasks('train'); dev=tasks('dev')
    for i,t in enumerate(tr):t.task=i
    for i,t in enumerate(dev):t.task=i
    ids,target_map,train_cov=mapping(tr,a.vocab)
    block=windows(tr,target_map,5)
    features=torch.from_numpy(block['features']); anchors=torch.from_numpy(block['tokens'][:,0].astype('<i8'))
    from data import mapped
    local=mapped(target_map,block['ids']); labels=torch.from_numpy(local.clip(min=0).astype('<i8'))
    probs=torch.from_numpy(block['probs']); masks=torch.from_numpy(local>=0); valid=torch.from_numpy(block['valid'])
    del block,tr;gc.collect()
    model=MaskedBlockDraft(len(ids),a.width,a.layers,a.heads,a.ffn,block=5).cuda()
    mapping_tensor=torch.from_numpy(target_map.astype('<i8')).cuda()
    optimizer=torch.optim.AdamW(model.parameters(),lr=a.lr,weight_decay=.02,fused=True)
    best=-1.;best_epoch=0;history=[];started=time.perf_counter()
    source=[Path(__file__),HERE/'training/masked_model.py',HERE/'training/masked_metrics.py',HERE/'training/data.py',HERE/'training/provenance.py']
    source_hash={str(p):sha(p) for p in source}
    for epoch in range(1,a.epochs+1):
        model.train();order=torch.randperm(len(features));total=seen=0
        for off in range(0,len(order),a.batch):
            ix=order[off:off+a.batch]; logits=model(features[ix].cuda(),anchors[ix].cuda(),mapping_tensor)
            logq=F.log_softmax(logits.float()/TEMP,-1); w=probs[ix].cuda()*masks[ix].cuda()*valid[ix].cuda()[...,None]
            mass=w.sum(-1); active=(mass>0)&valid[ix].cuda(); loss=(-(w*logq.gather(-1,labels[ix].cuda())).sum(-1)/mass.clamp_min(1e-6))[active].mean()
            optimizer.zero_grad(set_to_none=True);loss.backward();torch.nn.utils.clip_grad_norm_(model.parameters(),1.,error_if_nonfinite=True);optimizer.step()
            total+=float(loss.detach())*int(active.sum());seen+=int(active.sum())
        reports=[]
        for start in range(0,len(dev),8): reports.append(score_masked(model,dev[start:start+8],target_map,'cuda',TEMP))
        score=float(np.mean([r['delivery'] for r in reports])); row={'epoch':epoch,'loss':total/max(seen,1),'delivery':score,'waves':[r['delivery'] for r in reports],'seconds':time.perf_counter()-started};history.append(row)
        print('masked-wave3',a.seed,epoch,round(score,5),[round(r['delivery'],4) for r in reports],round(row['loss'],4),flush=True)
        if score>best:
            best,best_epoch=score,epoch
            torch.save({'model':freeze(model),'seed':a.seed,'epoch':epoch,'vocab_ids':torch.from_numpy(ids.copy()),'architecture':'MCA-MaskedBlockDraft-V3-Wave3','temperature':TEMP,'width':a.width,'layers':a.layers,'heads':a.heads,'feed_forward':a.ffn,'block':5},output.with_suffix('.pending'));output.with_suffix('.pending').replace(output)
    if source_hash!={str(p):sha(p) for p in source}:raise RuntimeError('source changed')
    card={'model':'MCA Independent Masked Block Draft V3 Wave3','initialization':'random from seed; no parent model','architecture':'MCA-MaskedBlockDraft-V3-Wave3','competitor_weights_used':False,'competitor_trajectories_used':False,'seed':a.seed,'selected_epoch':best_epoch,'selected_score':best,'vocabulary':len(ids),'width':a.width,'layers':a.layers,'heads':a.heads,'feed_forward':a.ffn,'train_tasks':100,'train_tokens':32256,'dev_tasks':24,'train_coverage':float(np.mean(train_cov)),'source':source_hash,'history':history,'weights_sha256':sha(output),'device':torch.cuda.get_device_name(0)}
    output.with_suffix('.json').write_text(json.dumps(card,indent=2)+'\n',encoding='utf-8');print('saved',output,best,flush=True)

if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--output',type=Path,required=True);p.add_argument('--seed',type=int,default=804);p.add_argument('--vocab',type=int,default=32768);p.add_argument('--width',type=int,default=768);p.add_argument('--layers',type=int,default=4);p.add_argument('--heads',type=int,default=12);p.add_argument('--ffn',type=int,default=2048);p.add_argument('--epochs',type=int,default=36);p.add_argument('--batch',type=int,default=64);p.add_argument('--lr',type=float,default=.00035);train(p.parse_args())
