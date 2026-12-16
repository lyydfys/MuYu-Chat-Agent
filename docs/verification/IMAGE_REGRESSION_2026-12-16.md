# 本地生图真机回归（SDXL QNN，生产 UI + 认证 Local API）

- 日期：2026-12-16（CST，UTC+8），测试窗口约 19:32–20:08
- 设备：Xiaomi Pad 7（`25091RP04C` / `piano`，SM8750P / HTP79，Android 17，12 GB RAM，2136×3200 @440 dpi）
- 应用：`com.muyuchat.mca`，`0.4.4-diag`（versionCode 23）
- 范围：**只测** `sdxl_base_qnn2.28_8gen3` 文生图（1024×1024、30 steps、CFG 7、`dpmpp_2m_sde`），覆盖生产 UI 与认证 Local API 两个入口；不覆盖超分、图生图、局部重绘、画板、其他生图引擎、LAN SD-WebUI 和完整质量门
- 证据目录：`docs/verification/assets/image-regression-2026-12-16/`（journal 为原样 JSON；图像/截图为压缩预览，完整 PNG 的字节数与 SHA-256 见下表）

## 0. 结论

**当前 diag 构建上，SDXL QNN 的文生图链路在设备 QNN HTP 上真实跑通，UI 与认证 Local API 两个入口均无 fallback。**

- 当前构建（19:43 构建，19:45:46 安装）完成 **3 次**：UI ×2（同一提示词 seed 42/43）、Local API ×1（狐狸提示词 seed 44）。
- 上一构建（18:43 安装，19:43 构建覆盖前）完成 **1 次**：UI 模板「液态金属花园」seed 42。
- 另有一次 UI 运行在 **DECODING 阶段被系统安装包更新杀掉**（19:45:46，`killDueToPackageUpdate`），不是生图失败；更新后新构建重跑通过。
- 所有完成运行的 journal 与回读输出 SHA-256 一致；4 次完成运行均为 `runtime=QNN_HTP`、`unetExecutionCount=60`、`fallback=false`、`phase=COMPLETED`。
- **这不是正式质量门**：只覆盖 3 条提示词、3 个 seed、1024×1024；未做 5 类提示词 × 3 seed 的完整矩阵，未做两名独立审阅者的 5 维画质评分；未复测 ESRGAN 超分、MNN/sdcpp/FLUX.2/Sana/Qwen-Image/Anima、图生图/局部重绘/画板、LAN SD-WebUI、QNN 4x 超分。

## 1. 被测构建与设备事实

### 1.1 构建标识

| 项 | 当前构建（B2 / C / D 的证据） | 上一构建（A / 中断 B 的证据） |
| --- | --- | --- |
| 安装时间（`lastUpdateTime`） | 2026-12-16 19:45:46 | 2026-12-16 18:43:26 |
| `versionName` / `versionCode` | `0.4.4-diag` / 23 | `0.4.4-diag` / 23 |
| APK 产物 | `app/build/outputs/apk/diagnostic/app-diagnostic.apk` | 同名产物，已被覆盖 |
| APK 字节数 | 1,077,384,947 | 未留存（构建文件 mtime 18:40:48） |
| APK mtime | 2026-12-16 19:43:39 | 2026-12-16 18:40:48 |
| APK SHA-256 | `a182cc4344f5fb889e37d940173680ea1d7657dda7159022a47f51bf558a0e74` | 未在覆盖前采集 |
| 构建记录（`artifacts/apk-build-records`） | 最新记录仍为 2026-12-15，无 19:43 构建对应记录 | 无 |

说明：

- 设备上已安装 APK 的 `lastUpdateTime` 与 19:43:39 的 APK 产物时间吻合，且更新事件发生在 19:45:46；本轮没有从 `/data/app` 回读已安装 `base.apk` 的哈希。
- 上一构建的 SHA 未在 19:43 重新构建前保存，因此 A 只作为**上一构建上的补充样本**；当前构建的正式证据是 B2、C、D。
- 19:45:46 的安装包更新将 A 的构建覆盖；中断的 B 与更新后的 B2 使用同一提示词/seed，可直接看到重跑结果。

### 1.2 设备状态

