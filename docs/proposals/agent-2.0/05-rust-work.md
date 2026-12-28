# Rust 执行清单 R00–R09

本清单与 S00–S09 同属一个项目。R00、R01 可在 S01 修复时准备。所有候选都要实现、验证和说明去留。出现正确性阻断时保持生产关闭，继续不依赖该缺陷的工作。执行入口和读写边界以 [04](04-rust-core.md) 为准。

## R00 基线、工具链、可复现构建

**负责人** 整合者。**前置** S00。

- 阅读 settings.gradle.kts、app/build.gradle.kts、core/native/build.gradle.kts、core/agent-runtime/build.gradle.kts、版本目录、架构规则、受控构建入口和发布指纹脚本。不要把历史 ADR 的并发数或其他项目的 NDK 版本套进来。
- 编写时主机 rustc/cargo 均为 1.98.1，rustup 已安装 aarch64-linux-android、x86_64-linux-android 和 Windows 主机目标。未在 PATH 查到 cargo-ndk，方案无需依赖它。项目版本目录 minSdk 26、compileSdk 36、NDK 29.0.13113456。执行时核对实际 SDK 目录和 Gradle 变体解析值，不以安装目标代替成功链接。
- 在 S00 统一时间线上加入采集、快照转换、编码、JNI、计算、解码、复核、模型和 UI 等分段。记录原 Kotlin 候选排序、上下文、工具输出及模型调用次数。建立同一输入可重放的 Kotlin 参照，校验任务输出再计时。
- 输出 ADR 草案、目录、工具链清单、开关默认值、基线及编译前置条件。原 Agent 不需要 Rust 也能按现有入口构建和运行。

## R01 从主机到真机的最小贯通

**负责人** 内核基础线，整合者负责 Gradle 与发布接线。**前置** R00。

1. 建立工作区，固定版本、锁文件和最小依赖。先实现 GUI 的精确文本匹配、按索引返回和完整帧校验，以同一 fixture 测 Windows 主机以及 Android JNI。不要以仅返回版本号的空库结束此阶段。
2. Android 使用现有 NDK 的 LLVM clang 作为目标链接器。映射 arm64-v8a → aarch64-linux-android → aarch64-linux-android26-clang，x86_64 → x86_64-linux-android → x86_64-linux-android26-clang。API 后缀从实际 minSdk 推导。Windows 依据 NDK 实际包装器选择 .cmd 或 clang 加显式 target，CI 同样解析主机工具链。仅作用于当前构建，不改系统级 PATH。
3. 明确 Gradle 输入包括 Rust 源、清单、锁、工具链、目标、API、构建模式、链接参数和脚本。产出写入变体隔离的 build/generated/.../<abi>/libmca_agent_kernel.so。使用生成目录和任务依赖接入既有打包，不写源码 jniLibs，不从旧产物猜版本。遵守 mca.abis，现有默认包括两种 ABI，单 ABI 发布仅打所选目标。
4. 打开内核构建时，目标缺失或预期产物缺失必须使该构建明确失败。关闭内核时验证 APK 不携带残余库，Kotlin 功能照常工作。区分构建开关和运行时开关。动态注册或固定 JNI 符号按现有混淆规则实测发布变体，禁止大范围 keep。
5. 检查 ELF LOAD 对齐、APK zip 对齐、符号与依赖，按项目现有 16 KB 报告和 SBOM 工具核验，确认新增库真的被包含。记录 Rust 依赖许可、Cargo.lock 哈希、NDK、编译器、产物 SHA256 及调试符号。核对工作树指纹包含新源码，禁止把本机工具或权重加入版本库。

**验收** 可重现双目标链接，至少一台获准 ARM64 设备通过真实 JNI，完整版本正常、缺库版本走 Kotlin、混淆后可调用。未验证的 ABI 单独列出。

## R02 GUI 候选定位

**前置** S06 合同、R01。**首要性能实验**。

- 对照 [AgentScreenTargetResolver](../../../app/src/main/java/com/muyuchat/mca/agent/tools/AgentScreenTargetResolver.kt) 中 candidates、bestMatchFor、routesOf、normalize 与 [A11yModel](../../../core/dsh-a11y/src/main/java/com/muyuchat/core/dsh/a11y/policy/A11yModel.kt)。现有 A11yNode 有 cls、desc、text、rect、ref，尚未提供独立 viewId 字段。旧 ID 路径可能匹配类名，不可冒充真实资源 ID。后续引入资源 ID 需单独演进采集和兼容协议。
- Kotlin 采集后先移除密码和已遮蔽内容，再编码。保持有效 ref.generation 与 index，区分原始节点索引和数组位置。混合中英、简繁、标点、全角、重复标签、父子可点击、输入框、禁选目标和空描述都要覆盖。缺失属性按未知处理。
- 第一轮精确复现现有 Kotlin 排序与稳定平局。第二轮在两端实现同一改进规则，区分匹配质量与计算速度。优先唯一明确匹配，多个等价目标必须消歧。不要通过随意提高阈值让错误样本消失。
- 用 AgentScreenTargetResolverTest 和新跨语言夹具校验。小页面若复制开销更高，走 Kotlin；阈值按实测交叉点选择。任何候选都需在平台层重新核对当前窗口与节点。

## R03 页面变化和动作核验

**前置** R02、S07。

