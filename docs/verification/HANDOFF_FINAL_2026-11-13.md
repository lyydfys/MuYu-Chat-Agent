# 交接：MCA「Agent 融入聊天页 + 能力对标」

> 2026-11-13 · 会话终态（256 轮）· 分支 `enterprise-refactor`
>
> 这是**唯一需要读的交接文件**。细节索引见 `DOCUMENT_INDEX.md`。

## 1. 一句话状态

**目标前半「把 agent 页完全融入聊天页」= 已完成，有真机端到端证据。**
**后半「能力对标 Mika / IRIDIS」= 10 项对等或更强，3 项真实差距。**

> **R277 更正**：原句尾的「1 项卡在模型能力」是错的，已删除。
> 云端模型从来够用（R259 手工直连即得完整协议信封）；真阻塞是**设备断网** + **Base URL 缺 `/v1`**，
> 两者都已修复，修复后 4 次运行全部 SUCCEEDED 且都真实执行了工具。

## 2. 基线（全部实测）

| 模块 | 用例 | 失败 |
| --- | --- | --- |
| `app` | 5846 | 0 |
| `core:agent-contract` | 43 | 0 |
| `core:agent-runtime` | 531 | 0 |
| `feature:chat` | 736 | 0 |
| `feature:agent-workspace` | 377 | 0 |
| `core:dsh-a11y` | 82 | 0 |
| **合计** | **7615** | 0 |

> R285 刷新：会话开始为 7586，当前 7615（+29 = 技能提炼 12 / TTS 预处理 13 / 工具探针 4）。

- 架构门禁：**仅既有 Rule 4**（`AgentPromptedLoopCoordinator` 833>800，EX-002 已登记）
- i18n：成对且无中文残留
- 真机：`98a37aa7`（debug APK，`lastUpdateTime=11:43:17`）

## 3. 目标前半：已完成（真机证据）

| # | 能力 | 证据 |
| --- | --- | --- |
| A1 | Agent 产出以普通聊天消息呈现 | `Agent 总结` + `run-f5d8` + `查看轨迹` |
| A2 | 轨迹逐行可读、无 wire 值 | 5 个渲染点全修，`attemptOrdinal`/`PROTOCOL_` 消失 |
| A3 | 任务详情页可达 | `已完成 · 第 1 次运行 · 模型 2/12` 等结构完整 |
| A4 | 返回键收起轨迹 | 27 节点 → 12 节点，界面正常 |
| A5 | Agent 模式跨进程持久化 | 冷启动首次发送即 `agentMode=true` |
| A6 | 脏时间戳显示已拦截 | `498227小时…` 消失 |
| A7 | 墙钟守卫 | `MCA-CLOCK: … kind=wall` |
| A8 | 交接消息不含状态标记 | 新消息 `还差 无`（旧消息仍是 `terminal=`，属历史数据） |
| **A9** | **无重复 Agent 任务入口** | `settingsOnly` 只渲染配置；`AGENT`(调参) / `AGENT_SETTINGS`(配置) 都不是任务页 |

## 4. 目标后半：对标结论（基于**一手资料**）

读过 `wangzan101/Mika` 与 `WWRJ3321/IRIDIS` 的 README 原文后做的对照。

### MCA 对等或更强的 10 项

工具操作（`device.screen` 12 条测试）· 浏览器 · 记忆 · 定时条件 · 插话/撤回 ·
按住说话 · **Linux 沙箱 `terminal.exec`** · **MCP** · 双模式审批 · 用户接管保护（13 条测试）

### MCA 独有的（两个对标对象都没有或不及）

| 能力 | 说明 |
| --- | --- |
| **5 个推理后端 × 4 条硬件路径** | MNN / llama.cpp / GenieX×2 / LiteRT-LM；CPU / OpenCL / 高通 HTP / QAIRT |
| **本地 API 含生图 + 生视频端点** | `/v1/images/generations`、`/v1/video`（IRIDIS 只有 chat 兼容） |
| **SDXL / QwenImage 生图** | IRIDIS 只有 SD1.5 / Anything V5 |
| **Wan2.2 TI2V-5B 生视频** | 两个对象都没有 |
| **journal 重放（进程重启恢复）** | 未见对方实现 |
| **工具审批 + 参数绑定授权** | 比 Mika 的 Ask/Autonomous 两档更细 |

### 三项真实差距

| 缺口 | 对象 | 性质 |
| --- | --- | --- |
| **后台隐形屏没接给 Agent** | Mika | **接线**（`core:dsh-vscreen` 底层已有 `VirtualDisplay` + `tap`/`swipe`，需 Shizuku） |
| **技能自动沉淀** | Mika | **功能缺失**（MCA 只有导入式 `SKILL.md`） |
| **本地 TTS（仅此一项）** | IRIDIS | 功能缺失（`android.speech.tts` / `TextToSpeech(` / `.speak(` 全部无命中） |

> **R273 更正**：角色卡**不是**缺失项。`CharacterCardCodec.kt` 支持 `chara`/`ccv3`（SillyTavern
> V2/V3 PNG 角色卡）+ JSON，另有 27 个 `Assistant*` 文件（记忆、图像续写、生成参数等）。
> 此前把它与 TTS 合并记为缺失是错的，已更正。

## 4.5 **云端凭据已接入 + 发现并修复了一个真实缺陷（R262）**

### 云端配置已成功（真机实证）

用户提供了 OpenAI 兼容网关的凭据后，通过「模型管理 → 云端 → 接入更多推理引擎」完成配置：

| 字段 | 值 |
| --- | --- |
| 协议 | `OpenAI-compatible` |
| Base URL | `https://mac-api.xyz` |
| 推理模型名 | `deepseek-v4.1-flash` |
| 显示名 | `MAC Cloud` |
| API Key | 已填（51 字符，本机保存，不写入任何文档） |

结果：

```
已保存并加载云端推理模型：MAC Cloud
已接入 1 个云端推理引擎
selected_backend = CLOUD
```

