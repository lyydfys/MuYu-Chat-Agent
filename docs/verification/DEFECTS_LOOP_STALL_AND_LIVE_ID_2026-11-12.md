# 真机发现记录（2026-11-12 Round 34–35）

> **重要更正（Round 35）**：本文档最初把 `run-03ac72b4` 判定为"工具成功后 loop 不再进入下一轮"。
> 该判断**错误**，详见第 0 节。真正的缺陷是另一条（追加事件被阻塞），见第 1 节。

> 都在**修复后的新 APK**（04:28 装）上复现，所以与 30 秒停滞、双时钟都无关，是独立缺陷。

## 缺陷 A（已更正，见下节）：原判断不成立
## 0. 更正：`run-03ac72b4` 并没有卡住

Round 34 我依据一份库快照（`lastSeq=6`、`state=RUNNING`）判定"工具成功后 loop 不再进入下一轮"。
Round 35 复查同一 run 的完整事件流，它**正常走完了**：

```
seq=1 tool.catalog_resolved @ 03:10:59
seq=2 model.attempt_started  @ 03:11:00
seq=3 model.attempt_settled  @ 03:11:03
seq=4 tool.proposed         @ 03:11:03
seq=5 tool.started          @ 03:11:03
seq=6 tool.result           @ 03:11:03
seq=7 model.attempt_started  @ 03:11:03   ← 第 2 轮确实发生了
seq=8 model.attempt_settled  @ 03:11:06
seq=9 run.terminal          @ 03:11:06
state=SUCCEEDED  reason=NONE
```

全程 **7 秒**。

### 为什么会误判

我用 `adb exec-out run-as ... cat databases/mca.db` 拉取正在被写入的数据库。该命令只复制主文件，
**不含 WAL 中尚未 checkpoint 的内容**，于是拿到的是一个"较早状态"的快照：`lastSequence=6`、
事件表里也没有 seq 7-9。我却把它当成了当前真值，并在 70 秒后复查同一份**旧副本**，
得出"70 秒无推进"的结论。

**这是证据纪律的失败**：对正在写入的库做整文件拷贝，必须同时校验
`state` 与**新产生的事件**，或改用 `sqlite3` 在设备上直接查询（走真实 WAL）。

## 1. 真正卡住的 run：追加事件被阻塞

`run-cbdf2647-e124-4839-80b8-9c0b2a6d742b`（用户输入 `list files in workspace`）：

- 事件最多到 `seq=26 model.attempt_settled`（对应 attempt 7 / step 6）；
- `state=RUNNING`，`updatedAt` 停在 **04:42:21**，之后 **3.5 分钟**无任何写入；
- `spentBudgetJson` 仍是全 0（说明后续的账本提交也没落地）。

同时 Round 35 新增的诊断日志给出精确的卡点：

```
04:42:16.233  AGENTDIAG: about to emit attempt_started step=7 ordinal=8
              ← 之后没有任何日志，也没有 loop top step=8
```

该日志打在 `appendEvent(...)` **之前**。因此结论明确：**`appendEvent` 挂住**，
第 8 次尝试的 `model.attempt_started` 从未提交，于是既没有后续事件，也没有进入模型调用。

### 含义

- 模型侧超时（`modelWallTimeMillis = 180_000L`）**根本没有机会生效**——卡在它之前的持久化写入；
- 现象与工具 30 秒滞留同源：**结构化并发/串行提交路径上的等待没有上界**；
- 用户可见后果：任务在第 N 轮突然永久停住，无错误、无终态。

### 下一步

1. 在 `appendEvent` 前后各加一条日志（进入/返回），确认是"挂起"还是"抛异常被吞"；
2. 检查 journal 的 `inTransaction` 是否可能与前一次未完成的工具结算事务互锁
   （Phase 4 的 `pipeline.settle(...)` 与 loop 的 `appendEvent` 共用同一条串行写入路径）；
3. 为 `appendEvent` 这条路径加**有界超时**，让"写不进去"变成可报告的失败而不是永久静默。

### 证据

run `run-03ac72b4-1466-4f7f-a5ae-01ac5281c625`（用户输入 `say hello`）：

```
seq=1 tool.catalog_resolved
seq=2 model.attempt_started: attemptOrdinal=1 step=0
seq=3 model.attempt_settled: terminal=SUCCEEDED
seq=4 tool.proposed:    {"tool":"workspace.read_text", args 读历史种子}
seq=5 tool.started
seq=6 tool.result:      {"status":"SUCCEEDED","tool":"workspace.read_text"}
   ← 到此为止，没有 seq=7
```

