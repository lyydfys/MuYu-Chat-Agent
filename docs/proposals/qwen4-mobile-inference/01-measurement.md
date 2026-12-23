# 01　可复现构建、App 基线与逐步轨迹

[总入口](README.md) · [固定参数](baseline.json) · [实验表](experiments.csv)

## 一　先固定构建输入

在仓库根目录执行。保存到新建的本地实验目录，已有记录只读。不要打印凭据、私聊、签名参数或全量系统设置。

```powershell
git branch --show-current
git rev-parse HEAD
git status --short --branch --untracked-files=normal
git diff --stat
git diff --cached --stat
git submodule status --recursive
foreach ($module in @('third_party/llama.cpp','third_party/stable-diffusion.cpp','third_party/tokenizers-cpp')) {
    git -C $module rev-parse HEAD
    git -C $module status --short --untracked-files=all
}
java -version
python -B tools/architecture/check_architecture_rules.py
python -B -m unittest discover -s tools/native/moe/draft -p 'test_*.py'
```

- 记录各命令退出码。基准源码见[证据表](05-evidence.md)。工作树不同则记录差异、相关路径的 SHA-256 和影响，再建立新的 A 组。先检查已有测试，新增文件也要查。
- 使用 JDK 21、工程固定版本的 Android SDK、NDK、CMake 和当前真实 QAIRT/QNN 运行时。核对 [native 构建入口](../../../core/native/build.gradle.kts)、[App 变体](../../../app/build.gradle.kts)、[构建脚本](../../../scripts/build.ps1)及 [构建锁](../../../tools/build-guards/McaBuildLock.psm1)。`MCA_HEXAGON_SDK_ROOT` 或 `-PmcaHexagonSdkRoot` 缺失会关闭该后端。确认 SDK 路径有效，APK 实际含匹配的 host 与 DSP，运行时确实执行 HTP。
- `diagnostic` 继承 release 库、可调试、不开混淆，当前和正式包同 applicationId。未配置签名时可能无签名。安装前核对应用 ID、签名摘要、版本号、原有数据与可回退版本。禁止卸载现有应用、清数据、强制降级或发布诊断包。签名不匹配则保留设备现状，推进主机工作。独立测试变体可辅助开发，不能替代真实升级和产品验收。
- 串行构建。受控脚本自行持锁，单独运行。以下为后续直接 Gradle 诊断构建模板，环境中已准备好所需 SDK、签名和依赖才使用。锁占用时记录冲突退出码 3，等待空闲再试，禁止绕过。检查任务实际执行，缺测试、ABI 或运行库时对应结果未验证。

```powershell
$ErrorActionPreference = 'Stop'
Import-Module .\tools\build-guards\McaBuildLock.psm1 -Force
try {
    Assert-McaBuildSlot | Out-Null
    $buildLock = Enter-McaBuildLock -Kind build -CommandLine 'Qwen4 diagnostic APK and instrumentation'
} catch {
    Write-Warning $_.Exception.Message
    exit 3
}
try {
    .\gradlew.bat '-PmcaTestBuildType=diagnostic' ':core:native:verifyMcaHtpBundle' ':app:assembleDiagnostic' ':app:assembleDiagnosticAndroidTest'
    if ($LASTEXITCODE -ne 0) { throw "Gradle failed $LASTEXITCODE" }
} finally {
    Exit-McaBuildLock -Lock $buildLock
}
```

### 修改 llama.cpp 或 DSP 时的额外步骤

