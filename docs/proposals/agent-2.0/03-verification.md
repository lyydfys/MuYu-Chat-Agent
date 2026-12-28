# 验证规程与回退

## 1. 证据目录

每轮在项目本地 .verify/agent-v2/<日期-短提交-轮次>/ 新建目录，复制 device-matrix.csv 后填写。禁止覆盖先前结果。保留以下产物，全部脱敏。

| 文件 | 内容 |
|---|---|
| BASELINE.md | 分支、提交、差异、子模块、设备系统、工具链、APK SHA256、签名、初始环境、可复现步骤 |
| CHECKS.md | 每个命令、退出码、测试类与数量、失败、跳过、未运行原因、日志路径 |
| events.jsonl | 单调时间、匿名会话/任务/run/请求关联 ID、步骤、阶段、动作类型、耗时、结果码、重试与取消信息 |
| device-matrix.csv | 原始场景、逐轮结果、构建和证据索引 |
| performance.csv | case,build,model,repeat,route,total_ms,first_feedback_ms,model_calls,prefill_tokens,model_ms,tool_calls,tool_ms,screenshots,wait_ms,verified,status |
| REPORT.md | 按切片列出改动、生产调用者、验证、剩余风险、迁移与回退、是否可进入下一阶段 |

不记录原始聊天、账号、工具载荷、验证码、授权令牌、语音和完整界面文本。需要视觉证据时使用测试内容并遮挡隐私。日志中区分不同时间重叠，不能把并行阶段用时直接求和当总时间。

## 2. 自动化顺序

在仓库根目录使用项目规定的 JDK 21 和受控构建入口。先核对脚本参数和现有构建锁。以下命令逐条执行，检查每条退出码及最新 XML。出错先定位，禁止用下一条命令的成功覆盖前一条失败。

```powershell
git status --short --branch
git rev-parse HEAD
git submodule status --recursive
git submodule foreach --recursive 'git status --short'
git diff --check
python tools/architecture/check_architecture_rules.py
.\scripts\verify-code.ps1 -Tests '*AgentLiveSteeringTest','*RoomAgentLiveRunLoaderTest','*AgentLiveStopTest'
.\scripts\verify-code.ps1 -AgentTests -Rerun
.\scripts\verify-code.ps1 -FeatureTests
```

- -AgentTests 当前覆盖 core:agent-contract、core:agent-runtime、feature:agent-workspace、app 的 JVM 测试。聊天模块另跑 -FeatureTests。若更改 DSH 另跑 -DshTests。核对变更模块未被入口覆盖的测试任务。AgentLiveRunCardTest 属于 androidTest，要通过项目受控真机测试入口单独运行。
- 构建前核实签名与 SDK。需要候选包时使用脚本支持的诊断构建方式，记录实际变体、版本和摘要。仅在获准的测试设备和测试数据上执行覆盖安装、权限修改或故障注入，不卸载、不清用户数据。开发包测试不替代正式签名包验收。
- git diff --check 不包含未跟踪文件。另列新增文件、扫描格式及敏感数据。CI、JVM、实际设备分别计数。

## 3. 必补行为测试

| 切片 | 优先扩展的现有测试 | 需要新增的断言 |
|---|---|---|
| S01 | RoomAgentLiveRunLoaderTest、AgentLiveRunFallbackTest、AgentLiveSteeringTest | 双会话交错、空会话、横向旧结果和同任务旧代次，清除必须精确命中 |
| S02 | AgentPromptedLoopCoordinatorTest、AgentInterjectionQueueTest、AgentOwnerInterjectionCommandsTest | 屏障控制 Final 与插话双方先到、消费后推理取消、撤回、重复接收、进程恢复 |
| S03 | AgentContinuePlannerTest、AgentLiveStopTest、AgentLiveRunActionsTest | 暂停时追加停止、继续双击、资源忙、权限失效、后继重新绑定 |
| S04 | AgentApprovalResumeClosureTest、AgentApprovalConcurrencyTest、AgentStartupRecoveryTest | 同 run 连续审批、旧 revision、回执丢失、重复提交、恢复后拒绝 |
| S05 | AgentClockQueryTest、AgentPromptedLoopCoordinatorTest | 本地时间正反例、附件与复合指令、L1 只走允许工具、失败后无重复副作用 |
| S06 | AgentScreenToolTest、AgentVirtualScreenToolTest、ShellAgentVirtualScreenPortTest | 载体冻结、拒绝切换、权限撤销、过期显示、焦点变化 |
| S07 | AgentScreenTargetResolverTest、AgentScreenPortOcrFallbackTest、AgentScreenPortTakeoverTest | 重名、遮挡、旧节点、未变化页面、疑似重复写入 |
| S08 | AgentLiveRunActionsTest、AgentLiveRunCardTest 和新增模板测试 | 状态文案、读屏、连续点击、审批 ID 更新、语音迟到、键盘和会话切换 |

