# Operit2 手机端实现调查与迁移边界

研究基线为 [Operit2 e5b7d9ac](https://github.com/AAswordman/Operit2/tree/e5b7d9ac2af7f96f57489942421dd7cad5da6223)。使用 Git 浅克隆核对目录，对选读源码逐文件按 Git blob ID 校验。未安装或跑分。上游 [中文自述](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/README-zh.md) 将当前版本标为预览，跨设备体验仍在完善中。这里的“支持”表示存在对应代码入口，平台可用性和端到端成功率仍需另测。

## 一次手机操作经过哪些层

1. [StructuredToolCallBridge](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/core/crates/provider/services/src/chat/llmprovider/StructuredToolCallBridge.rs) 处理结构化工具调用适配。[ToolExecutionManager](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/core/crates/tool/services/src/ToolExecutionManager.rs#L51) 处理执行上下文和目标，[AIToolHandler](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/core/crates/tool/services/src/tools/AIToolHandler.rs#L866) 有访问预检、注册、执行与包工具分支。MCA 保留现有协议解码和冻结目录，增加对目标资源和效果的复核。
2. [StandardUiTools](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/core/crates/tool/services/src/tools/defaultTool/standard/StandardUiTools.rs#L20) 把工具参数转换成 Host 查询和动作。`get_page_info` 接受窗口标识，`click_element` 在这个提交重新取当前页，递归匹配文本、描述、资源 ID、类名、边界和可点击性。支持部分匹配和 index，未给 index 时取 0。点击前检查可用性和位置。**不能从这段代码推断其能消除歧义或每次成功。** MCA 采用显式快照选择，尤其在两行同名控件时不盲选首项。
3. [UiAutomation Host 契约](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/core/crates/foundation/host-contract/src/UiAutomation.rs#L173) 描述窗口、页面、帧、输入及人工控制。契约中的可选方法不保证 Android 已实现。对照 [公共桥](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/hosts/common/ui_automation.rs) 和 [AndroidUiAutomation](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/apps/flutter/app/android/app/src/main/kotlin/app/operit/AndroidUiAutomation.kt#L243) 可见 Android 使用操作锁、显示器和窗口选择、手动控制排斥及提供者适配。MCA 把写操作排斥放在已有 owner 与 DSH 派发边界，不能只禁用 UI。
4. [Android 服务](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/tools/apps/builtin/android-accessibility/src/main/kotlin/app/operit/accessibility/UiAccessibilityService.kt#L317) 将原生树转成带层级的数据，保留 selected、checkable、checked、editable、enabled、actions 等，按窗口原点换算边界并遮盖密码节点内容。另有 [Binder 服务](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/tools/apps/builtin/android-accessibility/src/main/kotlin/app/operit/accessibility/UiAutomationBinderService.kt) 和 [独立 UI 服务实现](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/tools/apps/builtin/android-ui-server/src/main/java/app/operit/uiserver/ShellUiAutomation.java)。MCA 直接补齐现有 DSH 的字段和一致性测试，不强求新增安装包。该版本无障碍服务的 onAccessibilityEvent 为空，继续保留 MCA 已有事件等待。
5. [访问设计](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/docs/permission-access-architecture.md) 将设备能力、请求主体和具体许可分开。对照时要记录审批频率、范围和失效行为。MCA 的批准只覆盖当前操作，无权越过系统授权。

## 编程与可扩展能力

| 上游证据 | 可借鉴行为 | MCA 落点和差异 |
|---|---|---|
| [文件工具](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/core/crates/tool/services/src/tools/defaultTool/standard/StandardFileSystemTools.rs#L2083) | 唯一文本匹配、规范化候选、差异窗口 | 保留 WorkspaceEditTextTool 的哈希前置条件。规范化只生成建议，写入前精确核对 |
| [终端](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/core/crates/tool/services/src/tools/defaultTool/standard/StandardTerminalTools.rs#L54) | 命名会话与不同执行环境 | 先实现有界任务、输出增量和取消。现有 MCA 终端仅 argv，不能宣称已有交互式终端 |
| [浏览器](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/core/crates/tool/services/src/tools/defaultTool/standard/StandardBrowserAutomationTools.rs#L31) | 独立 Host、动作参数验证 | 优先使用 MCA 现有 tabs 与 snapshot refs，保持导航失效和来源边界 |
| [技能](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/core/crates/tool/services/src/tools/skill/SkillManager.rs) / [MCP](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/core/crates/tool/services/src/tools/mcp/MCPToolExecutor.rs) | 可扩展目录与工具执行 | 复用 AgentSkillManager 和现有 MCP 授权，每个工具版本及实际效果入账 |
| [ToolPkg WASM](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/core/crates/plugin/sdk/src/toolpkg/ToolPkgWasmRuntime.rs#L26) / [包执行器](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/core/crates/tool/services/src/tools/PackageToolExecutor.rs) | 有单独的插件运行时和参数封送 | 第一期只支持现有可用包能力。任意第三方代码、额外 VM 与远端插件安装需要独立设计评审 |

## 对照实验

选同一设备、系统语言、方向、网络、目标应用及初始页面。将相同任务分别交给两款 App。各用全新会话，顺序 AB/BA 交替，测试方事先记录真实答案或可复查页面。按能力分别给出模型、可见工具、是否同后端、是否有人工介入、权限、动作数、点击至最终结果时间及误报。至少覆盖查状态、双栏定位、跳页纠错、手动接管、文件编辑、浏览器、取消和恢复。无法匹配模型时标为非同条件，不排名。未获安装、远程凭据或外部发送授权时，保留空白并继续本地测试。

## 来源管理

上游根目录 [LICENSE](https://github.com/AAswordman/Operit2/blob/e5b7d9ac2af7f96f57489942421dd7cad5da6223/LICENSE) 为 AGPL-3.0，MCA 根目录 [LICENSE](../../../LICENSE) 为 Apache-2.0。以公开行为、输入输出及可验证边界独立实现。不得把参考仓库代码、提示词、图标、测试数据、二进制或完整源码镜像带入 MCA。任何计划复用的代码先单独审查许可和发行义务。工具链、模型和第三方包按各自来源记录。Rattle 在本方案中是 MCA 独立研究选择，没有证据表明 Operit2 依赖该语言。