1. [供应商清单](../../../vendor/llama/llama-vendor.properties)与 `applyMcaLlamaPatches` 决定基线。顺序为 `llama-stq1_0.patch`、`llama-kleidiai-kquant-fallback.patch`、`llama-hexagon-prebuilt.patch`、`llama-mobile-moe.patch`。原有子模块带补丁，先用独立临时索引、对象目录和只读 alternates 从固定 HEAD 重放四项，比较路径、模式及规范化文件。实际索引不参与。存在未归属差异先分离，不要重置。
2. 需要新 mobile 补丁时，令 T3 为前三项重放后的树。基于重放四项的 T4，只加入本切片明确负责的文件和变更段得到 T5。核对 `T4 → T5` 准确反映本次工作，再导出 `git diff --binary --full-index T3 T5` 到临时文件，使用字节流写入，避免 PowerShell 重编码。与原补丁的路径、文件模式、尾换行和新增源文件逐一核对。禁止把整个从 HEAD 开始的脏 diff 叠到第 4 个补丁。
3. 从固定 HEAD 在另一临时索引重放前三项和新补丁，结果应等于 T5。确认后同步 mobile 补丁及清单中的 `mobileMoePatchSha256`，与构建脚本采用相同 LF 规则。只改 MCA 自有源码则无需重做供应商补丁。未进入补丁的子模块变更不能作为可复现交付。
4. 更改 DSP 源码或 host/DSP 数据协议时，按 [HTP 构建脚本](../../../tools/native/moe/build-htp.sh)在持锁 Linux/WSL 环境设置 `HEXAGON_SDK_ROOT` 和工具链。先设 `MCA_HTP_OUTPUT`、`MCA_HTP_BUILD` 为隔离目录，以 `bash tools/native/moe/build-htp.sh v79 v81` 验证目标，交付前覆盖 v73/v75/v79/v81/v85。保留原 bundle，检查 ELF 类型、架构、符号、接口版本、SHA-256，同步[预编译清单](../../../core/native/prebuilt/hexagon/hexagon-prebuilt.properties)并验证实际打包结果。主机端改动未影响协议时可复用已核对的 bundle。只有 host 重编不证明新 DSP 代码已生效。
5. 证据包括主仓与子模块 SHA、补丁和受影响文件指纹、SDK/工具版本、变体、ABI、APK 与测试 APK 指纹、签名公钥摘要、运行的库和设备后端。禁用任何额外排除测试的临时 init 脚本。正式候选走项目正常完整构建并重新测，不能把诊断版的时间抄到发布版。

## 二　实验 00 · 前端基线

**负责范围。** 在 `app/src/androidTest/java/com/muyuchat/mca/` 下增加专用测试类 `Qwen4MobileFrontendTest`，方法 `runPelicanRound`。建议把触控和帧探针、结果持久化、预览证据分成测试辅助文件。参考 [ProductionUiSessionTest](../../../app/src/androidTest/java/com/muyuchat/mca/ProductionUiSessionTest.kt)。禁止另起推理器、为了测速度往 UI 加按钮、直接从 JNI 发题，或把旧的大型设备测试整份复制进去。

**执行链。** [ChatRoute](../../../feature/chat/src/main/java/com/muyuchat/feature/chat/ChatRoute.kt) → 已有聊天用例和 [ChatExecutionFacade](../../../app/src/main/java/com/muyuchat/mca/facade/ChatExecutionFacade.kt) → [ChatExecutionOwner](../../../core/engine/src/main/java/com/muyuchat/core/engine/ChatExecutionOwner.kt) → [BackendRuntimeOwner](../../../core/engine/src/main/java/com/muyuchat/core/engine/runtime/BackendRuntimeOwner.kt)及现有 native 会话。测试只发送与观察。保留请求身份、epoch、lease、参数事务、取消、终态、会话持久化和恢复。认证 Local API 使用相同业务入口，独立测试。

