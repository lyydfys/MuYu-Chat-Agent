# MCA 能力全景（深度分析）

> 2026-11-13 · Round 249 · 基于**代码事实**清点，不是凭记忆
>
> 此前我长期只盯着 `agent` 子目录，得出"MCA 能力有限、需要对标别人"的结论。
> 这份清点推翻了那个偏见 —— **MCA 是一个完整的端侧 AI 平台，不是"聊天 App 加了 Agent"**。
>
> 说明：文中「同类产品 A」指手机 Agent 类同类产品，「同类产品 B」指本地 AI 平台类同类产品。

## 0. 规模

| 项 | 数值 |
| --- | --- |
| Gradle 模块 | **36 个** |
| Kotlin 主源文件 | **6413 个** |
| 主源码总行数 | **1,396,177 行** |

各层规模（主源码）：

| 模块 | 文件 | 行数 |
| --- | --- | --- |
| `app`（shell + 业务） | 1233 | 249,110 |
| `feature:chat` | 179 | 53,349 |
| `core:dsh-runtime` | 99 | 21,767 |
| `feature:dsh-workspace` | 92 | 21,313 |
| `feature:agent-workspace` | 75 | 21,269 |
| `core:agent-runtime` | 87 | 19,122 |
| `core:engine` | 72 | 17,996 |
| `api:local` | 34 | 11,552 |
| `feature:settings` | 21 | 10,185 |
| `core:dsh-maintenance` | 24 | 9,530 |
| `core:download` | 34 | 7,707 |
| `feature:modelhub` | 16 | 7,473 |
| `core:mediatek-native` | 23 | 7,372 |
| `feature:video-workspace` | 27 | 7,215 |
| `core:modelstore` | 25 | 6,204 |

## 1. 推理引擎：**5 个本地后端**

`core/engine/…/LocalChatRunnerContract.kt`：

```kotlin
enum class LocalChatRuntime(val backendId: String, val label: String) {
    MNN_CPU("mnn_cpu", "MNN 高速引擎"),
    LLAMA_CPP("llama_cpp", "GGUF 兼容引擎"),
    GENIEX_LLAMA_CPP("geniex_llama_cpp", "GenieX llama.cpp / 骁龙 HTP"),
    GENIEX_QAIRT("geniex_qairt", "GenieX QAIRT NPU"),
    LITERT_LM("litert_lm", "LiteRT-LM 引擎")
}
```

**四条硬件路径**：CPU / OpenCL GPU / 高通 HTP / 高通 QAIRT NPU。
配套还有 **`PersistentPrefixCacheRequest`**（持久化前缀缓存，跨会话复用 KV）。

原生层：`core:native`（MNN + KleidiAI）、`core:sd-native`（stable-diffusion.cpp + KleidiAI）、
`core:mediatek-native`（联发科）、`core:dsh-runtime/src/main/cpp`。

**KleidiAI 是 ARM 官方的矩阵乘微内核库** —— 说明性能层是认真做的。

## 1.5 **真机铁证：115 个原生库，1.0 GB**

清点代码只能说明"写了"，直接看**设备上安装包里的原生库**能说明"真的在那儿"：

```bash
pm path com.muyuchat.mca            # → /data/app/…/base.apk
ls <base>/lib/arm64/ | wc -l        # → 115
du -sh <base>/lib/                  # → 1.0 GB
```

### 推理引擎（真实存在）

| 库 | 说明 |
| --- | --- |
| `libMNN.so` / `libMNN_CL.so` / `libMNN_Express.so` / `libMNN_OpenCV`… | MNN（CPU + **OpenCL GPU**） |
| **`libMNNAudio.so`** | MNN **音频**能力 |
| `libLiteRt.so` + `libLiteRtCompilerPlugin_Qualcomm/MediaTek` + `libLiteRtDispatch_*` | LiteRT-LM，**两家芯片各一套编译/分发插件** |
| `libQnnHtp.so` + **`libQnnHtpV79*.so` / `libQnnHtpV81*.so`** | 高通 QNN HTP，**两个架构版本（V79 / V81）的 skel** |
| `libQnnHta.so` / `libQnnIr.so` / `libQnn*ProfilingReader.so` | HTA / 中间表示 / 性能剖析 |
| **`libmca_mnn_native.so`** / **`libmca_qnn_native.so`** | 自家 JNI 桥 |
| `libnpu_jni.so` / `libomp.so` | NPU JNI、OpenMP 并行 |

