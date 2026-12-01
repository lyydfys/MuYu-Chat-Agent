# Agent/聊天融合线：清理待办与已知债务

记录时间：2026-11-11 · 基线 `bca92bc8` + 本轮工作区
用途：把"存在即未完成"的东西**显式列出来**，避免被当成已完成；每项都写出正确改法与退出条件。

---

## P1：`RoomAgentTaskLoader` 的 14 处硬编码中文状态标签

- 位置：`app/src/main/java/com/muyuchat/mca/agent/projection/RoomAgentTaskLoader.kt:55-70`
- 事实：`statusLabelOf()` 直接把 `AgentDisplayStatus` 映射成中文字面量（"进行中"/"等待你授权"/"失败"…）。全仓 i18n 迁移正在进行，新写的 `agent/notify` 已全部走资源，这里不一致。
- 为什么不能简单换 `stringResource`：它是 **suspend 数据层**（`app/.../agent/projection/`），没有 `Context`，也不该拿；且这段代码位于 Rule 12 允许区，塞 UI 查找会把数据层再变成 UI 层。
- 正确改法（跨层契约调整）：
  1. `ChatAgentTaskUi.statusLabel: String` → `statusToken: String`（原始的 `AgentDisplayStatus` wire token）；
  2. `feature:chat` 的渲染侧（`ChatAgentTaskListPage` / `ChatAgentTaskOverlays`）用 `stringResource` 把 token 映射到新资源键（`values` + `values-en` 成对）；
  3. 未知 token 的回退保持现状：显示原始 token（便于诊断），不要折叠成"未知"。
- 影响面：`ChatAgentTaskUi`（中立模块）、chat 渲染 2 处、app loader、既有测试。
- 退出条件：数据层不再产出任何用户可见文案；两语资源齐备；列表页渲染测试通过。

## P2：通知 id 与 PendingIntent request code 共用数字 `11439`

- 位置：
  - `app/.../HyMt2PromptTranslationRuntime.kt:37` → `OfflineTranslationWorkerService.foregroundNotificationId = 11439`（**通知 id**）
  - `app/.../McaGenerationForegroundService.kt:211` → `STOP_ACTION_REQUEST_CODE = 11439`（**PendingIntent request code**）
- 事实：两者属于不同命名空间（当前不会真撞），但同一数字承担两种语义，是典型的"以后一定出事"的设计。
- 不建议现在改 request code：已发布的 `PendingIntent` 绑定靠 request code 匹配，改动会让旧通知里的停止按钮失效（跨版本兼容问题）。
- 建议改法：给 request code 换一个独立区间（如 41xxx 段），或至少在两处都加注释说明"此数字与另一处无关，禁止复用"。
- 退出条件：两个命名空间数字区间不重叠，或两处各有明确注释与测试断言。

## P3：`AgentRunNotificationController` 已删除（本轮完成）

- 原文件 294 → 154 行；删除的是**零调用**的 class（含其 companion）。
- 保留的关键声明（生产在用，删不得）：`AgentStopAction` / `AgentStopActionCodec` / `AgentRunStopRouter` / `AgentRunNotificationProtocol`（后者新增 `CHANNEL_ID`，因为"需要你"通知依赖它）。
- 教训：**删"死代码"前要查它的静态成员是否被当常量宿主引用**——本类就因 `CHANNEL_ID` 被上轮通知引用而差点误删。

## P2：`EX-002`（`AgentPromptedLoopCoordinator.kt` 831 行）

- Rule 4 无例外机制，脚本持续报红 1 条。
- 本轮实测：抽取 N04 段落后**净增 21 行**（831 → 852），已回滚。详见 `docs/exceptions/EX-002-agent-loop-coordinator-over-budget.md` 第 5 条。
- 真修法：按状态机阶段拆独立协作者类型（跨状态边界重构），需独立授权与验证窗口。

## 仍未实现（与 Mika/IRIDIS 的真实差距）

> 逐项实现/测试/真机证据的**唯一索引**见 `docs/verification/FINAL_DELIVERY_2026-11-13-v2.md` 的「0.0 Agent 能力完成度总览」。

