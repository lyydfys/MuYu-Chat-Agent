# 设计：Agent 时间戳的时钟统一（未实施，仅设计）

> 2026-11-13。Round 47 的盲目实施导致 11 条测试失败并回滚；本文件是那次失败的**前置设计**，
> 目的是下次改动前先把"哪些字段必须墙钟、哪些比较会受影响"列清楚，而不是边改边测。

## 1. 现状事实（真机直读，2026-11-12）

| 表现 | 证据 |
| --- | --- |
| `agent_steps` 226/226 行 `endedAt < startedAt`（差 −1.79e12 ms） | 已被 Round 30 修复（新行转正） |
| `agent_runs` 的 `createdAt` 是单调钟（≈8.7e8），`updatedAt` 是墙钟（≈1.79e12） | 83/83 行，未修 |
| `agent_invocations` 的 `updatedAt - createdAt` = −1.79e12 | 未修 |
| 界面出现 `已耗时 498193小时23分38秒` | Round 38 用可信性上界挡住，根因未除 |

## 2. 两套时钟与它们的**刻意**分工

| 时钟 | 实现 | 用途 | 为什么不能混 |
| --- | --- | --- | --- |
| `AgentMonotonicClock` | `System.nanoTime()/1e6` | 预算、超时、TTL 的**差值** | KDoc 明写："用户或 NTP 改时间不得延长预算"，这是安全属性 |
| 墙钟 | `System.currentTimeMillis()` | **落库**时间戳 | 单调钟重启归零，历史行立刻失去跨进程可比性 |

结论：**两者都必须存在**。所以修复方向不是"统一成一个钟"，而是**按字段切分**：落库的用墙钟，纯计算的用单调钟。

## 3. 全部落库时间戳字段（契约侧，逐条判定）

| 字段 | 位置 | 归属 | 理由 |
| --- | --- | --- | --- |
| `AgentTask.createdAtMillis/updatedAtMillis` | AgentTaskTypes.kt:36-37 | **墙钟** | 表列，会被排序与显示 |
| `AgentRun.createdAtMillis/updatedAtMillis` | AgentRunTypes.kt:216-217 | **墙钟** | 同上；也是"已耗时"的来源 |
| `AgentEvent.createdAtMillis` | AgentEvents.kt:12 | **墙钟** | 轨迹页按时间显示 |
| `AgentStep.startedAtMillis/endedAtMillis` | （经 `AgentStepEntity`） | **墙钟** | Round 30 已改，需与新规则一致 |
| `AgentInvocation.createdAtMillis/updatedAtMillis` | AgentInvocationTypes.kt:80-81 | **墙钟** | 未修的那条 |
| `AgentApproval.createdAtMillis/consumedAtMillis` | AgentInvocationTypes.kt:120-121 | **墙钟** | 由审批 TTL 比较使用，见 §4 |
| `AgentQuestion.askedAtMillis/answeredAtMillis` | AgentAttemptTypes.kt:76-77 | **墙钟** | 同上 |
| `AgentCreationReceipt.createdAtMillis` | AgentCreationReceipt.kt:36 | **墙钟** | 幂等回放，需可比 |
| `expiresAtMillis`（冻结命令 / 审批） | AgentInvocationTypes.kt:22,118 | **墙钟** | 必须与"现在"同源比较 |

## 4. 六个比较点（这才是上次失败的真正原因）

| # | 位置 | 比较的两端 | 现状 | 切换时必须同时改 |
| --- | --- | --- | --- | --- |
| 1 | `AgentToolExecutionPipeline.kt:213` | `command.expiresAtMillis` vs `clock.nowMillis()` | 前者由 `AgentFrozenCommandFactory:154` 用 `request.nowMillis + ttl` 算出 | **两侧都改用同一个墙钟端口** |
| 2 | `AgentOwnerInteractionCommands.kt:264` | `now` vs `approval.expiresAtMillis` | `now` 现在是 monotonic；`expiresAt` 由 `AgentPermissionBroker:337` 决定 | 同 #1 |
| 3 | `InMemoryAgentJournal.kt:465` | `transition.consumedAtMillis` vs `approval.expiresAtMillis` | 前者由调用方给 | 同 #1；注意**内存版 journal 也要改**，否则测试与生产分叉 |
| 4 | `AgentDispatchOutboxDispatcher.kt:350` | `nowMillis - entry.approvedAtMillis` | **两端已是墙钟**（`clock` 默认 `System::currentTimeMillis`） | 无需改动 |
| 5 | `AgentDispatchStartupReconciler.kt:91` | 同 #4 | 同上 | 无需改动 |
| 6 | `WorkflowScheduleCalculator.kt:150` | `at <= nowMillis` | 排程计算 | **保持单调/独立**：它是纯计算域，不要掺进墙钟 |

