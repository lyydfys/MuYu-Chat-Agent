"""Randomly initialized block draft using only MCA's target-feature interface."""

from __future__ import annotations

import torch
from torch import nn
from torch.nn import functional as F


class DraftBlock(nn.Module):
    def __init__(self, width: int, heads: int, feed_forward: int):
        super().__init__()
        if width % heads:
            raise ValueError("hidden width must divide attention heads")
        self.width = width
        self.heads = heads
        self.head_width = width // heads
        self.attn_norm = nn.LayerNorm(width)
        self.qkv = nn.Linear(width, 3 * width)
        self.attn_output = nn.Linear(width, width)
        self.ffn_norm = nn.LayerNorm(width)
        self.ffn_gate_up = nn.Linear(width, 2 * feed_forward)
        self.ffn_down = nn.Linear(feed_forward, width)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        batch, length, _ = x.shape
        normalized = self.attn_norm(x)
        q, k, v = self.qkv(normalized).chunk(3, dim=-1)
        q = q.view(batch, length, self.heads, self.head_width).transpose(1, 2)
        k = k.view(batch, length, self.heads, self.head_width).transpose(1, 2)
        v = v.view(batch, length, self.heads, self.head_width).transpose(1, 2)
        attention = F.scaled_dot_product_attention(q, k, v, is_causal=True)
        attention = attention.transpose(1, 2).contiguous().view(batch, length, self.width)
        x = x + self.attn_output(attention)
        gate, up = self.ffn_gate_up(self.ffn_norm(x)).chunk(2, dim=-1)
        return x + self.ffn_down(F.silu(gate) * up)


class MaskedBlockDraft(nn.Module):
    """Predict a block from one target feature vector, an anchor, and mask slots."""

    def __init__(
        self,
        vocab: int,
        width: int = 768,
        layers: int = 4,
        heads: int = 12,
        feed_forward: int = 2048,
        block: int = 5,
        feature_width: int = 10240,
    ):
        super().__init__()
        if vocab < 32 or width < 64 or layers < 1 or block != 5 or feature_width != 10240:
            raise ValueError("unsupported masked draft dimensions")
        if width % heads:
            raise ValueError("hidden width must divide attention heads")
        self.vocab = vocab
        self.width = width
        self.layers = layers
        self.heads = heads
        self.feed_forward = feed_forward
        self.block = block
        self.feature_width = feature_width
        self.context_norm = nn.LayerNorm(feature_width)
        self.context_projection = nn.Linear(feature_width, width)
        self.embedding = nn.Embedding(vocab + 2, width)
        self.position = nn.Parameter(torch.empty(1, block + 2, width))
        self.blocks = nn.ModuleList(
            DraftBlock(width, heads, feed_forward) for _ in range(layers)
        )
        self.output_norm = nn.LayerNorm(width)
        self.reset_parameters()

    def reset_parameters(self) -> None:
        for module in self.modules():
            if isinstance(module, nn.Linear):
                nn.init.xavier_uniform_(module.weight)
                if module.bias is not None:
                    nn.init.zeros_(module.bias)
            elif isinstance(module, nn.LayerNorm):
                nn.init.ones_(module.weight)
                nn.init.zeros_(module.bias)
        nn.init.normal_(self.embedding.weight, std=0.02)
        nn.init.normal_(self.position, std=0.01)

    def forward(
        self,
        features: torch.Tensor,
        anchor: torch.Tensor,
        mapping: torch.Tensor,
    ) -> torch.Tensor:
        if features.ndim != 2 or features.shape[-1] != self.feature_width:
            raise ValueError("feature shape")
        if anchor.ndim != 1 or len(anchor) != len(features):
            raise ValueError("anchor shape")
        anchor_local = mapping[anchor.long()]
        anchor_local = torch.where(
            anchor_local >= 0,
            anchor_local,
            torch.full_like(anchor_local, self.vocab),
        )
        mask_ids = torch.full(
            (len(anchor), self.block), self.vocab + 1, device=anchor.device, dtype=torch.long
        )
        tokens = torch.cat([anchor_local[:, None], mask_ids], dim=1)
        context = self.context_projection(self.context_norm(features.float()))[:, None]
        x = torch.cat([context, self.embedding(tokens)], dim=1)
        x = x + self.position[:, : x.shape[1]]
        for layer in self.blocks:
            x = layer(x)
        return F.linear(
            self.output_norm(x[:, 2:]), self.embedding.weight[: self.vocab]
        )


