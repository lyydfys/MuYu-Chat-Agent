# Qwen4-3B（A 路线：保主干 dense 化 + 教师蒸馏）规格与最小训练方案

版本：1.0 · 日期：2026-12-12 · 状态：待评审，未开始训练

本文只覆盖 A 路线：**保留 Qwen4-35B-A3B 的 qwen4exp 主干与全部结构参数，把每层 256 个路由专家替换为一个 dense FFN，再用教师蒸馏恢复质量。**
不覆盖 B 路线（缩小层数/宽度/PLE 的真 3B 预训练），也不授权任何发布或 App 默认模型变更。

## 1. 目标与非目标

### 1.1 目标

- 产出仍被现有 `llama.cpp qwen4exp` 运行时加载的学生模型，不改架构名、不换 tokenizer。
- 参数量压到教师“激活规模”附近（约 2.9B 非嵌入计算参数、3.9B 含嵌入/输出）。
- 在 12GB 手机上纯 CPU 运行时，decode 明显快于教师（教师实测 1.89 token/s），且 30 题门禁不出现跑飞。
- 训练侧只做“专家合并 + 蒸馏”，不做架构搜索、不做新层型。

### 1.2 非目标

- 不追求比教师更高的质量上限；目标是接近教师、可日常使用。
- 不在本阶段缩减 PLE/Engram 表（阶段 2 才处理，且作为独立门禁）。
- 不改 App 端 tokenizer、chat template、采样默认值。
- 不把学生变成新模型家族；它必须保持 `general.architecture = qwen4exp`。

## 2. 教师基线（本机实测）

| 项目 | 数值 | 来源 |
| --- | --- | --- |
| 模型 | Qwen4-35B-A3B UD-IQ1_S（2 分片） | `unsloth/Qwen4-35B-A3B-GGUF` @ `3260a77d…` |
| 总参数 / 体积 | 563.8 亿 / 21.27 GB | GGUF 张量账本 |
| 路由专家 | 256 选 8，单专家宽 512，合计 330.2 亿参数 / 7.31 GiB | 同上 |
| PLE / Engram 表 | 204.8 亿参数 / 10.73 GiB | `per_layer_token_embd.weight` |
| 主干（SSM+QSA+HC+shared FFN+emb） | 28.8 亿参数 / 1.76 GiB | 同上 |
| 层型 | 41 块 = 40 层主干 + 1 层 MTP；主干 30 SSM + 10 QSA（逐层模式照抄教师 `recurrent_layers`，`full_attention_interval=4`） | metadata |
| HC | count=4，low_rank=256，hidden=2048 | metadata |
| PLE | ngram=3，heads_per_ngram=8，PLE 层索引 [1] | metadata |
| 手机纯 CPU | prefill 8.86 / decode 1.89 token/s | 12GB 设备实测 |
| 30 题门禁 | 旧基线 26/30；新 APK 28.5/30（入口/上限不同，仅参考） | 项目历史证据 |

## 3. 学生配置规格

### 3.1 结构参数

| 键 | 教师 | 学生（A 路线） | 说明 |
| --- | --- | --- | --- |
| `general.architecture` | qwen4exp | qwen4exp | 不变 |
| `block_count` | 41（含 MTP） | **40**（只留主干） | 第 41 块是 nextn/MTP 层 |
| `embedding_length` | 2048 | 2048 | 不变 |
| `attention.recurrent_layers` | 30 true + 11 false | 同教师 | 逐层照抄 |
| `attention.compress_ratios` | 30×0 + 11×4 | 同教师 | 逐层照抄 |
| `attention.head_count` / `key_length` / `value_length` | 16 / 256 / 256 | 不变 | QSA 形状不变 |
| `attention.indexer.*` | 4 / 128 / 2048 | 不变 | 不变 |
| `ssm.*` | conv 4 / inner 4096 / state 128 / dt 32 / group 16 | 不变 | `inner = state × dt` 必须成立 |
| `hyper_connection.count` / `low_rank` | 4 / 256 | 不变 | 不变 |
| `expert_count` | 256 | **1** | 用 top-1 表达 dense |
| `expert_used_count` | 8 | **1** | softmax(1)=1，数学等价 dense |
| `expert_feed_forward_length` | 512 | **4096** | 8×512，保持教师每 token FFN 总宽 |
| `expert_shared_feed_forward_length` | 512 | 512 | shared expert 保留 |
| `feed_forward_length` | 无 | 4096 | 供 `n_ff(il)` 兜底 |
| `nextn_predict_layers` | 1 | **0** | 学生不带 MTP |
| `ple.layers` / `ple.*` | [1] / ngram=3 等 | 阶段 1 省略；阶段 2 照抄 | 见 §6 |
| tokenizer | qwen4 | 原样复制 | 不换分词器 |

为什么不用 `expert_count=0`：App 当前 vendored llama.cpp 没有 dense 分支，只有 PC 消融仓库有；`expert_count=1 + top-1` 在两边都能加载，零 native 改动。

### 3.2 每层张量表（SSM 层，QSA 层替换末段）

形状按 GGUFWriter/numpy 顺序给出（最后一维对应 GGUF 的 ne0；写入时不要再反转）。