### 生成能力（真实存在）

| 库 | 说明 |
| --- | --- |
| **`libstable-diffusion.so`** / **`libmca_sd_native.so`** | stable-diffusion.cpp（SDXL / QwenImage / Anima / Sana） |
| **`libmca_wan.so`** | **Wan 视频生成**（Wan2.2 TI2V-5B） |

### 多模态（真实存在）

| 库 | 说明 |
| --- | --- |
| **`libmtmd.so`** | **llama.cpp 的多模态扩展** —— 这就是"mmproj 读图"的底层 |
| `libMNNOpenCV` / `libMNNAudio` | 视觉/音频前端 |

### 浏览器与 Linux：**看到库 ≠ 有这个能力（本节是一次自我纠正）**

`.so` 列表里确实有：

```
libxul.so  libmozglue.so  libmozavcodec.so  libmozavutil.so
libnss3.so  libsoftokn3.so  libplugin-container.so  libmoz*.so
libproot.so  libproot_loader.so
```

我一开始据此断言"MCA 有完整 Firefox 内核 + proot Linux 环境"。**核实后撤回了这个结论**：

| 检查 | 结果 |
| --- | --- |
| `grep geckoview\|GeckoView\|mozilla\|firefox` 在 Kotlin / gradle / toml | 只命中 **`org.mozilla.javascript`（Rhino，JS 脚本引擎）**，**没有 GeckoView 依赖** |
| `grep libproot\|proot_loader\|PROOT` 在 Kotlin / gradle / shell | **零命中** |
| 实际存在的浏览器实现 | `core:dsh-browser`（自有实现），另有 WebView |

**结论**：`libxul` / `libproot` 这些**不是 MCA 主动集成的能力**，而是**某个依赖被动带进来的**
（最可能是图形/视频相关的第三方原生包）。**不能因为 `.so` 在那儿就说"MCA 能跑 Firefox 或 Linux"。**

**这条纠正的意义**：能力清点必须以"**代码里真的调用它**"为准，
不能以"打包里有这个文件"为准。否则会得出虚高的结论——这正是本会话早前反复出错的同一类问题
（例如把"虚拟屏模块存在"误读成"Agent 能用虚拟屏"）。

### 真正确认的多模态底层：`libmtmd.so`

这一条**有代码支撑**：

```kotlin
// core:modelstore
import com.muyuchat.core.modelstore.GgufMetadataReader
```

`libmtmd` 是 llama.cpp 的多模态扩展（mmproj），配合 `LLAMA_CPP` 后端 +
推荐页的 `Qwen3-VL-4B-Instruct`（"旗舰 NPU 图文首选，同一模型直接完成聊天和图片理解"），
**说明"模型能看图"在 MCA 里是成立的能力**——缺的只是 **Agent 契约侧没有图片通道**
（`AgentModelRequest.content` 是纯 `String`，§5.2 已记录）。

## 2. 模型格式与获取

### 支持的格式
- **MNN**（模型文件夹）
- **GGUF**（`llama.cpp` / `GenieX`）—— 有 `GgufMetadataReader` 读取上下文长度
- **LiteRT-LM**（`.litertlm`）
- **QAIRT / QNN**（高通 NPU）

### 获取方式（模型管理页 5 个区）

```
LOCAL / CLOUD / RECOMMENDED / MARKET / FILES
```

- **推荐（RECOMMENDED）**：按设备自动匹配 —— 真机显示 `当前设备：骁龙 8 Elite · 15GB`，
  给出 `Qwen3.5-4B` / `Qwen3.5-9B` / `Qwen3-VL-4B-Instruct` 三档；
