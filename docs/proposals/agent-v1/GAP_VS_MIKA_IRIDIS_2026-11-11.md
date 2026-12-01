# 与 Mika / IRIDIS 的能力差距（本机 Agent 视角）

- 记录时间：2026-11-11 · 基线 `bca92bc8`（见 [本机 Agent 完成情况审计](AGENT_COMPLETION_AUDIT_2026-11-11.md)）
- 对比对象（外部项目，非本仓库）：
  - **Mika** — <https://github.com/wangzan101/Mika>：以「操作任意 App」为核心的手机 Agent（后台屏幕、内置浏览器、定时/条件任务、长按语音、Ask/Autonomous 两档、Linux 沙箱、CLI/MCP 接入）
  - **IRIDIS** — <https://github.com/WWRJ3321/IRIDIS>：一站式安卓本地 AI 平台（llama.cpp/MNN/LiteRT-LM/GenieX 四引擎、角色卡、智能体、记忆与知识库、本地生图、离线语音与翻译、局域网 API）
- 判定口径：只用**我们代码里能证实的**现状；对方能力以各自 README/功能文档为准。凡我方写着「未核实」的，都表示只看到代码痕迹、没有运行证据。

---

## 1. 一句话结论

**我们不是「功能少」，而是「手机 Agent 的产品闭环薄」。**

- 论引擎、安全模型、工作流、数据恢复、模型生态，我们明显**强于**这两家；
- 论「让一个普通用户在手机上把事做完」的闭环（后台操作、多任务、语音、接管、可达的细节视图、定时条件任务、脚本沙箱），我们**系统性落后于 Mika**，语音与离线语音/翻译落后于 IRIDIS；
- 再加上完成情况审计里那批硬伤（5 条红测试、app 层 0 结果、真机 0 证据、无新 release），**差距当前不是被代码限制，而是被「没跑通、没验收」限制**。

---

## 2. 总表

评级含义：❌ 缺 ｜ 🟡 有但弱/未验证 ｜ ✅ 对齐或领先

