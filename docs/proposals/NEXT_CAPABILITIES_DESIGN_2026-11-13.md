# 四项未完成能力：最小可行设计与决策点

> 2026-11-13 Round 115。目的：把"还需要你拍板的四件事"压缩成**可直接选一个执行**的形态。
> 每项都基于当前代码的真实状态，不是设想。

## 0. 一句话总览

| 项 | 现状 | 最小可行改动 | 风险 | 需要你决定 |
| --- | --- | --- | --- | --- |
| **用户接管** | 事件已订阅，无检测 | 加"agent 空闲时内容变化"检测 + 暂停 | 中（误停） | 是否接受启发式 |
| **OCR** | 接口/策略/测试就绪，无引擎 | 引入一个 OCR 依赖 + 实现接口 | 低（体积/许可） | 选 ML Kit 还是 PP-OCR |
| **多 run 并发** | 上限 = 1 | 云模型放开到 N，本地保持 1 | 中（资源争用） | 云模型是否可并发 |
| **虚拟屏接入 Agent** | vscreen 已实现，Agent 用真实屏 | 给 `device.screen` 增加"用虚拟屏"选项 | **高**（改变操作对象） | 是否让 Agent 操作虚拟屏 |

---

## 1. 用户接管（推荐先做这个）

### 现状（已核实）

- `dsh_a11y_service_config.xml` 已订阅 `typeWindowStateChanged | typeWindowContentChanged | typeWindowsChanged`
- `DshA11yController.onAccessibilityEvent` 只记录前台包名与窗口 id，**没有任何"用户操作"检测**

### 关键洞察：不需要新增事件类型

`typeWindowContentChanged` **已经订阅**。因此可以这样做：

```
agent 正在执行
  && 收到 content-changed
  && 本次变化不是我们自己的操作造成的（我们最后一次工具调用距今 > N 毫秒）
⇒ 判定"用户正在自己操作屏幕"
```

**为什么这个判据合理**：agent 执行工具后会立即产生一次内容变化（我们知道它的时间窗）；窗口之外的第二次变化，只可能来自用户。

### 最小实现（约 3 处改动）

1. `DshA11yController`：记录 `lastCommandMillis` 与 `lastContentChangedMillis`；
2. 新增 `AgentUserTakeoverSignal`（纯 Kotlin，可测）：给定两个时刻与阈值，回答"是否用户接管"；
3. `AgentOwnerExecution`：在每次工具调用前检查，命中则 `PauseAgentRun(reason = USER_TAKEOVER)`。

### 阈值（防误停的核心）

| 参数 | 建议值 | 理由 |
| --- | --- | --- |
| 自己的操作冷却期 | **1_500 ms** | 我们的工具调用到内容稳定通常 < 1s；低于此值的变化算自己的 |
| 连续变化次数 | **≥ 3 次** | 单次变化可能是动画/刷新；连续 3 次才是人在操作 |
| 观察窗口 | 5 s | 超过 5 秒的孤立变化多半不是接管 |

**宁可漏判，不可误停**：误停会让"agent 无故停下"变成新的抱怨；漏判只是没帮上忙。

### 验证方式

- 单元测试：`AgentUserTakeoverSignal` 的阈值组合（真实可测）
- 真机：agent 执行时手动滑动屏幕 → 应暂停并显示"你在操作，我先停一下"

### 需要你决定

**接受这个启发式吗？**（它不可能 100% 准，但阈值保守）

---

## 2. OCR

### 现状（已核实）

接口、触发策略、语言契约、6 条链路测试全部就绪（R55–R57）。只缺 `AgentOcrEngine` 的实现。

### 两个候选（数据来自 2026-10-31 官方文档）

| | ML Kit bundled 中文 | PP-OCRv6 + ONNX Runtime |
| --- | --- | --- |
| 体积（双 ABI） | ≈ **8 MB** | 6.4 MB 模型 + 7.5~24.4 MB 运行时 |
| 离线 | ✅（bundled 不必从 Play 下载） | ✅ |
| 许可 | Google 条款；**模型封闭、禁逆向** | **Apache-2.0 + MIT** |
| 数据收集 | **需披露**（设备/应用/性能指标） | 无 |
| 集成成本 | 最低（一次 `TextRecognizer` 调用） | 中（预处理 + DB 后处理） |
| 隐私取向 | 与"全离线本地优先"有张力 | 更契合 |

### 我的推荐：**PP-OCR + ONNX Runtime**

理由不是精度，而是**项目定位**：这是个"本地没有对话数据外流"的应用，引入一个会收集设备/应用/性能指标的封闭组件，与其余设计取向相反。多出来的集成成本是一次性的。

若你更在意"最快落地"，ML Kit 仍然是一行依赖的事。

### 需要你决定

**ML Kit（快，但接受 Google 封闭组件 + 指标披露）还是 PP-OCR（慢一点，Apache-2.0）？**

---

## 3. 多 run 并发

### 现状（已核实，Round 118 修正）

**`MAX_ACTIVE_RUNS_PER_PROCESS` 只是一个常量，没有任何代码强制它。**

全仓检索只有一处命中——定义本身。因此"并发上限 = 1"这句话**不准确**。

真正的单 run 强制点是：

```
AgentOwnerExecution.kt:  activeRunIdValue = running.runId
```

`activeRunIdValue` 是**单一值**，注释明写 "Grants the **single admission slot**"。
`promoteNextWaiting()` / `promotePendingResume()` 都建立在"只有一个槽"之上。

