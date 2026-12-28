# Rust 实验、启用和退出规程

## 1. 环境与命令

从仓库根目录执行。第一组是环境检查，第二组仅在 R01 已创建工作区和受控构建脚本后执行。任何命令出错先核对原因与退出码。禁止用工具链已安装代替编译、链接或真机成功。

```powershell
rustup show active-toolchain
rustup target list --installed
rustc -Vv
cargo -V
Get-Content gradle/libs.versions.toml | Select-String 'minSdk|ndk|compileSdk'
git status --short --branch
git submodule status --recursive
```

```powershell
Push-Location native/agent-kernel
try {
    cargo fmt --all -- --check
    if ($LASTEXITCODE) { throw 'fmt failed' }
    cargo clippy --workspace --all-targets --locked -- -D warnings
    if ($LASTEXITCODE) { throw 'clippy failed' }
    cargo test --workspace --locked
    if ($LASTEXITCODE) { throw 'host tests failed' }
    cargo test --workspace --release --locked
    if ($LASTEXITCODE) { throw 'optimized tests failed' }
    cargo tree --locked
    if ($LASTEXITCODE) { throw 'dependency review failed' }
} finally {
    Pop-Location
}
```

要求 R01 新增的受控入口能按 ABI 运行等价的 cargo build --locked --release -p mca-agent-jni --target aarch64-linux-android 及 x86_64-linux-android。建议 JNI 包名 mca-agent-jni，库名 mca_agent_kernel。入口负责 NDK linker、API、对齐、变体、输出和构建锁，不能将裸命令当作项目发布入口。若 JNI crate 仅在 Android 生效，主机测试要核实纯算法、wire 与 Android 目标各自确实有执行记录。

随后执行 [03 验证规程](03-verification.md) 的 Kotlin、架构、真机与回退检查。CI 中既保留原有 Kotlin 通道，又增加锁定工具链的 Rust 主机测试、跨编译、APK 包含性和混淆后 JNI 冒烟。不能用 stub 代替真实设备证据。

## 2. 对照组和收益归因

| 组 | 内容 | 比较目的 |
|---|---|---|
| A | 基线版本原有算法 | 复现历史成本和问题 |
| B | 完成相关 S 切片，优化算法仅用 Kotlin | A→B 衡量策略和系统升级收益 |
| C | 同一候选包 Kotlin 为准，Rust 影子比对 | 只判断一致性和额外开销，不用于宣传加速 |
| D | 与 B 同算法，单个 Rust 算子生效 | B→D 衡量换实现的净收益，含编解码和复验 |
| E | 仅组合已通过的算子 | 与 B 对比整机收益和相互影响，再与 A 对比用户体验 |
| F | 关闭、缺库、不兼容和升级恢复 | 验证可用性、数据与副作用不回退 |

B、C、D、E 尽量使用同一个签名 APK 和本地诊断开关，固定其他变量。若 S 改动影响模型输入，额外保存同一份脱敏回放给 B、D。不得把算法减少推理轮数的收益全部算到 Rust。若算法无法等价对照，结果只能标为组合收益。

## 3. 样本和度量

- 主机和 ARM64 使用同源夹具。GUI 取 32、128、512、2048、4096 节点及上限外样本。上下文取 1、8、64、256 KiB 与边界负载。协议取 1、8、64 KiB 和分片。检索取 10、100、1000 个已授权候选。每档覆盖中文、混合语言、正常、空、歧义、超限或业务拒绝。
- 算子在 release 优化水平下先预热，建议至少 30 次。每档至少 200 次有效测量、三轮独立重复，交替 B/D，给出 P50、P95、最大值、失败与回退次数。输入在计时前固定，计算结果必须被消费。冷启动首次加载和常驻调用分列。Android 热降频时标出温度范围并重测成对样本。
- 总成本从 Kotlin 收到相同业务输入到可供调用方使用的合法结果。另列数据准备、排队、编码、JNI 往返、Rust 计算、解码和复验。用空操作基准估计桥接固定开销，禁止从正式结果扣除。内存包含 Java、native、RSS/PSS 和分配峰值。温度与耗电独立记录，缺能耗仪器不声称节电百分比。
- 真机任务使用原 30 题。每个拟启用算子至少选两个真正命中的代表任务，记录实际命中和回退原因。性能样本每组每题至少五轮，按 03 规程计算。未命中算子不能作为其启用证据。涉及外部动作的对照使用可复位测试环境，绝不重复真实发送或支付。
- 计算公式为净降幅 = (B 中位时长 − D 中位时长) / B 中位时长。若某计算仅占整题 2%，即使完全消除，整题也最多减少 2%。优先处理占比高、调用频繁或能改善成功率的模块。预填充与输出速率独立报告。

## 4. 预先登记的候选门槛

以下阈值为研发建议，先按基线登记，再跑候选。若要变更，记录理由并用新样本重新验证。

| 关口 | 通过条件 |
|---|---|
| 安全与正确性 | 权限、跨任务、过期结果、错误派发、重复副作用、泄露、原协议拒绝却被接受全部为零。等价算子关键字段完全一致。预期算法差异逐项有黄金结果和复核 |
| 稳定性 | 合法与异常输入无崩溃、无挂起、无资源持续增长，关闭后旧任务仍能完成。新增测试无空执行，真实库身份可核实 |
| 计算净收益 | 拟开启的输入区间三轮 B/D 均有改善，目标 P50 降低至少 15%，P95 不退化超过 5%。小输入不合算则保留 Kotlin，禁止按测试机型号选择 |
| 产品净收益 | 代表任务端到端改善达到 5%，或可重复地降低峰值内存至少 10% 且任务时长无明显退化。若收益落在波动范围，扩大样本或保持关闭 |
| 质量与发布 | 任务结果和正确率不低于 B，关键场景全部通过，无隐藏授权变化。核查 ABI、16 KB、签名、SBOM、APK 体积增量与回退包 |

S 阶段性能目标仍独立判定。若只有算法优化有效，保留 B 作为默认。没有充分证据的 Rust 算子只保留可重现实验，不能默认启用。若有意改进目标定位准确率，需要独立提交质量对照，不能以质量收益冒称速度收益。

## 5. 真实故障、关闭与清理

- 单元与设备分别覆盖库不存在、ABI 版本不符、帧超限、重复回调、过期取消、旧页面、返回非法索引、后台恢复、切模型、授权撤销、并发压力。模拟不可恢复 native 故障使用专用隔离测试进程。重启后依据上次异常记录关闭对应实验路径并说明原因，不能无限崩溃重试。
- 同一请求只允许纯计算回退。写动作派发后结果未知时先核实，不能因 Rust 回退再点一次。关闭内核后确保任务 ID、历史、审批、已验证动作和指令回执仍在。清理诊断夹具，不触及用户资产。
- 报告增加 rust-matrix.csv、kernel-bench.csv、parity.md、build-manifest.md、decision.md。建议基准列为 group,operator,input_size,iteration,total_us,encode_us,queue_us,compute_us,decode_us,verify_us,java_bytes,native_bytes,fallback,correct。逐项给出默认启用、限输入范围、继续实验或撤回，以及支持结论的原始数据。
