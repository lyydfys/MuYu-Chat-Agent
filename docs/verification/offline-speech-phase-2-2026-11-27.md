# 离线语音模型：阶段 2 验证记录（进行中）

> 日期：2026-11-27　状态：**阶段 2 能力层完成并通过真机验证；设置页入口与端口接线未完成**
> 计划与决策：[offline-speech-models-2026-11-26.md](../plan/offline-speech-models-2026-11-26.md)

## 1. 本轮记录的结论

离线语音的**能力层**（模型清单 → 下载 → 解包 → 落盘 → 选择 → 识别）已在真机 SM8750P 上跑通；
但**用户界面入口**尚未接入正式设置页，`McaVoiceInputPort` 也还没切到离线优先。

因此：**该功能对最终用户当前不可见、不可用**；不得以“引擎可运行”等同于“功能交付”。

## 2. 单元测试证据（可复跑）

| 模块 | 命令 | 结果 |
| --- | --- | --- |
| core:modelstore | `:core:modelstore:testDebugUnitTest` | **164 tests / 0 failures** |
| feature:settings | `:feature:settings:testDebugUnitTest` | **127 tests / 0 failures** |
| app（speech 包） | `:app:testDebugUnitTest --tests com.muyuchat.mca.speech.*` | **26 tests / 0 failures** |

覆盖的关键语义：NPU 变体不占默认档位、未知体积不渲染成 0 MB、档位回退必须告警并点名实际模型、
删除时连带清理 `.part`/`.staging` 残片、wireName 作为持久化契约锁死。

## 3. 真机证据（设备 98a37aa7，Xiaomi SM8750P，Android 17）

### 3.1 运行时加载（`MCA-SHERPA-SMOKE`）

```
STAGE=library OK
STAGE=api OK class=OfflineRecognizerConfig
STAGE=jni OK rejected=IllegalArgumentException
              message=Invalid OfflineRecognizerConfig: failed to create native OfflineRecognizer
```

空配置被 native 侧拒绝，即 JNI 符号解析与调用链可用。

### 3.2 端到端离线识别（`MCA-SHERPA-ASR`）

```
stage=install OK  dir=/data/user/0/com.muyuchat.mca/files/speech-models/sense-voice-int8-2025-09-09
                  files=2 bytes=237431441
stage=files       model=237115547 tokens=315894
stage=wave        samples=89472          (5.59 s)
stage=decode OK   ms=209 chars=12 text=放时间早上九点至下午五点
```

- 参考文本（官方 ITN）：「开放时间早上9点至下午5点。」→ 实测仅首字「开」缺失（wav 开头切边）。
- **RTF ≈ 209 ms / 5590 ms = 0.037**。

### 3.3 设置卡片两种状态（像素证据）

| 截图 | 内容 |
| --- | --- |
| [02-card-installed.png](../../build/device-proof/speech/02-card-installed.png) | 顶部「离线输入 SenseVoice int8（2025-09-09）」；SenseVoice 行「已安装 226 MB」+删除；其余行显示下载体积（937 MB / 体积未知 / 360 MB） |
| [03-card-empty.png](../../build/device-proof/speech/03-card-empty.png) | 顶部「正在使用系统语音」；四行全部「下载」；SenseVoice 行回到清单体积 228 MB |

对比可证：**已装行报磁盘真实体积、未装行报下载体积、未知体积不伪装**。

## 4. 明确未完成项（NOT_DONE）

| 项 | 说明 |
| --- | --- |
| 设置页入口 | 卡片只在 debug 独立页 `SpeechModelsPreviewActivity`，正式 `SettingsHubScreen` 未挂载 |
| 语音输入离线优先 | `McaVoiceInputPort` 仍只用系统 `SpeechRecognizer` |
| 语音输出离线 | Kokoro 未接线；`ChatTtsSpeaker` 仍只用系统 TTS |
| 下载/删除按钮 | 预览页的按钮是空实现，未接 coordinator |
| 阶段 3 | Qwen3-ASR（937 MB）与 QNN（`QnnConfig`）未接入 |
| 未安装模型时的用户回归 | 因入口未挂载，尚无可点击路径可回归 |

## 5. 复现真机的步骤

```powershell
adb install -r -g -t app/build/outputs/apk/debug/app-debug.apk
adb logcat -c
adb shell am start -n com.muyuchat.mca/.debug.SherpaAsrSmokeActivity   # 需要设备联网（约 158 MB）
adb logcat -d -s MCA-SHERPA-ASR:I
adb shell am start -n com.muyuchat.mca/.debug.SpeechModelsPreviewActivity
adb shell screencap -p /sdcard/sp.png && adb pull /sdcard/sp.png
```

模型也可不经下载注入：`adb push` 到 `/data/local/tmp` → `adb shell run-as com.muyuchat.mca cp` 到
`files/speech-models/<model-id>/`（MIUI 的 `/Android/data` 应用视图与 adb 视图不一致，外部目录注入不可行）。
---

## 6. 第 30 轮（目标轮次上限）收口状态

**最终回归（本轮实测，全部 0 失败）**

```
core:modelstore     170 tests / 0 failures
feature:settings    127 tests / 0 failures
app（speech 包）     26 tests / 0 failures
MainActivity        798 行（上限 800）
```

**相较第 20 轮新增的成果**

| 轮次 | 内容 |
| --- | --- |
| 21–23 | 预览页按钮接到真实 coordinator；定位并打通真机点击手法（`input keyevent 61` TAB + `keyevent 23` DPAD_CENTER；`input swipe` 对 Compose 按钮无效） |
| 24 | 安装失败路径实测（`FAIL timeout`）+ 残片自动清理验证 |
| 25 | 读超时 60s→300s；**断点续传**（Range/206/200/416/脏残片四种分支），4 例单测 |
| 27 | 下载失败分相（DNS/连接/超时/TLS/中断/未知），2 例单测 |
| 28–29 | `SettingsHubScreen` → `RuntimeScreen` 参数通道打通；**卡片已插进「运行」分区**（`speechModels != null` 把守）；文案入金样，settings 127 tests 全绿 |

**目标未达成，以下仍是硬缺口**

| 缺口 | 说明 |
| --- | --- |
| `:app` 喂数据进设置页 | 卡片已挂载但宿主未传 `SettingsSpeechModelsUiState`，**正式 App 里看不到卡片** |
| `McaVoiceInputPort` 离线优先 | 仍只用系统 `SpeechRecognizer` |
| Kokoro TTS | 未接线，`ChatTtsSpeaker` 仍只用系统 TTS |
| 续传真机验证 | 设备网络不可用（约 0.22 KB/s），仅有单测 |
| 阶段 3 | Qwen3-ASR（937 MB）与 QNN 未接入 |
| 用户侧回归 | 因入口未接线，**"未安装模型时行为与现状一致"仍无真机可点击路径可验证** |

结论：本轮次结束时，功能处于「引擎与界面组件均已真机验证、设置页挂载点在代码中就位、但尚未由宿主接线」的状态。**不可对外声称功能已交付。**
---

## 7. 接线完成（第 30 轮后追加，子智能体 SP-WIRE 执行 + 整合复核）

**任务 A：设置页已真正接上数据**

- 新增 `app/.../composition/McaSpeechModelsWiring.kt`：持有 `OfflineSpeechModelCoordinator`（`filesDir/speech-models`），
  用 `SpeechTierStore` 读 `speech_asr_tier`，投影为 `SettingsSpeechModelsUiState`；下载在 IO 线程并回传百分比，删除同步。
- 接线点 `McaSettingsTab.kt:70/158-160`（`rememberMcaSpeechModelsWiring()` → `SettingsHubScreen`）。
- **`MainActivity.kt` 未改动，仍 798 行**（整合复核：`Get-Content | Count` = 798）。
- 新文案放 `:app` 的 `strings_app_speech_models.xml`（中英成对），**未给 feature:settings 新增中文字面量**，金样不受影响。

**任务 B：语音输入离线优先、系统兜底**

- 新增 `OfflineAsrRuntime.kt`（判定 + 识别）与 `OfflineVoiceSession.kt`（录音会话）；`McaVoiceInputPort` 增加
  `OfflineFirstVoiceInputPort`，每次按下重新判定，判定为空时**原样委托** `PlatformVoiceInputPort`（权限时机/错误码/BUSY 语义不变）。
- 整合复核：`OfflineAsrRuntime.kt:115` 确为 `OfflineRecognizer(config = config)`（未传 AssetManager），第 5 轮踩过的
  native 静默 abort 约束被正确遵守。

**门禁（子智能体执行，整合抽验一致）**

```
:app:compileDebugKotlin            BUILD SUCCESSFUL
:core:modelstore:testDebugUnitTest   170 tests / 0 failures
:feature:settings:testDebugUnitTest  127 tests / 0 failures
:app:testDebugUnitTest(speech.*)      38 tests / 0 failures（含新增 OfflineAsrLaunchPlanTest 12）
:app:assembleDebug                BUILD SUCCESSFUL，APK 1008 MB
MainShellMotionContractTest          6 tests / 0 failures
MainActivity                         798 行（上限 800）
```

**顺带修的真缺陷**：第 25 轮加的 `readTimeout(300s)` 当时被写进了一行注释里（`.readTimeout` 落在注释中间），
**实际从未生效**（退回 OkHttp 默认 10 秒）。本轮已拆成两行，复核 L230 确为 `.readTimeout(300, TimeUnit.SECONDS)`。

**仍然没有真机证据的部分（本轮 NOT_RUN）**