| 张量 | 形状（教师/学生） | 数量 |
| --- | --- | --- |
| `hc_attn_norm` / `hc_ffn_norm` | (8192,) | 各 1 |
| `hc_attn_up` / `hc_ffn_up` | (8192, 256) | 各 1 |
| `hc_attn_down_inject` / `hc_ffn_down_inject` | (260, 8192) | 各 1 |
| `attn_qkv_gate`（SSM） | (12288, 2048) | 1 |
| `ssm_conv1d` | (8192, 4) | 1 |
| `ssm_dt.bias` / `ssm_a` | (32,) | 各 1 |
| `ssm_beta_alpha` | (64, 2048) | 1 |
| `ssm_norm` | (128,) | 1 |
| `ssm_out` | (2048, 4096) | 1 |
| `ffn_gate_inp`（单专家路由） | (1, 2048) | 1 |
| `ffn_gate_exps` / `ffn_up_exps` | (1, 4096, 2048) | 各 1 |
| `ffn_down_exps` | (1, 2048, 4096) | 1 |
| `ffn_gate_inp_shexp` | (2048,) | 1 |
| `ffn_gate_shexp` / `ffn_up_shexp` | (512, 2048) | 各 1 |
| `ffn_down_shexp` | (2048, 512) | 1 |

QSA 层把 SSM 段替换为：`attn_q`（8192, 2048）、`attn_k`/`attn_v`（512, 2048）、`attn_output`（2048, 4096）、`attn_q_norm`/`attn_k_norm`（256,）、`indexer.q_proj`（512, 2048）、`indexer.k_proj`（128, 2048）、`indexer.q_norm`/`k_norm`（128,）。

教师文件里 QSA 层用的是分开的 q/k/v（q 内含 per-head gate），不是融合的 `attn_qkv`；加载器两种都接受，导出按教师原样复制即可。`hc_*_norm` 与 `output_hc_norm` 在教师文件里是平铺的 1-D（8192,），加载器按 reshape 读取，导出不要改成 (4, 2048)。

导出时必须使用 `output_hc_norm/down/up` 这三个名字；`hc_head_*` 不被加载器读取（探针已验证）。

### 3.3 参数与体积预算

| 部分 | 参数量 | 备注 |
| --- | --- | --- |
| SSM + QSA + indexer | ~12.3 亿 | 与教师相同 |
| SSM 杂项 / 归一化 | ~2.8 亿 | 与教师相同 |
| shared FFN + gate | ~3.0 亿 | 与教师相同 |
| 新 dense FFN（4096） | 10.1 亿 | 40 × 3 × 2048 × 4096 |
| 单专家路由 | <0.01 亿 | 2048×1/层 |
| token_embd + output | 10.2 亿 | 248,320 词表 |
| PLE 投影（阶段 2） | 0.2 亿 | 仅 PLE 层 |
| **合计（阶段 1，无 PLE 表）** | **~38.7 亿** | 非嵌入计算 ~28.7 亿 ≈ 教师 A3B |
| PLE 表（阶段 2，冻结） | 204.8 亿 | 10.73 GiB（IQ4_NL） |

体积预估（导出后）：
- 阶段 1（无 PLE，Q4_K_M 主权重 + Q6/Q8 词嵌入）：约 2.3–2.8 GB。
- 阶段 2（保留教师 PLE IQ4_NL）：约 13.5–14 GB；若 PLE 重压到 IQ2_XXS（~2.6 bpw）：约 9–9.5 GB。

## 4. 初始化：把 256 个专家合并成一个 dense FFN

1. **校准集**：2–10M token，中文/英文/代码/对话混合；只做教师前向，记录每层 `ffn_gate_inp` 的 softmax 概率与 top-8 选择。
2. **统计**：每层计算 `p_i = mean_tokens softmax(router(x))_i`（256 维），并记录 top-8 频率作为校验；没有校准运行时先用 router 列范数作为使用频率代理。
3. **合并（两种模式，默认 top）**：
   - `top`：直接取使用率最高的 8 个专家占满 8 个 512 槽，gate/up/down 原样保留，down 按各自份额缩放。保留真实专家特征，是蒸馏的默认起点。
   - `kmeans`：对 router 列向量加权聚类成 8 簇，簇内按 `p_i` 加权平均。更平滑，但会把不同专家的方向平均掉。
   - 两种模式都只是初始化；逐 token 路由无法被固定 8 槽复现，必须接 S1 蒸馏。
4. **shared 分支不动**：`ffn_gate_inp_shexp` 与三件 shared 权重逐字复制；教师的 shared 门控语义保持不变。
5. **词嵌入/输出**：逐字复制教师 `token_embd` 与 `output`，学生与教师同词表。
6. **路由张量**：`ffn_gate_inp` 置为全 0（或任意常数），softmax(1)=1，不参与学习。
7. **合并诊断（只记录，不作 S0 门槛）**：40 层主干已在教师 IQ1_S 上跑通（第 41 块是 MTP，默认不合并），随机探针余弦 mean 0.172 / min 0.0297。进一步检查发现随机隐状态对 router 是分布外输入：top-1 概率只有约 0.41%，softmax 近似均匀，选哪 8 个专家都能“覆盖”约 96% 的 top-8 质量。因此随机探针既不能证明合并有效，也不能据此判失败；真实余弦必须在 S1 用教师真实激活计算，0.8 门槛也只在那里生效。

## 5. 蒸馏配方

### 5.1 损失

| 项 | 形式 | 权重 | 说明 |
| --- | --- | --- | --- |
| Logits KD | KL(teacher‖student, T=2) | 1.0 | 教师 logits 用 top-64 稀疏 + 尾部近似，避免 248k×seq 全量矩阵 |
| 隐状态 KD | MSE(normalize(h_s), normalize(h_t)) | 0.5 | 学生 hidden=2048，与教师同维，无需投影；取层 {0,4,…,40} + final |
| 硬标签 CE | 交叉熵 | 0.1 | 可用公开语料原文；无标注时置 0 |
| Router KD | — | — | 学生无路由，不做 |

