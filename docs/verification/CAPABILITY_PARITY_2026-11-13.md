# 能力对标实测更正（2026-11-13 Round 53）

> 本文件纠正此前多轮会话中反复出现的**错误结论**："后台虚拟屏未做"。
> 实际上它已完整实现并接线。继续基于错误认知做规划会浪费更多轮次。
>
> ---
>
> **⚠️ 阅读顺序（R241 补）**：本文只讲**底层能力是否存在**。
> 关于"Agent 侧能不能用"以及逐项证据，请看 **`CAPABILITY_EVIDENCE_TABLE.md`**。
>
> 两者容易混淆的一点（R235/R237 核实）：
> **虚拟屏底层在 `core:dsh-vscreen` 已实现（本文结论正确），
> 但 `app/.../agent` 下 `grep vscreen` 无命中——Agent 没有这个工具。**
> 也就是说"能力已实现"≠"Agent 能用"，前者是本文的范围，后者是证据表的范围。

## 1. 四项能力：实测状态（全部有代码位置依据）

### 1.1 后台虚拟屏 —— **已实现并接线**（此前我误报为"未做"）

| 证据 | 位置 |
| --- | --- |
| 模块存在，27 个 Kotlin 文件 / 5961 行 | `core/dsh-vscreen/**` |
| 已注册进构建 | `settings.gradle.kts:68` `include(":core:dsh-vscreen")` |
| 显示端口实现 | `AndroidDshVscreenDisplayPort.kt:44` `start(geometry)` |
| 采集服务 | `DshVscreenCaptureService.kt:94` `start(context)` |
| 特权通道 | `DshExternalPrivilegeChannel.kt`（`DshPrivilegedProcessStarter`） |
| **装配处已启动** | `DshCapabilityAssembly.kt:451` `vscreenServer = startVscreenServer()` |
| 启动日志 | 同文件 `:459` 打印 `routes=… vscreen=…` |

**真实差距不在"有没有"，而在"谁在用"**：

`AndroidAgentScreenPort.kt:57` 的引擎是 `DshA11yController.instance`——即 **Kotlin Agent 的
`device.screen` 读的是真实屏幕**，而不是虚拟屏。所以：

- 能力：✅ 有；
- Agent 使用：❌ 没有；
- 差距本质：同类手机 Agent 产品用虚拟屏把 Agent 的操作与用户视线隔离（后台多任务的前提）；
  我们目前是"直接操作真实屏幕"。

### 1.2 OCR —— **确实没有**

全仓检索 `Ocr|OCR|textRecognit` 只命中无关的 `requireNoCredentialFields`。没有任何 OCR 实现、没有 mlkit/tesseract 依赖。

但**截图能力已有**：`AgentScreenImageCodec.kt`（`screenshot` 动作，含尺寸/质量上限）。
这意味着 OCR 的输入侧已就绪，缺的只是一个文本识别件。

### 1.3 用户接管 —— **语义上缺一个状态值**

| 项 | 状态 |
| --- | --- |
| `AgentRunState` | 已有 `WAITING_USER` / `WAITING_RESOURCE`，**语义够用** |
| `AgentPauseReason` | **没有"用户接管"**。最接近的 `RESOURCE_BUSY` 语义是"模型/设备被其他任务占用" |
| 检测用户操作 | **没有**。`DshA11yController.onAccessibilityEvent` 只跟踪前台包名与窗口变化 |
| 事件订阅 | `dsh_a11y_service_config.xml` 只订阅 `typeWindowStateChanged｜typeWindowContentChanged｜typeWindowsChanged` |

**结论**：要检测"用户正在自己操作屏幕"，必须扩事件订阅（加 `typeViewClicked` /
`typeViewScrolled` / `typeViewTextChanged` 之类）。这会提高事件量与功耗，属**服务级改动**，
需要真机压力验证——不是纯代码活。

### 1.4 多 run 并发 —— 仍未动

`AgentContract.MAX_ACTIVE_RUNS_PER_PROCESS = 1`（实测未变）。
详细约束见 `docs/adr/0013-agent-multi-task-concurrency.md`：本地模型 `RESOURCE_BUSY` 会让并发收益打折，
per-App 互斥所需的运行时资源申请层已在 Round 20–23 落地并有测试。

## 2. 接下来最值得做的一件事（按性价比排序）

| 候选 | 前置条件 | 是否需产品决策 | 可独立交付 |
| --- | --- | --- | --- |
| **让 `device.screen` 可选地走虚拟屏** | vscreen 已就绪；需确定显示绑定与输入注入路径 | 是（改变"操作的是哪块屏"） | 否（依赖决策） |
| OCR 文本识别 | 引入依赖（体积/许可证） | 是（依赖选型） | 否 |
| 用户接管检测 | 扩 a11y 事件订阅 + 真机功耗验证 | 是（能耗与隐私） | 否 |
| 并发上限 1→N | ADR 决策 + 资源层（已有） | 是 | 否 |

**这四项都需要产品决策，没有一项能在纯代码层面独立闭环。** 这也是为什么最近几轮我反复
回到时钟统一——它是唯一"不需要新决策"的待办，但它本身已判定为需要一次断言重构（见
`docs/design/AGENT_TIMESTAMP_CLOCK_DESIGN.md` §9.10）。

## 3. 已完成的对照（供判断"还差多少"）

| 能力 | 同类产品 A / B（手机 Agent / 本地 AI 平台） | 我们 |
| --- | --- | --- |
| 聊天内 Agent 运行卡 | 有 | ✅ 有（真机确认） |
| 轨迹（步骤 / 耗时 / 成本） | 有 | ✅ 有（真机确认：人话标题、步间耗时、token+往返） |
| 工具执行时延 | 亚秒级 | ✅ 已从 30s 修到 ~80ms（400×） |
| 进程重启后找回运行中任务 | 有 | ✅ 有（Round 37） |
| 后台虚拟屏 | 核心机制 | ⚠️ **有实现，Agent 未使用** |
| OCR 兜底 | 有 | ❌ 无 |
| 用户接管 | 有 | ❌ 缺状态值与检测 |
| 多任务并发 | 有 | ❌ 上限 1 |

## 4. 记录教训

"未做"这类断言必须**先全仓检索模块/关键字**再下。本会话此前因为只在 `app` 与 `core/agent-*`
范围内检索，漏掉了 `core:dsh-vscreen` 这个 6000 行的已实现模块，并在多轮汇报里重复了错误结论。

判据：说"没有 X"之前，至少检索：模块目录、`settings.gradle.kts`、装配文件（`*Assembly.kt`）。
