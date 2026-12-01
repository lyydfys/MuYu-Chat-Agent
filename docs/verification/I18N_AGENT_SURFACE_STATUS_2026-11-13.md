# Agent 界面 i18n 收尾清单（2026-11-13 终验）

> Round 73。前几轮我多次误报"已完成"或把数字说错。本文件用脚本分类后给出**可复核的准确清单**，
> 让后续任何人问"Agent 界面还剩多少中文"都能直接得到答案。

## 1. 已完成（有 token/资源路径，且渲染层已接入）

| 区域 | 处数 | 落地轮次 |
| --- | --- | --- |
| 时间线标签（`AgentTimelineProjection`） | 33 | R64 |
| 工作区状态 + 工具生命周期（`statusToken`/`labelToken`） | 48 | R65 |
| 工具来源（`AgentToolSourceUi.detail` + 带参资源） | 18 | R67 |
| 运行标签 + 时长（`AgentRunLabelFacts`/`agentDurationText`） | 6 | R68 |
| 模型选型面板（分组/徽章/协议/离线/提示/选择原因） | 32 | R69–R70 |
| 产物提交状态 + 归档标签 | 6 | R71 |
| 状态说明（`statusDetailCode`，26 个码） | 26 | R72 |
| 相对时间（`AgentRelativeTime`，4 桶） | 4 | R73 |

**渲染接线均有契约测试**（`AgentLabelRenderWiringTest` 等），且做过 `--rerun-tasks` 的严格反向验证。

## 2. 刻意不翻译（**不是负债，不要"顺手修"**）

| 位置 | 内容 | 为什么不能翻译 |
| --- | --- | --- |
| `AgentTimelineCategory` | 工具名关键词表（`"搜索"`、`"读取"`、`"写入"`…） | 用于**识别上游产出的中文工具描述**。翻译后分类识别失效 |
| `AgentToolLifecycle.inferStateFromText` | 状态关键词（`"拒绝"`、`"成功"`、`"已授权"`…） | 同上：匹配事件摘要文本，不是显示文案 |
| `AgentToolLifecycleState.label` 等 | 中文兜底字段 | 仍有调用方在用；token 路径优先，兜底只在 token 缺失时生效 |
| `AgentOcrEngine` 兜底说明 | 英文固定 | 该文本**喂给模型**，必须稳定不随界面语言变化 |

已在本轮脚本中单独统计：解析词表约 **35 处**。

## 3. 尚未迁移（真实负债，约 **390 处**）

按用户价值排序：

| 区域 | 处数 | 影响 |
| --- | --- | --- |
| `MemoryManagementStateHolder` + 记忆页 | 38 | 记忆管理（通知/错误/预览） |
| `AgentWorkspaceFormatting` 剩余 | ~50 | 模型徽章/协议名/截断提示等**已建资源但部分未接**；需逐个核对 |
| `AgentExecutablePackagesProjection` | 22 | 工具包页状态 |
| `AgentWorkflowScheduleContracts` / `WorkflowRunStateHolder` | 36 | 工作流（定时计划、运行状态） |
| `AgentSkillsCoordinator` | 14 | Skill 通知 |
| `AgentMcpCoordinator` | 13 | MCP 通知 |
| `AgentMemoryContracts` | 13 | 记忆未接入的占位消息 |
| 其余（coordinator/package/workflow 等） | ~200 | 通知与错误文案 |

**这批的共同特征**：多为 `setNotice(...)` / `safeMessage = ...` / `rejected(code, message)` 的**通知与错误文案**，
分布在 VM/协调器里，没有 `Context`。迁移模式与已完成的一致：
**产出稳定码 + 渲染层翻译**，而不是把 `Context` 传进协调器。

## 4. 一条重要观察

这些界面的**外层模板早已资源化**（如 `memory_management_screen_space_meta_updated`、
`workflow_run_screen_updated`、`agent_memory_screen_meta_updated`），
只有**内嵌的动态值**还是中文。所以后续迁移工作量比"390 处"听起来小：
多数情况是"把内嵌值换成码"，模板不动。

## 5. 本轮测试证据

`feature:agent-workspace` **329 用例 0 失败**；`feature:chat` 723；`app`（Agent）1527；
`core:agent-runtime` 512；`core:agent-contract` 43；门禁仅剩已登记的 Rule 4。

相对时间新增 3 条测试：4 个桶的**边界值**、桶内数值正确性、每桶都有资源。
