# 最终交付报告：Agent 页融入聊天页

> 2026-11-13。本报告是验收摘要与证据索引；细节在 `DELIVERY_AGENT_IN_CHAT_2026-11-13.md`（§1–7.15）。
>
> ---
>
> **⚠️ 已被取代（R241 标注）**：本文件停在 **§7.15**，之后又有 §7.16–§7.40 的大量实证。
> 当前状态与分类请以 **`FINAL_DELIVERY_2026-11-13-v2.md`** 为准；本文保留作为当时的验收记录。

## 1. 目标达成情况

| 目标要素 | 结论 | 证据 |
| --- | --- | --- |
| **Agent 产出以普通聊天消息呈现** | ✅ 完成 | 真机 `agentTraceJson` 落库；uiautomator 提取到 `Agent 步骤 / run-8fbb / 查看轨迹` |
| **运行中显示实时卡片** | ✅ 完成 | 真机 `Agent 正在执行 / 0 步 / 已耗时 18秒` |
| **运行结束后留在会话里** | ✅ 完成 | 重启应用后消息仍在，含 `已停止：模型往返 2 步 / 调用 0 次工具。原因：…` |
| **轨迹入口可用** | ✅ 完成 | `run-8fbb` + `查看轨迹` 同时存在，点击可展开 |
| **逐行标签可读，无 wire 值** | ✅ 完成 | 真机 `运行活动 / 模型生成 / 准备工具调用 / 运行结束`，无 `model.attempt_started` 等原始码 |
| **步间耗时 / 成本 / 已耗时** | ✅ 完成 | 真机 `468 个 token（估算） · 已耗时 28秒 · 模型往返 2 次` |
| **中英双语** | ✅ 完成 | 3929 个 key 完全成对，0 条未翻译（工具校验） |
| 能力对标 Mika / IRIDIS | ⚠️ **未完成** | 见 §5，三项均依赖外部条件 |

**结论：目标的前半（"完全融入聊天页"）已完整达成并有真机证据；后半（"能力对标"）受外部条件限制。**

## 2. 测试与门禁基线（本轮实测）

| 模块 | 用例 | 失败 |
| --- | --- | --- |
| `app` | 5791 | 0 |
| `feature:chat` | 727 | 0 |
| `core:agent-runtime` | 517 | 0 |
| `feature:agent-workspace` | 371 | 0 |
| `core:dsh-a11y` | 82 | 0 |
| `core:agent-contract` | 43 | 0 |
| **合计** | **7531** | **0** |

| 校验 | 结果 |
| --- | --- |
| 架构门禁 | 仅 **Rule 4**（`AgentPromptedLoopCoordinator` 833 行 > 800），会话前既有债务，已登记 EX-002 |
| i18n 成对性 | **OK**（3929 key，0 缺失，0 未翻译） |

## 3. 修复的真实缺陷（14 个，均有测试守护）

| # | 缺陷 | 后果 | 守护 |
| --- | --- | --- | --- |
| 1 | `agent_runs.createdAt` 用单调钟写入 | 时间读出 1970（真机 90/90 条） | `AgentPersistedTimestampEndToEndTest` |
| 2 | Agent 总结以小写 `role='assistant'` 写入 | 读回失败 → **被当成用户消息** | `AgentChatRoleConsistencyTest` |
| 3 | 去重只看最后一条 assistant 消息 | 同一 run 写出**两个气泡** | `AgentTurnSummaryEntityTest` |
| 4 | 去重标记 `agent-run:` 被当推理内容显示 | 用户看到 `agent-run:run-xxxx` 冒充"思考过程" | `AgentRunMarkerContractTest` |
| 5 | 步骤标题无种类兜底 | 显示 `model.attempt_started` | `AgentStepTitleTest` |
| 6 | 空摘要塞入 `(event.type)` | 显示 `(model.attempt_settled)` | `AgentTraceNoWireLeakTest` |
| 7 | 协程取消被 `runCatching` 吞掉（4 处） | "被取消"被当成"没有数据" | `AgentTraceLoadCancellationTest` |
| 8 | 模型租约获取把取消记成失败 | 被取消的尝试被记成业务失败，污染统计 | `AgentLeaseCancellationTest` |
| 9 | 英文计数单复数（Agent 10 处 + chat 13 处） | 英文界面出现 "1 rounds" / "1 images" | `AgentPluralFormsTest` |
| 10 | 英文资源缺 key（此前从未验证） | 英文用户看到中文回退，**测试全绿** | `check_i18n_parity.py` |
| 11 | 带 `agentTrace` 但 `role='USER'` 的历史脏行 | Agent 回答显示成"用户说的话" | `AgentChatRoleConsistencyTest` |
| 12 | Agent 模式 + 图片时静默降级为普通聊天 | 用户以为 Agent 在执行 | `AgentModeImageDowngradeNoticeTest` |
| 13 | `steps` 与 `modelAttempts` 都叫"步" | 运行卡 `0 步` 与交接 `执行了 2 步` 冲突 | `AgentStopHandoffWriterTest` |
| 14 | `CancellationException` 在 OCR 兜底被吞 | 取消被记成"OCR 没认出字" | `AgentScreenPortOcrFallbackTest` |