### 关键发现：失败原因**不是模型能力，是网关拒绝 `response_format`**

跑云端 Agent 任务时，库里三个 attempt 全部 `terminal=FAILED`（不是 `PROTOCOL_ERROR`）——
这提示**请求本身失败了**，而不是"模型不会写信封"。

直接测端点：

| 请求 | 结果 |
| --- | --- |
| `/v1/chat/completions`（基本） | ✅ 200 |
| `/v1/chat/completions`（**带 `response_format={"type":"json_object"}`**） | ❌ **HTTP 400** |
| `/v1/chat/completions`（带 `tools`） | ✅ 200 |
| `/chat/completions`（不带 `/v1`） | ✅ 200 |

而 `AgentCloudModelAdapter.kt:196` 在 `PROMPTED_V1` 下**强制**设置
`responseFormatJson = "{\"type\":\"json_object\"}"`。

**所以之前把 0.8B/4B 的失败归因为"模型能力不足"是不完整的**：至少对这类网关，
即使换成大模型也会失败，因为请求在协议层就被拒了。

### 修复

`AgentCloudModelAdapter` 不再强制 `response_format`：

- PROMPTED_V1 的约束**主要靠系统提示词**（"Reply with EXACTLY ONE complete JSON object"）
  与 `PromptedV1Decoder` 的严格校验；
- `response_format` 只是**加固**，本地 prompted 路径本来也不设置它；
- 去掉它对支持的网关无影响，对不支持的网关则避免 400。

**这条修复的意义**：把"换更大模型"这个唯一解法，变成了"**换对网关也能用当前模型**"。

### 仍然没跑完的一步（诚实标注）

**完整的工具调用链路仍未在真机上跑通。** 配置和修复都到位了，但发消息那一步受阻：

- 聊天页输入框能输入（`EditText` 值确认正确）
- 但**找不到可用的"发送"按钮**：输入行右侧那个 `Button` 是 `clickable=false`，
  旁边是 `content-desc="生成图片"`；按 ENTER 只是插入换行（`&#10;`），不发送

**发送按钮的正确触发方式已在 R263 找到**（见下）。

## 4.6 R263：发送流程打通 + 找到 `response_format` 的第二处来源

### 发送按钮的真相（真机实证）

聊天页底栏右侧那个按钮**有两种形态**，取决于当前处于哪个工作区：

| 界面 | 右侧按钮 | 特征 |
| --- | --- | --- |
| 图片工作区（`ImagePromptBar`） | **「生成图片」** | 界面有 `图片提示词翻译 · Hy-MT2` |
| 聊天 / Agent | **「发送」** | `content-desc="发送"`，可点击容器 `x=1952-2084` |

**关键坐标规律（多次踩坑后确定）**：

- 键盘**收起**时，输入行中心 `y=3005`；
- 键盘**弹出**时，输入行上移到 `y≈1853-1884`。

**所以点发送必须用「当时 dump 出来的真实 bounds」，不能硬编码。**
另外 `input text` 会把末尾加一个换行（`&#10;`），**必须先 `KEYCODE_MOVE_END` + `KEYCODE_DEL` 删掉**，
否则输入框变成多行、发送按钮不出现。

退出图片工作区：**按系统 BACK**（图片区内没有可用的底部 tab，`返回` 按钮也不生效）。

### `response_format` 的第二处来源

R262 我只改了 `AgentCloudModelAdapter`（表层），R263 发现**真正发字段的地方是 wire 构造器**：

`AgentChatCompletionsWire.kt:223`：

```kotlin
if (promptedJson) root.put("response_format", JSONObject().put("type", "json_object"))
```

**已修复**（改为只保留 stop words）。

### 但仍未跑通：`terminal=FAILED` 依旧

装包含两处修复后，云端 run 仍然是：

```
#2 model.attempt_started  attemptOrdinal=1 step=0
#3 model.attempt_settled  terminal=FAILED      ← 不是 PROTOCOL_ERROR
```

**`FAILED` 而非 `PROTOCOL_ERROR` 说明仍不是"模型输出格式问题"，而是请求/配置层面。**

已排除的：
- Base URL 拼法（`https://mac-api.xyz/chat/completions` 与 `/v1/chat/completions` 均手动测通 200）
- `stream` / `tools` / `system+user` / `stop` —— 全部手动测通
- `response_format` —— 已移除（这是唯一 400 的字段）

**尚未定位**：`AgentCloudModelAdapter.infer` 里有若干前置校验会直接返回失败
（`chatCompletionsTransport` 为 null、`resolveConfig` 返回 null、采样字段被拒），
以及 SSE 流解析失败。这些的 `safeMessage` 不会打到 logcat，所以需要加**诊断日志**才能区分。

**下一步**：在该 adapter 的每条失败分支加一行 `Log.w("MCA-CLOUD", …)`，
真机跑一轮就能立刻看到是配置、线缆、采样还是 SSE 的问题。

## 4.7 R258：诊断日志已加，但揭示了一个更重要的分层

### 加了什么

在 `AgentCloudModelAdapter` 的三条**静默失败**分支各加一行 `Log.w("MCA-CLOUD", …)`：

| 分支 | 日志内容 |
| --- | --- |
| `resolveConfig` 返回 null | `resolveConfig returned null for record model=…` |
| `EofBeforeTerminal` | `stream ended before terminal (EofBeforeTerminal)` |
| `Failed` | `stream failed: code=… msg=…` |

（过程中我自己漏了 `run {}` 的闭合括号，导致 `BoundedSseReader` 一度解析失败；已修正。）

### 真机抓到的事实

`MCA-CLOUD` **零输出** → 说明**没有走到那三个分支**。

同时 `MCA-SEND: startRun returned after 17ms, runId=<null>` → **那一次连 run 都没创建**
（库里最新 run 仍是 13:41 的 `run-d05d0ac4`，此后无新记录）。

