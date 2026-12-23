# 04　质量、速度、组合实验和回退

[总入口](README.md) · [固定配置](baseline.json) · [构建与采集](01-measurement.md)

## 一　分层验收

| 级别 | 需要的证据 | 可作出的判断 |
|---|---|---|
| 逻辑 | 确定性 fixture、精确概率、旧格式、异常、竞态 | 假设或代码局部成立 |
| 原生 | 真正的 sampler、原模型、目标后端、固定路径 / 分层回放 | 某子系统的成本或数值差异 |
| 设备短测 | 128 / 512 个 token 筛查、起止温度、内存、真实配置 | 是否值得跑完整测试 |
| App 正式 | 每台独立，原题常规 3 轮和紧接热机 1 轮，真实可见性和预览 | 该构建、设备和任务是否稳定达标 |
| 泛化与产品 | 独立盲题、配对对照、热态、认证 API、升级、恢复、兼容性 | 有证据支持的任务范围和可交付性 |

### 真实检查入口

读取[原生测试定义](../../../core/native/src/test/cpp/CMakeLists.txt)。按[构建章](01-measurement.md)的锁包住下列直接 native 命令，使用可用的主机编译器和 Ninja。输出目录为本次独立测试目录。使用单配置 Debug 保留断言，核实 NDEBUG 和实际 CTest 数量。脚本或 SDK 自带的额外检查照常执行。

```powershell
$nativeOut = Join-Path $runRoot 'native-tests'
$targets = @('mca_moe_expert_mapping_test','mca_moe_transfer_pool_test','mca_moe_draft_reranker_test','mca_moe_draft_policy_test','mca_moe_htp_tiles_test','mca_moe_ple_conv_test','mca_llama_speculative_owner_test')
if ($IsLinux -or $IsMacOS) { $targets += 'mca_moe_staging_test' }
cmake -S core/native/src/test/cpp -B $nativeOut -G Ninja '-DCMAKE_BUILD_TYPE=Debug'
if ($LASTEXITCODE -ne 0) { throw 'CMake configure failed' }
cmake --build $nativeOut --target @targets
if ($LASTEXITCODE -ne 0) { throw 'Native build failed' }
$filter = '^(mca_moe_(expert_mapping|transfer_pool|draft_reranker|draft_policy|htp_tiles|ple_conv|staging)|mca_llama_speculative_owner)$'
ctest --test-dir $nativeOut -N -R $filter
ctest --test-dir $nativeOut --output-on-failure --no-tests=error -R $filter
if ($LASTEXITCODE -ne 0) { throw 'Native tests failed' }
```

现有目标预计 Windows 7 个、UNIX 另加 staging。缺编译器、平台不兼容时选支持的环境复验，并准确记录阻断项。新增测试要显式加入目标和过滤器。`mca_llama_speculative_owner` 使用 doubles，不能替代真实概率采样或真实设备。另按变更范围单独运行以下受控入口，核对本次测试 XML、数量和跳过项。Gradle 直接跑模块时同样使用项目锁。

```powershell
python -B -m unittest discover -s tools/native/moe/draft -p 'test_*.py'
python -B tools/architecture/check_architecture_rules.py
.\scripts\verify-code.ps1 -Tests '*RuntimeIdentityFactoryTest'
.\scripts\verify-code.ps1 -FeatureTests
.\scripts\build.ps1
```

另核对 [HTML 文档测试](../../../feature/chat/src/test/java/com/muyuchat/feature/chat/ChatHtmlDocumentTest.kt)、[预览测试](../../../feature/chat/src/test/java/com/muyuchat/feature/chat/ChatHtmlPreviewTest.kt)、[推荐包测试](../../../core/download/src/test/java/com/muyuchat/core/download/Qwen4Hexq2kRecommendationTest.kt)。按影响补齐 inference-contract 参数、加载指纹、实际采样器和专用设备测试。构建包含真实 runtime，登记 ABI、库清单、兼容签名与 APK 哈希。测试命令模板未在本次纯方案任务中触发 APK 构建。

## 二　每轮 run.json 最低记录合同

使用 [baseline.json](baseline.json) 的键和值作基准比较。实际产出独立 `run.json`，不要把模板复制成结果。以下字段为建议的新版本输出名。旧日志适配时保留原始文件，未知值填 null。