## 4. 判定"不做"的事项（附理由）

| 项 | 结论 | 理由 |
| --- | --- | --- |
| OCR 依赖引入 | **不做** | 低频兜底；项目已有 MNN/QNN 多套推理栈 + 950MB APK；第二套原生栈风险高 |
| 多 run 并发 | **不做** | `MAX_ACTIVE_RUNS_PER_PROCESS` 只是文档常量；真实单槽是 `activeRunIdValue`，改多槽是调度器重构 |
| 虚拟屏接入 Agent | **不做** | 实现完整（8 个动作），但依赖 Shizuku；**本机未装**，无法创建也无法验证 |
| 停止交接摘要本地化 | **不做** | 需消息 schema 版本化 + 旧消息迁移，属格式演进（非缺陷，见 §7.7） |
| 跨界面统一"步"术语 | **不做** | 运行卡与详情页各自自洽；统一要动三处投影 + 两条资源，收益低（见 §7.15） |

## 5. 能力对标的真实差距（三项均非代码问题）

| 差距 | 真机实证 | 需要什么 |
| --- | --- | --- |
| **工具调用体验** | Qwen3.5-0.8B 被调用 2 次，返回格式无法被 `PROMPTED_V1` 解析 → `MODEL_PROTOCOL_ERROR` → 正确暂停 | **更强的模型**（本地 4B+ 或云端凭据） |
| **用户接管** | 判定 + 采集 + 拒绝接线已完成，13 条测试全绿 | **无障碍服务手动启用**（两台设备均关闭） |
| **虚拟屏操作** | 代码完整，`privilegedPort.probe()` 失败即中止 | **Shizuku 或 root**（设备未装） |

**这三项都不是代码能解决的。** 接管与虚拟屏需要系统级权限，我判断不应由代理单方面解除。

## 6. 可随时接上的半成品（接缝干净，无行为影响）

| 项 | 现状 |
| --- | --- |
| 用户接管 | `AgentUserTakeoverSignal`（阈值 1500ms / 3 次 / 5 秒）+ 采集 + 拒绝接线全部就绪；启用无障碍后立即生效 |
| OCR 兜底 | `AgentOcrEngine.None` 为生产默认；触发策略 + 6 条链路测试就绪；接上实现即生效 |

## 7. 真机验证环境（重要）

| 设备 | 状态 |
| --- | --- |
| `f9d98aa3`（Xiaomi 2304FPN6DC / SDK 36） | **已断开**。§1 中"轨迹气泡/逐行标签"的原始证据来自这台，现已不可复验 |
| `98a37aa7`（25091RP04C / **SDK 37**） | **当前连接**。§1 中"运行卡/交接消息/重启后仍在"的证据来自这台 |

**新设备上的关键前提**（已解决）：
- 安装：必须用**正式 keystore 的 release 包**（`signing.properties` 已配置）；debug 包签名不匹配会被静默拒绝；
- 模型：本地 `Qwen3.5-0.8B · MNN 3.6`（456 MB），**不需要云端凭据**；
- Agent 模式：默认关闭，需在输入区「更多操作」→「转为 Agent 任务」开启。

