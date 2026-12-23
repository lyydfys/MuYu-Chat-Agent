"""Bounded single-stream reference cache. Only verified rows enter persistent KV."""
import math

import torch

from kv4_codec import pack, rotate_head, unpack


class MixedCache:
    def __init__(self, heads, capacity, recent, device):
        if heads<1 or not 0<recent<=capacity:
            raise ValueError("invalid KV dimensions")
        self.capacity = capacity
        self.recent = recent
        self.size = 0
        self.keys = torch.empty((heads,recent,128),dtype=torch.float16,device=device)
        self.values = torch.empty_like(self.keys)
        self.cold_k = torch.empty((heads,capacity-recent,68),dtype=torch.uint8,device=device)
        self.cold_v = torch.empty((heads,capacity-recent,72),dtype=torch.uint8,device=device)

    @property
    def nbytes(self):
        return sum(t.numel()*t.element_size() for t in (self.keys,self.values,self.cold_k,self.cold_v))

    def reset(self):
        self.size = 0

    def commit(self, k, v, rows):
        # rows is the root-to-leaf path selected by the target verifier.
        if (k.ndim!=3 or k.shape!=v.shape or k.shape[0]!=len(self.keys) or k.shape[2]!=128 or
                any(t.device!=self.keys.device or t.dtype!=self.keys.dtype for t in (k,v))):
            raise ValueError("invalid KV rows")
        if (not rows or rows[0]!=0 or rows[-1]>=k.shape[1] or self.size+len(rows)>self.capacity
                or any(type(i)!=int for i in rows) or any(i>=j for i,j in zip(rows,rows[1:]))):
            raise ValueError("invalid commit interval")
        for row in rows:
            slot = self.size%self.recent
            if self.size>=self.recent:
                index = self.size-self.recent
                self.cold_k[:,index] = pack(self.keys[:,slot],True)
                self.cold_v[:,index] = pack(self.values[:,slot],False)
            self.keys[:,slot] = k[:,row]
            self.values[:,slot] = v[:,row]
            self.size += 1

    def decode(self,q,block=128):
        """Attend one committed query. Online softmax bounds scratch by block size."""
        if (self.size==0 or block<1 or q.ndim!=2 or q.size(1)!=128 or
                q.size(0)%len(self.keys)!=0 or q.device!=self.keys.device):
            raise ValueError("invalid query")
        grouped = q.float().reshape(len(self.keys),-1,128)
        rotated = rotate_head(grouped)
        numer = torch.zeros_like(grouped)
        denom = torch.zeros_like(grouped[...,:1])
        peak = torch.full_like(denom,-torch.inf)
        for cold,length in [(True,max(self.size-self.recent,0)),(False,min(self.size,self.recent))]:
            for start in range(0,length,block):
                chunk = slice(start,min(start+block,length))
                if cold:
                    k = unpack(self.cold_k[:,chunk],True)
                    v = unpack(self.cold_v[:,chunk],False)
                    logits = rotated @ k.transpose(1,2)
                else:
                    k = self.keys[:,chunk].float()
                    v = self.values[:,chunk].float()
                    logits = grouped @ k.transpose(1,2)
                logits /= math.sqrt(128)
                new_peak = torch.maximum(peak,logits.amax(-1,keepdim=True))
                shift = (peak-new_peak).exp()
                weights = (logits-new_peak).exp()
                numer = numer*shift + weights@v
                denom = denom*shift + weights.sum(-1,keepdim=True)
                peak = new_peak
        return (numer/denom).reshape_as(q).to(q.dtype)
