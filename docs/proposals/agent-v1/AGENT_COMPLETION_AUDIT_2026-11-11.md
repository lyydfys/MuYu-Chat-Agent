# 本机 Agent（Kotlin Agent）完成情况深度审计

- 审计时刻：2026-11-11 18:00–18:25（+08:00）
- 基线：`bca92bc8e610234376e98fa74b6213439ba9a2fd` · 分支 `enterprise-refactor` · 提交时间 2026-11-11 14:49:27
- 工作区：**305 个受跟踪文件有内容改动（+21,835 / −6,317）**，另有 **285 个未跟踪项**，合计 **591 条脏状态**
- 子模块：llama.cpp `cd959bae`(v0.9.0)、stable-diffusion.cpp `b98234bd`、tokenizers-cpp `acbdc5a`；`git submodule status` 无 `+`/`U` 标记，`.gitmodules` 注明 patch 固定 + `ignore=dirty`
- 审计方式：源码/测试/产物只读核对 + **Lead 亲自重跑 2 个红模块**（`core:agent-contract`、`feature:agent-workspace`），未做整包构建、未上真机
- 判定用语：仅用 `PASS / FAIL / NOT_RUN / BLOCKED / NOT_APPLICABLE`，并区分「代码在盘 / 已接生产入口 / 已验证」

> 本文件是审计记录，不是完成声明。按 `MCA_PROJECT_HARD_LOCK.md` §12.4，任何未运行项不得写为通过。

---

## 0. 一句话结论

**本机 Agent 的「实现」已经远超 V1 原定范围并基本成型；「可达面」在 2026-11-11 当天被主动砍掉一半（独立工作区入口删除，详情页/审批 sheet/按任务换模型一起失联）；「验证」目前是 5 条红灯 + 1,402 个 app 层用例零结果 + 真机零证据；「交付」被 native 工具链与 591 条脏工作区同时挡住。**

分层完成度（每层独立判定，不可互相替代）：

| 层级 | 判定 | 依据 |
| --- | --- | --- |
| 设计/实现（代码在盘） | 约 9 成 | 4 个模块 39.7k 行源码 + 269 个 app 侧文件，13 项能力均有落点 |
| 生产接线（用户真能用到的面） | 约 5 成 | 聊天内 Agent 模式 + 5 个配置页 + 胶囊可用；**详情/审批 sheet/任务列表/按任务换模型不可达** |
| JVM 验证（本轮有结果的部分） | FAIL（5 红） | 834 个用例中 5 失败（contract 1、workspace 4） |
| 接线层验证（app） | NOT_RUN | 187 个测试文件 / 1,402 个 `@Test`，**0 份 XML** |
| 真机验证 | NOT_RUN | Kotlin Agent 全部真机证据为 0 |
| 交付/发布 | BLOCKED | 无新 release APK（最新 11-09）；16:26 `assembleRelease` FAILED（native QNN） |

---

## 1. 规模与构成（客观事实）

### 1.1 模块

| 模块 | main 文件 | main 行数 | test 文件 | test 行数 |
| --- | --- | --- | --- | --- |
| `:core:agent-contract` | 20 | 2,335 | 5 | 630 |
| `:core:agent-runtime` | 83 | 16,995 | 60 | 15,051 |
| `:feature:agent-workspace` | 73 | 17,829 | 32 | 6,739 |
| `:feature:agent`（智能调参） | 6 | 2,602 | 5 | 373 |
| **合计** | **182** | **39,761** | **102** | **22,793** |

### 1.2 app 接线层

`app` 下 `Agent*.kt` 共 **269 个文件 / 2,334 KB**，按目录分布：`data` 57、`tools` 34、`workflow` 16、`memory` 15、`security` 15、`inference` 13、`composition` 13、`skills` 12、`toolpkg` 12、`projection` 11、`platform` 9……

结论：**代码体量已是 ADR 0002「V1 只做 4 个内置工具」的数倍**，能力面（MCP、技能、工具包、工作流图、记忆 v2、传感器、短信、屏幕点按、终端、浏览器、Rhino JS 工具包）均由 ADR 0004–0008 扩展而来。这不是缺陷，但意味着「V1 验收矩阵」已不再描述当前产品。

### 1.3 最大的文件（硬锁 §8 预算核对）

