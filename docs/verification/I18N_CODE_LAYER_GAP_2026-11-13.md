# i18n 真实完整性：资源层干净，代码层大面积缺口

> 2026-11-13 Round 63。**纠正本会话此前多次出现的错误结论"i18n 已完成"**。

## 1. 结论先行

| 层 | 状态 | 证据 |
| --- | --- | --- |
| **资源层**（`res/values` ↔ `res/values-en`） | ✅ **完全干净** | 178 个 `strings_*.xml` 对，**缺键 0**；3622 条英文字符串，**含中文残留 0** |
| **代码层**（Kotlin 里的中文字面量） | ❌ **大面积缺口** | **437 个文件、4746 处**非注释中文字符串 |

所以"i18n 完成"只对资源层成立。英文用户在实际界面上会看到大量中文，因为那些文案从未进过资源文件。

## 2. 为什么此前误判

之前几轮检查的是"资源键是否有译文"，那确实全绿。但**大量用户可见文案压根不走资源**——
它们在 Kotlin 里直接写成中文字面量，`stringResource` 从未参与。资源层完备 ≠ 界面完备。

## 3. 分布（按模块与相关性）

### 3.1 与 Agent 聊天体验**直接相关**（当前目标覆盖的界面）

| 文件 | 中文处数 | 影响面 |
| --- | --- | --- |
| `AgentWorkspaceFormatting.kt` | 54 | 任务详情/工作区格式化文案 |
| `AgentToolLifecycle.kt` | 43 | 工具生命周期状态 |
| `AgentTimelineProjection.kt` | 40 | **任务详情页时间线标签** |
| `AgentWorkspaceProjection.kt` | 39 | 工作区状态文案 |
| `AgentTimelineCategory.kt` | 31 | 时间线分类 |
| `AgentExecutablePackagesProjection.kt` | 22 | 工具包页 |
| `AgentWorkflowScheduleContracts.kt` | 21 | 工作流 |

合计 `feature:agent-workspace` 模块 **13 个文件、约 400 处**。

### 3.2 外围功能（不影响 Agent 聊天，但同样硬编码）

图像生成（`LocalImagePromptCanonicalRelations` 137、`LocalImageFailureMessages` 42）、
Web 搜索（`WebSearchHintTables` 113、`WebSearchReportBuilders` 104、`WebSearchConfigOperations` 71 等）、
调参（`AgentTuningOperations`、`TuningOwnerStartAgentTuning`）、
下载/QNN 检查（`ManagedDownloadQnnInspection` 46）、
维护控制台（`DshMaintenanceConsoleAdapter` 53）。

## 4. 为什么不能"直接改成资源字符串"

`AgentTimelineProjection` 这类是**纯 Kotlin 投影层**（无 Compose、无 `Context`），它把 `label` 作为
字符串数据算好，交给 UI 渲染。那里没有 `stringResource` 可用。

正确形态是**投影层输出 token，UI 层翻译**——与本会话已完成的 token 化体系一致：

```kotlin
// 现在（投影层直接产出人类语言）
private fun eventTypeLabel(type: String): String = when (type) {
    AgentEventTypes.TOOL_PROPOSED -> "准备工具调用"
    ...
}

// 应为（投影层产出稳定 token）
private fun eventTypeToken(type: String): String = when (type) {
    AgentEventTypes.TOOL_PROPOSED -> "tool_proposed"
    ...
}
// UI 层：stringResource(tokenToResId(row.token))
```

## 5. 建议的迁移顺序（按用户可见价值排序）

| 顺序 | 范围 | 处数 | 理由 |
| --- | --- | --- | --- |
| 1 | `AgentTimelineProjection` + `AgentTimelineCategory` | 71 | **任务详情页时间线**，英文用户最直观受影响 |
| 2 | `AgentToolLifecycle` + `AgentWorkspaceFormatting` | 97 | 工具状态与工作区文案 |
| 3 | `AgentWorkspaceProjection` + 工具包/工作流 | 82 | 状态与列表 |
| 4 | 外围功能（图像/搜索/调参） | ~3500 | 与当前目标无关，可在专门 i18n 窗口处理 |

**关键约束**（本会话已付学费的两条）：
1. 会被**持久化或喂给模型**的文本**不做本地化**（如 `AgentStopHandoffWriter` 的冻结文案、
   `AgentOcrEngine` 的兜底说明）——这些必须保持单一语言，而不是"顺手翻译"；
2. 同一份数据的**三处映射**（写入 / Entity / 反序列化）必须同批改，否则"存了读不回来"。

## 6. 本轮状态

仅完成量化与文档，**未改动代码**。测试全绿：`feature:chat` 723、`app` 1527、
`core:agent-runtime` 512、`core:agent-contract` 43；门禁仅剩已登记的 Rule 4。

下一步若要动手，从第 1 项（71 处）开始，先把 `AgentTimelineProjection` 的 token 化做完并加回归测试。
