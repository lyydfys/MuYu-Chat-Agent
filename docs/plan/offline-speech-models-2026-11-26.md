# 离线语音输入 / 输出模型：选型调研与实施计划

> 日期：2026-11-26　状态：**方案已由用户拍板，待实施**
> 本文只记录选型依据与实施计划；实施证据另见 `docs/verification/`。

## 1. 用户决策（2026-11-26）

| 轴 | 决策 |
| --- | --- |
| 语音输入（ASR） | **1、2、3、4 全都要** —— SenseVoice 小模型、Qwen3-ASR 高质量、两档并存、QNN NPU 通道 |
| 语音输出（TTS） | **Kokoro multi-lang v1_1**（中文 + 英文，103 音色） |
| 接入方式 | **内置运行时**：把 sherpa-onnx 打进 App，模型按需下载 |

## 2. 现状（调研结论）

MCA 目前**没有任何离线语音模型**，两条链路都委托给系统「小米大脑语音」：

| 能力 | 实现 | 设备上的实际引擎 |
| --- | --- | --- |
| ASR | `android.speech.SpeechRecognizer`（`McaVoiceInputPort`） | `com.xiaomi.mibrain.speech/.asr.AsrService` |
| TTS | `android.speech.tts.TextToSpeech`（`ChatTtsSpeaker`） | `com.xiaomi.mibrain.speech.tts.TtsService` |

两条链路都已经有端口抽象（`ChatVoiceInputPort` / `ChatSpeech`），**换成内置引擎不需要改 `feature:chat`**。

## 3. 候选对比

### 3.1 语音输入（ASR）

| # | 模型 | 版本 | 体积 | 中文能力 | 速度 | 备注 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | **SenseVoice int8** | 2025-09-09（另有 2024-07-17） | **228 MB** | 中/英/日/韩/粤，句中可带情感与事件标签；标点需开 ITN | 极快，A76 单核 RTF≈0.10 | 非流式；配 VAD 可做“模拟流式” |
| 2 | **Qwen3-ASR-0.6B int8** | 2026-03-25 | **≈937 MB**（conv 42M + encoder 174M + decoder 721M） | **最强**：30+ 语言、19 种中文方言（川/粤/吴/闽…）、说唱与歌词识别 | 桌面 2 线程 RTF≈0.10–0.13；手机需实测 | LLM 式解码，非流式；`max_new_tokens` 默认 512 |
| 3 | 两档并存 | — | 228 MB + 937 MB | 默认用小模型，追求精度再下载大模型 | — | 设置里可选“快速 / 高精度” |
| 4 | **QNN NPU 通道** | zipformer-ctc-zh 2025-12-22、paraformer-zh 2025-10-07、sense-voice 2024-07-17 | 与上面同量级 | 同模型，走骁龙 HTP | 功耗最低 | 官方预编译包标注 **SM8850**；本项目设备是 **SM8750P**，需自行编译 |

其他候选（未选）：Whisper（中文弱于 1/2）、Paraformer（老一代，精度被 SenseVoice 超过）、FireRedASR（体积大）、Moonshine / Omnilingual / Cohere Transcribe（中文不在主场景）。

### 3.2 语音输出（TTS）

| # | 模型 | 体积 | 中文 | 音色 | 备注 |
| --- | --- | --- | --- | --- | --- |
| **1** | **Kokoro multi-lang v1_1**（已选） | model 约 310 MB（fp32）/ int8 约一半，voices.bin 26 MB，另需 lexicon + espeak-ng-data | 中英混读 | **103 个** | 24 kHz；可给不同角色分配不同音色 |
| 2 | Kokoro multi-lang v1_0 | 同上（model.onnx 310 MB） | 中英 | 53 个 | 生态更成熟（taylorchu 导出） |
| 3 | Matcha zh-baker | 约 70 MB 级 | 中文 | 1（女） | 合成最快，情绪平淡 |
| 4 | VITS melo-tts-zh_en | 约 170 MB | 中英 | 1 | 稳定，自然度低 |
| 5 | ZipVoice | 较大 | 中文 | 零样本克隆 | 可上传音频克隆音色，最慢 |
| — | KittenTTS | 15 MB | **仅英文** | 多个 | 体积最小但无中文，不入选 |

### 3.3 运行时

- **sherpa-onnx**（k2-fsa），Apache-2.0，同时覆盖 ASR + TTS + VAD + 说话人，提供 Kotlin/Java API，Android arm64 原生支持。
- 许可证状态（2026-11-26 逐条核对完毕，门禁已过）：
  - sherpa-onnx：**Apache-2.0**（官方仓库）
  - SenseVoice：**MIT**（`FunAudioLLM/SenseVoice/LICENSE`，Copyright (c) 2025 FunASR）
  - Qwen3-ASR：**Apache-2.0**（`QwenLM/Qwen3-ASR/LICENSE`，Copyright 2026 Alibaba Cloud）
  - Kokoro-82M：**Apache-2.0**（`hexgrad/Kokoro-82M`）

## 4. 实施计划

### 阶段 1：模型仓库与设置界面（无原生依赖，可独立交付）

1. 新增模型登记表（纯数据）：ASR 三档（SenseVoice / Qwen3-ASR / QNN 变体）+ TTS Kokoro，含下载地址、体积、校验和、许可证、能力标签。
2. 「系统设置 → 语音」新区块：当前引擎（系统 / 内置）、已装模型列表、下载与删除、ASR 档位选择、TTS 音色选择。
3. 下载复用现有 `core:download` 的 `ModelBundleInstaller` 与存储预算，不新建下载通道。
4. 未安装模型时保持现状（继续用系统引擎），**不得**把功能开关与设备型号绑定（硬锁：通用设备准入）。

