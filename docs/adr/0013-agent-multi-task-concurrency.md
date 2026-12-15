# ADR 0013（草案）：Agent 多任务并发与 per-App 互斥

- 状态：**草案，待决策**（未实施任何代码）
- 日期：2026-11-11
- 关联：[ADR 0002](0002-agent-v1-runtime-and-delivery.md)（单槽是它当初的刻意选择）、[MCA_PROJECT_HARD_LOCK.md](../architecture/MCA_PROJECT_HARD_LOCK.md) §5（所有权）、§6（状态写权限）
- 触发原因：对标同类产品 A（手机 Agent 类）/ B（本地 AI 平台类）时，**「第二个任务不开始」**是用户感知最强的体验差距。同类产品 A 支持多任务并行、同 App 互斥排队（"Waiting for another task to finish with…"）、互相等待即时检出。

---

## 1. 现状（实测，非推测）

单槽实现在 `core/agent-runtime/.../run/AgentOwnerExecution.kt:63-69`：

```kotlin
internal suspend fun AgentRunOwner.schedule(run: AgentRun) {
    if (active == null) promote(run) else waiting.addLast(run.runId)
}
```

- `active: String?` 单值；`waiting` 是 FIFO 队列；`promoteNextWaiting()` 在槽释放时推进下一个。
- ADR 0002 当初写的是 **1 active / 5 waiting**，理由是省资源、可核账、取消语义简单。
- 后果：用户在一个会话里跑 Agent 时，另一个会话发起的任务只会排队，界面上表现为「没有反应」——这正是 2026-11-11 那条 diag 线反复撞的墙（`07a7fb1b` 修的是"提前退出不还槽"，根因层面仍是单槽）。

## 2. 三个可选方案

### 方案 A：保持单槽，只改善「排队可见性」（最小改动）

- 做法：不改调度，只在聊天内把排队中的 run 显示成「排队中，前面还有 N 个」并给出预计位置；`QUEUED` 状态已有，chat 侧已有 `ChatAgentLiveRunUi.statusLabel`。
- 成本：小（UI + 文案 + 一个计数读口）。
- 收益：消除"没反应"的误解，但**用户仍然要等前面的任务跑完**。
- 风险：不解决本质问题，只是把等待说清楚。

### 方案 B：N 并发 + per-App 互斥（对标同类产品 A，推荐）

- 做法：
  - `active: String?` → `activeRuns: MutableSet<String>`（上限 `MAX_CONCURRENT_RUNS`，建议 2，可配）；
  - 引入 **per-App 资源锁**：run 声明它要操作的 App（`device.screen` 目标包名等），同包的 run 串行、不同包并行；
  - 互相等待检测：A 等 B 且 B 等 A 时立即以 typed 原因拒绝（同类产品 A 的 "two tasks waiting on each other" 行为）；
  - 排队文案：「等待另一个任务用完 X」；
  - 槽释放语义要改：`promoteNextWaiting` 变成"按资源可用性挑下一个能跑的"，而不是 FIFO 无脑推进。
- 成本：**大**（调度器重写 + per-App 锁 + 死锁检测 + 490 条既有用例语义复核 + 新增并发用例）。
- 收益：真正追平同类产品 A 的核心体验。
- 风险：高。涉及 `AgentRunOwner` 的 `active`/`waiting`/`pendingResumes`/`promote*` 全套语义，且 §5.1 要求"谁创建/使用/取消/释放/恢复"都能定位——并发后取消与终态幂等的复杂度显著上升。

### 方案 C：并发但**不**做 per-App 互斥（只放开数量）

- 做法：只把单槽换成 N 并发，不做资源锁。
- 成本：中。
- 收益：多任务能同时跑。
- **不建议**：两个 run 同时点同一个屏幕/同一个 App，会互相打断对方，产生"谁也做不成"的坏体验，比排队更糟。同类产品 A 的 per-App 互斥正是为了避免这个。

## 3. 建议

**推荐方案 B，但分两步走**：

1. **第一步（低风险、可独立验证）**：先做方案 A 的"排队可见性"，把「没反应」这个误解消掉。它不改调度语义，可在一轮内完成并验证。
2. **第二步（需专门窗口）**：方案 B 的调度器改造。必须先补齐并发语义的测试（并发 promote、资源互斥、互相等待拒绝、取消其中一个不影响另一个、账本 revision 顺序），再动生产代码。

## 4. 需要你决策的点

1. 选 A / B / C 中哪个？
2. 若选 B：并发上限取多少（建议 2）？per-App 锁的粒度按"包名"还是按"App 类别"？
3. 若选 B：允许用户配置并发上限，还是固定？（固定更简单，可配置要进设置面）
4. 愿不愿意为第二步安排一个**独立的验证窗口**（因为它会动 490 条用例覆盖的核心语义）？

## 5. 未实施声明

**本 ADR 只做分析，未修改任何调度代码。** 当前生产行为仍是单槽，与本文件提交前完全一致。