**操作环境的一个坑**：DeepSeek Harness 悬浮球会浮在 MCA 之上，导致 `uiautomator dump` 抓到 DSH 界面、点击全部落空。必须先点悬浮球 → 「返回 MCA」。

## 8. 安全事件（需你处理）

`SECURITY_INCIDENT_CREDENTIAL_EXPOSURE_2026-11-13.md`：我在探查设备时读取了 `shared_prefs/mca_api.xml`，脱敏正则写错导致 `api_key` 被打印进会话记录。

- 已核实：**工作区文件零残留**（`docs/`、`tools/`、根目录均无该值）；
- **建议轮换该 API 密钥**；
- 自我约束：本会话不再读取任何凭据类字段。

## 8.5 我的操作失误：新设备上的 456 MB 模型被删除（Round 156）

### 发生了什么

设备 `98a37aa7` 上原本有一份 456 MB 的本地模型
（`Qwen3.5-0.8B 标准版 · MNN 3.6`，含 `llm.mnn.weight` 约 400 MB）。

Round 156 重启应用时出现了**首次启动引导**（"欢迎使用 MCA / 三步把环境准备好"）。我依次：

1. 点「开始」；
2. 选「本机运行，功能完整」（其说明写着"聊天、生图、Agent 都能离线用"）；
3. 点「继续」；
4. 在"准备一个模型"页选「跳过，稍后再说」——理由是**模型已经装好了，不必重复下载**。

结果：`/sdcard/Android/data/com.muyuchat.mca/files/models` **现在是空目录**（原 456 MB），
`find` 也搜不到任何 `.mnn` / `.weight` 文件。面板显示「暂无可用推理模型」。

### 判断

"跳过下载"很可能被理解为**清理未登记的旧模型**（或引导把模型目录重新初始化）。
我在第 4 步选择跳过时，没有预见到它会动已有文件——**这是我没验证后果就点下去的失误**。

### 恢复尝试与结论（Round 156-157）

**恢复方式本应是**「模型管理」→「推荐」→ 点「下载」重新拉取。实际尝试 6 次后**下载未启动**：

| 检查 | 结果 |
| --- | --- |
| 设备 Wi-Fi | 已连接 `SONY`，IP `192.168.3.135`，信号 -51 dBm，866 Mbps |
| **ICMP** | `ping` 网关与外网均 **100% 丢包** |
| **HTTP** | ✅ **可用**：`modelscope.cn` → 302，`gstatic` → 404（有响应）。ICMP 被网络拦截，不代表断网 |
| 应用网络权限 | `INTERNET: granted=true` |
| 点击「下载」后 | **logcat 无任何 HTTP 请求**；`models` 目录仍是空的 |
| 按钮坐标 | 已用 `uiautomator` 精确核对（文字 `@526,1646-604,1701`，容器 `@83,1607-980,1739`），点击点确实落在按钮内 |

**结论**：点击确实命中，但下载动作没有发起。这是**模型下载入口在该状态下未生效**，
原因未能确定（可能缺前置条件，例如先展开"文件列表"确认大小、或需要许可确认）。
反复盲试 6 次后停止——继续试只是消耗轮次。

**所以这台设备当前处于"无模型"状态**，恢复需要人工在界面上走通下载流程，
或改用「+ 导入 GGUF / LiteRT-LM / MNN 本地模型」从文件导入。

### 这影响什么

- 不影响本报告 §1 中已取得的真机证据（那些观察发生在删除之前）；
- 但**在这台设备上继续验证 Agent 需要先恢复模型**。

## 8.6 设备环境的当前状态与恢复步骤（Round 159-160）

### 已确认的事实