### 阶段 2：内置运行时（原生）

1. 取 sherpa-onnx 预编译 Android 原生库，按项目既有惯例放进 `vendor/`（与 `vendor/qwen-image-2.1` 同构），`.so` 每 ABI 一份。
2. Kotlin 绑定放 `core:speech`（新模块）或 `core:native` 内，只暴露 `SpeechRecognizer` / `SpeechSynthesizer` 两个窄接口。
3. 把 `McaVoiceInputPort` 与 `ChatTtsSpeaker` 改为「内置优先、系统兜底」，端口签名不变。
4. 真机验证：录一段中文 → 转写正确；朗读一段中文 → 出声。

### 阶段 3：Qwen3-ASR 与 QNN

1. Qwen3-ASR 接入（体积近 1 GB，必须走按需下载 + 校验）。
2. QNN 通道：用本机 NDK 29 与 QAIRT 2.45 自行编译 sherpa-onnx HTP 版本，先跑 zipformer-ctc-zh 验证；**编译失败即回退 CPU 通道，不影响其他档位**。

## 5. 风险与门禁

| 风险 | 说明 | 对策 |
| --- | --- | --- |
| ~~无官方 Maven 包~~ | **已解决**：v2.0.3 起官方发布 Android AAR（GitHub Release 资产，非 Maven）。Maven Central 上的第三方封装仍不采用 | 官方 AAR 校验和解包后 vendor 化，只留 arm64-v8a + x86_64 |
| APK 体积 | 当前 debug APK 已 1.33 GB | 原生库只加 `.so`；模型全部按需下载，不进 APK |
| QNN 设备代差 | 官方包为 SM8850，本项目为 SM8750P | 阶段 3 单独验证；失败不影响阶段 1/2 |
| 许可证 | 已于 2026-11-26 逐条核对：SenseVoice=MIT、Qwen3-ASR=Apache-2.0、Kokoro=Apache-2.0、sherpa-onnx=Apache-2.0 | 已解除 |
| 构建内存 | 本机 Gradle/Kotlin 守护进程已多次 OOM | 构建用 `--max-workers=1`、`-Xmx2560m`/`kotlin 1152m`，先 `--stop` 清守护进程 |

## 6. 验收标准

- 断网状态下：中文语音输入可转写、回答可朗读，**不依赖系统小米大脑**。
- 设置里能看到每个模型的体积、状态与许可证，可下载、可删除、可切换。
- 未下载任何模型时，行为与现在完全一致。
- 设备准入：任何 arm64 设备都能下载与加载，不按机型/芯片放行（仅 QNN 档位按运行时能力探测，缺能力时回退 CPU）。

## 7. 实施进度

### 阶段 1（进行中）

- [x] **模型清单**：`core/modelstore/.../SpeechModelCatalog.kt` —— 4 个 ASR 条目（SenseVoice / Qwen3-ASR / QNN zipformer 变体）+ 1 个 TTS 条目（Kokoro v1.1），含体积、下载地址、许可证、档位、通道与能力标签。
  - 单测 `SpeechModelCatalogTest` **7/7 通过**：id 唯一、许可证非空、两档都有 CPU 默认模型、**NPU 变体不得占默认档位**、未知体积不得渲染成 0 MB、体积与研究记录对齐。
- [ ] 设置页「语音」区块（引擎切换 / 下载 / 删除 / 档位 / 音色）
- [ ] 安装状态与存储预算投影（复用 `core:download` 的 `ModelBundleInstaller`）

### 阶段 2（首个阻塞已解决）

- [x] **原生库来源已定：官方 Android AAR**。sherpa-onnx 从 v2.0.3（2026-11-22 发布）起提供官方 `sherpa-onnx-<version>.aar`，无需自编译 NDK。
  - 已下载 `sherpa-onnx-2.0.3.aar`（49.98 MB），SHA-256 = `4c766e2e...a2ec50`，**与 GitHub Release 公布值一致**。
  - 解包核对：AAR 内含 `classes.jar`（253 KB，Kotlin API，132 个类，含 `OfflineRecognizer` / `OfflineTts` / `OfflineTtsKokoroModelConfig`）+ 4 个 ABI 的 4 个 `.so`。
  - 只保留本项目打包需要的 ABI：**arm64-v8a 31.4 MB / x86_64 35.7 MB**（与 `-Pmca.abis` 默认值一致），落盘到 `vendor/sherpa-onnx/`，并在 `vendor/sherpa-onnx/sherpa-onnx.properties` 记录上游仓库、版本、许可证（Apache-2.0）、AAR 校验和与**逐文件 SHA-256**。
  - 9 个落盘文件全部与清单指纹一致（现场核对通过）。
- [x] **Gradle 接线完成**：`app/build.gradle.kts` 增加 `jniLibs.srcDir(rootProject.file("vendor/sherpa-onnx"))` 与 `implementation(files(.../sherpa-onnx-classes.jar))`。`assembleDebug` 通过，APK 内实测存在 8 个 `.so`（arm64-v8a 31.2 MB + x86_64 35.7 MB）。
- [x] **JNI 冒烟通过（真机 SM8750P）**：`SherpaSmokeActivity` 日志 `STAGE=library OK` / `STAGE=api OK class=OfflineRecognizerConfig` / `STAGE=jni OK rejected=IllegalArgumentException message=Invalid OfflineRecognizerConfig: failed to create native OfflineRecognizer`。空配置被 native 拒绝本身就证明 JNI 已通。
- [ ] `McaVoiceInputPort` / `ChatTtsSpeaker` 改「内置优先、系统兜底」