**上次失败的教训**：我只改了写入点的一侧，比较点仍用旧钟，于是"审批刚创建就过期"。这 6 处必须在同一批里核对。

## 5. 实施顺序（若将来要做）

1. 先在 `AgentRunOwner` 增加 `wallClockMillis: () -> Long`（**已有 Round 47 的草稿可复用**）；
2. 一次性把 §3 全部字段的**写入点**改用该端口（`AgentOwnerRunCommands` / `AgentOwnerExecution` / `AgentOwnerInteractionCommands` / `AgentRunEventWriter`）；
3. 同批把 §4 的 #1–#5 比较点改用同一端口；#6 不动；
4. 把测试夹具的固定时钟改为**成对给出**（`monotonic` 与 `wall` 两个值），否则 512 条用例里约 11 条会像上次一样失败；
5. 迁移历史脏数据：`createdAt` 无法反推真实墙钟，只能置空或标注"未知"——**不伪造**。

## 6. 成本 / 收益判断

- 收益：界面"已耗时"可用；`agent_runs` / `agent_invocations` 历史行可跨进程比较；
- 成本：触及 4 个 runtime 文件 + 15 个使用固定时钟的测试文件 + 一次数据迁移；
- **风险**:上表 6 处比较点若漏一处，会导致审批/派发静默失效（上次已发生）。

**建议**：先做 §5 的步骤 1+2（只切写入点，不切比较点）会立刻复现上次的失败——所以必须
**1–4 一起做**，且用"测试夹具成对给钟"作为前置条件。这需要在同一次改动里完成，
不适合再切成多轮小改。

## 7. 本会话已落地的替代缓解

- `AgentRunElapsed.MAX_PLAUSIBLE_SPAN_MILLIS = 24h`：把 41 年的假值挡在界面之外（治标）；
- `AgentStepGap`：步间耗时只信同源差值（Round 27/30 后已真实可用）。

也就是说，**用户可见的最坏症状已被挡住**，剩下的主要是数据一致性与"已耗时"缺失。

---

## 8. Round 49 实施记录：又一次回滚，但这次留下了可用的夹具结论

按 §5 的 1–4 一次性实施后，编译通过，但测试出现**大面积失败**：

```
AgentToolLifecycleEventsTest > allowedToolCallEmitsProposedStartedAndResultInOrder FAILED
AgentToolLifecycleEventsTest > proposalRowExistsBeforeFreezeAndEndsSucceeded FAILED
AgentToolExecutionReplaySafetyTest > aTerminalReplayNeverTurnsIntoNotExecutedOrASecondCall FAILED
```

### 8.1 失败原因（已验证，不是猜测）

这些测试的夹具把时钟固定成一个小值（例如 `AgentMonotonicClock { 1_500L }`），而
`AgentToolExecutionPipeline` 的过期校验现在读**墙钟**（≈1.79e12）。于是
`command.expiresAtMillis (来自夹具的 9e6 量级) <= now (1.79e12)` 恒成立 → **每一次工具调用都被判为"已过期"**。

这正是 §4 #1 的两端不同源问题，只是这次的错位发生在**夹具与生产实现之间**。

### 8.2 结论：前置条件比代码改动更重要

§5 步骤 4 写的是"测试夹具成对给出两个钟"。这次我**跳过**了那一步直接改代码，于是得到了
可预期的失败。**该步骤必须先行**：

1. 夹具同时提供 `monotonic` 与 `wall` 两个值；
2. 断言里凡是"过期/生命周期"的用例，改用墙体值；
3. 15 个使用固定时钟的测试文件需要同批处理。

### 8.3 本轮处置

已用**改前备份**精确恢复 7 个 runtime 文件（不是 `git checkout` 按文件回滚——那是 Round 47 的自伤来源）。
确认以下既有成果全部完好：

| 成果 | 存在性 |
| --- | --- |
| 事件提交超时保护（`commitTimeoutMillis` / `AgentJournalAppendTimeout`） | 5 处 |
| 插话公开 API（retract/edit 及查询） | 4 处 |
| 设备资源互斥接线（`deviceResourceKeys`） | 2 处 |

