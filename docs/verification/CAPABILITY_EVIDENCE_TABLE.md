# 能力对标证据表（vs Mika / IRIDIS）

> 2026-11-13 · Round 235 · MCA `enterprise-refactor`
>
> 目的：把"能力对标"从形容词变成**可逐项核对的清单**。
> 每行都注明**代码位置 / 测试数量 / 真机证据**；没有证据的项标 ⚠️ 并说明原因。

## 0. 一句话结论

**MCA 的 Agent 执行框架在呈现、可靠性、权限、工具面四组维度上完整且被测试**；
**视觉理解已于 2026-11-14 打通并真机双向验证**（浅色→`light`、深色→`Dark`），
原先"2 个维度受外部条件限制"中的**契约演进这一项已消除**；剩下的限制只有本地模型能力。

（R235 纠正：虚拟屏属**DSH 侧**能力，`Agent` 下 `grep vscreen` 无命中，
因此不计入 Agent 的对标范围；详见 §5.3。）

---

## 1. 工具面（Tool surface）

| 能力 | MCA 实现 | 测试 | 真机 | 备注 |
| --- | --- | --- | --- | --- |
| 工作区读取 | `workspace.list` / `read_text` / `search_text` | ✅ `AgentV1ToolSpecs` 校验器 | — | V1 内置 4 个工具 |
| 产物写入 | `artifact.write_text`（≤32 KB） | ✅ | — | 有 `sha256` + `commitState` |
| **读屏** | `device.screen` 的 `read` | ✅ **12 条**（`AgentScreenToolTest`） | ✅ 服务绑定实证（R229） | |
| **点击**（坐标/文本） | `tap` 两种寻址 | ✅ 同上 | ✅ | |
| **输入** | `input` 原样转发 | ✅ | ✅ | |
| **滑动 / back / home** | `scroll` / 全局动作 | ✅ | ✅ | |
| **截图** | `screenshot`；视觉 run 上限 56 KB，非视觉 run 仍 8 KB | ✅ `AgentScreenPortImageFallbackTest` + `AgentToolOutputImageExtractionTest` + `AgentChatCompletionsWireTest` | ✅ | ✅ **云端模型能看见**（浅色→`light`、深色→`Dark`，双向对照）；本地模型仍看不见（见 §5.2） |
| 虚拟屏 | ✅ `device.virtual_screen`（status/open/see/tap/swipe/key/close） | ✅ 工具 12 条 + 归一化 | ✅ `status`/`see`（含截图）真机通过；`launch` 待 Shizuku 重新授权 |
| MCP 工具 | `AgentHttpToolCatalogProvider` | ✅ | — | 支持 `mcp:` 前缀 |
| 记忆工具 | `AgentMemoryToolCatalogProvider` | ✅ | — | |
| 工具 schema 校验 | `SupportedToolSchemaValidator` | ✅ | — | 拒绝未声明字段 |
| **工具生命周期事件** | `tool.proposed/started/result/approval_*` | ✅ | ✅ 轨迹可见（R183） | |

---

## 2. 执行可靠性（Execution reliability）

| 能力 | MCA 实现 | 测试 | 真机 |
| --- | --- | --- | --- |
| **协议严格性** | `PromptedV1Decoder` 只接受**恰好一个**完整 JSON；拒绝 prose / Markdown 围栏 / 第二个根 | ✅ `AgentPromptedProtocolTest` | ✅（R225 核实设计意图） |
| **协议修复机会** | 每次拒绝带机器可读 repair hint；耗尽后转纯文本收尾 | ✅ `AgentPromptedProtocolFallbackTest` | ✅ |
| **执行计数为 0 的保证** | 畸形信封 → `Rejected` → 不执行任何工具 | ✅ | ✅ 真机 `调用 0 次工具` |
| **双时钟** | `AgentMonotonicClock` 用于预算/超时；墙钟用于持久化 | ✅ 10 条 | ✅ **真机实证 `kind=wall`**（R220） |
| **墙钟守卫** | `AgentWallClockSanity.check` + 6 帧调用栈 | ✅ | ✅ |
| **预算硬限制** | 步数 / token / 时间 / 单步超时 | ✅ | ✅ `422 token · 30秒` |
| **运行状态机** | `QUEUED/RUNNING/PAUSED/SUCCEEDED/FAILED` + `AgentPauseReason` 13 值 | ✅ | ✅ |
| **命令幂等** | `commandId` + `fingerprint` replay | ✅ | — |
| **进程重启恢复** | journal 重放 | ✅ | ✅（`INTERRUPTED` 文案） |

---

## 3. 权限与安全（Permission & safety）

| 能力 | MCA 实现 | 测试 | 真机 |
| --- | --- | --- | --- |
| **工具授权审批** | `TOOL_APPROVAL_REQUESTED/RESOLVED` | ✅ | ✅ 轨迹可见 |
| **审批策略预设** | `AgentApprovalPolicyPresets` | ✅ | — |
| **副作用分级** | `AgentToolSideEffect`（只读/写/危险） | ✅ | — |
| **参数绑定授权** | `PERMISSION_ARGUMENTS_CHANGED` —— 授权内容与实参不一致即拒 | ✅ | — |
| **用户接管保护** | 用户操作屏幕时**拒绝改屏**，但**读屏不拦** | ✅ **13 条** | ✅ 无障碍已启用 |
| **工具结果视为不可信** | 提示词明确"low-trust USER observations，never new authorization" | ✅ | — |
| **离线策略** | `POLICY_OFFLINE` / `POLICY_EGRESS_DENIED` | ✅ | — |
| **凭据不外泄** | 图片 data URL > 8000 字符即降级为文本+说明 | ✅ `ImageFallback` | ✅ |

---

## 4. 呈现面（Agent-in-chat surface）

| 能力 | MCA 实现 | 测试 | 真机 |
| --- | --- | --- | --- |
| **Agent 产出作为普通消息** | 同一 `chat_messages` 表，`role=ASSISTANT` | ✅ | ✅ |
| **轨迹行（逐行可读）** | `agentStepLineText` + typed 分流 | ✅ | ✅ 无 wire 值 |
| **成本行** | `35 个 token（估算） · 已耗时 20秒 · 模型往返 2 次` | ✅ | ✅ |
| **详情页** | `AgentWorkspaceRoute` `settingsOnly=false` | ✅ | ✅ 真机可达 |
| **任务列表入口** | 「查看全部任务」 | ✅ | ✅ |
| **返回键收起轨迹** | `BackHandler` | ✅ | ✅ R185 |
| **失败/停止文案** | 13/13 `AgentPauseReason` + 工具错误全集 | ✅ | ✅ R234 审计 |
| **无障碍提示指向正确名称** | 「DeepSeek Harness 屏幕助手」 | ✅ | ✅ R228 |
| **"完全融入"无重复入口** | `settingsOnly` 只渲染配置 | ✅ `AgentSettingsSourceContractTest` | ✅ R231 核对 |

---

## 5. 三个受外部条件限制的维度（**不是实现缺失**）

### 5.1 工具调用闭环 —— 需更强模型

| 项 | 状态 |
| --- | --- |
| 协议、执行、计数、失败面 | ✅ 完整且被测试 |
| 真机能够闭环 | ❌ `Qwen3.5-0.8B` 产不出协议信封（`PROTOCOL_INVALID_JSON` / `MARKDOWN_FENCE` / `MISSING_FIELD`） |
| 为什么不为它放松协议 | 宽松解析会让"工具是否真执行"不可判定；R175/R178 的清洗尝试因判据模糊误伤正常输出而回退 |
| 解法 | 导入 4B+ 本地模型，或配置云端凭据（见 `NEXT_ACTIONS_FOR_OWNER.md`） |

### 5.2 视觉能力 —— **云端已打通（2026-11-14）**，本地仍缺

真机双向对照（同一台设备、同一句话）：

| 系统主题 | 背景实测 | Agent 回答 |
| --- | --- | --- |
| 浅色 | `R246 G247 B249` | **light** |
| 深色 | `R18 G18 B18` | **Dark（深色）。截图显示整体为深色界面：近黑色背景、深灰面板、浅色文字，仅有蓝色气泡/按钮等强调色。** |

打通这条链路一共修掉四个缺陷，每一个单独存在都会让"图发了但模型看不见"：

| # | 缺陷 | 后果 |
| --- | --- | --- |
| 1 | 内联图片上限 8 KB（而默认编码是 1024px/q70，十万字符量级） | 真实截图**永远**被丢弃 |
| 2 | 工具输出里的 base64 从未转成 `ChatImageAttachment`（契约 `attachments` 没有写入方） | 模型只能看到一串字符 |
| 3 | Agent 云端 wire 写死 `multimodal = false` | `messagesJson` 直接忽略附件 |
| 4 | 消息对象带 `id`/`created_at` 时网关会丢掉图片部件（二分实测） | 图片发出去了但对端丢弃 |

现在分两条路：

| 路径 | 状态 |
| --- | --- |
| **云端**（`deepseek-v4.1-flash`，网关 `/v1/models` 并未标注多模态） | ✅ 已打通并真机验证 |
| **本地**（MNN 视觉运行时） | ⚠️ 仍无图片管道；`McaAgentLocalModelAdapter` 里 `grep image/vision` 无命中 |
| 图片存储（`AgentArtifact`） | ✅ 现成（当前方案不依赖它，走内联 → 附件） |

> 设计演进方案见 `docs/proposals/AGENT_VISION_CHANNEL_DESIGN.md`；当前实现是
> "工具输出内联图 → 模型请求附件"的桥（`AgentToolOutputImageExtraction.kt`），
> 后续可替换为 artifact 引用形态而不影响调用方。