### 5.2 数据

- 阶段 1/2（无 PLE 训练数据）：1–3B token；建议配比：中文网页/指令 40%、英文 25%、代码 20%、对话/角色 15%。
- 长上下文样本占比 ≥10%，长度 8k，覆盖项目 `cache_reuse` 场景。
- 教师生成数据可选：用教师对提示词生成回答（温度 0.6、top-p 0.95），与学生共享同一 chat template。
- 禁止混入剪枝实验产物（P128/A128/H128/R128/R160）作为教师参考答案。

### 5.3 训练配置（最小可行）

| 项 | 值 |
| --- | --- |
| 精度 | BF16 参数/梯度，FP32 master（FSDP/ZeRO-3） |
| 序列长度 | 4096（10% 样本 8192） |
| 全局 batch | 约 1–2M token/步 |
| 学习率 | 1e-4，warmup 1%，cosine 到 1e-5 |
| weight decay / clip | 0.1 / 1.0 |
| 冻结 | 阶段 1：冻结 token_embd/output 可选；阶段 2：冻结 PLE 表 |
| 显存 | 3.9B 全参训练约 60GB 级状态，8×80GB 或等效可分片环境；logits 必须分块 |

### 5.4 分阶段与门禁

| 阶段 | 内容 | 通过条件 |
| --- | --- | --- |
| S0 合并 | 校准统计 + 专家合并（默认 top），40 层主干产出 | 40 层全部产出且形状/张量清单通过；随机探针余弦只记录（实测 0.172，分布外输入，不作门槛） |
| S1 FFN 预热 | 用 `s1_layerwise.py` 在教师真实 `ffn_in/ffn_out` 上逐层回归 dense FFN（冻结主干），先跑小规模冒烟，再扩到 200M token | 100 条自由生成无紧循环、无系统提示复读；真实激活余弦 ≥0.8 或 KL 明显下降 |
| S2 全模型蒸馏 | 全参数蒸馏 1B token（MVP）/ 最多 3B token | 30 题 ≥24/30，0 次跑飞；8k needle 通过 |
| S3 PLE 决策 | 先不接 PLE；若 S2 质量达标则直接导出 | 达标即结束，不引入 PLE |
| S4 PLE 补强（可选） | 接教师冻结 PLE 表（uint8/分片 gather），再蒸馏 0.3–1B token | 30 题 ≥25/30 且无退化；否则回退 S3 产物 |

## 6. PLE/Engram 处理

- **阶段 1 省略**：不写任何 `qwen4exp.ple.*` 键，也不写 `per_layer_token_embd`（探针确认加载器可跳过）。产出最小、训练最简单。
- **阶段 2 引入**：逐字复制教师 PLE metadata（layers=[1]、ngram=3、heads=8、conv=4、eos/image token）与 PLE 层 6 个小张量；表本身可用：
  - 教师 IQ4_NL 原表（10.73 GiB）直接复用；或
  - 重压到 IQ2_XXS（约 6.7 GB）后做一次校准评估。
- 训练期表冻结；若框架不支持量化表 gather，先把表展开为 uint8+per-row scale，按词表分片到多卡做 vocab-parallel gather。
- PLE 表**不参与**优化器状态，避免 204.8 亿参数的训练内存。

## 7. 导出与验证清单

### 7.1 GGUF 元数据（导出器必须写对）

- `expert_count=1`、`expert_used_count=1`、`expert_feed_forward_length=4096`、`expert_shared_feed_forward_length=512`、`feed_forward_length=4096`。
- `ssm.inner_size = state_size × time_step_rank`。
- HC 输出张量名 `output_hc_norm/down/up`。
- 单文件导出，不带 `split.*`、不带 `GGUF.*` 伪键。
- PLE 键只在阶段 2 出现。

### 7.2 加载自检（每版必跑）

```powershell
# 0) 导出单文件学生 GGUF（PC 离线；trunk 逐字节复制，dense FFN 默认 Q8_0）
python tools/qwen4-distill/export_student_gguf.py --teacher <教师分片1> --out student.gguf `
    --npz-dir <S1 逐层 npz> --fallback-dir <S0 合并 npz>

# 1) 结构与元数据校验
python tools/qwen4-distill/validate_student_spec.py --gguf student.gguf

# 2) 加载 + 短生成（PC 消融构建；LLAMA_BUILD_TOOLS=OFF 时没有 llama-cli，用 examples/simple）
llama-simple -m student.gguf -n 8 "The capital of France is"