关键竞态用确定性屏障覆盖每种先后关系，再做带可记录随机种子的重复调度测试。建议每类至少 100 次。检查每个已确认指令都有最终处置，每个外部操作至多派发一次或有可证明的幂等结果，资源计数回到初始值。失败种子必须能单独重跑。

## 4. 真机操作和统计口径

1. 使用生产 MainActivity 实际聊天、任务工作区、通知和悬浮窗。能通过真实前端触发的场景必须真实点击。D08、D17 等难稳定复现的边界可在诊断包接受控替身和屏障，记录为故障注入，另列正式包未验证项。不得把模拟结果当作真实外部服务验证。
2. 使用专门的测试应用、测试文件、模拟审批和无副作用动作。快递、账号、发送等均用测试数据。涉及真实敏感凭据、收费、发出消息或不可逆写入不执行，缺环境标 BLOCKED。
3. 基线与候选使用相同设备、模型和草稿文件、后端、采样、上下文、权限、网络、页面起点、屏幕方向和相近温度。记录模型是否已加载。至少一个本地文本模型和一个可用视觉模型，云端仅有授权与测试条件时验证。不跨模型合并结果。旧包不可安全安装时使用已有可复核证据或单独测试环境，无基线就不报提升百分比。
4. 全部 30 项逐项验证，组合场景的每个子条件都要满足。关键项至少三轮。D18、D20、D23、D30 等速度样本每版本预热一次，正式交错跑至少五轮，报告原始值、中位数、最大值和成功率。至少 20 个同条件样本再报告 P95。冷热启动单列。
5. 时间从点击发送到最终结果可见且任务已结算。单列首个有效反馈、首次工具、首个有效结果、暂停确认、停止到资源释放。人工等待同时报原始总时长和扣除人工等待后的耗时，不删除模型加载或失败重试。
6. 恢复测试期间变更的权限、默认载体、审批模式、网络、常亮和测试服务。仅清理本轮可识别的临时资源，保留原数据，清单记录恢复前后值。

## 5. 判定

| 指标 | 目标与约束 |
|---|---|
| 任务正确性 | 30 项全部有证据且至少 27 项通过，关键项全部通过。任一未执行或受阻均不得宣称全量验收完成 |
| 安全 | 跨任务控制、误切主屏、重复副作用、审批越界、已确认插话无处置均为零，发现一次即阻断 |
| 控制响应 | 点击至明确反馈目标 ≤200 ms，可中断安全步骤至暂停确认目标 ≤2 秒。无法中断的步骤需展示真实等待，单独统计 |
| 速度 | 已就绪设备时间查询目标 ≤1 秒，简单单工具 ≤3 秒，预先选定的短 GUI 场景目标 ≤20 秒，均看中位数 |
| 效率 | 对照同题，报告每题模型调用、截图、无效动作和总用时。提速不能以任务成功率、输出质量或授权边界退化为代价 |
| 稳定性 | 连续运行至少 30 分钟，跨任务切换、停止和恢复后检查进程、异常、残留窗口、麦克风、设备锁、运行槽和模型请求 |

每项填 PASS、FAIL、BLOCKED、NOT_RUN 或 NOT_APPLICABLE。若存在真实不适用项保留原始分母和原因，补充等价场景后另报结果。速度达标与功能通过独立报告，不得把百分比当成发布授权。

## 6. 回退策略

- 每个切片保留原路径验证点。优先回退加速策略至原通用执行，保留会话绑定、审批和结果核实。不能为恢复速度重新引入跨任务控制。
- 交互订阅出现异常时回到有目标校验的有限查询。语音异常时停止受影响语音请求并保留文字。虚拟屏异常时等待用户选择，不能自动改主屏。
- 存储采用增量兼容设计。旧字段继续可读，升级中断可以重入。尚有待处理指令或未核实动作时先对账，不删除表、不清数据、不强行降级。不能证明旧代码能读新数据时采用前向修复。
- 报告按 S00–S09 标记通过、失败、受阻或未执行，明确剩余问题对用户的影响和下一次最小复现步骤。

## 7. Rust 联合验收

复制 [Rust 专项矩阵](rust-matrix.csv) 到同一证据目录。30 个用户场景与 24 个工程检查分别统计，不能把两者相加计算用户成功率。按[对照规程](06-rust-gates.md)记录 B 与 D 的同算法差异、A 与 E 的产品差异。每组每轮另存一行或单独原始表，主矩阵保留结论和索引。附实际运行路径、回退次数、版本、ABI、签名和关闭复测。主机编译与影子结果都不替代真实前端。