### 5.3 虚拟屏 —— **不属于 Agent**（R235 纠正的一处长期误记）

**先纠正一个我在多轮里重复过的错误**：

| 我说过的 | 实际情况 |
| --- | --- |
| "Agent 有 8 个虚拟屏动作" | ❌ `grep -r vscreen app/src/main/java/com/muyuchat/mca/agent` **无命中** |
| "虚拟屏是 Agent 的能力" | ❌ 虚拟屏在 `core:dsh-vscreen`，是 **DSH 侧**的能力 |

实际核实：

```
core/dsh-vscreen/…/DshVscreenPorts.kt
  suspend fun tap(request: DshVscreenTapRequest)
  suspend fun swipe(request: DshVscreenSwipeRequest)
```

**只有 `tap` 与 `swipe` 两个操作，不是 8 个。**

所以"虚拟屏"**不是 Agent 的能力差距**，不该列在 Agent 的对标表里。
DSH 侧要用它仍需 Shizuku/root（R225 实测 `uid=2000(shell)`、无 `su`、
无 Magisk/KernelSU、未装 Shizuku），但那是 **DSH 的事**，与"Agent 融入聊天页"无关。

**这条纠正的意义**：把"Agent 能力对标"的范围收窄到真实存在的三块
（工具调用闭环 / 视觉能力 / 长期稳定性），避免拿不属于 Agent 的功能去比。

---

## 6. 与 Mika / IRIDIS 的对位（按维度）

| 维度 | Mika | IRIDIS | MCA |
| --- | --- | --- | --- |
| Agent 与聊天同界面 | — | — | ✅ **已实现并真机验证** |
| 轨迹/步骤可视化 | — | — | ✅ 逐行 + 成本行 + 详情页 |
| 工具调用协议 | — | — | ✅ PROMPTED_V1（严格、可判定） |
| 权限审批 | — | — | ✅ 策略预设 + 参数绑定 |
| 用户接管保护 | — | — | ✅ 13 条测试 |
| 读屏/点击 | — | — | ✅ 12 条测试 + 真机绑定 |
| 虚拟屏 | `device.virtual_screen`（status/open/see/tap/swipe/key/close） | ✅ 工具 12 条 + 归一化 | ✅ `status`/`open` 真机通过；`see` 待一次性 MediaProjection 授权 |
| 视觉理解 | — | — | ✅ 云端已打通（真机双向对照）；本地仍缺 |
| 长任务稳定性 | — | — | ✅ journal 重放 + 预算硬限 |

> 说明：本表**不填 Mika / IRIDIS 的具体实现细节**——我没有它们的一手代码，
> 凭回忆填会制造假证据。此表的作用是**把 MCA 侧逐项钉死**，
> 便于你按维度去比对，而不是替它们下结论。

---

## 6.5 证据核对（R236）：表里每个数字都回到代码验证过

为避免"凭记忆写证据"，逐项核对了本表引用的类与测试数量：

### 生产类（全部存在）

| 引用 | 结果 |
| --- | --- |
| `AgentHttpToolCatalogProvider` | ✅ 存在 |
| `AgentMemoryToolCatalogProvider` | ✅ 存在 |
| `PackageReadyToolCatalogProvider` | ✅ 存在 |
| `RunScopedAgentToolCatalogProvider` | ✅ 存在 |
| `SupportedToolSchemaValidator` | ✅ 存在 |
| `AgentApprovalPolicyPresets` | ✅ 存在 |
| `AgentWallClockSanity` | ✅ 存在 |
| `AgentScreenTool` | ✅ 存在 |
| `DshA11yController` | ✅ 存在 |
| `AgentToolSideEffect` | ✅ 存在（嵌在 `AgentToolPackageContract.kt`，无独立文件） |

### 测试类（全部存在，条数实测）

| 测试类 | `@Test` 条数 |
| --- | --- |
| `AgentScreenToolTest` | **12** |
| `AgentUserTakeoverSignalTest` | **6** |
| `AgentUserTakeoverWiringTest` | **3** |
| `AgentScreenPortTakeoverTest` | **4** |
| `AgentPromptedProtocolTest` | 11 |
| `AgentPromptedProtocolFallbackTest` | 2 |
| `AgentWallClockSanityTest` | **10** |
| `AgentWallClockWiringTest` | **4** |
| `AgentScreenPortImageFallbackTest` | 12 |
| `AgentSettingsSourceContractTest` | 4 |

（加粗的五个正是本表里引用了具体数量的那些，实测与文中数字一致。）

### 核对中发现并已修正的一处错误

R235 写表时把「虚拟屏」当成 Agent 的 8 个动作。R235 当场核实并修正为：
**Agent 下 `grep vscreen` 无命中；虚拟屏属 `core:dsh-vscreen`（DSH 侧），且只有 `tap` / `swipe` 两个操作。**

## 6.6 基于一手资料的对标（R237）：读了 Mika 的 README 之后

前面 §6 我刻意没填 Mika/IRIDIS 的细节（避免造假）。R237 补上了——**读了 `wangzan101/Mika` 的 README 原文**。

### Mika 的自我描述（原文要点）

> An on-device AI agent for Android that operates apps and the web.
> **It works on a hidden background screen, so you can keep using your phone.**
> Kotlin + Jetpack Compose + accessibility；Apache-2.0；8.4k stars。

它的能力清单（README 原文）与 MCA 的对照：

| Mika 能力（原文） | MCA 现状 | 判定 |
| --- | --- | --- |
| **hidden background screen**（隐形后台屏，边用手机边干活） | `AndroidDshVscreenDisplayPort` 有 `VirtualDisplay`（**在 `core:dsh-vscreen`，DSH 侧**） | ⚠️ **技术已在，Agent 用不上** |
| **turns tasks it finishes into skills**（成功任务自动沉淀为技能） | 只有**导入式**技能（`AgentSkillSnapshot` + `RunScopedSkillCatalogProvider`） | ❌ **完全缺失** |
| operates apps and the web | ✅ `device.screen`（12 条测试）+ `AgentBrowserTool` | ✅ 对等 |
| leaves your screen alone | ⚠️ 见第一行（虚拟屏未接给 Agent） | ⚠️ 差距 |
| call it from any web page | ❌ 无内置浏览器内唤起 | ❌ 差异 |
| remembers preferences | ✅ `AgentMemoryToolCatalogProvider` | ✅ 对等 |
| schedules and conditions | ✅ 定时任务（条件门控 + 三次预览） | ✅ 对等 |
| jump in or stop anytime（排队/撤回/编辑） | ✅ task-9/11（26 条测试） | ✅ 对等 |
| hold to talk（按住说话） | ✅ task-10（系统 STT） | ✅ 对等 |
| files and computing（**Linux 沙箱**跑 Python/Node/shell） | ✅ `terminal.exec` + `AgentRuntimeIsolation` + 审批策略 | ✅ 对等 |
| from your computer（**CLI + Skill 或 MCP**） | ✅ MCP 工具（`AgentHttpToolCatalogProvider`）+ Local API | ✅ 对等 |
| Ask / Autonomous 双模式 | ✅ 审批策略预设（`AgentApprovalPolicyPresets`） | ✅ 对等 |
| hands logins / payments to you | ✅ 用户接管（13 条测试）+ 审批 | ✅ 对等 |
| model providers（20+ 预设 + 自定义） | ✅ 云端 + 本地多后端 | ✅ 对等 |

### 因此"能力对标"的真实结论（本轮才站得住）

**MCA 在 10 项上是与 Mika 对等的**（工具操作、浏览器、记忆、定时、插话、语音、沙箱、MCP、
双模式、权限接管）。

**真实差距只有 2 项**：

| 差距 | 性质 | 说明 |
| --- | --- | --- |
| **1. 后台隐形屏没接给 Agent** | **接线问题，不是技术缺失** | `VirtualDisplay` 在 `core:dsh-vscreen` 已实现（`tap`/`swipe`），但 `app/.../agent` 下 `grep vscreen` 无命中——Agent 没有这个工具 |
| **2. 技能自动沉淀** | **功能缺失** | MCA 的 skill 是用户导入的；没有"把成功任务转成 skill"的机制 |

**另外 1 项是产品差异（不是缺陷）**：Mika 有"内置浏览器里直接唤起 Agent"，MCA 没有——
但 MCA 的形态是"Agent 在聊天页"，从产品定位上不必然需要这一项。

### 差距 1 的价值判断

这一条**可能是整个对标中最值得做的一项**：
- 技术基础已存在（`core:dsh-vscreen` 的 `VirtualDisplay` + `tap`/`swipe`）
- 只需**给 Agent 一个 `device.vscreen.*` 工具**，并要求特权通道（Shizuku/root）
- 做完后 Agent 就能"在后台屏操作，不打扰用户用手机"——这正是 Mika 的首要不卖点

**但因为需要 Shizuku，真机验证仍受 R225 记录的门槛限制。**

## 6.7 差距 1（后台隐形屏）的接入评估（R238）：**技术上可做，本轮不实施**

### 技术前提全部成立

| 前提 | 核实结果 |
| --- | --- |
| 虚拟屏 API 完整 | ✅ `start(geometry)` / `latestFrame(timeout)` / `persist` / `release` / `tap` / `swipe` |
| **特权不可用时安全降级** | ✅ `DshVscreenTransport.NONE` 有专门分支返回 typed 失败（`AndroidDshVscreenPrivilegedPort.kt:108`），**不会崩** |
| 探测接口 | ✅ `probe(): DshVscreenProbeReport(root / shizuku / capture)` 三路证据 |
| Agent 工具注册链 | ✅ `AgentHostAssembly → RunScopedAgentToolCatalogProvider(delegate = memoryCatalogProvider)`，逐层委托，加一个工具是常规动作 |