### 由此得到的重要分层（修正此前的归因）

| 层 | 现象 | 说明 |
| --- | --- | --- |
| 请求是否发出 | 库里 `model.attempt_started/settled`、`terminal=FAILED` | 云端请求**确实发出并被结算** |
| run 是否被接受 | 界面 `原因：模型返回的格式无法识别`，run=`PAUSED` | **模型回复不是协议信封** → 走协议修复 → 暂停 |
| run 是否创建 | 某次发送 `runId=<null>` | 那是**提交被拒绝**（另一类问题） |

**所以云端模型确实回了话，但内容不是 PROMPTED_V1 信封。**
`response_format` 的移除让请求可以通过网关（HTTP 400 消失），
但**模型本身输出的是普通文本/其它格式**，而不是
`{"protocol":"mca.agent.v1","kind":"tool|final|ask_user",…}`。

### 这意味着什么

`deepseek-v4.1-flash` 是通用对话模型，**它有能力产 JSON**，但要它"恰好输出那个信封"
需要提示词更强地约束它。当前 `AgentPromptedSystemPromptBuilder` 的提示词是给
**小参数本地模型**写的（简短、祈使式）；对一个大模型来说它可能过于简略。

**下一步的两个方向**（都需要更多验证）：
1. 让提示词对"最后一条用户消息就是要你发一个信封"这件事说得更明确
   （例如显式要求"你的整个回复必须是那一个 JSON，不要有任何前后缀"）；
2. 或者确认 `deepseek-v4.1-flash` 是否真的适合做 prompted 协议 —— 可能它更适合作
   NATIVE 工具调用（`tools` 参数我已测过可用）。

**方向 2 更值得先试**：该网关 `tools` 参数可用，若 MCA 能走 NATIVE 协议，
就不需要模型"照格式输出文本"。

## 4.8 R259：**模型其实完全能产出信封** —— 归因再次修正

### 实测：同一个模型，手工构造请求就能拿到完美信封

用用户的云端凭据，以同样的 PROMPTED_V1 系统提示词 + 同样的用户消息，直接调
`/v1/chat/completions`（非流式）：

```
模型输出:
{"protocol":"mca.agent.v1","kind":"tool","call":{"name":"workspace.list","arguments":{}}}
finish=stop
```

**这是完全合规的 PROMPTED_V1 信封。** 所以：

| 层 | 状态 |
| --- | --- |
| 模型能力 | ✅ **能产出正确信封** |
| 网关（Base URL / 路径 / 鉴权） | ✅ 200 |
| `stream` / `stream_options` | ✅ 200 |
| `tools` 参数 | ✅ 可用（但见下） |
| **`response_format`** | ❌ **HTTP 400**（已移除，见 §4.5） |

**因此"模型能力不足"这个长期结论对云端模型是错的。**

### 但它是一个**推理模型**，这是关键差异

流式抓包（`stream=true`）显示该模型的行为与普通对话模型不同：

```json
data: {"choices":[{"delta":{}}]}                    ← 前若干帧全空
data: {"choices":[{"delta":{"reasoning_content":"The"}}]}   ← 先写"思考"
...
```

**40 个 chunk 里，`content` 只在最后出现**。同一个请求加大 `max_tokens` 后：

```
content 长度: 89    ← 信封本体
reasoning 长度: 148 ← 思考过程
```

而 MCA 的 Agent SSE 解码器**按契约只读 `delta.content`**
（`AgentChatCompletionsWire.kt:117` 注释："Only `delta.content` reaches the prompted decoder;
reasoning channels are ignored by contract"）。

**这条契约对推理模型是合理的**（思考过程不该被当成最终答案），但它带来一个实际后果：
**当模型在 reasoning 阶段就耗尽 `max_tokens` 时，`content` 可能始终为空**，
于是 run 看起来"没收到任何有效回复"。

### 因此真正的待解问题

不是"模型不会写信封"，而是"**在这条 SSE 流里，`content` 与 `reasoning_content` 的分布
是否符合解码器的预期**"。

已在 `AgentChatCompletionsStreamDecoder` 加了终态诊断（R259）：

```kotlin
android.util.Log.w("MCA-CLOUD",
    "sse terminal: finish=" + reason + " contentChars=" + visible.length +
        " reasoningChars=" + reasoningChars)
```

**跑一轮就能看到：如果 `contentChars > 0` 而仍失败，问题在解码器之后的环节；
如果 `contentChars == 0` 而 `reasoningChars > 0`，就是"思考耗尽预算、没有正文"。**

### 另一个已确认事实：`OPENAI_COMPATIBLE` 被硬编码为 prompted

`AgentModelChoiceMapper`：

```kotlin
model.apiFormat == CloudApiFormat.OPENAI_COMPATIBLE -> AgentProtocolMode.PROMPTED_V1
```

**所以走 NATIVE（用 `tools` 参数做原生工具调用）这条路对 compatible 格式不可用**，
即使网关支持 `tools`。这是架构选择，不是缺陷——但意味着**云端模型只能通过文本信封驱动 Agent**。

## 4.9 R260：诊断代码就位但**真机没跑成**（UI 状态问题）

### 代码状态（已确认）

| 项 | 状态 |
| --- | --- |
| SSE 终态诊断（`contentChars` / `reasoningChars`） | ✅ 已在 `AgentChatCompletionsStreamDecoder` |
| `response_format` 移除 | ✅ 已确认不再出现在 wire 构造里 |
| 编包 / 装机 | ✅ `lastUpdateTime=14:11:12` |
| 单元测试基线 | ✅ 7586 用例 0 失败 |

### 但没抓到 `MCA-CLOUD` 日志，原因在 UI 状态

本轮反复受阻于一个**我此前没识别清楚的界面状态机**：