恢复后：runtime 512 / chat 719 / app 1508 全绿，门禁仅剩已登记的 Rule 4。

### 8.4 下次的正确顺序

1. 先改 **15 个测试夹具**（成对给钟）并让它们在**旧实现**下依然全绿；
2. 再改 §3 的写入点；
3. 最后改 §4 的 #1–#3 比较点；
4. 全程用备份而不是 `git checkout` 回退。

第 1 步是关键：它让"换钟带来的语义变化"在旧实现上就可测，而不是等改完代码再看爆炸式的失败面。

---

## 9. Round 50：夹具前置改造的**正确形态**（已试点验证）

### 9.1 修正 §5/§8.4 的说法

之前我写"夹具成对给出两个钟"。Round 50 实测后确认，这个说法**不准确**，且按它做会走偏。

真正需要的是：**把夹具里的所有绝对时间值整体抬到墙钟量级**（例如基准 `1_794_000_000_000L`），
保持原有的相对关系（"未来"/"过去"）。

| 用例 | 旧写法 | 新写法 |
| --- | --- | --- |
| 未过期的命令 | `expiresAtMillis = 9_000_000L`（时钟 1_500） | `expiresAtMillis = WALL_SCALE_NOW + 9_000_000L` |
| 已过期的命令 | `expiresAtMillis = 1_000L` | `expiresAtMillis = WALL_SCALE_NOW - 1_000L` |
| 时钟 | `AgentMonotonicClock { 1_500L }` | `AgentMonotonicClock { WALL_SCALE_NOW }` |

**原理**：这样写出来的"未来/过去"关系在**任何时钟**下都成立。所以夹具改造可以先做、且旧实现
仍然全绿——不需要引入第二个钟参数。

### 9.2 试点结果

`AgentToolExecutionReplaySafetyTest`（改动前固定 `1_500L`）：
- 抬到墙钟量级后，**7/7 通过**（此时生产代码仍是单调钟）；
- 连带 `core:agent-runtime` 全量 **512/512 通过**，没有波及其他用例。

### 9.3 剩余工作

其余 14 个使用固定时钟的测试文件按同一模式处理（`ManualAgentMonotonicClock()` 的默认
`1_000_000L` 也需要抬升，否则它算出的 `expiresAt` 仍是小值）。

`ManualAgentMonotonicClock` 的默认起始值改为 `WALL_SCALE_NOW` 可能是**一处改动覆盖多数文件**的
捷径——但它会让"预算耗尽"类用例的时间推算变大，需要逐个确认。下一轮先评估这条捷径的影响面。

### 9.4 "改 `ManualAgentMonotonicClock` 默认值"这条捷径：已验证不可行

试过把默认起始值 `1_000_000L` 抬到墙钟量级，期望一处改动覆盖 14 个用无参构造的测试文件。

结果：**27 条测试失败**（`AgentApprovalResumeClosureTest`、`AgentApprovalTransactionTest`、
`AgentApprovedDispatchOutboxTest`、`AgentPromptedLoopCoordinatorTest` 等）。

原因：这些用例的**断言里也写着小数值**（例如"3 次尝试后耗尽预算""某时刻之后过期"），
默认基准一抬，这些内联常量与时钟的对应关系就断了。它们不是"同一数量级可以平移"的，
而是各自带着一个具体时刻。

**结论**：夹具改造必须**逐文件**按 §9.1 的模式处理，自动平移不可行。已回滚该捷径。

### 9.5 Round 50 净产出

| 项 | 状态 |
| --- | --- |
| `AgentToolExecutionReplaySafetyTest` 抬到墙钟量级 | ✅ 7/7 通过（旧实现下） |
| 其余 14 个文件 | 未改 |
| 生产语义 | **未改动**（本轮不动生产代码） |
| runtime / chat / app | 512 / 719 / 1508 全绿 |

下一轮：按 §9.1 逐个处理剩余 14 个文件，每个都保持"旧实现下全绿"，全部通过后再动生产代码。

### 9.6 Round 51：批量平移的第一道坑——"时长"与"绝对时刻"必须分开

按 §9.1 逐个处理时，我用同一个正则把 `\w*Millis = \d+L` 全部平移，结果把**时长**也改了：

```kotlin
// 被误改成：
val watchdog = AgentStepWatchdog(stepTimeoutMillis = WALL_SCALE_NOW - 999999, clock = { nowMillis })
// 原本：
val watchdog = AgentStepWatchdog(stepTimeoutMillis = 1L, clock = { nowMillis })
```