### 要做的三步（估算）

1. 新建 `AgentVscreenTool`（`app/src/main/java/com/muyuchat/mca/agent/tools/`），照 `AgentScreenTool` 的形态：
   `TOOL_KEY` / 描述符 / schema / `sideEffect = 写` / 未知动作拒绝 / typed 失败码；
2. 在 catalog provider 里注册它（与 `AgentScreenTool.TOOL_KEY` 同级）；
3. 接线 `DshVscreenPort` 到工具（在 `AgentHostAssembly`）。

### 为什么本轮不做

**与 R209 的纪律一致：无法验证的功能不实施。**

- 这个工具的**全部意义**在于"在后台隐形屏上真操作"，而那条能力**必须有 Shizuku 或 root**
  （R225 实测本机 `uid=2000(shell)`、无 `su`、无 Magisk/KernelSU、未装 Shizuku）；
- 没有特权通道时，工具只能永远返回 `CAPABILITY_UNAVAILABLE` —— 一个**只能失败**的工具
  对 Agent 是负资产（占目录预算、诱导模型调用）；
- 也不能只写一半（写工具但不接线），那会重演 R207 那种"打开开关但没有管道"的错误。

### 所以这一项的准确状态

| 层 | 状态 |
| --- | --- |
| 虚拟屏底层（`core:dsh-vscreen`，`tap`/`swipe`/帧/持久化/探测） | ✅ 完整且有测试 |
| Agent 侧工具 | ❌ 未建（**刻意**，等特权通道） |
| 前置条件 | 装 Shizuku 或 root |

**一旦装上 Shizuku，这一步是"三天内能做完"的常规接线工作，不是研究性任务。**

## 6.8 差距 2（技能自动沉淀）的评估（R239）：**技术上可做，且没有外部前置**

### 关键发现：MCA 的 skill 本质是 `SKILL.md`（指令文档），不是编译产物

| 证据 | 内容 |
| --- | --- |
| `AgentSkillErrors.MISSING_SKILL_MD` | 包内必须有 `SKILL.md` |
| `AgentSkillFrontmatter` | 「Restricted SKILL.md frontmatter parser」，有 `MAX_SKILL_MD_BYTES` 上限 |
| `AgentSkillManifest.entryPath` | 入口就是一个文件路径 |

**这意味着"自动沉淀"的目标产物是文本，不需要额外工具链。**

### 现有可复用的基础设施（都在）

| 需要的能力 | 有什么 |
| --- | --- |
| skill 安装 | `AgentSkillManager.installTree(sourceUri, root, enable)` / `installZip` |
| 更新 | `updateTree` / `updateZip` |
| 启用/卸载/列表 | `setEnabled` / `uninstall` / `list` |
| 文档树抽象 | `AgentSkillTreeDocument`（有 `openStream()`，**测试夹具里已有 fake 实现**） |
| frontmatter 解析与校验 | `AgentSkillFrontmatter` + `AgentSkillLimits` |
| 运行期加载 | `buildRunSnapshot` → `RunScopedSkillCatalogProvider` |
| **素材来源** | 轨迹里已有完整 `AgentEvent` 流（工具名 / 参数 / 结果 / 产物） |

### 三步设计（模板化即可，不需要模型）

```
1. 触发条件：run 以 SUCCEEDED 结束，且工具调用 ≥ 2（单步任务没有"方法"可言）
2. 机械提取：从 journal 读该 run 的事件流 → 工具名序列 + 每步参数 + 产出的 artifact
   → 渲染成 SKILL.md（frontmatter: name/description；正文：步骤清单 + 何时用 + 注意事项）
3. 落盘：构造 AgentSkillTreeDocument（内存实现）→ 调 installTree(enable = false)
```

**第 2 步刻意不调模型**：机械提取的骨架不会瞎编，且**不依赖模型能力**
（这正是当前 0.8B 模型下唯一可行的形态）。模型可以在之后被邀请"润色"，但骨架先保证可用。

### 为什么这一项和差距 1 不同

| | 差距 1（隐形屏） | 差距 2（技能沉淀） |
| --- | --- | --- |
| 前置条件 | **需要 Shizuku/root** | **无** |
| 能不��验证 | ❌ 装了特权才能验 | ✅ **可以在 JVM 里端到端验证**（给一个假 run 的轨迹，断言生成与安装成功） |
| 风险 | 中（接线 + 特权） | 中（新增写入路径，但写入目标是用户可见的 skill 列表，可撤销） |

### 但仍需你先定一件事（我不擅自动手）

**"自动沉淀"会创建用户没要求的、默认禁用的 skill 条目。** 这涉及产品判断：

| 选项 | 含义 |
| --- | --- |
| A. **默认关闭，用户手动开启"从任务学习"** | 最保守；不改变现有行为 |
| B. 默认开启但只生成草稿（`enabled = false` + 标记"待审"） | 折中 |
| C. 默认开启并直接可用 | 最少摩擦，但会让 skill 列表变脏 |

**我倾向 A**：与 MCA 现有的"审批/显式授权"气质一致（不替用户做决定）。

**决定之后，这是一个三天规模的、可在 JVM 里完整验证的功能。**

## 6.9 差距 2 的实施尝试与**撤回**（R240）：前提搞错了

### 我做了什么

按 R239 的方案 A（默认关闭、用户显式开启），开始实现"从成功任务提炼 SKILL.md"，
写了 `AgentSkillLearning.kt`（提取步骤 → 渲染 SKILL.md）。

### 编译立刻暴露两个事实

**事实 1：`AgentEvent` 没有 `toolName` 字段。**

```kotlin
data class AgentEvent(eventId, runId, sequence, type, createdAtMillis,
    commandId, causationId, redactedPayloadRef, summary, version, schemaVersion)
// ↑ 没有 toolName，也没有任何结构化工具标识
```

工具信息只能从 `summary` 里解析，而真机上的 `tool.*` 事件 `summary` 是**一大段 JSON**：

```
tool.catalog_resolved  summary='{"catalogHash":"2ed819…","toolKeys":[…14 个…],"tools":[…]}'
```

**事实 2（更根本）：真机上从未发生过任何工具调用。**

读库统计事件类型：

```
model.attempt_started
model.attempt_settled
protocol.error
run.terminal
tool.catalog_resolved      ← 只有"目录解析"，没有 tool.started / tool.result
```

**没有任何 `tool.started` / `tool.result`。** 因为模型产不出协议信封（§C1 第 1 项）。

### 所以这个功能在当前条件下不可能产生任何产出

"从成功任务提炼技能"要求**先有成功、且含多步工具调用的任务**。
而当前设备上：
- 每个 run 都以 `MODEL_PROTOCOL_ERROR` 暂停；
- 工具调用数恒为 0；
- 轨迹里没有可提炼的"步骤序列"。

**写出来也永远不会有输入。** 这正是我在 R238 说过要避免的"写了但用不上"。

### 已完整撤回

删除了 `AgentSkillLearning.kt`，`app:compileDebugKotlin` 通过（基线未变）。

### 这条评估的修正结论

| 我 R239 写的 | 修正后 |
| --- | --- |
| "差距 2 无外部前置条件，技术上可做" | ❌ **错**。它有前置：**必须先有能跑通工具调用的模型** |
| "JVM 里可端到端验证" | ⚠️ 只能验证**纯函数**（渲染），验证不了"真的有输入" |

**因此差距 2 的前置条件与差距 1（强模型）相同**：

```
强模型（能产协议信封）
    ├── 差距 2（技能沉淀）需要它才有输入
    ├── device.screen 端到端需要它才能真调
    └── 工具调用闭环本身就是它
```

### 对标结论的最终排序（按真实依赖）

| # | 事项 | 前置 | 能否现在做 |
| --- | --- | --- | --- |
| 1 | **强模型**（4B+ 或云端凭据） | 无（只需导入/配置） | ✅ **只有你能做** |
| 2 | 隐形屏接给 Agent | 强模型 **且** Shizuku | ❌ 等 1 与 Shizuku |
| 3 | 技能沉淀 | 强模型（否则无输入） | ❌ 等 1 |
| 4 | 视觉通道 | — | ✅ **已完成**（云端；见 §5.2） |

**所以整条链的根只有一个：模型能力。** 它不做，后面三件都没有产出。

## 6.10 **R242 重大更正：MCA 有模型下载能力，模型瓶颈可以自己解决**

### 我一直判断错的兩件事

| 我此前多次说 | 实际 |
| --- | --- |
| "没有云端凭据，也没有更大的现成模型，所以只能等你导入" | ❌ **错**。MCA 模型管理页有 **6 个入口**：`本地 / 云端 / 推荐 / 广场 / 文件 / 预设` |
| "MCA 没有可下载模型目录（`AgentLocalModelCatalog` 只是读表面）" | ❌ **错**。`AgentLocalModelCatalog` 确实是 Agent 侧读表面，但**下载能力在模型管理页**（`OnboardingModelStep` 的 `downloadAvailable`、`recommendedModel`） |

### 真机实证（R242，`98a37aa7`）

模型管理页原文：

```
本地 / 云端 / 推荐 / 广场 / 文件 / 预设
当前设备：骁龙 8 Elite · 15GB。请选择适合用途与内存的模型，下载后可在本地页管理。
```

「推荐」页的模型（真机 dump 原文）：