| 文件 | 行数 | 预算 | 状态 |
| --- | --- | --- | --- |
| `app/.../composition/AgentHostAssembly.kt` | **809** | composition ≤ 800 | **超限，无 EX 记录** |
| `app/.../presentation/AgentMemoryAdminService.kt` | **880** | owner/use case ≤ 800 | **超限，无 EX 记录** |
| `core/.../run/AgentPromptedLoopCoordinator.kt` | **816** | coordinator ≤ 800 | **超限** |
| `app/.../MainViewModel.kt` | 912 | 旧债（≤1,000 允许） | 旧债 |
| `feature/.../AgentWorkspaceViewModel.kt` | 723 | 页面状态持有者 ≤ 800 | 贴上限 |
| `feature/.../ui/AgentTaskDetailScreen.kt` | 743 | Screen ≤ 800 | 接近上限 |

---

## 2. 产品面已发生结构性变化（本次审计最重要的发现）

Agent 的**入口模型**在 2026-11-11 当天被重做，但代码只删了入口，没删被入口托管的能力。

1. **独立工作区入口被删除**：`c9cea6b3`（`fix(chat): Agent 全面不可见的两处根因 + 删除侧边栏 Agent 入口`，00:04）。`AppTab.kt:14-17` 原文：*"The former `AGENT_WORKSPACE` entry that used to sit above this one is gone: agent work is an in-chat mode now…"*
2. **改为聊天内模式**：`ChatComposerModes.kt:63-67` 提供「转为 Agent 任务 / 退出 Agent 模式」；`ChatWorkflowCoordinator.kt:149` 在开启时把发送转成 Agent run。
3. **配置改为独立 Tab**：`049b07ba` 新增 `AGENT_SETTINGS`（`AppTab.kt:45`，标题「Agent 配置」），由 `McaAgentSettingsTab.kt:62` 以 `AgentWorkspaceRoute(settingsOnly = true)` 渲染 MCP/技能/工具包/记忆/工作流 5 个配置页（对应 `9be792f5` 修的「五个分区可互相切换」）。
4. **代价：被删入口托管的能力全部变成不可达代码**
   - `AgentWorkspaceRoute.kt:96-99`：`hasContent = settingsOnly || initialTaskId != null`，否则直接 `onBack()`；
   - `initialTaskId` 全仓**只有默认值 `null`，没有任何调用者传入**（`AgentWorkspaceRoute.kt:68` 定义，`:89-90` 消费，`grep` 无第二处赋值）；
   - `AgentWorkspaceContent(` 唯一调用点是 `AgentWorkspaceRoute.kt:253`，而该分支要求 `settingsOnly=false && initialTaskId!=null`；
   - 因此 **`AgentWorkspaceContent` / `AgentTaskDetailScreen`（743 行）/ `AgentApprovalSheet`（审批富上下文）/ `AgentModelPickerSheet`（按任务换模型）在生产路径上不可达**；
   - `ChatAgentTaskListPage.kt:54` 定义后无任何调用点（`internal` + 无 caller）= 死代码。

**诚实结论**：现在的「本机 Agent」用户可见面只有三块——聊天里的 Agent 模式、设置里的「Agent 配置」5 页、无障碍悬浮胶囊。**任务历史/详情/时间线、审批弹层、按任务选模型在 UI 上是断的**，尽管它们的后端、Room 表、单测都在。

---

## 3. 能力矩阵（代码 / 接线 / 验证 三列分离）