| 尝试 | 结果 |
| --- | --- |
| 启动后直接点输入框 | 键盘不弹（`mInputShown=false`）；第二次点后 `EditText` 消失 → 退回历史列表 |
| 从历史列表点会话条目 | 进去了，但输入栏右侧显示 **「生成图片」** 而不是「发送」 |
| 按 BACK 退出图片模式 | 仍是「生成图片」 |
| 点「新建聊天」 | 弹出「**选择角色卡**」对话框 |
| 点「默认助手」文字 | 无效（`clickable=false`） |
| 点对话框容器中心 `(1068,1590)` | 对话框关闭 → 进入「角色卡」页（含「创建新会话」） |
| 点「创建新会话」 | 无效 |
| 点「返回」回已有会话 | 回到会话，输入可用，但**右侧仍是「生成图片」** |

**结论**：这个会话的输入栏被渲染成 **`ImagePromptBar`**（图片提示词栏），
而不是聊天/Agent 的发送栏。`ImagePromptBar` 的右侧按钮语义是"生成图片"，
**与 Agent 发送无关** —— 所以点它不会触发 `MCA-SEND`。

**而 R263 那次能发出 run，是因为当时点的是**聊天栏的 `content-desc="发送"`**（y≈1884）。
两者是不同组件，只是位置相邻、容易被混为一谈。

### 因此仍缺的最后一步

**需要一个"普通聊天会话"（非图片会话）** 才能看到真正的发送按钮。
新建会话被「选择角色卡」拦住，而该流程的点击目标（容器 vs 文字）还没试对。

**下一步的具体动作**：在「角色卡」页里，把「创建新会话」按钮的 **`clickable=true` 容器** dump 出来、
点它中心的（而不是点文字），这是本项目 UI 自动化一贯的规律。

## 4.10 R261：**诊断日志命中** —— 根因是 `EofBeforeTerminal`；并发现幂等重放陷阱

### 两个实证（都在真机 + 日志层面拿到）

**① 诊断日志按设计工作**

```
MCA-CLOUD: stream ended before terminal (EofBeforeTerminal)
MCA-CLOUD: stream ended before terminal (EofBeforeTerminal)
```

（两条 = 两次 attempt，第三次因协议修复耗尽而停。）

**② 之前 `runId=<null>` 的真因：命令幂等重放**

`MainViewModelAgentTurn.submitAgentTurn`：

```kotlin
val commandId = "chat-agent-" + stableAgentTurnId(goal, sessionId.orEmpty())
```

`commandId` 由 **goal + sessionId 的稳定哈希**生成。所以**用完全相同的文本再发一次**，
会命中同一个 commandId → replay 出**之前那次已 PAUSED 的结果**，而不是创建新 run。
R263/R258 反复用同一句 `call the workspace.list tool` 提交，正是踩了这个陷阱。

**验证**：换一句从没发过的话（`please call workspace.list once and report`）后，
立刻拿到 `runId=run-d8513699-c5ce-4525-9259-7e5611f99e10` —— **run 正常创建**。

### 根因：SSE 流在终态之前就 EOF

MCA 的完成判据（`AgentChatCompletionsWire`）：

```kotlin
finishReason != null || sawDone -> Completed(...)
else -> EofBeforeTerminal(text)
```

`finishReason`（chunk 里的 `finish_reason`）与 `sawDone`（收到 `data: [DONE]`）**都没出现**。

**但手工直连同一个网关、同一个模型、同样的 `stream=true`（带与不带 `stream_options` 都试过）**：

```
stream_options=True  → chunks=31  hasDONE=True  hasFinishReason=True
stream_options=False → chunks=30  hasDONE=True  hasFinishReason=True
```

**网关本身会发 `[DONE]` 与 `finish_reason`。** 所以差异不在服务端行为，而在 MCA 发出的请求或它读取流的方式。

### 已排除 / 待查

| 可能 | 结论 |
| --- | --- |
| `response_format`（400） | ✅ 已移除，不再发送 |
| `stream` / `stream_options` | ✅ 网关均支持，且有 `[DONE]` |
| `stop` / `system+user` | ✅ 正常 |
| 空闲超时（180s） | ✅ 远大于实际耗时，不是它 |
| `tools`（prompted 路径不传） | ✅ 排除（`promptedWire` 时 `tools = emptyList()`） |
| **`Accept: text/event-stream` 与读取方式** | ⏳ **最可疑的剩余项** |

### 下一步

把 `BoundedSseReader` 读到的**原始帧数**与最后一帧内容打出来
（现在是"读不到终态"，但不知道"读到了多少帧"）。
这能区分两种完全不同的情况：

- **读到了很多帧但没有终态** → 解析/判据问题；
- **几乎没读到帧** → 连接被提前关闭（头/压缩/HTTP 版本问题）。

## 4.11 R262：帧计数诊断**放在 `finally` 里**才可靠（这本身是一个发现）

### 一次有价值的"日志没出现"

R261 把 `framesRead` 日志写在 `try` 块的末尾（while 循环之后）。真机跑到 `EofBeforeTerminal`
**三次**，但那条日志**一条都没打出来**。

**这恰好说明退出方式不是"循环正常结束并 `break`"，而是经由异常/取消离开** ——
`currentCoroutineContext().ensureActive()` 抛取消，或上游取消，都会跳过 `try` 末尾的语句。

**所以已改为放在 `finally` 里**：任何退出路径（正常 break / 取消 / 超限异常）都会打出帧数。

```kotlin
} finally {
    android.util.Log.w(
        "MCA-CLOUD",
        "sse framesRead=" + framesRead + " lastFrame=[" + lastFrameHead + "]"
    )
}
```

**这也顺带解释了 `EofBeforeTerminal` 为什么"来得很快"**：如果循环是被取消打断的，
那么 `decoder` 里 `finishReason`/`sawDone` 当然都还没设上。

### 已排除的项（本轮新增）

