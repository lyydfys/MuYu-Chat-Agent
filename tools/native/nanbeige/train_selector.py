"""Fit a bounded draft transition adapter from on-device greedy teacher labels."""
import argparse
from pathlib import Path
import numpy as np

RECORD = np.dtype([("depth",">i4"), ("parent",">i4"), ("rank",">i4"),
                   ("ids",">i4",16), ("scores",">f4",16), ("gate",">f4",256)])


def load(path, before, after):
    if not path.stat().st_size or path.stat().st_size % RECORD.itemsize:
        raise ValueError("partial trace")
    data=np.fromfile(path,dtype=RECORD)
    for key,low,high in (("depth",0,7),("parent",0,len(before)),("ids",0,len(after)),("rank",-1,16)):
        if np.any((data[key]<low)|(data[key]>=high)):
            raise ValueError(key)
    data=data[data["rank"]>=0]
    x=(before[data["parent"]]*data["gate"])[:,None,:]*after[data["ids"]]
    if not np.isfinite(x).all() or not np.isfinite(data["scores"]).all():
        raise ValueError("nonfinite trace")
    return x,data["scores"].astype("f4"),data["rank"].astype("i4")


def loss_grad(batch,w):
    x,scores,labels=batch
    logits=scores+np.einsum("ijk,k->ij",x,w)
    logits-=logits.max(axis=1,keepdims=True)
    denom=np.exp(logits).sum(axis=1,keepdims=True)
    rows=np.arange(len(labels))
    loss=(np.log(denom[:,0])-logits[rows,labels]).mean()
    prob=np.exp(logits)/denom
    prob[rows,labels]-=1
    return float(loss),np.einsum("ij,ijk->k",prob,x)/len(labels)


def fit(train,valid):
    if len(train[2])<32 or len(valid[2])<8:
        raise ValueError("insufficient covered decisions")
    w=np.ones(256,dtype="f4")
    initial=score=loss_grad(valid,w)[0]
    best=w.copy()
    for _ in range(80):
        _,grad=loss_grad(train,w)
        w=np.clip(w-0.25*(grad+0.02*(w-1)),0.5,1.5)
        value=loss_grad(valid,w)[0]
        if value<score:
            best,score=w.copy(),value
    return best,initial,score


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("directory",type=Path)
    parser.add_argument("output",type=Path)
    args=parser.parse_args()
    root=args.directory
    before,after=[np.memmap(root/(n+".f32"),dtype="<f4",mode="r",shape=(166144,256))
                  for n in ("predecessor","successor")]
    batches=[]
    for split in ("train","dev"):
        files=sorted(root.glob(split+"-*.trace"))
        parts=[load(f,before,after) for f in files]
        batches.append(tuple(np.concatenate(col) for col in zip(*parts,strict=True)))
        print(split,len(files),len(batches[-1][2]))
    w,start,end=fit(*batches)
    print("dev CE",start,end,"range",w.min(),w.max())
    if end>=start:
        raise ValueError("no held-out gain")
    with args.output.open("xb") as f:
        f.write(b"NBS1")
        w.astype(">f4").tofile(f)


if __name__=="__main__":
    main()