**所以"改成并发"不是改一个常量，而是把单槽改成多槽的结构性重构**：
停顿/恢复语义、notify 路径、等待队列的推进都会受影响。

per-App 互斥所需的资源申请层已在 R20–23 落地且有测试（`AgentDeviceResourceLock`，
它把争用转成 `WAITING_RESOURCE` + `RESOURCE_BUSY`），但那解决的是"工具冲突"，
不是"多个 run 能否同时存在"。

### 关键判断：**本地模型并发收益接近零**

本地模型是单实例、单引擎。两个 run 同时"跑"只会互相抢同一个推理槽，表现为**都变慢**，而不是都变快。真正的并发收益来自**云模型**（远端可并行）。

### 最小实现

```
if (modelBinding.runtime == 本地) 上限保持 1
else                              上限 4（可配置）
```

改动点集中在一处：`AgentContract.MAX_ACTIVE_RUNS_PER_PROCESS` 的使用处按 binding 分档。

### 风险

- 云并发时**工具执行**仍要串行（同一块屏幕只能有一个操作者）——这可复用已有的 per-App 互斥；
- 预算与取消语义要按 run 独立（已有 `runId` 维度）。

### 需要你决定

**云模型允许并发（建议 4），本地保持 1 —— 可以吗？**

---

## 4. 虚拟屏接入 Agent（改动影响最大，建议最后做）

### 现状（已核实）

- `core:dsh-vscreen` **已完整实现并接线**（27 文件 / 5961 行，`DshCapabilityAssembly` 启动它）
- 但 `AndroidAgentScreenPort.engineProvider` = `agentScreenEngine(DshA11yController.instance)` → **操作真实屏幕**

### 这意味着什么

Mika 的关键差异在于：Agent 在**虚拟屏**里操作，用户自己的屏幕不受影响（可同时用手机）。
我们目前是"Agent 直接操作你正在看的屏幕"。

### 重要纠正（Round 117 预研后修正）

我在此前的版本里写"vscreen 只能看不能操作"——**这是错的**。实测代码：

| 事实 | 位置 |
| --- | --- |
| 协议已支持输入 | `DshVscreenProtocol.kt`：`/vscreen/tap`、`/vscreen/swipe`、`/vscreen/key` |
| 控制面有完整 8 个动作 | `DshVscreenControl`：create / status / launch / **see / tap / swipe / key** / close |
| 坐标与时长有校验与错误码 | `DshVscreenErrors.kt`：坐标越界、swipe 时长超限 |

**所以"操作虚拟屏"在能力上是完整的**，缺的只是"让 Agent 用它"。

### 但有一个硬前置：特权通道

`VirtualScreenOwner` 两处直接依赖它：

```
L104  privilegedPort.probe()
L118  "no privileged transport can create a virtual display"
L410  "no privileged transport is available for input injection"
```

**结论：没有 Shizuku（或 root）时，虚拟屏连创建都做不到，输入注入更不可能。**

这条限制必须先在真机上确认——否则做了接入也只是"在支持的设备上能用、其余设备静默不可用"。

### 最小可行路径

给 `device.screen` 增加一个显式的目标选择：

| 目标 | 行为 |
| --- | --- |
| `real`（默认，现状） | 现有无障碍引擎 |
| `virtual` | vscreen 显示端口 + 输入注入 |

**不建议默认改成 virtual**：那会让"Agent 看不到你屏幕上的东西"，是能力倒退。

### 风险（最高的一项）

- 输入注入到虚拟屏需要特权通道（Shizuku），设备条件不满足时不可用；
- 应用在虚拟屏里的表现与真机不同（部分应用拒绝启动）；
- 需要真机大量验证，失败面不可预估。

### 真机现状（Round 117 实测）

```
adb shell "pm list packages | grep -i shizuku"   → 无任何结果
```

**这台设备上没有 Shizuku。** 因此：

- 虚拟屏**无法创建**（`privilegedPort.probe()` 失败即中止）；
- 输入注入**无法工作**；
- 结论：在这台真机上，接入虚拟屏**既做不到也验证不了**，除非先安装 Shizuku 并授权。

### 关于 Mika 的对照，需要修正说法

我之前把"虚拟屏"列为对标差距，暗示我们缺能力。**更准确的说法是**：

| | 我们 | Mika |
| --- | --- | --- |
| 虚拟屏实现 | ✅ 有（5961 行，8 个动作齐全） | 有 |
| 特权依赖 | Shizuku / root（本机未装） | 同样依赖方案，或自带特权 |
| Agent 是否使用 | ❌ 未接入 | 有 |

**差距在"接入"，不在"实现"。** 但接入的前提是设备具备特权通道——这不是代码能补的。

### 需要你决定

1. **是否要做"可选目标"接入**（不改默认，仅在特权可用时生效）？我可以做，但**无法在本机验证**；
2. 或者**先装 Shizuku** 再谈（那是环境准备，不是代码）；
3. 或者**搁置**，把精力放在 OCR / 接管 / 并发。

我倾向 **3**：在无法验证的环境里写一段"只在别的设备上才能跑"的代码，风险远大于收益。

---

## 5. 我的建议顺序

1. **用户接管**（价值明确、可测、不动默认行为）
2. **OCR**（只差一个实现，选 PP-OCR 后我可在 2–3 轮内落地）
3. **云并发**（一处改动，风险可控）
4. **虚拟屏**（影响最大，建议单独窗口做）

**你在这一轮只需回复一个词**：`接管` / `OCR` / `并发` / `虚拟屏` / `你来定`。
说「你来定」我就按上面顺序全部推进，并在每项完成后给你验证证据。