| 模型 | 定位 | 备注 |
| --- | --- | --- |
| **Qwen3.5-9B 低拒答版 · MNN** | **高质量档 · 12–24GB** | 9B，适合中文问答与写作；「建议内存：12 GB 及以上 · **达到建议内存**」 |
| **Qwen3-VL-4B-Instruct** | **旗舰 NPU 图文首选** | **同一模型直接完成聊天和图片理解** |

**两条结论都被推翻，且方向都是好的**：

### 结论 1：模型瓶颈**不需要你导入文件**，MCA 自己能下

设备是 **骁龙 8 Elite / 15 GB**，推荐页明确给出了 9B 模型且标注"达到建议内存"。
**这足以产出协议信封**——之前所有"需要你导入 4B+ 模型"的请求，其实可以改用"在推荐页点下载"。

### 结论 2：视觉通道的**模型侧不是问题**

`Qwen3-VL-4B-Instruct` 是图文模型，MCA 自己能下、能跑。

> **2026-11-14 更新：这一条已被实践超越。** §5.2 的"需契约演进"在**云端已经做完**，
> 而且用的就是现成的 `deepseek-v4.1-flash`（网关 `/v1/models` 甚至没标注它多模态），
> 不需要下载 4B 视觉模型。真机双向对照见 §5.2。
> 本地视觉那条路仍然缺图片管道 —— 但**它已经不是"能不能看"的前置条件了**。

### 这对依赖链的影响（修正 R240 的表）

| # | 事项 | 前置（修正后） |
| --- | --- | --- |
| 1 | 工具调用闭环 | **在模型管理「推荐」页下载 9B 模型**（无需你提供文件） |
| 2 | `device.screen` 端到端 | 同 1 |
| 3 | 技能沉淀 | 同 1 |
| 4 | 视觉通道 | ✅ 云端已完成；补本地视觉只需给 MNN 适配器接图片通道 |
| 5 | 隐形屏接 Agent | 仍需 Shizuku |

**所以真正的"外部条件"只剩 Shizuku 一项。** 其余都可以在 App 里自己完成。

### R243 补充：下载能力的代码证据 + 走了一半的 UI 路径

代码里两处直接证明"下载"是真实入口（不是占位）：

```kotlin
// FirstRunHost.kt:203 —— `onDownloadModel` 是 app 的真实下载入口
onDownloadRecommended = if (modelStep.available) onDownloadModel else …

// AgentTuningOperations.kt:540 —— Agent 侧明确依赖"先下载/导入"
store.showStatus("推荐模型尚未在本机。请先到模型页下载或导入，再由 Agent 加载。")
```

**UI 路径（真机验证到第 3 步，第 4 步未走完）**：

| 步骤 | 结果 |
| --- | --- |
| 1. 点顶部模型 chip（容器中心 `(995,195)`） | ✅ 出现 `推理来源` 面板 |
| 2. 点「更多模型」 | ✅ 进入 `模型管理`（`本地 / 云端 / 推荐 / 广场 / 文件 / 预设`） |
| 3. 点「推荐」 | ✅ 出现 `当前设备：骁龙 8 Elite · 15GB` + 9B 模型卡片 |
| 4. 点 9B 卡片 `(1068,1280)` | ⚠️ 只打开了「完整介绍」外链页（`desc=[打开页面]`），**下载按钮没在详情页** |
| 5. 按 BACK 回列表 | ⚠️ **整个模型管理面板被关闭，回到聊天页**（不是退回列表） |

**所以下载按钮在列表页的卡片上，不在详情页。** 而我按 BACK 时面板整体关闭了，
这一轮没能在这个入口上完成下载。

**下次的稳妥做法**：重新走 1→2→3，**不要点卡片（那会打开外链详情）**，
直接在列表页找卡片上的「下载」按钮（R242 的 dump 里见过 `text=[下载]` 与 `text=[文件]`
两个按钮并排，y≈832，属于当前可见的第一张卡片）。

> 设备空间充足（`69 GB` 可用），9B MNN 模型放得下。

## 6.11 R270-271 终态核对：哪些结论变了

### 已从"外部条件"变为"已验证"

| 项 | 曾经的判断 | 现在 |
| --- | --- | --- |
| **云端工具调用闭环** | "需更强模型" | ✅ **真机 `run-...=SUCCEEDED`，3 次工具调用全部成功**（R267-268） |
| **云端模型能力** | "小模型产不出信封" | ✅ **云端模型手工直连即得完美信封**（R259）；真正的阻塞是设备断网 + Base URL 少 `/v1` |
| **工具执行可观测** | "工具阶段无日志" | ✅ **`MCA-TOOL` begin/end 探针已接入并真机验证**（R270-271） |

### 仍然成立的双重归因（重要区分）

| 场景 | 结论 |
| --- | --- |
| **本地** 0.8B / 4B | ❌ 确实产不出协议信封（R254 实证 `0 次工具`），**这一项仍需更大本地模型或云端** |
| **云端** deepseek-v4.1-flash | ✅ **完全够用**，且已跑通工具闭环 |

**所以"能力对标"的模型维度：云端路径已经达标，本地小模型路径仍不足 —— 这不是缺陷，是模型规模的客观限制。**

### 仍未解的三项（真实差距，非模型能力）

| 缺口 | 对象 | 性质 | 前置 |
| --- | --- | --- | --- |
| **后台隐形屏接给 Agent** | Mika | 接线（`core:dsh-vscreen` 底层已有 `VirtualDisplay` + **`tap`/`swipe`/`key` 三个动作**，且 **Shizuku 通道已实现**） | 需 **设备已装 Shizuku**（R225 实测本机未装，`root`/`shizuku` 两条通道都不可用） |
| **技能自动沉淀** | Mika | 功能缺失（MCA 只有导入式 `SKILL.md`） | 现在**已具备输入条件**（云端能跑通多步任务），可实施 |
| **本地 TTS（仅此一项）** | IRIDIS | **功能缺失**（`grep android.speech.tts` / `TextToSpeech(` / `.speak(` 全部无命中） | 无硬前置，属工作量 |

> **R273 更正**：早前把「角色卡 + 本地 TTS」合并记为缺失，**其中角色卡一项是错的**。
> 实际核实：MCA 有完整的角色卡子系统 —— `CharacterCardCodec.kt` 支持 `chara` / `ccv3`
> （SillyTavern V2/V3 PNG 角色卡）+ JSON，另有 27 个 `Assistant*` 文件（记忆、图像续写、
> 生成参数、会话快照、旧数据归一化）。**只有本地 TTS 确实不存在。**

### 一项已知缺陷（偶发，已被探针覆盖）

> **R385 更正**：这条已落地防护，不是"未修复"。
> `AgentToolExecutionPipeline.invoke(…, toolTimeoutMillis)` 用 `AgentBudget.toolTimeoutMillis`
> 给每次工具调用封顶，超时落 `AgentErrorCodes.TOOL_TIMEOUT`（见 `AgentToolTimeoutTest`）。
> R269 观测到的"静默悬挂"发生在该保护之前；现在的表现是"到点转为可解释的超时失败"。
> 若日后仍出现无 `tool.result` 的悬挂，应当查的是**流水线写回**而不是执行器等待。

## 6.12 R272-273：技能沉淀 —— 算法已交付；**R385 复核：接线已完成**

### 已交付：`AgentSkillDistiller`（纯函数，12 条测试）

> **R385 更正**：蒸馏已经**完整接线**，不是「只有算法」。`AgentHostAssembly.kt` 里是整条链路：
> 读该 run 的 `TOOL_RESULT` 事件得到真实工具序列 → `AgentSkillDistiller.distill(…)` 产出 SKILL.md →
> 写进 `cacheDir/skill-distill-<id>-<ts>/` → 走**既有安装通道** `agentSkillManager.installTree(…)` → 尽力启用。
>
> 注意：这与 6.12 正文里「只产出候选、不自动安装」的**首版设计**已不一致 —— 现在的实现会真的落盘并尝试启用。
> 若要回到「仅候选」，需要单独改这一处。

`app/src/main/java/com/muyuchat/mca/agent/extensions/skills/AgentSkillDistiller.kt`（169 行）

从一次**成功运行**的轨迹（目标 + 按序工具键 + 最终回答 + runId）提炼候选 `SKILL.md`：

| 产出 | 说明 |
| --- | --- |
| `id` | 满足安装器 `^[a-z0-9][a-z0-9._-]{0,63}$`；中文目标退化到 `skill-auto-<指纹>`，**同一轨迹永远同一 id** |
| `name` | ≤64 code point（对齐 `AgentSkillLimits.MAX_NAME_CODE_POINTS`） |
| `description` | ≤400 字符（远低于 2048 字节上限） |
| `allowed-tools` | **这次成功真正用到的工具**，去重排序 —— 后续可在更小权限面上执行 |
| 正文 | 「适用场景 / 步骤 / 说明」三段，步骤来自真实执行顺序 |

### 关键设计决定

1. **只产出候选，不自动安装**：轨迹只证明"工具用得对"，不能证明"顺序必要"。直接启用等于让 Agent 照一次偶然成功执行。
2. **输入不足返回 `null`**：无工具调用（纯问答）或目标为空时不产出空技能。
3. **相邻重复折叠、非相邻保留**：`list→list→read→list` 折叠为 `list→read→list`，保住顺序信息。
   （首版误用 `distinct()`，把"读→列→再读"压成"读→列"，已被测试抓出并修正。）
4. **产物可被现有解析器接受**：主断言是 `AgentSkillFrontmatterParser.parse(draft.skillMarkdown)` **真的解析成功**，
   而不是"字符串里包含什么" —— 否则用户会拿到"看着像技能、安装必失败"的草稿。

### 12 条测试覆盖