| 维度 | Mika | IRIDIS | 我们（现状 + 证据） | 评级 |
| --- | --- | --- | --- | --- |
| 后台屏幕操作（不抢用户屏幕） | ✅ 独立后台屏幕，用户在别的 App 里照常打字 | ❌ 无（GUI 智能体仅测试） | ❌ Kotlin Agent **完全不使用虚拟屏**（`app/.../agent/` 无 `DshVscreen` 引用）；屏幕动作走 `DshA11yController` 操作真实屏 | ❌ |
| 多任务并发 | ✅ 多任务并行 + 同 App 互斥排队（"Waiting for another task to finish with…"）+ 互相等待即时检出 | ❌ | 🟡 **单执行槽**（`AgentOwnerExecution.kt:63-69`，1 active + waiting 队列），无 per-App 锁、无死锁检测、无并发可见面 | ❌ |
| 每步可展开、运行中可看过程 | ✅ 每步可点开看点了什么/输入什么/结果；"View process" 运行中持续追加 | 🟡 | 🟡 有 `AgentTimelineRowItem`、`AgentStepTitle`、live-run 卡（`AgentLiveRunCard`），**但详情/时间线页随入口删除而不可达**（`AgentWorkspaceRoute.kt:96-99`） | 🟡 |
| OCR 兜底（自绘 UI / 无标签控件） | ✅ APK 内置文字识别 + 视觉模型从截图找控件（双路） | ❌ | ❌ **无任何 OCR**（无 ML Kit / Tesseract / TextRecognition 引入）；只有 a11y 树 + `AgentScreenImageCodec` 截图给视觉模型 | ❌ |
| 用户接管（登录/验证码/支付） | ✅ 触发通知→用户在主屏完成→交回→复查后继续 | ❌ | 🟡 只有一次性审批（`AgentPermissionBroker`：invocationId+argsHash+schemaHash+resourceFingerprint+runEpoch+policyVersion，TTL 5min）——**审批 ≠ 接管**，没有「人做完交回」的会话语义 | 🟡 |
| 审批分档 | ✅ Ask（默认，仅花钱确认）/ Autonomous | ❌ | ✅ ALLOW / ASK / FORBID 三档 + per-tool 覆盖 + 三预设（`AgentToolApprovalPolicy.kt`） | ✅ |
| 运行中插话 | ✅ 读到下一步之前 | ❌ | ✅ `AgentInterjectionQueue`（step 边界 drain）+ `AgentControlProtocol.UserInterjection` | ✅ |
| 撤回/编辑已排队消息 | ✅ 长按撤回或编辑（模型取走前） | ❌ | ❌ 无对应实现（只有插话队列，无撤回/编辑入口） | ❌ |
| 停止后 wrap-up + 继续 | ✅ 说清做了什么/看到什么/还剩什么，"continue" 续跑 | ❌ | ✅ `AgentStopHandoff`(didWhat/sawWhat/leftToDo) + `AgentContinuePlanner`（仅 PAUSED 可续，超 2000 字截断；`5ff6e477` 接进聊天） | ✅ |
| 内置浏览器 | ✅ 后台打开、真实点击/键盘、桌面模式、读页面文本+页面自身收到的数据、下载上传、登录持久化、限速与反爬识别后交还用户 | ❌ | 🟡 有真实浏览器（`AgentBrowserTool` 驱动 DSH browser session，支持 open/read/click/type/scroll/tabs）；**登录持久化、下载上传、反爬识别未核实** | 🟡 |
| 定时 / 条件任务 | ✅ 提醒、周期、**与上次比较**的条件（如"降幅超过 50"）、每天最多一次、下次三次预览、多时刻、暂停、对话内编辑 | ❌ | 🟡 `WorkflowScheduleService`（list/save/remove + `wakeArmed` + `latestMissedOccurrence` + 错过补跑），**无「与上次比较」条件、无下次预览、无对话内编辑** | 🟡 |
| 语音输入/免提 | ✅ 长按说话、上滑发送或取消、胶囊长按说话、STT 供应商可选 | ✅ 离线 ASR/TTS、免提对话 | ❌ **零**（全仓无 `SpeechRecognizer` / `TextToSpeech` / `android.speech` 引用） | ❌ |
| 本地翻译 | ❌ | ✅ 当前模型或 Bergamot 离线包 | 🟡 `OfflinePromptTranslationOperations`（提示词翻译，非通用翻译；无 Bergamot） | 🟡 |
| 记忆 | ✅ 显式记忆、**加密存储**、可查看编辑删除、不存密码 | ✅ 长期记忆 | 🟡 memory v2（抽取/选择/排序/预算）+ 知识库检索；**未加密**（`app/.../agent/memory/` 无 `Cipher`/`keystore`） | 🟡 |
| 沙箱脚本 | ✅ 每会话 Linux workspace：Python/Node/shell、文件处理、产物落 Download、联网开关、代理、空间管理、终端 | ❌ | 🟡 Agent 终端是 **argv-only 白名单**（无 Python/Node，`AndroidAgentTerminalSandbox`）；完整 Ubuntu 只在 DSH lane（proot，真机第 6 步受 W^X 限制） | 🟡 |
| 电脑侧接入 | ✅ CLI+Skill、MCP（USB/ADB token、Wi-Fi） | ✅ 局域网 API（OpenAI/Ollama 兼容） | 🟡 Local API 有 `/v1/chat/completions`、`/v1/models`（无 Ollama 兼容 `/api/*`）+ A2A（Operit 形状）；**无 CLI/Skill 包** | 🟡 |
| 每任务可观测 | ✅ 一行总结（总时长/模型往返/token/首响应）+ token 用量按日/供应商/模型 | ❌ | 🟡 有 step title、live 卡计时、"静默多久"、MCA-SEND 三段日志；**无 token 用量面板、无每任务统一汇总视图** | 🟡 |
| 角色卡 / 世界书 | ❌ | ✅ SillyTavern V2/V3（PNG/JSON/CHARX）导入导出、开场白、关键词世界书 | ✅ 助手/角色卡导入 + `WorldBookStore` + `GenerationPresetTavernAdapter`（导出边界未核实） | ✅ |
| 引擎 | 云/本地服务（不自带引擎） | llama.cpp / MNN / LiteRT-LM / GenieX + Hexagon，CPU/GPU/NPU 自选 | ✅ llama.cpp / MNN / QNN / LiteRT（Qualcomm V79）+ 图像/视频生成栈（远超 IRIDIS） | ✅ |
| 局域网 API | ❌ | ✅ OpenAI/Ollama 双兼容 | 🟡 OpenAI 兼容，无 Ollama | 🟡 |
| 交付形态 | ✅ 有 APK + CI + 安装向导（含"让电脑上的 AI 代理帮我装"） | ✅ 有 APK + 7 个 release + 7 种界面语言 | ❌ 无新 release APK（最新 11-09）；`assembleRelease` 16:26 FAILED；i18n 迁移中（7 语言尚未完成） | ❌ |