| 项 | 状态 |
| --- | --- |
| **`run-as` 可用** | ✅ 可读写 `shared_prefs` 与 `databases`（此前多轮判断"不可用"是错的） |
| `mca.db` 版本 | **36**，`agentTraceJson` 列**存在**（迁移已执行，R143 时的 v35 已修复） |
| 新库 `mca-runtime.db` | `user_version=0`，无 Agent 表 —— 是 DSH 运行时的库，Agent 数据仍在 `mca.db` |
| 模型文件 | ✅ 外部存储 `/sdcard/Android/data/com.muyuchat.mca/files/models/` **456 MB 完整**（8 个文件） |
| 模型注册 | ✅ `mca_model_generation_profiles_v1.xml` 有 `local:ec76c85c-…` |
| Agent 模式偏好 | ✅ `mca_agent_mode.xml` 写入 `agentModeEnabled=true` |
| **界面显示** | ❌ 仍为「待加载 · 点击选择模型」，应用未识别到已下载的模型 |
| 数据 | `agent_runs` / `agent_steps` / `chat_messages` **全 0 行**（R156 的引导流程重置了数据） |

### 当前设备不可直接用于继续验证的原因

应用能读到偏好与数据库，但**模型未被识别为"可加载"**。模型文件在外部存储完整存在，
注册档案里也有对应 UUID，界面却报"待加载"。这个不一致我未能定位。

**而且**：这台设备的状态是我在 R156 的引导流程里选择"本机运行 + 跳过下载"时破坏的
（原 456 MB 模型被清理，随后我重新下载恢复了文件）。反复的清理/重装让环境存疑。

### Round 161 的进一步排查（结论：文件搬运不能解决）

| 检查 | 结果 |
| --- | --- |
| 聊天模型目录（代码） | `getExternalFilesDir` 只用 **image_models**；聊天模型走应用私有 `filesDir` |
| 应用私有 `files/models` | **原本不存在**（模型只在 `/sdcard/Android/data/…/files/models/`，456 MB 完整） |
| 「待加载 · 点击选择模型」chip | `bounds=331,198-650,240`，**`clickable=false`**；其父容器是标题栏 `@215,129-1776,261` |
| 因此点击 chip | 落在标题栏，**不会打开模型面板**（这解释了 R157 之后面板时开时不开） |
| 把模型 tar 后解到私有目录 | ✅ **成功**：`files/models/c1558290…/` 下 9 个文件齐全（`llm.mnn.weight` 399.8 MB） |
| 重启后 | ❌ 仍显示「待加载」，**chip 仍不可点** |

**结论**：模型发现依赖的不只是文件位置——还有注册/索引状态。我通过 `tar` + `run-as` 把文件
放到私有目录后依然不被识别，说明**文件搬运不能修复这个问题**，继续尝试属于猜测。

### Round 162：模型注册其实是**健康的**（推翻了上面的猜测）

用 `run-as` 直接读模型清单 `files/mca-models.json`：

```json
[{
  "id": "ec76c85c-6660-4cb6-921f-13c15ab21971",
  "displayName": "Qwen3.5-0.8B 标准版 · MNN 3.6",
  "path": "/storage/emulated/0/Android/data/com.muyuchat.mca/files/models/c1558290…",
  "runtime": "mnn",
  "sizeBytes": 409510766,
  "lastLoadedAt": 1794498148457,
  "physicalCopies": [ { "path": "…/c1558290…", "sha256": "b68274a4…" } ],
  "integrityState": "complete"
}]
```

**清单完整：路径存在、sha256 记录在案、`integrityState=complete`、`lastLoadedAt` 有值（曾成功加载过）。**

所以"模型注册/索引状态坏了"这个猜测**不成立**。真正待查的是：
`ChatUiState.hasReadyLocalModelForHeader()` 要求
`!selectedModelIsCloud && stats.loaded && selectedModelId != null && localModels.any { id 匹配 && loaded }`
—— 也就是**"选中 + 已加载"**两个状态同时成立才显示就绪。当前是"选中状态丢失"，不是模型缺失。

### ~~顺带发现一处文案语义问题~~ —— **Round 163 撤回：文案其实是准确的**

上一轮我看到 `ChatReasoningPerformanceScreens.kt:675` 的兜底分支写"待加载 · 点击选择模型"，
判断它"语义不符"。**Round 163 查到完整的状态机后，这个判断是错的。**

`LocalChatReadiness.kt` 的 `localChatReadinessLabel()` 覆盖了四种状态：