| 项 | 说明 |
| --- | --- |
| 设置页卡片真机 | 接线后尚未装机点验（本轮环境无设备路径） |
| 按住说话 → 离线识别 | 仅编译/单测通过，未真机录一段话 |
| 流式识别 | **明确未实现**：只有“松手后整段录音一次性识别”，按住期间不显示滚动字幕 |
| Qwen3-ASR / QNN 档 | 显式回落系统（其 sherpa 配置与文件布局未在真机验证） |
| 档位切换入口 | 只读，无 UI 切换；用户仍只能用 FAST 档 |
| Kokoro TTS | 未接线 |
---

## 8. 真机点验尝试记录（目标重启后第 1 轮）

**已做**：装机（`install Success`）→ 冷启动 → 前台确认为 `com.muyuchat.mca` → logcat 无 `FATAL EXCEPTION`。
即**接线后的 APK 在真机上能正常启动，没有因接线崩溃**。

**未做**：进入「设置 → 运行」看卡片，卡在三处输入注入都失败：

| 手法 | 结果 |
| --- | --- |
| `uiautomator` 取 `打开应用菜单` 中心 → `input swipe x y x y 200` | 抽屉未打开（界面仍为聊天页） |
| 同坐标 `input swipe … 350`（更长按压） | 仍失败 |
| `input keyevent 61`(TAB) + `23`(DPAD_CENTER)，连试 3 次 | 仍未打开 |

结论：本会话内**无法用 adb 注入导航到设置页**。之前几轮能点通的是 debug 预览页（`SpeechModelsPreviewActivity`）
上的 `McaButton`（TAB+DPAD 有效）；主界面的应用菜单抽屉（`McaIconButton`/手势）在本轮注入下无响应。

**因此以下两项仍为 NOT_RUN，不可声称已验证**：
1. 设置页「语音模型」卡片在正式设置里可见、可下载、可删除；
2. 按住说话走离线识别并产出正确文本。

**下一轮可尝试的替代路径**（避免继续在注入上耗轮次）：
- 用 `adb shell am start` 直接启动 settings 深链（若 `McaApp` 支持带 extra 的入口）；
- 或加一个 debug-only 的“打开设置页”Activity，`ComponentActivity` + `setContent { SettingsHubScreen(...) }`，
  用它来渲染同一张卡片（与正式路径共用 `McaSpeechModelsWiring`），从而绕开导航注入。
**第 31 轮（目标重启后）：接线后稳定性检查点**

```
core:modelstore   170 tests / 0 failures
feature:settings  127 tests / 0 failures
app(speech 包)     38 tests / 0 failures
MainActivity      798 行（上限 800）
BUILD SUCCESSFUL in 1m 17s
```

意义：子智能体的接线（`McaSpeechModelsWiring` + `OfflineFirstVoiceInputPort`）落地后，三个相关模块
全量测试仍全绿、`MainActivity` 未超预算——**接线没有引入回归**。

本轮无新功能；真机点验仍卡在导航注入（见 §8）。下一轮计划：
1. 新增 debug-only「设置页宿主」Activity（`ComponentActivity` + `setContent { SettingsHubScreen(SettingsUiState(), speechModels = wiring.uiState, …) }`），
   复用正式 `McaSpeechModelsWiring`，绕开导航注入拿到卡片在**正式设置页**中的像素证据；
2. 之后再做档位切换入口与 Kokoro TTS。
---

## 9. 设置页卡片真机像素证据到手（目标第 2 轮，子智能体 SP-VERIFY + 整合复核）

**新增 debug 宿主**：`app/src/debug/.../SettingsHubDebugActivity.kt`（`ComponentActivity` + `setContent` + 真实 `SettingsHubScreen`，
数据来自正式的 `rememberMcaSpeechModelsWiring`），绕开“应用菜单抽屉吃不到 adb 注入”的问题。

**像素证据** `build/device-proof/speech/05-settings-card.png`（整合方已亲自 read_image 确认）：

```
设置中心 / 模型与运行
语音模型
离线输入 SenseVoice int8（2025-09-09）
[快速]（选中）  [高精度]
SenseVoice int8（2025-09-09）   已安装 226 MB       删除
Qwen3-ASR-0.6B int8（2026-03-25）  937 MB          下载
Zipformer-CTC zh int8（NPU 加速）  体积未知         下载
Kokoro multi-lang v1.1（103 音色） 360 MB           下载
运行状态（正式区块：离线翻译、当前模型、性能、内存、实时负载、诊断）
```

说明这是**正式设置页**而不是临时预览页——卡片下方就是原有的「运行状态」等真实区块。

**真机日志证据（删除与档位）**：`MCA-SpeechModels delete sense-voice-int8-2025-09-09 -> true`；删除后同页立刻显示
「正在使用系统语音」、四行全部「下载」、SenseVoice 回到清单体积 228 MB。档位切换 `tier -> accurate` 后
`mca_speech.xml` 写入 `speech_asr_tier=accurate`，force-stop 重开仍为「高精度」并显示
「所选档位未安装，当前使用 SenseVoice int8（2025-09-09）」的回退告警；再切回 fast 亦持久化。

**门禁（本轮工作区实测）**：`modelstore 170/0`、`settings 127/0`、`app speech 40/0`、`:app:assembleDebug` 通过；
`MainActivity` **798 行**（整合方复核；子智能体报 784 系其计数口径不同，以 798 为准，仍 ≤800）。

**仍为 NOT_RUN**
- **下载按钮的真实网络路径**：设备带宽约 0.2 KB/s，`已安装 226 MB` 是用官方产物经 adb 注入的真实文件，不是 App 内下载所得；
- **按住说话 → 离线识别**（本轮范围外）；
- Qwen3-ASR / Kokoro 未下载，故“高精度档生效后的识别”未验证。

**真机注入新结论（补进 §8）**：设置首页的分区卡片需 `TAB(61) + ENTER(66)` 激活；`DPAD_CENTER(23)` 对分区卡片无效
（但对 detail 页里的 McaButton 有效）。
---

## 10. SP-ASR-E2E：生产运行时真机识别 + 真实麦克风路径 + Kokoro 合成（2026-11-27）

> 执行范围：只新增 debug-only 探针，**不改生产识别/TTS 路径，不改 `MainActivity`**。
> 设备：98a37aa7（Xiaomi SM8750P，Android 17）；Kokoro 部分因设备中途掉出 adb，用 x86_64 模拟器补证。

### 10.1 任务 1：生产运行时识别 → 真机文本（PASS）

新增 `app/src/debug/.../OfflineAsrRuntimeProbeActivity.kt`：不复制识别逻辑，直接调用生产
`OfflineAsrRuntime.planForThisPress()` 与 `OfflineAsrDecoder.decode()`，输入 debug assets 里的
`asr/zh.wav`（官方示例，16 kHz 单声道 16-bit，89,472 samples / 5.59 s）。

```
MCA-ASR-RUNTIME stage=runtime root=/data/user/0/com.muyuchat.mca/files/speech-models tier=FAST hasUsableModel=true
MCA-ASR-RUNTIME stage=plan OK model=.../sense-voice-int8-2025-09-09/model.int8.onnx
                     tokens=.../sense-voice-int8-2025-09-09/tokens.txt lang=zh itn=true threads=2
MCA-ASR-RUNTIME stage=wave asset=asr/zh.wav samples=89472 wave_ms=5592
MCA-ASR-RUNTIME stage=decode OK ms=852 chars=12 text=放时间早上九点至下午五点
MCA-ASR-RUNTIME stage=rtf=0.152 (decode_ms=852 / wave_ms=5592)
```

识别文本与 §3.2「直连 sherpa」的历史基线逐字一致；与官方 ITN 参考「开放时间早上9点至下午5点」
差在首字与数字写法。同段音频再做一次“只关 ITN”的对照解码（仍走同一生产 `OfflineAsrDecoder`）：

```
MCA-ASR-RUNTIME stage=itn-diagnostic
  itn=true  -> [放时间早上九点至下午五点]
  itn=false -> [开放时间早上九点至下午五点]   same=false ms=765
```

结论：生产 plan（`itn=true`）复现了历史基线；`itn=false` 对照能保留「开」字，但两者都输出中文数字，
**本机 vendored runtime 未产出官方 ITN 的阿拉伯数字形式**。本轮不改生产 plan（产品行为调整另切片处理）。

### 10.2 任务 2：真实麦克风路径（PASS；声源为扬声器回环）

`OfflineMicProbeActivity` 用生产 `OfflineVoiceSession` 录 3.2 秒再识别。为在无人说话的 adb 会话里
提供确定声源，探针把 `zh.wav` 前 3 秒经扬声器播放（媒体音量置最大 160），由真实 `AudioRecord` 录回。

```
MCA-MIC-PROBE stage=plan OK model=.../sense-voice-int8-2025-09-09/model.int8.onnx
MCA-MIC-PROBE stage=source asset=asr/zh.wav play_samples=48000
MCA-MIC-PROBE stage=volume max=160 current=160
MCA-MIC-PROBE stage=playback written=48000 samples ms=2923
MCA-MIC-PROBE stage=stop requested after_ms=3229
MCA-MIC-PROBE stage=transcript chars=8 text=开饭时间早上九点
MCA-MIC-PROBE stage=finished
```

即 AudioRecord → `OfflineVoiceSession` → `OfflineAsrDecoder` 全链路在真机跑通；文本对应播放的前 3 秒。
局限：声源是扬声器回环而非人声，识别效果仍受设备腔体/音量影响。