- **广场（MARKET）**：在线模型广场；
- **文件（FILES）**：远程文件列表 + 导入；
- **云端（CLOUD）**：OpenAI 兼容端点。

**下载器**（`core:download`）：`ResumableDownloader` 支持**断点续传**、
**组件化下载**（MNN 模型按 `1/7` 组件逐个拉）、**HTTP 码透出**（真机见过 `HTTP 503`）。

## 2.5 **重大突破（R250）：视觉缺口的真实位置，比我此前判断的小得多**

我此前（R230/R239）判断"视觉能力需要契约演进，因为 `AgentModelRequest` / `AgentModelMessage`
没有图片通道"。**那个判断只看了 Agent 契约层，没看它下游映射到的引擎层。R250 逐层挖通了：**

### 引擎层**已经完整支持图片**

`core/inference-contract/…/ChatMessageTypes.kt`：

```kotlin
enum class MultimodalContentEncoding {
    OPENAI_PARTS,
    MNN_IMAGE_TAGS_FIRST
}

data class ChatMessage(
    val content: String,
    val imageAttachments: List<ChatImageAttachment> = emptyList(),  // ← 图片通道在这里
    val agentTrace: AgentTurnTrace? = null                          // ← Agent 标记也在这里
)
```

**两个关键点**：
1. **`ChatMessage` 本来就有 `imageAttachments`** —— 引擎侧不缺通道；
2. **`ChatMessage` 也有 `agentTrace`** —— Agent 消息和聊天消息本来就是**同一结构**。

还有一条旁证：`AgentInferenceSupport` 的 `loadBoundParameterKeys` 里包含 **`mmproj_path`**，
说明多模态投影路径已经是**正式参数**，不是事后补的。

### Agent 与聊天走**同一条生产漏斗**

`McaAgentLocalModelAdapter` 的注释与实参：

```kotlin
// L68-69
// Reuses the single production funnel:
//   ChatExecutionFacade.streamChat → ChatExecutionOperations → McaInferenceService.streamChat
// L289
val chatRequest = mapAgentRequestToChatRequest(…)
// L319
facade.streamChat(chatRequest, context).collect { … }
```

**所以 Agent 不是在另开一条推理路 —— 它就是聊天那条路，中间只差一个映射函数。**

### 缺口精确到 4 行代码

`app/…/agent/inference/AgentInferenceSupport.kt:116-122`：

```kotlin
request.conversationalMessages.forEach { message ->
    messages += ChatMessage(
        role = message.role.toEngineRole(),
        content = message.content,
        id = message.messageId
        // ← 这里没有 imageAttachments，而 ChatMessage 是支持它的
    )
}
```

### 因此真实成本（修正后）

| 步骤 | 内容 | 层 |
| --- | --- | --- |
| 1 | `AgentModelMessage` 加 `attachments`（引用，不是像素） | `core:agent-contract` |
| 2 | `mapAgentRequestToChatRequest` 把引用解析成 `ChatImageAttachment` 传进去 | `app`（**4 行**） |
| 3 | `screenshot` 产出 artifact（而不是把 base64 塞进文本） | `app/agent/tools` |
| 4 | 各 adapter 按能力声明能否读图 | 已存在 `modelAcceptsImages` |

**引擎层（`MNN` / `LLAMA_CPP` + `libmtmd` + `Qwen3-VL-4B`）零改动。**

### 为什么这仍然不是"随便就能做"

- 图片必须是**引用**而不是内联 base64（`screenshot` 的 data URL 有 8000 字符，
  占 16 KiB 工具预算的一半）；
- `AgentModelMessage` 是 `core:agent-contract` 的冻结契约，加字段要走 schema 版本；
- 仍需一次真机能读图的效果验证 —— 而当前 **ModelScope 下载被 503 挡住**，
  `Qwen3-VL-4B` 还没下下来。

**但性质变了**：从"要重造一条多模态链路"变成"**在既有链路上补两处字段 + 换一种图片给法**"。

### 最后一步验证：引擎真的会处理图片