- `state=RUNNING`，`lastSequence=6`；
- 观测两次（间隔 70 秒）**完全没有推进**：仍 `lastSequence=6`、事件数 6；
- 步骤只有 1 步，耗时 96 ms（说明 30 秒缺陷确已修复）；
- 无崩溃、无异常日志。

### 含义

工具**成功了**，但协调器没有把工具结果送回模型做第二轮推理。后果比 30 秒停滞严重：
**所有需要多于一步的任务都无法完成**，只会卡在第一步。

### 代码上的对应位置

`AgentPromptedLoopCoordinator` 里 `executeToolBatch` 之后：

```kotlin
is AgentToolBatchOutcome.Continue -> { ...; continue }
```

`Continue` 分支本身是正确的，所以要么批处理**没有返回** `Continue`（在某处提前
`return`/挂起），要么 `continue` 之后的第一件事（watchdog/budget/模型调用）抛了未被记录的
异常并被吞掉。

**未做**：没有在 `executeToolBatch` 的返回路径与 `continue` 后的首行加日志。这是下次的第一件事——
这条路径需要可观测性，否则只能靠猜。

## 缺陷 B：live run 的 id 只存在于内存，重启后彻底丢失

### 证据

logcat 每**秒**刷一条（连续两分钟以上）：

```
W MCA-LIVE: no live run id for session='6df6ce6a-55c6-4de3-8bfa-669b46f68be6'
```

而同库中明明存在 `state=RUNNING` 的 run（缺陷 A 的那条）。

### 根因

`MainViewModelChatExecutionDelegates.kt:209`

```kotlin
private val liveAgentRun = java.util.concurrent.atomic.AtomicReference<String?>(null)
internal fun MainViewModel.liveAgentRunFor(chatSessionId: String): String? = liveAgentRun.get()
```

注释说明设计假设是"运行时只有一个活跃 run，纯内存引用足够"。该假设在**进程重启**下失效：
内存里是 null，而数据库里那条 run 仍是 RUNNING。于是：

1. 运行卡永远查不到 run → **卡片不渲染**（这就是"看不到运行状态/轨迹入口"的直接原因）；
2. 每秒钟一次无意义告警日志；
3. 上一轮修的"孤儿 run"判据（`AgentRunStaleness`）**根本没有机会执行**——loader 在拿到
   runId 之前就返回了 null。

### 修复方向（未实施）

`runIdFor` 需要在内存为空时**回退到数据库**：按会话找最近的活跃 run。
障碍与取舍：

- `AgentWorkspaceQueries`（`core:agent-contract`）只有 `observeTasks` / `observeRun` /
  `observeEvents`，没有"按会话查活跃 run"；往契约加成员会波及所有 fake（本项目一贯做法是
  app 侧加 lambda，例如已有的 `toolKeysFor` / `queueAheadOf`）；
- `runIdFor` 目前是**同步** lambda，而库查询是 suspend —— 要么把它改成 suspend
  （影响 loader 签名与全部调用点），要么在启动时预填内存（需要新的启动时序与"何时清空"的规则）；
- 必须定义"预填后何时清除"：run 结算时清空是现有语义，但**进程重启后读到的是旧 run**，
  需要与 `AgentRunStaleness` 的 90 秒阈值配合，否则会把一个早已结束的 run 重新显示为在跑。

因此这是一次小规模设计（suspend 化或启动预填 + 生命周期规则），不适合与本次真机排查混在一起做。

## 与本会话其余修复的关系

| 缺陷 | 状态 |
| --- | --- |
| 工具固定 30 秒 | 已修复，真机 30s → 92/73ms |
| 步骤时间戳双时钟 | 已修复（新步骤 delta 为正） |
| invocation 时间戳双时钟 | 未修 |
| 孤儿 run 伪装运行中 | 已修复（判据 `AgentRunStaleness`），但因缺陷 B **无法生效** |
| 缺陷 A：工具后不再进下一轮 | **未修**（下一轮第一优先） |
| 缺陷 B：run id 只在内存 | **未修**（下一轮第二优先） |

---

## 2. Round 36 进展：已加界，并再更正一处判断

### 2.1 已交付：事件提交有了上界