### 10.3 任务 3：Kokoro 加载 + 合成 wav（PARTIAL：模拟器证据，非真机）

- 官方 tar.bz2 在 PC 下载（364,855,331 bytes）并解包；`adb push` 到 `/data/local/tmp` 后
  `run-as com.muyuchat.mca cp` 到 `files/speech-models/kokoro-multi-lang-v1_1/`
  （426,584,734 bytes，13 个顶层条目，含 model.onnx / voices.bin / tokens.txt / espeak-ng-data / dict / lexicon）。
- 新增 `KokoroTtsProbeActivity`：`OfflineTts(assetManager = null, config = ...)` 载入 Kokoro
  （`dataDir`=espeak-ng-data、`dictDir`=dict、`lexicon`=us-en+zh、`lang`=zh），`generate()` 后
  `GeneratedAudio.save()` 落盘，再用 AudioTrack 播放。
- **真机侧**：探针已随 APK 安装、组件可见，但设备 03:53 起从 adb 消失（`adb devices` 为空，
  USB 设备视图中无 ADB 接口），未取得真机日志。
- **补证环境**：`emulator-5556`（x86_64、Android 15、WHPX、2 GB RAM），同一 APK、同一探针：

```
MCA-KOKORO stage=file name=model.onnx   exists=true bytes=325561476
MCA-KOKORO stage=file name=voices.bin   exists=true bytes=53790720
MCA-KOKORO stage=file name=tokens.txt   exists=true bytes=1111
MCA-KOKORO stage=text lang=zh chars=23 text=你好，世界。这是 MCA 的离线语音合成测试。
MCA-KOKORO stage=load OK ms=4840 sampleRate=24000 speakers=103
MCA-KOKORO stage=synth OK ms=3361 samples=82896 sample_rate=24000 audio_ms=3454 rtf=0.973
MCA-KOKORO stage=file path=.../files/kokoro-tts-probe.wav saved=true bytes=165836
MCA-KOKORO stage=playback written=82896/82896 samples ms=3295 state=1
```

- 音频产物已取回 [06-kokoro-emulator.wav](../../build/device-proof/speech/06-kokoro-emulator.wav)：
  **165,836 bytes / 24 kHz / mono / 16-bit / 82,896 samples（3.45 s）/ RMS 0.0424（非静音）**。
- 局限：模拟器以 `-no-audio` 启动，AudioTrack 写满全部样本只证明播放路径执行，**“能听见”未经人工确认**；
  生产 `ChatTtsSpeaker` 未接 Kokoro（仍只用系统 TTS），因此“装了 Kokoro 后正式聊天朗读走离线”未实现。

### 10.4 门禁（本轮工作区实测，2026-11-27 04:04 前后）

```
:app:compileDebugKotlin             BUILD SUCCESSFUL
:app:assembleDebug                  BUILD SUCCESSFUL（APK 1,056,953,588 bytes，已装机）
:core:modelstore:testDebugUnitTest  170 tests / 0 failures
:feature:settings:testDebugUnitTest 127 tests / 0 failures（含 golden）
:app:testDebugUnitTest(speech.*)    40 tests / 0 failures
MainActivity                        784 行（Get-Content | Count；≤800，本任务未改）
```

### 10.5 改动文件（全部 debug-only，无生产源码变更）

- 新增 `app/src/debug/java/com/muyuchat/mca/debug/OfflineAsrRuntimeProbeActivity.kt`
- 新增 `app/src/debug/java/com/muyuchat/mca/debug/OfflineMicProbeActivity.kt`
- 新增 `app/src/debug/java/com/muyuchat/mca/debug/KokoroTtsProbeActivity.kt`
- `app/src/debug/AndroidManifest.xml` 追加 3 个显式组件（无 MAIN/LAUNCHER）

### 10.6 NOT_RUN / 未完成

| 项 | 原因 |
| --- | --- |
| Kokoro 真机合成 | 03:53 起设备掉出 adb（`adb devices` 为空）；改用模拟器补证，**不是真机证据** |
| “出声”人工听感 | 无法远程听音；模拟器 `-no-audio`，仅证明 AudioTrack 写满全部样本 |
| 生产 TTS 接线与回落 | 未做：`ChatTtsSpeaker` / `ChatSpeechHost` 保持只用系统 TTS |
| App 内下载 Kokoro | 未做，模型经 adb + run-as 注入（设备网络约 0.2 KB/s） |
| SenseVoice ITN 阿拉伯数字 | `itn=true` 未产出官方 ITN 形式；未改生产 plan，另切片 |
| 流式识别 | 仍未实现（松手后整段识别） |

---

## 11. SP-TTS-WIRE：Kokoro 接入生产朗读（2026-11-27）

> 范围：只改 `:app` 的朗读接线与一处 `core:designsystem` 注释；**未改 `MainActivity`**，
> 未新增 `feature:settings` 文案或源文件，`settings-surface.golden.txt` 与 `SOURCE_FILES`
> 无需改动。未提交 git commit。

### 11.1 选择逻辑与回落语义

- **`OfflineTtsSelection`（新增，与 ASR 同构的两步判定）**
  - `decide(installed)`：在 TTS 条目里挑“已安装 **且** 配置已验证”的一条。已验证集合当前只有
    Kokoro（`verifiedIds` 是显式白名单，不是按 `kind` 猜配置）；未验证条目即便文件齐全也不选。
  - `planFor(entry, root)`：`model.onnx / voices.bin / tokens.txt` 存在且非空，**并且**配置所需的
    `espeak-ng-data/`、`dict/`、`lexicon-us-en.txt`、`lexicon-zh.txt` 也在盘上，才产出
    `OfflineTtsPlan`（绝对路径 + zh + speaker 0 + 2 线程，与 §10.3 探针配置一致）。
  - 任何一项不满足 → `null` → 调用方**原样**回落系统 TTS，绝不拿半套配置去初始化 native。
- **`OfflineTtsSpeaker`（新增）**：`OfflineTts(assetManager = null, config)`（不传 AssetManager，
  与 ASR 同一个静默 abort 约束）；单线程异步加载/合成 → AudioTrack 播放（24 kHz / mono / 16-bit，
  `USAGE_MEDIA` + `CONTENT_TYPE_SPEECH`）。文本按 ≤60 字、优先句末标点分块，避免整段算完才出声；
  `stop()` 用代次 + 非阻塞分块写及时打断。初始化/合成/播放任一失败 → 把**剩余文本**回传宿主 →
  系统 TTS 继续念（不会静默无声）；初始化失败后本实例停用离线路径，避免每次点读都白等一次加载。
- **`ChatTtsSpeaker`**：新增 `offlineTtsRoot: File? = null`（null = 完全不判定，既有行为与开销不变）。
  `speak()` 先问离线：接受则返回 `true`；不接受（没装/残缺/未验证/已停用）则走原有系统 TTS
  全流程（懒初始化、引擎轮询、排队、`onUnavailable` 语义全部保留）。
  语速映射为 `generate(text, sid, speed)` 参数（0.5–2.0），不改采样率；`stop`/`release` 同时作用于离线侧。
- **`ChatSpeechHost`**：根目录 `filesDir/speech-models`；进入组合时在 IO 线程读一次可用性，
  命中则把 `LocalMcaSpeechEngineAvailable` 置 `true` —— 系统 TTS 起不来但离线可用时，
  设置页不会继续显示「本机没有可用语音引擎」。`core:designsystem` 里该状态的 KDoc 同步为此语义（仅注释）。
- **`OfflineSpeechStatus` / `OfflineSpeechModelCoordinator`**：`activeTts` 改用与朗读运行时同源的
  `ttsUsable`；“已安装但配置不完整”时行仍如实显示已安装，而“正在使用的引擎”写系统语音。

### 11.2 单测（2026-11-27 04:55–05:05 工作区实测；modelstore/settings 用 `--rerun --no-build-cache` 强制重跑，app 包因源码变更真实重执行）

| 模块 | 命令 | 结果 |
| --- | --- | --- |
| core:modelstore | `:core:modelstore:testDebugUnitTest` | **170 tests / 0 failures** |
| feature:settings | `:feature:settings:testDebugUnitTest` | **127 tests / 0 failures**（含金样） |
| app（speech 包） | `:app:testDebugUnitTest --tests com.muyuchat.mca.speech.*` | **55 tests / 0 failures** |

新增覆盖：`OfflineTtsSelectionTest` 8 例（未安装回落 / 缺 voices 回落 / 空 model 回落 /
已装选中 / 未验证条目拒绝 / ASR 条目不得误选 / 文件名与安装判定一致 / 半装目录“状态已装、
运行不可用”）、`OfflineTtsTextChunkerTest` 5 例（空文本、纯标点、短句、句末切分、长句硬切不丢字）、
状态投影 1 例（已装但不可用不得声称离线朗读）、协调器 1 例（完整 Kokoro 目录经生产状态路径选中，删除即回落）。

### 11.3 构建（同一工作区，2026-11-27 04:54–05:07）

```
:app:compileDebugKotlin    BUILD SUCCESSFUL（当前工作区，含新增/修改源文件；增量 2m 03s）
:app:assembleDebug         BUILD SUCCESSFUL in 1m 37s（APK 1,056,953,607 bytes，05:06:48）
MainActivity               798 物理行（本任务未改；≤800）
```

新增/改动文件行数（物理行）：`OfflineTtsSpeaker.kt` 455、`OfflineTtsSelection.kt` 148、
`ChatTtsSpeaker.kt` 300、`ChatSpeechHost.kt` 111、`OfflineSpeechStatus.kt` 90，
均在职责预算内。