---

## 3. 差距分三层

### 第一层：结构性差距（不是补 bug 能解决的，是产品架构选择）

1. **「后台屏」不存在。** Mika 的整套体验（用户继续用手机、多任务、live view、完成后 App 留在原页）都建立在「独立后台屏幕」上。我们有 vscreen 模块，但那是 **DSH lane** 的资产，Kotlin Agent 一行都没用。要追平，等于给 Agent 增加一套「操作面」抽象（真实屏 a11y vs 虚拟屏），并把工具层改成按 run 选择操作面——这是 ADR 级改动。
2. **调度是单槽。** Mika 天然多任务（并发 + 同 App 互斥 + 死锁检测 + 排队文案）。我们的 `1 active / 5 waiting` 是 ADR 0002 的刻意选择（省资源、可核账），但**在产品上表现为「第二个任务不开始」**——这正是今天 diag 线反复撞的那堵墙。要追平需要 per-App 资源锁 + 并发上限 + 可观测的并发面。
3. **信息架构刚被砍。** Mika 的「Running / Background screens」侧栏、每步可展开、"View process"，本质是**运行态可见性**。我们刚把独立工作区入口删了（`c9cea6b3`），导致详情/时间线/审批/模型选择全部不可达 —— 在「可观察」这一项上是**净退步**，不是持平。

### 第二层：能力缺失（可独立补齐）

4. **语音全缺**（Mika 长按说话 + 胶囊说话；IRIDIS 离线 ASR/TTS/免提）。这是移动端 Agent 的最高频交互，我们零实现。
5. **OCR 兜底缺失**（Mika 双路：内置 OCR + 视觉模型）。我们的 a11y 树遇到自绘 UI 就瞎，只能靠视觉模型兜，成本和时延都高。
6. **接管语义缺失**（登录/验证码/支付）。Mika 有完整「通知→人接手→交回→复查」流；我们只有「批准/拒绝」，人做完事回不到同一个 run。
7. **条件型定时任务缺失**（与上次比较、每天最多一次、下次预览、对话内编辑）。我们只有静默 RRULE + wake。
8. **排队消息撤回/编辑缺失**（Mika 可长按撤回/编辑，模型取走前）。我们只有插话。
9. **记忆未加密**（Mika 加密存储）。
10. **可观测面板缺失**（每任务汇总 + token 用量按日/供应商/模型）。
11. **电脑侧接入弱**：无 Ollama 兼容、无 CLI+Skill 包（Mika 有；IRIDIS 有 Ollama）。
12. **脚本沙箱弱于 Mika**（无 Python/Node；DSH 的 Ubuntu 容器属另一 lane 且真机受阻）。

### 第三层：我们反而领先的地方（不要为了「对标」丢掉）

- **审批与安全模型**：Mika 只有 Ask/Autonomous 两档；我们有 ALLOW/ASK/FORBID + per-tool 覆盖 + 冻结绑定（invocationId/argsHash/schemaHash/resourceFingerprint/runEpoch/policyVersion）+ 一次性 CAS + TTL + egress 白名单。
- **工作流图**：节点化 + checkpoint + 恢复 + 补偿节点，Mika 只有定时任务，IRIDIS 无工作流。
- **数据与恢复**：任务包导入导出、事务式备份、启动恢复对账、破例隔离。
- **模型生态**：模型市场/推荐/量化/多后端 + 本地生图/视频（IRIDIS 只有 SD1.5 级别）。
- **技能/工具包/MCP/记忆分层**的工程化程度高于 Mika 的「knowledge md + skills 目录」。

---

## 4. 如果只做五件事，按投入产出排序

