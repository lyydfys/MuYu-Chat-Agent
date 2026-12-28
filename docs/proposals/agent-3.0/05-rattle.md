# Rattle 试验、Rust 算子与代码质量

## 技术决策

按 [Anthropic Rattle 3237c149](https://github.com/anthropics/rattle/tree/3237c1496bb7566637d2bacf51c67d8c984d4e56) 评估。该 [README](https://github.com/anthropics/rattle/blob/3237c1496bb7566637d2bacf51c67d8c984d4e56/README.md#L3) 声明研究预览、停止维护、未经安全审计。[目标限制](https://github.com/anthropics/rattle/blob/3237c1496bb7566637d2bacf51c67d8c984d4e56/README.md#L87) 仅列无 glibc 的 x86-64 Linux。官方 [构建说明](https://github.com/anthropics/rattle/blob/3237c1496bb7566637d2bacf51c67d8c984d4e56/rattle/README.md#L53) 估算 12 核、32 GiB 下自举需 4～6 小时，完整测试还需较多空间。不要假设 Windows 或 Android ARM64 可以直接运行。社区同名分支独立评估，不自动更换供应来源。

| 层 | 选型 | 可做的结论 |
|---|---|---|
| 运行时 | Kotlin owner + Android DSH | 授权、任务、窗口、资源释放通过真实设备测量 |
| 热点计算 | Rust + 现有 JNI | 具体算子和任务收益由 A/B 决定 |
| 正确性试验 | Rattle + AnTT，在隔离的 x86-64 Linux 主机 | 特定纯函数在明确前提下满足给定性质 |
| 手机代码助手 | 工作区支持 .rt 的阅读、解释、合约提案与差异 | 有实际证明日志才展示“该版本已验证” |

Rattle 不会直接提高模型智力或 token/s。预期价值是让模型提交的部分规则有可检查的规格，并通过反例改进 Kotlin 实现。禁止把未经审计工具作为生产安全边界。

## V01 接手状态

已发现 [有限域参考](../../../tools/rattle_research/commit_allow_spec.py)、[预算参考](../../../tools/rattle_research/budget_mono_spec.py)、[提交规格草稿](../../../tools/rattle_research/specs/commit_allow.rt) 和 [预算草稿](../../../tools/rattle_research/specs/budget_mono.rt)。先核对每个脚本的入口、输出目录与同名测试，保留历史结果。已有 .rt 注明未编译，文件存在不能推定语法有效。不要在 Windows 主机直接启动数小时工具链构建。先用小型独立基准检查 Python 和 Kotlin 的输入完全相同，在条件满足后另开隔离主机证明。

## V01 首个可验证切片

只取“是否允许提交成功”这个有限纯函数。Android 对事实真实性、脱敏、身份和观察时效承担责任。函数输入为八个布尔量和两个 4 位集合。仅处理同一个目标版本。真实字段集合超出四位时另测 Kotlin 的通用实现，不得截断生产字段。

```text
inputs:
  identityCurrent, goalCurrent, proofFresh, scopeMatches
  cancelled, pendingSteer, unknownEffect, unresolvedConflict
  requiredMask, provenMask in [0,15]
allow iff
  identityCurrent AND goalCurrent AND proofFresh AND scopeMatches
  AND NOT (cancelled OR pendingSteer OR unknownEffect OR unresolvedConflict)
  AND requiredMask != 0 AND (requiredMask AND_BITS provenMask) == requiredMask
```

OPEN 任务也有一个必需事实“目标窗口已打开”。普通对话不走此函数。付款、审批、执行授权不由此函数决定。

1. 在 tools 下为研究建独立目录，不进入 Android 构建。先写独立参考判定，按未满足字段集合计算，再写 Kotlin 纯函数。八个标志按上述次序从低位到高位。按 flags、required、proven 升序穷举 256×16×16=65,536 组。CSV 以十进制整数和 0/1 表示。比较键和值，严格检查缺行、重行和顺序。
2. 锚点：(15,1,1) 允许，(15,3,1)、(15,0,15)、(31,1,1)、(79,1,1) 拒绝。变异测试单独移除 cancelled、unknownEffect 和完整子集检查，三者都必须被发现。
3. 仅在具备隔离环境、磁盘和可信工具链时进入证明轨。核对固定 SHA、许可证、上游维护状态及本地环境。只接受本项目自建的小型规格。依据上游已验证示例建立最小 .rt 与 AnTT 规格，使用同 revision 的 Bazel 配置，先跑上游小例子再跑自有目标。记录实际目标名、工具版本、依赖、命令、退出码、证明义务、假设与源码哈希。禁止用 --unproved 产物作为验收。
4. 证明至少覆盖允许蕴含全字段已满足、取消或未知效果必拒绝、目标过期必拒绝，以及其余条件固定时补充有效证据不会反转成功。补正向完备性防止永远返回 false。导出同样的 65,536 组输出与 Kotlin 比较。无证明环境时交付参考与 Kotlin 差分，证明列标 BLOCKED。
5. 试验二为预算单调性与重复 invocationId 不重复扣费。限定小整数，单独覆盖溢出、拒绝前不扣费、执行开始后失败仍按合同扣费。项目没有完成从 JVM 代码到 Rattle 实现的等价证明，只能陈述已测域上的一致性。Android 事件并发、模型输出和设备真实性需另测。
6. 回退时移除研究目录的可选作业即可。不得引入 Android 打包依赖或把未经证明的二进制提交到仓库。

## V02 Rust 验证

保留 [现有运行时](../../../app/src/main/java/com/muyuchat/mca/agent/kernel/AgentKernelRuntime.kt) 的 ALL_OFF 默认值和 Kotlin 回退。复核 AgentKernelHostWiring 与实际调用点，不能仅在基准测试启用。优先 GUI_CANDIDATES、PAGE_DIFF、ACTION_VERIFY、RETRIEVAL_RANK。上下文规划和路由保持关闭。先检查 page diff 和 verify 是否重复编码同一页，只有性能分析确认后才考虑共享不可变编码或融合。

分组 A 历史可复现基线，B 当前 Kotlin，C 单次实际执行加 Shadow 纯计算，D1～D4 单算子，E 四算子，F 自适应。历史 APK 缺失就写 BLOCKED。小、中、大页面和检索分别测准备、编码、JNI、计算、解码、校验、采用以及整任务。影子路径不重复真实动作。

先用每组 5 次预筛。候选进入同设备、同模型、同热状态的 20 对交错测量，固定样本顺序种子，冷暖分开，失败、回退和超时不得丢弃。记录 P50、P95、配对差、样本数、峰值 PSS、native、Java、FD 可读性及热状态。包含无模型任务和实际自主任务。GUI 任务无目标结论时不得计加速成功。输出严格一致、无权限/取消退化、算子 P50 改善至少 15%、P95 退化至多 5%，并且代表任务至少快 5% 或峰值内存低 10% 且延迟无明显回退，才提出按算子/输入规模启用。收益波动跨越无收益点继续 OFF。记录每个开关回退测试。