`core/engine/…/LocalVisionInputPreparer.kt`（**不是声明，是实际处理逻辑**）：

```kotlin
L54  if (request.messages.sumOf { it.imageAttachments.size } > MAX…)   // 数量上限
L63  message.imageAttachments.deduplicateVisionAttachments().size      // 去重
L73  val preparedAttachments = message.imageAttachments …              // 预处理
L135 message.copy(imageAttachments = preparedAttachments.deduplicate…) // 回写
L140 val retained = prepared.messages.flatMap { it.imageAttachments … }// 预算回收
```

**结论**：`imageAttachments` 一旦非空，引擎就走**完整的视觉准备流程**
（数量上限 → 去重 → 预处理 → 预算回收）。

### 视觉能力的完整链路（现状）

```
screenshot 动作
   │  现在：把 8000 字符 data URL 塞进 content 文本（吃掉一半 16 KiB 预算，模型也看不见）
   ▼
AgentModelMessage            ← 缺口①：没有图片字段
   ▼
mapAgentRequestToChatRequest ← 缺口②：4 行映射不传 imageAttachments
   ▼
ChatMessage.imageAttachments ← 引擎已支持
   ▼
LocalVisionInputPreparer     ← 实际处理（去重 / 上限 / 预算）
   ▼
MNN / LLAMA_CPP + libmtmd + Qwen3-VL-4B   ← 原生多模态能力已在 APK 里
```

**四层里三层已就绪。缺的是"Agent 契约加一个字段"和"映射里传一次"。**

### R251 已实施：那两处都补上了

| 改动 | 文件 | 内容 |
| --- | --- | --- |
| 契约加字段 | `core/agent-contract/…/AgentModelPort.kt` | `AgentModelMessage.attachments: List<AgentMessageAttachmentRef>`（默认空）+ 新类型 `AgentMessageAttachmentRef(artifactId, mediaType)`；**只带引用，不带像素** |
| 映射传递 | `app/…/agent/inference/AgentInferenceSupport.kt` | `mapAgentRequestToChatRequest` 把引用转成 `ChatImageAttachment(name=artifactId, uriString=artifactId, mimeType=mediaType)`，**不内联 base64** |

**守护测试**：`AgentImageAttachmentMappingTest` 3 条 ——
① 引用真的到达引擎消息、且**不带内联像素**；
② **无附件时行为完全不变**；③ 多张图按顺序全部带上。

**全量基线**：`app` 5821 / `agent-runtime` 527 / `agent-contract` 43 /
`feature:chat` 736 / `agent-workspace` 377 / `dsh-a11y` 82 —— **合计 7586，0 失败**；门禁仅既有 Rule 4。

**仍未做的两步**（诚实标注）：
1. `screenshot` 目前仍把 data URL 塞进 `content` 而不是产出 artifact；
2. **真机效果未验证** —— 需要 `Qwen3-VL-4B` 之类能读图的模型，
   而 ModelScope 下载被 **HTTP 503** 挡住（R245/R247 各试一次均失败）。

### R252 评估：为什么第 1 步**没有**做（把结论留清楚）

我原以为让 `screenshot` 产出 artifact 是"4 行"。逐层查完后确认**不止**：

| 需要改的处 | 说明 |
| --- | --- |
| ① `AgentScreenOutcome.Observed` | 加一个 artifact 字段（`text` + `imageDataUrl` 之外） |
| ② `AndroidAgentScreenPort` | 需要 artifact 写入能力（当前只依赖 `AgentScreenEngineSurface`） |
| ③ `AgentScreenTool` | 把 artifact id 放进 `AgentToolResult` 的 data |
| ④ **`AgentPromptedTranscriptSerializer`** | **关键难点**：它把所有内容压成**纯文本**（`AgentModelMessage(messageId, role, content)`，L119），**根本没有结构化消息概念**。要让附件穿过去，得让 serializer 能识别"这个工具结果带了图片引用"并把它带到下一条 USER 消息 |

第 ④ 处不是加字段，而是**动序列化器的语义**——那是 Agent 协议的核心组件，
且它的输出同时被**哈希与 token 估算**使用（改形状会影响两者）。