1. 对照[推荐元数据](../../../core/download/src/main/java/com/muyuchat/core/download/Qwen4Hexq2kRecommendation.kt)核实**两片主模型及草稿**。以长度和内容哈希识别，允许合法文件名差异，检查分片顺序和配对。记录真实加载路径的脱敏标识。校验工作放在计时窗口外，首次读取会加热页缓存，明确预热状态。预加载就绪后新会话，无历史、附件、网络、工具、长期记忆、前缀复用和录屏。
2. 将 [baseline.json](baseline.json) 作为比较合同，逐项核对 `request`、`native.effectiveConfig`、native 采样字段、实际应用的 seed、模板渲染后输入 token 哈希、停止词和思考开关。原题历史输入为 101 token。长度或哈希变化先解释模板、分词器、系统消息与隐藏前缀的差异，不能硬裁成 101。A/B 除单项实验变化外必须相同。
3. 用真实编辑框和 `chat.send_fab`，在主线程向可见控件派发 DOWN/UP，核对事件被消费、焦点与新消息 ID。使用同一设备的 `elapsedRealtimeNanos()` 在 DOWN 前取 `t0`。记录首个原生 token、App 文本首次进入状态、首次可见正文，各自有独立时间。用可见节点、布局边界与绘帧验证，不能把收到流式回调当成屏幕显示。无障碍节点缺失时保留截图和帧证据，不可直接填通过。
4. 原生结束、应用结束生成、完整最终正文对应的气泡尾部或 HTML 展示卡确认已绘制且连续两帧内容不变后取 `t1`。对自动渲染卡检查其源文摘要与最终回答对应，保留末帧。不得人为等待固定几秒或在同步截图、写盘、预览完成后才取时。若看不到最终内容，单标可见性失败。记录 `uiEndMs`、`elapsedMs=(t1−t0)/1e6`、`firstVisibleMs` 及探针采样间隔。
5. 从当前请求的真实 native completionTokens 取 N，核对 App 与埋点，要求估算标记为 false。排除提案、重复回调和 EOG。正常停止、无截断、无上下文滑移。核对 HTP 提交和完成计数在本请求有正增量，无回退或会话丢失。若只能读累积量，采同一代际的前后快照。`llama.cpp-gpu` 标签和内存分配量不能单独证明 HTP 执行。
6. `t1` 后通过 [HTML 预览](../../../feature/chat/src/main/java/com/muyuchat/feature/chat/ChatHtmlPreview.kt)和[渲染入口](../../../feature/chat/src/main/java/com/muyuchat/feature/chat/ChatHtmlPreviewSurface.kt)完成[质量检查](04-acceptance.md)。单记打开耗时。保留该合成题的 HTML、SHA、画面证据与重播结果。恢复临时参数及实验前选择的模型和会话，不能清除用户数据。

新增测试时建议支持 `mcaModelFile`、`mcaModelSha256`、`mcaRounds`、`mcaPreview`、`mcaAdvancedOverrides` 和唯一输出目录。前两个只定位主文件，另两份资产必须独立核验。基线禁用覆写，实验只接收已声明的差异。以下仅在已实现测试、校验签名、测试包已就绪且具备设备测试授权后使用。每台单独指定序列号，核实 `pm list instrumentation` 的真实 runner。结果必须有 1 个实际执行的测试、请求证据和正常终态。

```powershell
adb devices -l
adb -s $serial shell pm list instrumentation
adb -s $serial shell am instrument -w -r -e class 'com.muyuchat.mca.Qwen4MobileFrontendTest#runPelicanRound' -e mcaRounds 1 -e mcaPreview true -e mcaModelFile $deviceModel -e mcaModelSha256 $primarySha $runner
```

测试结果存应用私有测试目录，主机按实验/设备别名/变体/轮次导出。优先用测试框架受控导出，不开放公共读写路径，不在命令行传 API 凭据。读取私有测试文件失败时保留设备记录，禁止放宽存储权限。

## 三　实验 01 · 计时与归因

现有入口为 [MoeDecodeTiming](../../../core/native/src/main/cpp/mca/llm/moe_decode_timing.hpp)、[投机步骤](../../../core/native/src/main/cpp/mca/llm/llama_speculative_engine.cpp)、[缓存计划](../../../third_party/llama.cpp/src/llama-moe-cache.cpp)、[搬运池](../../../core/native/src/main/cpp/mca/llm/moe_transfer_pool.hpp)。诊断数据归请求实例，应用层只读汇总。实验配置在模型或请求创建前冻结，走当前参数事务，禁止进程级可变开关串扰模型。新增开关只在可控诊断构建中可用，默认关。开关未传入实际调用点视为未执行。

| 范围 | 记录点与字段 | 错误用法 |
|---|---|---|
| 请求 | 预加载、t0、首 token、首正文、可见首字、原生结束、UI 停止、t1、预览 | 混用 PC 时间、设备 UTC、DSP 时钟 |
| 预填充 | 每批实际行数与起止位置、层号、是否取得 slot map、旁路原因、执行后端、等待、图构建/命中 | 仅按配置推算用了哪条分支 |
| 解码 | 单列首个 pending，逐步 base、允许宽度、实际宽度、验证输入行数、接受数、输出数、结束类型 | 用提案数或固定 1+接受数替代 N |
| CPU 与 DSP | 草稿、注入、目标调用、路由回读、映射、拷贝、DSP 提交/完成、采样、回滚、相邻调用间隔 | 重复累加嵌套的上传计时与目标计时 |
| 系统 | 进程组 PSS/RSS、映射窗口、DMA、槽、页错误、I/O、温度、降频、低内存事件 | 把逻辑上传量当闪存物理读写量 |