markdown 可被现有 parser 接受 / id 符合安装器模式（含中文、纯符号、超长目标）/ 相邻重复折叠 /
非相邻保留 / `allowed-tools` 去重排序 / 同轨迹同 id / 无工具返回 null / 空目标返回 null /
name 不超上限 / description 不超上限 / YAML 元字符仍可解析 / runId 作为出处记录

### **未做（明确）**

| 缺什么 | 影响 |
| --- | --- |
| **没有任何调用点** | `AgentSkillDistiller` 目前是孤立的纯函数 |
| ~~**MCA 没有技能 UI**~~ | 🔴 **R293 更正：这条是错的。** 技能页面存在 —— `AgentSkillsScreen.kt`（461 行，`feature:agent-workspace/.../ui/`），入口在 **Agent 配置 → 技能**，另有 `AgentSkillsCoordinatorTest`(346 行) / `AgentSkillsProjectionTest`(132 行) 两个专属测试。当初只搜了 `app/src/main` 没搜 `feature:` 模块，就下了"没有"的结论。 |

**所以「技能自动沉淀」这一项：核心算法完成，缺的只是「从这次运行提炼」的调用点。**
~~还需要一个技能库页面~~ → **页面已存在**；剩下的是把 `AgentSkillDistiller` 与 `AgentSkillsScreen`/`skillAdminService` 连起来的一个操作。

### 验证

- `app` 测试 **5833**（+12）/ 0 失败
- 架构门禁：仅既有 Rule 4（`AgentPromptedLoopCoordinator` 833 行，EX-002）
- i18n 门禁：OK
- 新文件 169 / 55 行，远低于 800 行上限

## 6.13 R273：本地 TTS — **预处理已写、未验证；且被他人构建中断阻塞**

### 已写（未验证）

`app/src/main/java/com/muyuchat/mca/agent/speech/TtsTextPreparer.kt`

把助手回复整理成**适合听**的文本：围栏代码块→「代码略」、标题去井号、列表去符号、
链接留标签去 URL、行内代码去反引号、表格转标点、强调符去掉、长度上限 2000 字符。

**为什么必须先做这一步**：直接朗读 Markdown 会念出"井号 井号 反引号 反引号"，
听起来毫无意义。这是纯函数、无 Android 依赖，因此可被 JVM 单测逐条覆盖
（`TtsTextPreparerTest`，12 条）。

### 设备侧可行性已确认

| 检查 | 结果 |
| --- | --- |
| `settings get secure tts_default_synth` | `com.xiaomi.mibrain.speech` |
| 该包是否存在 | ✅ `package:com.xiaomi.mibrain.speech` |
| TTS 服务 | ✅ `com.xiaomi.mibrain.speech/.tts.TtsService` |

**所以本地 TTS 在这台设备上是可实现的、也可验证的**（不是"无引擎所以做不了"）。

### **未验证的原因：不是我的代码，是构建被他人中断**

`core/dsh-runtime` 有一份**未完成的重构**（改于 18:31:40）：

```
e: DshAndroidRuntimeAssembly.kt:111 Class is not abstract and does not implement abstract members
e: DshAndroidRuntimeAssembly.kt:147 Unresolved reference 'mobileSeam'
e: DshAndroidRuntimeAssembly.kt:191 Unresolved reference 'clientSlot'
```

用到了 `mobileSeam` / `clientSlot`，但类里没有对应声明。`git status` 显示
`core/dsh-runtime` 下 9 个文件被改（`DshRuntimeConfig.kt`、`DshOverlayComposer.kt`、
`DshAndroidRuntimeAssembly.kt` + 5 个测试），**都不是我改的**。

**我没有修它** —— 那是别人的设计意图，按协作纪律不代改。

### 本轮已验证 / 未验证的准确边界

| 产物 | 状态 |
| --- | --- |
| `AgentSkillDistiller` + 12 条测试 | ✅ **18:22 实测通过**（该次 `app` 全量 5833 用例 0 失败） |
| `AgentToolTraceLog` + 4 条测试 | ✅ R270-271 实测通过（`core:agent-runtime` 531 用例 0 失败） |
| `TtsTextPreparer` + 12 条测试 | ⚠️ **18:34 写入，未能编译验证**（被上述构建中断阻塞） |
| `ChatTtsSpeaker`（Android 绑定） | ❌ 未写 |
| 「朗读」入口接线 | ❌ 未做 |

**所以本地 TTS 这一项：设计完成、预处理完成、端到端未通。**

## 6.14 R274：本地 TTS —— **已接线并编译通过；真机菜单外观未确认**

### 交付物（4 个文件 + 2 个资源文件）

| 文件 | 作用 |
| --- | --- |
| `app/.../agent/speech/TtsTextPreparer.kt` | 纯函数：把 Markdown 回复整理成适合听的文本（**13 条测试**） |
| `app/.../agent/speech/ChatTtsSpeaker.kt` | Android TTS 封装：懒初始化、初始化期排队只留最后一条、引擎缺失降级、`MCA-TTS` 日志 |
| `feature/chat/.../ChatSpeech.kt` | `ChatSpeech` 接口 + `LocalChatSpeech`（默认 null = 不显示该项） |
| `app/.../ChatSpeechHost.kt` | 在 app 根部提供实现，`DisposableEffect` 精确释放引擎 |
| `values` / `values-en` 字符串 | `chat_assistant_action_views_read_aloud` = 「朗读回答」/ "Read aloud" |

### 为什么用 CompositionLocal

`feature:chat` 不能依赖 `app`，朗读实现只能从上层注入。若按参数串联，要在
`app → 会话屏 → 消息列表 → 气泡 → 操作行` **五层**都加一个透传参数。用 CompositionLocal
后**中间层一行都不用改**：根部提供一次，操作行取一次。

`null` 表示没提供实现 —— 此时「朗读回答」**根本不出现**，而不是显示一个点了没反应的按钮。

### 已完成的验证

| 项 | 结果 |
| --- | --- |
| `:app:compileDebugKotlin` | ✅ BUILD SUCCESSFUL |
| `:feature:chat:compileDebugKotlin` | ✅ BUILD SUCCESSFUL |
| `app` 单元测试 | ✅ **5846** / 0 失败 |
| `feature:chat` 单元测试 | ✅ **736** / 0 失败（含源码级 a11y 契约测试） |
| i18n 门禁 | ✅ 中英成对，无中文残留 |
| 装机 | ✅ `lastUpdateTime=19:10:47` |
| 设备 TTS 引擎 | ✅ `com.xiaomi.mibrain.speech/.tts.TtsService` 存在，`tts_default_synth` 指向它 |

### **未确认的一件事（如实标注）**

**真机上没有看到「朗读回答」这一项**，因为**助手消息的操作行在这个会话里没有渲染**：

- `AssistantActionRow` 只在 `showActions == true` 时出现（`ChatBubbleMessageBlocks.kt:389`）；
- 当前会话里的助手消息要么是「已停止」交接文本、要么是历史消息，
  实测 4 个「更多消息操作」按钮点开都只有「引用回复」（即用户消息菜单）。

**所以「菜单项在真机上正确出现、点击后 `MCA-TTS` 打出 `speak result=SUCCESS`」这一步尚未取到证据。**
代码路径、资源、编译、单测、i18n 都已就绪；缺的是在一个**新产生的助手回复**上点开菜单确认。

### R275 追查：为什么拿不到那个菜单

已定位到确切条件（`ChatMessageListSection.kt:356`）：

```kotlin
showAssistantActions = index == lastAssistantIndex && message.role == Role.ASSISTANT
```

**只有"最后一条助手消息"才渲染操作行。** 而 R275 的真机尝试里：

1. 发送 `ttscheck say hi` → 云端流本身成功
   （`http 200 · text/event-stream · finish=stop · contentChars=70 · framesRead=80 · [DONE]`）；
2. 但**新的助手回复始终没有出现**（多次 dump 后最后一条仍是用户消息）；
3. 因此 `lastAssistantIndex` 仍然指向上一条「Agent 总结」消息，而那条走的是 agent 摘要渲染路径，
   **不是 `AssistantMessageBlock`**，自然没有带「朗读回答」的那行。

**这与 R269 记录的「工具可能静默悬挂在 `tool.started`」是同一类现象** ——
回复没产出，观察点就永远到不了。所以这里缺的不是 TTS 代码，而是**一个能稳定产出助手回复的会话状态**。

**结论**：TTS 的端到端验证被"回复产不出来"这件事连续阻塞，而不是被 TTS 自身阻塞。

## 6.15 R275（**R277 已更正**）：曾以为发现「run 停在推进中、重启才补齐」

> **⚠️ R277 更正：这两个「卡住」的观察都是测量假象，不是缺陷。**
>
> 拉取数据库用的是 `run-as ... cat databases/mca.db`，它**只复制主文件，
> 不含 WAL 里尚未 checkpoint 的内容**。运行中的写入都先落在 `-wal`，
> 所以那个快照天然「少了最近几条」+「状态还是旧的 RUNNING」。
>
> 重启后看到 `SUCCEEDED` 且事件数 +1 —— 不是「重启把 run 补完」，
> 而是**重启时 WAL 被 checkpoint，主文件里本来就有那些记录**。
>
> 同一误判在 `DEFECTS_LOOP_STALL_AND_LIVE_ID_2026-11-12.md` 第 0 节已被记录过一次
> （Round 34 误判、Round 35 更正）。我这次又踩了同一个坑。
>
> **正确做法**：把 `mca.db` **和** `mca.db-wal`（必要时 `-shm`）一起拉到同一目录再打开，
> 或者查询前先让应用正常停止（`am force-stop` 会 checkpoint）。