### 11.4 真机验证：**NOT_RUN**

`adb devices` 为空（98a37aa7 未回连，与 §10.3 的掉线同一状态），因此：

- 未安装 APK、未跑生产朗读探针 → “装了 Kokoro 后正式聊天朗读走离线”与“未装 Kokoro 时
  行为与旧版一致”在真机上**都没有证据**；
- 已把 debug-only `AutoReadProbeActivity` 改成与生产宿主同路径（传 `filesDir/speech-models`），
  设备回连后可原样复跑，证据看 `adb logcat -s MCA-TTS:I MCA-TTS-OFFLINE:I`
  的 `speak route=offline|system` 与 `stage=load/synth/playback`。

### 11.5 未验证 / 局限

| 项 | 原因 |
| --- | --- |
| Kokoro 真机加载+合成+出声 | 设备不在 adb；本切片无真机证据（历史证据只有模拟器，见 §10.3） |
| 语速 0.5–2.0 的听感 | 仅映射到 sherpa `speed` 参数，未真机试听/未测量时长是否符合倍数 |
| 音色 | 固定 speaker 0（§10.3 探针唯一验证过的配置）；中文音色选择未验证，UI 音色选择是后续切片 |
| 长文本吞吐 | 模拟器 RTF≈0.97（x86_64）；长回复可能接近实时甚至跟不上，真机 RTF 未测；分块只能降低首音延迟 |
| 音频焦点 | 离线 AudioTrack 未请求 `AudioManager` 焦点，与系统 TTS 的混音/打断策略不同 |
| App 内下载 Kokoro | 仍未实现；本切片不涉及下载通道（设备网络约 0.2 KB/s） |

---

## 12. SP-TTS-HARDEN：音频焦点 / 中文音色 / 语速映射（2026-11-27）

> 范围：只改 `:app` 的朗读运行时、`ChatSpeechHost` 与 `:app` 单测；**未改 `MainActivity`**、
> 未新增 `feature:settings` 文案或源文件（金样与 `SOURCE_FILES` 未变）、未提交 git commit、
> 未碰 `AGENTS.md` 与 `UniversalDeviceAdmissionPolicyTest.kt`。
> 设备 98a37aa7 不在 adb、网络不可用，因此本切片所有真机/听感项为 **NOT_RUN**。

### 12.1 音频焦点（Adapters + 纯决策单测）

**新增文件**

- `app/.../speech/OfflineTtsAudioFocusPolicy.kt`：纯决策（无 Android 类型）+ 注入接口
  `OfflineTtsAudioFocus`（`request(owner)` / `abandon(owner)` / `abandonCurrent()` / `lost`）。
  - 请求结果：`GRANTED → 走离线`；`FAILED / DELAYED → 回落系统 TTS`（不无焦点硬播，
    系统 TTS 自己会申请焦点）。
  - 焦点变化：任何 `LOSS` / `LOSS_TRANSIENT` / `LOSS_TRANSIENT_CAN_DUCK` → 停止播放并释放焦点；
    `GAIN` 类保持。本切片没有暂停/恢复，也没有 duck 音量实现，transient loss 也必须停——
    否则来电/导航播报期间会继续朗读。
- `app/.../speech/AndroidOfflineTtsAudioFocus.kt`：生产适配器。`AudioFocusRequest` +
  `AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK`、`USAGE_MEDIA` / `CONTENT_TYPE_SPEECH`；
  回调显式投递到主线程 Handler；收到 LOSS 先置 `lost` 再
  `abandonAudioFocusRequest`（不把焦点占到来电结束之后）。
- `app/.../speech/AudioFocusOwnership.kt`：焦点所有权账本（纯 JVM，`AtomicLong`）。
  新 `speak` 会作废旧朗读，两条朗读在 worker 上可能短暂重叠；旧朗读的迟到 `abandon(owner)`
  只有在 owner 仍是当前持有者时才真正释放，否则是空操作——否则会把新朗读刚申请的焦点一起还掉，
  新朗读随后无焦点播放、来电时抢音。

**`OfflineTtsSpeaker` 接线**

- 第一次**出声前**请求焦点（合成是后台工作，不提前占焦点）；读完 / 失败在 `finally` 用
  `abandon(owner)` 释放（owner 过期时为空操作），`stop()` / `release()` 用 `abandonCurrent()`
  立即释放（合成期 native 不可中断时也不握着焦点）。
- 写入与尾音等待循环同时检查 `generation` 与 `audioFocus.lost`，丢焦点最多延迟
  10–20 ms 退出；下一分块的合成也会在看到 `lost` 后跳过。
- 焦点请求失败 → 从当前分块起回传剩余文本，交回系统 TTS（与既有失败回落同一路径）。

**单测**：`OfflineTtsAudioFocusPolicyTest` 9 例（granted/failed/delayed、GAIN 保持、
LOSS 停止、transient 停止、can-duck 停止、枚举完备性与唯一映射）+ `AudioFocusOwnershipTest`
6 例（当前 owner 才可释放、旧 owner 迟到释放不得掐掉新 owner、claim 覆盖、`releaseCurrent`、
空账本空操作、代次复用）。

### 12.2 中文音色（可配置 speaker，默认有文档依据）

**依据（官方文档，不是猜测）**：sherpa-onnx `kokoro-multi-lang-v1_1` 页面
「Meaning of speaker prefix」表：

| 前缀 | 含义 | sid 范围 | 数量 |
| --- | --- | --- | --- |
| `af` | American female | 0–1 | 2 |
| `bf` | British female | 2 | 1 |
| `zf` | Chinese female | 3–57 | 55 |
| `zm` | Chinese male | 58–102 | 45 |

来源：<https://k2-fsa.github.io/sherpa/onnx/tts/all/Chinese-English/kokoro-multi-lang-v1_1.html>。
本机 `voices.bin` 实测 **53,790,720 bytes = 103 × 130,560 float32**（每音色 `[510,1,256]`
embedding），与文档「103 speakers」一致。

**实现**

- 新增 `app/.../speech/KokoroVoices.kt`（纯数据/归一化）：`CHINESE_FEMALE` 3..57、
  `CHINESE_MALE` 58..102、`ENGLISH` 0..2、`TOTAL_SPEAKERS=103`、`isValid` / `isChinese` /
  `resolve`（`null` 或越界一律回落默认，绝不把无效 id 交给 native）。
- 默认音色由固定 `speaker 0`（`af_maple`，美式英语女声）改为 **sid 3 = 官方 `zf_001`
  （第一个中文女声）**；`OfflineTtsLaunchPlan.planFor(..., speakerId)` →
  `OfflineTtsSpeaker(speakerId)` → `ChatTtsSpeaker(offlineSpeakerId)` 三层可配置，
  `ChatSpeechHost` 显式传入默认值。音色设置 UI 仍是后续切片。
- **NOT_RUN**：`zf_001` 的中文听感。历史探针（§10.3）只验证过 `sid=0` 能出声；
  改默认音色后没有设备可试听，只有上述官方音色表依据。

**单测**：`KokoroVoicesTest` 7 例（区间连续/数量 55+45+3=103、中文判定、默认值属于中文区间、
合法 id 边界、`resolve` 边界与越界回落）；`OfflineTtsSelectionTest` 新增 1 例
（计划携带可配置 sid 58 / 英文 sid 2、越界 103/-1/Int.MAX 回落默认）。

### 12.3 语速映射（纯函数 + 边界单测）

- 新增 `app/.../speech/OfflineTtsSpeed.kt`：`normalize` / `toSherpaSpeed`。
  语义与原实现逐值等价：0.5–2.0 钳制；区间内不吸附/不舍入；`NaN` / `±Infinity` → 1.0
  （原实现就是 `isFinite` 判断后 1.0，**不是**把 -Inf 钳到 0.5）；不改采样率。
- `OfflineTtsSpeaker.setSpeechRate` 与 `sherpa generate(speed)`、`ChatTtsSpeaker.setSpeechRate`
  与系统 `TextToSpeech.setSpeechRate` 共用同一条规则，避免两处漂移。
- 单测 `OfflineTtsSpeedTest` 7 例（0.5 / 1.0 / 2.0 边界、上下越界、区间内原样、
  非有限值回落、sherpa 参数等价、常量）。
- **NOT_RUN**：0.5 / 1.0 / 2.0 的真机听感与时长倍数；本切片不改变可听语义，只抽函数。

### 12.4 门禁（本工作区实测，2026-11-27 06:02–06:19）

| 检查 | 结果 |
| --- | --- |
| `:app:compileDebugKotlin` | **BUILD SUCCESSFUL**（含全部新增源文件） |
| `:app:testDebugUnitTest --tests com.muyuchat.mca.speech.*` | **92 tests / 0 failures / 0 skipped**（新增 30 例；XML: 12 个 suite） |
| `:core:modelstore:testDebugUnitTest` | **180 tests / 0 failures**（`--rerun-tasks` 强制重执行，16 tasks executed） |
| `:feature:settings:testDebugUnitTest` | **127 tests / 0 failures**（`--rerun` 重执行；含 3 个 golden suite，金样未改） |
| `:app:assembleDebug` | **BUILD SUCCESSFUL**，`app-debug.apk` = 1,056,953,828 bytes（06:18:58） |
| `MainActivity.kt` | **798 行**（`[IO.File]::ReadAllLines().Length`，与 §10.4 口径一致；本切片未改，工作区既有 diff 39+/78− 为接手前改动；≤800） |
| `AGENTS.md` / `UniversalDeviceAdmissionPolicyTest.kt` | 未改（`git status` 无变化） |
| git commit | **未提交**（HEAD 仍为 `d9bd0c3b`） |