# 3) 30 题门禁（PC 消融平台的本地脚本，路径不随仓库分发）
python E:\model\pc_full30.py student.gguf 8099 E:\model\pc_full30_student.jsonl
```

2026-12-12 实测（S1 权重、dense Q8_0）：导出 2.62 GB / 875 张量，校验 PASS；每轮重导后都跑 `llama-simple`，最近一次加载 4.26 s、8 token 1.94 s（4.11 t/s），输出 `The capital of France is a great and the Rff10`。历代输出都不可用，属预期（S1 余弦 0.65、第 39 层未蒸馏），此步只证明导出与加载链路成立；30 题门禁仍未跑（完整逐轮数字见 §10）。

### 7.3 验收门槛

| 项目 | 门槛 |
| --- | --- |
| 30 题门禁 | ≥24/30 继续；≥25/30 可标“可推荐”；<22/30 停止项目 |
| 停止行为 | 30 题 0 次跑飞、0 次系统提示复读 |
| 长上下文 | 8k needle（ZQ-7319）通过；二轮 TTFT 不劣于教师 |
| 真机速度 | 12GB 纯 CPU：decode ≥3.5 token/s（教师 1.89），prefill ≥12 token/s（教师 8.86） |
| App 集成 | 导入、加载、聊天、取消、重载全部通过；无新崩溃 |

## 8. 风险与退出条件

| 风险 | 影响 | 缓解 | 退出条件 |
| --- | --- | --- | --- |
| 专家平均合并漂移 | S1 初期输出不可用 | 默认 top 模式保留真实专家；S1 必须全量蒸馏 | 随机探针 <0.2 或 S1 200M token 后 KL 不降 → 停止 |
| 无 PLE 质量不足 | S2 达不到 24/30 | 进入 S4 接教师 PLE | S4 仍 <24/30 → 回退 S3 或停止 |
| 词表 logits 显存 | 训练 OOM | top-64 稀疏 KD + logits 分块 | 无法在可用硬件稳定训练 → 缩小 batch/seq，不改质量门槛 |
| 导出与 App loader 不符 | 真机加载失败 | 只用 `expert_count=1` 写法；导出后先跑 llama-cli smoke | smoke 失败先修导出，不带病进 App |
| 学生被误当“剪枝模型”降权 | 推荐排序受损 | 学生是 dense 化教师，不是剪枝；在 manifest 记录来源与配置 | 质量未达标前不加入推荐目录 |

## 9. 交付物

1. 本文档（规格与最小方案）。
2. 校准与专家合并脚本（输出每层 `p_i`、merged FFN、余弦报告）。
3. 学生配置 JSON（qwen4exp metadata，§3.1）。
4. 蒸馏训练配方（数据配比、损失权重、分阶段门禁）。
5. 导出脚本：`tools/qwen4-distill/export_student_gguf.py`（trunk 逐字节复制 + dense FFN 量化 + 元数据覆盖，单文件输出），已跑通 40 层 2.62 GB 产物。
6. 元数据校验器 `tools/qwen4-distill/validate_student_spec.py`（支持 `--gguf` 对照真实文件）与 §7.2 加载 smoke 命令，均已实测。
7. 评测报告：30 题、停止行为、长上下文、真机速度。

## 10. 现有证据与未验证项

已取证（2026-12-12 配置探针）：

- 加载器接受自定义 `block_count`、`recurrent_layers`、`compress_ratios`、HC 数/低秩、`expert_count∈{0,1}`、专家宽度、省略 PLE。
- dense（`expert_count=0` + 0 used）与 1 专家（top-1）两种写法都能通过元数据与张量数量/形状校验。
- App 当前 `third_party/llama.cpp` **没有** `expert_count=0` 的 dense 分支；PC 消融仓库有。因此学生固定用 1 专家写法。

已取证（2026-12-12 S0 合并脚本，教师 IQ1_S 全 40 层主干 + 1 层 MTP）：

- `merge_experts.py` 能从 GGUF 直接反量化 IQ1_S / IQ2_XXS 专家并产出 8×512 → 4096 的 dense 块。
- 全 41 块合并曾一并跑通（41 个 `blk_XX.npz` 共 1.92 GB，报告 `merge_report.json`）；其中第 40 块是 MTP 层，学生不导出，脚本已默认跳过。
- 随机探针余弦：mean 0.172、min 0.0297（单层最高 0.356、最低 0.030）。
- 真实激活捕获已验证：`ffn_in` 钩子能在 40 层主干上抓到真实隐状态（256 + 105 token 两批），router 概率分布明显比随机输入更集中。
- 随机输入下 router top-1 概率仅约 0.41%，softmax 近似均匀，任意 8 个专家的 top-8 质量覆盖都约 0.96；因此该余弦只用于冒烟，不能作为初始化质量门槛。
- 结论：S0 只做结构门禁（层数/张量/形状/可复现），真实余弦与 0.8 门槛必须在 S1 用教师真实激活计算。

已取证（2026-12-12 S1 逐层冒烟，`s1_layerwise.py`）：

- 采集补丁同时输出 `ffn_in` 与 `ffn_out`，40 层主干可成对读取（层 39 因图切分只有 1–2 个 token）。
- 第 0 层：522 个真实 token、417 训练 / 105 验证、40 步 AdamW，验证集余弦从 **0.101 提升到 0.914**。
- 这只是小规模冒烟，证明“真实激活 + 逐层 FFN 回归”的链路成立；200M token 的完整 S1 仍需在此基础上扩容数据与步数。

已取证（2026-12-12 S1 扩量，1,771 token × 39 层）：

- 每层 1,416 训练 / 355 验证，40 步 AdamW；验证余弦 mean 从 0.341 提升到 0.646，最低 0.400、最高 0.897。
- 24 层达到 ≥0.6，14 层达到 ≥0.7；第 39 层仍只有 1 个 token 被跳过。
- 0.8 的 S1 门槛尚未整体达到，深层（12/13/17/22 等）仍在 0.40–0.48，需要更多 token 与步数，或转入在线蒸馏。
- 扩量后捕获数据用 float16 落盘（约 540 MB），训练产物 39 层约 1.87 GB。

已取证（2026-12-12 S1 第二轮扩量，3,943 token × 39 层 × 120 步）：

- 验证余弦 mean 从 0.316 提升到 0.656，最低 0.415（第 13 层）、最高 0.926（第 0 层）。
- 26 层 ≥0.6，14 层 ≥0.7，4 层 ≥0.8；深层 12/13/17/22/23 仍在 0.41–0.53。
- 第三批语料实际只捕获到 124 token（图尾部截断），所以总量是 3,943 而不是目标 5,000；要补足需要再捕获一段并重训。

已取证（2026-12-12 S1 按层补训，4,742 token）：

- 对最弱的 5 层（12/13/17/22/23）在 120 步权重上再训 400 步：训练损失持续下降，但验证余弦全部下降（12: 0.622→0.570，13: 0.561→0.503，17: 0.609→0.547，22: 0.612→0.574，23: 0.633→0.595）。
- 这是明确的过拟合：同一批 4,742 token 上，步数不是瓶颈。已恢复 120 步权重，400 步报告单独留存。
- 结论：弱层需要更多样的数据、更大容量或在线蒸馏，而不是继续加步。

已取证（2026-12-12 S2 导出与加载冒烟）：

- `export_student_gguf.py` 从教师两分片流式导出单文件学生 GGUF：875 张量（715 张主干逐字节复制 + 160 张 dense），40 层，2.62 GB，其中 dense Q8_0 1.00 GB。
- 第 39 层 S1 未训练，导出时回退到 S0 合并权重；导出日志会打印该回退，不是蒸馏结果。
- `validate_student_spec.py --gguf`：元数据、875 张量形状全部 PASS，无 `split.*`、无 `qwen4exp.ple.*`、无 `blk.40.*`。
- 主干张量按字节与教师源文件一致（token_embd / output_hc_norm / attn_qkv_gate 抽查 diff=0）；dense gate 反量化后与 S1 权重余弦 0.99998，即 Q8_0 量化误差可忽略。
- `llama-eval-callback` 跑完整图前向（末节点 `MUL_MAT(output.weight, result_norm)` 输出 248320 logits，exit 0）；`llama-simple` 加载 2.92 s，prompt 5 token / 690 ms，8 token 生成 1.49 s（5.37 t/s）。
- 生成结果 `The capital of France is is a nice "PeriK +` 不可用，符合 S1 余弦仅 0.656、第 39 层未蒸馏的预期；本步只证明“导出 → 加载 → 前向 → 采样”链路成立。
- `print_info: model type = 35B.A3B`，来自加载器按 `block_count=40` 的硬编码映射，属显示项，不影响执行与内存。

