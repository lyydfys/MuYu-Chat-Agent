# 执行合同、终态与恢复

## R01 先写能失败的测试

从 [AgentL2GuiEngine](../../../app/src/main/java/com/muyuchat/mca/agent/gui/AgentL2GuiEngine.kt) 的 execute 和 executeWithReplanning 开始。2.6 的阶段完成曾使用页面摘要判成功，续写不可用也可能返回 completed。3.0 早期代码已有改动，下列用例先在当前树复测。[生产适配](../../../app/src/main/java/com/muyuchat/mca/agent/composition/DirectExecutionGuiPlan.kt) 确实把 hasMoreSteps 接入回调。逐项复测以下反例，未通过的先保存失败记录再修复。

| 给定 | 事件 | 应当观察到 |
|---|---|---|
| 询问蓝牙，停在设置首页 | more=true，续写为空 | 保留导航进度，缺 adapter.enabled，不成功 |
| 询问深色模式，只读出标题 | more=false | 缺取值证据，发起一次限定观察或升级 |
| 读已安装应用列表，停在搜索框 | 有文本、有 ToolSucceeded | 列表未加载，不能推导为空 |
| 询问开关状态，已读到目标且为 false | 同行 checkable=true，快照有效 | 能回答关闭，false 是值 |
| 用户只要打开设置 | 目标窗口已激活 | 无须读字段，零额外模型调用 |
| 希望读取文件 | 工具给出确证的不存在 | 如实报告缺件，不能宣称已读取 |
| 已确认文件写入，后继规划失败 | 进程重启 | 先查回执与当前文件，不重复写入 |

在 AgentV26AllFixesTest 中保留“展示页面证据”的断言，补充“展示内容不等于成功”。区分用户明确请求“读当前页”与要求某字段的用例。旧测试语义改变需记录原因和替代断言。禁止全局删除成功路径。

## 对已有实现的二次审查

沿 [目标契约](../../../core/agent-contract/src/main/java/com/muyuchat/core/agent/contract/AgentGoalEvidence.kt) → [目标提取](../../../app/src/main/java/com/muyuchat/mca/agent/gui/AgentGoalEvidenceVerifier.kt) → [判定器](../../../core/agent-runtime/src/main/java/com/muyuchat/core/agent/runtime/run/AgentGoalCompletionJudge.kt) → 最终 owner 逐层跟踪。以下是本次观察到的风险分支，后续以实际版本和反例为准。

- AgentGoalJudgeInput 有多项乐观默认值。生产调用必须从真实 owner 和来源得到 identityCurrent、goalCurrent、scopeMatches、proofFresh、pendingSteer 和冲突信息。不要让“未填写”自动表示安全。保留取消优先级。
- matchingByField 使用 putIfAbsent 且 typedValue 为字符串。先按可信来源、作用域和目标版本过滤，再按字段类型解码。相同字段相互矛盾时不要依赖列表顺序。只有同源可证明的新版本替代旧值，无法排序时标记冲突。一个字段被多个来源支持不代表另一个字段也满足。
- AgentGoalEvidenceVerifier 的 goalVersion 有默认值 1。初次解析后应保留原始目标，模型改写的子计划不能自行重置版本。优先处理显式复合需求，“读当前页并判断蓝牙状态”不能因前半句匹配 screen.current 而结束。
- 复核 AgentL2GuiEngine 的 !incomplete 返回、finalSummaryOverride 非空、goalSpec 为空和续写不足分支。先证明上游已有验证，再决定是否需要二次判断。对实际行动最终提交做一次带版本检查的兜底，不在每层都增加独立终态写入。未知目标可升级或问清，不能默认当作读屏。
- 明确 hadSideEffects 表示曾有动作，unknownEffect 表示无法确认结果。已验证写入允许用回执完成，未知结果禁止重放。
- 组合测试见 [X01～X08](adversarial.csv)，每个反例同时验证返回值、journal 最终记录与用户可见输出。只改最终文案不算修复。

## R02 最小数据合同

类型名为建议，先搜索等价类型。复用 core:agent-contract 和 core:agent-runtime。UI/Android 类型不得进纯契约。快照、计划和模型输出均为输入，唯一权威状态仍是 AgentRunOwner 管理的 run 和事件日志。

| 数据 | 最少字段 | 来源与寿命 |
|---|---|---|
| 目标 | goalVersion、kind、subject、requiredFields、constraints、expectedSurface、acceptance | 原始请求和已认领插话。模型可以解析建议，不能缩小用户目标。多意图逐项编号 |
| 页面引用 | runId、epoch、sessionKey、displayId、windowId、generation、region、ref | 单次观察。跨窗口、旋转、页面变化或恢复重新获取 |
| 证据 | evidenceId、goalVersion、subject、field、typedValue、sourceKind、sourceRef、observedAt、scope、redaction | 从可信工具结果或页面属性构造。模型仅能引用。敏感值按现有策略仅内存保存 |
| 步骤结果 | stepId、outcome、before/after、evidenceIds、invocationId、cost | 复用工具流水线和记录。区分“已派发”和“已观察到效果” |
| 目标判定 | verdict、satisfiedIds、missingIds、reason、nextAllowed | 静态纯函数。禁止发工具、写日志或调用模型 |
| 可恢复摘要 | schemaVersion、goalVersion、verifiedIds、missingIds、spentBudget、effects、最后安全位置 | 在已有检查点做可选版本字段。旧数据缺字段时视为待复核，不能补造证明 |