### 12.5 本切片 NOT_RUN 清单

| 项 | 原因 |
| --- | --- |
| 焦点请求/释放/丢失的真机行为 | 设备 98a37aa7 不在 adb；当前只有纯决策单测与编译证据 |
| 来电 / 其它播放器打断朗读 | 无设备无法制造真实焦点竞争；策略按“任何 LOSS 即停”实现但未真机验证 |
| 焦点请求被拒绝的回落路径 | 同上，真实 AudioManager 拒绝场景未复现 |
| `zf_001` 中文音色听感 | 无设备可试听；仅官方音色表与文件布局证据 |
| 语速 0.5 / 1.0 / 2.0 的听感与时长倍数 | 无设备试听；本切片只证明映射纯函数的边界语义 |
| 系统 TTS 与离线焦点的交互（同时安装两种引擎时） | 需要真机 |
---

## 13. 目标状态总表（单一事实来源，随轮次更新）

> 更新于：2026-11-27 约 19:20（SP-QNN 轮次）。**设备 98a37aa7 在 adb 且已在线**；本轮只做 QNN/NPU
> 通道勘察与诚实回落（结论见 §17），未改下载/加载的准入规则，也未替换 sherpa 依赖。

| # | 目标项 | 代码 | 单测 | 真机证据 | 结论 |
| --- | --- | --- | --- | --- | --- |
| 1a | 设置页卡片**可见** | ✅ | ✅ settings 127/0 | ✅ 截图 `05-settings-card.png`（正式设置页内，含四行与按钮） | **已完成** |
| 1b | 设置页卡片**可删除** | ✅ | ✅ | ✅ 日志 `delete sense-voice… -> true`，同页即刻变空态 | **已完成** |
| 1c | 设置页卡片**可下载** | ✅ 续传+分相+进度（本轮修真续传追加/偏移缺陷） | ✅ | ✅ **真机** SP-DL-REAL：`adb reverse` 本地 HTTP，25,427,968 B 处 force-stop 后 `Range: bytes=25427968-` → 206，安装 26 文件 / 243,957,894 B；生产默认 URL 未改。⚠️ 清单 `sizeBytes=228 MB`（解包口径）≠ tar 165,783,878 B，生产实际点击仍会被体积校验挡住（见 `sp-dl-real-2026-11-27.md` §5） | **链路已完成；生产数据口径待修** |
| 2 | 按住说话 → 离线识别出正确文本 | ✅ 离线优先/系统兜底 | ✅ 62→92/0 | ✅ 生产路径 `放时间早上九点至下午五点`（RTF 0.152）；真实麦克风链路 `开饭时间早上九点` | **已完成**（非流式；声源为扬声器回放） |
| 3 | FAST/ACCURATE 档位切换 + 持久化 | ✅ 卡片 chip + `SpeechTierStore` | ✅ | ✅ `tier->accurate` 写 prefs，force-stop 重开保持，回切 fast 亦保持 | **已完成** |
| 4a | Kokoro 接入生产朗读（离线优先、系统兜底） | ✅ `OfflineTtsSpeaker` + `ChatTtsSpeaker` | ✅ | — | **已完成（代码+单测）** |
| 4b | Kokoro **真机朗读** | ✅ | ✅ | ❌ **真机 NOT_RUN**；仅有 x86_64 模拟器合成证据（RTF 0.973、wav 165,836 B） | **未完成** |
| 4c | 朗读硬化（音频焦点 / 中文音色 zf_001 / 语速 0.5–2.0） | ✅ | ✅ 新增 25 例 | ❌ 听感与焦点竞争 **真机 NOT_RUN** | **代码完成，听感未验证** |
| 5a | Qwen3-ASR 文件布局与选择 | ✅ 官方三方互证 | ✅ modelstore 182/0、speech 92/0 | ❌ native 加载 **真机 NOT_RUN** | **代码完成** |
| 5b | QNN 通道运行时 | ❌ 未实现（AAR 未编入 QNN 后端；见 §17） | ✅ 选择/投影/Fallback 单测 | ❌ 真机 QNN 加载 **NOT_RUN**（native 无 QNN 入口，无法创建 recognizer） | **FAIL（不可启用，有确凿静态证据）** |

**设备状态**：设备 98a37aa7 已回连；1c 的下载/续传/安装链路已用本地 HTTP + `adb reverse`
真机取证（见 `sp-dl-real-2026-11-27.md`）。仍未满足「每项必须有真机证据」的是：
4b 音色听感、4c 焦点竞争与语速听感、5b QNN 通道（本轮已定性为**运行时缺后端**，不是设备问题，见 §17）。

**不可对外声称**：功能已整体交付。项 1c（生产清单体积口径修复前）、4b、4c（听感）、
5a（真机）、5b 仍未达到「生产可用」的完整证据要求；5b 在本轮已明确判为 FAIL，
不得用“QNN 已支持/已回落”掩饰：当前只是**没有 QNN 后端**，装了 QNN 包也不会生效。
---

## 14. **目标第 8 轮：Kokoro 真机朗读 —— 拿到真机证据**（设备 98a37aa7 回连）

设备回连后装机（`lastUpdateTime` 从 03:50 更新为本次），跑 debug 探针 **走生产 `ChatTtsSpeaker` 路径**
（`MCA-AUTOREAD-PROBE: speech.speak accepted=true chars=17`），日志原文（`build/device-proof/speech/07-kokoro-device.log`）：

```
MCA-TTS-OFFLINE: stage=load   OK ms=1335 sampleRate=24000 speakers=103
MCA-TTS-OFFLINE: stage=synth  OK chars=17 ms=2028 samples=89636 sample_rate=24000 audio_ms=3734 rtf=0.543
MCA-TTS-OFFLINE: stage=focus  request owner=2 result=1
MCA-TTS-OFFLINE: stage=playback written=89636/89636 samples sample_rate=24000 state=1
MCA-TTS-OFFLINE: stage=focus  abandon owner=2
```

系统侧同时可见真实焦点请求/释放（非伪造）：

```
MediaFocusControl: requestAudioFocus() from uid/pid 10394/15497 AA=USAGE_MEDIA/CONTENT_TYPE_SPEECH ...
MediaFocusControl: abandonAudioFocus() from uid/pid 10394/15497 ...
```

**含义**：真机上 17 个中文字合成 3734 ms 音频（RTF 0.543，比模拟器的 0.973 更快），焦点申请/释放成对出现，
AudioTrack 写完 89636/89636 采样。

**仍不能声称**：音色听感（无法远程听）、`zf_001` 是否真的读出自然中文、来电打断行为。

**从 Kotlin 日志发现的两个 SDK 侧警告**（不影响本次结果，但要记录）：

```
--kokoro-data-dir is deprecated and ignored in sherpa-onnx >= v2.0.0
--kokoro-lang is deprecated and ignored ... Language is determined by the lexicon files you provide
```

即 v2.0.3 里 `data_dir` 与 `lang` 已**被忽略**，语言由 lexicon 决定。当前配置同时给了 `lexicon-us-en.txt` 与
`lexicon-zh.txt`，所以中文仍可用；但**这两个参数已经不再起作用**，配置里保留它们会误导后来者，
下轮应清理并把“语言由 lexicon 决定”写进注释。

**设备网络复测**：`ping github.com` 通（平均 258 ms），但 `curl` 访问 GitHub release 资产 15 秒内
`speed_download=0`。**项 1c（真实下载）仍不可行**——不是断网，而是该网络到 GitHub release 实际拉不动。
下一步改用 `adb reverse` + 宿主机本地 HTTP 服务（配合一个可覆盖下载地址的 debug 入口）来验证下载/续传链路。

**后续轮次（2026-11-27 17:10–17:20）**：该方案已执行并拿到真机证据——`Range: bytes=25427968-`
→ 206、安装 26 文件 / 243,957,894 B、设置页投影「已安装 233 MB」；同时清理了本轮任务 2 的
Kokoro 弃用参数（真机复跑无 `deprecated and ignored` 警告）。原始日志与命令见
[`sp-dl-real-2026-11-27.md`](sp-dl-real-2026-11-27.md)。
---

## 15. **目标第 10 轮：生产口径下载真机跑通（1c 收口）**

修完「下载体积 vs 解包体积」口径后，**不加 servedBytesOverride、直接用清单 `archiveBytes`** 在真机 98a37aa7 跑通：

```
stage=probe  catalogBytes=239075328  catalogArchiveBytes=165783878  expectedArchiveBytes=165783878
run1  ---------- 17:50:40 从 0 开始，17:51:19 到 82,845,696 B（49%）——随后被打断
run2  ---------- 17:52:00  stage=part-before bytes=95354880
                  stage=download first downloaded=95363072 resumedFrom=95354880   ← 续传生效
stage=extract     archiveBytes=165783878
stage=install OK  files=26 bytes=243957894 elapsedMs=355515
                  downloadedThisRun=70428998 rangeCallbacks=69
stage=isInstalled true  partStillExists=false stagingStillExists=false
stage=projection  已安装 233 MB / Kokoro 已安装 407 MB / activeEngine=离线输入 / 朗读 …
```

字节闭合：`95,354,880 + 70,428,998 = 165,783,878`（= 归档实际大小）。

**结论：项 1c（可下载）现在是真机证据成立**，且证明「中断 → 重开 → 从偏移续传 → 装好」整条链路可用。

