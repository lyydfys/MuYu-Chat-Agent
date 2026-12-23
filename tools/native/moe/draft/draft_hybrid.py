"""Keep full context and the last block while shrinking draft computation.

The teacher context projection and the final layer are frozen. They retain
their GGUF values, including the original quantization error.
"""
import torch
from torch import nn
from torch.nn import functional as F

from backbone_model import norm, allowed
from backbone_surgery import narrow, reconstruct, selected
from calibrate import require


class SplitBlock(nn.Module):
    """Use the original injected-context K/V projection on every prefix."""
    def __init__(self, student, teacher):
        super().__init__()
        self.block = student
        self.register_buffer('k', teacher.params['attn_k'].detach())
        self.register_buffer('v', teacher.params['attn_v'].detach())

    def forward(self, x, context, mask, positions):
        return self.block(x, context, mask, positions, (self.k, self.v))


class FourPlusOne(nn.Module):
    def __init__(self, teacher, narrow_net, matrix):
        super().__init__()
        self.fc = teacher.fc
        self.ctx_norm = teacher.ctx_norm
        self.output_norm = teacher.output_norm
        self.input = narrow_net.input
        self.branch = nn.ModuleList(SplitBlock(s,t) for s,t in
                                    zip(narrow_net.blocks[:4],teacher.blocks[:4]))
        self.restore = nn.Parameter(matrix)
        self.last = teacher.blocks[-1]
        require(not any(p.requires_grad for p in self.last.parameters()), "unfrozen tail")

    def forward(self, noise, context, starts):
        mask = allowed(starts, len(context), noise.shape[1])
        positions = starts[:, None] + torch.arange(noise.shape[1], device=noise.device)
        ctx = norm(self.fc(context), self.ctx_norm)
        base = self.input(noise)
        x = base
        for layer in self.branch:
            x = layer(x, ctx, mask, positions)
        # Reconstruct residual *updates* only. Never compress the direct
        # anchor and mask embedding residuals, which dominate several layers.
        x = noise + (x - base) @ self.restore
        return norm(self.last(x, ctx, mask, positions), self.output_norm)


@torch.no_grad()
def calibration(teacher, batches):
    for item in batches:
        ctx = norm(teacher.fc(item.ctx), teacher.ctx_norm)
        for i in range(0, len(item.x), 16):
            x = item.x[i:i+16]
            starts = item.pos[i:i+16]
            mask = allowed(starts, len(ctx), x.shape[1])
            pos = starts[:,None] + torch.arange(x.shape[1], device=x.device)
            base = x
            for block in teacher.blocks[:4]:
                x = block(x, ctx, mask, pos)
            yield (x-base).flatten(0,1)


@torch.no_grad()
def create(teacher, train, width=1024):
    net, _, idx = narrow(teacher, torch.cat([r.ctx[:int(r.pos[-1])] for r in train]),
                         torch.cat([r.out[:,1:] for r in train]), width)
    restore = reconstruct(torch.cat(list(calibration(teacher,train))), idx)
    # The context path is reused intact. The draft K/V weights operate on
    # the local, normalized noise states and can be calibrated independently.
    for s, t in zip(net.blocks[:4],teacher.blocks[:4]):
        for key in ('attn_k','attn_v'):
            s.params[key].copy_(t.params[key][:,idx])
    return FourPlusOne(teacher,net,restore)


@torch.no_grad()
def prune_ffn(teacher, train, fraction=.5):
    """Retain FFN channels with high activation energy in each of blocks 0-3."""
    from backbone_model import convolve
    require(0 < fraction < 1, "bad retention ratio")
    scores = [torch.zeros(len(layer.params['ffn_up']),device=teacher.fc.weight.device)
              for layer in teacher.blocks[:4]]
    def collect(index):
        def hook(block, args, value):
            # The residual after attention is cached by a forward-only tap.
            h = residual.pop()
            p = block.params
            y = norm(h, p['ffn_norm'])
            dyn = F.linear(y, p['ffn_conv_proj'])
            y = convolve(y, p['ffn_conv_base'], dyn, 0)
            activation = F.silu(F.linear(y,p['ffn_gate'])) * F.linear(y,p['ffn_up'])
            scores[index].add_(activation.square().sum((0,1)))
        return hook
    residual = []
    handles = []
    for i,layer in enumerate(teacher.blocks[:4]):
        handles.append(layer.register_forward_hook(collect(i)))
        layer.ffn_observer = residual.append
    try:
        for item in train:
            item.apply(teacher)
    finally:
        for layer in teacher.blocks[:4]:
            del layer.ffn_observer
        for handle in handles:
            handle.remove()
    require(not residual, "unpaired activations")
    from copy import deepcopy
    net = deepcopy(teacher)
    for score, layer in zip(scores, net.blocks[:4]):
        params = layer.params
        m = len(score)
        size = round(m*fraction/256)*256
        require(0 < size < m, "unusable pruned size")
        idx = selected(score * params['ffn_down'].square().sum(0), size)
        for name in ('ffn_gate','ffn_up'):
            params[name] = nn.Parameter(params[name][idx].contiguous(),requires_grad=False)
        params['ffn_down'] = nn.Parameter(params['ffn_down'][:,idx].contiguous(),requires_grad=False)
    return net
