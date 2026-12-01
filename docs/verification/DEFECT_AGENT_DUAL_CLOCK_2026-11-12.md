# Agent 时间戳双时钟混写缺陷（真机证据）

> 状态：**run / task / question 级时间戳已修复（R355）；步骤与工具调用级仍待修**。
>
> - 已修：`agent_steps.endedAt` 改由 ledger 自身墙钟产生（见 4.2 第 1 项），新行不再自相矛盾；
> - 未修：`agent_runs.createdAt` 仍由运行时单调钟写入，与 `updatedAt` 不同源；
> - 未迁移：既有 226 条步骤行与 83 条 run 行的脏值保持原样（诚实标注为"信息已丢失"，不伪造）。
>
> 修复涉及契约层时钟语义与多层写点，因此分批推进，不做一次性大改。

## 1. 现象（2026-11-12 真机直读）

设备 Xiaomi 2304FPN6DC（`f9d98aa3`），数据库 `databases/mca.db` 用 `exec-out run-as` 拉出后直读。

### 1.1 `agent_steps`：226/226 行的 `endedAt < startedAt`

```
step1 started=   1794375148741 ended=       879232667 delta=-1793495916074
step0 started=   1794375115853 ended=       879199286 delta=-1793495916567
step1 started=   1794373478764 ended=       877562433 delta=-1793495916331
step0 started=   1794373445629 ended=       877529048 delta=-1793495916581
```

`startedAt` 是**墙钟**（≈1.79e12，2026 年），`endedAt` 是**单调钟**（≈8.79e8，相当于开机后
~10 天）。同一行两个时钟，差值恒为 −1.79e12 毫秒。

统计口径：`SELECT COUNT(*) FROM agent_steps WHERE endedAt IS NOT NULL AND endedAt < startedAt`
→ **226 / 226**。

### 1.2 `agent_runs`：83/83 行两个字段不同源

```
run-fa2b702b…  createdAt=879164261   updatedAt=1794375182862
run-aa835209…  createdAt=877494576   updatedAt=1794373513718
```

`createdAt` 单调、`updatedAt` 墙钟。两者之差恒约 41 年，**这个差值没有任何物理含义**。

（`updatedAt < createdAt` 的计数为 0/83，因为墙钟值更大；但"看起来是正数"不代表可用。）

## 2. 根因：两套时钟共用同名 `...AtMillis` 字段

| 层 | 时钟 | 代表 |
| --- | --- | --- |
| 运行时 | 单调 | `AgentMonotonicClock { System.nanoTime() / 1_000_000 }` |
| 数据层 | 墙钟 | `AgentClock.system() { System.currentTimeMillis() }` |

契约（`core:agent-contract`）里 `createdAtMillis` / `updatedAtMillis` / `endedAtMillis`
**没有区分语义**，也不做跨字段单调性校验（`AgentRun.init` 只校验 epoch/revision/lastSequence）。

于是：
- `RoomAgentToolInvocationLedger` 用 `clock.nowMillis()` 写 `startedAt`（墙钟）；
- 而 `markTerminal(atMillis = …)` 的 `atMillis` 由**运行时**用单调钟给出；
- 两者在 `updateStepStatus(... atMillis)` 处相遇，落进同一行。

## 3. 影响（用户可见）

| 使用者 | 后果 |
| --- | --- |
| 步间耗时（Round 27 新增） | 全部为负 → 我的显示层按"倒退即不给值"隐藏，所以**看起来是"没有耗时信息"**，而不是显示错误值 |
| 用时/静默行 | 优先读 `runActiveTimeMillis`，本次数据里该值恒 0 → 退回 `updatedAt-createdAt`，得到一个 41 年的假数 |
| 队列排序 `queuedAheadCount` | 以 `createdAt` 排序，同源可比，暂时正确；一旦混入墙钟行就会错序 |
| 轨迹时间列 | 未显示绝对时间（正确，因为本就不该显示） |

**当前显示层的防护是有效的**：它没有把负数画成负耗时、也没有把 41 年画成"用时 41 年"。
代价是这一类信息整体缺失。

## 4. 修复方案（未实施）

### 4.1 先定语义，再动代码

契约必须明确：**持久化的时间戳一律墙钟（`currentTimeMillis`）**，单调钟只用于进程内的
超时/竞速计算，不落库。理由：一次重启后 monotonic 归零，落库值立刻失去跨进程可比性——
这正是现在 226 行数据的处境。