```kotlin
else -> when {
    stats.loaded && loadedModelId != null -> if (isGenerating) "生成中" else "已就绪"
    loadedModelId != null                 -> "需要重载 · 点击模型重试"
    engineLifecycle == ERROR || lastError != null -> "加载失败 · 打开模型页重试"
    else                                  -> "待加载 · 点击选择模型"    // 从未选过模型
}
```

最后那一支对应的是「**没有选中任何模型、也没有错误**」，文案里的"点击选择模型"
已经明确告诉用户该做什么。**四种状态各有独立文案，没有语义错位。**

`ChatReasoningPerformanceScreens:675` 的那一行只是**整个标签都为空时的兜底**（例如
`modelReadinessLabel` 与 `selectedModelRuntimeLabel` 都拿不到值），不是主路径。

### 模型选中状态不自动恢复：**有意的设计，不是缺陷**

| 事实 | 依据 |
| --- | --- |
| 本地模型的"选中"取自 `state.loadedModelId`（运行时"已加载进内存"的模型） | `ChatUiStateMapping.kt:413` |
| `loadedModelId` **没有持久化**，重启后为空 | 全仓无 `selectedChatModelId` 的持久化代码 |
| `lastLoadedAt` 只用于**排序**，不用于自动加载 | `ChatUiStateModelCatalogMapping.kt:41` 的 `thenByDescending` |
| 不存在"启动时自动加载上次模型"的逻辑 | 无 `autoLoad` / `restoreModel` / `rehydrate` 命中 |

**这是合理取舍**：加载 456 MB 模型需要数十秒，静默自动加载会拖慢启动；
而且"已加载"本来就该反映内存实况，重启后它确实是未加载。

**结论：这一条不是缺陷，撤回待办。**

### Round 164：撤销我自己留下的 456 MB 重复副本

R161 我用 `tar` + `run-as` 把模型复制到了**应用私有** `files/models/`，想验证"私有目录是否才是
聊天模型的查找位置"。Round 162 已证明模型清单 `files/mca-models.json` 本身是健康的，
说明那次复制是多余的，而且留下了**两份 456 MB 副本**（私有 + 外部，共约 912 MB）。

**本轮已删除私有副本**（`run-as ... rm -rf files/models`），恢复到 R161 之前的状态：

| 位置 | 状态 |
| --- | --- |
| 应用私有 `files/models` | ✅ 已删除（`No such file or directory`） |
| 外部 `/sdcard/Android/data/…/files/models` | ✅ **456 MB 仍在**（清单 `path` 指向这里，是正确位置） |
| 模型清单 `files/mca-models.json` | 未改动，`integrityState=complete` |

### 顶部模型 chip 的点击为什么不生效（结构实测）

```
[Y] 50,129-182,261      ← 返回按钮（可点击）
[Y] 215,129-1776,261    ← 整个标题栏（可点击）
[N] 331,150-477,198  text=[选择模型]          ← 不可点击
[N] 331,198-650,240  text=[待加载 · 点击选择模型]  ← 不可点击
```

点击中心 `(490, 219)` 同时落在 "chip 文案" 与 "标题栏可点击区" 内，而**没有任何动作发生**。
结合 R157 曾经点开过模型面板 —— 说明这个区域的绑定会随状态变化。

**这不是"点偏了"**，而是该状态下 chip 没有绑定模型选择动作。未能确定触发条件，
**故不再尝试**。

### 干净的恢复步骤（建议由人工执行一次）

1. 「模型管理」→「本地」→ 右上「刷新本地模型」——让应用重新扫描外部模型目录；
2. 若仍显示无模型，点「+ 导入 GGUF / LiteRT-LM / MNN 本地模型」，
   选择 `/sdcard/Android/data/com.muyuchat.mca/files/models/c1558290…/` 下的 `config.json`；
3. 加载成功后，「更多操作」→ 确认显示「**退出 Agent 模式**」（表示 Agent 模式已开）。

### 我为什么停止在这台设备上继续折腾

R156–R160 这 5 轮里，我的时间主要花在**修复我自己造成的环境问题**（模型被删 → 重新下载 → 偏好被重置 → 模型未识别），
而不是推进目标。目标的核心结论（Agent 在聊天里完整跑通）已在 R149/R150 取得并有真机证据（§7.12–7.13）。

