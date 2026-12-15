# Nanbeige4.3-3B → Genie / QNN bundle 执行手册

适用版本：QAIRT 2.45.0.260326（本地 `E:\tools\qairt-sdk\2.45.0.260326`）
模型：`nanbeige/Nanbeige4.3-3B`（ModelScope，22 层 × `num_loops=2`）

---

## 0. 先纠正一个前提

上一轮我给的“HF → ONNX → 校准 → DLC → context binary”是**通用图（CNN/视觉）**的 QNN 链路，**不是 LLM 链路**。QAIRT 2.45 对 LLM 只提供一条官方通道：把 HF 权重目录直接压成 Genie 可加载的 `.bin`，全程没有 ONNX、没有校准数据集、没有 DLC。

依据（本地 SDK 实测，非推测）：

| 事实 | 证据 |
| --- | --- |
| LLM 只需一条命令 | `E:\tools\qairt-sdk\2.45.0.260326\bin\x86_64-linux-clang\qnn-genai-transformer-composer` |
| 参数只有 8 个 | `--model --config_file --quantize --outfile --lora --lm_head_precision --export_tokenizer_json --dump_lut` |
| 量化在 composer 内部 | `--quantize {Z4,Z4_FP16,Z8,Q4}`，无 `--input_list` 校准参数 |
| 产物是单个 bin | `--outfile` 必须 `.bin`，Genie 侧 `model.type = "library"` |
| 需要 Linux x86_64 | `lib/python/qti/aisw/genai/` 走 `libPyGenie`，`linux-x86_64/libPyGenie.so` |

所以“上 Notebook 跑 HF→ONNX→校准”这个方案本身不成立。真正要做的是判断 **composer 能不能表达 Nanbeige 的 loop 结构**。

---

## 1. 硬事实（已核实）

| 项 | 值 | 来源 |
| --- | --- | --- |
| 物理层 | 22 | `config.json` `num_hidden_layers` |
| `num_loops` | 2 | `config.json` / GGUF `nanbeige.num_loops` |
| `skip_loop_final_norm` | `false` | 同上 |
| 逻辑层 | 44 | 22 × 2 |
| hidden / ff | 3072 / 10752 | GGUF `nanbeige.embedding_length` / `feed_forward_length` |
| heads / kv heads / head_dim | 48 / 8 / 128 | GGUF |
| rope_theta / eps / vocab | 1.2e8 / 1e-5 / 166144 | GGUF |
| 词嵌入绑定 | 否（`tie_word_embeddings=false`） | `config.json` |

`third_party/llama.cpp/src/models/nanbeige.cpp` 的建图语义：

1. 44 个逻辑层，权重共享（`layers[i + j*22] = layers[i]`），每层独立 KV；
2. 第 21 层之后、第 22 层之前，对残差流额外做一次 `output_norm`（`skip_loop_final_norm=false` 时）；
3. 第 43 层之后再做 `output_norm` + `lm_head`。

**第 2 条是致命的**：Genie composer 的 decoder 栈是均匀的，只有 `architecture.num_decoders` 和全局 `operation.normalization`，整份 `qti/aisw/genai/` 里没有任何 `num_loops`、loop、循环或“层间额外 norm”的字段。

结论：

- **精确等价：做不到。** 不是算力问题，是 schema 表达力问题。
- **近似不可用（已实测，见下）。**

### 1.1 实测结论：路线关闭

2026-12-12 在 ModelScope Notebook 上跑完，单条 chat 模板文本（43 token）、43 个位置、CPU bf16：

| 变体 | meanKL | top-1 | NLL（ref / unroll） |
| --- | --- | --- | --- |
| 44 层展开，无边界 norm | 7.30623 | 0.238 | 10.3284 / 11.3853 |
| 44 层展开，**hook 补上边界 norm** | **0.00000** | **1.000** | 10.3284 / 10.3284 |

两点：

