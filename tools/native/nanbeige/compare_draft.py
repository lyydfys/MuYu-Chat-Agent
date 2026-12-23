"""Compare the same 98K Markov selector on device and reference hidden rows."""
import argparse
import json
from pathlib import Path

from safetensors import safe_open
import torch
import numpy as np
from dflash_replay import gguf, select, draft_vocab
from eval_kv4 import Checkpoint, quant


@torch.inference_mode()
def compare(root,draft,variants):
    reader = gguf.GGUFReader(draft)
    w = {}
    for t in reader.tensors:
        if t.name.startswith("selector_"):
            data = gguf.quants.dequantize(t.data,t.tensor_type)
            w[t.name.removesuffix(".weight")] = torch.from_numpy(data.copy()).cuda().bfloat16()
    cp = Checkpoint(root)
    vocab = draft_vocab(98304,"cuda")
    head = torch.empty((len(vocab),3072),device="cuda",dtype=torch.bfloat16)
    for j in range(0,len(head),1024):
        start = int(vocab[j])
        data = cp.read("lm_head",(166144,3072),start,start+1024)
        head[j:j+1024] = quant(torch.from_numpy(data).cuda(),127)
    with safe_open(str(root/"taps.safetensors"),framework="pt") as f:
        tests = json.loads(f.metadata()["test"])
        ids = f.get_tensor("ids")
    result = {}
    for name in ("code","story","tags"):
        row,p,n = tests[name]
        pair = np.stack([np.fromfile(root/"df20"/f"{name}.{key}",dtype="<f4").reshape(8,3072)[1:]
                         for key in ["h4",*variants]])
        h = torch.from_numpy(pair).cuda().bfloat16()
        preds,cands,_ = select(w,h,head,ids[row,p].repeat(len(pair)).cuda(),vocab)
        reference = ids[row,p+1:p+8].cuda()
        result[name] = {}
        for j,label in enumerate(["reference",*variants]):
            overlap = sum(len(set(a)&set(b)) for a,b in zip(cands[0],cands[j]))
            result[name][label] = dict(same=int((preds[0]==preds[j]).sum()),overlap=overlap,
                                      prefix=int((preds[j]==reference).cumprod(-1).sum()))
    print(json.dumps(result))


if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("root",type=Path)
    p.add_argument("draft",type=Path)
    p.add_argument("--variants",nargs="+",default=["phone"])
    args=p.parse_args()
    compare(args.root,args.draft,args.variants)
