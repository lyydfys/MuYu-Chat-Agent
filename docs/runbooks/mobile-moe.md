# MCA 移动端稀疏 MoE 运行手册

## 启用

使用包含 llama.cpp、Hexagon 主机后端及匹配 DSP 库的 ARM64 构建。把同一量化发布的全部分片放入手机同一可读目录，保留标准 GGUF 分片名，从第一片加载。推理只访问本机文件，运行时无需网络、电脑或远端服务。不要在加载期间移动或替换文件。

Qwen4-35B-A3B 本次实测使用 HEXQ2K，主干 40 层，每层 256 个路由专家中选 8 个。第二片包含逐层词嵌入，加载时必须保留。详见[实测记录](../verification/mobile-moe-2026-12-13.md)。不能用文件名判断所有张量的量化类型。混合 IQ1_S、IQ1_M 和 IQ2 的版本可能无法使用 HTP 专家缓存。

两片合计 24,443,228,448 字节，约 24.44 GB。若保留旧量化版本，需要为另一套分片、应用安装和导入时的临时文件预留空间。切勿只凭模型名称或分片大小混用不同版本。

在 llama.cpp 现有高级参数 JSON 合并下列字段，保存后重新加载模型。以单会话、4K 上下文为起点。设备负载、内存带宽、文件系统及温度都会改变结果。

```json
{
  "n_ctx": 4096,
  "n_batch": 512,
  "n_ubatch": 32,
  "n_threads": 6,
  "n_threads_batch": 6,
  "n_gpu_layers": -1,
  "main_gpu": 0,
  "split_mode": "none",
  "n_cpu_moe": 0,
  "moe_cache_mib": 1904,
  "mmap": true,
  "mlock": false,
  "spec_type": "none",
  "perf": true
}
```

- `moe_cache_mib` 是加载参数，取 0 至 4096 的整数。省略或置 0 默认关闭。不能在单次聊天补全中改变已加载的缓存大小。
- 正值让主干路由专家保持文件映射，按实际选择填入 HTP 槽位。旧配置指定的部分 `n_cpu_moe` 会归一化为 0。关闭缓存时保留原来的分层语义。微批次限制为 32 以内且整除批次大小。
- 预算仅覆盖设备上的专家槽位。常驻权重、KV、DSP 工作区、系统与文件页还会占用内存。启动或持续生成不稳定时先降低到 1536 或 1024 MiB，再缩短上下文。增加预算可能造成设备端批次拆分，需逐个比较。16 GB 设备可以沿用同一起点，单独复测。
- `n_gpu_layers=-1` 默认允许初始化失败后重试 CPU。严格基准在原生加载时传入 `fallback_policy=require_requested_backend`。缺少 HTP、张量布局不支持或上下文创建失败时，严格模式应给出明确错误。运行中停止不会重放已生成的文本。
- 若模型包含可用 MTP 头，可单独比较 `spec_type=draft-mtp`、`spec_draft_n_max=1` 和较小预算。观察采纳率和同长度墙钟速度。关闭时恢复 `spec_type=none`。

## 确认实际执行

在同一请求的预填充结束和生成结束各读一次统计。检查 `effectiveConfig.moe_cache_mib`、`moeCache.layers`、`slots` 和 `allocatedBytes`。确认 `htpExecutionEvidence.batchesCompleted` 增长、`moeCache.hits` 与 `misses` 之和增长，并检查 `gpuAutoFallbackApplied` 和 `gpuAutoFallbackReason`。仅看到非 CPU 设备注册或内存分配不足以证明模型已在 HTP 执行。缓存累计值需分段相减，尤其是同一模型连续对话时。

| 信号 | 处理 |
| --- | --- |
| 分片读取失败 | 核对分片编号、字节数、来源和可读性，保留原文件 |
| HTP 后端缺失 | 检查主机库与 `libggml-htp-llm-v*.so` 是否随同一 APK 发出，核对加载诊断 |
| 专家布局不兼容 | 查看失败张量。当前重排支持符合对齐和步幅条件的 Q2_K、IQ2_XXS。自动模式可走映射 CPU |
| 上传时间过长 | 比较不同预算下命中率、读取量和每 token 上传时间。避免同时运行大内存任务 |
| 需要恢复旧行为 | 删除 `moe_cache_mib`，恢复原设置并重新加载。强制 CPU 时同时设 `n_gpu_layers=0` 和 `n_cpu_moe=0` |

## 构建与复测

使用项目构建锁、完整子模块和项目指定的 JDK、Android SDK、NDK 及 QAIRT 依赖。设置 `MCA_HEXAGON_SDK_ROOT` 指向 Hexagon SDK 6.7.0.0。检查 `:core:native:applyMcaLlamaPatches`、`:core:native:verifyMcaHtpBundle`，随后执行 `:app:assembleDiagnostic`。变更 DSP 源码时，在 Linux 或 WSL 中设置 `HEXAGON_SDK_ROOT` 并执行 `bash tools/native/moe/build-htp.sh`，复核五个架构的产物和 `core/native/prebuilt/hexagon/hexagon-prebuilt.properties`。主机补丁、DSP 协议、清单与构建配置需要一起维护和回滚。

以下 PowerShell 7 命令用于独立 JNI 基准。先设置 `ANDROID_HOME`、`JAVA_HOME` 和 `MCA_MODEL_PATH`，最后一项指向设备上 shell 可读的第一片绝对路径。使用可信 APK。多台设备连接时追加 `-Serial`。脚本用 ADB 传输本地测试库和提示词，在手机的临时目录启动进程，结束后清理目录。它不安装 APK，不替换原应用，不复制模型。

```powershell
$config = @{
    n_ctx = 4096
    n_threads = 6
    n_threads_batch = 6
    n_batch = 512
    n_ubatch = 32
    n_gpu_layers = -1
    split_mode = 'none'
    moe_cache_mib = 1904
    mmap = $true
    perf = $true
    fallback_policy = 'require_requested_backend'
    n_predict = 1024
    seed = 42
    temperature = 0
    enable_thinking = $false
}
$probe = @{
    ApkPath = 'app/build/outputs/apk/diagnostic/app-diagnostic.apk'
    ModelPath = $env:MCA_MODEL_PATH
    Config = ($config | ConvertTo-Json -Compress)
    Prompt = '请面向高中生详细解释太阳系的形成过程，以及地球为何能长期维持液态水。分成六节，每节给出具体证据和一个生活中的类比，写一篇完整的科普文章。'
}
& ./tools/native/moe/Invoke-MoeProbe.ps1 @probe
```

用 `-Repeat 2 -StopAfter 7` 检查停止与重启。停止点按返回的文本块计数，MTP 一次可能返回多个 token。`wallTps` 使用生成 token 数除以从预填充完成后到生成结束的墙钟时间。`ttft` 从发起请求到第一个非空文本块，包含预填充，排除模型加载。`window` 按每 128 个返回块采样，最后不足一窗的部分仍计入全程。`readMiBPerToken` 来自进程 I/O 计数，受系统页缓存影响。

`check` 行包含生成文本 UTF-8 的 SHA-256 及停止原因。`peakRssKiB` 来自进程的 `VmHWM`，覆盖本次进程整个生命周期，含文件映射，无法代表独占内存或完整 DSP 资源。计数器不可读时返回负值。固定种子和相同配置有助于检查改动前后的文本差异，不能据此推断跨设备或不同精度的模型质量。

更多设计说明见 [ADR 0014](../adr/0014-mobile-moe-expert-cache.md)。
