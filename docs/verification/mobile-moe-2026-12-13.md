# MCA 移动 MoE 验证记录

2026-12-13，分支 `enterprise-refactor`。本次是 llama.cpp + Hexagon 的原生实现、应用加载接线与设备测试。运行方式见[手册](../runbooks/mobile-moe.md)，设计见 [ADR 0014](../adr/0014-mobile-moe-expert-cache.md)。

以下各节限于独立 JNI 验证阶段。后续覆盖安装、12 GB 与 16 GB 聊天页实测、发送至完成均速及 HTML 预览见[前端真机记录](mobile-moe-frontend-2026-12-13.md)。

## 产物和设备

- 起点为 `e4843d5bd9671873ffb3f007d7b36e648d4e04f9` 的已有工作树。开始时有超过 300 项本地修改或新增项，包括原生引擎、调优、模型导入和子模块。llama.cpp 已在 `v1.1.1`、`1579b02545274244eb159d204218d8dfab37baf0`，带已有 STQ、KleidiAI 及 Hexagon 构建改动。本次测试包含这些本地差异，未经提交。
- 移动 MoE 补丁 `vendor/llama/llama-mobile-moe.patch` 的 LF SHA-256 为 `30f1b5752ecad826d7cf17d1b97533d03534c89aca258a3bd03f34a6c99ef77f`。已针对固定基线重放，11 个目标文件与工作树一致。主机和 DSP 使用同一 ggml-hexagon 源码。独立命名保留 GenieX、图像和视频组件的库。
- `app/build/outputs/apk/diagnostic/app-diagnostic.apk` 共 1,079,609,979 字节，SHA-256 为 `0559cebe516d71885361698d9b9c5831718136d50b28f734e95b0fce1142ece6`。`apksigner verify --verbose` 验证 v2 签名成功。ZIP 中五个 `libggml-htp-llm-v*.so` 与受检预编译文件逐字节一致。只在 v79 硬件执行。
- 设备为小米 25091RP04C，骁龙 8 至尊版 SM8750P、12 GB，ARM64。用 `tools/native/moe/Invoke-MoeProbe.ps1 -ApkPath` 从包内提取运行库，在独立 Android 进程直接调用生产 JNI。ADB 用于传输测试程序、提示词和读取结果。计算和模型分片都在手机上，没有远端推理。未改变网络开关，未安装或覆盖应用。

## 模型

使用两片完整的 Qwen4-35B-A3B HEXQ2K GGUF。架构为 `qwen4exp`，40 个主干层，每层 gate、up、down 路由专家权重为 Q2_K，每层从 256 个专家中选 8 个。模型另有一个含 Q4_K 张量的 MTP 预测块。未剪枝、未修改路由数量，未把其他量化版本当作这份模型。

| 分片 | 字节数 | SHA-256 |
| --- | ---: | --- |
| `Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf` | 12,922,970,208 | `e9e21a445df8efd4824ec5dc7c5a907cc9c84d17e48ed7760d698efbcf225089` |
| `Qwen4-35B-A3B-HEXQ2K-00002-of-00002.gguf` | 11,520,258,240 | `419b93856e79a6f2338160d98d3b6b75042c57786af92c3010405b7b808dc4b4` |

第二片是 IQ4_NL 逐层词嵌入 `per_layer_token_embd.weight`。测试先核对第二片与手机现有文件的完整 SHA-256 相同，再用临时链接复用。第一片在设备临时目录，文件系统和应用实际导入路径可能产生不同 I/O 性能。统计中的 `modelFileSizeBytes` 仅指第一片。

## 方法

每个测试读取加载后、预填充后、生成结束和卸载后的统计。速度用实际完成 token 数除以预填充返回至解码结束的墙钟时长。首个非空文本块耗时从发起请求计，包含预填充，另列模型加载。命中率、上传量和 HTP 批次用解码前后计数器差值计算。读取量来自进程 `/proc/self/io`，受文件缓存影响。未清空系统缓存，不把这些数据视为冷启动或热稳态保证。

基准使用 4096 上下文、512 批次、32 微批次、6 个生成与 6 个预填充线程、种子 42，关闭思考和 MTP，HTP 严格模式，1904 MiB 专家预算，单序列。中文科普提示见手册，英文提示为探针默认文本。长文采样设 `temperature=0.6`、`top_k=20`、`top_p=0.9`、`repeat_penalty=1.05` 和 `n_predict=2048`。长文输入如下。