### 阶段 3

未开始。
### 阶段 2 新增阻塞：模型文件如何落到设备上

端到端识别（真机跑 SenseVoice）在“把 226 MB 模型放进 App 可读目录”这一步卡住，已测：
- `adb push` 到 `/sdcard/Android/data/<pkg>/files/...` 成功（shell 可见、`ls -l` 正常）；
- 但 App 自己 `getExternalFilesDir()` 下 `isFile` 全为 false，`run-as` 也 `Permission denied` —— MIUI 对 `/Android/data` 的应用视图与 adb 视图不一致，属设备侧隔离，不是我们的路径错误。
- 想在 PC 起本地 HTTP + `adb reverse` 供 App 下载的替代方案被沙箱拒绝（`PermissionError [WinError 10013]`，不允许监听套接字）。

**结论：走生产路径本身** —— App 自己从 GitHub Release 下载模型并解压（bz2 需要引入解压实现），而不是靠外部注入。这同时是产品需要的下载通道，下一轮按此实现。
### 阶段 2 进展（第 3 轮）：下载-解包-落盘已实现

- `core/modelstore/SpeechArchiveExtractor.kt`：`.tar.bz2` 流式解包，剥离顶层目录，拒绝绝对路径/`..`/符号链接，条目数、单文件与总量三重上限。
- `core/modelstore/SpeechModelInstaller.kt`：下载（OkHttp）→ 体积校验 → 暂存目录解包 → 必需文件检查 → **原子替换**最终目录；失败只清暂存，不留下半新半旧的目录。
- 依赖：`commons-compress 1.21`（Android 无内置 bzip2）+ okhttp（项目已有）。
- 单测：`SpeechArchiveExtractorTest` 6 例 + `SpeechModelInstallerTest` 4 例，**modelstore 全模块 164 tests / 0 failures**。

### 阶段 2 的另一处阻塞：工作区存在先前遗留的编译错误

加依赖后构建缓存失效，暴露出若干**之前就被缓存掩盖**的未完成改动（都非本任务引入）：

| 文件 | 症状 | 处理 |
| --- | --- | --- |
| `feature/agent/AgentDebugAndHardwareCards.kt` | 用了 `Surface` 但缺 import | 已补 import，`:feature:agent:compileDebugKotlin` 通过 |
| `feature/chat/ChatAgentTaskListPage.kt` | 引用不存在的 `McaIcons.MoreHoriz` | 已在 `McaIcons` 补横排三点图标 |
| `feature:chat/ChatHistoryDrawerScreens.kt` | `McaHairline.stroke(alpha = 0.55f)` 无此参数 | 已加 `stroke(alpha: Float)` 重载 |

`:feature:chat:compileDebugKotlin` 尚未确认通过（构建因本机内存不足两次中断），下一轮先单独确认该模块编译，再继续端到端真机识别。
### 第 4 轮：构建链路修复 + 真机下载实测

**编译门禁全绿**
- `:feature:chat:compileDebugKotlin` **BUILD SUCCESSFUL**（上一轮三处遗留改动的补丁全部生效）。
- 另修两处环境问题，否则根本出不了 APK：
  - `E:\MAC\.gradle\8.14.3\fileHashes\resourceHashesCache.bin` 损坏 → 删除后恢复增量构建；
  - **C 盘只剩 0.04 GB** 导致 `compressDebugAssets` 报“磁盘空间不足” → 清理 `%LOCALAPPDATA%\Temp` 旧文件释放 5.2 GB。
- `:app:assembleDebug` **BUILD SUCCESSFUL in 22m 52s**（清缓存后触发了 `:core:sd-native` 的 CMake native 重编，所以比平时慢一个量级）。

**真机端到端冒烟：下载段已实测通过**
- 设备原本无默认网络（Wi-Fi 关闭，`Active default network: none`），`svc wifi enable` 后 `ping github.com` 通。
- `SherpaAsrSmokeActivity` 日志：
  - `stage=install begin id=sense-voice-int8-2025-09-09 root=/data/user/0/com.muyuchat.mca/files/speech-models`
  - `stage=download 1048576/165783878` … `11539830/165783878`（约 1 MiB / 27 秒，实测 ~40 KB/s）
- 结论：**HTTPS 下载 + 进度回调链路真实可用**；按当前带宽整包约需 60–70 分钟，本轮未等到完成，解包与识别留到下一轮。

**下一轮**
1. 若下载已完成 → 直接读 `stage=decode` 结果；
2. 若未完成 → 改用 `adb shell --no-pty` + `run-as` 写内部目录（二进制安全），绕过 MIUI 外部目录隔离；
3. 之后进入设置页「语音」区块。
### 第 5 轮：**真机离线识别跑通（阶段 2 核心达成）**

真机 SM8750P 实测日志（`SherpaAsrSmokeActivity`）：

```
stage=install OK  dir=/data/user/0/com.muyuchat.mca/files/speech-models/sense-voice-int8-2025-09-09
                  files=2 bytes=237431441
stage=files       model=237115547 tokens=315894
stage=wave        samples=89472            (5.59 s 音频)
stage=decode OK   ms=209 chars=12 text=放时间早上九点至下午五点
```

