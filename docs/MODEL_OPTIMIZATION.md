# 本地模型选择与调优

先比较能否完成任务，再比较速度。下载体积影响磁盘空间，运行时还会使用 KV 缓存、计算缓冲、视觉组件、专家缓存和可选草稿。手机显示的总容量不能当作一次推理可分配的内存。

| 使用场景 | 建议先试 | 核对事项 |
|---|---|---|
| 验证本地对话 | 小型 MNN、GGUF 或相应的 LiteRT-LM 文本包 | 首次加载、连续两轮、停止后再次发送 |
| 南北阁中文问答 | Nanbeige4.3-3B IQ4_NL 或 Q4_K_M | 旧模型可先单步运行。两种量化的成绩分开记录 |
| 南北阁长代码 | Q4_K_M + DFlash2 Q4_0-mix | 合计约 3.34 GB。动态验证有触发条件，短题可能变慢 |
| 大型稀疏模型 | Qwen4-35B-A3B HEXQ2K + Code v3 | 确认两片主模型、配套草稿与视觉组件。给下载和安装留出额外空间 |
| MiniCPM5 均衡版 | Q3_gud-LCO，GPU + NPU | 单文件约 6.82 GB，无草稿。设计上 GPU 负责路由专家，NPU 负责注意力和共享专家 |
| MiniCPM5 极速版 | Q3_gud-LCO，NPU + DSpark | 含 Q8_0 草稿约 7.28 GB。可用空间不足时会减少常驻层或按需加载，不能由名称推断 27 层全部常驻 |

## 先建立可比较的基线

- **南北阁**的 Q4_K_M 主模型来自官方 GGUF 仓库，草稿来自另一份固定版本的快照。下载流程分别核验两份文件。请勿用其他模型的同名草稿覆盖。LiteRT-LM 与 GenieX 是独立导出包。
- **Qwen4** 的 Code v3 是 RadixArk DFlash2 Q8_0 的包名。主模型按路由激活部分专家，完整分片仍需保留。跨仓库视觉投影器与文本推理分开验证。识图出错可先解绑投影器、验证文本，再检查配对。
- **MiniCPM5** 两条 LCO 路径的主模型摘要相同，草稿和执行策略不同。比较时固定输入、上下文和采样，分别记录实际驻留、内存和热机速度。
- **Gemma** 同名包仍可能使用不同委托或预编译图。先查看文件格式、图的目标运行时和执行记录，再比较预填充与解码。

对话越长，KV 缓存通常越大。遇到内存不足，先卸载不用的模型，重新加载并记录失败阶段。可以主动选择更小的模型或缩短上下文做诊断，报告中要标明条件变化。

## 资产来源

[南北阁](../core/download/src/main/java/com/muyuchat/core/download/Nanbeige43Recommendation.kt) · [Qwen4](../core/download/src/main/java/com/muyuchat/core/download/Qwen4Hexq2kRecommendation.kt) · [MiniCPM5](../core/download/src/main/java/com/muyuchat/core/download/MiniCpm5LcoRecommendation.kt) · [测速方法](BENCHMARKS.md)
