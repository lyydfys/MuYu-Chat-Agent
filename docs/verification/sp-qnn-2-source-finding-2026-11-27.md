# SP-QNN-2：QNN 版 sherpa-onnx 寻源结论与自建评估（2026-11-27）

> 任务代号：SP-QNN-2。本轮只做两件事：①通过 GitHub API / 官方文档找“现成可用的
> QNN 版 Android AAR 或等价产物”；②若不存在，评估自建 AAR 是否可控。**按任务指令
> “先给评估，不要直接开工”，本轮未编译 sherpa-onnx，也未替换 `vendor/sherpa-onnx`。**
>
> 结论先行：**不存在可直接替换的 QNN 版 AAR**。官方只有预编译 **QNN APK**（ASR 专用，
> `SHERPA_ONNX_ENABLE_TTS=OFF`），其 `libsherpa-onnx-jni.so` 缺少全部 10 个 TTS JNI
> 入口，替换即导致 Kokoro 朗读回归，故**不是可用的等价产物**。自建 AAR 技术上可行
> （材料已全部可获取），但工作量约 1.5–2 小时以上并附带 4 个必须先决的运行时风险，
> 超出单轮预算，本轮记 **BLOCKED**。

## 1. 证据来源与检查范围

| 检查 | 范围 | 结果 |
| --- | --- | --- |
| GitHub Releases（API `releases/tags/<tag>`，逐个读 `assets[].name/size`） | `v2.0.0`（293 资产）、`v2.0.1`（295）、`v2.0.2`（233）、`v2.0.3`（290）、`v1.13.8`（288）、`v1.13.5`（283）、`v1.13.0`（274）、`v1.12.20`（89） | `qnn\|htp\|npu` 匹配 **0 条**；逐项核对 AAR 名称的部分版本（v2.0.2/v2.0.3/v1.13.0/v1.12.20）均只有 3 种：`*.aar`（CPU）、`*-rknn.aar`、`*static-link-onnxruntime.aar` |
| 官方文档 [build.html](https://k2-fsa.github.io/sherpa/onnx/qnn/build.html) | QNN 构建页 | 只说明“自己 `export SHERPA_ONNX_ENABLE_QNN=ON` 后 `./build-android-arm64-v8a.sh`”，未发布预编译 AAR |
| 官方文档 [build-android-demo.html](https://k2-fsa.github.io/sherpa/onnx/qnn/build-android-demo.html) | QNN Android 示例页 | 只提供“Pre-built APKs”（**APK，不是 AAR**）；jniLibs 由用户自行拷贝 QNN SDK 库 |
| 官方文档 [apk-qnn-simulate-streaming-asr.html](https://k2-fsa.github.io/sherpa/onnx/android/apk-qnn-simulate-streaming-asr.html) | APK 索引页 | 预编译 QNN APK 全部托管在 Hugging Face（`csukuangfj2/sherpa-onnx-apk` / `csukuangfj/sherpa-onnx-apk`），最新目录为 **2.0.2** |
| Maven Central `sherpa-onnx` 检索 | 全站 | 仅社区第三方 `com.bihe0832.android:lib-sherpa-onnx`（非官方，未采用）；无官方 QNN AAR |
| 官方 QNN 依赖包（release `asr-models-qnn`） | 资产枚举 | `qnn-include-2.40.0.251030.tar.bz2` **393,044 B**；`qnn-libs-2.40.0.251030.tar.bz2` **51,539,798 B**（官方给 QNN 源码构建配套的头文件/运行时） |

## 2. 官方预编译 QNN APK 实测（证明“不完全等价”）

下载了最小的中文 5 秒 zipformer 包做内容核验（宿主机下载，未安装到真机）：

- 资产：`sherpa-onnx-2.0.2-qnn-arm64-v8a-simulated_streaming_asr-zh-5-seconds-zipformer_ctc_2025_07_03_int8.apk`
- URL：`https://huggingface.co/csukuangfj2/sherpa-onnx-apk/resolve/main/qnn-vad-asr-simulated-streaming/2.0.2/sherpa-onnx-2.0.2-qnn-arm64-v8a-simulated_streaming_asr-zh-5-seconds-zipformer_ctc_2025_07_03_int8.apk`
- 体积 **113,465,126 B**，SHA-256 `6281116DBF24DE5367C6A32937C4E4EAEAF87FD67457C23EC54B4DFDEAFABDCE`

包内 `lib/arm64-v8a`（18 个 `.so`，无 `libsherpa-onnx-c-api.so` / `libsherpa-onnx-cxx-api.so`）：

| 文件 | 大小（B） | 说明 |
| --- | --- | --- |
| `libsherpa-onnx-jni.so` | 4,968,064 | QNN 版，但 **TTS 被裁掉**（见下） |
| `libonnxruntime.so` | 22,249,560 | SHA-256 与 vendor 的 arm64 `libonnxruntime.so` **逐字节相同**（`33847AD4…2DA1`） |
| `libQnnHtp.so` | 2,516,048 | 官方 QNN 2.40.0 运行时 |
| `libQnnHtpPrepare.so` | 74,225,392 | 仅离线准备 context 用，推理不需要 |
| `libQnnSystem.so` | 2,590,072 | |
| `libQnnHtpV68…V81 *Stub/*Skel.so` | 569,312–10,561,352 | 6 组 Stub/Skel，V79 对应 SM8750 |

`assets/` 里另有 5 秒 QNN 模型 `libmodel.so`（103,937,496 B）+ `tokens.txt`（13,366 B）。

**关键判定（符号级）：**

- APK 的 `libsherpa-onnx-jni.so` 导出 `Java_com_k2fsa_sherpa_onnx_*` 共 **129** 个；
  vendor 2.0.3 的 jni 导出 **139** 个。差集**恰好 10 个，全部是 TTS**：
  `OfflineTts_newFromFile/newFromAsset/delete/generateImpl/generateWithCallbackImpl/`
  `generateWithConfigImpl/getSampleRate/getNumSpeakers/getLang` 与 `GeneratedAudio_saveImpl`。
  原因可溯源：官方 APK 构建模板 `scripts/apk/build-apk-qnn-vad-asr-simulate-streaming.sh.in`
  与 `scripts/apk/build-apk-qnn-asr.sh.in` 均显式 `export SHERPA_ONNX_ENABLE_TTS=OFF`
  （`qnn-asr` 与 `qnn-vad-asr-simulated-streaming` 两个 HF 目录最新版本都只到 2.0.2，构建口径相同）。
- 其余 129 个符号与 vendor 完全一致（无新增、无缺失），说明 **QNN ASR 的 JNI 面与 2.0.3 兼容**。
- QNN 后端确实编入（非“许可证文案”）：`llvm-strings` 可见
  `CopyGraphsInfo`、`offline-zipformer-ctc-model-qnn.cc`、`offline-recognizer-*-qnn-impl.h`；
  导出符号层面 `Qnn|Htp` = 0（实现为内部符号，符合 sherpa 的封装方式）。
- 交叉证据：**2.0.2 AAR 的 `classes.jar` 与 vendor 2.0.3 的 `classes.jar` SHA-256 完全相同**
  （`44B37E25CA29E3F0C22FE855F8037B17192F22F2A8CE91358215F87C87353BFC`），
  即 2.0.2 → 2.0.3 的 Java/Kotlin API 未变。若存在“TTS 未裁”的 QNN 原生库，
  版本可以对齐；但官方预编译产物没有这种库。

**结论：该 APK 不能作为 vendor 替换物。** 替换 arm64 `libsherpa-onnx-jni.so` 会让
Kokoro 朗读在真机直接 `UnsatisfiedLinkError`（任务硬约束要求 SenseVoice/Kokoro/Qwen3 不回归）；
且它只覆盖 arm64-v8a，不含 x86_64，也没有 c-api/cxx。

## 3. 自建 AAR 的可行性评估（未开工）

### 3.1 材料可得性（全部可获取，且都不必动用 1.65 GB QAIRT 全量包）

| 材料 | 获取方式 | 体积 |
| --- | --- | --- |
| sherpa-onnx 源码（v2.0.3） | `git clone --depth 1 --branch v2.0.3`（GitHub API `size`=19,687 KB；仓库无 submodule，`.gitmodules` 404） | 预计 30–40 MB |
| ONNX Runtime Android 预编译 | `onnxruntime-android-1.28.2.zip`（`csukuangfj/onnxruntime-libs` v1.28.2） | 33,765,715 B |
| QNN 头文件（与 sherpa 2.0.x 同时代） | `qnn-include-2.40.0.251030.tar.bz2`（release `asr-models-qnn`） | 393,044 B |
| QNN 运行时库 | `qnn-libs-2.40.0.251030.tar.bz2`（同上）；或本机 QAIRT 2.45 的 `lib/aarch64-android` | 51,539,798 B（tar；实测 15 个文件，`libQnnHtp/HtpPrepare/System` + 6 组 Stub/Skel，与 APK 内同名库大小逐字节一致） |
| QNN 模型 | catalog 指向 SM8850 5s（265,804,999 B）；**真机 SM8750 需 SM8750 5s 变体（265,006,848 B）** | 253–265 MB（解包 `model.bin` 约 351 MB + `tokens.txt` 13 KB） |

- QNN 构建只要求 `QNN_SDK_ROOT/include/QNN/QnnInterface.h`（`CMakeLists.txt` 只做该存在性校验，
  **不链接 QNN 库**，QNN 后端是运行时 `dlopen`）。本机
  `E:\model\qairt-sdk\qairt\2.45.0.260326\include\QNN\QnnInterface.h` 存在，因此 1.65 GB 的
  QAIRT zip **不必整包解压**；如用官方 2.40 配套 tar 也只需 52 MB。
- `libonnxruntime.so` 在 2.0.2/2.0.3、vendor、QNN APK 三处 SHA-256 完全相同，**可直接复用
  vendor 现有文件**，ORT 预编译包实际只为拿 `headers/`。

### 3.2 工具链与构建参数（NDK 29 / CMake）

- NDK：`D:\model\android-sdk\ndk\29.0.13113456`（与上游 CI 使用 `ANDROID_NDK_LATEST_HOME` 的策略一致）。
- CMake：`C:\Program Files\CMake\bin\cmake.exe` 是 4.4.3（对老 CMakeLists 有兼容风险，**不应使用**）；
  `E:\model\android-sdk\cmake\3.22.1\bin\cmake.exe`、`...\3.31.6\bin\cmake.exe` 可用。
- Ninja：`D:\Python\CPython\Python312\Scripts\ninja.exe` 可用；`make/wget/unzip/bash(Git-Bash)` 在
  PATH 中缺失（`bash` 只解析到 WSL），因此**不建议直接跑上游 `.sh`**，应写等价的 PowerShell/CMake
  调用（`-G Ninja`）。
- 上游 AAR 的构建事实（`.github/workflows/android.yaml`）：`SHERPA_ONNX_ENABLE_C_API=ON` +
  `./build-android-arm64-v8a.sh`；AAR 只装 `libsherpa-onnx-jni/c-api/cxx-api + libonnxruntime`。
  本任务需在 `build-android-arm64-v8a.sh` 的参数上追加：
  `SHERPA_ONNX_ENABLE_QNN=ON`、保持 `SHERPA_ONNX_ENABLE_TTS=ON`（默认）、
  `SHERPA_ONNX_ENABLE_JNI=ON`、`BUILD_SHARED_LIBS=ON`、`SHERPA_ONNXRUNTIME_LIB_DIR/INCLUDE_DIR`
  指向 ORT 解包目录；`CMAKE_BUILD_TYPE=Release`、`ANDROID_ABI=arm64-v8a`、
  `ANDROID_PLATFORM=android-21`、`SHERPA_ONNX_ENABLE_BINARY/TESTS/CHECK/PORTAUDIO/PYTHON=OFF`、
  `SHERPA_ONNX_LINK_LIBSTDCPP_STATICALLY=OFF`、`SHERPA_ONNX_ENABLE_SPEAKER_DIARIZATION=ON`。
- 产物：`libsherpa-onnx-jni.so`（含 QNN）、`libsherpa-onnx-c-api.so`、`libsherpa-onnx-cxx-api.so`；
  `libonnxruntime.so` 复用 vendor 现有字节。vendor 目录即“解包后的 AAR”（classes.jar + jni 目录），
  不需要再跑 `android/SherpaOnnxAar` 的 Gradle 包装；若要求 AAR 文件留存，可用其 `AndroidManifest`
  + 上述文件手工 zip 并记录 SHA-256。

### 3.3 需要从 QNN SDK 取出的 `.so`（真机最小集，官方 2.40 数值）

| 文件 | 大小（B） | 用途 |
| --- | --- | --- |
| `libQnnHtp.so` | 2,516,048 | HTP 后端（`QnnConfig.backendLib`） |
| `libQnnSystem.so` | 2,590,072 | 系统侧（`QnnConfig.systemLib`） |
| `libQnnHtpV79Stub.so` | 575,384 | SM8750（V79）Stub |
| `libQnnHtpV79Skel.so` | 10,057,636 | SM8750（V79）Skel |
| 合计 | **15,739,140** | 推理所需；`libQnnHtpPrepare.so`（74 MB）只在离线 prepare 时需要，不必打包 |

注：App 现成已有 LiteRT/GenieX 的 V79 运行时（`vendor/litert/qualcomm/runtime-assets/v79/arm64-v8a/`：
`libQnnHtp.so` 3,664,480、`libQnnSystem.so` 3,931,536、`libQnnHtpV79Stub.so` 747,896、
`libQnnHtpV79Skel.so` 11,491,912，运行时 staged 到 app 私有目录）。若版本兼容，可直接复用，
**但必须与 2.40 或 2.45 其中一套保持一致**，混用可能 `QnnInterface_getProviders` 失败。
另：`packaging.jniLibs` 目前已有 GenieX 的 `libQnn*.so`，向 vendor 加同名 QNN 库会触发
duplicate SONAME，需要 `pickFirst` 或走 asset 暂存（后者更干净）。

### 3.4 磁盘与时间估算（一切临时目录放 E:）

- 下载：源码 ~30–40 MB + ORT 33.8 MB + QNN include 0.4 MB + QNN libs 51.5 MB ≈ **85 MB**
  （模型 253–265 MB 另计）。
- 构建目录（arm64 Release，TTS+JNI+C_API，QNN 开）：预计 **2–4 GB**；install 产物约 40–60 MB。
- 设备端：QNN `model.bin` 约 351 MB + tokens；设备 `/data` 现有 56 GB 空闲（df 实测）。
- E: 当前 53.8 GB 空闲，放得下；C: 0.23 GB / D: 3.5 GB 空闲，**不得**放重型临时目录。
  Gradle 缓存位于 `D:\gradle-home`（D: 3.5 GB，assemble 1 GB+ APK 时需盯防）。
- 时间：native 构建 10–25 min（16 逻辑核，`-j4`，Windows 上 CMake+Ninja 未知数）+ vendor 替换/校验 10 min +
  两次 Gradle 门禁（compile+assemble ≈15–25 min；4 个测试组 ≈10–20 min）+ 真机（装 1.05 GB APK、
  推 351 MB model、跑识别/朗读）15–30 min + 模型下载 2–6 min ≈ **1.2–2 h，且不含失败重试**。
  远超单轮预算。

### 3.5 必须先决的风险（自建也绕不开）

1. **模型变体不匹配**：catalog `qnn-zipformer-ctc-zh-2025-12-22` 固定指向 **SM8850**（HTP V81）
   5 秒包，而真机 SM8750 是 **V79**；用 V81 context binary 在 V79 上大概率 prepare/execute 失败。
   要么改 catalog 指向 SM8750（对所有设备一刀切，且不满足“按芯片放行/拒绝”的边界），要么在运行时按
   HTP 架构选变体并保留 CPU 回落——这是**产品数据决策**，不是本轮能顺手改的。
2. **QNN 版本匹配**：QNN 2.40.0.251030（官方 sherpa 配套）与 QNN 2.45.0.260326（本机/App 内
   sprint 版本）不能混用；模型导出版本（2025-12-22）若晚于运行时 2.40 可能加载失败。较稳的组合是
   官方 2.40 全套（include+libs），或 2.45 全套；后者需要验证与 device firmware/HTP 的兼容。
3. **NDK 29 + CMake 版本**：上游 CI 用“latest NDK”，但不是 NDK 29 已验；本地 CMake 4.4.3 过新，
   必须显式 3.22.1/3.31.6 + Ninja；Windows 下不能直接跑上游 bash（`make/wget/unzip` 缺失）。
4. **功能回归面**：必须同时验证 SenseVoice（CPU）、Qwen3-ASR（3 onnx）、Kokoro TTS（jni TTS 面）
   与 QNN 新路径；`OfflineAsrRuntimeCapability.canLaunch`、`OfflineAsrSelection`、
   `OfflineSpeechSettingsProjection`、catalog 注释/文案和 settings golden 都要同步，且 QNN 失败必须
   如实回落，不能用机型判断“放行”。

## 4. 本轮判定

- **是否有现成 QNN AAR**：没有（官方 release 所有已查版本的资产枚举 `qnn` 命中 0；官方文档只教自建）。
- **是否有可用等价产物**：没有。官方预编译 QNN APK 是 ASR-only（TTS=OFF），符号面缺 10 个 TTS 入口，
  替换即回归 Kokoro；且 arm64-only、无 c-api/cxx，不是 AAR 等价物。
- **是否替换 vendor**：**否**（`vendor/sherpa-onnx` 未改，SHA-256 全部保持原值）。
- **自建评估**：技术可行、材料齐备，但本单轮预算不足，且存在模型变体（SM8850↔SM8750）与 QNN 版本
  两个先决产品决策；按任务规则记 **BLOCKED**，建议拆独立任务（SP-QNN-3）。

### 建议的下一步（择一）

1. **独立自建任务（推荐，需单独授权）**：按 §3.2 构建 QNN+JNI+C_API+TTS 的 arm64 库，替换 vendor
   后跑完整门禁；先用 *2025-07-03*（与官方 2.40 配套）模型做真机 QNN 识别，再决定 2025-12-22 变体策略。
2. **先做设备能力验证（低成本）**：直接在真机侧载官方 QNN APK（独立包名，113 MB），手工跑一次
   5s zipformer 识别，先证明 SM8750+HTP+V79 的 QNN 路径在设备上可用，再决定是否自建。
3. **文档/清单策略任务**：先解决 catalog 对 SM8850/SM8750 变体的建模（运行时选择 + CPU 回落），
   避免自建完成后仍装不上匹配 binary。

## 5. 环境与回退

- 磁盘（本轮前后，`Get-PSDrive`）：C: 0.171 → 0.234 GB 空闲；D: 3.494 → 3.500 GB；E: 54.155 → 53.736 GB。
  E: 的约 0.42 GB 减少包含本轮下载/解包的 ~0.40 GB（APK 113,465,126 B、2.0.2 AAR 52,321,252 B、
  QNN include/libs tar 51,932,842 B、解包 libs/classes 约 145 MB）；C:/D: 的微增来自并行任务，非本轮写入。
- 设备：未安装/未卸载、未改档位；`run-as` 读到 `mca_speech.xml` 中 `speech_asr_tier=fast`，符合收尾要求；
  `adb reverse --list` 为空，无需 `--remove-all`；未启动本地 HTTP 服务。
- 回退点：本轮**无生产代码/vendor 变更**，回退无需操作；证据文件在 `build/sp-qnn/` 与本文。
- 未运行（NOT_RUN，原因：本轮无生产变更且任务指令要求先评估不开工；并行任务占用构建锁）：
  `:app:compileDebugKotlin`、`:app:assembleDebug`、`:core:modelstore:testDebugUnitTest`、
  `:feature:settings:testDebugUnitTest`、`:app:testDebugUnitTest --tests com.muyuchat.mca.speech.*`；
  真机 QNN 加载/识别；Kokoro 朗读回归；Qwen3-ASR 回归。
- `MainActivity.kt`：本轮未改；当前 **798 行**（`[IO.File]::ReadAllLines().Length` 实测；
  `git status` 的 `M` 为并行任务既有差异，非本轮；上限 800）。