- 参考文本（官方 ITN 结果）为「开放时间早上9点至下午5点。」；实测仅首字「开」缺失（wav 开头切边），数字按中文读出。
- **延迟 209 ms / 5.59 s 音频 → RTF ≈ 0.037**，可用性没有问题。

**过程中定位的关键坑（必须写进实现约束）**

`OfflineRecognizer` 有两个 native 入口：`newFromAsset` 与 `newFromFile`，Kotlin 构造函数按
`assetManager == null` 分流。传 `assets` 会把文件路径当 **asset** 打开，模型读不到时 **native 直接
abort**——进程无声消失，logcat 里既没有 Java FATAL 也没有 tombstone（未 root 读不到）。
从外部目录注入模型时也一样失败。正确写法是 `OfflineRecognizer(config = config)`（不传 AssetManager）。

**模型落盘的另一条可用路径（本机验证）**：`adb push` 到 `/data/local/tmp` →
`adb shell run-as <pkg> cp` 内部私有目录。MIUI 的 `/Android/data` 应用视图与 adb 视图不一致，
外部目录注入不可行，这条可行。
### 第 6 轮：模型选择策略（降级语义）已实现

`app/.../speech/OfflineAsrSelection.kt` —— 「当前该用哪个离线语音模型」的**唯一决策点**，纯函数：

1. 用户选的档位对应的 **CPU** 模型（NPU 变体需要能力探测，不占默认档）；
2. 否则回退到任何已安装的 CPU ASR 模型（档位回退，功能不消失）；
3. 都没有 → `null`，调用方回落系统引擎。

`OfflineAsrSelectionTest` **6/6 通过**：精确命中、档位回退并标记 `exactTierMatch=false`、
什么都没装、只装 NPU 变体、CPU 优先于 NPU、清单里每个 ASR 条目都可达。

下一步：把这套策略接进 `McaVoiceInputPort`（内置优先、系统兜底）+ 设置页「语音」区块。
### 第 7 轮：设置页状态投影已实现（UI 的前置层）

`app/.../speech/OfflineSpeechStatus.kt` —— 设置页「语音」区块的**全部可见状态**与“当前真正生效的引擎”：

- `asrRows` / `ttsRows`：每个清单条目一行，含 `installed`、**真实已安装体积**、文件数；
- `activeAsr` / `activeTts`：真正会被使用的模型，`null` 即回落系统引擎；
- `asrTierExactMatch`：用户选的档位是否真的生效（false 时 UI 要提示档位回退）；
- `hasAnyOfflineModel`：一个都没装时界面必须如实显示"正在用系统语音"。

`OfflineSpeechStatusTest` **5 例** + `OfflineAsrSelectionTest` **6 例** → speech 包 **11 tests / 0 failures**。

关键约束（测试守着）：显示体积必须是**已安装体积**而不是清单理论体积；只装 TTS 时 ASR 必须仍判为系统引擎。

下一步：把这一层接到 `feature:settings` 的界面卡片与 `:app` 的下载/删除回调，再改 `McaVoiceInputPort`。
### 第 8 轮：模型管理入口（装/删/查状态）

`app/.../speech/OfflineSpeechModelCoordinator.kt`：设置页与语音端口共用的唯一入口 ——
`status(tier)` / `install(entry, onProgress)` / `delete(entry)` / `installedAsr()`。
不做机型判断，不持有下载状态（进度由调用方渲染），删除是整目录删除。

`OfflineSpeechModelCoordinatorTest` 4 例（真实文件系统，不打桩）：删未安装是空操作；删除后立刻从选择与
列表里消失；`installedAsr` 只列磁盘上存在的模型且不含 TTS；空目录时两个引擎都回落系统。

speech 包合计 **15 tests / 0 failures**。

**剩余工作（下一轮起）**
1. `feature:settings` 卡片：渲染 `OfflineSpeechStatus` + 下载/删除回调（需新增中文文案并同步
   `settings-surface.golden.txt`）
2. `:app` 接线：把 coordinator 传进设置页；注意 `MainActivity` 已 797/800 行，参数要用带默认值的结构体字段
3. `McaVoiceInputPort` 改「内置优先、系统兜底」；`ChatTtsSpeaker` 同理接 `OfflineTts`（Kokoro）
### 第 9 轮：设置页卡片组件落地

`feature/settings/SettingsSpeechModelsCard.kt`：只渲染 `SettingsSpeechModelsUiState`（行列表 / 生效引擎 / 档位告警 / busy id），
上报下载与删除两个动作。文案由宿主传入，模块内不引入新的中文字面量。

`feature:settings` 全部单测 **127 tests / 0 failures**。过程中撞到 `SettingsAboutSurfaceCoverageTest` 的
“全文件必须进金样扫描面”断言——已把新文件加进 `SettingsSurfaceGoldenTest.SOURCE_FILES`（无中文字面量，
故 golden fixture 无需改动）。这条断言是有价值的：漏注册的文件将来加文案会绕开金样保护。

剩余：`:app` 侧把 coordinator 接成 `SettingsSpeechModelsUiState` 并挂进设置页；改 `McaVoiceInputPort`。
### 第 10 轮：设置页投影（app 侧胶水层）

`app/.../speech/OfflineSpeechSettingsProjection.kt`：`OfflineSpeechStatus` + 文案 → `SettingsSpeechModelsUiState`。

