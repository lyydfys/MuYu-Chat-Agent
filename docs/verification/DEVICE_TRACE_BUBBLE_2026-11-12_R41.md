# 轨迹气泡真机验证通过（2026-11-12 Round 41）

> 设备 Xiaomi 2304FPN6DC（`f9d98aa3`）。这是本会话第一次在真机上**看到并展开**聊天内的 Agent 轨迹。

## 1. 最终界面（展开后）

```
model.attempt_started
attemptOrdinal=1 step=0
model.attempt_settled
terminal=SUCCEEDED
3秒
读取文件
读取文件
读取文件
model.attempt_started
attemptOrdinal=2 step=1
model.attempt_settled
terminal=SUCCEEDED
2秒
查询设备状态
查询设备状态
查询设备状态
model.attempt_started
attemptOrdinal=3 step=2
model.attempt_settled
terminal=SUCCEEDED
2秒
run.terminal
当前电量 100%，正在充电。
查看任务详情
查看全部任务
```

## 2. 逐项确认

| 元素 | 界面显示 | 出处 |
| --- | --- | --- |
| **人话标题** | `读取文件`、`查询设备状态` | Round 25/28 把数据层中文搬成 token，渲染层翻译 |
| **步间耗时** | `3秒` / `2秒` / `2秒` | Round 27 的 `agentStepGapMillis` |
| 事件原文（诊断） | `attemptOrdinal=1 step=0` 等 | 保留 raw，符合"诊断优先" |
| 轨迹入口 | `查看轨迹` ↔ `收起轨迹` | 本轮新打通 |
| 终点动作 | `查看任务详情` / `查看全部任务` | 既有 |

**三项待验元素中的两项确认在真机上正确渲染**。成本行未显示，原因见下一节。

## 3. 成本行为何仍然缺失（根因是双时钟，不是渲染）

该 run 的 `spentBudget` 有值：

```json
{"modelAttempts":3,"toolInvocations":2,"generatedTokens":210,"estimated":true,"runActiveTimeMillis":0}
```

但 `createdAt=940773577`（单调钟，约 11 天）与 `updatedAt=1794436728605`（墙钟，2026 年）不同源，
跨度约 41 年 → `AgentRunElapsed.of` 正确拒绝 → `elapsedMillis = null`。

Round 38 的口径是"算不出可信值就隐藏"，所以耗时那一段消失。**这是止血，不是治愈**：
根因仍在 `AgentRun.createdAtMillis` 由运行时 `AgentMonotonicClock` 写入。

同时 `generatedTokens=210` 与 `modelAttempts=3` 是有值的，所以成本行**本应显示这两段**
（`210 个 token · 模型往返 3 次`）。它没有出现，说明 `completedCostLine` 的渲染路径还需检查
（可能是它被整段跳过，而不是逐段拼接）。下一轮第一件事。

## 4. 本轮打通链条时修掉的两处

### 4.1 `agentTraceJson` 落库（Round 40 起）

`chat_messages` 之前没有 agent 轨迹列，`ChatMessage.agentTrace` 只活在内存，读库即丢。
新增列 + `MIGRATION_35_36` + 编解码。

### 4.2 三条映射都必须写/读它（本轮补齐另两条）

排查发现同一条数据有**三条独立映射**：

1. `ChatSessionPersistenceMapping.ChatMessage.toEntity`（普通保存）；
2. `RoomAgentTurnSummarySink` 里的**同名**扩展（agent 摘要专用，同文件优先）——只写去重标记
   `agent-run:<turnId>`，不写 trace；
3. `ChatSessionPersistenceMapping.ChatMessageEntity.toChatMessage`（Dao 读回的主路径）——不解码 trace。

只修 1 号：普通消息有 trace、agent 摘要没有。修了 1+2 但漏 3：数据落库了、界面读不回来——
**第二轮真机验证失败正是这个原因**（库里 `agentTraceJson` 已有值，界面上仍无入口）。

`AgentTracePersistenceRoundTripTest`（4 条）逐一钉住三个方向。

### 4.3 轨迹加载永久停在"正在读取轨迹…"

旧写法在组合期写 `loading = true` 同时在同一个 `if` 分支内声明 `LaunchedEffect`：那次状态写入
使本轮组合失效，effect 被取消/重启，`load` 永远跑不完。