| 顺序 | 动作 | 对应差距 | 成本 |
| --- | --- | --- | --- |
| 1 | **把运行态可见性接回来**：详情页/时间线/审批 sheet/任务列表接进聊天侧（或恢复入口）。这是「我们刚退步」的那一项，也是用户感知最强的 | 第一层第 3 点 | 小（代码全在，只缺一个调用点：`initialTaskId` 或 `ChatAgentTaskListPage` 接线） |
| 2 | **多任务并发 + per-App 互斥 + 排队文案**：把单槽改成「1 active + N 并行 + 同 App 排队」，并给出「等待另一个任务用完 X」的可见状态 | 第一层第 2 点 | 中（涉及 `AgentOwnerExecution` 调度与 ADR 例外） |
| 3 | **语音输入**：长按说话（系统 STT 起步）、胶囊长按说话、上滑发送/取消 | 第二层第 4 点 | 中（离线 ASR 需模型资产，先做系统 STT） |
| 4 | **OCR 兜底**：接一个随包 OCR（或复用视觉模型的两段式：截图→OCR→点击坐标），补自绘 UI 可操作性 | 第二层第 5 点 | 中 |
| 5 | **接管语义 + 条件型定时**：登录/支付「人做完交回」的 run 语义；定时任务补「与上次比较/每天最多一次/下次预览」 | 第二层第 6、7 点 | 中大 |

**不建议现在做的**：后台虚拟屏（第一层第 1 点）——它是 Mika 全部体验的地基，但对我们等于重做操作面抽象；在没有真机验证能力（当前 0 真机证据、无 release 包）的情况下，贸然上马只会复制今天「改了 15 轮、根因没抓住」的局面。先做 1–3，把「能验证」这件事本身修好，再谈后台屏。

---

## 5. 一个必须说清的判断

今天审计的结论是：我们没有真机证据、5 条红测试、无 release 包。在这种情况下与 Mika/IRIDIS 比「还差在哪」，**最诚实的答案是：差距的很大一部分不在功能表上，而在「我们没有能力证明自己做到了」。**

- Mika / IRIDIS 都有 release APK 和 CI，用户装得上、跑得通；
- 我们连「一个干净基线 + 一次真机全流程」都还没有（`-AgentTests` 首模块失败即中断、app 层 1,402 个用例 0 结果、最新真机截图是 10-20 的手工图）。

所以对标顺序建议是：**先交付可验证的闭环 → 再补产品差距**。否则每一条「已实现」都会像今天这 5 条红测试一样，看起来做了、实际没人能确认。

---

## 6. 证据索引

- 单槽调度：`core/agent-runtime/.../run/AgentOwnerExecution.kt:63-69`
- 屏幕操作走 a11y：`app/.../agent/tools/AgentAppLauncher.kt:10-16`、`AgentScreenTool.kt`、`AgentScreenImageCodec.kt`
- 虚拟屏只在 DSH lane：`core/dsh-vscreen/`、`app/.../composition/DshCapabilityAssembly.kt:205,731`
- 浏览器：`app/.../agent/tools/AgentBrowserTool.kt:40-67`（驱动 `DshBrowserCall`）
- 插话：`core/agent-runtime/.../run/AgentInterjectionQueue.kt`、`AgentControlProtocol.kt:173-186`
- 停止交接/续跑：`app/.../AgentStopHandoffWriter.kt`、`AgentContinuePlanner`
- 审批：`app/.../agent/security/AgentToolApprovalPolicy.kt:97-110`、`AgentPermissionBroker.kt`
- 定时：`app/.../agent/workflow/WorkflowScheduleService.kt:164`、`WorkflowScheduleTrigger.kt:81`
- 语音/OCR 缺失：全仓 `git grep -E 'SpeechRecognizer|TextToSpeech|mlkit|tesseract'` 零命中
- 记忆未加密：`app/.../agent/memory/` 无 `Cipher`/`keystore`
- Local API：`api/local/.../LocalApiCapabilityRegistryEndpoints.kt:22,31`（无 `/api/chat`、`/api/tags`）
- 入口删除导致不可达：`app/.../AppTab.kt:14-17`、`feature/.../AgentWorkspaceRoute.kt:68,96-99,253`