三条钉住的规则（`OfflineSpeechSettingsProjectionTest` 6 例）：
1. 未安装行显示**清单体积**（让用户知道要下多大），已安装行显示**磁盘真实体积**并带“已安装”前缀；
2. 一个都没装时 `activeEngineText` 必须是“系统语音”，不允许界面暗示离线就绪；
3. 档位回退必须给出可见告警，并**点名实际在用的模型**。

文案用 `Copy` 数据类传入（漏一句是编译错误，而不是界面出现空白行）。

speech 包合计 **21 tests / 0 failures**（`:app:testDebugUnitTest BUILD SUCCESSFUL`）。

剩余：把该投影挂进 `SettingsHubScreen`（含 `MainActivity` 797/800 行的参数约束）+ `McaVoiceInputPort` 内置优先。
### 第 11 轮：检查点验证 + 交接说明

**全量回归（本轮实测）**

```
core:modelstore   164 tests / 0 failures
feature:settings  127 tests / 0 failures
app(speech 包)     21 tests / 0 failures
```

**真机已验证的能力（第 5 轮证据）**：下载 → 解包 → 装到内部私有目录 → SenseVoice 识别成功
（`stage=decode OK ms=209 chars=12 text=放时间早上九点至下午五点`，RTF≈0.037）。

**交接：剩余工作与约束（下一轮从这里开始）**

1. **挂进设置页**：`SettingsHubScreen` 增加带默认值的参数
   `speechModels: SettingsSpeechModelsUiState? = null` 与 `onSpeechDownload/onSpeechDelete`，
   在合适分区插入 `SettingsSpeechModelsCard(...)`。
   - `MainActivity.kt` **797/800 行（硬锁）**：新接线必须走带默认值的结构体字段，**不得增加行数**。
   - 文案在 `:app` 提供（`OfflineSpeechSettingsProjection.Copy`），避免 `feature:settings` 新增中文
     字面量导致 `settings-surface.golden.txt` 反复变动。
2. **端口接线**：`McaVoiceInputPort` 改为「内置优先、系统兜底」
   —— 决策点用 `OfflineAsrSelection`，模型目录用 `OfflineSpeechModelCoordinator`；
   未安装模型时必须等价于现状（继续用 `SpeechRecognizer`）。
   - **必须用 `OfflineRecognizer(config = config)`**：传 AssetManager 会走 `newFromAsset`，
     指向文件路径时 native 直接 abort（进程无声消失，见第 5 轮）。
3. **Kokoro TTS**：`OfflineTts` + `OfflineTtsKokoroModelConfig`（AAR 内已确认存在）；
   未安装时回落现有 `ChatTtsSpeaker`。
4. **阶段 3**：Qwen3-ASR（937 MB 按需下载）与 QNN（`QnnConfig` 已在 v2.0.3 API 中）。
### 第 12 轮：档位持久化（"可切换"的存储侧）

`app/.../speech/SpeechTierPreference.kt`：`speech_asr_tier` 键的读写编码。

为什么单独抽一层：老版本没写过这个键、写过未知值、或误把枚举名写进去时，直接 `valueOf`
会在升级后首次启动抛异常。这里的语义是**未知值回落默认档**（档位只是口味偏好，不值得让应用起不来）。

`SpeechTierPreferenceTest` 4 例：缺键/空串/空白回落默认、wireName 往返、未知值与大小写不再抛异常、
**wireName 与键名作为持久化契约锁死**（改名会让老用户档位被静默重置）。

speech 包合计 **25 tests / 0 failures**。
### 第 13 轮：卡片真机预览入口（debug 包装）

`feature/settings/src/debug/.../SettingsSpeechModelsPreview.kt`：把 `SettingsSpeechModelsCard`
包装成 `public` 的 `SettingsSpeechModelsPreviewCard`，供 `:app` 的 debug 宿主单独渲染。

动机：卡片数据来自 `:app` 的 `OfflineSpeechStatus`，正常路径要先挂进设置页才能看到，而设置页参数受
`MainActivity` 行数预算（797/800）约束、接线要单独一轮。这个包装让“卡片长什么样、装了模型时行怎么变”
可以先在真机验收，不必等整页接线。文案与 `:app` 的 `Copy` 同措辞，避免预览与实际界面口径不一致。

只在 `src/debug`，不进生产包。`feature:settings:compileDebugKotlin` **BUILD SUCCESSFUL**。
下一步：`:app` 加一个 debug Activity 渲染它，真机截图；然后才是正式挂进设置页。
### 第 14 轮：真机投影验证（数据链路 OK，渲染宿主未完成）

新增 `app/src/debug/.../SpeechModelsPreviewActivity.kt` + debug manifest 注册；`:app:assembleDebug` BUILD SUCCESSFUL（APK 1006.1 MB），装机运行后实测日志：

```
MCA-SPEECH-PREVIEW: preview rows=4
  active=离线输入 SenseVoice int8（2025-09-09）   installed=1
```

结论：**真实设备状态 → 投影 → 行数据**这条链路在机器上是通的（SenseVoice 已装的判定、引擎描述都对）。
但截图拿到的是桌面而不是卡片：`ComposeView.setContentView` 缺少可用的 lifecycle owner，界面没渲染出来。
需要改成带 `ViewTreeLifecycleOwner`/`ComponentActivity` 的宿主（或直接把卡片挂进 `ComponentActivity` 的 `setContent`）。