- 输入限定同一显示会话和任务。比较结构、目标区域和关键状态，忽略光标、时钟等已知噪声，但当用户目标就是时间或数值时不能忽略该字段。
- 页面类似不等于动作成功。对打开应用、进入目标设置、切换状态、读取列表分别定义可验证条件。明确区分达成、未达成、证据不足。只返回证据引用，不直接发起补点。
- 回放页面不动、局部变化、弹窗覆盖、横竖屏变化、返回旧页、A→B→A 和画面变化但目标未出现。重复检测的历史窗口由 Kotlin 按任务管理，Rust 无全局缓存。
- 接入 S07 的重试预算和接管。验收时同时报告误判成功数、正确完成数、减少的模型调用和截图数。

## R04 上下文计划与前缀复用

**前置** S02、S05、R01。可和 R02 并行。

- 对照 [AgentContextAssembler](../../../core/agent-runtime/src/main/java/com/muyuchat/core/agent/runtime/context/AgentContextAssembler.kt)、AgentTranscriptPasses、AgentPromptedTranscriptSerializer、AgentNativeTranscriptSerializer。覆盖 Ready、Overflow、InvalidHistory，保持工具调用与返回成对、角色、顺序、原协议语义和附件。
- 第一轮 Rust 只计算 UTF-8 长度、合法边界、重复候选和最长完全相同前缀，返回引用计划，由原组装器校验。片段相同不等于可以删，用户重复指令、审批、时序、插话、失败记录、引用与系统约束必须保留。复用相同片段的计算结果优先于修改提示文本。
- 第二轮仅对证明等价的冗余页面表示做结构化归并，保留目标证据、来源与可恢复引用。变换会改变语义的实验独立开关、独立质量验收。不可静默丢弃历史绕过预算。
- 估算 tokens 和实际 tokenizer 结果分别报告。模型、分词器、模板、系统前缀、授权范围、会话代次或字节不匹配时失效。真实 KV 复用由既有后端决定，不允许以相似文本复用 KV。记录后端实际命中、预填充用时和总耗时。
- 重点测中文、emoji、组合字符、工具 JSON、附件、多轮长历史、插话编辑、不同模型切换。使用 AgentContextAssemblerTest 和两种序列化路径作为参照。

## R05 路由与工作流建议

- 复用 S05 的完整意图判断，Rust 输出匹配、排除原因和建议的可观察目标。小型规则优先跑 Kotlin 对照，避免简单时间问答增加 JNI 开销。复杂流程只返回下一步建议与核验条件，现有 Owner 决定执行。
- 相同输入对照 Kotlin，复合指令、否定、隐含指代、附件、用户接管、授权变更、模型不可用都不得越过原路由限制。设备时间捷径禁止误接远端时区和带提醒请求。
- 必须分别记录路由准确率和节省的模型调用，不能只报分类耗时。

## R06 工具协议增量解析

- 参照 [AgentControlProtocol](../../../core/agent-runtime/src/main/java/com/muyuchat/core/agent/runtime/AgentControlProtocol.kt) 的 StrictJsonCodec、AgentTurnDecoder、AgentControlDecoder 和真实调用处。首版只做边界发现、完整性提示、候选定位。原严格解码、Schema 和审批均保留。
- 由上层按已有流式能力分批提供片段。无流式入口时先在最终输出做差分。为分片状态设置字节、嵌套和生命周期边界，按 attempt 隔离，不能每 token 重扫全文。与 JNI 一次一批保持一致。
- 覆盖截断、重复键、数字原始字面量、Unicode、转义分割、两段 JSON、非法尾部、未知工具、原生与提示词协议。不能修补缺失参数后派发，不能在模型输出未完成时提前执行。原解码拒绝而新路径允许的案例必须阻断。
- 若双重解析得不偿失，保留离线差分结果、关闭生产路径。替换权威解码器需独立兼容性决策。

## R07 本地记忆检索与经验复用

- 复用已有记忆存储与授权机制，先检查 AgentMemorySemanticRetrievalTest、AgentMemoryPersistenceRoomTest 和 AgentMemoryBrokerExecutionTest。候选由现有实现按用户、任务、来源、授权和删除状态过滤。Rust 只对获准候选做批量匹配、合并排序或 top-k。
- 使用已有特征和查询，固定同分排序，处理空集、异常数值、维度不一致和权限中途撤销。不得另建私有聊天副本。历史路径只能作为建议，新的目标、登录状态、窗口和授权必须重验。
- 对照相同候选的 Recall@k、排序一致率、总延迟、内存峰值。范围泄漏和撤销后返回必须为零。

## R08 状态机迁移评估

- 以 S01–S04 的匿名事件生成确定性回放。可用 Rust 纯函数计算“建议下一个状态”，与 Kotlin 已提交结果逐事件比较。覆盖并发、挂起、迟到、续跑、审批和未知副作用。禁止写 journal 或发操作。
- 比较状态处理在总时长中的占比、原版错误率、可测性、JNI 成本和恢复复杂度。交付保留 Kotlin、仅迁纯规则、进一步迁移三个选项的 ADR。默认保留唯一 Kotlin Owner。未获得新架构授权不迁移实际状态写入权。

## R09 统一验收

逐项填写 [Rust 矩阵](rust-matrix.csv)，按 [06](06-rust-gates.md) 和 [03](03-verification.md) 跑 Kotlin、影子、候选和回退。给出每个算子的启用范围、证据、限制和退出策略。无收益的算子记录实验结论，不以新增未接线生产代码作为交付。