已取证（2026-12-12 S1 补数据：2,893 个新 token、换分布验证）：

- 语料换成分布不同的一批：中文技术文档 + 英文 README + Kotlin 源码；两次教师前向分别 1,376 / 1,517 token（每批按 512 切 ubatch），落盘 f16，共 0.86 GB。
- 捕获质量比早期好：0–38 层每批都能拿到完整 512/512/352 token；第 39 层仍只有 1 个 token（最后一层 FFN 输入只在尾部 ubatch 出现），因此仍然无法训练。
- 用旧 120 步权重在新数据 holdout（每层 579 token）上只到 **mean 0.311**（min 0.144），远低于旧语料 holdout 的 0.656 —— 说明旧权重对那 4,742 token 明显过拟合，0.656 不能当作泛化能力。
- 以旧权重热启动、2,893 token、120 步、lr 1e-4 再训 39 层：新数据 holdout **mean 0.311 → 0.573**（min 0.379，max 0.911），≥0.6 从 3 层升到 11 层，≥0.7 从 1 层升到 5 层。
- 最弱仍是 13/17/22/30/9/12 层（0.38–0.48），与旧报告指出的深层一致：瓶颈是数据量与层深，不是步数。
- 新权重已重导：删旧 S1 目录后为第 39 层重跑 `merge_experts.py --layers 39`（随机探针 0.033，仅作结构初值），覆盖式导出 2.62 GB / 875 张量，`validate_student_spec.py --gguf` PASS。
- `llama-simple` 用新 GGUF：加载 4.87 s、8 token 2.06 s（3.88 t/s），输出 `The capital of France is is a nice-Per-C-`，仍不可用（与旧权重同为局部可读的乱码，未变差也未变好）。
- 局限：旧语料捕获已删除，无法验证新权重在旧分布上是否回退；本轮只能确认新分布泛化提升。

已取证（2026-12-12 S1 第三批数据：合计 4,402 token/层）：

- 新增 C 批 1,509 token（硬锁文档 + Rust README + `BackendRuntimeOwner.kt`），落盘 f16 0.45 GB；A/B/C 三批合计 4,402 token/层。
- 用三批联合数据、以第二轮权重热启动再训 120 步（lr 1e-4）：联合 holdout（881 token/层）mean **0.5752 → 0.6321**，min 0.4155 → 0.4639，**39 层无一回退**；≥0.6 从 11 层升到 24 层，≥0.7 从 4 层升到 8 层。
- 注意：联合 holdout 里 A+B 部分对旧权重是“训练时见过”的，因此 before 偏高；after 仍全面高于该偏高的基线，结论方向安全，但不能当作纯泛化数字与第二轮的 0.573 直接比。
- 新权重重导 2.62 GB / 875 张量，`validate_student_spec.py --gguf` PASS；`llama-simple` 加载 4.09 s、8 token 2.14 s（3.74 t/s），输出 `The capital of France is a great "F-1-2` —— 比前两轮略通顺，但仍不可用。
- 最弱仍是 13/17/22/30/9/21 层（0.46–0.54），深层与中层的瓶颈没有因为加数据而消失。

已取证（2026-12-12 S1 第四批数据 + 弱层加宽对照实验）：