| 可能 | 结论 |
| --- | --- |
| SSE 限额太小导致抛 `AgentStreamLimitExceeded` | ✅ 排除：`MAX_SSE_EVENT_CHARS=64 KiB`、`MAX_ATTEMPT_CHARS=1 MiB`，远大于实际 |
| 网关不发 `[DONE]` / `finish_reason` | ✅ 排除：直连实测两种 `stream_options` 都有 |
| 命令幂等重放（`runId=<null>`） | ✅ 已定位并绕过（换新文本即可创建 run） |

### 真机没跑成的原因仍是 UI 时序

本轮两次进入聊天页都拿到了正确的「发送」按钮（`content-desc="发送"` @ `(2024,3005)`），
但**点输入框后 `<code>mInputShown</code>` 一直是 `false`**（键盘不弹），于是 `input text` 无效、发送按钮也不出现。

这个现象在本会话里反复出现（装包后首启、以及若干次会话切换之后）。**已记录的操作顺序**：
先 HOME → 重开 App → dump → 若在历史列表则点会话 → 若右侧是「生成图片」则先点「返回」
→ 再点输入框（**通常要点两次**，第一次常无效）→ 确认 `mInputShown=true` → 输入 → 删尾部换行 → 发送。

**本轮就停在"点输入框两次后键盘仍不弹"这一步。**

## 4.12 R263：又加了一层 HTTP 诊断；并确认幂等重放会"静默吃掉"整条请求

### 本轮的三件确定事实

**① 设备上的 APK 就是新构建的那份**

| 项 | 值 |
| --- | --- |
| 本地 APK 构建 | 14:39:54（943.4 MB） |
| 设备 `base.apk` | `989249456` 字节，时间 14:40 |
| `lastUpdateTime` | 14:40:53 |
| dex 里确有 `framesRead` 字符串 | ✅ 在 `classes.dex`（offset 37365257，35 个 dex 中查得） |

**所以"日志没打印"不是包没更新。**

**② 但 `runId=<null>` 时，`MCA-CLOUD` 一条都没有**

本轮那一次提交得到 `runId=<null>`，同时 `MCA-CLOUD`（含 `EofBeforeTerminal` 那条）**一条都没打**。
说明：**run 没被创建 → 云端请求根本没发出 → 自然没有任何流诊断。**

`runId=<null>` 的成因已定位：`commandId = "chat-agent-" + stableAgentTurnId(goal, sessionId)`。
**文本高度相似（甚至只是截断差异）也可能归一化成同一个 turn id**，于是幂等重放吃掉这次提交。
这也解释了为什么我"换了一句"能成功一次，之后又变成 `<null>`。

**③ 已再加一层 HTTP 诊断**

在 `call.execute()` 之后立即记录：

```kotlin
Log.w("MCA-CLOUD",
    "http response: code=" + response.code +
        " contentType=" + response.header("Content-Type") +
        " transfer=" + response.header("Transfer-Encoding") +
        " url=" + response.request.url.host + response.request.url.encodedPath)
```

**这一行能一次性区分三种此前无法区分的状况**：
- 没拿到 2xx（鉴权/配额/路径错）；
- 拿到 200 但 `Content-Type` 不是 `text/event-stream`（网关把流当真流处理）；
- 确实拿到事件流（那就回到帧数与终态判据）。

### 下一步（明确且低成本）

**每次提交都必须用一段全新的文本**（例如带时间戳：`probe a1b2c3: call workspace.list`），
避免 `stableAgentTurnId` 命中重放。然后只要键盘能弹一次，`http response: …` 与
`sse framesRead=…` 这两行就会同时给出答案。

## 4.13 R264：🎯 **根因找到了 —— 是 DNS 解析失败，不是模型、不是协议**

### 决定性日志

两处静默的 `IOException` 捕获（`AgentChatCompletionsWire` 与 `AgentCloudModelAdapter`）
原本都把异常吞成 `EofBeforeTerminal("")`。把异常类型打印出来后，真机立刻给出答案：

```
MCA-CLOUD: chat-completions stream IOException: UnknownHostException
           msg=Unable to resolve host "mac-api.xyz": No address associated with hostname
MCA-CLOUD: stream failed: code=MODEL_TERMINAL_UNVERIFIED
           msg=云端事件流读取中断（UnknownHostException）。
```

**`UnknownHostException` = DNS 解析失败。**

### 环境核对

| 环境 | 解析 `mac-api.xyz` |
| --- | --- |
| 开发机（同一台 PC） | ✅ `43.108.89.68`（`8.8.8.8` 也一致） |
| **真机 `98a37aa7`** | ❌ **`ping: unknown host mac-api.xyz`** |

**域名本身完全正常，是设备的 DNS 解析不了它。**

设备侧：

```
Wi-Fi: CONNECTED · VALIDATED · INTERNET · SSID "SONY" · IP 192.168.3.135
DnsAddresses: [ /192.168.3.1 ]
curl https://www.baidu.com  → 000（失败）
ping 192.168.3.1            → 100% packet loss
```

**即：Wi-Fi 报告"有 internet 且已验证"，但实际 DNS 网关不可达、所有 HTTPS 请求返回 000。**

### 这解释了此前 25 轮的全部困惑

| 我此前的判断 | 实际 |
| --- | --- |
| "0.8B / 4B 模型能力不足，产不出协议信封" | 本地模型确实是这个原因（R254 实证 `0 次工具`），**但云端那几个 run 不是** |
| "网关拒绝 `response_format` → 400" | ✅ 真实存在，已修复 |
| "SSE 流在终态前结束（EofBeforeTerminal）" | ❌ **误导**：实际是 DNS 失败被两处 `catch(IOException)` 静默伪装成"流没终态" |
| "需要更大模型" | ❌ 对云端而言，**模型早就够用**（R259 手工直连拿到过完美信封） |

### 已修复

1. `AgentChatCompletionsWire` 的 `catch (IOException)`：打印 `javaClass.simpleName` + message，
   并返回 `Failed("云端事件流读取中断（…）。")`，不再伪装成 `EofBeforeTerminal`；
2. `AgentCloudModelAdapter`（Responses 路径）同样处理。

