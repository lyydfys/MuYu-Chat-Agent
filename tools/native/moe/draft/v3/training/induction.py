"""Predict from similar earlier transitions in the same verified answer."""

import math

import torch
from prefix_model import BLOCK, PrefixGRU
from torch import nn
from torch.nn import functional as F


class TransitionGRU(PrefixGRU):
    """Learn when an earlier token transition can be used again.

    Memory slot r describes the transition ending at t[r]. Its address is
    computed from taps at r-1 and the input token t[r-1]. Its value contains
    the next verified taps at r. For origin i only slots 1..i are visible.
    During a rollout the GRU estimates states for tentative prefixes.
    """

    def __init__(self, **config):
        super().__init__(**config)
        width = self.norm.normalized_shape[0]
        dim = self.query.out_features
        self.address = nn.Linear(width, dim, bias=False)
        self.word_address = nn.Linear(self.embed.embedding_dim, dim, bias=False)
        self.readout = nn.Linear(width, width, bias=False)
        self.reuse = nn.Linear(width, 1)
        self.strength = nn.Parameter(torch.linspace(2.0, 1.0, BLOCK))
        self.sharpness = nn.Parameter(torch.tensor(2.2))
        nn.init.constant_(self.reuse.bias, -1.5)

    def contextualize(self, states, words, decoded, used, eligible):
        # Sharing the address projection keeps the first query on exactly
        # the same feature scale as the verified memory keys.
        word = self.word_address(words)
        past = self.address(states)
        estimated = self.address(self.align(decoded[:-1]))
        query = torch.cat((past[None, :-1], estimated), 0) + word[used]
        keys = F.normalize(past[:-1] + word[:-1], dim=-1)
        cosine = F.normalize(query, dim=-1) @ keys.T
        visible = eligible[None, :-1, 1:]
        score = self.sharpness.clamp(0, 4).exp() * (cosine - 0.50)
        # Slot 0 has no predecessor. Give it a null value to permit
        # abstention at every origin, including the first generated token.
        scores = F.pad(score.masked_fill(~visible, -torch.inf), (1, 0))
        attention = scores.softmax(-1)[..., 1:]
        context = attention @ self.readout(states[1:])
        fused = decoded + self.reuse(decoded).sigmoid() * context
        prior = self.strength[:, None, None] * cosine
        return fused, F.pad(prior, (1, 0))


class LateTransitionGRU(TransitionGRU):
    """Add a separately trained adapter for the final Qwen4 transformer block."""

    def __init__(self, **config):
        super().__init__(**config)
        self.late = nn.Linear(2048, self.norm.normalized_shape[0], bias=False)
        self.late_gate = nn.Parameter(torch.tensor(0.05))
        nn.init.xavier_uniform_(self.late.weight, gain=0.1)

    def extra_context(self, features):
        if features is None:
            return None
        if features.ndim != 2 or features.shape[1] != 2048:
            raise ValueError("invalid final-layer feature shape")
        normalized = F.normalize(features.float(), dim=-1) * math.sqrt(2048)
        return self.late(normalized) * self.late_gate