| 能力 | 代码 | 生产接线 | 验证 | 判定 |
| --- | --- | --- | --- | --- |
| 工具协议（严格 JSON、一次性 repair） | ✅ `core/agent-runtime/protocol/*` | ✅ `AgentRuntimeAssembly` 唯一 owner | JVM 471 用例 | PASS(JVM) |
| 工具执行与超时 | ✅ 竞速 `select`，超时给 `UNKNOWN`（`AgentToolExecutionPipeline.kt:262-283`） | ✅ | **未复验**（`ea91256e` 自记没赶上验证） | NOT_RUN |
| 审批（一次性 allow-once/deny、CAS、TTL 5min） | ✅ `AgentPermissionBroker`、`RoomAgentApprovalStore` | 🟡 命令链在（`MainChatScreenActions.kt:157`），**富上下文 sheet 不可达** | 1 条静态契约测试红 | PARTIAL |
| 记忆 v2 | ✅ `AgentMemoryStore`(844L) 等 15 个文件 | ✅ `AgentHostAssembly.kt:440-444` | 仅 JVM | PASS(JVM) |
| 工作流图与恢复 | ✅ `WorkflowGraphRunner`、checkpoint | ✅ `AgentHostAssembly.kt:556-584` + 设置页 WORKFLOWS 子页 | 仅 JVM；真机恢复 0 | PASS(JVM) |
| 技能 | ✅ `AgentSkillManager` 等 12 文件 | ✅ `AgentHostAssembly.kt:424-429` | 仅 JVM | PASS(JVM) |
| MCP | ✅ `AgentMcpRegistry`(753L) | ✅ `AgentHostAssembly.kt:450-461` | 仅 JVM；**真实 server 0** | PARTIAL |
| 工具包（含 Rhino JS 执行） | ✅ `AgentToolPackageFileStore`(719L)、`RhinoToolPackageScriptEngine.kt:104` | ✅ `AgentHostAssembly.kt:248` | 仅 JVM；**沙箱边界未验证** | PARTIAL(高风险) |
| 任务详情/时间线 | ✅ `AgentTaskDetailScreen`(743L) | ❌ **不可达**（见 §2.4） | 无 | FAIL(可达性) |
| 聊天集成 / live-run 卡 | ✅ `AgentLiveRunCard`、`AgentTraceBubble` | ✅ `MainChatScreenActions.kt:145,162` | 仅 JVM；app 层 0 结果 | PARTIAL |
| 悬浮胶囊 | ✅ `AgentHostAssembly.kt:653-713` | 🟡 依赖 **DSH lane** 的无障碍服务 `DshA11yController.instance` 且 `isRunning` 才显示 | 无 | PARTIAL |
| 取消与终态（四段：ack/dispatch/native/lease） | ✅ `AgentRunStopSettlement` 等 | ✅ `AgentHostAssembly.kt:486-489` | **无生产样本**；`AgentRunNotificationController` 无外部引用 | PARTIAL |
| 持久化/启动恢复/迁移 | ✅ `AgentDatabaseMigration`、`AgentStartupRecovery`(583L)、DB v35 | ✅ `MainViewModel.kt:278`、`McaProcessRuntimeOwner.kt:59` | 迁移测试仅 androidTest 源，未跑 | PASS(JVM) |
| 多模型（本地 MNN/GGUF + 云 Responses/Chat） | ✅ `McaAgentLocalModelAdapter`(714L)、`AgentCloudModelAdapter`(670L) | 🟡 send 时可选模型（`ChatWorkflowCoordinator.kt:161-164`）；**按任务换模型不可达** | 无 | PARTIAL |

> 「PASS(JVM)」= 只有 JVM 单测通过，**没有任何真机/端到端证据**。按本仓口径这类只能算「确定性验证通过」，不能写成「功能已验证」。

**软硬件一次都没验到的能力**：任务详情/时间线、悬浮胶囊真机行为、按任务换模型的 UI、Rhino 沙箱、MCP 真实 server、FGS 前后台、真实模型任务全链路。

---

## 4. 验证状态（最硬的一节）

### 4.1 本轮实测数字（Lead 亲自运行，非引用历史）

| 模块 | 用例 | 失败 | 最近时间 | 可绑定 revision | 判定 |
| --- | --- | --- | --- | --- | --- |
| `:core:agent-contract` | 39 | **1** | 2026-11-11 **18:13** | **模块干净 → 绑定 HEAD `bca92bc8`** | **FAIL** |
| `:core:agent-runtime` | 471 | 0 | 2026-11-11 16:28 | 脏树 | PASS（范围=脏树 16:28） |
| `:feature:agent-workspace` | 300 | **4** | 2026-11-11 **18:06** | 脏树（i18n 未提交） | **FAIL** |
| `:feature:agent` | 24 | 0 | **2026-11-09 08:11** | 两天前 | **NOT_RUN**（本轮） |
| `:app`（agent 相关 187 文件 / 1,402 `@Test`） | — | — | 唯一 XML 是 1 个过滤类（5 用例，16:54） | — | **NOT_RUN** |
| app/workspace androidTest（12 + 4 文件） | — | — | 无新 evidence | — | **NOT_RUN** |