- 新增 D 批 1,457 token（交付验收报告 + Apache-2.0 许可证 + `ChatUiStateMapping.kt`），f16 0.43 GB；四批合计 5,859 token/层。
- 4096 宽、四批联合、以第三轮权重热启动再训 120 步：联合 holdout（1,172 token/层）mean **0.6179 → 0.6568**，min 0.5185，≥0.6 从 24 层升到 **30 层**，≥0.7 从 8 层升到 10 层。
- 加宽实验（弱层 13/17/22/30 单独做，避免改全局 spec）：先用 `merge_experts.py --clusters 16` 生成 8192 宽初值（脚本的宽度检查放宽到允许 4096/8192），但从零训 120 步只到 0.44–0.50，低于 4096 热启动结果 —— 起点不公平，只能说明冷启动更难。
- 关键对照：把已训 4096 权重按“gate/up 复制一份、down 每份减半”的函数保持方式加宽到 8192（自检输出余弦 0.99999988，与 4096 模型完全等价），再同样训 120 步：13 层 0.5185→0.500、17 层 0.5258→0.508、22 层 0.557→0.545、30 层 0.5719→0.562。**加宽没有任何收益，反而轻微过拟合。**
- 结论：当前数据量下瓶颈是数据与目标函数，不是 FFN 容量；不加宽、不改 spec 的 4096 宽度。另外加载器 `load_block` 用的是 `hparams.n_ff_exp()`（固定取 `n_ff_exp_arr[0]`），逐层不同宽度本来也加载不了，只有全层统一加宽可行，而该方向已被实验否定。
- 四批权重重导 2.62 GB / 875 张量，`validate_student_spec.py --gguf` PASS；`llama-simple` 加载 4.66 s、8 token 2.50 s（3.19 t/s），输出与前一轮**完全一致**（`The capital of France is a great "F-1-2`），说明 8 token 贪心输出对这次权重变化不敏感，不能用作质量指标。

已取证（2026-12-12 S1 第五批数据 + router 置信度加权实验）：

- 新增 E 批 836 token（架构对照文档 + MIT 许可证 + `EngineSessionOwner.kt`；该窗口中文段落在文件尾部截断，所以本批偏小），f16 0.25 GB；五批合计 6,695 token/层。
- 4096 宽、五批联合、以四批权重热启动再训 120 步：联合 holdout（1,339 token/层）mean **0.6350 → 0.6479**，min 0.5009 → 0.5081，**39 层无一回退**，≥0.6 从 24 层升到 29 层。
- 增量已明显饱和：四轮数据扩充的验证增量依次约 +0.26（0.32→0.57）、+0.06、+0.039、+0.013；最弱层 13 只从 0.5009 升到 0.5081。
- router 置信度加权（新增 `s1_layerwise.py --router-gguf/--router-alpha/--router-mode`）：离线用教师 F32 `ffn_gate_inp` 对捕获的 `ffn_in` 算 softmax，先与既有 `router_stats.json` 的均值对齐验证，余弦 0.9928/0.9838/0.9722/0.9844/0.9157（层 0/13/17/22/30），确认 `ffn_in` 就是 router 输入。
- 加权效果实测（层 13，60 步，同一初始化与同一份数据）：不加权对照 0.5009→**0.5077**；mass/α1 0.5082、mass/α2 0.5086、ratio/α1 0.5076、ratio/α2 0.5070 —— 四种配置与对照的差异 ≤0.001，等于噪声，**加权无效**。原因可量化：教师 router 很平，top-8 概率质量只有 0.09–0.13（均匀基线 0.031），top-1 仅 0.018–0.033，权重 p10/p90 最多到 0.52/1.61，区分度太小。
- 结论：单层 FFN 回归的瓶颈既不是宽度（8192 对照已否定）也不是 token 置信度加权；在“冻结主干 + 只用 ffn_in/ffn_out 做层内回归”这个框架里，S1 已接近上限（均值 0.65，最弱层 0.51）。要再上台阶必须换目标，例如全模型 logits KL，而这需要 qwen4exp 的可微 PyTorch 前向，目前没有这条链路。
- 五批权重重导 2.62 GB / 875 张量，校验 PASS；`llama-simple` 加载 4.26 s、8 token 1.94 s（4.11 t/s），输出 `The capital of France is a great and the Rff10`，仍是不可用文本。

未验证：

- 合成 tiny 骨架的前向图失败已由本次真实学生取代：用教师结构导出后加载、前向、采样全部通过。
- 蒸馏收敛质量、30 题门禁、8k needle、真机速度全部 NOT_RUN；当前产物不进入推荐目录。
- 新权重尚未跑跨分布回归（旧语料捕获已删）；层 39 仍只能回退 S0 合并，没有蒸馏数据。
- S1 已饱和的证据（宽度、置信度加权、五批数据）都指向“换目标”，但仍未验证换目标是否真能到 0.8。
- PLE 表在训练框架中的量化 gather 尚未验证。

已取证（2026-12-12 S2 可微前向：移植进度与奇偶校验）：

- 机器实况：16 GB 内存（可用约 3.5 GB），本机有 RTX 4050 Laptop（6 GB）。已把 CPU 版 torch 换成 `torch 2.6.0+cu124`，`torch.cuda.is_available()=True`。
- 新增 `tools/qwen4-distill/qwen4exp_torch.py`：GGUF 按需反量化（大表行块流式、小表整块）、HC mix/combine、QSA、SSM（gated delta rule）、dense MoE + shared expert、HC head，端到端能输出 `(5, 248320)` logits。
- 奇偶校验用 `llama-eval-callback` 的逐节点 sum（节点基准 `D:\qwen4-work\nodes-student.log`）：
  - `model.input_embed`、`hc_norm-0` 相对误差 <1e-6，50 层的 `hc_*`/`ffn_*`/`attn_*` 节点多数在 0.5–5%；
  - `hc_mixed-0` 1.0%、`hc_gate-0` 1.4%：逐元素对比（-1.9411 vs -1.95）确认这是 llama.cpp K-quant `vec_dot` 把激活量化到 8 位造成的参考误差，不是移植 bug；节点级对齐容差按 1–2% 要求即可，不必追求 1e-3。