- `ro.product.model=25091RP04C`，`ro.product.device=piano`，`ro.build.version.release=17`，`ro.board.platform=sun`，`ro.soc.model=SM8750P`。
- 屏幕 2136×3200 @440 dpi；测试期间 USB 供电，电量 12% → 14%，温度 22.8 °C → 24.0 °C；未观察到过热/降频提示。
- 该设备不是本轮首次安装（`firstInstallTime=2026-12-08 02:53:55`）；19:45:46 为覆盖安装。

### 1.3 模型与 profile

| 项 | 值 |
| --- | --- |
| 本地模型 | `sdxl_base_qnn2.28_8gen3` |
| `modelFingerprint`（所有完成运行一致） | `f34b01b337473a2c2b172e14a7694ebb225bbb2192226bde71c00eb6a63b7c19` |
| `profileId` | `generic.compat.qnn_htp.sdxl` |
| `runtime` | `QNN_HTP` |
| `scheduler` | `DPMPP_2M_SDE` |
| `unetExecutionCount` | 60（30 步 × 2 次 UNet 调度） |
| `fallback` | `false` |
| Tokenizer | `TOKENIZERS_CPP` |
| VAE scaling | `HOST_BEFORE_GRAPH`，factor 0.13025 |
| 采样参数 | 1024×1024，30 steps，CFG 7，`dpmpp_2m_sde`，batch 1 |

说明：每次的 `profileFingerprint` 不同；本轮只核对 `profileId` 与 `resolved` 执行字段一致，未核查该 fingerprint 的组成。

## 2. 执行路径

### 2.1 生产 UI

入口：应用菜单 → **图像任务** → 图片页 → 本地生图 → 模型 `sdxl_base_qnn2.28_8gen3`。

- 生成方式选择「文生图」。
- 通过模板卡片填充正向/负向提示词（模板 1「液态金属花园」、模板 2「晨光工作岛」）；参数面板默认 1024×1024、30 steps、CFG 7、`dpmpp_2m_sde`。
- seed 手动填入 42（A、B、B2）或 43（C）；模板切换不会重置 seed。
- 点击发送；页面显示「正在创建图片」进度，完成后自动保存到图库并提示 `已生成图片并保存到图片库: Local Image <时间>.png`。
- 等待期间没有 instrumentation 或其他截屏工具并发运行；仅用 `screencap`/`uiautomator dump` 取证。

### 2.2 认证 Local API

- 在应用菜单 → **本地 API** 中只开启「本机调用」，「开放端口」保持关闭；服务状态为「运行中」，本机 Base URL `http://127.0.0.1:11435/v1`。
- 从本机 API 页面复制 API Key（不写入仓库/报告），临时通过 `adb forward tcp:11435 tcp:11435` 访问本机回环端口。测试结束后已关闭「本机调用」、确认状态回到「未开启」，并移除 `adb forward`、删除临时 key 文件。
- `GET /v1/models` 返回 HTTP 200，图像模型以 `image:<uuid>` 形式列出，其中：
  - `sdxl_base_qnn2.28_8gen3` → `image:4e810006-9e86-475a-9edc-d25ef4d8e27b`
  - 另一个已安装的 SD1.5 Gen5 QNN 包也出现在列表，但本轮未调用它。
- `POST /v1/images/generations` 请求字段：`model`、`prompt`、`negative_prompt`、`size=1024x1024`、`n=1`、`response_format=b64_json`、`steps=30`、`cfg_scale=7`、`seed=44`、`sampler=dpmpp_2m_sde`、`task_mode=text_to_image`；`X-MCA-Request-Id: api-reg-20261216-1`。
- 响应 HTTP 200，`request_id=api-reg-20261216-1` 与 journal 一致；`data[0]` 为 `b64_json`，解码后 PNG 2,185,462 字节，SHA-256 与 journal 一致；`execution` 字段：`runtime=QNN_HTP`、`nativeExecution=true`、`npuActive=true`、`qnnGraphExecution=true`、`fallback=false`、`steps=30`、`seed=44`、`scheduler=DPMPP_2M_SDE`。

## 3. 结果总表