---

## 6. 实测补充（2026-11-11 Round 19）：方案 B 的真正前置工程

讨论方案 B 时曾以为成本主要是"重写调度器"。实际核查后，发现一个更靠前的硬约束：

### 6.1 run **不携带**目标 App 信息

- `AgentRunPolicy` 字段：`networkPolicy / policyVersion / enabledToolKeys / skillIds / offlineForced / memorySpaceIds` —— **没有包名或设备资源标识**；
- `AgentRun` 同样没有。

原因是结构性的：**"要操作哪个 App"由模型在运行时通过 `device.launch` / `device.screen` 的参数决定**，任务创建时不可能知道。同类产品 A 的"同一 App 排队"依赖的是运行时动态资源获取，而不是 run 上的静态声明。

### 6.2 因此方案 B 需要先补一层：运行时资源申请—释放协议

最小可行形态：

1. 工具执行前，向 owner 申请一个**设备资源锁**（键可以是包名、也可以是"屏幕"这类单一资源）；
2. 拿不到锁时，把该 run 转为 `WAITING_RESOURCE`（这个状态**已存在**，且已有可解释的原因文案）；
3. 执行结束（含失败/取消/超时）必须释放，且释放要幂等——现有 `releaseSlotAndPromote` 的教训（提前退出不还槽会卡死后续任务）在这里同样适用；
4. 互相等待要能检出并给 typed 原因，而不是死锁。

这意味着改动落在 `AgentToolExecutionPipeline`、审批冻结链路、账本与取消路径上，**不是调度器一个文件**。ADR 0002 的"可核账取消"与 §5.2 的终态幂等要求在这里会被放大检验。

### 6.3 结论与建议顺序

- **先做 6.2 的资源申请层**，它是独立有价值的（即使仍单槽，也能防止同一 run 内部并发工具互相干扰、并为 `WAITING_RESOURCE` 这个已有状态找到真实来源）；
- **再考虑放开并发数量**（方案 B 的后半），此时 per-App 互斥才是有依据的而不是空想；
- **方案 C 依然不可行**：在没有资源锁的情况下放开并发，两个 run 同时点同一屏幕会互相打断，用户体验比排队更差。

### 6.4 仍未做的事

本节只记录约束，**未实现任何资源锁代码**。

---

## 7. 实测补充（2026-11-12 Round 23–24）：互斥已落地，但并发的收益被模型层吃掉

### 7.1 已交付：per-App 互斥（三层 + 测试）

- `AgentDeviceResourceLock`（键级互斥、可重入、幂等释放）；
- `AgentDeviceResourceKeyResolver`（工具键集**可注入**，默认 `device.screen`；拿不准不锁）；
- `AgentToolExecutionPipeline.execute` 接线（申请 → 执行 → `finally` 必释放；被拒时 `NOT_EXECUTED` + `RESOURCE_BUSY`）；
- 端到端测试 4 条（互斥、成功排他、**崩溃后仍释放**、不同目标并行）。

过程里修正了一个真 bug：锁属主曾用 `runId`，导致同一 run 内并发工具全部“重入”放行、锁形同虚设；已改为 `invocationId`。

### 7.2 新事实：本地模型并发会被既有逻辑拒绝

`app/.../agent/inference/McaAgentLocalModelAdapter.kt:219,230,635` 已经会在模型忙时返回
`AgentErrorCodes.RESOURCE_BUSY`。也就是说：

- **本地模型场景**：放开多 run 后，第二个 run 大概率**拿不到模型**，很快以 RESOURCE 类原因暂停。
  并发不会让两个任务真的同时跑，只是把“排队等槽”换成“排队等模型”；
- **云模型场景**：模型不在本机争用，多 run 才有真实并行收益。

这直接影响方案 B 的价值判断：**并发上限 1→2 的收益是分场景的**，不是普适提升。

### 7.3 由此修正的建议

原 §3 建议“先做资源申请层，再放开并发数量”。现在资源层已完成，但基于 7.2，建议再补一条**前置条件**：

1. 先明确并发**面向哪类模型**：若只为云模型并发，需要在调度层按 modelBinding 区分，
   否则本地模型用户会看到“两个任务都卡在等模型”，比串行更困惑；
2. 或先让 `RESOURCE_BUSY` 在 UI 上可解释（现在有 `agent_stop_reason_resource_busy` 文案，
   但没有“模型被占用，稍后自动重试”的路径）；
3. 并发上限若要可配，必须进设置面并给出默认值说明。

### 7.4 仍未决策（需产品/负责人拍板）

- 并发是否**分本地/云端**区别对待？
- 上限固定 2 还是可配？
- `active` 单值改多值涉及 11 处语义（调度、槽释放、取消、`activeRunId()` 公开查询），
  是否值得为“仅云模型受益”付这个改造代价？

**在回答这三条之前，本轮及后续均不改 `MAX_ACTIVE_RUNS_PER_PROCESS`（仍为 1）。**