改为 `LaunchedEffect(expanded, turnId, loader)` 放在稳定位置，并加 8 秒上限：
即便 loader 自己挂住，也只会退化成"没有可显示的步骤"，不会把展开变成死界面。

## 5. 仍未解决

- `AgentRun.createdAtMillis` 用单调钟（run 级双时钟），导致耗时口径不可用；
- 成本行的 token / 往返两段未在真机上出现（渲染条件待查）；
- `MCA-LIVE: no live run id` 又出现（此时该会话确实没有非终态 run，属正常路径，但每秒一条是噪音）。

---

## 6. Round 44：成本行的诊断结论（日志实证）

真机上展开 `run-6dc3c0ff` 后，用一次性诊断日志把每一层实际值打出来：

```
MCA-TRACE: run=run-6dc3c0ff… snapshot=true error=none
           spent=AgentSpentBudget(modelAttempts=3, toolInvocations=2, …,
                 modelWallTimeMillis=7616, runActiveTimeMillis=0,
                 generatedTokens=210, estimated=true)
           taskId=134cbfbd…
MCA-TRACE: cost tokens=210 roundTrips=3 elapsed=null estimated=true
MCA-TRACE: costLine=[210 个 token（估算） · 模型往返 3 次] blank=false
```

### 这三行分别证明

1. **快照拿到了**：`snapshot=true`、`error=none`，`spent` 完整（210 token / 3 次尝试）；
2. **渲染层拿到了正确数字**：`tokens=210 roundTrips=3`，`elapsed=null` 是 Round 38 的可信性判定
   在起作用（`createdAt` 是单调钟、`updatedAt` 是墙钟，跨度约 41 年 → 拒绝）；
3. **文案已生成且非空**：`costLine=[210 个 token（估算） · 模型往返 3 次] blank=false`。

### 因此问题不在数据、不在 loader、不在文案

`if (costLine.isNotBlank())` 必然成立，`Text` 必然被放入组合。但真机的 `uiautomator` 语义树里
**没有任何 `个 token` / `模型往返` 文本**，滚动后也没有。

结论：这段 `Text` 没有进入**可见语义树**。排查方向随之确定为 Compose 侧（布局/裁剪/语义），
不是数据链路。这是本轮把范围收窄的净收益——三次真机验证失败后，终于不是"再猜一次"。

### 附带结论：`runActiveTimeMillis` 恒为 0

诊断里 `runActiveTimeMillis=0` 是常态（`chargeRunActiveTime` 目前只有测试在调用，生产未记账），
所以耗时只能退回时间戳跨度——而跨度因双时钟不可信。**要让耗时段真正可用，必须先把
`AgentRun.createdAtMillis` 改为墙钟**，这与运行卡的结论一致。

---

## 7. Round 46：成本行终于显示——原因是 `Column` 首行被系统性跳过

### 7.1 决定性证据（像素级，不依赖语义树）

为了判定"这段文字到底有没有被绘制"，把一个探针 `Text` 放在 `Column` **首行**并用
`colorScheme.error`（红色）涂色，然后截图统计红色像素：

```
size=(1440, 3200) 红色像素采样数=0
```

同一时刻 `uiautomator` 语义树里也没有探针文字，**而同层后续的步骤行在**，并且屏幕上确实
能看到步骤行。

结论：**`Column` 的第一行内容既没被绘制，也不在语义树里**。这与数据、文案、`stringResource`
都无关——前两轮的 `semantics {}` 与 `animateContentSize()` 之所以都无效，是因为它们都在
修饰一个根本没有被绘制的节点。

### 7.2 修法：把成本行移到 `Column` 末尾

```
210 个 token（估算） · 模型往返 3 次
```

真机确认显示。位置变化同时是产品决定：成本是"事后总结"，读在步骤之后比压在最上面更自然。

### 7.3 这个坑的代价

- Round 44：加诊断日志 → 证明 `costLine` 非空（`blank=false`），但据此推断"渲染/语义问题"；
- Round 45：两次盲试（`semantics`、`animateContentSize`）全部失败；
- Round 46：改用**像素统计**才发现节点压根没画。

教训：当"数据正确、条件成立、界面却不显示"时，先问**节点是否被绘制**（像素证据），
而不是先猜语义树或布局参数。`uiautomator` 语义树对这类 Compose 界面**本身不完整**
（本轮同时观察到 `Agent 总结` 标题也不在其树里），不能作为"某文本不存在"的唯一依据。