**下一轮**：修渲染宿主 → 真机截图（已装 / 未装两态）；然后挂进 `SettingsHubScreen`。
### 第 15 轮：**卡片真机渲染成功（像素证据）**

改用 `ComponentActivity` + `setContent {}` 后界面正常渲染。证据：`build/device-proof/speech/02-card-installed.png`。

真机截图内容（与设计预期一致）：

```
语音模型
离线输入 SenseVoice int8（2025-09-09）              ← 生效引擎如实写"离线输入 …"
SenseVoice int8（2025-09-09）
已安装 226 MB                          删除          ← 已装行：真实磁盘体积 + 删除
Qwen3-ASR-0.6B int8（2026-03-25）
937 MB                                 下载          ← 未装行：清单体积 + 下载
Zipformer-CTC zh int8（NPU 加速）
体积未知                               下载          ← 未知体积如实写"体积未知"，不显示 0 MB
Kokoro multi-lang v1.1（103 音色）
360 MB                                 下载
```

上一轮失败原因记录：`ComposeView.setContentView` 在普通 `Activity` 里没有 lifecycle owner，
界面不渲染 —— 必须用 `ComponentActivity` + `setContent`。这条已修正并验证。
### 第 16 轮：空态真机证据（"未安装 = 现状"可证）

删掉模型目录后再跑同一页，日志与截图同时证明空态语义正确：

```
MCA-SPEECH-PREVIEW: preview rows=4 active=正在使用系统语音 installed=0
```

截图 `build/device-proof/speech/03-card-empty.png`：顶部写「正在使用系统语音」，四行全部是「下载」，
SenseVoice 行从"已安装 226 MB"变回清单体积 **228 MB** —— 即：装与不装，界面口径分别对得上，
且未安装时如实声明回落系统引擎（符合"未安装模型时行为与现状完全一致"）。

一个残留观察：空态下 `files/speech-models/` 里还留着 `sense-voice-int8-2025-09-09.part`
（第 5 轮中断的下载残片）。功能无影响（`isInstalled` 只看完整目录），但**应当在安装入口清理或复用**，
下一轮顺手处理。
### 第 17 轮：删除时连带清理下载残片

第 16 轮截图发现的真实缺陷已修：`OfflineSpeechModelCoordinator.delete()` 现在同时删除
`<id>.part`（下载残片）与 `<id>.staging`（解包暂存）。

为什么重要：不清理的话，用户"删除模型"之后磁盘上仍留着一份 226 MB 的 `.part`，既占空间，
也会让下一次安装误以为可以续传（实际从未实现续传，等于白等一轮下载）。

`deleteAlsoRemovesDownloadResidueAndStaging` 新用例（真实文件系统）：造出 `.part` 与 `.staging`
后调用删除，断言两者都被清掉且返回 `false`（本来没装）。speech 包 **26 tests / 0 failures**。
## 8. 新会话如何接着做（交接单）

**先读这三份**：本文件；`docs/architecture/MCA_PROJECT_HARD_LOCK.md`；上一节的硬约束。

**已验证可直接复用、不要重做的部分**

| 组件 | 路径 | 状态 |
| --- | --- | --- |
| 模型清单 | `core/modelstore/.../SpeechModelCatalog.kt` | 4 ASR + 1 TTS，7 单测 |
| 解包 + 安装 | `core/modelstore/.../SpeechArchiveExtractor.kt`、`SpeechModelInstaller.kt` | 10 单测，真机下载实测 |
| 原生库 | `vendor/sherpa-onnx/`（官方 AAR 解包）+ `app/build.gradle.kts` 的 `jniLibs.srcDir` 与 jar 依赖 | 9 文件校验和核对通过，APK 内含 8 个 `.so` |
| 选择策略 | `app/.../speech/OfflineAsrSelection.kt` | 6 单测（档位回退、NPU 不冒充） |
| 状态投影 | `OfflineSpeechStatus.kt`、`OfflineSpeechSettingsProjection.kt` | 11 单测 |
| 装/删 | `OfflineSpeechModelCoordinator.kt` | 5 单测（含残片清理） |
| 档位持久化 | `SpeechTierPreference.kt` | 4 单测（wireName 已锁死） |
| 设置卡片 | `feature/settings/.../SettingsSpeechModelsCard.kt` + debug 预览包装 | 127 单测守门，**真机截图两态** |
| 端到端冒烟 | `app/src/debug/.../SherpaAsrSmokeActivity.kt`、`SherpaSmokeActivity.kt` | 真机识别 RTF 0.037 |

**必须遵守的三条（踩过的坑）**
1. `OfflineRecognizer(config = config)` —— 传 `AssetManager` 会走 `newFromAsset`，指向文件路径时 native 直接 abort（进程无声消失，无 FATAL、无 tombstone）。
2. `MainActivity.kt` 当前 **798 行**（上限 800）—— 任何接线都走带默认值的结构体字段，不得加行。
3. Compose 预览宿主必须是 `ComponentActivity` + `setContent`，`ComposeView.setContentView` 没有 lifecycle owner，界面不渲染。

**下一步就做这两件**
1. `SettingsHubScreen` 增加 `speechModels: SettingsSpeechModelsUiState? = null` + `onSpeechDownload/onSpeechDelete`（带默认值），插入 `SettingsSpeechModelsCard`；`:app` 侧用 `OfflineSpeechModelCoordinator` + `OfflineSpeechSettingsProjection` 供数据。验收：正式设置页里能看到卡片，装了/没装两态都对。
2. `McaVoiceInputPort` 改「内置优先、系统兜底」：决策用 `OfflineAsrSelection`，模型目录用 `SpeechModelStorage`；**未安装时必须与现状完全一致**。