| # | 入口 | 构建 | 提示词（模板/自定义） | seed | journal 窗口（CST） | journal 活跃 | 端到端 | 输出 PNG（字节） | SHA-256（完整） | 结果 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| A | UI | 上一构建（18:43 安装） | 模板 1：液态金属花园 | 42 | 19:32:47–19:35:53 | 186.0 s | ≥186 s（未捕获完成瞬间） | 2,352,151 | `8d0d2996aaa5de726976d4e2dfd9f044eb176ad5a646bdd178c754bcc8846847` | ✅ COMPLETED |
| B | UI | 上一构建（18:43 安装） | 模板 2：晨光工作岛 | 42 | 19:42:49–19:45:43 | 173.3 s | 被 19:45:46 安装包更新中断 | — | — | ⏹ DECODING，被 `killDueToPackageUpdate` 杀掉 |
| B2 | UI | **当前构建**（19:45:46 安装） | 模板 2：晨光工作岛 | 42 | 19:51:21–19:54:26 | 185.0 s | 195 s（点击→检测到完成） | 2,026,426 | `a68c259954db73e8a76781f661af60c372a3cb281bb32bbe8cc19371ed3b296c` | ✅ COMPLETED |
| C | UI | **当前构建** | 模板 2：晨光工作岛 | 43 | 19:57:02–20:00:06 | 184.2 s | 194 s（点击→检测到完成） | 2,022,403 | `4addbd9eaf509ccfbf9684abe5af385068c63eb8da17b505ecf651c2b71efa3d` | ✅ COMPLETED |
| D | Local API | **当前构建** | 自定义：雪林红狐 | 44 | 20:04:28–20:07:32 | 184.7 s | 196.1 s（HTTP 请求耗时） | 2,185,462 | `cec4f6a3a901560ab3bec5a7592e22cd4e1ddba1d218888bf934aceccabfc710` | ✅ COMPLETED |

时间口径：

- 表内 `journal 窗口` 来自 journal 的 `createdAtMs`/`updatedAtMs`（本地时区 CST），`journal 活跃` 为两者之差。
- 端到端 B2/C 为点击发送到轮询检测到 journal `COMPLETED` 的秒数；D 为 HTTP 请求耗时（含服务端调度/响应 base64 传输）。
- A 的点击发生在 19:32:40，journal 结束于 19:35:53；未精确记录 UI 完成瞬间，所以只给下界。
- journal `COMPLETED` 到图片文件落盘约有 10 秒间隔：A 为 19:35:53 → 19:36:04，B2 为 19:54:26 → 19:54:36，C 为 20:00:06 → 20:00:16；进度卡在这段时间仍显示「正在创建图片」与「本地生图完成」。D 通过 API 返回，未写入 `files/image_assets`（MediaStore 未单独核对）。

### 3.1 运行 B 的中断说明（不是生图失败）

- B 在 19:42:42 点击发送，19:42:49 开始写入 journal；30 步采样正常推进（轮询到 step 29/30），约 19:45:43 进入 `DECODING`。
- 19:45:46 系统事件出现 `am_kill ... com.muyuchat.mca:local_image ... killDueToPackageUpdate`，同时杀掉主进程与 `sdxl_vae_v75` worker；安装包 `lastUpdateTime` 从 18:43:26 变为 19:45:46，APK 产物 mtime 为 19:43:39。
- 结果：B 的 journal 停留在 `phase=DECODING`（无 `errorCode`/`errorMessage`、无输出），主进程随后以新 PID 启动并回到「模型管理」页；B 的图库/资产目录没有新增输出。
- 结论：这是**测试期间发生的并发安装包更新**导致的外部中断，不能据此判断生图链路失败；更新后的当前构建上 B2 同提示词/同 seed 已完整通过。
- 残留观察：非正常进程终止（安装更新/强杀）会留下非终态 journal；本轮未验证应用重启后的 journal 对账/清理逻辑。

## 4. 提示词与负向提示词（实际界面输入）