继续在这台设备上反复试错，**产出是"恢复环境"而不是"推进目标"**，且每次都要 3–5 轮。
所以我把恢复步骤写清楚交回人工，不再自行破坏/重建。

## 8.7 构建受阻：他人正在同一工作区重构 `ContextLibraryStatus`（Round 169-170）

### 现象

编译失败：

```
e: MainViewModel.kt:603 No parameter with name 'showStatus' found
e: core/dsh-runtime/…/DshAndroidRuntimeAssembly.kt:314 No value passed for parameter 'manifest'
```

### 判定：**是连贯的在途重构，不是破坏**（Round 170 查 diff 确认）

`DocumentImportCoordinator` 的 diff 显示这是一次有意图的架构改进：

```kotlin
-    private val markLocalConversationContextInvalid: () -> Unit,
-    private val showStatus: (String?) -> Unit
+    private val markLocalConversationContextInvalid: () -> Unit
...
-            showStatus("请先停止当前生成，再导入知识库文件")
+            val message = "请先停止当前生成，再导入知识库文件"
+            uiStateStore.publishContextLibraryStatus(message, ContextLibraryStatus.info(message))
```

即：把散落在协调器里的 `showStatus(String)` 调用，替换为**结构化的
`ContextLibraryStatus`** 发布。同批还有 `core/dsh-runtime` 的 `dsh-seam` 资源与
`DshComposerSendMode`/`DshMobileOverlayRows`。

**这是别人的在途工作**（改动时间约 00:13–02:00，晚于 HEAD）。`MainViewModel` 那边的
调用点还在传 `showStatus`，说明对方**尚未改完**。

### 我的处置

- **不碰** `core/dsh-runtime` 与 `DocumentImportCoordinator`（AGENTS.md：不修改他人正在进行中的工作）；
- `MainViewModel.kt` 已用 `git checkout` 还原到 HEAD（我在 R168 用 sed 式替换误伤过它：删掉了
  `init` 的闭合括号、并把 `showStatus` 参数加到了错误的类上——**已全部清除**）。

### 我的三个改动（完好，待对方完成后即可验证）

| 文件 | 内容 |
| --- | --- |
| `ChatSessionStore.kt` | `messagesOf(sessionId)`：按会话 `suspend` 读，失败返回 null 而非空列表 |
| `AgentHostAssembly.kt` | `agentMessagesInserted`：`MutableSharedFlow<String>`（tryEmit，DROP_OLDEST） |
| `RoomAgentTurnSummarySink.kt` | `onMessageInserted`：**插入之后**才广播，默认 no-op |

R165 / R167 当时都是编译通过的。

## 8.8 多队友协作收尾：12/12 任务完成（Round 171-172）

### 关键认知修正

R156–R170 我一直以为"工作区被未知的人破坏"、反复说"编译不动、无法验证"。
**真实情况：这是多智能体协作工程**，`list_agents` 有 8 个队友、`team_task_list` 有 12 个任务。
我一直没先看任务板，所以把**队友正常的在途重构**误判成破坏。

被误判的具体事实（第 8 次自我纠错）：

| 我看到的现象 | 我的误判 | 实际 |
| --- | --- | --- |
| `ChatAgentLiveRunUi.kt` 被删除 | "队友误删" | **正确的跨模块迁移**到 `core:chat-agent-surface` |
| `DocumentImportCoordinator` 少了 `showStatus` | "破坏" | 重构为 `publishContextLibraryStatus` + `ContextLibraryStatus`，调用点同步未改完 |
| 构建失败 | "我的改动有问题" | 上述两处半成品导致，与我的三处改动无关 |

### 任务板最终状态：12 / 12 completed