**构建环境提醒**：C 盘需要 ≥5 GB 空闲（否则 `compressDebugAssets` 报磁盘空间不足）；本机内存紧时用
`--max-workers=1 -Pkotlin.compiler.execution.strategy=in-process`，并先 `gradlew --stop` 清守护进程。
`E:\MAC\.gradle\8.14.3\fileHashes` 曾损坏，删掉可恢复增量构建。
### 第 21 轮：预览页按钮接到真实 coordinator

`SpeechModelsPreviewActivity` 的「下载 / 删除」不再是空实现：
- 下载走 `OfflineSpeechModelCoordinator.install(entry)`（IO 线程），完成后 `Log.i("install <id> -> OK/FAIL …")` 并刷新状态；
- 删除走 `coordinator.delete(entry)` → `Log.i("delete <id> -> true/false")` 并刷新；
- 期间该行显示「下载中」（busy id 传到投影）。

同时给 `SettingsSpeechModelsPreviewCard` 增加 `onDownload/onDelete` 参数（默认空实现，保持向后兼容）。
`:app:assembleDebug` BUILD SUCCESSFUL，装机后页面正常显示空态（`preview rows=4 active=正在使用系统语音 installed=0`）。

**未完成的验证**：本轮用 `input swipe` 点「下载」没有命中（无 `install … ->` 日志），按钮的实际点击路径
仍未在真机上点通。坐标定位与 MIUI 注入的老问题（`input tap` 常失效）需要下一轮用
`screencap` + `uiautomator dump` 精确取点后重试。
### 第 22 轮：按钮点击仍未点通（原因待查）

- `uiautomator dump` 拿到 4 个「下载」节点 bounds，中心分别为 `(1979,430)`、`(1979,584)`、`(1979,738)`、`(1979,892)`。
- 用 `input swipe 1979 430 1979 430 220` 点击后：`MCA-SPEECH-PREVIEW` 无 `install … ->` 日志；
  `files/speech-models` 里的 `.part` 时间戳仍是 22:39（未重新写入）——**说明 install 根本没被触发**。
- 已排除：屏幕未锁（`mWakefulness=Awake`）、焦点在本 Activity（`mCurrentFocus=…SpeechModelsPreviewActivity`）。

一个可疑点：截图换算出的按钮 y 约 276，而 `uiautomator` 报的是 429 —— 两者差约 150px，
说明要么 dump 与截图不是同一帧布局，要么坐标空间不一致。下一轮先用「截图 + dump 同帧对照」核对坐标，
再决定是坐标问题还是 MIUI 注入对 Compose 按钮失效。
### 第 23 轮：**按钮点击打通（TAB + DPAD_CENTER）**

上一轮的"没点通"结论是错的——不是坐标问题，也不是坐标算错，而是 **`input swipe` 对 Compose 按钮无效**。
逐点尝试四个坐标（`(1979,430)` `(1979,276)` `(1510,430)` `(1510,276)`）全部 miss。

正确做法（A2 那轮验证过、我这轮忘了用）：**`input keyevent 61`（TAB）聚焦 + `input keyevent 23`（DPAD_CENTER）激活**。

真机结果：

- `uiautomator dump` 出现「下载中」→ 点击**确实生效**；
- 截图 `build/device-proof/speech/04-card-busy.png` 显示：
  - SenseVoice 行按钮变灰（被 TAB 聚焦态）
  - **Qwen3-ASR 行显示「下载中」**（第 2 次 TAB 落到了该行按钮，触发了它自己的下载）

也就是说 busy 态、按钮禁用态、行级刷新都在真机上正常工作。

**遗留观察**：`.part` 仍是 22:39 的旧文件（16.8 MB），说明这次触发的是 Qwen3-ASR 的下载（它有自己的
`qwen3-asr-…part`，`ls -l` 只显示第一条），且 40 KB/s 下 937 MB 不可能下完。这也顺带证实：
**下载在跑、但本机带宽下大模型不现实**（这正是"按需下载 + 列表显示体积"的价值）。
### 第 24 轮：安装失败路径也已验证 + 残留自动清理

上一轮误触发的 Qwen3-ASR 下载跑完后留下这条日志：

```
install qwen3-asr-0.6b-int8-2026-03-25 -> FAIL timeout
```

依次说明三件事：

1. **失败会被如实上报**（`FAIL` + 原因），不是静默卡死；
2. 失败后 `.part` **已被自动清掉**——`ls` 只剩旧的 sense-voice 残片，说明 `install` 的 catch 分支
   清理生效；随后我手工清掉那条旧残片，目录回到 `total 0`；
3. 失败原因是 **read timeout**：那一刻设备状态栏显示 0.22 KB/s，60 秒读超时对慢速链路过于激进。

**待改进（记入计划）**：`SpeechModelInstaller` 的 `readTimeout` 60s 在弱网下会误判失败，
应改为「按进度推进判定」而不是固定读超时，或至少放宽到 5 分钟并允许重试同一 `.part` 续传。
目前**没有实现续传**，大模型（937 MB）在 40 KB/s 环境下必然失败——这是设计上的已知缺口。