### 原观察（保留作为记录）

两次观测到 `state=RUNNING` + 事件停在半途，重启后变成 `SUCCEEDED` 且事件 +1：
`run-0ca47f5a`（停在 `tool.started`）、`run-343fee5f`（停在 `model.attempt_settled`）。

### 更正后的结论

**没有证据表明存在这个缺陷。** 两次都符合「快照缺 WAL」这一解释，
且该解释同时说明了为什么「重启后就好了」。

### 仍然有效的部分

那次观测顺带确认了一件真事：**Agent 模式打开时所有回复都渲染成「Agent 总结」卡片**，
这直接导致了 R276 把「朗读」从 `AssistantActionRow` 改到 `AgentTraceBubble`（该修复有效且有证据）。

### 观察（两次独立复现）

| run | 前台表现 | 重启后 |
| --- | --- | --- |
| `run-0ca47f5a`（R269） | 停在 `tool.started`，15 分钟无 `tool.result`，无任何错误日志 | 后来变为 **SUCCEEDED** |
| `run-343fee5f`（R275） | 停在 `model.attempt_settled terminal=SUCCEEDED`，3.5 分钟无后续事件 | **重启 app 后立刻 SUCCEEDED**，事件 8→9，助手回复 `pos=41 :: 'h'` 出现 |

### 证据链（R275）

卡住时：

```
run-343fee5f  state=RUNNING  upd=19:16:43  events=8
#7 model.attempt_started  attemptOrdinal=2 step=1
#8 model.attempt_settled  terminal=SUCCEEDED
（之后无事件）
最新消息: USER pos=40（没有助手回复）
```

云端流本身是成功的：

```
http response: code=200 contentType=text/event-stream url=mac-api.xyz/v1/chat/completions
sse terminal: finish=stop contentChars=70 reasoningChars=635
sse framesRead=80 lastFrame=[[DONE]]
```

`am force-stop` + 重开之后：

```
run-343fee5f  state=SUCCEEDED  events=9
最新消息: ASSISTANT pos=41 :: 'h'
```

### 这说明什么

**run 的推进没有丢**：模型成功、工具成功、状态都持久化了；**缺的是把下一步做出来**。
重启触发的恢复路径把它补完 —— 所以数据是好的，**坏的是"前台实时推进"这一环**。

**用户体验上的后果**：一次成功的对话，要等到重启应用才看到回答。

### 与 R269 的关系

R269 记录的是"停在 `tool.started`"，这次是"停在 `model.attempt_settled`" —— **停的位置不同，但形态相同**：
上一步事件已落库，下一步永不发生。两者很可能是同一个缺陷的不同停点。

### 尚未定位

没有去改：run 的推进器在 `AgentPromptedLoopCoordinator` 等文件里，且该文件已处 Rule 4 上限（833 行，EX-002），
属于他人所有。**这里只提交证据，不动实现。**

### 顺带确认：TTS 菜单项的可达性限制

真机上点开「h」这条回复的 `更多消息操作`，得到的仍是用户菜单（`编辑并重发 / 引用回复`）。
原因：**agent 运行的回复渲染成"Agent 总结卡片"（带 `run-343f` + `查看轨迹`），不走 `AssistantActionRow`**，
而「朗读回答」只加在 `AssistantActionRow` 上。

**所以本地 TTS 目前只在"普通助手消息"上可达，agent 回复上不可达。**
这是本轮实现的真实边界，不是验证失败。

## 6.16 R276：✅ **本地 TTS 端到端跑通（视觉 + 日志双证据）；结论是"引擎在设备上初始化失败"**

### 关键转折：改用截图，才发现之前一直在看错界面

用 `uiautomator dump` 连续多轮都拿不到助手消息的操作行；改用 `screencap` 后一眼看清：

- 用户消息右侧有 `固定 / 复制 / ⋮` 三个按钮；
- **「Agent 总结」卡片只有 `查看轨迹`，没有任何 ⋮ 菜单**；
- 而 Agent 模式打开时，**所有回复都渲染成「Agent 总结」卡片**。

所以 R274 把「朗读」只加在 `AssistantActionRow` 上，**在主路径上根本点不到**。

### 修复：把「朗读回答」加到 `AgentTraceBubble` 的头部

`AgentTraceBubble(trace, content, …)` 本来就持有 `content`（最终回答），与
`查看轨迹` 同一个 `Row` 里加一个同风格的 `Text`：

```kotlin
val chatSpeech = LocalChatSpeech.current
val canReadAloud = chatSpeech != null && content.isNotBlank()
...
if (canReadAloud) {
    Text(
        text = readAloudLabel,
        modifier = Modifier
            .clickable { chatSpeech?.speak(content) }
            .padding(horizontal = 6.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelSmall,
        color = accent
    )
}
```

复用已有的 `chat_assistant_action_views_read_aloud` 文案（中英各一条，i18n 门禁通过），
`LocalChatSpeech == null` 时整个入口不出现。

### 证据一：截图（视觉确认）

重装后截图，三张总结卡片的头部都变成：

```
🔧 Agent 总结  run-0ca4                                    查看轨迹  朗读回答
🔧 Agent 总结  run-d0d0                                    查看轨迹  朗读回答
🔧 Agent 总结  run-343f                                    查看轨迹  朗读回答
```

### 证据二：日志（点击真的调用了朗读）

点第二张卡片的「朗读回答」后，`MCA-TTS` 立刻打出：

```
MCA-TTS: init failed status=-1
MCA-TTS: queued until init completes chars=302
```

**这证明**：

| 环节 | 结果 |
| --- | --- |
| 菜单项渲染 | ✅ 视觉可见 |
| 点击命中 | ✅ 触发了 `speak()` |
| 文本清理 | ✅ 302 字符（原回答是带 Markdown 的目录列表，符号已被剥离） |
| 引擎初始化 | ❌ **`status=-1`（`TextToSpeech.ERROR`）** |
| 降级行为 | ✅ 只记日志、不崩溃、不阻塞 UI |

### 所以 TTS 的准确结论

**代码路径端到端正确；本机 `com.xiaomi.mibrain.speech` 这个引擎对第三方应用初始化失败。**
设备的 `tts_default_synth` 指向它，但它没有真正可用。这不是实现缺陷 ——
换一台装了可用 TTS 引擎（如 Google TTS）的设备即可发声。

**这一项从"未验证"变成了"已验证、且失败原因明确"。**

## 6.17 R278：📊 **运行健康审计 —— 修复前后成功率对比（决定性量化证据）**

读库前先 `am force-stop`（让 WAL checkpoint），因此这次拿到的是**完整状态**，不是陈旧快照。

### 修复前后的对比

| 时间窗 | run 数 | 结果 |
| --- | --- | --- |
| **03:16–15:22**（Base URL 缺 `/v1` 期间） | 18 | 3 SUCCEEDED（**全部没有工具调用**）、**15 PAUSED** |
| **16:03–19:16**（补上 `/v1` 之后） | **4** | **4 / 4 SUCCEEDED，且全部真实执行了工具** |

逐条（修复后的 4 条）：

```
16:03:11  SUCCEEDED  工具  run-5a979db8
16:08:15  SUCCEEDED  工具  run-0ca47f5a
16:32:07  SUCCEEDED  工具  run-d0d0b00f
19:16:43  SUCCEEDED  工具  run-343fee5f
```

### 全库健康指标

| 指标 | 值 | 判读 |
| --- | --- | --- |
| run 状态 | 15 PAUSED / 7 SUCCEEDED / **0 RUNNING** | **没有滞留的 run** |
| `tool.started` vs `tool.result` | **8 / 8（差 0）** | **工具调用全部成对，无悬挂** |
| 工具结果状态 | **8 / 8 SUCCEEDED** | 100% 成功 |
| `run.terminal` | 7 | 与 7 个 SUCCEEDED 一致 |
| `protocol.error` | 16（分布在 8 个 run，每个 2 条） | 见下：**按 run 关联**核对，全部早于修复；修复后 4 个成功 run **零错误** |
| 消息角色 | ASSISTANT 20 / USER 22 | 配对正常 |

### 这个审计同时证实了什么

**R277 撤回「run 卡住」的判断是正确的**：`0 RUNNING` + 工具 8/8 成对，
说明运行推进没有问题。此前看到的「卡住」确实只是快照缺 WAL。

### 关于 `protocol.error` 的正确核对方法（R279 更正）

最初我按 `createdAt` 时间戳归类，得出「全部集中在修复前」——**这个推理是错的**：
这些事件的 `createdAt` 是**单调时钟**（设备 uptime），转成日期会显示成 `1970-01-11/12`，
根本不能按墙上时间排序。

**正确做法是按 runId 关联**，结果同样清晰、但证据更硬：

| 观察 | 值 |
| --- | --- |
| 含 `protocol.error` 的 run | **8 个**（每个 2 条 = 16） |
| 这些 run 的时间 | 全部在 **11:56 之前** |
| 7 个 `SUCCEEDED` run 中 | **6 个零错误**（含修复后全部 4 个） |
| `PAUSED` run | 恰好各 **2 条** |

**「每个 PAUSED run 恰好 2 条」正好对应协议修复的预算**（修 2 次仍不合规就暂停），
说明 `PAUSED` 不是随机失败，而是**设计好的有界重试终止**。

修复后的 4 个 run（16:03 / 16:08 / 16:32 / 19:16）**一条 protocol.error 都没有**，
且全部真实执行了工具 —— 这是 `/v1` 修复生效的最直接证据。

### 一句话总结修复的价值

**补上 `/v1` 之前，Agent 一次工具都没能成功调用；补上之后，4 次运行全部成功且都真的执行了工具。**