- 步时取连续解码周期的墙钟，报告相邻间隙。历史只有汇总时用 `decodeMs / speculative.steps`，注明首步与尾步影响。按请求、每 64 步、上下文四分位、宽度和温度汇总。DSP 时钟单独报告，跨时钟仅按提交序号关联，除非做了校准。不要为计时逐算子插入同步栅栏。
- 原始端到端计时关闭详细追踪。诊断用固定容量缓冲，后台批写，分配在计时前。满时标记 dropped 数量，停止详细采集，禁止阻塞生成。先同 APK 关闭/开启/开启/关闭，分辨普通抖动。建议开销中位数超过 2% 或超过 A/A 噪声时改为分段采样，完整路由只用于独立短程回放。这个 2% 是筛选建议。
- 先验证零提案、第一步 EOG、每个拒绝位置、全接受、最后不足一块、取消、异常。要求步骤严格递增、计数可对账、事件结束一次、无晚到写入、关闭后的行为和原基线一致。观察失败先修采集，再解释速度。

## 四　实验 04 · 可重放路由与标签

`LLAMA_MOE_CACHE_TRACE` 的 MCT1 仅记录已有缓存查询。绕过缓存的批次、请求关联与采样后的提交边界信息不齐。保留其格式，新增独立的版本化诊断流。首版使用带长度与校验的二进制块，离线解成下表。按小端、固定宽度整数与显式维度编码，拒绝未知版本、长度溢出、越界 ID、截断和无效校验。一次记录一个短请求，校验后轮换，容量预检。采集仅限明确的公开合成题。

| 记录 | 必需内容 |
|---|---|
| Header | 版本、模型/草稿/构建/模板/配置哈希、设备别名、请求代际、时间单位、层/专家/路由维度、组、槽大小、容量、初始冷热状态、丢包计数 |
| StepBegin | 请求号、代际、step、prefill/initial/verify/plain、base、上下文余量、提案上限与实际数、行数、已提交前缀摘要、策略版本 |
| Layer | step、批、层、路径、旁路原因、按行与 top-8 原序的专家 ID、当前缓存组、命中位、填充/淘汰/主机执行、逻辑字节、位于关键路径的等待 |
| Proposal | 位置、目标全局候选与实际 q、采样 ID、有效 p 支持集和概率、到达/删失、拒绝与补抽、是否 EOG。仅在训练诊断开 |
| StepEnd | 实际 accepted、输入保留行数与掩码、真实新增输出数、pending 有效性、首拒位置、回滚结果、各阶段时间、终止原因 |
| Footer | 请求终态、首尾计数、缺失/丢弃记录、错误、文件校验值、最终摘要 |

1. 从冷的逻辑缓存或完整快照起步。跨请求保留槽位则保存初始槽映射、组、衰减时钟、频次、淘汰队列顺序、旁路和二级缓存状态。不能把半段热 trace 当作空池起点。按行记录路由，不能只留去重集合。
2. 先做宽 3 的 128 token 合成短测，核对 `StepEnd` 和请求汇总。再做 512 token 与宽 1/2/4/5/7 组。固定宽 0 使用现有普通解码或经验证的无提案路径，明确是否仍维护草稿上下文。每组独立重置状态。禁止从短宽轨迹伪造长宽后缀。预填充掩码按实际行数扩展，不能复用验证阶段 8 位掩码。
3. 对齐 `base + 1 + accepted`、保留的输入行与下一 pending。第一轮单发、EOG、终止、取消、回滚失败单列。p 只给真实抵达位置训练标签，后缀被拒后仍产生的计算成本全额计入。另见[草稿数据合同](03-draft.md)。
4. 先用原策略逐层复现槽位、命中、缺失和逻辑上传，再做反事实回放。有缺口查 CPU 分流、零槽、scale、排序、旁路、跨请求复用。无完整事件时只可用于局部统计。测试日志不含真实聊天、完整个人路径、私密参数或未经授权的模型内容。

**本章退出条件。** 00 产出有效设备或明确阻断项。01 确定采集误差与观察点。04 首个可重放请求与原策略逐事件一致。完整矩阵采集可继续，已满足依赖的独立实验可先启动。使用[验收页](04-acceptance.md)的结果状态和回退规则。