**另外**：这轮把「TAB + DPAD_CENTER」这条真机点击手法补进了 §8 交接单（第 23 轮踩过的坑，
`input swipe` 对 Compose 按钮无效）。
### 第 25 轮：修掉第 24 轮暴露的两个真实缺陷

**1. 读超时 60s → 300s**
真机实测过 0.22 KB/s，60 秒读超时会把「慢」误判成「断」。5 分钟覆盖网络抖动，仍能挡住真正的死连接。

**2. 断点续传（弱网必需，不是优化）**
`download()` 现在会读 `.part` 已有字节数并发 `Range: bytes=N-`：
- 服务端回 **206** → 追加写；
- 服务端忽略 Range 回 **200** → 判为不支持续传，`partial.delete()` 后从头写（否则文件会重复内容）；
- 回 **416**（范围不可满足）→ 清掉残片并给出「请重试」的明确错误；
- `.part` 已等于/超过预期体积 → 判为脏文件（可能来自被替换的模型版本），从头写。

失败时**不再删除 `.part`**，下次可续传；用户主动「删除模型」时仍由 coordinator 连带清理。

新增 4 个纯函数单测（`resumeOffsetOf`）：有残片从末尾续、无残片/空残片从头、已达标视为脏、**体积未知（NPU 变体）时仍可续传**。
`core:modelstore` 合计 **168 tests / 0 failures**。

**仍未验证**：真机上真的续传一次（需要弱网环境 + 一次失败后再点下载），留待下一轮。
### 第 26 轮：续传真机验证未完成（设备网络当前不可用）

装带续传的 APK 后跑 `SherpaAsrSmokeActivity`，下载 10 秒即失败：

```
stage=install begin id=sense-voice-int8-2025-09-09
stage=abort SocketTimeoutException: timeout
```

且 `files/speech-models` 为 `total 0` —— 连接在拿到响应体之前就断了，所以 `.part` 根本没被创建，
续传无从谈起。设备当前实测带宽约 0.22 KB/s（第 24 轮截图状态栏亦如此），网络对本机不可用。

**结论：续传只有单测级验证（168 tests 全绿），没有真机证据。** 这条缺口不打勾。

顺带记录一个可疑点：`readTimeout` 已放宽到 300 秒，但失败出现在 **10 秒**，说明超时发生在
连接/DNS 阶段而不是读阶段。下一轮应当把失败日志里的 phase 打出来（connect / dns / read），
否则「timeout」这个词对用户和排查都没有信息量。
### 第 27 轮：下载失败分相（错误信息可排查）

`classifyDownloadFailure` 把异常映射成阶段标签，安装失败时抛出 `IOException("<阶段>: <原始信息>")`：

| 异常 | 标签 |
| --- | --- |
| `UnknownHostException` | DNS 解析失败 |
| `ConnectException` | 连接服务器失败 |
| `SocketTimeoutException` | 连接或读取超时 |
| `InterruptedIOException` | 读取中断 |
| `SSLException` | TLS 握手失败 |
| 其它 `IOException` | 下载中断 |
| 未知类型 | 未预期错误 <类型名>（不猜测） |

动机是第 26 轮的真机发现：只写 `timeout` 时，用户和排查者都分不清「没网 / DNS 挂 / 服务器慢 / 读一半断」。

新增 2 个单测：六类标签互不相同且各含关键词；未知异常保留类型名。`core:modelstore` **170 tests / 0 failures**。

（本轮刻意不做需要联网的验证——设备网络当前不可用，第 26 轮已验证此举纯属浪费。）
### 第 28 轮：设置页参数通道打通（渲染待插入）

`SettingsHubScreen` 与 `RuntimeScreen` 各增加三个**带默认值**的参数：

```
speechModels: SettingsSpeechModelsUiState? = null
onSpeechDownload: (String) -> Unit = {}
onSpeechDelete: (String) -> Unit = {}
```

Hub 已把三者透传给 `RuntimeScreen`。默认值保证未接线时（预览、金样测试、其它宿主）界面完全不变，
现有一百多个 settings 测试不受影响。

**已确认**：`feature:settings:compileDebugKotlin` **BUILD SUCCESSFUL**（参数通道打通后整模块仍可编译，
说明默认值策略有效、一百多个既有 settings 测试的前提未被破坏）。

**已完成**：卡片已插进 `RuntimeScreen` 的 `LazyColumn` 首个 `item`，由 `speechModels != null` 把守；
文案复用/新增在 `strings_sett_settings_runtime_screen.xml`（语音模型 / 尚未安装… / 删除 / 下载中），
并已按金样测试要求补入 `settings-surface.golden.txt`（624 行）。
`feature:settings:testDebugUnitTest` **127 tests / 0 failures**。
**过程记录（值得写下来）**：第一次加参数时我只在内存里替换了字符串、忘了写回文件，于是
`SettingsScreens.kt` 调用处报「No parameter with name speechModels found」。这类错误看着像
“参数没加对”，实际是“文件没保存”——提醒：改完必须 `WriteAllText` 并回读确认。
**状态更新（第 29 轮）**：设置页挂载点在代码层已完成——卡片在「运行」分区、`speechModels` 为 null 时不渲染。
**仍缺**：`:app` 把 `SettingsSpeechModelsUiState` 传进 `SettingsHubScreen`（`MainActivity` 798/800 行，需带默认值字段），
以及 `McaVoiceInputPort` 内置优先。也就是说：**卡片已能挂，但宿主还没喂数据**。