| 运行 | 正向提示词 | 负向提示词 |
| --- | --- | --- |
| A | `luminous blue-white liquid metal garden, flowing chrome blossoms, polished silver petals, soft studio lighting, delicate cinematic 3D render, shallow depth of field, pristine reflective surfaces, elegant futuristic atmosphere` | `blurry, low quality, distorted geometry, warped metal, misshapen flowers, oversaturated colors, harsh shadows, watermark, text, logo, jpeg artifacts` |
| B2 / C | `morning light island desk, blue-white minimalist workspace, clean futuristic office setup, soft sunrise glow through large windows, tidy surfaces, gentle reflections, professional 3D product render, inviting calm atmosphere` | `clutter, messy cables, low quality, blurry, dim lighting, warped perspective, reflected glare, watermark, text, logo, oversaturated colors` |
| D | `A small red fox sitting in a snowy pine forest at sunrise, soft golden light, detailed fur, no text.` | `blurry, low quality, watermark, text, logo, extra limbs, deformed` |

说明：正向提示词未写入 `image_execution_journal`（journal 只记录负向提示词与解析后的参数），上表来自界面截图/输入原文；复现时请以本表为准。建议后续把正向提示词或其哈希记录进 journal，避免证据链依赖截图。

## 5. 执行与原生证据核对

- 4 次完成运行的 journal 均为 `phase=COMPLETED`，`requested` 与界面/请求一致：1024×1024、30 steps、CFG 7、`dpmpp_2m_sde`、batch 1；`resolved` 为 `profileId=generic.compat.qnn_htp.sdxl`、`runtime=QNN_HTP`、`scheduler=DPMPP_2M_SDE`、`unetExecutionCount=60`、`fallback=false`。
- A/B2/C 的输出文件从 `files/image_assets/local-image-*.png` 通过 `run-as` 回读，SHA-256 与 journal `outputArtifacts[0].sha256` 完全一致；D 从 API 响应 `data[0].b64_json` 解码，SHA-256 与 journal 一致。
- journal 的 `errorCode`/`errorMessage` 均为空（B 中断记录除外，未写入错误字段）。
- 输出尺寸 1024×1024、mime `image/png`（D 的 `data[0]` 也给出 `mime_type=image/png`、`width=1024`、`height=1024`、`seed=44`）。
- UI 保存：A 提示 `Local Image 193604.png`；B2 提示 `Local Image 195436.png`；A/B2/C 各新增 1 张，图库总数由测试前 4 张增至 7 张，`files/image_assets` 中对应新增 3 个 `local-image-*.png`。API 运行 D 不写入 `files/image_assets`（`image_assets` 仍为 7 张；MediaStore 未单独核对），只通过响应返回。
- 证据抓取期间未修改应用代码、未重新构建、未安装 instrumentation APK。

## 6. 画面观察（人工单审阅者，非正式质量门）

> 以下是执行者本人对 4 张输出图的简短目视记录，用于回归 smoke 和缺陷线索；**不构成**产品化计划中的两名独立审阅者 5 维评分，也不代表语义质量门通过。

| 运行 | 画面 | 观察 |
| --- | --- | --- |
| A | 蓝银色液态金属花朵铺在蓝色反射面；近景大花、远景虚化花群；金属高光与倒影明显 | 与提示词高度吻合；主体结构完整、无文字/水印；前景花朵有自然裁切；整体偏 3D 渲染质感。 |
| B2 | 晨光海景办公室：落地窗、桌面 iMac、白色桌面、蓝色灯带、窗外海面/日出 | 与「干净未来办公室、晨光、倒影」吻合；**显示器上出现 Apple 标志**，而负向提示词明确含 `logo`；说明该 negative prompt 对强先验 logo 未生效（或权重不足）。其余无文字/水印，构图完整。 |
| C | 同提示词、seed 43：蓝色转椅、笔记本、海景、白桌 | 与 B2 明显不同构图，证明 seed 生效；同样为干净办公室/海景/晨光；未见 logo/文字；整体连贯。B2 的 Apple 标志在本 seed 下未出现。 |
| D | 雪地红狐侧身像，暖色日出逆光，背景虚化林间光斑 | 提示词主体/光线/毛发明暗表现好，无文字/标记；背景更接近虚化林间光斑而非清晰「pine forest」，属轻微场景细节偏差。 |

可见问题汇总：