**因此决定不做**，理由与项目纪律一致：

| 理由 | 说明 |
| --- | --- |
| 改动面比预期大 | 涉及协议序列化器的语义，不是加字段 |
| **无法验证** | 没有能读图的模型；`Qwen3-VL-4B` 下载被 503 挡住 |
| 半成品有害 | 只改 ①②③ 而不改 ④，等于"打开了开关但没有管道"——正是 R207 的错误 |

**已完成的两层（契约 + 映射）本身是安全的**：默认空列表 → 行为与改动前完全一致，
且有 3 条测试钉住"无附件时不变"。它们为将来的第 ④ 步**铺好了下游**。

## 3. 本地 API（`api:local`）—— **手机即服务器**

| 端点 | 能力 |
| --- | --- |
| `/health` | 健康检查 |
| `/v1/models` | 模型列表 |
| **`/v1/chat/completions`** | OpenAI 兼容聊天 |
| **`/v1/responses`** | OpenAI Responses 协议 |
| **`/v1/images/generations`** | **图像生成** |
| **`/v1/video`** | **视频生成** |
| `/v1/generate/stop` | 停止生成 |
| `/v1/mca/capabilities` | 能力清单 |
| `/v1/mca/runtime` | 运行时状态 |

**注意：比同类产品 B 的局域网 API 更全** —— 同类产品 B 只有 chat 兼容，MCA 连**生图、生视频**都有端点。

## 4. 生成能力（图像 + 视频）

| 能力 | 实现 |
| --- | --- |
| **SDXL** | `SdxlImagePhaseWorkerService`、`SdxlEncoderWorkerService`、`SdxlUnetWorkerService`、`SdxlVaeWorkerService`（分阶段 worker） |
| **QwenImage** | `QwenImage21WorkerService` |
| **Anima / stable-diffusion.cpp** | `ImageExecutionAnimaSdcppProfiles` |
| **MNN Sana** | `ImageExecutionMnnSanaProfiles` |
| **QNN（高通 NPU）** | `ImageExecutionQnnProfiles`、`QairtDryRunWorkerService` |
| **视频：Wan2.2 TI2V-5B** | `Wan22Ti2v5bProfiles`、`NativeStableDiffusionBridge`（"One fused Wan2.2 TI2V-5B generation"） |
| 视频工作区 | `feature:video-workspace`（27 文件 / 7215 行） |

**MCA 支持文生图、图生图、文生视频/图生视频**，且有多条硬件加速路径。
这是同类产品 A（纯 Agent）和同类产品 B（SD1.5/Anything V5）都**不具备或不及**的。

## 5. Agent 能力（已在本会话逐项验证）

### 工具面
| 工具 | 状态 |
| --- | --- |
| `workspace.*`（list/read/search/edit/write） | ✅ |
| `artifact.write_text` | ✅ |
| **`device.screen`**（read/tap/input/scroll/back/home） | ✅ 12 条测试 + 真机绑定 |
| `device.*`（info/status/notify/open_url/clipboard_write/open_notification_settings） | ✅ |
| `terminal.exec`（**Linux 沙箱**） | ✅ + 审批策略 |
| MCP 远程工具 | ✅ `AgentHttpToolCatalogProvider` |
| 记忆工具 | ✅ `AgentMemoryToolCatalogProvider` |
| 技能（导入式 `SKILL.md`） | ✅ `AgentSkillManager` / `AgentSkillImporter` |

### 可靠性
| 能力 | 状态 |
| --- | --- |
| 协议严格性（PROMPTED_V1 只收一个完整 JSON） | ✅ |
| 协议修复机会 + 纯文本降级 | ✅ |
| 工具调用计数可判定（畸形=0 次） | ✅ |
| 运行状态机 + 13 种 `AgentPauseReason` | ✅ 全部有用户文案 |
| 命令幂等（commandId + fingerprint） | ✅ |
| 进程重启恢复（journal 重放） | ✅ |
| 预算硬限（步数/token/时间/单步超时） | ✅ |
| **双时钟**（单调钟做预算、墙钟做持久化） | ✅ 真机实证 `kind=wall` |

