# MCA V4 draft research record

This note records the public DFlash2 findings used to choose the V4 training
work. It does not authorize using RadixArk or P2 checkpoint weights or traces.

## RadixArk checkpoint

The [RadixArk Qwen4 DFlash2 model card](https://huggingface.co/RadixArk/Qwen4-35B-A3B-Dflash2)
publishes a 395,158,784-parameter, five-layer causal GQA draft. Its target
features come from layers 19, 23, 27, 31, and 35, its verification block
contains one anchor and seven proposals, and its low-rank selector uses rank
256 with top-k 16. The checkpoint omits the target embedding, language-model
head, and tokenizer. Serving borrows them from Qwen4. The safetensors file is
Apache-2.0 licensed.

The model card reports pooled acceptance length 4.354 at temperature 1.0 and
4.664 greedy across GSM8K, MATH-500, AIME, HumanEval, MBPP, and MT-Bench. Those
measurements used an NVFP4 Qwen4 target on a GB300 with 64-way concurrency and
eight-token verification. They are acceptance lengths, not Android throughput
or a direct P2 comparison. The model card and repository contain no model-
specific training script, training-data receipt, or optimizer configuration.

## Published training method

The [SpecForge DFlash2 documentation](https://github.com/sgl-project/SpecForge/blob/9d585d67/docs/sections/concepts/DFlash2.md)
and its [DFlash2 objective implementation](https://github.com/sgl-project/SpecForge/blob/9d585d67/specforge/algorithms/objectives/protocols/dflash2.py)
describe the reproducible public method. A frozen target supplies hidden
features. The draft learns unary token distributions with the base token
objective and learns a second low-rank selector over each unary top-k set. The
selector is supervised only where the target token is present in that set.
Its coefficient warms up and ramps over optimizer steps. By default selector
gradients also reach the unary logits and draft hidden states. DFlash2 uses
causal grouped dynamic convolutions to exchange information among block
positions before selecting a coherent token path.

## MCA measurements

The local [exp15 device report](../../../../../.verify/qwen4-mobile/exp15-radix-dflash2/REPORT.md)
records one Q8_0 width-five run on the 12 GB Xiaomi device. It produced 16.88
wall-clock token/s and 65.28 percent accepted proposals, versus 13.35 token/s
and 48.61 percent for H1. The H1 file is **Code v2** (335,442,144 bytes,
SHA-256 prefix bd4bf359). The P2-MCA comparator is a different file
(328,626,400 bytes, SHA-256 prefix c0bdf44c). The H1 label in the older
report cannot establish a RadixArk win over P2. The run was not repeated, output quality
was not manually reviewed, and the native sampler did not confirm the requested
seed. It is useful evidence that proposal quality outweighed draft-step cost
in that one run. Width seven did not improve throughput because target verify
time per round increased. At width five, 3,906 output tokens took 231.46 s.
The 4.2642 delivered tokens per round required 239.88 ms per round, including
26.18 ms drafting and 202.02 ms verifying. Holding fixed overhead of 11.727 s,
length and round time constant, 20 token/s needs about 5.10 tokens per round.
At unchanged delivery the round budget instead falls to about 200 ms.

The exact model revision examined is [162f0a55](https://huggingface.co/RadixArk/Qwen4-35B-A3B-Dflash2/blob/162f0a55c9d0649a91eaf7d4514df15f6c5c95c8/config.json).
The general method linked above does not establish this checkpoint's recipe.

The local [V3 report](../../../../../.verify/qwen4-mobile/exp14-v3-20tps-20261219-145745/REPORT.md)
records 35,328 historical training tokens, a 5.63 training delivery versus
about 2.06 on development data, and an eight-prompt host comparison where P2
delivered 2.47 tokens per round versus V3's 1.73. This is the main reason V4
adds fresh topic-diverse teacher traces and selects checkpoints on rejection
delivery rather than training loss. The V4 fit also retains those historical
V3 training waves, which have hashes and valid trace records but lack the
original teacher-build receipt and target-asset receipt. That legacy-data
limitation remains explicit in the V4 run record.

## V4 decisions

- Start all parameters from a recorded random seed. Train from target-only
  Qwen4 traces. Do not load P2 or RadixArk weights, outputs, or proposals.
- Retain the MCA five-tap input and MCAPFX02 deployment layout for this first
  V4 generation. Use a 512-wide state to add capacity while keeping the
  existing native runtime path.
- Keep causal predecessor conditioning in the recurrent draft and its learned
  transition retrieval. The V4 token-distribution objective trains those
  existing path scores without changing the proposal probability contract.
- Build a 16,384-row train-mass vocabulary from the expanded traces. This is
  wider than V3's 8,192-row shortlist and avoids a 248,320-way mobile output
  head in the first V4 candidate.
- Weight positions zero and one most strongly. Exact delivery depends on the
  first accepted proposal, and the local V3 deficit is concentrated there.
- Keep a separate prompt-level blind split and reserve the existing P2 prompt
  fixture for paired comparison. Select on per-task development delivery.
- Compare total delivery and proposal latency. Do not treat acceptance length
  alone as device speed.

V4 contains independently initialized and trained parameters. The training
signals are produced by Qwen4. Review the Qwen4 model license and any intended
redistribution terms before describing the distilled weights as unrestricted.