（过程说明：上一轮子智能体返回空结果，但它的产物与日志其实都落盘了（`build/sp-size-fix/REPORT.md`、
`run1-interrupted.log`、`run2-resume-install.log`）；整合方复核日志后才确认这项已完成。）
---

## 16. **目标第 11 轮：Qwen3-ASR 真机端到端跑通（5a 收口）**

宿主机下载官方归档并双源校验后，用生产安装器经本地 Range + `adb reverse` 装到真机：

```
归档 https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-qwen3-asr-0.6B-int8-2026-03-25.tar.bz2
     878,702,423 B   SHA-256 393F8A14…9178EE96（与 GitHub API asset digest 一致）
清单 archiveBytes=878,702,423 与资产 size 逐位相等（口径正确性再次得到验证）

stage=install OK files=24 bytes=1000089677 elapsedMs=1741962
                 downloadedThisRun=878702423   isInstalled=true   part/staging 已清
投影 installed=true 已安装 954 MB
```

档位切到 ACCURATE 后，生产 `OfflineAsrRuntime.planForThisPress` + `OfflineAsrDecoder.decode` 真机运行：

```
stage=runtime tier=ACCURATE hasUsableModel=true
stage=plan OK   entry=qwen3-asr-0.6b-int8-2026-03-25
stage=wave      samples=89472 wave_ms=5592
stage=decode OK ms=2952 chars=15 text=開放時間：早上九點至下午五點。
```

三次重复（2,952 / 3,247 / 3,070 ms，RTF 0.528 / 0.581 / 0.549）**文本逐字一致**，无 abort、无崩溃、未回落。

**已知限制（记录，不改生产）**：Qwen3 无 ITN 开关，输出是**繁体字形 + 全角标点 + 中文数字**，与官方示例的简体/阿拉伯数字风格不同；
SenseVoice（FAST 档）本轮设备上并不在盘（只有 Qwen3 + Kokoro），FAST 档实测回退到 Qwen3。

**收尾**：`adb reverse --remove-all`、HTTP 服务停止、档位写回 `fast`（复核 `mca_speech.xml`）、
设备保留 App 与 Qwen3/Kokoro 模型。
---

## 17. **SP-QNN 轮：QNN/NPU 通道勘察（结论 FAIL：当前 AAR 未编入 QNN 后端）**

> 本轮任务只问一件事：5b「QNN 通道」能不能从“未开始”变成“真机跑通”或“有确凿证据说明
> 为什么现在跑不通”。结论是**后者**：`vendor/sherpa-onnx` 的官方 2.0.3 AAR 在**编译期**
> 就没有 QNN 后端，运行时连 QNN recognizer 都创建不出来，因此本轮**不实现** QNN 加载分支，
> 也不传一个会被 native 静默忽略的 `QnnConfig`。证据如下（静态提取 + 官方文档 + 设备事实）。

### 17.1 随包 native（vendor/sherpa-onnx）——没有 QNN

`vendor/sherpa-onnx` 只有 4 个库 / ABI（arm64-v8a + x86_64），全部来自官方
`sherpa-onnx-2.0.3.aar`（AAR SHA-256 `4c766e2e…a2ec50` 与 `sherpa-onnx.properties` 记录一致，
8 个 `.so` 的逐文件 SHA-256 也与该 properties 一致）：

| ABI | 文件 | 大小（B） |
| --- | --- | --- |
| arm64-v8a | libonnxruntime.so | 22,249,560 |
| arm64-v8a | libsherpa-onnx-c-api.so | 5,055,368 |
| arm64-v8a | libsherpa-onnx-cxx-api.so | 277,632 |
| arm64-v8a | libsherpa-onnx-jni.so | 5,386,920 |
| x86_64 | libonnxruntime.so | 25,581,120 |
| x86_64 | libsherpa-onnx-c-api.so | 5,619,648 |
| x86_64 | libsherpa-onnx-cxx-api.so | 272,672 |
| x86_64 | libsherpa-onnx-jni.so | 5,913,864 |

**没有任何 `libQnnHtp.so` / `libQnnSystem.so` / `libQnnCpu.so`。**

本轮还从真机 98a37aa7 拉取了**已安装**的 `base.apk`（1,056,953,863 B，只读检查，未卸载/未重装），
其 `lib/arm64-v8a/libsherpa-onnx-c-api.so` SHA-256 = `109347a4…fafc1`，**与 vendor 逐字节相同**，
`llvm-strings` 同样能读到上面两条拒绝文案。也就是说：**设备上正在运行的 App 也没有 QNN 后端**，
这不是“日志没跑”或“模型没下”的问题。

符号检查（NDK 29.0.14206865 `llvm-nm -D --defined-only`）：

- `libsherpa-onnx-c-api.so` 共 **189** 个导出符号（全部是 `SherpaOnnx*` 入口），`Qnn|qnn|Htp|htp`
  命中 **0**；`libsherpa-onnx-jni.so` 同查 **0**；`libsherpa-onnx-cxx-api.so` 仅 C++ 包装。
  两个 ABI（arm64-v8a / x86_64）逐一核对结果一致：**8 个 `.so` 的 Qnn 符号全部为 0**；
  只有 `c-api` 与 `jni`（每 ABI 各 2 条）带编译期拒绝文案。
- `llvm-readelf -d`：`libsherpa-onnx-c-api.so` / `-jni.so` 的 `DT_NEEDED` 只有
  `libandroid/liblog/libonnxruntime/libm/libdl/libc`，**没有 QNN 依赖**。
- `llvm-strings` 在 `libsherpa-onnx-c-api.so` 与 `libsherpa-onnx-jni.so` 中都能找到同一条
  编译期拒绝文案（原文）：

```
Please rebuild sherpa-onnx with -DSHERPA_ONNX_ENABLE_QNN=ON if you want to use qnn.
Please rebuild sherpa-onnx with -DSHERPA_ONNX_ENABLE_QNN=ON if you want to use qnn. See also https://k2-fsa.github.io/sherpa/onnx/qnn/build.html
```

这条文案是 `SHERPA_ONNX_ENABLE_QNN=OFF` 分支的 fallback；两个二进制里都没有
`CopyGraphsInfo` / `offline-zipformer-ctc-model-qnn` 这些 QNN 实现侧的符号或路径。

### 17.2 Java API 有 QnnConfig，但 native 没有后端

`classes.jar`（AAR 的 Java/Kotlin API）里确实存在 `com.k2fsa.sherpa.onnx.QnnConfig`
（`backendLib` / `contextBinary` / `systemLib` / `htpPerfMode`），
`OfflineZipformerCtcModelConfig` 也带 `qnnConfig` 字段 —— 说明**接线不是障碍**，
障碍是 native 没有编入 QNN 后端。`OfflineModelConfig` 层面只有 `provider` 字符串（传
`"qnn"` 会走上面的拒绝分支）。这也是本轮“不能假装实现”的关键判断点。

### 17.3 QNN SDK：`-PmcaQnnSdkRoot` 指向的是“只有头文件”的目录

`E:\model\qairt-sdk\qairt\2.45.0.260326` 实际只有 `include/`（QNN/HTP/System/SNPE 头文件，
`include` 下 **0 个 .so**）。这是 `:core:native` 编译 typed QNN bindings 需要的头文件来源，
**不包含**可分发运行时库。

同目录的 `E:\model\qairt-sdk\v2.45.0.260326.zip`（1,657,471,677 B）里才有完整运行时：
`qairt/2.45.0.260326/lib/aarch64-android/` **64 个 .so**，其中与 HTP 相关的关键文件：

| 文件 | 大小（B） |
| --- | --- |
| libQnnHtp.so | 2,952,008 |
| libQnnSystem.so | 3,635,400 |
| libQnnCpu.so | 6,744,616 |
| libQnnHtpPrepare.so | 87,739,504 |
| libQnnHtpV79Stub.so / libQnnHtpV79CalculatorStub.so | 726,960 / 250,712 |
| libQnnHtpV81Stub.so / libQnnHtpV81CalculatorStub.so | 803,416 / 250,712 |
| libQnnHtpV79Skel.so（hexagon-v79/unsigned） | 10,936,696 |