### 权限与安全
| 能力 | 状态 |
| --- | --- |
| 工具审批 + 策略预设 | ✅ `AgentApprovalPolicyPresets` |
| 副作用分级 | ✅ `AgentToolSideEffect` |
| 参数绑定授权（实参变了即拒） | ✅ |
| **用户接管保护**（用户操作屏幕时拒改屏，**读屏不拦**） | ✅ 13 条测试 |
| 离线/出网策略 | ✅ `POLICY_OFFLINE` / `POLICY_EGRESS_DENIED` |

### Agent 执行形态
- **在聊天页里执行**（无独立任务页；`settingsOnly` 只渲染配置）—— 真机验证
- 轨迹逐行可读 + 成本行（token/耗时/往返次数）
- 任务详情页、任务列表
- 排队插话、撤回/编辑未处理消息
- 涉定时任务（条件门控 + 三次预览）

## 6. 知识 / 记忆 / 翻译 / 语音

| 能力 | 实现 |
| --- | --- |
| **知识库** | `AgentKnowledgeIndex`、`KnowledgeLibraryOperations`（文件夹/编辑/粘贴）、`BundledAgentKnowledgePort`（内置知识）、含**相关性门控**（同类产品 B 也有类似） |
| **记忆** | `AgentPreferenceMemory`、`MemoryAgentPreferencePort`（偏好记忆） |
| **翻译** | `HyMt2PromptTranslationRuntime`（**HY-MT2 翻译模型**）、`ThirdPartyToolPackageTranslationService`、`ChatImagePromptTranslation` |
| **语音输入** | `McaVoiceInputPort`（系统 STT）+ 按住说话 + 手稿编辑 |
| 朗读/TTS | 未单独确认（需再查，本清点不臆断） |

## 6.9 **真机模型下载验证（R254-R256）：链路打通，4B 成功装上**

### 结论先行

| 模型 | 下载 | 安装 | 加载 | 产出协议信封 |
| --- | --- | --- | --- | --- |
| 0.8B（原有） | — | ✅ | ✅ | ❌ `0 次工具` |
| **4B（本轮新装）** | ✅ **成功** | ✅ **2.22 GB** | ✅ **已就绪** | ❌ **`0 次工具`** |
| 9B（本轮尝试） | ⚠️ 卡 61.9% | ❌ | — | — |

### 下载链路已被完整实证

```
0.0% → 8.6% → 17.2% → 22.6% → 31.5% → 40.6% → 52.5% → 55.2% → 61.9%
正在下载 MNN 组件 4/6：MNN 模型组件 · llm.mnn.weight
模型目录 456M → 1.0G → 1.6G → 2.2G → 2.6G
下载完成 → 已下载并导入：Qwen3.5-4B 低拒答版 · MNN → 已安装 · 2.22 GB
```

**这证明 §2 描述的"推荐页下载 + 组件化 + 断点续传"是真能用的**，
之前几次失败只是 **ModelScope 服务端 HTTP 503**（R245/R247 见过，
R254 探测设备侧 API 恢复后一次成功）。

### 4B 加载成功

```
已就绪 · MNN 高速引擎
已加载：Qwen3.5-4B 低拒答版 · MNN。安全基线和正确性校准通过，可直接聊天
预填充 70.7 token/s · 输出 10.8 token/s
```

### 但 4B **仍然产不出 Agent 协议信封**

真机跑 `list all files please`：

```
MCA-SEND: model choices resolved after 8ms, choices=2
MCA-CLOCK: agent wall clock first call: value=1794542065907 kind=wall
→ 已停止：模型往返 2 次 / 调用 0 次工具。原因：模型返回的格式无法识别
  [0 步]
  上下文 KV 未命中 · plain_role_header_after_visible_text
```

**`plain_role_header_after_visible_text`** 是新增的诊断值——模型输出了"可见文本 + 角色头"，
而不是 PROMPTED_V1 要求的**恰好一个完整 JSON 对象**。