| 项 | 状态 | 依赖 / 证据 |
| --- | --- | --- |
| 多任务并发（N 并发调度） | **已实现（默认 2）** | `DEFAULT_MAX_CONCURRENT_RUNS = 2`；`activeExecutions` 多槽 + 容量准入；物理屏由工具层通配互斥裁决；隐藏屏按 sessionKey 分块。证据见 FINAL_DELIVERY 的 AS/AT/AU 三节 |
| 物理屏互斥（原 per-App 互斥） | **已实现** | `AgentDeviceResourceLock` + `AgentDeviceResourceKeyResolver`，已接进 `AgentToolExecutionPipeline`，组合根在 `AgentRuntimeAssembly` / `PipelineWorkflowToolGateway` 启用 `device.screen`；单测 `AgentDeviceResourceLockTest`、`AgentDeviceResourceKeyResolverTest` |
| 后台虚拟屏（Mika 体验地基） | **已实现** | `ShellAgentVirtualScreenPort` + Shizuku UserService；真机验证见 `docs/verification/FINAL_DELIVERY_2026-11-13-v2.md` AE–AL 节 |
| 本地模型争用准入（并发 2 的前置） | **已完成（真机验证）** | `AgentModelResourceKeyResolver` + `AgentOwnerModelAdmission.kt` + `promoteNextWaiting` 让位；7 条单测（含让位分支）。真机：同绑定两条 run → `RUNNING×1 + QUEUED×1`（容量 2），见 FINAL_DELIVERY 的 CA 节 |
| OCR 兜底 | **已完成（真机验证）** | `MlKitAgentOcrEngine`（bundled 中文模型，+2.0 MB）；6 条 JVM 单测 + 2 条 instrumentation（设备上识别代码绘制的中文位图，`OK (2 tests)`）。见 FINAL_DELIVERY 的 BW / BV / BZ2 节 |
| 用户接管语义（登录/验证码/支付） | **已实现（真机闭环）** | 聊天运行卡「暂停，我来操作 / 继续」→ `PauseAgentRun` / `ContinueAgentTask`；真机：`PAUSED(USER_REQUESTED)` → 后继 run `RUNNING`、原 run `SUPERSEDED` 且带 `successorRunId`。证据见 FINAL_DELIVERY 的 AY / BF 两节 |
| 真机证据 | **按能力分散记录**（不在这里汇总条数，避免口径漂移） | 每条能力的证据见 `FINAL_DELIVERY_2026-11-13-v2.md` 的「0.0 Agent 能力完成度总览」表：并发=BD、接管=BF、双时钟=BC、虚拟屏=AV、面板刷新=AW、窄屏=BH；OCR 与启动跳过按钮的真机验证仍待设备可用（BW/BV 节） |
| 单轮 run 全链路 | **真机跑通** | 脚本化模型（debug-only）驱动：`MCA-SEND → startRun → SUCCEEDED → 总结入转录`；库级：9 轮 run、三张表时间戳全为墙钟 |
| 并发 / 排队 / 崩溃恢复 | **真机库级证据** | 同一时刻 `RUNNING×2 + QUEUED×1`；被 force-stop 打断的 run 重启后 `PAUSED(INTERRUPTED)` |

---

## 补充（2026-11-11 Round 15-16）：两类"刻意不资源化"的边界

i18n 清扫时反复会遇到同一个判断点：这段中文该不该进资源？结论分两类，已写进代码注释，此处汇总备忘：

### 类型 A：写入期固化（不资源化）

| 位置 | 为什么 |
| --- | --- |
| `AgentStopHandoffWriter`（停止交接摘要） | 文字写进 `ChatMessage.content` 并落库；语言在**写入时**固化。想跟随切换必须改消息格式（结构化字段 + 渲染期拼装），属消息格式演进，需版本边界与旧消息兼容 |
| `ChatHistorySeed.chatHistorySeedRoleLabel`（系统/用户/助手） | 进入 workspace inputs 种子，是**模型输入**：语言跨界面不一致会让同一任务不可复现；且参与 `utf8Size()` 字节预算，换文案即换预算分配 |

判据：**这段文字会不会被持久化或喂给模型？会 → 不资源化。** 只活在渲染期、每秒重建的投影才资源化。

### 类型 B：瞬时投影（必须资源化，已全部完成）

| 位置 | 状态 |
| --- | --- |
| `RoomAgentTaskLoader` 任务状态 14 条 | ✅ R11 |
| `RoomAgentLiveRunLoader` 运行状态 14 条 | ✅ R12 |
| `AgentStepTitle` 步骤标题约 30 条 | ✅ R13 |
| `AgentStopReasonText` 运行卡路径 12 条 | ✅ R14 |
| 步骤副行"第 N 步…" | ✅ R15 |

### 顺带的结构改动

`AgentLiveRunCard.kt` 545 → **397 行**：状态行/步骤标题/暂停原因/步骤副行四组译文抽到
`AgentRunStatusText.kt`（166 行）。卡片只留布局与动画，文案集中一处便于中英对照审查。