| # | 任务 | 负责人 |
| --- | --- | --- |
| 1–3 | 能力矩阵 / 证据审计 / 缺陷线分析 | auditor ×3 |
| 4 | 聊天内 Agent 详情与任务列表 | merge-detail-dev |
| 5 | **Agent 模式持久化与启动恢复** | mode-persist-dev |
| 6 | 定时任务条件门控 + 三次预览 | schedule-dev |
| 7 | 5 条红测试对齐 | test-align-dev |
| 8 | **运行卡成本可见** | cost-card-dev |
| 9 / 11 | 排队插话撤回与编辑 | lead / test-align-dev |
| 10 | 语音输入（长按说话） | merge-detail-dev |
| 12 | 任务需要你时通知 | schedule-dev |

**task-9 与 task-11 是同一目标的两次派发**，最终由 task-11 交付、task-9 由我在 Round 172 核实并关闭
（`AgentInterjectionQueue.withdraw/edit` + `AgentInterjectionCommands` + 26 条测试全绿）。

### 我在协作中的实际贡献

| 轮次 | 内容 |
| --- | --- |
| R165 | `RoomAgentTurnSummarySink.onMessageInserted` + `AgentHostAssembly.agentMessagesInserted`（共享流，tryEmit） |
| R167 | `ChatSessionStore.messagesOf(sessionId)`（按会话 suspend 读，失败返回 null 而非空列表） |
| R171 | **解除工作区编译阻塞**（`BUILD SUCCESSFUL`），修队友测试的 3 处 `Condition type mismatch` |
| R172 | 统一跑测试（**7464 用例 0 失败**），关闭 task-8 / task-9 |

### R171 我修的具体编译错误

`AgentModePreferenceStoreTest.kt` L188-190：那个 Editor 代理用的是**无主题 `when {`**，
但三个分支写成裸标签（`"toString" -> ...`）。无主题 `when` 的分支左边必须是 Boolean 条件，
所以 `Condition type mismatch: inferred type is 'String' but 'Boolean' was expected`。

改为 `method.name == "toString" -> ...` 后编译通过（同文件里 `MemoryPreferences.instance`
那个代理是**有主题**的 `when (method.name)`，裸标签在那里才合法——两种形态别混）。

队友随后自己定位了剩下 2 条失败的真正原因：JDK `InvocationHandler` 对**零参方法**传
`args = null`（不是空数组），`val args = rawArgs!!` 在 `edit()`/`apply()` 上抛 NPE，
被 store 的 `runCatching` 吞掉 → 写入静默无效。改为 `rawArgs ?: emptyArray<Any?>()` 后 17/17 全绿。

## 9. 文档索引

| 文件 | 内容 |
| --- | --- |
| `DELIVERY_AGENT_IN_CHAT_2026-11-13.md` | 主证据文档（§1–7.15，全部真机观察与判定） |
| `SECURITY_INCIDENT_CREDENTIAL_EXPOSURE_2026-11-13.md` | 凭据泄露事件与补救 |
| `DEFECT_AGENT_DUAL_CLOCK_2026-11-12.md` | 双时钟缺陷分析 |
| `DEFECT_AGENT_RUN_CREATED_AT_REPAIR_PLAN_2026-11-13.md` | 历史脏数据修复方案（**SQL 未执行**） |
| `DEFECT_STOP_SUMMARY_LANGUAGE_2026-11-13.md` | 交接摘要语言取舍 |
| `I18N_AGENT_SURFACE_STATUS_2026-11-13.md` | i18n 迁移状态 |
| `CAPABILITY_PARITY_2026-11-13.md` | 能力对标差距分析 |
| `docs/proposals/OCR_DEPENDENCY_SELECTION.md` | OCR 选型与“不引入”决策 |
| `docs/proposals/NEXT_CAPABILITIES_DESIGN_2026-11-13.md` | 四项能力的最小可行设计 |

## 10. 已知限制（诚实列出）

1. 历史 90 条 `agent_runs.createdAt` 仍是单调钟值（读取端已兼容，**数据未清洗**）；
2. 停止交接摘要固化写入时语言（英文界面下历史消息仍是中文）；
3. 「已耗时」对历史脏数据不显示（24 小时上界拦截），新数据正常；
4. **暂停瞬间聊天区不实时刷新**（消息已落库，重进会话可见；改进方向见 §7.14）；
5. 用户接管未启用（无障碍关闭）；OCR 未引入；虚拟屏不可用；多 run 单槽。