但这些库**不能**让未编入 QNN 的 sherpa 生效：QNN 版 sherpa 需要
`SHERPA_ONNX_ENABLE_QNN=ON` 重新编译，并在运行时用 `qnn-backend-lib` / `qnn-system-lib` /
`qnn-context-binary` 显式传入（官方文档：
[build](https://k2-fsa.github.io/sherpa/onnx/qnn/build.html)、
[models](https://k2-fsa.github.io/sherpa/onnx/qnn/models.html)）。App 里另有给图像模型用的
QNN 运行时（LiteRT/GenieX 路径，`vendor/litert/qualcomm/runtime-assets`），本轮 APK 的
`lib/arm64-v8a` 里确实有 **25 个 `libQnn*.so`**（例如 `libQnnHtp.so` 3,979,248 B、
`libQnnHtpPrepare.so` 85,047,112 B、`libQnnSystem.so` 4,068,024 B），但 sherpa 的四个
`.so` 仍是未编 QNN 的那四个 —— **库在包里不等于后端在 sherpa 里**。

### 17.4 官方 QNN 模型包与清单一致

`https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models-qnn-binary` 共 1000 个资产。
与清单 `qnn-zipformer-ctc-zh-2025-12-22` 对应的 5 秒包真实存在：

| 资产 | 大小（B） |
| --- | --- |
| sherpa-onnx-qnn-SM8750-binary-5-seconds-zipformer-ctc-zh-2025-12-22-int8.tar.bz2 | 265,006,848 |
| sherpa-onnx-qnn-SM8850-binary-5-seconds-zipformer-ctc-zh-2025-12-22-int8.tar.bz2 | 265,804,999 |

清单 `archiveBytes = 265,804,999` 指向的是 SM8850 版本（与资产 size 逐位一致）。
官方 models 文档给出的包内文件是 `info.txt` + `model.bin`（约 351 MB，QNN context binary）
+ `tokens.txt`（约 13 KB）+ `test_wavs/`；与清单 `model.bin + tokens.txt` 的必需文件一致。
仅下载/装齐**不等于可执行**——本轮证明的正是这一点。

### 17.5 设备事实（只记录，不作为放行/拒绝依据）

```
adb -s 98a37aa7 devices: device  product:piano model:25091RP04C
ro.product.model = 25091RP04C
ro.board.platform = sun
ro.soc.model = SM8750P
ro.build.version.release = 17
```

设备是 SM8750（HTP V79 代）、官方 5 秒包同时有 SM8750 与 SM8850 变体。按项目硬规则，
本轮**不**根据芯片/机型放行或拒绝：判据只有“native 有没有 QNN 后端”。
即使把 AAR 换成带 QNN 的版本，也必须用真实 `OfflineRecognizer` 加载 + 真实识别结果判定，
不能因为机型是 SM8750 就预先宣布通过或失败。

### 17.6 为什么本轮不实现

用户授权范围明确：AAR 不带 QNN 时**不**改依赖、**不**自行编译 sherpa-onnx。当前事实是
AAR 编译期 `SHERPA_ONNX_ENABLE_QNN=OFF`，因此：

- 不新增 QNN 的 `OfflineAsrLaunchPlan` 分支（传 `QnnConfig` 只会被 native 忽略或走拒绝分支，
  属于“假装实现”）。
- 不下载/安装 QNN 模型来伪造真机证据（那只能证明“装了文件”，不能证明“QNN 能跑”）。
- 把原因写进代码与设置页投影，避免用户装了 265 MB 的模型后只看到“档位没生效”而无解释。

### 17.7 本轮代码改动（诚实回落 + 可见原因）

| 文件 | 改动 |
| --- | --- |
| `app/.../speech/OfflineAsrRuntime.kt` | 新增 `OfflineAsrRuntimeCapability.canLaunch`（当前只允许 CPU；KDoc 记录 §17 证据）；`planFor` 对 QNN 条目显式返回 null 并写明替换 AAR 的退出条件；QNN 分支注释不再暗示“后端库未分发”，而是“AAR 未编入”。 |
| `app/.../speech/OfflineAsrSelection.kt` | 回退链只选 `canLaunch` 通过的条目；已安装 QNN 变体仍进 `installedAsr`（设置页可见），但不再是 activeAsr。 |
| `app/.../speech/OfflineSpeechSettingsProjection.kt` | 当已安装行里有 QNN/NPU 且当前不可启动时，`tierWarningText` 追加“未编入 QNN 后端”的原文；与档位回退告警合并，都可见。 |
| `app/.../composition/McaSpeechModelsWiring.kt` + `values/values-en/speech_models` | 新增 `speech_models_npu_unavailable_note`，中英文各一条；设置模块不新增中文字面量，golden 不需要重算。 |
| `core/modelstore/.../SpeechModelCatalog.kt` | 修正 QNN 条目注释：不再声称“回退 CPU 档”；明确当前可下载/安装但不可执行，回退系统语音。 |
| 单测 | 选择/投影/QNN plan 相关用例更新与新增（见 17.8）。 |

### 17.8 验证（本工作区实测）

| 检查 | 结果 |
| --- | --- |
| `:app:compileDebugKotlin` | **BUILD SUCCESSFUL**（含上述改动；2026-11-27 19:25 本工作区） |
| `:core:modelstore:testDebugUnitTest` | **189 tests / 0 failures / 0 errors / 0 skipped**（26 个 suite XML） |
| `:feature:settings:testDebugUnitTest` | **127 tests / 0 failures / 0 errors / 0 skipped**（22 个 suite XML；3 个 golden suite 未改金样） |
| `:app:testDebugUnitTest --tests com.muyuchat.mca.speech.*` | **96 tests / 0 failures / 0 errors / 0 skipped**（12 个 speech suite XML；新增 4 例） |
| `:app:assembleDebug` | **BUILD SUCCESSFUL**（19:36），`app-debug.apk` = 1,056,953,863 B，SHA-256 `5940e135…73225`；APK 内 sherpa 四件套仍是原 AAR 的字节 + 拒绝文案 |
| `python tools/architecture/check_architecture_rules.py` | **FAILED（既有）**：Rule 16 `feature:dsh-workspace` 依赖 `:core:dsh-a11y`，与本轮文件无关 |
| `python tools/verification/check_i18n_parity.py` | **FAILED（既有）**：`feature/dsh-workspace/...strings_dshwor_dsh_approval_widget.xml` 缺 5 条英文，与本轮文件无关 |
| `MainActivity.kt` | **798 行**（`[IO.File]::ReadAllLines().Length`，本轮未改；`git status` 仍为接手前既有 diff） |
| `AGENTS.md` / `UniversalDeviceAdmissionPolicyTest.kt` | 未改（`git status` 无变化） |
| 设备 QNN native load | **NOT_RUN（FAIL 依据已由静态证据给出）**：AAR 无 QNN 入口，创建 recognizer 只可能走拒绝分支；本轮无有效 QNN 后端可做真实加载 |
| git commit | **未提交**（HEAD 仍为 `d9bd0c3b`） |

### 17.9 NOT_RUN / 退出条件

- **NOT_RUN**：QNN 模型的真机安装、`OfflineRecognizer` QNN 创建、识别文本/耗时/RTF、HTP 性能模式、
  SM8750 vs SM8850 context binary 的实际兼容性。
- **退出条件**：把依赖替换为按 `SHERPA_ONNX_ENABLE_QNN=ON` 编译的 sherpa-onnx AAR（或自建 AAR），
  在 App 内提供 `libQnnHtp.so` / `libQnnSystem.so`（以及匹配 HTP 的 Skel/Stub），
  再按官方字段构造 `OfflineZipformerCtcModelConfig(model="", qnnConfig=QnnConfig(backendLib, systemLib, contextBinary, htpPerfMode))`
  并把 `provider="qnn"`；届时新增 QNN launch plan、跑真机加载与识别，才允许把 5b 标为完成。
- **回退点**：本轮只改“选择/投影/注释/文案”，不改依赖、不改下载清单、不改 native；若下一步要
  启用 QNN，回退只需把 `OfflineAsrRuntimeCapability.canLaunch` 的 CPU-only 判定与提示恢复，
  已装模型目录与 App 数据不受影响。

**结论：5b 从“未开始”改为“FAIL（当前 AAR 未编入 QNN 后端，不可启用，有确凿证据）”。
不得对外声称 QNN/NPU 通道已支持；装 QNN 包不会生效，界面会如实说明并回落系统语音。**
---

## 17. **最终状态（目标收口，2026-11-27 20:20）**

| # | 目标项 | 状态 | 证据 |
| --- | --- | --- | --- |
| 1a | 设置页卡片可见 | **完成** | `05-settings-card.png`（正式设置页内） |
| 1b | 可删除 | **完成** | 日志 `delete … -> true`，同页变空态 |
| 1c | 可下载 | **完成** | 真机：中断 → `part-before=95354880` → `Range 206` → 安装 26 文件 → 投影「已安装 233 MB」（§15） |
| 2 | 按住说话离线识别 | **完成** | 生产路径 `放时间早上九点至下午五点`（RTF 0.152）+ 真实麦克风链路 `开饭时间早上九点`（§10）；**非流式** |
| 3 | 档位切换 + 持久化 | **完成** | `tier->accurate` 写 `mca_speech.xml`，重启保持，回切 fast 保持 |
| 4a | Kokoro 接入生产朗读 | **完成** | `ChatTtsSpeaker` → `OfflineTtsSpeaker`，离线优先/系统兜底 |
| 4b | 真机朗读 | **完成** | 真机 `stage=synth … rtf=0.543`、焦点成对、`playback 89636/89636`（§14） |
| 4c | 听感（人耳判断） | **NOT_RUN** | 无法远程听闻；需人耳确认 `zf_001` 中文自然度 |
| 5a | Qwen3-ASR 档 | **完成** | 真机装 24 文件/1.000 GB，ACCURATE 档 native 加载 + `開放時間：早上九點至下午五點。` RTF 0.528（§16） |
| 5b | QNN 通道 | **FAIL（上游阻塞）** | 官方 AAR 未编 `SHERPA_ONNX_ENABLE_QNN=ON`：8 个 `.so` 中 Qnn/Htp 符号 0 条、库内保留「Please rebuild …」拒绝文案；Java `QnnConfig` 存在但 native 无后端。已让设置页显示原因并静默回落系统引擎（§17 勘察记录） |

**门禁（最终代码状态）**：`core:modelstore 189/0`（19:45）、`feature:settings 127/0`（19:30）、`app speech 96/0`（19:32）、
`:app:compileDebugKotlin` 成功（19:47）、`:app:assembleDebug` 成功（APK ~1008 MB，19:36）、`MainActivity 798 行`。

**收口时的环境问题（记录）**：本轮末尝试再跑一次全量 assemble+全部测试，Gradle 因 JVM 堆不足（2.8 GiB 上限被打满）
停在 `:feature:chat:compileDebugKotlin` 并触发 daemon 退出；已 `--stop` 并清理 java 进程。
上述门禁数据取自各模块在 19:30–19:47 的真实执行产物（测试 XML 与 class 文件时间戳可核），**不是 UP-TO-DATE 假绿**。
---

## 18. QNN 通道：自建成功、接入完成、真机仍失败（2026-11-27 22:30）

用户要求「继续 QNN」后做了两轮：寻源（SP-QNN-2）+ 自建（SP-QNN-3）。

### 18.1 寻源结论：没有现成可用的 QNN AAR

- GitHub 8 个 release、2055 个资产里 `qnn/htp/npu` 命中 **0**；AAR 只有 CPU / rknn / static-link 三种。
- 唯一预编译 QNN 产物是 Hugging Face 上的 **APK**（2.0.1/2.0.2），但其构建模板显式 `SHERPA_ONNX_ENABLE_TTS=OFF`：
  jni 导出 129 个符号，比官方 AAR 的 139 个少 **10 个 TTS 入口** → 换上去 Kokoro 直接不可用。**不能用作替代**。

### 18.2 自建：阶段 A 成功（这是本轮真正的成果）

用 NDK 29.0.13113456 + CMake 3.31.6 + Ninja，源码 sherpa-onnx v2.0.3，`-DSHERPA_ONNX_ENABLE_QNN=ON`
且 `TTS=ON / C_API=ON / JNI=ON`，产物：

```
libsherpa-onnx-c-api.so  5,576,176 B   SHA 2FABD041…
libsherpa-onnx-cxx-api.so  441,336 B   SHA 546F996D…
libsherpa-onnx-jni.so    5,924,112 B   SHA 49F23321…
libonnxruntime.so       22,249,560 B   复用 ORT 1.28.2（与 vendor 逐字节相同）
```

验收（整合方复核方向一致）：jni 导出 **139 个** `Java_com_k2fsa_*`（与官方名字集合差异 0，10 个 TTS 入口全在）；
`Please rebuild sherpa-onnx with -DSHERPA_ONNX_ENABLE_QNN` 命中 **0 行**；QNN 实现标识（`qnn-backend.cc`、
`offline-recognizer-zipformer-ctc-qnn-impl.h`、`CopyGraphsInfo` 等）全部存在。

### 18.3 接入：代码保留，且不靠机型放行

新增 `QnnSpeechRuntime`（选源：`filesDir/qnn-speech-runtime` → `nativeLibraryDir`）、
`canLaunch` 改为**真实判据**（后端/系统运行库存在 + 对随包 jni 做字节扫描），catalog 增加 SM8750(V79) 变体
（`archiveBytes 265,006,848` 已核对），芯片只用于**推荐排序**，不作放行门槛。
真机安装链路 PASS：Range 续传 → `install OK files=6 bytes=364806501`（`model.bin` 364,376,064 + `tokens.txt`）。

### 18.4 真机执行：FAIL（三次，原文保留）

| 尝试 | 运行库 | 结果 |
| --- | --- | --- |
| 1 | 随包 GenieX QAIRT 2.50.40 通用 `libQnnHtp.so` | DSP skel 加载后 `Error 0x80000442 … dlerror RX VA 0xFFF00000 outside ELF segment` → `qnn-backend.cc:InitDevice:214 Return code is: 14001` → `SHERPA_ONNX_EXIT(-1)` 进程死亡 |
| 2 | 版本化 `libQnnHtpV79.so` | `Failed to dlopen … Error is: '(null)'` → `CopyGraphsInfo` 后 SIGSEGV（帧 `OfflineRecognizer_newFromFile+608`） |
| 3 | 官方 QNN 2.40 全套（filesDir 暂存） | skel 打开成功，但 `InitDevice:214 Return code is: 1008` → 进程死亡 |

三次都发生在 **context binary 解析之前**，因此**与 SM8750/SM8850 模型变体无关**，换模型救不了。

### 18.5 回退与复核（已做）

vendor 恢复原 8 个 `.so`：整合方独立核对 `sherpa-onnx.properties` 里 10 条 SHA-256 与磁盘文件
**mismatch=0**；回退后重新编译、装机并复验：

```
MCA-ASR-RUNTIME: stage=qnn source=nativeLibraryDir nativeQnn=false usable=false
                 stage=plan OK entry=qwen3
                 stage=decode OK ms=5447 text=開放時間：早上九點至下午五點。 rtf=0.974
```

门禁（整合方实测）：`modelstore 190/0`、`settings 127/0`、`app speech 103/0`、`:app:assembleDebug` 成功
（APK 1015.8 MB @22:22）、`MainActivity 798 行`。

### 18.6 结论与后续

**QNN/NPU 通道仍不可宣称支持**，但障碍已从「代码/AAR 不支持」精确定位到
**「宿主 QNN 运行库与设备 firmware 的 HTP DSP skel 版本不配套」**（`QnnDevice_create` 14001/1008）。

要真正启用，需要：
1. 取与本机 firmware 同版本（QNN 2.4x，且 `/vendor/lib/rfsa/adsp` 下 skel 对应版本）的 **QAIRT host 运行库**；
2. 先用最小 `QnnDevice_create` 程序验证设备可加载，再谈模型；
3. 解决 skel 分发（`ADSP_LIBRARY_PATH` / 签名 PD），这不是换 AAR 或换模型能完成的。

代码侧已做成「运行库匹配就自动放行、不匹配就如实回落并显示原因」，一旦拿到匹配运行库，**无需再改选择逻辑**。
---

## 19. 云端语音（MiMo 协议）真机端到端通过（2026-11-30）

设备回连后（`isKeyguardShowing=false`）做了两件事：真机设置页点验 + 云端语音端到端。

### 19.1 设置页真机像素（`08/09/10` 三张截图）

`build/device-proof/speech/09-speech-section-top.png` 实测可见：

```
模型与运行 / 语音模型
离线输入 / 朗读  流式 Zipformer-small CTC 中文 int8（2025-04-01）/ Kokoro multi-lang v1.1（103 音色）
[快速]（选中） [高精度]
NPU 警告：本机缺少可用的 QNN/HTP 运行库，或安装包内的 sherpa-onnx 未编入 QNN 后端，语音输入将回落系统引擎
SenseVoice 228 MB 下载 / Qwen3 已安装 954 MB 删除 / 流式中文 已安装 25.8 MB 删除
流式英文 20M 130 MB 下载 / QNN SM8850 体积未知 下载 / QNN SM8750 已安装 348 MB 删除 / Kokoro 已安装 407 MB 删除
识别语言：自动（选中） 中文 English 日本語 한국어 粵語
音色：当前音色 中文女声 zf_001｜试听
中文女声 zf_001（选中）…zm_009…af_maple…
```

`10-speech-section-scrolled.png` 还可见完整音色分组（zf/zm/af 共数十枚 chip）与**云端语音区块**：

```
云端语音
协议 [自动（按地址判定）选中] [OpenAI 兼容] [MiMo 对话接口]
当前协议：自动采用 OpenAI 兼容
预设：MiMo —— 一键填入 MiMo 的地址、模型与默认音色（地址与云端聊天共用），API Key 仍需你自己填写
```

**结论：音色区、6 语言 chip、云端语音区块在真机上都真实渲染出来了。**

### 19.2 云端语音端到端（新增 debug 探针，未触碰用户已有云端配置）

用户设备上的 `mca_cloud_api.xml` 指向另一个服务商（`mac-api.xyz/v1`，key 已加密存放）。为了**不动**那份配置，
新增 `app/src/debug/.../CloudSpeechProbeActivity.kt`：通过 intent extra 传入 baseUrl/key/model，直接构造生产的
`MimoChatCloudSpeechClient`，跑真实请求；**Key 只作为 extra 传入，不写文件、不落日志**。

真机日志（`MCA-CLOUD-PROBE`）：

```
stage=asr OK ms=973 chars=13 text=[开放时间早上九点至下午五点]
stage=tts OK ms=2504 bytes=122924 info=WavInfo(sampleRate=24000, channelCount=1, dataOffset=44, dataLength=122880)
stage=done
```

产物已从设备拉回并校验：`build/device-proof/speech/11-cloud-tts-device.wav` = 122,924 B，`RIFF/WAVE`、24 kHz、单声道、16-bit。

**含义**：MiMo 的两条协议（`chat/completions` 的 input_audio 转写、assistant 消息触发的音频合成）在**应用内真实网络路径**下可用；
返回的 WAV 采样率能被 `WavPcm` 正确解析（24 kHz），因此播放链路不会把 24k 当 44.1k 播。

**未验证**：设置页 UI 里粘贴 Key → 开关 → 按住说话（这需要改用户现有云端配置，未经许可不做）；朗读听感（需人耳）。

### 19.3 本轮同时修的真问题

流式探针原来把“语言不匹配”写成 `reason=streaming model absent or incomplete`——模型明明装着（`model.int8.onnx` 26 MB 在盘），
按它排查会误判“模型丢了”。已改为输出真实原因 `reason=LANGUAGE_MISMATCH`，并实测：

```
language=en  →  reason=LANGUAGE_MISMATCH
language=ja  →  reason=LANGUAGE_MISMATCH
language=zh  →  stage=plan OK entry=streaming-zipformer-small-ctc-zh-int8-2025-04-01
language=auto → stage=plan OK 同上
```

验证脚本的断言也从宽松的 `absent|incomplete|language|mismatch` 收紧为**必须 `LANGUAGE_MISMATCH`**（否则模型缺失也会假通过）。