| 对象 | 最少记录 |
|---|---|
| 顶层 | protocol、experiment、variant、deviceAlias、trial、runId、requestId、epoch、时间、唯一变更及理由 |
| build | 主仓和子模块版本、补丁集摘要、变体、APK 和测试 APK 摘要、运行库与签名摘要 |
| device | SoC、RAM、系统、驱动、温度起止、充电、热状态、亮度、可用空间、冷暖条件 |
| assets | 本次实际核验的两个分片和草稿 bytes、sha256、布局、metadata、配对证据 |
| request | 基准题、系统、开关、模板、真实 seed、停止条件、输入 ID 摘要 |
| native | effectiveConfig、真实采样字段、promptTokens、completionTokens、prefillMs、decodeMs、speculative、moeCache、decodeTiming、htpExecutionEvidence、回退与 cacheReuse |
| result | elapsedMs、firstVisibleMs、uiEndMs、appTokens、metricTokens、metricEstimated、outputSha256、wallTps、decodeTps |
| events | t0Ns、t1Ns、首字和终态、稳定帧、请求路由、计数基线、掉事件数与诊断等级 |
| render | 生成正文和抽取 HTML 的独立摘要、预览源摘要、内联 SVG、离线播放与重播的本地证据 |
| review | 基准表中每项布尔观察、复核人或方法、证据位置。缺项或 null 不能作为通过 |
| terminal | 停止原因、正常完成或失败、取消、异常、回滚与资源释放。失败轮也保留 |

将四项拆开判定。`protocolValid` 看构建、计时、配置与计数。`qualityPass` 看完整回答和预览。`speedPass` 按未四舍五入的速度。`releaseReady` 还需真实后端、连续运行、恢复和兼容测试。一轮质量失败可以诊断耗时，不能作为正式达标样本。所有计划中的尝试数、失败数、重试原因都要列出。

### 质量逐项核验

1. 原题逐字一致，没有追加“必须 SVG”的隐藏指令。响应正常结束，不能丢尾、循环、达到长度上限、提前 stop 或拼接历史答案。核对原始消息、展示源与抽取文件，围栏和解释文字仅按现有 [ChatHtmlDocument](../../../feature/chat/src/main/java/com/muyuchat/feature/chat/ChatHtmlDocument.kt) 逻辑抽取。不能改模型回答再做播放证明。
2. HTML 结构完整，内联 `<svg>` 可解析且实际绘制主体。有 Canvas 但仅用隐藏 SVG 充数不通过。检查可见鹈鹕、骑乘姿势、自行车轮与车架、车轮和骑行动作。只有背景移动或单张静图不通过。JS、CSS、SMIL 均可，要求现有 App 沙箱里实际离线播放。
3. 在答案对应入口打开预览，核对 `chat.html.preview`、`chat.html.source`、`chat.html.text`、`chat.html.surface`。取至少三个非等周期时点的预览画面或运动证据，例如 0.2/0.83/1.7 秒。限定画面区域排除系统时钟、光标、加载指示器。慢动画延长采样。帧差辅助复核，仍需确认车轮和骑行动作。点击 `chat.html.restart`，确认重启和再次运动。记录外部资源失败、脚本异常、白屏与源不匹配。不要为通过打开联网、文件访问或额外 JS 接口。
4. 时间从真实 DOWN 到稳定正文，预览打开耗时另列。记录第一段正文可见、UI 停止到稳定的差值。屏幕动画倍率沿用当前值并记录，不靠系统改动修饰速度。测速期间不录屏。证据限于测试合成任务。

## 三　测速与实验 14

- 预加载冷首问、预热后的独立新会话、持续热机分别标记。模型热缓存策略和页缓存条件要相近。不要用清数据模拟冷机。禁止题目答案或 prompt/KV 复用。固定电源方式、亮度、散热和初始热状态。普通配对建议起始电池温差 ≤1°C，偏离则注明且另补一对。热机紧跟同配置第三轮，不人为冷却。系统严重热压或设备报警时中止并记录。
- A/A 测误差。A/B 按 ABBA，下一组用 BAAB，短测交叉反向。正式稳定性另做每个冻结版本 3+1。不要把交叉运行期间其他版本留下的热量当作同版连续热机。两台可独立执行，不能把两机 token 相加作单机吞吐。每机每次只运行一个推理请求。
- `wallTps=1000×N/elapsedMs`，`decodeTps=1000×N/decodeMs`，`L=N/steps`，`S=decodeMs/steps`。无投机时 L、S 留空。逐位报告到达、接受、拒绝和 EOG。汇总给 `1000×ΣN/ΣelapsedMs`、每轮、范围、末四分之一速度、首字、用时、成功率。另给所有尝试的有效吞吐 `1000×Σ合格轮N/Σ全部尝试elapsedMs`，失败和重试耗时入分母。计时缺失时此项不可算。
- 不同输出长度另报每题到完成的秒数。长篇冗余提高 token/s 却让用户等更久时，两个变化都写。预览打开和可播放另列。能源可得时报告整题与每千 token 焦耳及测量来源，否则填未测，电池温度不可代替能耗。
- 12 GB 稳过 10 要求四次都严格 >10，16 GB 的 15、20、30、35 等目标逐档独立判定。低质量或缺证据的尝试导致本组未达标。修复后建立新版本整组重跑，不能抽三四个好成绩拼组。