**合计有本轮结果的 JVM 用例：810（39+471+300），其中 5 红；另有 1,402 个 app 用例完全无结果。**

### 4.2 5 条红灯的准确成因（都不是功能回归，但都说明流程坏了）

| # | 失败 | 成因 | 性质 |
| --- | --- | --- | --- |
| 1 | `AgentContractTypesTest.waitingAndStoppingStatesHoldActiveSlot`（`AgentContractTypesTest.kt:163`） | 生产代码**有意**把 `WAITING_USER` 从「持有执行槽」中排除（`AgentRunTypes.kt:143-158`，注释记录真机事故：一个挂了两小时的提问把后续所有 run 卡在「已到运行上限 0 轮 0 步」且任务无法删除）；该变更来自 `6472735e`（**11-09**），但测试未同步 | **测试过时**；说明 `-AgentTests` 自 11-09 起就没跑过 |
| 2-5 | `AgentApprovalSheetContractTest:36`、`AgentSettingsSourceContractTest:104`、`AgentSwitchAccessibilityContractTest:12/:23` | 这 4 条是**「把源码当文本读」**的静态契约测试，断言 `Text("允许一次")`/`contentDescription = "允许联网"`/`可能延迟` 等字面量；未提交的 i18n 迁移已把生产代码改成 `stringResource(...)`（`AgentApprovalSheet.kt:65-66,143`、`AgentModelPickerSheet.kt:112`、`AgentMcpScreen.kt:454`；文案进了 `res/values/strings_agentw_agent_approval_sheet.xml` 等 40 个新资源文件） | **测试过时**；缺陷在「i18n 批次没同步改测试」，不在 UI 行为 |

要点：这 5 条红**没有一条证明线上行为坏**；但它们让「全绿」的说法失效——当前工作区**不能**作为回归基线。

### 4.3 门禁本身有两个洞

1. **首模块失败即中断**：`-AgentTests` 依次跑 contract/runtime/workspace/app（`verify-code.ps1:221-224`），循环里 `if ($code -ne 0) { $testCode = $code; break }`（约 `:412`）。17:27 那次运行死在第一个模块（39 用例），**后三个模块根本没跑**，却会被读成「Agent lane 跑过了」。
2. **绕过门禁的裸调用**：18:06 的 `.tmp_lead_agenttests.log` 是直接 `gradlew`，没有 fingerprint 行，绕过构建锁与「tests=0 即失败」保护。

### 4.4 文档与证据的对账

| 文档说法 | 原始证据 | 判定 |
| --- | --- | --- |
| `DSH_100_PERCENT_STATUS.md:66-67` 「`-DshTests` = 2107 / 0 failed / 5 skipped」 | 10 个 DSH 模块 XML 合计 2107/0/5，16:55–16:57 | **PASS**（但那是 **DSH lane**，不是本机 Agent） |
| `V1_1_STATUS.md` 的 `118/0/0`、`3245/0` | 非当前树结果 | 不可引用（§12.4） |
| `DSH_PARITY.md:70` 「原生终端页 ❌ 未做」 vs 状态文档「22 测试」 | 22 用例通过、源码在盘 | DSH_PARITY **过期** |
| `DSH_PARITY.md:127` 「应急恢复尚未接组合根」 vs 实测 | `DshHostAssembly.kt:246` 已接线 | DSH_PARITY **过期** |
| `DshMobileSeamInstallerTest` 「6/6」 | XML 为 8 | 数字不符 |
| Agent 真机证据 | 最新一张手工截图 2026-10-20；`artifacts/dsh-verify/*` 58 张截图**无一张绑定 APK SHA-256** | 真机证据 **NOT_RUN/BLOCKED** |

> 另注：审计期间 `docs/architecture/DSH_MOBILE_PARITY.md`(18:17) 与 `DSH_SLOT_MOUNT_POINTS.md`(18:11) 被**本会话之外的写入者**改动。以文档 mtime 当基线在本仓不可靠。

---

## 5. 缺陷线：这一天「证伪的前提」多于「修好的缺陷」

2026-11-11 共 61 条 commit，其中 agent 相关约 50 条。逐条核对后的分类：

