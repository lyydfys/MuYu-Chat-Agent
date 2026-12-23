"""Uniform Code v2 FFN pruning with an exact Q4_0 block-preserving export.

Only complete channel groups of 32 are retained. The original down matrix
can then be gathered byte-for-byte, without changing its block scales.
"""
import hashlib
import os
from pathlib import Path
import struct
import tempfile
import numpy as np

from calibrate import digest, require
from reranker import BASE
from shortlist import descriptor


def indices(groups, total=6144):
    require(len(groups)==5 and total % 32 == 0, "bad FFN depth")
    kept = []
    for g in groups:
        g = np.asarray(g)
        require(g.ndim==1 and g.dtype.kind in "iu" and 0 < len(g) < total//32 and
                g.min()>=0 and g.max()<total//32 and np.all(g[1:]>g[:-1]),
                "invalid FFN group order")
        kept.append((g.astype("i8")[:,None]*32+np.arange(32)).reshape(-1))
    require(len({len(k) for k in kept})==1 and len(kept[0])%256==0, "nonuniform FFN width")
    return kept


def prune_raw(tensors, groups):
    changed = {}
    for i, keep in enumerate(indices(groups)):
        for key in ('ffn_gate','ffn_up','ffn_down'):
            name = f'blk.{i}.{key}.weight'
            t = tensors[name]
            require(t.tensor_type.name=='Q4_0' and t.data.dtype==np.uint8, "wrong FFN encoding")
            if key=='ffn_down':
                require(t.data.shape==(2048,3456), "wrong down shape")
                data = t.data.reshape(2048,192,18)[:,groups[i]].reshape(2048,-1)
                dims = [len(keep),2048]
            else:
                require(t.data.shape==(6144,1152), "wrong gate/up shape")
                data = t.data[keep]
                dims = [2048,len(keep)]
            changed[name] = (dims,t.tensor_type,np.ascontiguousarray(data))
    return changed


def export(source, target, groups):
    import gguf
    require(digest(source)==BASE and target.suffix=='.gguf' and not target.exists(),
            "expected Code v2 and an unused output path")
    reader = gguf.GGUFReader(source)
    changes = prune_raw({t.name:t for t in reader.tensors},groups)
    width = len(indices(groups)[0])
    with source.open('rb') as stream:
        header = bytearray(stream.read(min(t.field.offset for t in reader.tensors)))
    key = 'dflash.feed_forward_length'
    field = reader.get_field(key)
    off = field.offset + sum(p.nbytes for p in field.parts[:-1])
    require(reader.alignment==32 and field.parts[-1].nbytes==4 and
            struct.unpack_from('<I',header,off)==(6144,), "expected 6144 FFN channels")
    struct.pack_into('<I',header,off,width)
    payloads = []
    pos = 0
    for t in reader.tensors:
        dims,kind,payload = changes.get(t.name,(t.shape.tolist(),t.tensor_type,t.data))
        require(payload.nbytes%32==0 and payload.flags.c_contiguous, "bad alignment")
        header += descriptor(t.name,dims,kind,pos)
        payloads.append(payload)
        pos += payload.nbytes
    with tempfile.TemporaryDirectory(dir=target.parent) as folder:
        temp = Path(folder)/'draft.gguf'
        with temp.open('xb') as f:
            f.write(header)
            f.write(bytes(-len(header)%32))
            for v in payloads:
                f.write(memoryview(v).cast('B'))
        after = gguf.GGUFReader(temp)
        require(after.get_field(key).contents()==width and set(after.fields)==set(reader.fields)
                and len(after.tensors)==len(reader.tensors)==83, "wrong GGUF layout")
        for k,v in reader.fields.items():
            if k!=key:
                sl=slice(v.offset,v.offset+sum(p.nbytes for p in v.parts))
                require(v.offset==after.fields[k].offset and np.array_equal(reader.data[sl],after.data[sl]),k)
        changed = {}
        for t,other in zip(reader.tensors,after.tensors):
            dims,kind,payload = changes.get(t.name,(t.shape.tolist(),t.tensor_type,t.data))
            require(t.name==other.name and other.shape.tolist()==dims and other.tensor_type==kind and
                    np.array_equal(payload,other.data), "bad export "+t.name)
            if t.name in changes:
                changed[t.name] = hashlib.sha256(other.data).hexdigest()
        # On Windows the mapped file cannot be unlinked while it is open.
        del other, after
        result = dict(source=BASE,sha256=digest(temp),bytes=temp.stat().st_size,width=width,
                      changed=changed,retained=[list(map(int,g)) for g in groups],file=str(target))
        os.link(temp,target)
    return result


def energies(teacher, train):
    """Calibrate the impact of removing whole blocks, including cross-terms."""
    import torch
    from torch.nn import functional as F
    from backbone_model import convolve, norm
    require(not any(p.requires_grad for p in teacher.parameters()), "unfrozen teacher")
    signals=[[] for _ in teacher.blocks]
    def observe(i):
        def collect(x):
            p=teacher.blocks[i].params
            y=norm(x,p["ffn_norm"])
            dyn=F.linear(y,p["ffn_conv_proj"])
            y=convolve(y,p["ffn_conv_base"],dyn,0)
            z=F.silu(F.linear(y,p["ffn_gate"]))*F.linear(y,p["ffn_up"])
            signals[i].append(z.flatten(0,1))
        return collect
    try:
        for i,block in enumerate(teacher.blocks):
            block.ffn_observer=observe(i)
        for item in train:
            item.apply(teacher)
    finally:
        for block in teacher.blocks:
            if hasattr(block,'ffn_observer'):
                del block.ffn_observer
    result=[]
    for i,layer in enumerate(teacher.blocks):
        z=torch.cat(signals[i])
        w=layer.params['ffn_down']
        # E[<down_j * activation_j, down_k * activation_k>] for all groups.
        a=(z.T@z)*(w.T@w)
        c=a.view(192,32,192,32).sum((1,3))/len(z)
        result.append(c.cpu().numpy().astype('f8'))
        del z,w,a,c
    return result


def retain(cov, size):
    require(cov.ndim==2 and cov.shape[0]==cov.shape[1] and 0<size<len(cov)
            and np.isfinite(cov).all(), "invalid group covariance")
    active = np.ones(len(cov),dtype=bool)
    cost = np.diag(cov).copy()
    for _ in range(len(cov)-size):
        i = int(np.argmin(np.where(active,cost,np.inf)))
        active[i] = False
        cost += cov[i] + cov[:,i]
    return np.flatnonzero(active)


def apply_groups(net, teacher, groups):
    import torch
    for layer,source,idx in zip(net.blocks,teacher.blocks,indices(groups)):
        ix=torch.tensor(idx,device=teacher.fc.weight.device)
        for key in ("ffn_up","ffn_gate","ffn_down"):
            p=source.params[key]
            data=p[:,ix] if key=="ffn_down" else p[ix]
            layer.params[key]=torch.nn.Parameter(data.contiguous(),requires_grad=False)
    return net