`AgentRunEventWriter` 的 `journal.commit` 现在包在 `withTimeout(30_000)` 里，超时抛
`AgentJournalAppendTimeout`（带事件类型与 run id）。异常传播到 owner，由它把 run 收尾为
Failed——用户看到"出错了"，而不是"永远转圈"。

测试 `AgentRunEventWriterTimeoutTest`（2 条）：
- 用一个**永不返回**的 journal 证明上限会触发，且异常消息可诊断；
- 一条正常提交证明该界不影响成功路径。

30 秒的依据：正常提交是真机实测的 73~92ms 量级，30 秒既远大于它，又远小于用户能容忍的静默。

### 2.2 再更正：启动恢复**是存在的**

Round 34 我写"代码里根本没有列出活跃 run 的 DAO，也就没有任何启动对账"。**这句是错的**：

- `AgentJournal.listNonTerminalRuns(limit)` 早已存在，注释写明"For explicit startup recovery"；
- `AgentStartupRecovery.reconcile()` 会扫描非终态 run 并逐个处理（park 令牌、审批过期、暂停等）；
- `AgentRuntimeAssembly.reconcileStartup()` 在进程根启动时调用它，还有 `startupReconcileGate` 保证
  每次进程只扫一次。

所以缺陷 B 的真实形态**不是"没有恢复"，而是"恢复结果没有同步到界面"**：
`liveAgentRun` 是纯内存的 `AtomicReference`，进程重启后为空；即便某条 run 已被恢复处理成
PAUSED/NEEDS_REVIEW，`runIdFor` 仍返回 null，运行卡查不到它，于是每秒刷 `MCA-LIVE: no live run id`。

修复方向随之收窄：让 `runIdFor` 在内存为空时回退到"该会话最近的非终态 run"，而不是新建一套恢复机制。

### 2.3 本轮的教训（同一类错误第二次）

我连续两轮基于**局部阅读**就断言"代码里没有 X"（先是 loop 不续跑，再是启动无对账），而两处
都存在。根因是只看了自己当时关心的那几行，没有做"这个能力是否已存在"的全仓检索。
`grep` 在本仓库又不可靠（293 个未跟踪文件），必须用 `Select-String` 全树扫描。

---

## 3. Round 37：缺陷 B 已修复并真机验证

### 3.1 做法

反查所需的两段关系**本来都已持久化**，所以没有新建恢复机制：

- `run → taskId`：`journal.listNonTerminalRuns(limit)`；
- `taskId → chatSessionId`：`AgentTaskChatBindingStore.all()`（文件型、原子写）。

改动三处：

1. `RoomAgentLiveRunLoader.runIdFor` 由**同步** lambda 改为 **suspend**（`load` 本就是 suspend，
   不需要任何线程模型改动）；这是让"内存空了查库"成为可能的唯一前提。
2. `AgentRuntimeAssembly.currentRunIdForSession(chatSessionId, scanLimit)`：在持有 `journal` 与
   绑定 store 的装配根里做这次跨表查询；任一步失败返回 null（调用方在每秒轮询路径上，读失败
   只应让卡片继续不显示）。
3. `MainViewModel.recoverLiveAgentRunFor` + `MainChatScreenActions` 接线：
   `runIdFor = { sid -> liveAgentRunFor(sid) ?: recoverLiveAgentRunFor(sid) }` —— **内存优先**，
   同进程内的实时状态更可信。

选择口径抽成纯函数 `AgentLiveRunFallback.latestForSession`：同一会话命中多条时取**最近更新**的
那条（与本项目单槽调度一致）；未绑定会话的 run（定时/intent/workflow）永不被认领；
空会话 id、未知会话、未知时间戳、单条命中各有明确口径。

### 3.2 真机验证

| 指标 | 修前 | 修后 |
| --- | --- | --- |
| `MCA-LIVE: no live run id for session=…` | **每秒 1 条**，持续两分钟以上 | **0 条**（观察 40 秒） |

排除了"假阴性"：同一时刻库里仍有 **22 条非终态 run**，其中 **21 条**绑定到日志里报错的
那个会话（`6df6ce6a-…`，绑定文件共 86 条）。也就是说轮询确实在跑、回退确实有输入可命中，
日志消失是因为走了命中分支，而不是因为没轮询。

### 3.3 测试

`AgentLiveRunFallbackTest`（6 条）：仅返回本会话的 run、多条时取最近更新、未绑定 run 不被认领、
空/未知会话返回 null、未知时间戳不影响单条命中。

`app` 全量 **1479 用例 0 失败**（1473 + 6）。