1. **负向提示词 `logo` 未阻止 B2 的 Apple 标志**；仅凭本轮不能确定是采样器/CFG/模型先验还是 negative prompt 权重问题。建议单独做 negative prompt 权重/CFG 对照。
2. **进度文案语义**：B2/C 的进度卡片在仍显示「正在创建图片」并转圈时，同时写着「本地生图完成 · 180s/181s」。journal 已在 19:54:26 / 20:00:06 变为 `COMPLETED`，但图片文件到 19:54:36 / 20:00:16 才落盘、界面随后才切到结果；也就是生成完成到保存/展示完成之间约 10 秒里，界面同时出现「正在创建图片」与「本地生图完成」，语义冲突，未区分「生成完成」与「保存/展示完成」。建议按阶段展示，例如「采样/解码完成，正在保存」。
3. A 的负向提示词包含 `warped metal` 等，画面未出现明显金属扭曲；B2/C 的桌面/椅子结构未见明显肢体/几何崩坏；D 未见解剖/多余肢体问题。
4. 3 条提示词均为英文；中文提示词、翻译组件（Hy-MT2 显示「未安装」）、画板、图生图、局部重绘、超分、其他引擎未在本轮覆盖。

## 7. 覆盖范围、未验证项与限制

### 7.1 本轮已覆盖

- 当前 diag 构建上的 SDXL QNN 文生图：UI 2 次（同提示词 2 个 seed）+ 认证 Local API 1 次（自定义提示词 1 个 seed）。
- 上一构建上的 SDXL QNN 文生图：UI 1 次（模板 1）。
- QNN HTP 原生执行证据、输出 SHA 回读一致性、UI 保存到图库、Local API 认证与同步返回。
- 一次安装包更新中断的现场记录与重跑对照。

### 7.2 未覆盖/未验证

- **完整质量矩阵**：产品化计划中的 5 类提示词 × 3 seed/类、UI 与 API 各独立一次、两名独立审阅者 5 维评分（prompt fidelity / composition / subject structure / artifact freedom / visual coherence）、每张 ≥3.5、中位数 ≥4.0、每维 ≥3.0、critical defect 0，均未执行。
- **其他生图引擎/形态**：MNN、sdcpp/FLUX.2 Klein、Anima、Sana、Qwen-Image、QNN SD1.5 Gen5、图生图、局部重绘、画板、LAN SD-WebUI、QNN 4x 超分均未在本轮真机运行。
- **ESRGAN 超分**：当前构建未复测。上一构建/12-15 的设备证据仍可用：`RealESRGAN_x4plus_anime_6B` 128→256 约 12.6–13.4 s；1024→2048（输入即 12-15 SDXL 输出）336.348 s，输出 2,616,455 B、SHA `dcee0c7b...`。
- **QNN SD1.5 Gen5**：12-15 记录的 512×512/20 steps 失败（`QNN CLIP tokenizer returned 0 IDs; expected 154`；以及 `QNN contextCreateFromBinary failed … 0x138d`）未在本轮复测；当前构建上的该包状态未知。
- **Local API 负向用例**：未测未授权（401）、错误模型、并发 busy、取消、`open port` 局域网访问、超大请求等；只验证了 loopback + 正确 Bearer token 的一次成功生成。`开放端口` 全程关闭。
- **中文提示词/翻译**：Hy-MT2 显示未安装，未测提示词翻译。
- **质量门/兼容性**：未做多 seed 稳定性、不同分辨率/步数/CFG、其他 SoC/设备；本轮只在 SM8750P/HTP79 上。
- **构建可追溯性**：19:43 APK 缺少 `artifacts/apk-build-records` 记录；上一构建 SHA 未保存；安装包哈希未从设备回读。
- **安全/权限**：未验证 Local API key 的轮换/撤销、剪贴板清理效果、以及进程被杀后的 journal 恢复策略。

## 8. 证据索引

目录：`docs/verification/assets/image-regression-2026-12-16/`