1. 补上那次 norm 后逐位 logits 全等 → `nanbeige_genie_unroll.py` 的 44 层构造是正确的，层映射、权重复制、shard 布局都没问题。
2. 不补则 top-1 只有 23.8%、困惑度恶化 1.06 nat → 不是“轻微近似”，是换了一个模型。

因此 **QAIRT 2.45 的 Genie composer 不可能产出可用的 Nanbeige4.3 产物**。残差流归一化在 pre-norm 栈里没有槽位：`architecture.connector` / `operation.normalization` / 全部 `tensor.*` 字段都不能表达“第 21 与第 22 层之间的一次额外 RMSNorm”。

保留本手册的用途：如果将来 QAIRT 增加 loop 或层间 norm 支持，阶段 A 的对齐脚本可以直接复用；`nanbeige_genie_unroll.py` 也可用于别的验证场景。

剩余的唯一技术路径是自己写 QNN runner（`qairt-converter` + `qnn-context-binary-generator` 导出任意图，应用侧自己管 KV 和每 token 的图执行），不再经过 Genie 的 `QnnGenAiTransformer`。那是应用层重写，不是转换问题，且性能收益未证明。

---

## 2. 设备与额度

| 项 | 值 | 对本任务 |
| --- | --- | --- |
| AMD 实例 | 23 核 / 200GB 内存 / 192GB 显存 / 100h | 够 |
| 持久盘 | `/mnt/workspace` 100GB | 够（原始 8GB + 展开 14GB + 产物 3GB） |
| 单次时长 | 10h 上限，空闲 1h 关机 | 必须分阶段断点续跑 |

阶段 A 用 CPU 实例即可（不需要 GPU）；阶段 B 是 Python 逐张量量化，也不吃 GPU。所以**别开 AMD，开免费 CPU 实例就够**，省额度。

### 能不能用 GPU 实例

能跑，但 GPU 对转换没有加速效果：

- `qti/aisw/genai/` 全目录没有一处 CUDA 调用；`torch` 只在 `qnn_genai_transformer_utils.py` 里作为旧 `.bin` 检查点的反序列化 shim 出现，走 safetensors 时完全不经过。
- `OutputFile.write_all` 是逐个张量 lazy load → `astype` → 量化 → 写盘，峰值内存只取决于最大的单个张量（`lm_head` 166144×3072×F32 ≈ 2GB），不是整模型。
- 所以 24GB 显存全程闲置，GPU 实例只是让阶段 A 的 8 条 prompt 前向从"分钟级"变成"秒级"。

真正的约束是磁盘不是算力：原始 8GB + 展开 14GB + 产物 1.6GB ≈ 24GB，任何实例的 100GB 持久盘都够。

注意 venv 里的 torch 不一定是 CUDA 版：GPU 实例上要么用镜像自带的 torch，要么
`pip install torch --index-url https://download.pytorch.org/whl/cu124`，否则会静默装成 CPU wheel，白开 GPU。

---

## 3. 阶段 0：本地打包 SDK（约 780MB）

完整 SDK 3.86GB，composer 实际只依赖 5 个路径，压完约 105MB。

```powershell
$root = "E:\tools\qairt-sdk\2.45.0.260326"
tar -czf E:\qairt-min.tar.gz -C $root `
  "bin/envsetup.sh" `
  "bin/x86_64-linux-clang/qnn-genai-transformer-composer" `
  "lib/x86_64-linux-clang" `
  "lib/python/qti/aisw/genai" `
  "include"