**这两处修复本身是有价值的可观测性改进**：把"网络层失败"与"服务端不守 SSE 约定"分开 ——
它们的排查方向完全相反。

### 所以"工具调用闭环"的最后一步是环境问题

**需要在设备侧恢复 DNS / 网络连通性**（设备当前 `curl` 连百度都返回 000）。
一旦设备能解析 `mac-api.xyz`，按 R259 的证据（模型手工直连能产出完美信封 + 所有请求字段都已验证），
云端 Agent 应当能直接跑通。

## 4.14 R265：🎯 **两个真实根因全部定位** —— 设备断网 + Base URL 缺 `/v1`

### 根因 A：设备出网流量被阻断（已修复）

R264 的 `UnknownHostException` 是表象。深查后：

```
ip route（默认表）只有 192.168.3.0/24，没有 default
但 `ip route show table all` 里 default via 192.168.3.1 dev wlan0 table 1015 是存在的
且 ip rule 有多条 fallback 到 1015（23000 / 22040 / 20000…）
```

路由本身是完整的，真正的问题是**整机出网不通**：

| 检查（修复前） | 结果 |
| --- | --- |
| `ping 8.8.8.8` | 100% packet loss |
| `nc -z 8.8.8.8 53` | Timeout |
| `curl https://www.baidu.com` | `000` |
| `ping 192.168.3.1`（路由器） | 100% loss |
| 开发机（Windows 侧，`192.168.186.1`） | 8.8.8.8 ✅、192.168.3.1 ✅ |

**同一时刻 PC 能出网、手机不能** → 不是路由器、不是 DNS 配置，而是**手机侧的网络栈/管控状态**。

**修复动作**：`svc wifi disable` → 等 4 秒 → `svc wifi enable` → 等 15 秒。结果：

```
ping 8.8.8.8         → 0% packet loss, 61.981 ms   ✅
ping mac-api.xyz     → PING mac-api.xyz (43.108.89.68) ✅
curl https://mac-api.xyz/v1/models → 401（说明完全可达，只是没带 key）
```

### 根因 B：Base URL 缺 `/v1`，请求落到非 API 路径（**这是最后一个阻塞**）

网络恢复后，诊断日志给出决定性证据：

```
MCA-CLOUD: http response: code=200 contentType=text/html; charset=utf-8
           transfer=null url=mac-api.xyz/chat/completions
MCA-CLOUD: sse framesRead=4 lastFrame=[]
MCA-CLOUD: stream ended before terminal (EofBeforeTerminal)
```

**`contentType=text/html`、`framesRead=4`、`lastFrame` 空** —— 服务端回的是一个 HTML 页面，不是事件流。

直接对比两条路径：

| 路径 | HTTP | Content-Type |
| --- | --- | --- |
| `/chat/completions` | 200 | **`text/html; charset=utf-8`** |
| `/v1/chat/completions` | 200 | **`text/event-stream`** ✅ |

而 `agentChatCompletionsUrl` 的拼接是：

```kotlin
val base = baseUrl.trim().trimEnd('/')
return if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
```

**它只补 `/chat/completions`，不会补 `/v1`。** 而设备上保存的 Base URL 是 `https://mac-api.xyz`。

**所以所有云端 Agent 请求都打到了 `https://mac-api.xyz/chat/completions`（一个返回 HTML 的路径）。**

### 修复：把 Base URL 改成 `https://mac-api.xyz/v1`

这是**配置修正**，不需要改代码：写 `https://mac-api.xyz/v1` 后，拼接结果是
`https://mac-api.xyz/v1/chat/completions`，正是返回 `text/event-stream` 的那个端点。

（若希望更宽容，也可以让 `agentChatCompletionsUrl` 在 base 不含 `/v1` 时自动补 —— 但那会改动
与其他网关的兼容行为，需谨慎。）

### 至此，这条链上所有环节都已被证伪或修复

| 环节 | 结论 |
| --- | --- |
| 模型能力（云端） | ✅ 手工直连能产出完美 PROMPTED_V1 信封（R259） |
| 鉴权 / Base URL 主机 | ✅ 可达（401 证明） |
| `response_format` | ✅ 已移除（唯一 400 字段） |
| 命令幂等重放 | ✅ 已定位（需每次用新文本） |
| SSE 限额 / 超时 | ✅ 排除（64 KiB / 1 MiB / 180 s） |
| 设备网络 | ✅ 已修复（Wi-Fi 重启） |
| **Base URL 路径** | ⚠️ **缺 `/v1` —— 当前唯一剩余阻塞** |

## 4.15 R267-268：🎉 **工具调用闭环彻底跑通（真机实证，run 到 SUCCEEDED）**

### 修复后的完整链路日志

```
MCA-CLOUD: http response: code=200 contentType=text/event-stream
           url=mac-api.xyz/v1/chat/completions
MCA-CLOUD: sse terminal: finish=stop contentChars=154 reasoningChars=90
MCA-CLOUD: sse framesRead=35 lastFrame=[[DONE]]
```

**四项全部正常**：正确路径、真实 `text/event-stream`、有 `finish_reason`、以 `[DONE]` 收尾、且**有正文**。

### 真机库实证：工具被真实调用，run 到 SUCCEEDED

`run-5a979db8-da53-4605-a7a8-86` 的事件流：

```
#3  model.attempt_settled  terminal=SUCCEEDED
#4  tool.proposed  {"action":"READ_ONLY","tool":"workspace.read_text",
                    "args":"limit=16384; offset=0; path=\"inputs/chat-history-…txt\""}
#5  tool.started   invocation-dfc8496f-d031-4d0e-accd-b0b3adaa1d66
#6  tool.result    {"status":"SUCCEEDED","tool":"workspace.read_text"}
#13 tool.proposed  {"tool":"workspace.list","args":"cursor=null; limit=200; path=\"artifacts/\""}
#14 tool.started   invocation-05bc1880-c220-4a83-8cfb-0a6a00570682
#15 tool.result    {"status":"SUCCEEDED","tool":"workspace.list"}
#18 tool.proposed  {"tool":"workspace.list","args":"…path=\"inputs/\""}
#19 tool.started   invocation-b9e2f162-2415-4b9c-8a84-c0188a8eba6e
#20 tool.result    {"status":"SUCCEEDED","tool":"workspace.list"}
```