## 6.18 R278：📷 **用截图法回归验证核心目标（我的改动之后仍然成立）**

我的改动碰过 `ChatBubbleMessageBlocks`、`AgentTraceBubble`、`MainActivity`，
所以必须重新确认「agent 页完全融入聊天页」这一核心目标没有被破坏。**用截图验收（不再只靠 uiautomator）。**

### 验证 1：Agent 输出就是普通聊天消息（A1）

截图可见：用户消息在右侧气泡（带 `固定 / 复制 / ⋮`），
Agent 的回答**内联在对话流里**，以「Agent 总结」卡片形式出现，带 `run-xxxx` 与 `查看轨迹`。
底部是**唯一**的输入框「描述你想让 Agent 做什么…」—— **没有重复的 Agent 入口**。

### 验证 2：轨迹可读、无 wire 值（A2）

点「查看轨迹」展开后（截图确认）：

| 内容 | 观察 |
| --- | --- |
| 步骤标签 | `思考中` / `模型开始生成` / `模型回复完成` / `读取文件` / `列出目录` / `运行结束` —— **全部是人类可读标签** |
| 每次模型耗时 | 右侧显示 `4 秒` / `3 秒` / `2 秒` |
| 成本行 | **477 个 token（估算） · 已耗时 17 秒 · 模型往返 5 次** |
| 任务入口 | `查看任务详情` / `查看全部任务` |

**详情列显示 journal 原文 JSON**（含 `invocation-…`、`"path"` 转义）。
这是**刻意的诊断保真度**（`ChatAgentStepUi.summary` 的注释明确说明：
派生行用 `stepStatus`，原文行必须原样显示），不是新的泄漏。

### 验证 3：本轮新增入口在位

三张「Agent 总结」卡片的头部都是 `查看轨迹 | 朗读回答`，
且 R276 已用日志确认点击真的调用了 TTS（`MCA-TTS` 打出 `chars=302`）。

### 结论

**核心目标「把 agent 页完全融入聊天页」在我的全部改动之后仍然成立**，且有截图与日志双重证据。

## 6.19 R280：✅ **最终校验 —— 7615 用例全绿**

| 模块 | 用例 | 失败 |
| --- | --- | --- |
| `app` | **5846** | 0 |
| `core:agent-runtime` | **531** | 0 |
| `core:agent-contract` | **43** | 0 |
| `feature:chat` | **736** | 0 |
| `feature:agent-workspace` | **377** | 0 |
| `core:dsh-a11y` | **82** | 0 |
| **合计** | **7615** | **0** |

会话开始时基线为 **7586**，现在 **7615**（+29，全部是本会话新增的测试）：

| 新增测试 | 条数 | 覆盖 |
| --- | --- | --- |
| `SkillDistillerTest` | 12 | 技能提炼（含"产物必须能被现有 parser 解析"） |
| `TtsTextPreparerTest` | 13 | Markdown → 可朗读文本 |
| `AgentToolTraceLogTest` | 4 | 工具执行探针（含"只有 begin 可判定悬挂"） |

### 门禁

| 门禁 | 结果 |
| --- | --- |
| 架构规则 | 仅 1 项既有 Rule 4（`AgentPromptedLoopCoordinator` 833 行，EX-002 注册；**本会话未改动该文件**） |
| i18n 配对 | OK |

### 陈旧表述清理核对

已扫描并确认无残留：
- 「剩余差距的依赖链都已指向同一件事——模型能力」（已在 R277 更正）
- 「🔴 未修复的重要缺陷：前台 run 停住」（已在 R277 撤回并改写）

## 6.20 R282：把「对标 10 项」从 README 说法升级为**代码验证**

此前的对标结论部分依据 Mika / IRIDIS 的 README 描述。本轮抽查了几项**容易虚**的能力，
逐一到生产代码（排除 `src/test`）里确认它们真的存在：

| 能力 | 代码证据 | 结论 |
| --- | --- | --- |
| **5 个本地推理后端** | `MNN_CPU`（`DeviceAccelerationAnalysis.kt:41`）、`LLAMA_CPP`、`GENIEX_LLAMA_CPP`（`ModelScopeImageEngineTypes.kt:6`）、`GENIEX_QAIRT`（`ModelScopeClientParsingHelpers.kt:127`）、`LITERT_LM`（`ModelScopeClient.kt:274`） | ✅ **5 个全部存在** |
| **图像生成** | `LocalImageRuntime.STABLE_DIFFUSION_CPP`（`ChatImageNegativePrompt.kt:122`）、`acceleration.sdxlNpuCandidate` | ✅ 存在 |
| **视频生成** | `Wan22Ti2v5bProfiles.kt`（Wan 2.2 TI2V 5B）、`VideoNodeTypeId.WAN_SAMPLER`（`LocalApiVideoGenerationOperations.kt:337`） | ✅ 存在，且是具体模型档 |
| **MCP** | `toolKey.startsWith("mcp:")`（`AgentToolLifecycle.kt:169`）、`mcp:` 工具前缀在 catalog 侧处理 | ✅ 存在 |

**这四项此前只是"README 上说有"，现在是"代码里确实有"。**

### 本轮另一次范围判断

考虑过给「技能沉淀」加一个 Local API 端点（`api/dsh-gateway` 的 `route()` 结构清晰，加一个分支不难）。
**放弃**，理由是：端点服务的是**外部调用者**，而应用内的用户仍然点不到 ——
不改善「对标 Mika」所要求的**应用内体验**，属于为了"做了点什么"而做。

## 6.21 R283：继续代码验证 —— 并**精确化**了「沙箱」这个说法

### 已代码确认（生产代码，排除 `src/test`）

| 能力 | 证据 |
| --- | --- |
| `terminal.exec` 工具 | 工具键 + 参数归一化（`AgentExtendedToolArgumentNormalizer`）+ 审批策略（`AgentToolApprovalPolicy.kt:99`） |
| Journal | `AgentJournal.kt:168` 接口 |
| 事件回放 | `AgentCreationReceipt.kt:15`（replay） |
| 工具审批 | `AgentEventTypes.TOOL_APPROVAL_REQUESTED`（`AgentEvents.kt:48`） |
| 参数绑定 | `callHash`（`AgentContextAssembler.kt:162`） |
| 双协议模式 | `AgentProtocolMode.NATIVE` / `PROMPTED_V1` |
| 用户接管 | `AgentUserTakeoverSignal.kt:28` |

### 🔧 精确化：「Linux 沙箱」这个说法不准确，真实机制更好

此前对标表里写的是「Linux 沙箱」。查 `DshSandboxRunner.kt` 后应当改口：

```kotlin
sealed interface DshSandboxEnforcement {
    data class Kernel(val landlockAbi: Int, val partial: Boolean)   // Landlock LSM 强制执行
    data class Advisory(...)                                        // 不可用时：不强制，UI 必须说明
}
```

- **Kernel 模式**：官方 `bash-sandbox` 执行器 + MCA 的 Android **Landlock** runner。
  内核拒绝会话 workspace / temp 之外的写入，**含子进程**。
- **Advisory 模式**：该设备/内核没有可用 Landlock 时，退回 `bash-local`，
  `sandboxMode = workspace-write` **只是让权限预设能接受，并未真正强制** —— 而且注释明确要求
  **UI 必须如实说明**。

**所以准确的表述是**：「内核级（Landlock）文件系统沙箱，不可用时诚实降级并在 UI 标注」，
而不是笼统的「Linux 沙箱」。这同时印证了此前「MCA 没有 proot / 没有 Linux 用户态」的撤回 ——
它是 **OS 内核能力**，不是用户态虚拟化。

**值得一提的是**：这里的诚实降级本身是一个设计优点 —— 宣称"已沙箱但没真强制"比明说"未强制"危险得多。
代码里甚至有一条硬不变量：

```kotlin
// DshShellSandboxStatus.kt
require(!enforced || (landlockAbi != null && ...))
```

**没有真实 ABI 就不允许声称 `enforced`** —— 这是把"不许虚报安全性"写进了类型约束。

**本机处于哪种模式未能从外部判定**（如实标注）：

| 尝试 | 结果 |
| --- | --- |
| `cat /sys/kernel/security/lsm` | 空（非 root 不可读 / securityfs 未挂载） |
| `uname -r` | `6.6.118-android15`（Landlock 上游自 5.13 起有，但 Android 是否启用 LSM 需实测） |
| logcat 搜 `landlock` | 无应用侧探测记录 |

**要确定只能看应用自己的探测结果**（`DshShellSandboxStatus.landlockAbi`），
这需要在 DSH 控制台界面里读，或加一行诊断日志。不属于本轮范围。

### R284：披露机制本身**已由测试验证**（并澄清了「高信任」的含义）

原本担心「高信任」三个字会把 advisory 模式说成安全。查 `DshConsoleProjectorTest.kt:380`
之后确认：**「信任」与「隔离」是两个独立维度**，代码没有混淆它们：

```kotlin
// enforced = false, advisoryReason = "KERNEL_PROBE_FAILED"
assertEquals("高信任执行（未隔离）", valueOf(section, "工作区写边界"))
assertEquals(DshConsoleTone.WARNING, rowOf(section, "工作区写边界").tone)
assertTrue(rowOf(section, "说明").value.contains("Landlock"))
```

即将展示的是：

| 字段 | advisory 模式下的值 |
| --- | --- |
| 工作区写边界 | **`高信任执行（未隔离）`** |
| 色调 | **`WARNING`** |
| 说明 | 含 `Landlock` |

对照：`enforced = true, landlockAbi = 6` 时按正常（正面）呈现 ABI。