### 因此"工具调用闭环"的结论（有 0.8B / 4B 两级实证）

| 模型规模 | 结果 |
| --- | --- |
| 0.8B | ❌ |
| 4B | ❌ |
| 9B | 未完成（下载卡住） |
| 云端 | 未配置（无凭据） |

**本地 4B 及以下都不足以稳定产出协议信封。**
要么 9B（未验证），要么云端模型。

**这印证了 §5.1 的判断**：放松协议不是解法（那会让"工具是否真执行"不可判定），
换更强模型才是。

## 7. DSH 子系统（`core:dsh-*`，7 个模块）

`dsh-contract` / `dsh-runtime` / `dsh-platform` / `dsh-android-actions` / **`dsh-a11y`** /
**`dsh-vscreen`** / `dsh-browser` / `dsh-maintenance` + `api:dsh-gateway` + `feature:dsh-workspace`

| 能力 | 实现 |
| --- | --- |
| **无障碍服务** | `DshA11yService`（显示名「DeepSeek Harness 屏幕助手」）—— 本会话已真机启用 |
| **虚拟屏** | `AndroidDshVscreenDisplayPort`（`VirtualDisplay`）+ `tap` / `swipe` + 帧持久化 + **特权探测（root / 外部特权服务双通道）** |
| **浏览器** | `core:dsh-browser` |
| 设备动作 | 通知、悬浮窗、剪贴板、使用统计、设置写入、root/外部特权服务 shell |
| 网关 | `api:dsh-gateway` |

**虚拟屏是实现存在的**（R53 的记录正确），只是**Agent 侧还没接**（R235/R237 的记录也正确）——
两者不矛盾，是不同层。

## 8. 其他工程能力

| 能力 | 实现 |
| --- | --- |
| 设备画像 | `core:deviceprofile`（按机型选最快后端） |
| 调优 | `core:tuning` + `TuningProbeWorkerService` + `AgentTuningOperations` |
| 基准测试 | `core:benchmark` + `benchmark` 模块 |
| 顾问 | `core:advisor`（给建议） |
| 模型库 | `core:modelstore`（清单/元数据/校验） |
| 遥测 | `core:telemetry` |
| 设计系统 | `core:designsystem` |
| 视频工作区 | `feature:video-workspace` |
| 预设管理 | `AppTab.PRESETS` + `GenerationPresetManagerSection` |

## 9. 结论：MCA 的真实定位

**MCA 不是"聊天 App 附带 Agent"，而是一个端侧多模态 AI 平台：**

```
模型层   5 个推理后端 × 4 类模型格式 × 断点续传下载 × 设备自适应推荐
能力层   聊天 · Agent（工具/审批/沙箱）· 生图 · 生视频 · 翻译 · 知识库 · 记忆 · 语音
接入层   本地 API（OpenAI 兼容，含生图/生视频端点）· MCP · CLI
设备层   无障碍读屏/操作 · 虚拟屏（待特权）· 浏览器 · 通知/剪贴板/设置
工程层   设备画像 · 调优 · 基准 · 顾问 · 遥测 · 设计系统
```

**与两个同类产品相比，MCA 在"广度"上明显更宽**：
- 同类产品 A 强在 Agent 执行体验（后台隐形屏、技能沉淀），但**不做生图/生视频/翻译**；
- 同类产品 B 强在本地 AI 平台（多引擎、角色卡、生图），但**Agent 侧只到"GUI 智能体（测试）"**；
- **MCA 两者都做，且生图/生视频的模型规格更高**（SDXL/QwenImage/Wan2.2 vs 同类产品 B 的 SD1.5）。

**此前我的判断偏差**：我把"MCA 缺同类产品 A 的两个 Agent 特性"误读成"MCA 能力不足"，
而实际上**MCA 的能力面更宽，只是在两个具体的 Agent 体验点上有缺口**。

## 9.5 与同类产品 A / B 的差异（A＝手机 Agent，B＝本地 AI 平台）