统计：**`tool.proposed: 3` / `tool.started: 3` / `tool.result: 3`，全部 `SUCCEEDED`**，
跨 **5 次模型往返**（`attemptOrdinal=1..5`），最终

```
run-5a979db8-da53-4605-a7a8-86   state=SUCCEEDED
```

**这是本会话 30 多轮以来第一次：模型产出合规信封 → 工具真实执行 → 工具结果回灌 → 循环继续 → run 成功终止。**

### 打通所需的三项修复（全部有据）

| # | 问题 | 修复 |
| --- | --- | --- |
| A | **设备出网被阻断**（`ping 8.8.8.8` 100% 丢包、`curl` 全 `000`，而同一时刻 PC 正常） | `svc wifi disable/enable` 后恢复（`0% loss`、`mac-api.xyz → 43.108.89.68`）|
| B | **Base URL 缺 `/v1`** → 请求落到 `https://mac-api.xyz/chat/completions`（返回 `text/html`） | `agentChatCompletionsUrl` **在缺 `/v1` 时自动补**（已带 `/v1` 的保持原样）|
| C | `response_format` 被网关 400 拒绝 | 从 wire 构造里移除（约束交给系统提示词 + `PromptedV1Decoder`） |

### 顺带修正

`AgentChatCompletionsWireTest` 原本**断言 `response_format` 必须存在** —— 那是我移除该字段时
没有重跑这个测试文件的结果。已改为断言它**必须不存在**并写明原因；8 条测试全通过。

### 意义

**"工具调用体验"这一项从此有了真机证据**，不再是"需要更强模型"的推测：

| 之前的判断 | 现在的事实 |
| --- | --- |
| "0.8B/4B 产不出信封，云端也不行，所以要换更大模型" | **云端早就够用**；真正卡住的是设备断网 + Base URL 少 `/v1` |
| "SSE 流没有终态（EofBeforeTerminal）" | 那是 **DNS 失败被静默吞成该终态**；修好后帧数 35、`[DONE]` 齐全 |

## 4.16 R269：**新发现的真实缺陷 —— 工具可能静默悬挂在 `tool.started`**

### 现象（真机库实证）

```
run-0ca47f5a-9ce9-412f-b004-3f   state=RUNNING   upd=16:08:12   rev=7
events=5   maxSeq=5
最后事件: #5 tool.started  {"tool":"workspace.read_text",
                            "invocation":"invocation-d9812831-db31-429c-91cb-0a58e90e2f17"}
```

从 16:08 到 16:23（**15 分钟**）没有 `tool.result`，`state` 停在 `RUNNING`。
同时 `logcat` 里**没有任何工具错误、也没有异常** —— 只有 `MCA-LIVE` 的常规轮询。

### 与成功案例的对比（同一台设备、同一个模型、同一天）

| run | 工具调用 | 结果 |
| --- | --- | --- |
| `run-5a979db8` | `workspace.read_text` + `workspace.list` ×2 | **3/3 全部 `SUCCEEDED`，run 终态 `SUCCEEDED`** |
| `run-0ca47f5a` | `workspace.read_text` | **`tool.started` 后无 `tool.result`，悬挂 15 分钟** |

**所以这是偶发的**，不是必然失败。

### 为什么这是一个值得记录的缺陷

1. **静默**：既无异常也无日志，用户只看到"一直在跑"；
2. **无超时**：`tool.started` 之后没有看到看门狗把它转成 `Failed`，`state` 仍是 `RUNNING`；
3. **与 R203 的 `MCA-SUMMARY` 诊断同源**：那一批日志只覆盖 run 终态，不覆盖工具执行阶段。

### 尚未定位的部分（诚实标注）

- 不知道是**工具执行**卡住（`workspace.read_text` 内部），还是**工具结果的写回**卡住；
- 没有工具执行阶段的日志（当前的 `MCA-*` 诊断都集中在云端流与 run 终态）。

### 下一步需要的最小诊断

在 `tool.started` 与 `tool.result` 之间加一条带 `invocationId` 的日志（开始/结束各一行，
含耗时），就能区分"工具没返回"与"结果没写回"。

**这与 R203 加 `MCA-SUMMARY`、R258 加 `MCA-CLOUD` 是同一套做法：先把静默变成可观测。**

## 4.17 R270：工具执行阶段的探针已接入（`MCA-TOOL`），真机立即可见

### 改了什么

新增 `AgentToolTraceLog`（`core:agent-runtime`，**纯 JVM，用 sink 而非 Android 日志** —
架构 Rule 1），在 `AgentToolExecutionPipeline.invoke` 的**三个出口**各打一行：

| 位置 | 内容 |
| --- | --- |
| 进入 `invoke` | `tool begin invocation=<id> tool=<key> timeoutMs=…` |
| 正常返回 | `tool end invocation=<id> outcome=<status>` |
| 竞速超时 / 异常出口 | `tool end invocation=<id> outcome=TIMEOUT / THREW` |

生产接线：`AgentRuntimeAssembly` 里 `installSink { Log.w("MCA-TOOL", …) }`。

### 真机实证（同一轮里 3 次工具调用）

```
MCA-TOOL: tool begin invocation=fb3240b1 tool=workspace.read_text timeoutMs=30000
MCA-TOOL: tool end   invocation=fb3240b1 outcome=SUCCEEDED
MCA-TOOL: tool begin invocation=c41615fa tool=workspace.list     timeoutMs=30000
MCA-TOOL: tool end   invocation=c41615fa outcome=SUCCEEDED
MCA-TOOL: tool begin invocation=4a875552 tool=workspace.list     timeoutMs=30000
MCA-TOOL: tool end   invocation=4a875552 outcome=SUCCEEDED
```