| 缺陷/症状 | 状态 | 证据 |
| --- | --- | --- |
| 「79 分钟僵尸 run 占槽」 | **MISDIAGNOSED**：实际 4 秒跑完，差值是两个时钟原点之差 | `562b8593`→`c7bd5001`→`b4dc2783`→`bca92bc8` 自陈两次推断被自家数据推翻 |
| 「发消息 19.4 秒无首帧」 | **NOT_REPRODUCED**：点错坐标 (887,827)，真实按钮 (1306,1792)；实测 141ms | `ba198c5f` |
| 「一次发送连数据库都没进」 | **NOT_REPRODUCED**：同源坐标错误 | `8ad5a27f` 被 `ba198c5f` 一同作废 |
| 工具调用偶发 ~30s（16 次恰 30s、1 次 330s，均报 SUCCEEDED） | **OPEN（P0，根因未定）** | `47f56ef2`/`31aa0cda`/`20163328`；中位数 0.2s、25% 贴阈值 |
| 工具超时改「竞速」不再依赖工具配合取消 | **UNVERIFIED**（代码在，从未复验） | `AgentToolExecutionPipeline.kt:262-283`；`e9d7de4b`；`ea91256e` 自记没赶上验证 |
| 调度槽泄漏（提前退出的 run 不还槽 → 后续任务永不执行） | **FIXED**（代码+部分真机 `seq 0→12`） | `07a7fb1b` → `AgentOwnerExecution.kt:220-264` |
| 步骤看门狗跨 run 泄漏（新 run 一步未跑就判预算超限） | **FIXED + 真机复验**（当日唯一双绿） | `f229ad46` + `606bc344`（`AgentPromptedLoopCoordinator.kt:111`） |
| 日期字段混基准：`createdAt/updatedAt` 写的是开机毫秒 | **OPEN（P1，两次修复两次回退）** | `AgentOwnerRunCommands.kt:65,71-72,99,113-114` 用 `clock.nowMillis()`；注入的是 `AgentSystemMonotonicClock`（`nanoTime()/1e6`，**无 Unix 原点**）；`AgentDateClock` 已被回退删除 |
| `NonCancellable` 里等 Room 事务 → 不可取消 | **OPEN（P1，结构未动）** | `AgentToolExecutionPipeline.kt:106,321,408`、`AgentToolBatchExecution.kt:265` |
| 审批路径「事务内再开事务 = 必然自锁」 | **MISDIAGNOSED**（"必然"被推翻，结构仍在） | `bd9e0be6` 提出，`c7bd5001` 7 分钟后撤回；Room 同协程可重入 |
| 抓线程栈失败（30s 停滞无法定根因） | **OPEN（能力缺口）** | `bca92bc8`/`1b4c1663`：主包非 debuggable，`kill -3` 被拒；diagnostic 变体 782/656MB 装不进 MIUI |
| 载荷缺 `@deepseek-ai/dsh-client-ui-slots`（7 处 require） | **OPEN（P1，属 DSH lane）** | `DSH_SLOT_MOUNT_POINTS.md`；命中路径 0、require 7 |
| `assembleRelease` C++ 报 `unknown type 'QnnExecutableGraph'` | **非 agent 缺陷** | 类型是本项目自有 struct（`qnn_executable_graph.hpp`）且已被 include；真因是本机缺 QAIRT SDK root 时 `verifyMcaQnnSdkHeaders` 必失败（`core/native/build.gradle.kts:279-291`），产品构建强制 typed bindings（`scripts/build.ps1:323`） |

**方法学问题（比单个 bug 更重要）**：多次事故的共同根因是把「静态快照 / 单一时钟基准」当成「持续状态」——用 `createdAt` 减 `now` 当停滞时长、复用不随设备更新的 `.tmp-dbz2/mca.db`、把少量样本读成普遍现象。唯一真正值得追的 30 秒停顿，因拿不到线程栈只能靠推断改代码。

---

## 6. 架构与硬锁风险（新增扩张）