> 大学生要用安卓手机开发本地笔记应用。请用中文写一份不少于2500字的完整技术设计，分章节说明离线数据模型、全文检索、增量备份、并发一致性、故障恢复和低内存测试。每节包含一个具体例子，给出核心表结构和关键 Kotlin 伪代码，不要重复段落。

## 最终 APK 真机结果

| 场景 | 输出 token | 全程 token/s | 128 token 窗口范围 | 加载 s | 首块 s | 命中率 | 上传 MiB/token | 上传 ms/token | 读取 MiB/token |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 中文技术长文，采样 | 2048 | 10.448 | 9.598 至 11.358 | 2.924 | 5.187 | 83.08% | 53.31 | 26.14 | 29.49 |
| 中文科普，贪心 | 1024 | 10.888 | 10.540 至 11.518 | 3.472 | 4.919 | 87.55% | 39.22 | 21.63 | 20.94 |
| 英文第一轮，贪心 | 384 | 11.382 | 11.078 至 11.835 | 3.558 | 3.894 | 86.00% | 44.11 | 20.47 | 20.57 |
| 英文第二轮，贪心 | 384 | 10.840 | 10.580 至 11.132 | 同一加载 | 3.301 | 86.32% | 43.10 | 21.95 | 20.68 |

英文连续两轮记录于 `finalen.log`，每轮均完整生成 384 个 token，逐字相同。两项中文测试分别在 `finalprod.log` 和 `finalzh.log`。40 层共享 1933 个专家槽位，实际分配 1,996,259,328 字节。未触发 CPU 回退，卸载后统计为零。长文解码阶段完成 88,064 个 HTP 批次，科普完成 44,032 个。长文 16 个窗口中有 11 个超过 10 token/s，后 5 个低于 10。科普 8 个窗口全部超过 10。此处的窗口与全程都不含加载和预填充。

| 提示 | 输出文本 UTF-8 SHA-256 | 进程 VmHWM，KiB |
| --- | --- | ---: |
| 长文 | `fc27e78a0925607e5542ed31ca4903daf48266f36611036bb4b3dc7d92de39f7` | 3209948 |
| 科普 | `ed4cd4c06c11abdf2b7d05b04392380a8efb082e8a880673cd2213ad7ea133ae` | 3230372 |
| 英文两轮 | `43f641a17819f36c1da92a51255629a8fc864d883dc8f7d4fd683e7d63ab3b13` | 3138272 |

进程驻留集含已映射文件页，不代表系统总占用或完整的 DSP 分配。两轮均以 `max_new_tokens` 结束。长文全文和开发版 `planlong.log` 一致，科普全文和分段复用前的 `apkzh.log` 一致。

## 停止、重启和回退

- `finalstop.log` 使用遗留 `n_cpu_moe=5`，缓存模式有效值归一化为 0，覆盖 40 层。第 7 个文本块请求停止，收到 `stop_requested`，同进程第二次完整生成 96 个 token，速度 10.639 token/s。
- `finalmtp.log` 使用相同遗留前缀，1472 MiB，开启 MTP。7 个文本块共 13 个 token 后停止，同进程再次生成 128 个 token，采纳 59 / 79，速度 9.561 token/s。两种模式卸载后缓存分配均归零。
- `finaliqstrict.log` 对原有混合量化版本明确报告 `MCA_LOAD_BUILD_UNSUPPORTED_QUANTIZATION_OR_OPERATION`，不支持的张量为 `blk.0.ffn_gate_exps.weight (iq1_s)`。`finaliqauto.log` 允许回退时记录 `htp_expert_layout`，实际为 CPU，缓存和 HTP 批次均为 0。24 个 token 的短测为 5.992 token/s。
- 开发版另做无 HTP 库试验，`missingStrict2.log` 的严格模式返回 `MCA_REQUESTED_BACKEND_UNAVAILABLE`，`missingAuto.log` 走映射 CPU 路径。

## 优化对照

以下为开发过程中同一设备的独立进程试验，用来决定保留哪些改动。各次运行的页缓存、后台负载及热状态存在差异。

