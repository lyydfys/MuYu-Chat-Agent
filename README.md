# MCA · MuYu Chat Agent

Android 上的本地 AI 工作台。下载模型后，可以离线聊天、编写代码、预览 HTML 和 SVG，也可以通过本地 API 让其他客户端使用手机上的模型。

[下载 Android ARM64 正式版](https://github.com/lyydfys/MuYu-Chat-Agent/releases/latest) · [中文文档](docs/README.md) · [What's new](docs/releases/v0.8.0.md) · [Apache-2.0](LICENSE)

MCA runs local models on Android and connects to optional cloud providers. Bring your own model or choose a package in the model hub. Model weights and provider credentials are separate from the installer.

## Quick start

1. Install the signed ARM64 APK on Android 8.0 or later. For upgrades, install over the existing release. Uninstalling can remove private data.
2. Open **模型管理 → 推荐**. Choose a small text model for a first run. Check download size, free storage and memory separately. Existing files can be imported from **本地**.
3. Load the model and wait for **已就绪**. Ask a short question. For offline use, keep the local model selected and disable web search and network tools.
4. To use a second client, enable **本地 API → 本机调用** and run the chat self-test. Keep LAN access off unless you need it on a trusted network.

## Choose a workflow

| Goal | Start here |
|---|---|
| Everyday chat and vision | [Packages, projectors and cloud protocols](docs/MODEL_COMPATIBILITY.md) |
| Run Qwen4, MiniCPM5 or Nanbeige locally | [Model choices and memory trade-offs](docs/MODEL_OPTIMIZATION.md) |
| Understand GPU, HTP and draft decoding | [Inference](docs/INFERENCE_ENGINE.md) · [Benchmarks](docs/BENCHMARKS.md) |
| Use tools with fewer prompts | [Agent approvals](docs/AGENT_GUIDE.md) |
| Configure search or providers | [Search](docs/WEB_SEARCH.md) · [Cloud APIs](docs/CLOUD_API.md) |
| Fix a load, temperature or update problem | [Troubleshooting](docs/TROUBLESHOOTING.md) |
| Work on the app | [Architecture](docs/ARCHITECTURE.md) · [Build](docs/BUILD.md) · [Contribute](CONTRIBUTING.md) |

## Release notes

[v0.8.0](docs/releases/v0.8.0.md) brings a new browser chat interface, separate model settings, improved Agent controls and image editing, and DeepSeek Harness 0.4.0-rc.1.

[v0.7.0](docs/releases/v0.7.0.md) adds MiniCPM5 acceleration defaults, live Agent controls and cloud video workflows, and fixes model loading and local image generation. [v0.6.1](docs/releases/v0.6.1.md) improves startup during model verification, adds Nanbeige Q4_K_M with DFlash2, and fixes memory and temperature reporting. [v0.6.0](docs/releases/v0.6.0.md) covers the larger inference, Agent and media update. See the [release archive](docs/releases/) for older versions.

## Screenshots

Device screenshots from earlier builds. Labels and layout may differ in the current release.

| Chat | Workspace | Images | Model recommendations |
|---|---|---|---|
| ![Chat screen](docs/assets/screenshots/01-home.png) | ![Workspace navigation](docs/assets/screenshots/02-workspace-nav.png) | ![Image generation screen](docs/assets/screenshots/03-images.png) | ![Model recommendations](docs/assets/screenshots/04-model-management.png) |

<details>
<summary>View more screenshots</summary>

| Settings | Cloud engines | Local engines | Model market |
|---|---|---|---|
| ![Settings screen](docs/assets/screenshots/05-settings.png) | ![Cloud model engines](docs/assets/screenshots/06-model-cloud.png) | ![Local model engines](docs/assets/screenshots/07-model-local.png) | ![Model market](docs/assets/screenshots/08-model-market.png) |

| Model picker | Local API |
|---|---|
| ![Model picker](docs/assets/screenshots/09-model-picker.png) | ![Local API redacted](docs/assets/screenshots/10-local-api.png) |

The Local API screenshot is redacted before publishing.

</details>

![MCA demo walkthrough](docs/assets/demo/mca-demo.gif)

The lightweight GIF above is generated from real-device screenshots. A higher
quality MP4 is available at [docs/assets/demo/mca-demo.mp4](docs/assets/demo/mca-demo.mp4).

## Features

- **Chat** supports streaming, role cards, per-model generation settings and optional image input. Local packages use GGUF/llama.cpp, MNN, LiteRT-LM or GenieX. Vision requires matching assets and a runtime that accepts images.
- **Model management** supports local files, ModelScope packages, resumable downloads and integrity checks. A recommendation describes the intended runtime. Check execution diagnostics to see which accelerator ran.
- **Agent and DSH** offer tool calls and workspace operations. Release builds install DSH on demand. Open DSH to download a signed component or import a local .mcadsh file. The floating menu provides component updates and repair. Review permissions before granting network, file or device access.
- **Images and video** include cloud image generation and experimental local bundles, including Wan workflows. Text model compatibility does not establish image or video support.
- **Local API** serves authenticated JSON and SSE. **Cloud chat and search** send selected content to configured services. Review [permissions](docs/PERMISSIONS.md) and [privacy](PRIVACY.md) first.

## Install

Use the [stable release](https://github.com/lyydfys/MuYu-Chat-Agent/releases/latest). Download the APK and its matching SHA-256 file from the same version. See [verification and upgrade steps](docs/TROUBLESHOOTING.md).

## Community and Feedback / 社区与反馈

欢迎加入 **MCA 交流群**，获取使用教程、模型配置建议，交流本地推理体验，并参与不同设备的真机测试。

- QQ 群号：`1062951314`
- [点击链接加入 MCA 交流群](https://qm.qq.com/q/QpooZX8f0O)
- 可复现的 Bug 和功能建议请同时提交到 [GitHub Issues](https://github.com/lyydfys/MuYu-Chat-Agent/issues)，方便长期跟踪和修复。

<img src="docs/assets/community/mca-qq-group.jpg" alt="MCA 交流群二维码，群号 1062951314" width="360">

反馈问题时建议附上 MCA 版本、手机型号、芯片、Android 版本、模型名称、运行后端和错误截图。请勿公开 API Key、访问令牌或包含个人隐私的日志。

## 赞助支持

如果 MCA 对你有帮助，欢迎扫码自愿赞助。赞助不影响任何功能。

<table>
  <tr>
    <td align="center"><img src="docs/images/alipay.jpg" alt="支付宝收款码" width="220"><br><sub>支付宝</sub></td>
    <td align="center"><img src="docs/images/wechat.jpg" alt="微信支付收款码" width="220"><br><sub>微信支付</sub></td>
  </tr>
</table>

也可以查看 [赞助说明](docs/DONATE.md)，或在 [GitHub](https://github.com/lyydfys/MuYu-Chat-Agent) 点一个 Star 支持项目。

应用内「设置 → 关于 → 赞助支持」也提供同一组离线赞赏码；国内网络无法打开 GitHub 时可直接扫码。

国内访问：应用内更新检查与 APK/校验文件下载使用 `gh-proxy.com` 加速，失败时自动回退 GitHub 官方地址。该镜像不渲染仓库网页，赞助页和 Star 仍打开 GitHub 官方页面；国内网络下也可直接使用应用内离线赞赏码。「设置 → 关于 → 怎么点 Star？」提供三步引导。

[![GitHub stars](https://img.shields.io/github/stars/lyydfys/MuYu-Chat-Agent?style=social)](https://github.com/lyydfys/MuYu-Chat-Agent)

## Repository Layout

- `:app` - Android application, navigation, ViewModel, cloud/local providers.
- `:core:native` - `llama.cpp` C++/JNI bridge for GGUF-compatible local chat.
- `:core:sd-native` - `stable-diffusion.cpp` C++/JNI bridge for local image and
  Wan video generation; `prebuilt/` holds the pinned external engine archive.
- `:core:engine` - single-active-generation inference service.
- `:core:inference-contract` - shared inference/runtime contracts.
- `:core:modelstore` - MNN bundle and GGUF import, manifest, SHA-256, managed
  model storage; Room v35 catalog.
- `:core:download` - ModelScope parsing, file listing, resumable downloads, and
  recommendation catalogs.
- `:core:telemetry`, `:core:deviceprofile`, `:core:tuning`, `:core:benchmark`,
  `:core:advisor` - metrics, device profiling, parameter plans, benchmarks, and
  local recommendations.
- `:core:agent-contract`, `:core:agent-runtime` - Agent tool/MCP/memory runtime.
- `:core:dsh-contract`, `:core:dsh-runtime`, `:core:dsh-platform`,
  `:core:dsh-android-actions`, `:core:dsh-a11y`, `:core:dsh-vscreen`,
  `:core:dsh-browser`, `:core:dsh-maintenance` - embedded DSH runtime.
- `:core:video-contract` - Wan video request/asset contracts.
- `:core:mediatek-native` - MediaTek Neuron / NPUG / DLA adapter and Anima
  pipeline contracts.
- `:core:qwenimage21` - Qwen-Image 2.1 runtime bridge.
- `:core:designsystem` - shared Compose buttons, dialogs, icons, motion, and
  accessibility primitives.
- `:api:local` - AIDL service, authenticated loopback REST server, capability
  registry, and video generation API.
- `:api:dsh-gateway` - DSH OpenAI-compatible gateway.
- `:feature:chat` - chat, image generation, and media workspaces.
- `:feature:agent`, `:feature:agent-workspace` - Agent diagnostics and workspace.
- `:feature:dsh-workspace` - DSH workspace UI.
- `:feature:video-workspace` - Wan video workspace and graph editor.
- `:feature:modelhub` - model management UI.
- `:feature:settings` - runtime, logs, and local API UI.
- `:benchmark` - optional macrobenchmark module (`-Pmca.includeBenchmark=true`).

## Build Requirements

Use Android SDK 36 and the NDK pinned in [the version catalog](gradle/libs.versions.toml). Prepare the native SDKs listed in the [build guide](docs/BUILD.md).

## Clone

```bash
git clone --branch enterprise-refactor --recurse-submodules https://github.com/lyydfys/MuYu-Chat-Agent.git
cd MuYu-Chat-Agent
```

To reproduce a published version, replace `enterprise-refactor` with its release tag in the clone command. A tag checkout is detached. Native dependencies include pinned patches and external SDK inputs.

## Build

Use JDK 21 for Gradle. Engine JVM tests loading LiteRT-LM 0.21.0 need a Java 25 runtime via `JAVA_25_HOME`. Follow the [dual-ABI build guide](docs/BUILD.md) for SDK setup, [signed ARM64 release guide](docs/RELEASE.md) for distribution and [implementation status](IMPLEMENTATION_STATUS.md) for verification scope.

## Native Backends

### Local Chat

[Runtime selection](docs/INFERENCE_ENGINE.md) depends on the package and successful execution. The signed ARM64 build includes the MCA Hexagon bridge. A CPU or OpenCL development build cannot establish HTP performance.

### Local Image Generation

`core/sd-native` builds `libmca_sd_native.so` against
`third_party/stable-diffusion.cpp`. MCA stores its Android-specific patch in:

```text
third_party/patches/stable-diffusion.cpp-mca-android.patch
```

Gradle applies this patch when needed before the native CMake build.

Local image generation is model-bundle sensitive. Some newer image models need
a diffusion model plus VAE/AE and text encoder/LLM components in the same
engine directory. Compatibility is decided by the complete bundle contract and
the first real native load/graph execution. Unknown devices remain eligible and
use the generic compatible path; hardware detection only ranks packages and
selects runtime tuning.

## Model and API Compatibility

See [docs/MODEL_COMPATIBILITY.md](docs/MODEL_COMPATIBILITY.md) for the current
compatibility matrix covering GGUF, MNN, LiteRT-LM and GenieX chat, OpenAI-compatible chat,
Anthropic Messages, cloud/local vision chat, OpenAI Images, DashScope Image,
custom image paths, and experimental local image bundles.

## Local API

MCA can expose the currently loaded local chat model through an
OpenAI-compatible API for trusted clients.

Use this when you want another app, browser, desktop client, or local tool to
talk to the model running on the phone.

Recommended client settings:

| Field | Value |
|---|---|
| Protocol | OpenAI-compatible |
| Same-device Base URL | `http://127.0.0.1:11435/v1` |
| Same-LAN Base URL | `http://<phone-lan-ip>:11435/v1` |
| API key | Generated inside MCA Settings -> Local API |
| Model | Pick from `/v1/models`, or enter the returned model `id` manually |

Supported paths:

- `GET /health`
- `GET /v1/models`
- `POST /v1/chat/completions`
- `GET /` for the built-in web chat page with text and image attachment input

`/v1/chat/completions` supports standard JSON responses and `stream=true`
Server-Sent Events. Same-LAN access requires enabling the in-app "open port"
switch and should only be used on trusted networks.

Check vision readiness before sending an image. Examples include an MNN bundle with `visual.mnn` and a multimodal GGUF paired with its `mmproj` projector. MCA accepts image parts in Chat Completions `messages`
and Responses-style `input` arrays. Image parts may use inline
`data:image/...;base64,...`, readable local paths, `file:` URLs, or reachable
`http(s)` image URLs. Android `content://` URIs should be converted to base64
or a readable file before sending through the local HTTP API. `/v1/models` also
exposes MCA extension fields such as `vision_ready` and `vision_projector` for
client-side diagnostics.

MNN multimodal vision uses the same default-open rule in the app and Local API:
on compatible ARM64 devices, image input is available whenever the complete
bundle loads and native reports `visionReady=true`. Per-device
`visionValidated` metadata is retained only for compatibility and does not
block image input; device-specific failures are handled as explicit exceptions.

The built-in web chat page can also attach browser-selected images. It sends
them as OpenAI-compatible `image_url` data URLs, making it a quick local vision
smoke-test surface after a multimodal local model is loaded and vision-ready.

To enable local vision in the app, load a complete MNN multimodal bundle, or
load a multimodal main GGUF and bind its matching `mmproj` / projector from the
local model card or the same model repository.

For cloud vision, enable "supports image input" only on cloud chat engines whose
provider and model documentation confirms multimodal image input.

## Privacy

- Local chat and local image generation run on device.
- Cloud chat and cloud image generation send prompts to the user-configured
  provider endpoint.
- Cloud API keys are stored locally with Android Keystore-backed encryption.
- The repository does not contain API keys, model weights, or private user data.

See [PRIVACY.md](PRIVACY.md) and [docs/PERMISSIONS.md](docs/PERMISSIONS.md) for
more detail.

## Roadmap

See [implementation status](IMPLEMENTATION_STATUS.md) for measured results and open questions. [Research proposals](docs/proposals/) describe experiments and targets. Model distribution is subject to upstream terms.

## Third-Party Code

The repository references upstream native projects through submodules:

- `llama.cpp` - MIT License.
- `stable-diffusion.cpp` - MIT License.

See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Contributing

MCA is early-stage and changes quickly. Please read
[CONTRIBUTING.md](CONTRIBUTING.md) before opening issues or pull requests.

## License

MCA is licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE). Versions `0.3.0` and earlier remain under the MIT License; third-party components retain their own licenses and notices.