`stepTimeoutMillis` 是**时长**（毫秒数），平移它等于把"1 毫秒"变成"1794 万亿毫秒"，
看门狗永不触发 → 6 条用例失败（`anOverdueStepPausesWithATimeoutEntryInsteadOfHanging` 等）。

**判据**：字段名含 `Millis` 不等于它是绝对时刻。要区分：

| 类型 | 例子 | 平移 |
| --- | --- | --- |
| 绝对时刻 | `expiresAtMillis`、`createdAtMillis`、`proposedAtMillis`、`recordedAtMillis`、`atMillis` | 要平移 |
| 时长 | `stepTimeoutMillis`、`timeoutMillis`、`leaseMillis`、`ttlMillis`、`graceMillis` | **不平移** |

### 9.7 Round 51 净产出

| 文件 | 状态 |
| --- | --- |
| `AgentToolExecutionReplaySafetyTest` | ✅ 已平移，7/7 通过 |
| `AgentToolLifecycleEventsTest` | ✅ 已平移，4/4 通过 |
| 其余 12 个 | 未改（批量尝试后回滚，其中 1 个因时长误改而失败） |

runtime **512/512 全绿**（保留上述两个文件的改动，生产代码未动）。

### 9.8 下一轮的做法

1. 先识别每个测试文件里哪些 `...Millis` 是**时长**（`stepTimeout`/`timeout`/`lease`/`ttl`/`grace`），把它们排除；
2. 只平移真正的绝对时刻；
3. 每个文件单独跑一次，绿了就保留，不绿就立刻 `git checkout` 该文件（受跟踪文件这条最可靠；
   未跟踪文件需要先备份）。

### 9.9 Round 52：中心夹具不可先行——这是该路线的**真实边界**

Round 52 试了两种推进方式，都失败：

| 尝试 | 结果 | 原因 |
| --- | --- | --- |
| 处理 5 个"零字面量"文件（只抬时钟基准） | 7 条失败 | 它们的冻结命令来自 `AgentRuntimeFixtures.frozenCommandFor`（`expiresAtMillis = 9_000_000L`），基准一抬它就变"过去" |
| 直接平移中心夹具 `AgentRuntimeFixtures` | 13 条失败 | **大量测试直接断言 `createdAtMillis` 等于小数值**，或把它与手写小值比较 |

结论：**中心夹具 `AgentRuntimeFixtures` 与它的消费者是强耦合的**，任何"先改夹具、再改测试"的顺序都不成立——
必须连断言一起改，而断言散落在 20+ 个文件里，且每个断言的具体数值各不相同（不是可平移的统一偏移）。

### 9.10 这条路线值得继续吗：我的判断

**不建议继续按文件推进。** 理由：

1. 已尝试 3 种顺序（先改写入点、先改比较点、先改夹具），全部产生 7~27 条失败；
2. 真正的阻碍不是"哪个文件"，而是**断言里内联了具体时刻**（如 `assertEquals(1_000L, run.createdAtMillis)`）。
   把这些改成相对断言才是一步到位的修法，但那等于重写 20+ 个测试文件的断言风格；
3. **用户可见的最坏症状已被挡住**（`AgentRunElapsed` 的 24h 上界让界面不再显示"41 年"；
   步间耗时在 Round 30 后已真实可用）。剩下的损失是"已耗时"这一项缺失与数据一致性问题。

### 9.11 如果将来要做，正确的形态

不是"平移数字"，而是**改断言的表达方式**：

```kotlin
// 现在（脆弱，与时钟量级绑死）
assertEquals(1_000L, run.createdAtMillis)

// 应改成（只断言相对关系）
assertTrue(run.createdAtMillis <= clock.nowMillis())
```

这样夹具基准换成任何量级都成立。但这需要逐个审查断言语义，属于**独立的、需要专门窗口的重构**，
不适合与其它工作混在一起。

### 9.12 Round 50–52 的实际净产出

| 文件 | 状态 |
| --- | --- |
| `AgentToolExecutionReplaySafetyTest` | ✅ 已平移，7/7 通过 |
| `AgentToolLifecycleEventsTest` | ✅ 已平移，4/4 通过 |
| 其余全部 | 未改，已逐次恢复 |

runtime **512/512 全绿**；生产代码**三轮均未改动**。
