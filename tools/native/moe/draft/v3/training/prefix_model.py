"""Causal prefix retrieval for a target-conditioned, recurrent draft."""

from __future__ import annotations

import math

import torch
from torch import nn
from torch.nn import functional as F

BLOCK = 5
LOOKBACK = 384
MATCH = 8
TEMPERATURE = 0.6


def tap_norm(features):
    """Give each of five independently scaled target layers one vote."""
    taps = features.float().unflatten(-1, (5, 2048))
    return (F.normalize(taps, dim=-1) * math.sqrt(2048)).flatten(-2)


def suffix_matches(tokens):
    """[i,r] counts equal suffix tokens ending at i and just before r."""
    n = len(tokens)
    equal = tokens[:, None] == tokens[None, :]
    matched = torch.zeros((n, n), dtype=torch.long, device=tokens.device)
    for _ in range(MATCH):
        matched = (F.pad(matched[:-1, :-1], (1, 0, 1, 0)) + 1) * equal
    return F.pad(matched[:, :-1], (1, 0))


def position_features(tokens):
    n = len(tokens)
    index = torch.arange(n, device=tokens.device)
    delta = index[:, None] - index[None, :]
    eligible = (delta >= 0) & (delta < LOOKBACK)
    distance = (delta.clamp_min(0) + 1).float().log2().long()
    return suffix_matches(tokens), eligible, distance.clamp_max(9)


class PrefixGRU(nn.Module):
    """Each origin sees only committed teacher taps and its own tentative tokens."""

    def __init__(self, vocab, width=320, embedding=128, key_dim=64, dropout=0.12):
        super().__init__()
        if not (32 <= vocab <= 65536 and 32 <= width <= 768):
            raise ValueError("invalid vocabulary or state size")
        if not (8 <= embedding <= 512 and 8 <= key_dim <= 256 and 0 <= dropout < 1):
            raise ValueError("invalid embedding, key size or dropout")
        self.vocab = vocab
        self.embed = nn.Embedding(vocab + 1, embedding)
        self.encode = nn.Linear(10240, width)
        self.norm = nn.LayerNorm(width)
        self.cell = nn.GRUCell(embedding, width)
        self.post = nn.LayerNorm(width)
        self.output = nn.Linear(width, vocab)
        self.key = nn.Linear(width + embedding, key_dim, bias=False)
        self.query = nn.Linear(width, key_dim, bias=False)
        self.null = nn.Linear(width, 1)
        self.align = nn.Linear(width, width)
        self.dropout = nn.Dropout(dropout)
        self.register_buffer("center", None, persistent=False)
        self.register_buffer("gain", None, persistent=False)
        self.match = nn.Parameter(
            torch.tensor([0.0, 1.0, 2.0, 3.0, 4.0, 5.0, 5.5, 6.0, 6.5])
        )
        self.distance = nn.Parameter(-0.45 * torch.arange(10, dtype=torch.float))
        self.horizon = nn.Parameter(torch.zeros(BLOCK))
        nn.init.normal_(self.embed.weight, std=0.45)
        nn.init.constant_(self.null.bias, 4.5)
        nn.init.zeros_(self.output.bias)
        nn.init.xavier_uniform_(self.output.weight)

    def contextualize(self, states, words, decoded, used, eligible):
        """Return the decoder representation and optional causal copy prior."""
        return decoded, None

    def extra_context(self, features):
        if features is not None:
            raise ValueError("this prefix architecture does not accept extra features")

    def forward(
        self, features, tokens, local, positions, scale=1.0, extra_features=None
    ):
        # Teacher rows x[i] were computed BEFORE sampling t[i]. Only x[:i+1]
        # are available when proposing t[i+1] through t[i+5].
        n = len(tokens)
        if features.shape != (n, 10240) or n < 2 or n > 512 or local.shape != (n,):
            raise ValueError("bad draft sequence")
        matches, eligible, distance = positions
        x = tap_norm(features)
        if self.center is not None:
            x = (x - self.center) * self.gain
        encoded = self.norm(self.encode(self.dropout(x)))
        extra = self.extra_context(extra_features)
        if extra is not None:
            if extra.shape != (n, encoded.shape[-1]):
                raise ValueError("invalid extra context shape")
            encoded = encoded + extra
        states = torch.tanh(encoded)
        words = self.embed(local.clamp_max(self.vocab))
        keys = self.key(torch.cat((states, words), -1))
        state = states[:-1]
        hidden = []
        index = torch.arange(n - 1, device=tokens.device)
        steps = torch.arange(BLOCK, device=tokens.device)
        used = (index[None] + steps[:, None]).clamp_max(n - 1)
        for word in words[used].unbind():
            state = self.cell(word, state)
            hidden.append(state)
        decoded = self.post(torch.stack(hidden))
        decoded, prior = self.contextualize(states, words, decoded, used, eligible)
        logits = self.output(self.dropout(decoded)).float()
        generation = F.softmax(logits / (TEMPERATURE * scale), dim=-1)
        attention = self.query(decoded).float() @ keys.float().T
        attention = attention * (keys.size(-1) ** -0.5)
        attention = attention + self.match[matches[used]] + self.distance[distance[:-1]]
        if prior is not None:
            attention = attention + prior
        attention = attention.masked_fill(~eligible[None, :-1], -torch.inf)
        null = self.null(decoded).float() + self.horizon[:, None, None]
        choice = torch.cat((attention, null), -1).softmax(-1)
        return generation, choice, self.align(decoded), states


def merge(generation, choice, local):
    """Preserve every copied global ID, including repeats and unseen identifiers."""
    if choice.shape != (*generation.shape[:-1], len(local) + 1):
        raise ValueError("invalid copy scores")
    # The n extra slots are addressed only by prefix IDs, never by future labels.
    result = F.pad(generation * choice[..., -1:], (0, len(local)))
    index = local.expand(*result.shape[:-1], -1)
    return result.scatter_add(-1, index, choice[..., :-1])