### MCA 有、它们没有或不及的

| 能力 | MCA | 同类产品 A | 同类产品 B |
| --- | --- | --- | --- |
| **5 个推理后端**（含 2 条高通 NPU 路径） | ✅ | 未提 | ✅ 4 种（llama.cpp/MNN/LiteRT/GenieX） |
| **本地 API 含生图/生视频端点** | ✅ | ❌ | 仅 chat 兼容 |
| **SDXL / QwenImage** | ✅ | ❌ | SD1.5 / Anything V5 |
| **Wan2.2 TI2V-5B 视频生成** | ✅ | ❌ | ❌ |
| **工具审批 + 参数绑定授权** | ✅ | 只有 Ask/Autonomous 两档 | 未提 |
| **journal 重放（进程重启恢复）** | ✅ | 未提 | 未提 |
| **虚拟屏（VirtualDisplay）实现** | ✅（DSH 侧） | ✅（核心特性） | ❌ |
| **Linux 沙箱 terminal.exec** | ✅ | ✅ | ❌ |
| 多语言 UI | ✅ | ✅ 10 种 | ✅ 7 种 |

### 它们有、MCA 没有的（真实缺口）

| 缺口 | 对象 | 影响 | 性质 |
| --- | --- | --- | --- |
| **后台隐形屏接给 Agent** | 同类产品 A | Agent 无法"边用手机边干活" | 接线（底层已有） |
| **技能自动沉淀** | 同类产品 A | 完成任务不能变成可复用技能 | 功能缺失 |
| **本地 TTS** | 同类产品 B | 只能听用户说，不能读给用户听 | 功能缺失 |
| **角色卡**（Tavern 角色卡 PNG/JSON/CHARX + 世界书） | 同类产品 B | 无角色扮演生态 | 功能缺失 |
| **模型在线搜索**（GGUF 关键词搜索 + 多源） | 同类产品 B | MCA 只有"推荐/广场"，不能按名搜 | 功能差异 |
| **Agent 图像通道** | 两者 | 截图只能变 base64 文本 | 契约演进 |
| 浏览器内唤起 Agent | 同类产品 A | 无页内唤起 | 产品形态差异（可能不需要） |

### 一句话总结

**MCA 在"平台能力"上最宽（模型后端、生成能力、API 端点、工程设施），
在两个具体的 Agent 交互体验上不如同类产品 A（后台隐形屏、技能沉淀），
在"角色生态 + TTS + 模型搜索"上不如同类产品 B。**

**此前的偏差**：我把 2 个 Agent 体验缺口误读成"MCA 能力不足"。

## 10. 两个刚查清的点 + 仍未验证的部分

### 已查清

| 项 | 结论 |
| --- | --- |
| **`feature:agent` 是什么** | **Agent 的调参/硬件诊断页**：`AgentScreen.kt` + `AgentAdvancedParams` + `AgentTuningCards` + `AgentDebugAndHardwareCards`。**不是任务页** —— 这进一步证实"Agent 任务只在聊天页"（§5） |
| **TTS / 朗读** | `grep 'TextToSpeech|ttsEnabled|tts'` **没有命中** —— **MCA 目前只有语音输入（系统 STT），没有本地 TTS**。这是与同类产品 B 的一个真实差距（同类产品明确有"离线识别与合成"） |

### 仍然未验证（诚实标注）

| 项 | 状态 |
| --- | --- |
| 生图 / 生视频在本机是否真能跑 | 未验证（需要下载模型 + 真机运行；本轮下载被 ModelScope 503 挡住） |
| `core:advisor` 的具体能力 | 只找到模块名，未读实现 |
| `core:telemetry` 上报范围 | 未读 |
| 9B / 4B / Qwen3-VL 模型的实际可用性 | 未验证（下载未成功） |
| 虚拟屏 8 个动作的说法 | **已证伪**：实际只有 `tap` / `swipe`（R235 核实） |
| 虚拟屏是 DSH 侧能力 | 已确认：`app/.../agent` 下 `grep vscreen` 无命中 |