- SSM 对齐中修掉的四处（此前 82% 误差的来源）：
  1. `build_gdn_l2_norm` 是 `rms_norm(x, eps/n) * 1/sqrt(n)`，不是纯 L2 归一化；
  2. delta rule 的输出要乘 `1/sqrt(S_v)`；
  3. v head 与 q/k head 是 **取模** 映射（`h % 16`），不是 `h // 2` 的交错映射；
  4. `build_norm_gated` 的出口门是 **sigmoid(z)**，不是 silu（这是 qwen4exp 相对 Qwen3.5 的唯一数值差异）。
- 最后一个 token 的 logits（头部按 llama.cpp 的 crop 只取最后一 token）逐元素对齐：llama.cpp `[8.0354, 5.0148, 1.5632] …` vs torch `[8.1994, 4.8792, 1.5022] …`，元素级误差约 2–4%；`result_norm` 3.5%、`result_output` 的 sum 13.5% 属大词表求和抵消，不代表元素级偏差。
- 结论：可微前向与 llama.cpp 在元素级已对齐（差异量级与 K-quant 激活量化一致），**可以作为 KL 训练的蒸馏目标**；下一步是 6 GB 显存上的训练编排（主干 fp16 + 只训指定层 FFN + seq 32），本机内存 3.5 GB 可用是主要约束。

已取证（2026-12-13 S2 KL 冒烟：教师逐 token logits → 学生 KL 反传）：

- 捕获器补了两处（临时构建 `C:\...\Temp\llama-capture`，不是仓库）：`result_output` 走同一 dump 通道；`batch.set_output(i, true)` 让每个 token 都出 logits。教师对 172 token 语料 dump 出 `(172, 248320)` f32（163 MB），JSON 里记录 `ne=[248320,172,1,1]`。
- 新增 `tools/qwen4-distill/kl_train.py`：主干权重按层从 GGUF 流式加载、`torch.utils.checkpoint` 逐层重算，只把指定层 FFN 作为可训参数；损失是逐 token `KL(teacher‖student)`（温度 1.0）。
- 实测（RTX 4050 Laptop 6 GB，172 token，训练层 13/17/22/30，可训 100.7 M 参数）：**KL 3.0822 → 2.5076（5 步，−18.7%）**，梯度确实穿过 40 层主干落到了 FFN 上。
- 代价：**95 s/步、显存峰值 8.45 GB** —— 超过 6 GB 会走 Windows 共享显存，慢的主因是每步要重新反量化 2.6 GB 主干两遍（前向 + 重算）。

已取证（2026-12-13 预反量化分片 + 提速）：

- 新增 `tools/qwen4-distill/make_fp16_shards.py`：把 40 层主干预反量化成 `blk_XX.pt`（fp16，共 5.16 GB，磁盘 D:），训练时 `torch.load(mmap=True)` 按页读取，不再每步跑 GGUF 反量化。
- 同一配置（172 token、层 13/17/22/30、100.7 M 可训参数）重跑 5 步：**KL 3.0823 → 2.5077，与无分片时逐步一致**（fp16 存储 + fp32 计算不改变数值），但：
  - 步时 **95 s → 45–52 s**（约 2 倍）；
  - 显存峰值 **8.45 GB → 3.12 GB**，不再溢出 6 GB 卡，也不再走共享显存。
- 剩余耗时主要在「每层 fp16 分片读盘 + 转 fp32 + 传 GPU」×2（前向 + checkpoint 重算）。进一步优化方向（未做）：fp16 直接计算（省一半传输）、0–12 层用 `no_grad`（梯度不必穿过被训层之前的主干）。

已取证（2026-12-13 KL 训练跑到 20 步）：

- `no_grad` 跳过被训层之前的主干几乎不省时间（47 → 46 s/步）：瓶颈是每层分片的读盘与 H2D 传输，不是重算。
- 8 层（9/11/12/13/17/21/22/30）时在 `log_softmax` 处 OOM（已分配 4.17 GB、只剩 129 MB）；改 6 层（9/12/13/17/22/30）+ `PYTORCH_CUDA_ALLOC_CONF=expandable_segments:True` 后稳定。
- **20 步实测：KL 3.0823 → 0.8880（−71%），51 s/步，显存峰值 3.86 GB**，201.3 M→可训 151 M 参数规模下全程无 OOM。
- 重要限制：这 20 步只在**一条 172 token 语料**上跑，KL 降到 0.89 属于记忆这条序列，**不能当作泛化能力**；要判断蒸馏是否有效，必须多序列 + 留出文本。
- 未做：把训练后的 FFN 存回 npz、重导 GGUF、用留出文本量 KL（这条闭环才能回答“KL 蒸馏是否比 S1 回归更好”）。

已取证（2026-12-13 KL 闭环：训练 → 导出 → 留出文本 KL）：