(Get-Item E:\qairt-min.tar.gz).Length / 1MB   # 期望 ~105
```

裁剪依据：`qti/aisw/genai/**`（1.5MB）只互相 import，不碰 `qti/aisw/converters`（295MB，ONNX/TF 前端，LLM 链路用不到）；`libPyGenie.so` 只链接 `libGenie.so`，而 Genie 需要 `libQnnHtp.so` / `libHtpPrepare.so`，所以整个 `lib/x86_64-linux-clang` 保留。

把 `E:\qairt-min.tar.gz` 传进 Notebook，解压到 `/mnt/workspace/qairt`（见 B1）。

---

## 4. 阶段 A：数值对齐（最先做，失败即停）

目的：判断“44 层展开、丢掉边界 norm”这个近似是否还认得出是同一个模型。**这一步不需要 QAIRT**，纯 PyTorch。

### A1. 环境

```bash
cd /mnt/workspace
python -m venv venv-a
source venv-a/bin/activate
pip install -q "transformers==4.51.1" "torch" "safetensors" "modelscope" "accelerate"
```

### A2. 下载原始权重（bf16，两个分片，约 8GB）

```bash
cd /mnt/workspace
modelscope download --model nanbeige/Nanbeige4.3-3B --local_dir /mnt/workspace/models/Nanbeige4.3-3B
ls -lh /mnt/workspace/models/Nanbeige4.3-3B/*.safetensors
```

期望看到 `model-00001-of-00002.safetensors`(4.7GB) 与 `model-00002-of-00002.safetensors`(3.1GB)。

### A3. 展开 44 层

把本仓库的 `tools/qnn/nanbeige_genie_unroll.py` 传到 `/mnt/workspace/`：

```bash
python -u /mnt/workspace/nanbeige_genie_unroll.py \
  --src /mnt/workspace/models/Nanbeige4.3-3B \
  --out /mnt/workspace/models/Nanbeige4.3-3B-unroll44
```

`-u` 不能省：stdout 被重定向到日志或管道时是块缓冲，22 行进度攒不到 8KB 就一直不刷新，看起来像卡死。脚本内部也加了 `flush=True`，双保险。

预期节奏：先读 `model.embed_tokens.weight` 和 `lm_head.weight`（各 1GB，约 2GB 无输出是正常的），之后每物理层写两个逻辑层（约 0.5GB），每满 4GB 打印一行 `[shard]`。全程 14GB 写入，机械盘约 10–20 分钟，网络盘更久。

判断是不是在干活，不用等输出：

```bash
du -sh /mnt/workspace/models/Nanbeige4.3-3B-unroll44    # 隔 30 秒再看一次，数字在涨就是在跑
ps aux | grep -c "[n]anbeige_genie_unroll"              # 1 = 还活着
```

检查点：

```bash
python - <<'PY'
import json
c = json.load(open("/mnt/workspace/models/Nanbeige4.3-3B-unroll44/config.json"))
print(c["architectures"], c["model_type"], c["num_hidden_layers"])
assert c["num_hidden_layers"] == 44 and "num_loops" not in c
PY
```

### A4. 对齐测试（关键判决）

先确认依赖：`pip install protobuf sentencepiece`（仓库同时有 `tokenizer.json` 和 `tokenizer.model`，缺任何一个都会被 tokenizer 加载卡住）。

**不要用“单条 prompt 比下一个 token”的写法。** 实测过：不加 chat 模板时两个模型的 top-1 全部落在 `'\n'` 这个退化 token 上，会给出 6/8 这种毫无意义的“通过”。必须走 chat 模板、比对整段每个位置。

```bash
cat > /mnt/workspace/diag.py <<'D1'
import torch, torch.nn.functional as F
from transformers import AutoModelForCausalLM, AutoTokenizer
SRC = "/mnt/workspace/models/Nanbeige4.3-3B"
UNR = "/mnt/workspace/models/Nanbeige4.3-3B-unroll44"
tok = AutoTokenizer.from_pretrained(SRC, trust_remote_code=True)
msgs = [{"role": "user", "content": "用一句话介绍杭州，再解释西湖为什么有名。"}]
text = tok.apply_chat_template(msgs, tokenize=False, add_generation_prompt=True)
ids = tok(text, return_tensors="pt").input_ids
print("[tokens]", ids.shape[1], flush=True)
ref = AutoModelForCausalLM.from_pretrained(
    SRC, trust_remote_code=True, torch_dtype=torch.bfloat16).eval()
unr = AutoModelForCausalLM.from_pretrained(
    UNR, torch_dtype=torch.bfloat16).eval()

def logits(m):
    with torch.no_grad():
        return m(ids).logits[0].float()

def report(tag, a, b):
    pa, pb = a[:-1].log_softmax(-1), b[:-1].log_softmax(-1)
    tgt = ids[0, 1:]
    kl = float((pa.exp() * (pa - pb)).sum(-1).mean())
    agr = float((a[:-1].argmax(-1) == b[:-1].argmax(-1)).float().mean())
    na = float(F.nll_loss(pa, tgt))
    nb = float(F.nll_loss(pb, tgt))
    print(f"[{tag}] meanKL={kl:.5f} top1={agr:.3f} "
          f"nll_ref={na:.4f} nll_unroll={nb:.4f}", flush=True)
D1
```

```bash
cat >> /mnt/workspace/diag.py <<'D2'
def hook(module, args, output):
    return (unr.model.norm(output[0]),) + tuple(output[1:])

a = logits(ref)
b = logits(unr)
report("无边界norm", a, b)

handle = unr.model.layers[21].register_forward_hook(hook)
b2 = logits(unr)
handle.remove()
report("加边界norm", a, b2)
D2
```

```bash
wc -l /mnt/workspace/diag.py    # 期望 38
python -m py_compile /mnt/workspace/diag.py && echo SYNTAX_OK
python -u /mnt/workspace/diag.py
```

第二组 `加边界norm` 是诊断锚点：如果它不掉到 0，说明展开构造本身有问题，先别谈 composer；如果它掉到 0（实测即如此），则证明差异只来自那次 norm，而 composer 表达不了它。

块缓冲提醒：整段输出不到 1KB，不加 `-u` 会一直空屏到进程结束。CPU 上加载两个 3B bf16 模型各约 6GB，加载阶段也没有输出，属正常。

判决（以 `加边界norm` 那行为准，`无边界norm` 只是对照）：

| 结果 | 处理 |
| --- | --- |
| 加边界后 `meanKL` ≈ 0 且 `nll` 与 ref 相等 | 展开构造正确，差异仅来自边界 norm；若 composer 无法表达它，路线关闭（**实测即此结论**） |
| 加边界后 `meanKL` 仍 > 0.01 | 展开本身有错（层映射 / rope 位置 / dtype），先修展开，不要往下走 |
| 无边界那一行 `nll_unroll` 明显高于 `nll_ref` | 近似不可用，不要上设备 |

如果阶段 A 不通过，后面全部不用做——省掉剩下 90% 的时间。

---

## 5. 阶段 B：composer 出 `.bin`

### B1. 环境（必须独立 venv，版本被厂商钉死）

```bash
cd /mnt/workspace
mkdir -p qairt && tar -xzf qairt-min.tar.gz -C qairt
source qairt/bin/envsetup.sh          # 设置 QNN_SDK_ROOT / PYTHONPATH / LD_LIBRARY_PATH
echo $QNN_SDK_ROOT
which qnn-genai-transformer-composer   # 必须打印出路径，否则 PATH 没生效

python -m venv venv-b
source venv-b/bin/activate
pip install -q numpy "transformers==4.31.0" "tokenizers==0.19.1" \
  "sentencepiece==0.1.98" "tiktoken==0.7.0" "tqdm==4.65.0"
```

> `source envsetup.sh` 设置的是当前 shell 的环境变量，`venv` 激活不会清掉它们；但**换新 shell 后必须重新 source 一次**，否则 `qnn-genai-transformer-composer: 未找到命令`。

> `transformers==4.31.0` 与阶段 A 的 4.51.1 冲突，所以两个 venv 不能合并。

### B2. generic 配置

```bash
cat > /mnt/workspace/nanbeige44_config.json <<'JSON'
{
    "general.name": "nanbeige4.3-3b-unroll44",
    "general.architecture": "generic",
    "general.quantization_version": 1,
    "general.alignment": 32,
    "general.hf_hub_model_id": "nanbeige/Nanbeige4.3-3B",
    "size.vocabulary": 166144,
    "size.context": 524288,
    "size.embedding": 3072,
    "size.feedforward": 10752,
    "architecture.num_decoders": 44,
    "architecture.num_heads": 48,
    "architecture.num_kv_heads": 8,
    "architecture.connector": "sequential_pre_layer_normalization",
    "architecture.gating": "gated",
    "operation.normalization": "RMS-norm",
    "operation.normalization_epsilon": 1e-05,
    "operation.activation": "SiLU",
    "operation.positional_embedding": "RoPE",
    "tensor.kq_complex_organization": "SoA",
    "operation.rope_num_rotations": 128,
    "operation.rope_scaling": 120000000.0,
    "tensor.layer_name": "model.layers.(\\d+).",
    "tensor.embedding_token_weight": { "name": "model.embed_tokens.weight" },
    "tensor.output_weight": { "name": "lm_head.weight" },
    "tensor.output_normalization_weight": { "name": "model.norm.weight" },
    "tensor.attention_normalization_weight": { "name": "input_layernorm.weight" },
    "tensor.attention_q_weight": { "name": "self_attn.q_proj.weight", "transposed": true },
    "tensor.attention_k_weight": { "name": "self_attn.k_proj.weight", "transposed": true },
    "tensor.attention_v_weight": { "name": "self_attn.v_proj.weight", "transposed": true },
    "tensor.attention_output_weight": { "name": "self_attn.o_proj.weight", "transposed": true },
    "tensor.feedforward_normalization_weight": { "name": "post_attention_layernorm.weight" },
    "tensor.feedforward_gate_weight": { "name": "mlp.gate_proj.weight", "transposed": true },
    "tensor.feedforward_up_weight": { "name": "mlp.up_proj.weight", "transposed": true },
    "tensor.feedforward_output_weight": { "name": "mlp.down_proj.weight", "transposed": true }
}
JSON
```

要点：
- `architecture.num_decoders` 必须是 **44**（逻辑层），填 22 会直接生成一个只跑第一遍的错模型。
- 必须显式给 `tensor.output_weight`，否则 composer 会把 `token_embd` 复制成 lm_head（本模型不绑定词嵌入，结果会错）。
- `size.context` 只用于正弦位置编码表，RoPE 模型不影响产物；运行时窗口由 Genie dialog 配置的 `context.size` 决定。

### B3. 压缩

```bash
cd /mnt/workspace
qnn-genai-transformer-composer \
  --model  /mnt/workspace/models/Nanbeige4.3-3B-unroll44 \
  --config_file /mnt/workspace/nanbeige44_config.json \
  --quantize Z4 \
  --outfile /mnt/workspace/out/nanbeige43_3b_z4.bin 2>&1 | tee /mnt/workspace/out/compose.log
```

- `Z4`：block 128，HTP 友好、速度快，先跑这个。
- `Q4`：block 32，精度最高、最慢；作为对照再跑一次。
- 别加 `--export_tokenizer_json`（只支持 QWen/BaiChuan/Mistral 等），tokenizer 直接复用仓库里的 `tokenizer.json`。

检查点：

```bash
grep -c "^SKIPPING" /mnt/workspace/out/compose.log   # 期望 0，有则说明张量名没映射上
ls -lh /mnt/workspace/out/nanbeige43_3b_z4.bin       # 期望 1.6–2.0GB
```

`SKIPPING` 数 > 0 就停下来看是哪几个张量——说明 44 层目录的张量命名和配置对不上，产物不可用。

---

## 6. 阶段 C：上设备

### C1. Genie dialog 配置

```bash
cat > /mnt/workspace/out/nanbeige43_3b_z4.json <<'JSON'
{
  "dialog": {
    "version": 1,
    "type": "basic",
    "max-num-tokens": 256,
    "context": { "version": 1, "size": 4096, "n-vocab": 166144,
                 "bos-token": 166100, "eos-token": 166101, "pad-token": 0 },
    "sampler": { "version": 1, "seed": 42, "temp": 0.0, "top-k": 1, "top-p": 0.0 },
    "tokenizer": { "version": 1, "path": "tokenizer.json" },
    "engine": {
      "version": 1,
      "n-threads": 3,
      "backend": {
        "version": 1,
        "type": "QnnGenAiTransformer",
        "QnnGenAiTransformer": { "version": 1, "kv-quantization": false, "shared-engine": false }
      },
      "model": {
        "version": 1,
        "type": "library",
        "library": { "version": 1, "model-bin": "nanbeige43_3b_z4.bin" }
      }
    }
  }
}
JSON
```

### C2. 推到真机

沿用仓库已有脚本，不要新写一套：

```powershell
# 拷产物
adb push E:\out\nanbeige43_3b_z4.bin  /data/local/tmp/nanbeige/
adb push E:\out\nanbeige43_3b_z4.json /data/local/tmp/nanbeige/
adb push E:\out\tokenizer.json        /data/local/tmp/nanbeige/

# 现有基准脚本（GenieX GGUF 那条路复用同一套采集）
.\tools\qnn\run-geniex-gguf-benchmark.ps1 -Model nanbeige
```

### C3. 门禁

与已测基线对比（同一台 SM8750P）：

| 指标 | MCA 内置 HTP（llama.cpp） | GenieX GGUF 插件 | 本方案目标 |
| --- | --- | --- | --- |
| 加载 | 1.90 s | 10.88 s | < 3 s |
| prefill | 517 t/s | 133.7 t/s | > 300 t/s |
| decode | 9.7 t/s | 8.3 t/s | > 12 t/s |
| 30 题门禁 | 20.5/30 | 未跑 | ≥ 20/30 |

全部达标才值得接入；任一不达标就保留现有 HTP 路径，把结论写进 `ModelScopeRecommendationCatalogPart2.kt` 的 `nanbeige43_3b_geniex` 描述里。

---

## 7. 止损点

| 卡在哪 | 停 | 原因 |
| --- | --- | --- |
| A4 加边界 norm 后 `meanKL` 仍 > 0.01 | 停 | 展开构造本身有错，先修展开 |
| A4 无边界那行 `nll_unroll` 高于 `nll_ref` | 停 | 近似模型已不是原模型，上设备没意义（实测已触发） |
| B3 `SKIPPING` > 0 | 停 | 张量映射错，产物不可用；不要靠猜改配置 |
| B3 产物 > 3GB | 停 | 44 层权重翻倍已吃掉收益 |
| C3 decode < 12 t/s | 停 | 打不过现有 9.7 t/s 加精确等价的组合 |

> 阶段 A 已于 2026-12-12 实测并停在第一道门：`无边界norm` 的 `nll_unroll` 比 `nll_ref` 高 1.06 nat，`top1` 仅 0.238。阶段 B/C 未执行，判定为不需要执行。

## 8. 未验证项

- 44 层展开在 HTP 上的真实内存占用（KV 44 层 = 22 层的 2 倍）未测——因阶段 A 已停，不再测试。
- `size.context=524288` 是否会让 composer 生成超大 LUT 未测；若将来重开，先改 32768。
- `--quantize Z4` 与 `Q4` 在 Nanbeige 上的精度差未测。
- 本手册未验证 `qnn-genai-transformer-composer` 在 AMD/CPU 实例上的实际耗时。