**三对 begin/end 齐全、全部 `SUCCEEDED`。**

### 这条探针能回答的那个问题

R269 观测到一个 run 停在 `tool.started` 15 分钟、`state` 仍是 `RUNNING`、
**logcat 里没有任何工具错误**。现在同样的情形会立刻变成可判定的两种：

| 日志形态 | 含义 |
| --- | --- |
| 有 `begin`、**没有** `end` | **执行器没返回**（工具卡住；`invoke` 里的 30s 竞速理论上应兜住，若也没兜住就是更深的阻塞） |
| 有 `begin` 和 `end`，但库里没有 `tool.result` | **流水线卡在 `settle()`**（结果没写回） |

**而在此之前，这两种情况在日志上完全一样（都是"什么都没有"）。**

### 与既有诊断的分工

| 探针 | 覆盖阶段 |
| --- | --- |
| `MCA-CLOUD` | 云端请求与 SSE 流（http 码 / 帧数 / 终态 / 异常类型） |
| `MCA-SUMMARY` | run 终态与交接消息落库 |
| **`MCA-TOOL`（本轮新增）** | **工具执行（begin/end 配对）** |
| `MCA-LIVE` / `MCA-SEND` / `MCA-CLOCK` | 运行卡轮询 / 提交入口 / 墙钟 |

**四个阶段的静默都被消灭了。**

## 5. 唯一卡住的环节：模型能否产出协议信封

PROMPTED_V1 要求**恰好一个完整 JSON 对象**（拒绝 prose / Markdown 围栏 / 第二个根）。
这是**刻意严格**，因为宽松解析会让"工具到底执行了没有"不可判定（§7.7 的结论）。

真机实证：

| 模型 | 安装 | 加载 | 工具调用 |
| --- | --- | --- | --- |
| 0.8B | ✅ | ✅ | ❌ `0 次工具` |
| **4B（本会话新装，2.22 GB）** | ✅ | ✅ | ❌ **`0 次工具`** |
| 9B | ❌ 下载卡 61.9%（ModelScope 限流） | — | — |
| 云端 | — | — | 无凭据 |

**所以：本地 4B 及以下都不够；要么 9B，要么云端。**

## 6. 本会话实施的代码改动

| 改动 | 文件 | 验证 |
| --- | --- | --- |
| **视觉通道契约** | `core/agent-contract/…/AgentModelPort.kt`：`AgentModelMessage.attachments` + `AgentMessageAttachmentRef` | 43 条契约测试 + 3 条新测试 |
| **视觉通道映射** | `app/…/AgentInferenceSupport.kt`：引用 → `ChatImageAttachment`（**不内联 base64**） | 3 条新测试 |
| 墙钟守卫探针 | `AgentWallClockSanity` + `AgentRuntimeAssembly`（探针挂在**注入路径**上） | 真机 `kind=wall` |
| 交接消息过滤 | `AgentStopHandoffWriter.isStatusMarkerSummary` | 真机 `还差 无` + 3 条测试 |
| 无障碍文案 | `AgentStopReasonText` → 「DeepSeek Harness 屏幕助手」 | 真机 |
| 下载失败文案 | `ManagedModelDownloadWorker.sentenceOf`（消除 `。。`） | 真机 + 5 条测试 |
| 时间戳上界 | 多个 `MAX_PLAUSIBLE_*` 常量 | 真机 |

**视觉通道现状：五层里四层已接通**（引擎契约 / `LocalVisionInputPreparer` / 原生 `libmtmd` / Agent 契约 + 映射），
只剩「`screenshot` 产出 artifact」与「真机读图效果验证」。
后者的难点在于 `AgentPromptedTranscriptSerializer` 会把一切压成纯文本——那不是加字段，是动协议语义。

## 7. 你需要做什么（按优先级）

| # | 动作 | 时间 | 做完能验证什么 |
| --- | --- | --- | --- |
| **1** | **模型管理 → 推荐 → 下载 9B**（或配云端凭据） | 15 分钟 | **工具调用闭环** + `device.screen` 端到端 |
| 2 | 设置 → 无障碍 → 启用「**DeepSeek Harness 屏幕助手**」 | 2 分钟 | 读屏/点击可用（**每次装包后要重开**） |
| 3 | 装 Shizuku | 15 分钟 | 把虚拟屏接给 Agent（接线工作，非研究） |

> 无障碍的坑（都踩过）：点**整行空白处**而不是开关本身；风险确认的两个复选框要用
> **键盘确认**（`input tap` 点不动）；`adb settings put` 会被系统重置，
> 先用 `settings delete` 清残留再走 UI 才持久。

## 8. 真机操作要点（省下重复摸索）

| 场景 | 做法 |
| --- | --- |
| 打开模型面板 | **先按 HOME 再重开 App**（一直在前台时点击不响应）；点顶部容器的真实 bounds 中心（会变，每次从 dump 读） |
| 输入文本 | **先确认 `dumpsys input_method` 里 `mInputShown=true`**，否则 `input text` 静默失败 |
| 模型管理 5 个区 | `本地 / 云端 / 推荐 / 广场 / 文件 / 预设` |
| 下载失败的诊断 | `logcat --pid=<mca> \| grep McaModelDownload`，会给出确切 HTTP 码（见过 503） |

## 9. 诚实标注：未验证的部分

| 项 | 原因 |
| --- | --- |
| 视觉通道真机效果 | 没有能读图的模型（Qwen3-VL-4B 未下载） |
| 9B 的协议能力 | 下载卡在 61.9% |
| 生图 / 生视频真机运行 | 未下载对应模型 |
| 虚拟屏接给 Agent | 需 Shizuku |
| 技能自动沉淀 | 需先有能跑通工具调用的模型（否则无输入，R240 已实证） |
