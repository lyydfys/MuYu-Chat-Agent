# Agent 视觉通道：为什么它不是"加个字段"，以及正确的最小设计

> **⚠️ 状态（2026-11-14 更新）：云端路线已实现并真机验证，本文的"最小设计"被一个小得多的
> 方案取代。** 实际落地的不是 `AgentArtifact` 引用，而是"工具输出内联图 → 模型请求附件"
> 的桥（`app/.../agent/inference/AgentToolOutputImageExtraction.kt`），并同时修掉了三处
> 让图片到不了模型的缺陷（8 KB 内联上限、契约 `attachments` 无写入方、
> 云端 wire 写死 `multimodal = false`）。
> 真机双向对照：浅色→`light`、深色→`Dark`。详见 `CAPABILITY_EVIDENCE_TABLE.md` §5.2。
> 本文保留作为**设计推理记录**：它解释了为什么"只加一个字段"不够，以及 artifact 路线
> 在未来需要"持久化图片供多次引用"时仍然是正确的升级方向。

> 2026-11-13 Round 211。本轮评估「给 `AgentModelRequest` 加图片通道」的可行性，
> 结论是**这是一项契约演进，不是局部修补**，因此不在此轮实施。本文记录评估与最小设计。

## 1. 现状（已核实）

```kotlin
data class AgentModelRequest(attempt, binding, systemPrompt, messages,
    maxOutputTokens, samplingJson, callOrdinal, tools)      // 无图片字段
data class AgentModelMessage(messageId, role, content: String, kind, callId, toolName)
                                                             // content 是纯 String
```

`AgentModelRequest` 的 `init` 里有 5 条 `require` 不变量（非空 messages、正数 tokens、
非负 ordinal、工具数量上限、工具 key 唯一）。

**所以它不是"随手加个字段"的 DTO**：它承担了运行时的配对与预算不变量。

## 2. 为什么不能只加一个字段

需要同时改的地方（已枚举）：

| 面 | 内容 |
| --- | --- |
| **生产实现 5 个** | `AgentCloudModelAdapter`、`McaAgentLocalModelAdapter`、`AgentRoutingModelPort`、`WorkflowExternalNodeAdapters`、`AgentRuntimeAssembly` |
| **测试夹具 10+** | `AgentRuntimeFixtures`、`AgentRoutingModelPortTest`、`AgentRuntimeFaultInjectionTest`（3 处）、`AgentPromptedLoopCoordinatorTest`、`WorkflowModelNodeTest`、`AgentRunToolCatalogProviderTest`、`AgentCloudRecordConfigTest` |
| **序列化** | `AgentModelPort.conversationalMessages`（SYSTEM 回显剥离）、`AgentInferenceSupport` 的 transcript 拼装 |
| **hash / token 估算** | `bindingFingerprint`、prompt 预算估算都要把图片算进去，否则缓存键与预算都会失真 |

## 3. 三个必须先回答的设计问题

1. **图片挂在哪条消息？** 用户的原始提问（`role=USER`）还是工具结果（`screenshot`）？
   `screenshot` 是**工具结果**，而工具结果的通道是 `content: String` —— 天然是文本。
   要挂图，要么给工具结果加附件通道，要么把图提升为独立消息。
2. **与 prompted 协议的关系。** `PROMPTED_V1` 的信封是纯文本 JSON。图片要么走 base64 内联
   （撑爆预算，见下），要么走独立的附件通道（协议要演进）。
3. **本地 runtime 真的能吃图吗？** `visual.mnn` 是投影文件，但 `McaAgentLocalModelAdapter`
   是否调用多模态推理入口，本轮**未核实**（R209 只核实了契约无通道，没核实引擎侧能力）。

## 4. 预算约束是这条通道的硬限制

现有事实：`screenshot` 产出的 data URL 约 **8000 字符**，而工具结果预算上限是
**16 KiB**（`AgentContract.MAX_TOOL_RESULT_*`）。所以：

- **内联 base64 不可行**：一张图就吃掉一半预算，还会挤掉真正有用的文本；
- 正确形态是**附件引用**（图片存 artifact / 文件，消息里只带引用），
  模型适配器在需要时自行加载。

这与项目既有的 `AgentArtifact` 机制天然契合 —— 图片本就应该是一个 artifact。

## 5. 因此的最小可行设计

```
1. 图片先落成 AgentArtifact（已有机制，有 commit 语义）
2. AgentModelMessage 增加 `attachments: List<AgentAttachmentRef> = emptyList()`
   —— 只带引用，不带内容
3. 各 adapter 按自己能力决定：能读图的把引用解析成像素，不能读图的忽略引用并在
   工具结果里说明"该模型不支持图片"
4. 预算：引用不计入 16 KiB 文本预算（它们是 id，不是内容）
5. hash：把附件 id 与顺序纳入 bindingFingerprint，避免不同图片命中同一缓存
```

## 6. 为什么不在此轮做

| 理由 | 说明 |
| --- | --- |
| 影响 5 个生产适配器 + 10+ 夹具 | 高风险区，且难以逐步验证 |
| 无法真机验证 | "加载模型"的 UI 障碍挡住（DELIVERY §D1） |
| 还有未核实的假设 | 本地 runtime 是否真能吃图，本轮没查（不应该在没查清前改契约） |
| 与 R209 的教训一致 | 先确认下游能接收，再动上层判定 |

