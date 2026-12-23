"""Reference inputs for a single DFlash2 block with precomputed prefix KV."""
from pathlib import Path
import argparse
import json

from dflash_replay import load_weights, predict_hidden, rms
from safetensors import safe_open
import numpy as np
import torch


@torch.inference_mode()
def fixture(root,draft,dest):
    dest.mkdir(exist_ok=False)
    w = load_weights(draft)
    emb = np.memmap(root/"embed.u8",mode="r",dtype=np.uint8,shape=(166144,3072))
    scales = np.fromfile(root/"embed.scales",dtype="<f4")
    with safe_open(str(root/"taps.safetensors"),framework="pt") as f:
        tests = json.loads(f.metadata()["test"])
        for name in ("code","story","tags"):
            row,p,n = tests[name]
            taps = torch.cat([f.get_tensor(f"input_{i}")[row,:p] for i in (2,11,23,33,41)],-1)
            tokens = np.array([int(f.get_tensor("ids")[row,p])]+[166143]*7)
            x = torch.from_numpy((emb[tokens].astype("f4")-128)*scales[tokens,None]).cuda().bfloat16()
            captured = []
            predict_hidden(w,taps.cuda().bfloat16(),x[None],torch.tensor([p],device="cuda"),captured)
            def save(key,data):
                if not torch.isfinite(data).all():
                    raise ValueError(key)
                data.float().cpu().numpy().tofile(dest/f"{name}.{key}")
            save("input",x)
            for i in range(5):
                k,v,h = captured[3*i:3*i+3]
                for key,data in (("k",k),("v",v)):
                    save(key+str(i),torch.nn.functional.pad(data,(0,0,0,128-p)))
                save("h"+str(i),rms(h,w["output_norm"]) if i==4 else h)
            print(name,p,flush=True)
            np.array([p],dtype="<f4").tofile(dest/f"{name}.pos")


if __name__=="__main__":
    parser=argparse.ArgumentParser()
    for key in ("root","draft","dest"):
        parser.add_argument(key,type=Path)
    args=parser.parse_args()
    fixture(args.root,args.draft,args.dest)