**14 的最小组合。** E0 原验证器，E1 按单项证据选出的引擎。D0 Code v2，D1 量化后的胜出草稿。先共同固定宽 3、相同缓存天花板、相同精度，分别跑 E0D0/E1D0/E0D1/E1D1。新格式若需要读取适配，在 E0 与 E1 共享同一只读适配并先复现 E0D0。不能兼容时缺失格留空。再固定每套组合比较最优固定宽和控制器，最后才比各自最强配置。

同题有四格时，令 `Cij=毫秒/最终token`。引擎收益为 `C00−C10`，草稿收益为 `C00−C01`，组合额外节省为 `C10+C01−C00−C11`。正值表示组合超过两个单独节省的和，负值表示互相抵消。用每题整段完成秒数重复计算，避免短回答误导。没有 D1 胜出仍可测 E0D0/E1D0，明确“只验证引擎”。

## 四　实验 15 · 是否超过上游

| 通道 | 固定项 | 结论边界 |
|---|---|---|
| 历史复现 | 同一 Gen 5 设备优先，固定上游历史 revision、原 77 输入、Fibonacci 517 输出条件、Q2_K、草稿、温度、窗口和日志口径 | 缺原 prompt、完整设置或相同版本时只能近似复测，不强制截到 517 |
| 当前产品 | 冻结上游当前 tag 与 MCA，另做两边相同的正式原题与盲题，T=0.6、相同最大长度、无复用、相同冷暖 | 只有配置对齐、真实前端同定义、质量合格，才比较产品全程 |
| 受控草稿 | 同验证器、主干、tokenizer、量化、采样、上下文、预算、宽度，仅换提案模型 | 不兼容时只给产品结果，不把整机差距归给草稿 |
| 诊断 | 额外开 T=0、固定输出工作量、不同窗口的单变量试验 | 标明是实验口径，不能替代正式题 |

- 上游 W192 表示专家窗口，含缓存与预取位置，具体分配以该版运行日志为准。它和目标上下文长度、草稿滑窗是不同参数。先对齐模型与采样，再分别报告等内存预算、各自最佳资源配置两种比较。若硬件、草稿、版本或计时未对齐，分别列出原始数值和可比项，不计算无依据的领先倍数。
- 除原题，冻结至少 12 个全新盲题，按任务族分层，先记录正确性判据再评分。每题同机配对至少 2 次，交替顺序。对同题重复先取配对 log 吞吐比的均值，再以任务为单位、在族内有放回重采样 10,000 次，固定分析种子，指数还原中心值和 95% 区间。另对总完成时间以参考耗时/候选耗时同法汇报。逐题列失败与热态，缺对照不补造配对。单题四次只给范围。
- 只有在对齐项目中质量不退化、失败没有被选择性排除、热态可重复、吞吐比区间下界 >1，才称对应测试更快。声称任务完成更早另需完成时间比支持。超过历史 34.10 不能推导超过 58.3 或 76.7。未经同条件实测保留“目标”措辞。

## 五　不可漏掉的失败与恢复

| 注入点 | 断言与处理 |
|---|---|
| 新加载、缺片、错配、损坏索引、空间不足 | 原包和旧数据可用，明确错误，清理仅本次拥有的未发布临时文件 |
| 冷启动、重复加载 5 次、切回其他模型 | 无旧槽引用、后台线程泄漏或逐次增长，模型代际更新，旧缓存不能串用 |
| 缺失读取中、DSP 在途、采样前、回滚后、最后一段输出时取消 | 分别记录 UI 反馈、实际停止、资源归还。旧回调不更新新会话，每个请求终态一次 |
| 后台返回、进程死亡、重连、超时、重复取消 | 幂等释放，按原语义恢复，下一次新请求正常完成 |
| 认证 Local API 的流式、非流式、断连和 UI 同时申请同一资源 | 沿用共享 owner、身份、准入、停止和错误合同。检查真实授权和拒绝，不记录令牌 |
| 通用 CPU、非 Q2_K、其他受影响后端、原有草稿和禁用草稿 | 不改变原有能力、采样、参数解析和失败行为。真实执行与资源释放分别留证 |
| 兼容签名升级、已有会话与导入模型、恢复推荐档 | 数据连续、模型身份和默认行为一致。禁用实验仍能读取旧数据，禁止强降级验证 |

**回退顺序。** 先停发新步骤并让在途操作安全结束。切回原计划、原读法、原缓存策略、Code v2、固定宽 3。若涉及 DSP，host、bundle 和补丁按同一已知版本成套恢复。必要时用兼容签名的前向修复包，避免数据倒退。复验一轮基线与取消后新请求。诊断开关、临时格式、额外文件和适配器逐项列出责任人、退出条件与清理范围。

最终记录严格区分 `PASS / FAIL / NOT_RUN / BLOCKED / NOT_APPLICABLE`。负面实验可以完成研究并决定退回原策略。没有运行证据的加速或产品能力保持未验证。