| 风险 | 事实 | 级别 |
| --- | --- | --- |
| **全局状态新增 Agent 业务字段** | `MainUiState.kt:267` 新增 `agentModeEnabled`，由 `WebSearchConfigOperations.kt:571,578` 写、`ChatUiStateMapping.kt:458`/`ChatScreen.kt:609` 读。与 ADR 0002 D8「MainUiState 不增加 Agent 字段」及硬锁 §6 相抵 | P1 |
| **架构门禁是假绿（Rule 13）** | `check_architecture_rules.py` 对 `MainCoordinatorHost.kt` 执行 `if not path.is_file(): continue`，而该文件**已不存在**（`app/.../composition` 只有 `AgentHostAssembly`/`DshHostAssembly`/`VideoHostAssembly`）→ 「Host 无 Agent 能力」这半条**空转**；且正则 `\bAgent(Run\|Task\|…)\b` 匹配不到 `agentModeEnabled` | P1 |
| **composition god-object 超预算** | `AgentHostAssembly.kt` 809 行（runtime/toolpkg/workflow/schedule/package/skill/mcp admin + overlay + FGS + notifier 全在一处，30+ 能力 getter），无 EX 记录 | P2 |
| **跨 lane 耦合** | Kotlin Agent 的悬浮胶囊依赖 **DSH lane** 的无障碍单例 `DshA11yController.instance`（`AgentHostAssembly.kt:655-658`）；a11y 未绑定即无胶囊 | P2 |
| **第三方 JS 在 app 进程内执行** | Rhino 工具包已接线（`AgentHostAssembly.kt:248`），沙箱/越权边界无验证 | P1（安全） |
| 第二套运行时 | **未违规**：`AgentRuntimeAssembly` 明确不持 engine/native handle，复用既有 facade/engine | — |
| `Any?` 注入 | **未扩张**：composition 无命中；`agent/` 下 236 处 `Any?/as?` 均为 JSON/JS 收窄，非 DI 回退 | — |
| 未提交批次 | 21.8k 行 i18n：22 个 agent-workspace 文件、338 个新资源文件、**未触碰 `core/agent-runtime`**；混有 25 个根目录临时脚本；`AGENTS.md` 与 `UniversalDeviceAdmissionPolicyTest.kt` 的本地保护须核对 `.git/info/exclude` | P1 |

---

## 7. 完成情况总判断

**已经真正完成的**（可写「完成」，但仅限实现与 JVM 确定性层）：
- 契约层（39 用例中 38 绿）、运行时编排（471/471）、持久化与迁移结构、启动恢复对账
- 工具协议/审批/记忆/工作流/技能/MCP/工具包的**代码与单测**主体
- 调度槽归还、看门狗跨 run 泄漏两个真机级修复
- 聊天内 Agent 模式 + 「Agent 配置」5 页接线

**完成一半的**：
- 详情/时间线/审批弹层/按任务换模型：代码齐、UI 不可达（本次删除入口造成）
- 取消四段时间线、胶囊、FGS：有代码、无生产/真机样本
- 工具超时竞速、MCP 真实 server、Rhino 沙箱：有实现、无验证
- `feature:agent`（智能调参）24 用例：两天前结果，本轮未跑

**明确没完成的**：
- app 接线层 1,402 个用例的**当前结果**（0 XML）
- 任何真机端到端证据（0）
- 日期时钟正确性（两次回退，当前仍写开机毫秒；脏数据量按作者自述 run 81/81、event 1397/1399）
- 30 秒工具停滞的根因（P0，唯一被证明真实存在且未修的缺陷）
- 可发布产物（无新 release APK；native QNN 工具链缺口）

**不建议对外表述的**：「Agent 已全部完成 / 全绿 / 已验证」。可对外表述的是：「本机 Agent 的运行时与数据面已成型并通过 JVM 确定性验证；UI 面正在从独立工作区迁移到聊天内模式，迁移期有 5 条静态契约测试未同步；真机与发布验收尚未开始。」

---

## 8. 建议的下一步（按正确性排序，非按工作量）

**P0（不做则无法把当前树当基线）**
1. 恢复绿灯：把 4 条静态源码契约测试改成**资源无关**断言（断言 `stringResource(R.string.x)` 存在 + 校验资源 XML 内容），再同步 `AgentContractTypesTest` 的 `WAITING_USER` 槽位断言；跑一次完整 `-AgentTests`（建议先把门禁的 `break` 改为「全跑完再汇总」，否则永远只覆盖第一个模块）。
2. 30 秒工具停滞：先解决「拿不到线程栈」（把 diagnostic 变体的 native 符号/QAIRT 依赖分离，或走 `am dumpheap`）；**没有栈就不要继续改代码猜根因**。
3. 发布链路：接 QAIRT SDK root（或明确走 `-PmcaQnnTypedBindingsRequired=false` 的 debug 路径），恢复 `assembleRelease`；当前无新 release 包 = 不可发版。