class HistoryMaskedBlockDraft(nn.Module):
    """Use committed target features and tokens as causal draft context."""

    def __init__(
        self,
        vocab: int,
        width: int = 768,
        layers: int = 4,
        heads: int = 12,
        feed_forward: int = 2048,
        context_window: int = 16,
        block: int = 5,
        feature_width: int = 10240,
    ):
        super().__init__()
        if (
            vocab < 32
            or width < 64
            or layers < 1
            or context_window < 1
            or block != 5
            or feature_width != 10240
            or width % heads
        ):
            raise ValueError("unsupported history masked draft dimensions")
        self.vocab = vocab
        self.width = width
        self.layers = layers
        self.heads = heads
        self.feed_forward = feed_forward
        self.context_window = context_window
        self.block = block
        self.feature_width = feature_width
        self.context_norm = nn.LayerNorm(feature_width)
        self.context_projection = nn.Linear(feature_width, width)
        self.embedding = nn.Embedding(vocab + 3, width)
        self.position = nn.Parameter(
            torch.empty(1, context_window + block, width)
        )
        self.blocks = nn.ModuleList(
            DraftBlock(width, heads, feed_forward) for _ in range(layers)
        )
        self.output_norm = nn.LayerNorm(width)
        self.reset_parameters()

    def reset_parameters(self) -> None:
        for module in self.modules():
            if isinstance(module, nn.Linear):
                nn.init.xavier_uniform_(module.weight)
                if module.bias is not None:
                    nn.init.zeros_(module.bias)
            elif isinstance(module, nn.LayerNorm):
                nn.init.ones_(module.weight)
                nn.init.zeros_(module.bias)
        nn.init.normal_(self.embedding.weight, std=0.02)
        nn.init.normal_(self.position, std=0.01)

    def forward(
        self,
        features: torch.Tensor,
        tokens: torch.Tensor,
        context_valid: torch.Tensor,
        mapping: torch.Tensor,
    ) -> torch.Tensor:
        if (
            features.ndim != 3
            or tuple(features.shape[1:]) != (self.context_window, self.feature_width)
            or tokens.shape != features.shape[:2]
            or context_valid.shape != features.shape[:2]
        ):
            raise ValueError("history context shape")
        safe_tokens = tokens.clamp(min=0).long()
        local = mapping[safe_tokens]
        local = torch.where(
            tokens < 0,
            torch.full_like(local, self.vocab + 2),
            torch.where(local >= 0, local, torch.full_like(local, self.vocab)),
        )
        context = self.context_projection(self.context_norm(features.float()))
        context = context + self.embedding(local)
        mask_ids = torch.full(
            (len(tokens), self.block),
            self.vocab + 1,
            device=tokens.device,
            dtype=torch.long,
        )
        queries = self.embedding(mask_ids)
        x = torch.cat([context, queries], dim=1)
        x = x + self.position[:, : x.shape[1]]
        key_valid = torch.cat(
            [context_valid.bool(), torch.ones_like(mask_ids, dtype=torch.bool)], dim=1
        )
        allowed = prefix_block_attention_mask(
            self.context_window, self.block, key_valid
        )
        for layer in self.blocks:
            x = layer_with_mask(layer, x, allowed)
        return F.linear(
            self.output_norm(x[:, self.context_window :]),
            self.embedding.weight[: self.vocab],
        )


def layer_with_mask(
    layer: DraftBlock, x: torch.Tensor, allowed: torch.Tensor
) -> torch.Tensor:
    batch, length, _ = x.shape
    normalized = layer.attn_norm(x)
    q, k, v = layer.qkv(normalized).chunk(3, dim=-1)
    q = q.view(batch, length, layer.heads, layer.head_width).transpose(1, 2)
    k = k.view(batch, length, layer.heads, layer.head_width).transpose(1, 2)
    v = v.view(batch, length, layer.heads, layer.head_width).transpose(1, 2)
    attention = F.scaled_dot_product_attention(
        q, k, v, attn_mask=allowed[:, None, :, :], is_causal=False
    )
    attention = attention.transpose(1, 2).contiguous().view(batch, length, layer.width)
    x = x + layer.attn_output(attention)
    gate, up = layer.ffn_gate_up(layer.ffn_norm(x)).chunk(2, dim=-1)
    return x + layer.ffn_down(F.silu(gate) * up)


def prefix_block_attention_mask(
    context_window: int, block: int, key_valid: torch.Tensor
) -> torch.Tensor:
    """Causal history plus a bidirectional, fully masked draft block."""
    if key_valid.ndim != 2 or key_valid.shape[1] != context_window + block:
        raise ValueError("attention key mask shape")
    length = context_window + block
    allowed = torch.zeros(
        (length, length), device=key_valid.device, dtype=torch.bool
    )
    allowed[:context_window, :context_window] = torch.ones(
        (context_window, context_window), device=key_valid.device, dtype=torch.bool
    ).tril()
    allowed[context_window:, :] = True
    result = allowed[None, :, :] & key_valid[:, None, :]
    # Padded history queries are ignored downstream. Give each one a safe
    # key so scaled-dot-product attention never receives an all-masked row.
    result[:, :context_window, 0] |= ~key_valid[:, :context_window]
    return result
