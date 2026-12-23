"""CPU invariants for packed KV layout, rotation, causality, and draft vocab."""
import unittest

import torch
import torch.nn.functional as F
from kv4_codec import attention, pack, rotate_head, unpack
from dflash_replay import draft_vocab, select
from mixed_cache import MixedCache


class CodecTest(unittest.TestCase):
    def test_streaming_tree_commit(self):
        cache = MixedCache(2,17,5,"cpu")
        self.assertEqual(cache.nbytes,2*(5*512+12*140))
        q = torch.randn(1,12,16,128)
        k,v = [torch.randn(2,32,128).half() for _ in range(2)]
        path = [0,2,3,7]
        selected = [base+j for base in range(0,32,8) for j in path]
        ref = attention(q,k[:,selected].unsqueeze(0),v[:,selected].unsqueeze(0),5)
        for base in range(0,32,8):
            cache.commit(k[:,base:base+8],v[:,base:base+8],path)
            idx = cache.size-1
            for block in (3,128):
                torch.testing.assert_close(cache.decode(q[0,:,idx],block),ref[0,:,idx],
                                           atol=3e-6,rtol=3e-5)
        with self.assertRaises(ValueError):
            cache.commit(k,v,path)
        self.assertEqual(cache.size,16)
        cache.reset()
        with self.assertRaises(ValueError):
            cache.decode(q[0,:,0])
        cache.commit(k,v,[0])
        torch.testing.assert_close(cache.decode(q[0,:,0]),ref[0,:,0])

    def setUp(self):
        torch.manual_seed(72)

    def test_layout(self):
        x = torch.randn(2,8,3,128)
        for key,width in [(True,68),(False,72)]:
            raw = pack(x,key)
            self.assertEqual(raw.shape,(2,8,3,width))
            self.assertEqual(raw.element_size(),1)
            decoded = unpack(raw,key)
            ref = rotate_head(x) if key else x
            self.assertLess(float((decoded-ref).norm()/ref.norm()),.15)
            self.assertTrue(torch.isfinite(unpack(pack(x*0,key),key)).all())
            with self.assertRaises(ValueError):
                unpack(raw,not key)

    def test_rotation(self):
        x = torch.randn(4,128)
        torch.testing.assert_close(rotate_head(rotate_head(x)),x,atol=3e-6,rtol=3e-6)

    def test_causal_age_and_chunks(self):
        q,k,v = [torch.randn(1,h,132,128) for h in (6,1,1)]
        ref = F.scaled_dot_product_attention(q,k,v,is_causal=True)
        torch.testing.assert_close(attention(q,k,v,132),ref,atol=2e-6,rtol=2e-5)
        y = attention(q,k,v,32)
        torch.testing.assert_close(y[:,:,:32],ref[:,:,:32],atol=2e-6,rtol=2e-5)
        for pos in (32,90,127,128,131):
            end = pos+1
            a = attention(q[:,:,:end],k[:,:,:end],v[:,:,:end],32)
            torch.testing.assert_close(y[:,:,pos],a[:,:,pos],atol=2e-6,rtol=2e-5)

    def test_map(self):
        for size in (32768,65536,98304):
            m = draft_vocab(size,"cpu")
            self.assertEqual(len(m),size)
            self.assertTrue(bool((m[1:]>m[:-1]).all()))
            self.assertEqual(m[-16384].item(),149760)
            self.assertIn(166101,m)

    def test_selector_global_ids(self):
        w = {"selector_hidden":torch.zeros(1,2),
             "selector_predecessor":torch.zeros(300,1),
             "selector_successor":torch.zeros(300,1)}
        h = torch.ones(1,7,2)
        head = torch.arange(40,dtype=torch.float32).view(20,2)
        mapped = torch.arange(20)+200
        top,cands,_ = select(w,h,head,torch.tensor([1]),mapped)
        self.assertEqual(top.tolist(),[[219]*7])
        self.assertEqual(cands[0][0],list(range(219,203,-1)))