**P1（影响正确性/可用性）**
4. 日期时钟一次性收口：`AgentTask`/`AgentRun` 全部日期写入改到独立 `dateClock`（`AgentOwnerRunCommands.kt` 是唯一坏点），保留真时长用法不动；补 `ManualAgentDateClock` 测试；对已脏的 `createdAt` 做回填或显式降级展示。零散替换已被两次回退证明不可行。
5. 入口决策：既然工作区入口被删，就要么把「任务列表/详情/审批」接进聊天侧（`ChatAgentTaskListPage` 已有实现却无调用点），要么明确接受这些能力暂不可达并删掉死代码；不要让 743 行详情页长期挂在不可达分支上。
6. `NonCancellable` 里的事务等待加不依赖协程取消的边界（独立线程超时 + 账本可重试），并补「run 已不可能推进就释放单槽」的显式路径。
7. 修 Rule 13 的两个洞（补 `MainCoordinatorHost` 的实际文件名/路径，正则覆盖 `agent*` 小写前缀），让 `agentModeEnabled` 这类偏离**能被门禁发现**而不是事后人肉发现。
8. i18n 批次落地前先跑 `:feature:agent-workspace:testDebugUnitTest` + `:app:testDebugUnitTest`（1,402 个 agent 用例至少跑一次），把 21.8k 行从「未验证」变成「已验证」。

**P2（债务）**
9. `AgentHostAssembly`(809) / `AgentMemoryAdminService`(880) / `AgentPromptedLoopCoordinator`(816) 补 §15 例外条目或按真实热点拆分。
10. 清理 25 个根目录临时脚本与 285 个未跟踪项，核对 `.git/info/exclude` 对本地-only 文件的保护。
11. 更新 `DSH_PARITY.md` 的 3 处过期条目与 `DshMobileSeamInstallerTest` 数字；不要让文档继续与源码互相打脸。

---

## 9. 证据索引

- 契约与状态：`core/agent-contract/src/main/java/com/muyuchat/core/agent/contract/AgentRunTypes.kt:124-158`
- 槽调度与归还：`core/agent-runtime/.../run/AgentOwnerExecution.kt:63-69, 220-264`
- 工具超时竞速：`core/agent-runtime/.../run/AgentToolExecutionPipeline.kt:262-283`
- 时钟基准：`core/agent-runtime/.../run/AgentMonotonicClock.kt:17`；日期写入：`.../run/AgentOwnerRunCommands.kt:65,71-72,99,113-114`
- 入口删除与配置 Tab：`app/.../AppTab.kt:14-17,36-45`；`app/.../McaAgentSettingsTab.kt:43-62`
- 不可达面：`feature/agent-workspace/.../AgentWorkspaceRoute.kt:68,89-99,249-253`；`.../ui/AgentWorkspaceContent.kt`
- 全局状态偏离：`app/.../MainUiState.kt:267`；写入者 `app/.../WebSearchConfigOperations.kt:571,578`
- 门禁：`scripts/verify-code.ps1:221-224, 412`；`tools/architecture/check_architecture_rules.py`（Rule 13）
- 测试结果：`core/agent-contract/build/test-results/testDebugUnitTest/*.xml`（18:13）；`feature/agent-workspace/build/test-results/testDebugUnitTest/*.xml`（18:06）
- 构建阻断：`core/native/build.gradle.kts:279-291`；`.tmp_audit_assemble.log`
- DSH lane（另一条线，未被本审计计入）：`docs/architecture/DSH_100_PERCENT_STATUS.md`、`DSH_PARITY.md`、`DSH_MOBILE_PARITY.md`

---

*审计边界：本文件未运行整包构建、native 编译、instrumentation 或真机测试；以上所有「FAIL/NOT_RUN/BLOCKED」均按原始证据判定，凡未验证项不写成通过。*