### 4.2 落点

1. `AgentRun.createdAtMillis / updatedAtMillis`、`AgentStep.startedAtMillis / endedAtMillis`、
   `AgentEvent.createdAtMillis` 全部改为由**墙钟**产生；
2. 运行时的 `emit(...)` 与 ledger 调用改用注入的墙钟（可作为 `AgentRunOwner` 的一个
   已有 `AgentClock` 端口，而不是 `AgentMonotonicClock`）；
3. 契约 `init` 增加不变量：`updatedAtMillis >= createdAtMillis`、`endedAtMillis >= startedAtMillis`。
   **注意**：这条校验会让现有 226 行脏数据在读出时抛异常，所以它必须与迁移同批上线；
4. 迁移：对历史行做一次性修复——`endedAt` 无法反推真实墙钟（信息已丢失），只能两种处理：
   置空（诚实：未知），或用 `startedAt` 填充（同样不诚实）。**建议置空**，并在文档说明。

### 4.3 为什么现在不直接做

- 改契约 `init` 会立刻打断 83 条历史行与 226 步骤行的读取路径，需要同批迁移 + 回退脚本；
- 涉及 `core:agent-contract` / `core:agent-runtime` / `app` 三层写点，且 `feature:chat`
  的耗时显示依赖它；
- 更关键：**当前所有 Agent 单测都用固定夹具时钟**（例如 `AgentMonotonicClock { 1_500L }`），
  它们对"墙钟 vs 单调钟"完全不敏感——改完之后必须补一组专门覆盖时间语义的用例，
  否则修完仍无证据。

## 5. 已做的防护（本会话）

`agentStepGapMillis`（Round 27）对 `<=0` 与负数一律返回 null，界面因此"不显示"而不是
"显示负数"。这是正确的降级，但它只是止血，不是治愈。

## 6. R355 进展：run / task / question 已改为墙钟

这轮把 `agent_runs` / `agent_tasks` / `agent_questions` 三条链路上的时间戳统一到墙钟：

- `promote` / settle / pause / park 的 `updatedAtMillis` 改为 `wallClockMillis()`；
- `waitForUser` 的 `askedAtMillis`、`answerQuestion` 的 `answeredAtMillis` 同步改；
- 顺带发现一个**会抛异常的真缺陷**：`agent_tasks` 的 `init` 有不变量
  `updatedAtMillis >= createdAtMillis`，而 journal 会把 run 的 `updatedAtMillis` 抄进 task。
  R348 之后 `createdAt` 已是墙钟、`updatedAt` 仍是单调钟 —— 两者一相遇，**任何一次 run 状态推进
  都会抛 IllegalArgumentException**。也就是说这个缺陷在补上不变量之后已经从「显示难看」升级成
  「一跑就崩」，只是本机模型未配置、没跑到那条路径。

新增 `AgentWallClockSemanticsTest`：用**明显不同**的两个时钟（单调钟从 0 走、墙钟给 2026 年的时间点）
跑一次完整运行，断言落库的 `createdAt`/`updatedAt` 都是墙钟且两列可比。
其它用例的夹具让两个时钟取同一个值，所以它们**永远发现不了**这类错误。

## 7. R356 进展：工具调用行与事件行也已改为墙钟

`AgentToolExecutionPipeline`、`AgentToolInvocationPipeline`、`AgentRunEventWriter` 三个类
原本只有单调钟，这一轮各自增加 `wallClockMillis: () -> Long = { clock.nowMillis() }` 参数：

- 默认值取 `clock`（既有夹具不注入时取值不变，几百条时间断言不漂移）；
- 生产由 `AgentRuntimeAssembly`（协调器）与 `PipelineWorkflowToolGateway`（工作流侧）显式注入真实墙钟；
- 落库写入点（`toolLedger.markTerminal(atMillis)`、`markWaitingApproval`、`proposedAtMillis`、
  `AgentEvent.createdAtMillis`）全部改用注入值。

新增 `AgentEventWallClockTest`：用明显不同的两个时钟，断言事件行取墙钟；另一条断言
**未注入时仍取单调钟**，把「默认值不能变」也钉住。

仍未处理：历史 226+83 行脏数据的迁移（信息已丢失，只能置空或如实标注）。