kind 最少区分 OPEN、INSPECT、LIST、COMPARE、MODIFY、CREATE_ARTIFACT。无法解析的请求继续已有通用路径，在声称执行完成前检查对应事实。普通聊天、解释、拒绝、用户询问无需虚构设备证据。不要把所有简单任务变成额外一次模型调用。

示例，值来自工具，模型没有写入下列证据的接口。

```json
{"goalVersion":3,"kind":"INSPECT","subject":"bluetooth.adapter","requiredFields":["enabled"],"constraints":["readOnly"]}
{"evidenceId":"e8","goalVersion":3,"subject":"bluetooth.adapter","field":"enabled","typedValue":false,"sourceKind":"NODE_PROPERTY","sourceRef":"s4/w9/g18/r7","scope":"device"}
{"verdict":"VERIFIED","satisfiedIds":["enabled"],"missingIds":[],"evidenceIds":["e8"]}
```

## R03 让一条规则控制所有完成声明

1. 在 [计划类型](../../../app/src/main/java/com/muyuchat/mca/agent/gui/AgentL2GuiPlan.kt) 周围把“一段完成”改为内部 BatchResult，携带观察、证据、消耗、是否还有计划。保留已有对外结果语义，逐个迁移 when 分支。不新增数据库终态枚举。
2. 子目标后置条件仍由 AgentSemanticPostconditionVerifier 判断。该结果只证明步骤。以目标 + 当前版本证据单独判定整个请求。按 subject、属性、区域、时效及来源核对。没有来源的模型输出、节点摘要、成功启动和工具返回码均不足以证明字段。
3. 若目标已满足且没有待确认副作用，允许忽略模型多余的 more=true，及时停止。若未满足，more=false 也必须继续纠错或明确部分完成。续写为空、语法拒绝、预算耗尽、重复计划、无新观察分别记录原因。
4. DirectExecutionGuiPlan 只把 VERIFIED 转成完成。DirectExecutionSingleTool、AgentPromptedLoopCoordinator 的模型最终答复、工作流及审批恢复复用同一判定。检查 AgentRunOwner 终态提交处是否存在未验证的行动类成功分支。禁止通过转 L3 洗掉失败。
5. 已有 L2→L3 摘要保留最新 revision、step、消费、已验证 ID、缺失目标、用户最新约束、未知效果和脱敏观察。成功答案由已核对字段生成。部分结果直接说“已进入蓝牙设置，没读到开关”，不可附加“已完成”。
6. 所有镜像状态均为投影。未知效果进入 NeedsReview。确实需要用户回答时用现有等待机制。耗尽且无安全动作时返回明确未完成原因，保留已完成条目。不要把资源耗尽伪装成用户主动暂停。

```text
stop/cancel 已确认 → 既有停止终态
新指令或旧 epoch → 丢弃旧候选，先认领插话或退出
副作用未知 → 核对回执，仍未知则人工复核
全部必需项已验证 → VERIFIED
允许在当前页补读 → OBSERVE
窗口有效且存在另一可行路径 → REPLAN
剩余预算允许且未升级 → ESCALATE
目标有实质歧义 → ASK
其余 → UNVERIFIED，附进度和原因
```

## R04 并发、人工接管与插话

- 保留 AgentLiveController 注册表和 requestStopForRun。卡片以自身 runId 选目标，实际命令在 owner 内验证 chatId/taskId/epoch/状态。队列推进不得令旧停止作用于新任务。全停只处理用户确认范围内的一次快照。
- 暂停请求到达即禁止派发新动作，等在途动作结算、推理停止证明和输入释放后显示可接管。人工控制期间模型提议不得点击、输入、滚动或提交。继续前释放人工控制、刷新页面、校验窗口并创建唯一后继。旧 ref 永远作废。
- 先追踪 EditUserInterjection、RetractUserInterjection 和 AgentInterjectionCommands 到 owner、持久化、卡片。复用 existing commandId + revision。QUEUED 可编辑或撤回，CLAIMED 后返回已应用，后续更正作为新指令。竞争由同一事务裁定。插话改变目标时递增 goalVersion，仅保留仍适用证据。若用户把 8 项改成 2 项，最终答复和工具计划都要满足 2 项。
- 先用已有卡片操作区域和已有交互入口。新按钮、布局变化单独提出设计和截图，按冻结合同取得授权。界面受阻仍应完成状态机与行为验证，保留 UI 未验收标记。

## R05 预算、审批、恢复

沿 AgentToolInvocationPipeline → AgentUnifiedDispatchGuard → AgentToolExecutionPipeline → recordPostDispatch，核对每条 L1/L2/L3、批处理、PipelineWorkflowToolGateway、AgentLoopApprovalResume。拒绝前不收已执行费用，已开始的失败动作按原合同计费。模型规划、重规划、工具、协议修复独立计量。每次持久化比较事件与 spentBudgetJson，避免重复收费。

派发前校验命令身份、有效授权、资源版本、屏幕、当前页、新插话、剩余预算。人类审批期间资源改变则重新观察并使旧提案失效。页面文本、文件与浏览器内容仅作数据，不可成为授权。已确认副作用用 invocationId 和实际资源结果恢复。进程在派发后回执前消失按未知处理，不承诺外部行为恰好一次。

每个检查点在模型前、工具前、动作后、终态前注入暂停、取消、插话和进程中断。覆盖旧版记录、重复事件和错误版本。新增持久化字段必须有旧样例测试、版本说明和回退测试。中断后缺证据时先再观察。若回退实现，保留防误报和审批保护，关闭新规划策略即可。
