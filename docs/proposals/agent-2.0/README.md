# MCA Agent 2.0 全面升级执行方案 · 含自研 Rust Agent 内核

基线为 MCA v0.7.0，提交 40349164。本文是研发提案，版本名只指本轮 Agent 工作，不修改 App 版本。下列指标均为目标。历史验收仅用于选择复现场景。

## 交付目标

用户在聊天中发起任务，能看到当前动作、改变方向、暂停接管、继续执行。切换聊天、等待审批、切换前后台或中途重启，都能找到原任务。涉及实际操作时，必须能回答谁执行了什么、结果是否已核实、还有什么未完成。简单任务省去多余推理，复杂任务保留完整上下文和能力。

| 阅读顺序 | 文件 | 用途 |
|---|---|---|
| 1 | [接手指令](HANDOFF.md) | 直接复制给执行 Agent，含分工、合并和交付规则 |
| 2 | [控制与恢复](01-control.md) | S00–S04，任务归属、插话、接管、审批、恢复 |
| 3 | [执行与体验](02-execution.md) | S05–S09，路由、虚拟屏、GUI、模板、进度、验收 |
| 4 | [验证规程](03-verification.md) | 自动化、故障注入、真机、性能、回退 |
| 5 | [真机矩阵](device-matrix.csv) | 30 个固定场景，逐行留证 |
| 6 | [Rust 内核设计](04-rust-core.md) | 模块权责、帧协议、JNI 安全与失败处理 |
| 7 | [Rust 研发清单](05-rust-work.md) | R00–R09，从主机构建到 GUI、上下文、协议和检索 |
| 8 | [Rust 实验与启用门槛](06-rust-gates.md) | A–F 对照、Android 成本、供应链和回退 |
| 9 | [Rust 专项矩阵](rust-matrix.csv) | 24 项独立验证，不能替代原 30 个任务 |

## 推荐架构和实施顺序

保留 Kotlin 的任务控制与 Android 平台能力，自研 Rust 纯计算库，保留现有 C/C++ 推理路径。S 线保证功能和正确性，R 线验证哪些计算值得原生化。优先做 GUI 与上下文，两个模块独立决策。

| 里程碑 | S 线 | R 线 | 交付判断 |
|---|---|---|---|
| M0 | S00 | R00 | 原故障、时间占比、固定夹具和共享接口明确 |
| M1 | S01 | R01 | 任务归属正确，Rust 最小调用真实贯通 |
| M2 | S02–S04、S05、S06 | R02、R04 | 用户控制可靠，两类算子与 Kotlin 有对照证据 |
| M3 | S07、S08 | R03、R05–R08 | 真实 GUI、上下文和模板接线，其他模块独立评价 |
| M4 | S09 | R09 | 两张矩阵、各组原始数据、逐算子启用结论和回退证据 |

构建环境受阻时先做主机算法和 Kotlin 任务修复。不得让实验库阻塞原有产品路径。仅有主机成绩不算 Android 提速。未通过的 Rust 模块不得作为默认路径。

## 当前证据和首要决策

| 源码基线 | 已有能力 | 需要补齐 |
|---|---|---|
| [AgentRunOwner](../../../core/agent-runtime/src/main/java/com/muyuchat/core/agent/runtime/run/AgentRunOwner.kt) | 默认并发上限为 2，另有模型准入和设备资源锁 | 聊天、通知和浮层必须与多任务执行兼容。保留现有容量和互斥 |
| [聊天委托](../../../app/src/main/java/com/muyuchat/mca/MainViewModelChatExecutionDelegates.kt) | 内存单个 runId，读取和清除忽略会话参数 | A 的卡片可能出现在 B，旧回调可能清空新卡。先写复现测试 |
| [实时控制器](../../../app/src/main/java/com/muyuchat/mca/agent/live/AgentLiveController.kt) | 单个控制目标，部分入口校验聊天和 run | 任务选择和浮层焦点应分离，语音迟到也需隔离 |
| [模型循环](../../../core/agent-runtime/src/main/java/com/muyuchat/core/agent/runtime/run/AgentPromptedLoopCoordinator.kt) | 步首消费插话，已有限时、预算、协议修复及时间问答 | 消除最后一步丢指令和旧动作继续执行的窗口 |
| [聊天控制](../../../feature/chat/src/main/java/com/muyuchat/feature/chat/ChatAgentLiveRunOverlay.kt) | 等待审批时每 2 秒查一次，最多 45 次 | 等待超时后仍需可恢复，连续审批不能复用上一个交互 |
| [快捷模板](../../../feature/chat/src/main/java/com/muyuchat/feature/chat/ChatComposerModeSwitcher.kt) | 标签与填词 | 将策略与提交绑定，保留自由编辑 |
| [屏幕策略](../../../app/src/main/java/com/muyuchat/mca/agent/live/AgentFastGuiPolicy.kt) | 提示词和文本丰富度启发式 | 目标定位、动作校验、无进展检测和用户确认切屏 |

旧版时间问答曾耗时 3 分 40 秒后被人工停止。当前已有 AgentClockQuery 快速路径，必须重测原句、变体和复合指令。不可把旧故障作为当前包的实测结论。并发 ADR 0013 是历史草案，执行时以当前注册和调度代码为准。

## 工作顺序

1. S00 固定基线、现有状态语义、共享类型与回归。先复现会话错配和最后一步插话，再改变生产行为。
2. S01 完成会话绑定。随后控制线 S02 → S03 → S04、路由线 S05、屏幕线 S06 → S07 可按文件边界并行。界面线可用固定状态先写测试。
3. S08 合并模板、控制、事件和兼容入口。S09 统一测真实任务、迁移、性能和回退。每个切片独立回退。并行推进上表 R 线，不要求等 S09 才开始 Rust 开发。
4. 任何阶段发现跨会话操作、审批绕过、未确认切主屏、重复外部动作或已接收指令静默消失，立即停用受影响新路径，先修根因再扩展。

## 不变条件

遵循[项目架构合同](../../architecture/MCA_PROJECT_HARD_LOCK.md)和[现有 Agent 指南](../../AGENT_GUIDE.md)。复用 AgentRunOwner、journal、审批和工具调用流水线。保留工作区、聊天历史、文件授权、问答、技能、MCP、工作流、通知、离线模式、云端和本地模型以及现有撤回编辑能力。新策略不得放宽审批，不得把云端作为本地失败的隐式回退。维持现有页面结构与视觉基线，涉及新增布局或操作入口的视觉提案单独确认。暂不改 native 推理、训练权重、全局调度容量或版本发布流程。