| 文件 | 说明 |
| --- | --- |
| `journal-ui-template1-seed42.json` | A（上一构建 UI，模板 1/seed 42）journal |
| `journal-ui-interrupted-by-package-update.json` | B（上一构建 UI，被 19:45:46 安装更新杀掉，停在 DECODING）journal |
| `journal-ui-template2-seed42.json` | B2（当前构建 UI，模板 2/seed 42）journal |
| `journal-ui-template2-seed43.json` | C（当前构建 UI，模板 2/seed 43）journal |
| `journal-api-fox-seed44.json` | D（当前构建 Local API，雪林红狐/seed 44）journal |
| `runA-ui-template1-seed42.jpg` | A 输出预览（由完整 PNG 缩放） |
| `runB2-ui-template2-seed42.jpg` | B2 输出预览（由完整 PNG 缩放） |
| `runC-ui-template2-seed43.jpg` | C 输出预览（由完整 PNG 缩放） |
| `runD-api-fox-seed44.jpg` | D 输出预览（由 API b64 解码的 PNG 缩放） |
| `ui-runA-result.jpg` | A 结果界面截图（含提示词、保存提示、图像） |
| `ui-runB2-result.jpg` | B2 结果界面截图（含提示词、保存提示、图像） |
| `ui-runB2-progress.jpg` | B2 进度界面截图（「本地生图完成 · 180s」仍在转圈） |
| `ui-runC-progress.jpg` | C 进度界面截图（「本地生图完成 · 181s」仍在转圈） |
| `ui-local-api-loopback.jpg` | Local API 页面（「运行中」、仅本机调用、开放端口关闭） |

说明：

- 完整未缩放 PNG 位于测试机产物/本机临时目录，未提交；本目录提供缩放图与完整 SHA/字节数，journal 中亦保留 `sha256`、`bytes`。
- 截图与预览均由完整截图/PNG 压缩而来（JPEG），仅用于审阅；原始完整文件未放入 git。
- API key、临时 key 文件、`mca_api.xml` 均未进入证据目录或仓库；测试后 Local API 已恢复为「未开启」。

## 9. 建议的下一步

1. 在无并发构建/安装的窗口，按产品化计划补齐 5 类提示词 × 3 seed × UI/API 的矩阵，并做双人 5 维评分；优先补中文提示词、人物结构、产品计数/材质、多物体空间关系四类。
2. 修复/验证进度文案：生成完成到图片落盘/界面切换之间，应显示「正在保存」等阶段文案，避免同时出现「正在创建图片」与「本地生图完成」造成语义冲突。
3. 对 negative prompt `logo` 做权重/CFG 小实验，确认是否需要在 SDXL QNN profile 中提高负向词权重或补充后处理策略。
4. 在 journal 中记录正向提示词（或哈希），并评估安装更新/杀进程后非终态 journal 的启动对账与清理。
5. 单独复测当前构建的 ESRGAN 超分、MNN/sdcpp/FLUX.2/Sana/Qwen-Image、图生图/局部重绘/画板、LAN SD-WebUI；确认 QNN SD1.5 Gen5 包是否仍因 bundle/runtime 不匹配失败。
6. 为 19:43 这类诊断构建补 build record（APK SHA/提交号/构建时间），并保证测试安装包与产物一一对应。

## 10. 附：关键原始字段摘录

```
A  ui-img-6514ff29-b55a-40bc-9a87-1f993d98183f  seed=42  phase=COMPLETED  unet=60  fallback=false
   out 2352151 B  sha256 8d0d2996aaa5de726976d4e2dfd9f044eb176ad5a646bdd178c754bcc8846847
B  ui-img-e3346e10-a590-4c41-b7c6-b98e5c9a8649  seed=42  phase=DECODING   no output (killed by package update)
B2 ui-img-740340f1-1f98-440f-a598-ae1f636fe38a  seed=42  phase=COMPLETED  unet=60  fallback=false
   out 2026426 B  sha256 a68c259954db73e8a76781f661af60c372a3cb281bb32bbe8cc19371ed3b296c
C  ui-img-e63822ba-d7ce-42d1-9d70-1f5cb0d2b3e0  seed=43  phase=COMPLETED  unet=60  fallback=false
   out 2022403 B  sha256 4addbd9eaf509ccfbf9684abe5af385068c63eb8da17b505ecf651c2b71efa3d
D  api-reg-20261216-1                            seed=44  phase=COMPLETED  unet=60  fallback=false
   out 2185462 B  sha256 cec4f6a3a901560ab3bec5a7592e22cd4e1ddba1d218888bf934aceccabfc710
```

（A/B 的构建安装时间：18:43:26；B2/C/D 的构建安装时间：19:45:46。模型指纹均为 `f34b01b3…`，profile 均为 `generic.compat.qnn_htp.sdxl`。）
