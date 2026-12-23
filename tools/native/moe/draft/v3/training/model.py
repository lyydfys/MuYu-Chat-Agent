"""Independent MCA RenewalGRU V3 draft, initialized from random parameters."""

import torch
from torch import nn
from torch.nn import functional as F


class RenewalGRU(nn.Module):
    def __init__(self, vocab, embedding=128, width=256, features=10240):
        super().__init__()
        if vocab < 32 or width < 32 or features != 10240:
            raise ValueError("model dimensions")
        self.vocab = vocab
        self.embedding = nn.Embedding(vocab + 1, embedding)
        self.feature_norm = nn.LayerNorm(features)
        self.context = nn.Linear(features, width)
        self.cell = nn.GRUCell(embedding, width)
        self.state_norm = nn.LayerNorm(width)
        self.output = nn.Linear(width, vocab)
        self.reset_parameters()

    def reset_parameters(self):
        for p in self.parameters():
            if p.ndim > 1:
                nn.init.xavier_uniform_(p)
            else:
                nn.init.zeros_(p)
        nn.init.ones_(self.feature_norm.weight)
        nn.init.ones_(self.state_norm.weight)
        nn.init.normal_(self.embedding.weight, std=0.02)

    def begin(self, features):
        if features.ndim != 2 or features.shape[-1] != 10240:
            raise ValueError("feature shape")
        features = features.float()
        return torch.tanh(self.context(self.feature_norm(features)))

    def step(self, token, state, mapping):
        if token.ndim != 1 or token.shape != state.shape[:1]:
            raise ValueError("token batch")
        local = mapping[token.long()]
        local = torch.where(local >= 0, local, torch.full_like(local, self.vocab))
        next_state = self.cell(self.embedding(local), state)
        logits = self.output(self.state_norm(next_state))
        return logits, next_state

    def forward(self, features, tokens, mapping):
        if tokens.ndim != 2 or tokens.shape[0] != features.shape[0]:
            raise ValueError("sequence batch")
        state = self.begin(features)
        rows = []
        for i in range(tokens.shape[1]):
            logits, state = self.step(tokens[:, i], state, mapping)
            rows.append(logits)
        return torch.stack(rows, dim=1)

    def distribution(self, features, tokens, mapping, temperature=0.6):
        return F.softmax(self(features, tokens, mapping) / temperature, dim=-1)