| 试验 | 结果 | 处理 |
| --- | --- | --- |
| CPU 同一英文输入，32 token | 初始 0.197 token/s，缺少加速库时映射回退 6.765 token/s | 短测用于确认按需映射与读取量变化 |
| Qwen4 单 token 逐通道卷积 | profile 中相关运算约 6.8 ms 降到 0.51 ms | 保留形状检查与原图回退 |
| 英文 384 token，分段计划复用 | 11.019 到 11.531 token/s，1,481 个输出字符逐字一致 | 保留有界复用 |
| 中文采样 2048 token，分段计划复用 | 9.639 到 10.170 token/s，6,033 个字符逐字一致，命中和缺失总数一致 | 保留分段复用 |
| 长文 MTP，1552 MiB，草稿上限 1，复用优化前 | 9.459 token/s，采纳 895 / 1151 | 保留为可选项 |
| 两阶段并行预读，长文前 512 token | 10.506 token/s，原策略同期约 10.89 | 实验代码已移除 |
| 增大缓存到 2112、2560 MiB | 额外 DSP 拆批，速度下降 | 以 1904 MiB 为本机起点 |

## 所有权和兼容

`LlamaAdvancedParams` 和现有参数适配器解析及归一化加载配置。调优配置、工作进程和回读保留该字段。`LlamaModelLoader` 决定映射、后端选择和一次初始化回退。llama.cpp 上下文拥有缓存、路由状态和搬运线程，Hexagon 后端实例拥有分段计划。计数器由原统计接口读取。沿用原有加载、取消、释放和重试入口，没有新增持久化状态写入者、界面、跨层依赖或后台进程。旧配置默认关闭新缓存。统计新增字段，聊天补全仍禁止通过请求改写加载参数。

## 检查和边界

- `:app:assembleDiagnostic`、`:core:native:applyMcaLlamaPatches` 和 `:core:native:verifyMcaHtpBundle` 通过。JVM 范围为引擎加载参数及高级配置 42 项、调优 59 项、Local API 兼容性 24 项、应用层选测 22 项，共 147 项，失败与跳过均为 0。
- WSL CTest 覆盖 GGUF 主干层识别、搬运线程、量化重排、卷积和投机解码状态 5 项。搬运池另跑 ASan 和 UBSan，ARM64 真机运行 NEON 重排逐字节对照。通过范围限于这些测试和本记录列出的测试输入。
- `python -B tools/architecture/check_architecture_rules.py` 的既有 Rule 16 问题为 `feature:dsh-workspace` 引用 `core:dsh-a11y`。本次未修改这两个模块或放宽检查。
- 独立 JNI 阶段没有在 16 GB 骁龙 8 至尊版 Gen 5 上实测。该阶段未完成生产 MainActivity、带认证的 Local API 真机端到端验收，未做长期热功耗、全模型质量、多模态或其他芯片测试。卷积小样本与参考计算一致。浮点执行顺序可能影响生成，卷积优化前后一次英文贪心结果在第 138 个字符后出现分歧。分段复用前后相同输出不代表通过独立质量评测。
- 测试结束后已单独解除临时第二片链接并清理设备临时目录。复核原安装目录两片文件均在，字节数与测试前一致。清理后可用约 21.67 GB，若并存两份独立模型，仅新模型分片仍差约 2.77 GB，另需考虑安装和导入空间。
- 原始本地日志位于 `.verify/moe-20261213/`，如 `integration2.log`、`host5.log`、`moe7.log`、`appdiag3.log`、`packlong.log`、`planlong.log` 和 `longmtp.log`。日志包含环境信息，不随应用分发。
- 回退时删除缓存参数并重载。源码回退需同步恢复运行时接线、llama.cpp 补丁、DSP 产物及其清单。无需迁移或还原用户数据。

## 资料

参考 [llama.cpp 的 MoE 缓存说明](https://github.com/ggml-org/llama.cpp/blob/1579b02545274244eb159d204218d8dfab37baf0/docs/moe-cache.md)、[QVAC 的 Hexagon 实现讨论](https://github.com/tetherto/qvac-fabric-llm.cpp/pull/719)、[Hexagon Qwen4](https://github.com/afsozer/hexagon-qwen4) 和 [Mobiinfer Android 的实现讨论](https://github.com/IPADS-SAI/Mobiinfer-Android/pull/15)。上述速度均来自本项目在本机的测量。