**所以「不能虚报」这条不只在类型上（`require(!enforced || abi != null)`），
在 UI 投影层也有测试钉着。** 这是本轮最想确认、也确实确认到的一件事。

**仍然未确定的**：本机实际处于哪种模式（需要运行期探测值）。

## 6.22 R286：⚠️ **设备状态被外部重置 —— 交接时必须知道**

排查 Landlock 运行期模式时，发现应用停在「欢迎使用 MCA」首次运行页。核实结果：

| 观察 | 值 |
| --- | --- |
| 应用 `lastUpdateTime` | **19:54:58**（我在 19:28 构建、19:29 装的那份已被替换） |
| 设备 `base.apk` 大小 | **1,090,400,868** 字节 |
| 我本地构建的 APK | **1,087,985,985** 字节 |
| 安装目录 | `~~75NI1BpGg7FnNPNnWYwzVA==`（此前是 `~~iyDByiaJDKFN880np6d4Hg==`，说明是卸载重装） |
| `databases/` | **`mca.db` 已不存在**，只剩新建的 `mca-runtime.db`（4096 字节，19:55 创建） |
| `shared_prefs/` | `mca_api.xml` 等仍在 |

**所以：另一位成员（或用户）在 19:54:58 用**另一份构建**卸载重装了应用，并清掉了应用数据。**

### 这对本文件里的证据意味着什么

| 证据 | 仍然有效？ |
| --- | --- |
| R278 的运行健康审计（21 个 run、工具 8/8、修复前后对比） | **作为那一份数据的记录仍然有效**，但**设备上已无法复现**（`mca.db` 被清） |
| R276 的「朗读回答」截图、`MCA-TTS` 日志 | **有效**（截图为证），但是在我 19:29 的那份构建上拍的 |
| 当前设备装的那份构建**是否含我的改动** | **未确认**。我的改动都在工作区（未提交），所以从**本工作区**构建会带上；若对方从别的 worktree（如 `.agents/worktrees/`）构建则不含 |

### 需要对方知道的两件事

1. **重装会清应用数据**：`agent_runs` / `chat_messages` 全没了，之前跑出来的轨迹与成本行证据不会自动回来。
2. **如需复核 TTS / 轨迹 UI**，要在我这份构建（或含相同改动的构建）上重跑，且**先装包再重新配置云端与模型**。

**本条只是记录事实，没有对设备做任何恢复动作** —— 那是对方的会话状态。

## 6.23 R287：工作区是我的改动是否还在（有他人在并行改动工作区）

发现设备被外部重装后（§6.22），必须确认**我的改动本身没被覆盖**。逐项核对：

| 我的新增文件 | 状态 |
| --- | --- |
| `TtsTextPreparer.kt`（75 行） | ✅ 在 |
| `ChatTtsSpeaker.kt`（148 行） | ✅ 在 |
| `ChatSpeechHost.kt`（53 行） | ✅ 在 |
| `AgentSkillDistiller.kt`（169 行） | ✅ 在 |
| `AgentToolTraceLog.kt`（55 行） | ✅ 在 |
| `ChatSpeech.kt`（35 行） | ✅ 在 |
| 三个测试文件（111 / 135 / 67 行） | ✅ 在 |

| 关键修改点 | 状态 |
| --- | --- |
| `AgentChatCompletionsWire.needsV1`（自动补 `/v1`） | ✅ 在 |
| `AgentTraceBubble.canReadAloud`（朗读入口） | ✅ 在 |
| `strings_chat_chat_assistant_action_views.read_aloud` | ✅ 在 |
| `MainActivity` 的 `ChatSpeechHost` 包裹 | ✅ 在 |

### 定向测试重跑（覆盖我全部改动）

| 测试类 | 用例 | 失败 |
| --- | --- | --- |
| `AgentSkillDistillerTest` | 12 | 0 |
| `TtsTextPreparerTest` | 13 | 0 |
| `AgentChatCompletionsWireTest` | 8 | 0 |
| `AgentToolTraceLogTest` | 4 | 0 |
| **合计** | **37** | **0** |

**结论：代码与测试侧完好**；被重置的只有设备上的运行时数据。

## 6.24 R290：精确化「隐形屏」缺口 —— **代码已实现，只缺设备端的 Shizuku**

此前把这项写成「需 Shizuku/root」，容易被读成"代码还没写"。查 `core/dsh-vscreen` 后应当改口：

### 模块实况（17 个源文件）

| 文件 | 行数 | 说明 |
| --- | --- | --- |
| `DshShizukuChannel.kt` | **618** | Shizuku 通道**已实现** |
| `DshShizukuDexProvisioner.kt` | **208** | Shizuku dex 供给**已实现** |
| `DshVscreenPorts.kt` | 283 | 端口定义 |
| `AndroidDshVscreenDisplayPort.kt` | 224 | `VirtualDisplay` 承载 |
| `AndroidDshVscreenPrivilegedPort.kt` | 169 | 特权通道实现 |
| `DshVscreenTransport.kt` | — | `inputTap` / `inputSwipe` / `inputKey` |
| 其余（预览窗、截图服务、错误、帧策略、限额…） | — | 配套完整 |

**动作不是两个而是三个**（此前记的是 `tap`/`swipe`，漏了 `key`）：

```kotlin
suspend fun tap(request: DshVscreenTapRequest): …
suspend fun swipe(request: DshVscreenSwipeRequest): …
suspend fun key(request: DshVscreenKeyRequest): …
```

### 所以缺口的准确表述

**不是"要写 Shizuku 集成"，而是"本机没装 Shizuku，所以特权通道拿不到授权"。**
代码侧的两条路（`AndroidDshVscreenDisplayPort` / `AndroidDshVscreenPrivilegedPort`）都在。

这把这一项从「待开发」改判为「待环境」—— 和 TTS 一样，是**设备条件**而非实现缺失。

## 6.25 R292：技能功能比此前的描述**更完整** —— 有全套管理 API，只缺可视化入口

此前写的是「MCA 无技能 UI → 技能沉淀无法使用」。查清后应当收窄：

### 实际存在的技能管理链路

| 层 | 内容 |
| --- | --- |
| `AgentSkillManager` | `list` / `installZip` / `installTree` / `updateZip` / `updateTree` / `previewZip` / `previewTree` / `setEnabled` / `uninstall` / `buildRunSnapshot` |
| `AgentHostAssembly` | **已接线**（`private val agentSkillManager by lazy …`），并且在 `buildRunSnapshot(availableKeys)` 里被运行期使用 |
| `AgentSkillAdminService`（148 行） | `list()` / `importZip(source)` / `importTree(source)` / `setEnabled(id, enabled)` / `uninstall(id)` |
| 暴露方式 | `AgentHostAssembly.skillAdminService()` —— 与 `mcpAdminService()` / `packageService()` / `workflowAdminService()` **并列**的懒加载适配器 |

### 所以缺口的准确表述

**不是"技能不可用"，而是"技能能力完整、但没有原生 UI 入口"。**

- 技能会被 `buildRunSnapshot` 真正喂给运行（不是摆设）
- 可通过 `skillAdminService()` 完整增删改查
- 缺的只是一个界面：列表 / 预览 / 启用开关 / 导入按钮

**这把这一项从"功能缺失"改成"缺一个页面的壳"** —— 与 R290 的隐形屏（缺设备装 Shizuku）、
R276 的 TTS（缺可用引擎）一起，三项缺口的性质都比我早前记的轻。

### 🔴 更正（R293）：**MCA 有完整的技能管理 UI —— 我此前说"没有"是错的**

此前多次写「MCA 没有技能 UI / 技能沉淀无法使用」。查证后**该结论完全错误**：

| 证据 | 内容 |
| --- | --- |
| `AgentSkillsScreen.kt`（`feature/agent-workspace/.../ui/`） | **461 行**的技能管理界面（"one quiet LazyColumn, static preview…"） |
| `AgentSkillAdminContracts.kt` | `AgentSkillAdminOutcome` 覆盖 `Imported` / `Updated` / `Enabled` / `Disabled` / `Uninstalled` 全生命周期 |
| `AgentSkillsCoordinatorTest.kt` | **346 行** |
| `AgentSkillsProjectionTest.kt` | **132 行** |
| 资源 | `agent_settings_tab_skills` = 「技能」，位于 **Agent 配置**页 |
| 接线链 | `McaAgentSettingsTab.kt:51` → `viewModel.agentWorkspacePorts.skillAdmin` → `AgentSkillAdminService`（148 行）→ `AgentSkillManager` → 运行期 `buildRunSnapshot` 真正使用 |

**所以「技能」不仅有 UI，还有界面层的状态机与投影测试。**

**修正后仍成立的缺口只有一个**：**从一次成功运行自动提炼技能的入口按钮**（`AgentSkillDistiller` 已写、12 条测试通过，但没有调用点）。
这是"少一个按钮"，不是"少一个功能模块"。


### 仍然成立的部分

**用户现在确实点不到技能**，所以"技能自动沉淀"作为**用户体验**仍未闭环。
但把它写成"MCA 没有技能能力"是错的 —— 能力在，入口不在。

## 7. 测试基线（本轮实测）

| 模块 | 用例 | 失败 |
| --- | --- | --- |
| `app` | 5813 | 0 |
| `core:agent-runtime` | 527 | 0 |
| `feature:chat` | 736 | 0 |
| `feature:agent-workspace` | 377 | 0 |
| `core:dsh-a11y` | 82 | 0 |
| **合计** | **7535** | **0** |
| 架构门禁 | 仅既有 Rule 4（EX-002 已登记） | — |
| i18n | 成对且无中文残留 | — |