- 闭环链路：`kl_train.py --save-npz` 存 6 层 → 与 `s1-9k` 的 33 层拼成 `s1-kl` → `export_student_gguf.py` 导出 2.62 GB（`validate_student_spec.py --gguf` PASS）→ 用 llama.cpp 分别 dump 教师/基线/KL 版在**留出文本**（380 token，与训练用的 172 token 不是同一段）上的逐 token logits → `kl_eval.py` 算 KL。
- 结果（留出 380 token）：

  | 学生 | KL(teacher‖student) mean | median | top-1 一致率 |
  | --- | --- | --- | --- |
  | 基线（S1 逐层回归） | 2.9202 | 2.3987 | 28.16% |
  | KL 微调 6 层 20 步 | **2.4035（−17.7%）** | 1.7517 | **32.11%** |

- 这是**真正的泛化信号**：训练序列与留出序列不同，KL 仍下降、top-1 提升 3.9 个百分点。
- 限制：只调了 6 层（9/12/13/17/22/30）、只用了 1 条 172 token 训练序列、20 步；其余 33 层与层 39 仍是 S1/回退权重。
- 顺带修的问题：`kl_train --save-npz` 存出的张量多了一个维度（参数本身已是 `(1, 4096, 2048)`，保存时又加 `[None]`），导致首次导出报形状不符；已在 npz 侧修正。

已取证（2026-12-13 长序列尝试失败）：

- 想把训练序列从 172 token 扩到 453 token（新增 train2 语料，教师 logits 450 MB），并已把 KL 改成 248k 词表分块计算、教师 logits 常驻 CPU。
- 结果：进程在第一步之前就 **0xC0000005（原生访问违例）** 崩溃，没有产出任何 step；当时可用内存 5.79 GB，说明不是单纯的内存不足，更可能是 453 token 下 6 GB 显存触及边界后驱动层崩溃。
- 结论：这台笔记本（6 GB 显存 / 16 GB 内存）的可用训练规模上限大约就是「172 token × 6 层 × 20 步」；再往上需要更大显存的机器，或把主干放到 CPU + 只把被训层放 GPU 的另一种编排（未验证）。

已取证（2026-12-13 第二份留出文本复核）：

- 换一段完全不同的留出文本（218 token，来自另一份语料）重测同一对模型：

  | 学生 | KL mean | median | top-1 |
  | --- | --- | --- | --- |
  | 基线（S1） | 3.1874 | 2.8484 | 30.73% |
  | KL 微调 6 层 | **2.2343（−29.9%）** | 1.7130 | **36.70%（+6.0pt）** |

- 两份独立留出文本都指向同一结论（第一份 −17.7%、+3.9pt；第二份 −29.9%、+6.0pt）：**KL 蒸馏对未见文本的收益是可复现的**，不是单次采样运气。
- 仍未验证：多语料训练、更多层、更长序列（受硬件上限约束）；30 题门禁与真机速度仍是 NOT_RUN。

已取证（2026-12-13 分块 KL 尝试失败并回退）：

- 为了支持 453 token，曾把 KL 改成「按 65536 列分块 + 教师 logits 常驻 CPU」。事后发现**分块内算 `logsumexp` 在数学上是错的**（归一化必须覆盖整个词表），首步 KL 从 3.08 变成 21.61，属于实现 bug 而不是模型变差。
- 修正统计口径后首步恢复 3.0823，但进程在第二步稳定复现 `0xC0000005`（原生访问违例）；同一份数据用原来的整表 `log_softmax` 实现跑 3 步一切正常（3.08 → 2.63，3.7 GB 峰值）。
- 处理：**回退到整表 `log_softmax` 实现**（`kl_train.py` 当前状态），分块方案不再使用；453 token 的扩容仍受硬件上限限制。
- 教训记录：分块计算 KL 时 lse 必须全局先算，再按块算 logp；本次先错后修，最终选择放弃该路径。

### 10.1 30 题门禁实测（2026-12-13，S1 产物）

对 KL 微调版（`D:\qwen4-work\student-kl.gguf`，本阶段最好的产物）用项目既有的 PC 消融脚本跑完整 30 题：

```
python E:\model\pc_full30.py D:\qwen4-work\student-kl.gguf 8099 D:\qwen4-work\pc_full30_kl.jsonl
```

| 指标 | 结果 |
| --- | --- |
| PASS / PARTIAL / FAIL | **0 / 0 / 30** |
| 得分 | **0.0 / 30** |
| 跑飞（finish_reason=length，256 token 上限） | **30 / 30** |
| 每题耗时 | 28.8–37.6 s（纯 CPU） |

- 全部 30 题都在 256 token 上限被截断，输出是重复、碎片化的训练语料回显（例如 `A:40`、`0.65 / 119`、`toolCall` 之类的残片），没有一题形成可用回答。
- 按 §7.3 预先登记的判据（`<22/30 停止项目`），**S1 产物明确不达标**，`runaway_max=0` 也严重违反（30/30 跑飞）。
- 这与 S1 的层内余弦（mean 0.657、最弱 0.51）和留出 KL（2.22–2.40）在方向上一致：**结构验证成立，但输出质量离可用还差一个阶段**。KL 蒸馏带来的 18–30% 相对改善不足以跨越这道门禁。
- 仍未跑：8k needle、真机速度、无 MTP/PLE 的长上下文行为。
- 下一步优化（未做）：把主干预反量化成 fp16 分层文件（按层 mmap），省掉每步反量化；fp16 路径已接开关但需要逐层 dtype 统一，目前默认 fp32 跑通。

## 11. 回退点

- 训练前：不改 App 任何代码；所有实验在独立 checkout / 离线产物目录进行。
- 训练后：产物不进入推荐目录、不改默认模型；学生 GGUF 与合并脚本可独立删除。
- 若 S2/S4 失败：保留教师模型与现有 IQ1_S 目录条目不变，项目按 §8 退出条件停止。