## 6.5 第 1 步已核实（本轮）：本地 adapter **没有任何图片代码**

```bash
grep -E 'image|Image|vision|Vision|multimodal|mllm' McaAgentLocalModelAdapter.kt
→ 无命中
```

**三条链路都不存在**：

| 层 | 状态 |
| --- | --- |
| 本地模型文件（`visual.mnn` / `visual.mnn.weight`） | ✅ 已下载 |
| Agent 模型契约（`AgentModelRequest` / `AgentModelMessage`） | ❌ 无图片通道 |
| **本地 adapter（`McaAgentLocalModelAdapter`）** | ❌ **无任何图片/多模态代码** |

所以 R206 的判断（"本地视觉能力在 Agent 路径不可用"）**方向是对的**，只是当时的修法
（"判定漏了一条路径"）**错了**——真实情况不是"判定漏了"，而是**整条链路都不存在**：
判定、契约、适配器三层都要新建。

**这也说明 R207 的接线为什么危险**：它打开了判定（最上面那层），而下面两层是空的，
于是唯一效果是让本地模型收到 8000 字符的 base64 文本。

## 6.6 第 2 步已核实（Round 212）：`AgentArtifact` **天然能承载图片**

`AgentArtifact`（`AgentInvocationTypes.kt:150`）的字段：

```kotlin
data class AgentArtifact(
    artifactId, taskId, invocationId,
    relativePath: String,      // 工作区相对路径，图片可以落盘
    mediaType: String,         // ← 可以带 image/png
    sizeBytes: Long,
    sha256: String,            // 完整性
    commitState: AgentArtifactCommitState,   // PREPARING/COMMITTED/FAILED/UNKNOWN
    createdAtMillis, schemaVersion
)
```

| 前提 | 核实结果 |
| --- | --- |
| 能表达图片类型 | ✅ `mediaType = "image/png"` |
| 能落盘（不塞进消息） | ✅ `relativePath` 是任务相对路径 |
| 有完整性校验 | ✅ `sha256` |
| 有提交语义 | ✅ `commitState` |
| **大小够不够** | ✅ **上限 32 KB**（`AgentToolSpecs.MAX_ARTIFACT_CONTENT_BYTES`），而截图 data URL 是 **8 000 字符**（≈6 KB PNG）——**装得下** |

**所以图片通道不需要新建存储机制**：截图先作为 `AgentArtifact`（`image/png`）提交，
消息里只带引用即可。`attachments` 那一层只是"消息 → artifactId"的轻量关联。

### 缺口收敛为**一层**

| 层 | 状态 |
| --- | --- |
| 图片存储（artifact） | ✅ 现成，够用 |
| 预算约束 | ✅ 引用是 id，不占 16 KiB 文本预算 |
| 完整性 / 提交 | ✅ 现成 |
| **适配器读图** | ❌ **唯一需要新建的一层**（`McaAgentLocalModelAdapter` 无任何图片代码） |

**结论：这条通道的成本比我最初估计的低得多**——不是"三层全建"，而是
"契约加一个引用字段 + 适配器加一个读图分支"，存储与完整性沿用既有 artifact 机制。

## 6.7 第 3 步核实（Round 212）：`screenshot` **目前不产出 artifact**

```bash
grep -E 'artifact|Artifact' AndroidAgentScreenPort.kt
→ 无命中
```

`screenshot` 现在只返回「文本 + data URL」。它有两条路可选，但**都不通**：

| 路径 | 现状 |
| --- | --- |
| 内联 base64 进 `content` | 存在（约 8000 字符），但**吃掉一半 16 KiB 预算**，且本地模型看不见 |
| 落成 artifact | **没有任何代码**——`screenshot` 从不提交 artifact |

而 artifact 提交机制本身是**现成的**（`AgentArtifactCommitEntity`、`artifact.committed` 事件、
`ChatAgentArtifactUi` 都能用）。

### 所以这条通道的真实成本（三步全部核实后）

| 步骤 | 需要做什么 | 性质 |
| --- | --- | --- |
| 1 | `screenshot` 把 PNG 落成 `AgentArtifact(image/png)`（≤32 KB 上限够用） | **新增一条落盘路径**（复用既有 artifact 机制） |
| 2 | `AgentModelMessage` 加 `attachments: List<AgentAttachmentRef>`（只带 id） | **契约加一个可选字段**（带默认值，夹具零改动） |
| 3 | `McaAgentLocalModelAdapter` 读图并送多模态推理 | **唯一真正需要新能力的一层** |

**比 R211 估计的更具体了**：不是"三层全建"，而是
**"screenshot 落盘 + 契约加引用 + 适配器读图"**，其中第 1、2 步都复用既有机制，
只有第 3 步需要真正的新能力（而且要确认本地 runtime 有可用的多模态入口）。

**仍然不做**的理由不变：第 3 步无法在本机验证（模型加载被 UI 障碍挡住），
在验证不了的前提下动契约与适配器不符合本项目纪律。

## 7. 若要做，建议的顺序

1. ~~核实 `McaAgentLocalModelAdapter` 是否有可用的多模态推理入口~~ —— **已核实：没有，需新建**；
2. 确认 `AgentArtifact` 能否承载图片（有没有类型/大小限制）；
3. 再动 `AgentModelMessage` 的 `attachments`；
4. 逐个适配器适配，每步都能单独跑测试。
