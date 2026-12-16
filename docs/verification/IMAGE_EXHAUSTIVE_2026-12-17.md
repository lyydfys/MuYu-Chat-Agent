# 本地生图全量真机测试（SDXL QNN 矩阵、UI 模板、编辑、超分、SD-WebUI、取消/恢复与执行门）

- 日期：2026-12-17（CST，UTC+8），主要测试窗口约 00:50–05:25（收尾核对与清理至约 05:40）
- 设备：Xiaomi Pad 7（`25091RP04C` / `piano`，SM8750P / HTP79，Android 17，12 GB RAM，2136×3200 @440 dpi）
- 应用：`com.muyuchat.mca`，`0.4.4-diag`（versionCode 23），`lastUpdateTime=2026-12-16 19:45:46`
- 被测构建：与 `IMAGE_REGRESSION_2026-12-16.md` 相同的 APK（mtime 2026-12-16 19:43:39，1,077,384,947 B，SHA-256 `a182cc4344f5fb889e37d940173680ea1d7657dda7159022a47f51bf558a0e74`，无对应 build record）
- 范围：在当前 diag 构建上尽可能穷举本地生图相关真机路径——SDXL QNN 5 类提示词 × 3 seed 矩阵、8 个生产 UI 模板（本轮新跑 7 个 + 旧报告同构建覆盖模板 2）、图生图、局部重绘、ESRGAN 超分、QNN 4x tiled 超分（instrumentation）、SD-WebUI 兼容接口、Gen5 SD1.5、批量 `n=2`、非方形分辨率、中文提示词、取消/恢复、API 表面/鉴权/负向、图像相关 instrumentation
- 证据目录：`docs/verification/assets/image-exhaustive-2026-12-17/`（100 个文件，约 2.1 MB；journal 为原样 JSON，图像/截图为压缩预览；完整 PNG 未入 git，字节数与 SHA-256 见 journal 与汇总）

## 0. 结论

**执行门与完整性门通过；正式的语义质量门（两名独立审阅者 5 维评分）未运行（`not_run`）。**

- **SDXL QNN 文生图矩阵：15/15 成功**（5 类提示词 × seed 42/43/44，1024×1024、30 steps、CFG 7、`dpmpp_2m_sde`）。全部 HTTP 200、journal `COMPLETED`、`runtime=QNN_HTP`、`nativeExecution=true`、`npuActive=true`、`qnnGraphExecution=true`、`fallback=false`、`unetExecutionCount=60`（=30 步 × 2），输出 SHA-256 与 journal 逐张一致。单次端到端 199.0–202.4 s，PNG 1,794,715–2,581,486 B。
- **生产 UI 模板：本轮新跑 7/7 成功**（seed 43，1024×1024、30 steps，全部 `QNN_HTP`、无 fallback、`unetExecutionCount=60`），均为 `COMPLETED`，回读资产 SHA 与 journal 一致。模板 2「晨光工作岛」本轮未复跑，但同一构建上的 B2/C 已由 12-16 报告覆盖；合并后 8/8 模板在该构建上均有完成记录。
- **编辑链路：图生图与局部重绘均通过**。img2img 151.1 s（journal 活跃 139.6 s），inpaint 183.0 s（journal 活跃 171.5 s），均为 `QNN_HTP`、无 fallback；inpaint 的 mask 消费、非 mask 区域保留、像素混合三项原生证据均为 `true`，mask 外平均绝对差 0.25。
- **ESRGAN 超分通过**：128² 输入的 2x/3x/4x 与 1024² 输入的 2x 均成功（journal runtime 为 `STABLE_DIFFUSION_CPP`，属预期）；QNN 4x tiled 硬件超分由 instrumentation 单独验证通过（240→960，4 个物理 tile，`QNN_HTP_UPSCALE`）。
- **SD-WebUI 兼容接口部分可用**：`sd-models`/`options`/`samplers`/`txt2img`/`img2img` 可用（需鉴权）；`/sdapi/v1/progress` 与 `/sdapi/v1/upscalers` 未实现（404）。
- **发现 4 个高优先级缺陷**：
  1. **`n=2` 批量**：API 接受并真实生成两张，随后返回 HTTP 502 `prompt_processing_execution_mismatch`，两张输出均未返回客户端且在缓存清理后丢失；
  2. **非方形分辨率**：768×1024 / 1024×768 参数校验通过、真实生成 `COMPLETED`，但返回 HTTP 502 `image_control_mismatch`，客户端拿不到图；
  3. **提示词语义/数量/空间关系**（单审阅者观察，非正式双审）：`product_count_material` 与 `multi_object_spatial` 三个 seed 均明显偏离提示词，`person_structure` 的 "full body, both hands visible" 在 s42/s44 不满足；
  4. **中文提示词被阻断**：Hy-MT2 离线翻译 bundle 未安装，API 503 `image_prompt_translation_unavailable`，生成未启动。
- **Gen5 SD1.5**：当前构建上执行失败（HTTP 500 `generation_failed`，QNN `0x138d` context create 失败），属 `execution_failed`，**不是**“不支持”。
- 其余未安装引擎（MNN、sdcpp/FLUX.2、Sana、Qwen-Image、Anima、SD1.5 社区 QNN）标为 `not_available`；UI 图生图/局部重绘/相册放大、Gen5 UI、正式双审、其他设备/SoC 等标为 `not_run`。**这些均不能写成“不支持”或“已通过”。**
- 测试期间未修改源码、未重新构建、未安装新 APK；证据仅来自当前构建。测试后已关闭本机 Local API、移除 `adb forward` 并删除临时 key 文件（见 §20）。

## 1. 被测构建与环境

### 1.1 构建标识

| 项 | 值 |
| --- | --- |
| 应用包名 | `com.muyuchat.mca` |
| `versionName` / `versionCode` | `0.4.4-diag` / 23 |
| 安装时间（`lastUpdateTime`） | 2026-12-16 19:45:46 |
| 首次安装（`firstInstallTime`） | 2026-12-08 02:53:55 |
| APK 产物 | `app/build/outputs/apk/diagnostic/app-diagnostic.apk` |
| APK 字节数 / mtime | 1,077,384,947 B / 2026-12-16 19:43:39 |
| APK SHA-256 | `a182cc4344f5fb889e37d940173680ea1d7657dda7159022a47f51bf558a0e74` |
| build record（`artifacts/apk-build-records`） | 最新记录仍为 2026-12-15，无 19:43 构建对应记录 |

说明：本轮全程只使用该已安装构建；测试前后两次核对 `lastUpdateTime` 与 APK SHA 均未变化。未从 `/data/app` 回读已安装 `base.apk` 的哈希（沿用 12-16 报告的已知限制）。

### 1.2 设备与环境

- `ro.product.model=25091RP04C`，`ro.product.device=piano`，`ro.soc.model=SM8750P`，`ro.board.platform=sun`，`ro.build.version.release=17`。
- 屏幕 2136×3200 @440 dpi；可用内存约 11.6 GB。
- 测试期间 USB 供电（`status=2`）；矩阵窗口电量 31%（00:50）→ 31%（01:50，充电中），温度 23.3 °C → 25.2 °C；结束时约 34%，22.4 °C。未观察到过热、降频或温控提示。
- 无 App 主进程 crash/ANR 记录；`dumpsys activity exit-info` 中的主进程退出均为 instrumentation/测试脚本发起的 `FORCE STOP`，worker 退出为取消时的 `SIGKILL status=9`（见 §10）。

### 1.3 已安装图像模型与超分器

图像模型目录 `/sdcard/Android/data/com.muyuchat.mca/files/image_models/` 仅有：

| 模型 | API id | family | 说明 |
| --- | --- | --- | --- |
| `sdxl_base_qnn2.28_8gen3` | `image:4e810006-9e86-475a-9edc-d25ef4d8e27b` | SDXL | 本轮全部生成测试使用 |
| `stable_diffusion_v1_5-qnn_context_binary-w8a16-qualcomm_snapdragon_8_elite_gen5_for_galaxy` | `image:106426ff-39eb-46d3-993a-9af73c23d046` | CUSTOM | 已安装，当前执行失败（§8） |

超分器目录 `files/image_upscalers/` 仅有 `RealESRGAN_x4plus_anime_6B`（`47fee9ff-c792-42f7-8346-5ec6f2fbcb2a`，17,938,799 B，SHA-256 `f872d837d3c90ed2e05227bed711af5671a6fd1c9f7d7e91c911a61f155e99da`）。

MNN Diffusion、sdcpp/FLUX.2 Klein、Sana、Qwen-Image、Anima、SD1.5 社区 QNN 等均未安装，**只能记为 `not_available`**。QNN 4x 硬件超分使用 `/data/local/tmp/mca-parity-verify/upscaler_8gen4.bin`（8,353,936 B，SHA-256 `04680cf168adde187b708403ebc1834a0c2b548a6b1e7a44e91d6ead33b16769`），仅用于 instrumentation 探针，不在生产可见超分器列表中。

### 1.4 入口与数据口径

- **生产 UI**：应用菜单/历史抽屉 → 图片工作区 → 模板卡片或自定义提示词 → 发送。UI 通过物理坐标点击 + `uiautomator dump` 确认控件，`screencap` 取截图；每次完成后从 `files/image_assets` 回读资产并核对 journal SHA。
- **Local API**：应用菜单 → 本地 API → 只开启「本机调用」，「开放端口」保持关闭；`adb forward tcp:11435 tcp:11435` 后访问 `http://127.0.0.1:11435/v1`。API key 从设备 prefs 临时读取到本机临时文件，仅用于请求头，未写入报告、证据或仓库；测试后已删除。
- **journal 为服务端事实来源**：journal 窗口为 `createdAtMs`–`updatedAtMs`（CST），`journal 活跃` 为其差值；HTTP 耗时含服务端调度/队列与 base64 传输。UI 完成提示中的 `Local Image <hhmmss>.png` 与资产文件一一对应。
- **未修改代码与测试**：本轮只读源码定位根因、只跑已有 instrumentation；未重新构建，未修改任何 `app/`、`api/`、`core/`、`feature/` 文件。
- 设备 `files/image_execution_journal` 中同时存在 12-14、12-15、12-16 的历史 journal；本报告只引用 12-17 00:50 之后创建的本轮 requestId/记录。

## 2. 执行门与完整性门

### 2.1 执行门（Execution Gate）

对每次成功运行检查：HTTP 200（或 UI 保存/资产落盘）→ journal `phase=COMPLETED` → `resolved.runtime=QNN_HTP` → 响应 `execution.nativeExecution=true`、`npuActive=true`、`qnnGraphExecution=true`、`fallback=false` → `unetExecutionCount == steps × 2`（SDXL QNN 双分支）→ 输出字节数/SHA-256 与 journal `outputArtifacts` 一致 → 输出宽高与请求一致。

| 组 | 数量 | 结果 |
| --- | --- | --- |
| SDXL 文生图矩阵（API） | 15 | 15/15 通过 |
| 生产 UI 模板（本轮新跑） | 7 | 7/7 通过 |
| 图生图 / 局部重绘（API） | 2 | 2/2 通过 |
| ESRGAN 超分（API，含 2x/3x/4x 与 1024²→2048²） | 6 次成功请求 | 6/6 通过；另 12 项负向/鉴权探针均按预期拒绝或失败 |
| SD-WebUI txt2img / img2img | 2 次成功（另重跑 txt2img 1 次） | 均通过；`/progress`、`/upscalers` 404 |
| 取消 / 恢复 | API 取消 2 次（1 次干净样本 + 1 次早期样本）+ UI 取消 1 次 + 恢复 4 次（另有 2 次早期停止/误触发样本） | 产品层取消与恢复均成功；journal 终态有延迟（§10） |
| QNN 4x tiled 硬件超分（instrumentation） | 1 | 通过 |
| 批量 `n=2` | 1 | **失败**：两张子任务 COMPLETED，但请求 502，输出丢失 |
| 非方形分辨率 | 3 | **失败**：三张子任务 COMPLETED，但请求 502，输出未返回 |
| Gen5 SD1.5 | 1 | **失败**：HTTP 500 / journal FAILED |
| 中文提示词 | 1 | **被阻断**：HTTP 503，未启动生成 |

### 2.2 完整性门（Integrity Gate）

- 15 张矩阵输出与 7 张 UI 输出均为可解码 PNG、有效 RGB、尺寸 1024×1024；无单色、全噪声、截断或损坏。
- 客观统计（完整数据见 `metrics-all.json`，仅作完整性/非退化代理，**不是语义质量门**）：

| 指标 | 矩阵 15 张范围 | UI 7 张范围 |
| --- | --- | --- |
| `luma_dynamic_range`（p98−p02，归一化亮度） | 0.796–0.951 | 0.626–0.947 |
| `luma_std` | 0.210–0.263 | 0.165–0.381 |
| `laplacian_var_255`（0–255 亮度 Laplacian 方差） | 85–778 | 37–2,344 |
| `colorfulness`（Hasler–Suesstrunk） | 5.55–77.74 | 3.06–52.00 |

说明：`single_object_color-s43` 的 Laplacian 方差仅 85（大面积纯色墙面/台面，符合画面内容）；`ui-manhua` 为黑白漫画，`colorfulness=3.06`、Laplacian 方差 2,344 均符合高对比线稿特征。低值本身不代表缺陷，但也不能作为质量通过依据。

## 3. SDXL 文生图矩阵（15/15）

### 3.1 提示词与统一参数

- seed：每类 `42`、`43`、`44`；`1024x1024`；`30 steps`；`cfg_scale=7`；`sampler=dpmpp_2m_sde`；`n=1`；`response_format=b64_json`；`task_mode=text_to_image`。
- 统一负向提示词：`blurry, low quality, watermark, text, logo, extra limbs, deformed, oversaturated, low contrast`
- 5 类正向提示词：

| 类别 | 正向提示词 |
| --- | --- |
| `single_object_color` | `A bright blue ceramic vase on a plain white table, soft studio light, centered composition, no text.` |
| `person_structure` | `A young woman standing in a sunlit room, full body, natural pose, both hands visible, soft daylight, no text.` |
| `product_count_material` | `Exactly three matte white wireless earbud cases on a light gray surface, one open with two earbuds inside, product photography, soft studio light, no text.` |
| `landscape_depth` | `A calm mountain lake at sunrise, layered misty peaks in the distance, a wooden boat in the foreground, clear reflections, no text.` |
| `multi_object_spatial` | `A red bicycle leaning against a black railing on the left, a green tram approaching in the background, a person with a yellow umbrella on the right, rainy city street at night, wet reflections, no text.` |

### 3.2 逐次结果

时间均为 CST；`活跃` 为 journal 窗口差，`HTTP` 为端到端请求耗时。

| 类别 | seed | journal 窗口 | 活跃 | HTTP | PNG 字节 | SHA-256 | request_id |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 单物体/颜色 | 42 | 00:50:10–00:53:21 | 190.9 s | 202.4 s | 1,952,275 | `33f84614e5d22d64568530a531be79def98849442dd6461d84064b9113c015f0` | `matrix-single_object_color-s42-42` |
| 单物体/颜色 | 43 | 00:53:35–00:56:44 | 188.7 s | 200.2 s | 1,794,715 | `51344b394fa1439f090057e06eae49217884138e48e02664a7803a03988632ac` | `matrix-single_object_color-s43-43` |
| 单物体/颜色 | 44 | 00:56:58–01:00:06 | 188.2 s | 199.7 s | 1,883,194 | `a49d66f737b45bf25db332a015a4a121f013056228b741798462643572dcf1b1` | `matrix-single_object_color-s44-44` |
| 人物结构 | 42 | 01:10:02–01:13:09 | 187.9 s | 199.4 s | 2,249,854 | `f1197bf56022b77e23f43d2c9f7ef21e59217f7b1c7ceb78f9a7f09031512520` | `matrix-person_structure-s42-42` |
| 人物结构 | 43 | 01:13:24–01:16:32 | 188.2 s | 199.4 s | 2,237,421 | `1e936924dd7e582b0bca1ff0136dca191529f764d246225796fe044dcc508cfb` | `matrix-person_structure-s43-43` |
| 人物结构 | 44 | 01:16:47–01:19:56 | 189.1 s | 200.4 s | 2,226,188 | `b4a1abe62caa1a6254998446ef78a7c53c2f78f98fad83c58a88d3238ab8c7b4` | `matrix-person_structure-s44-44` |
| 产品计数/材质 | 42 | 01:20:11–01:23:21 | 190.0 s | 201.2 s | 1,983,853 | `4f2e8250317de75bbe9de7e4c704eb679ffe038144edbc780b410e1fafdc729a` | `matrix-product_count_material-s42-42` |
| 产品计数/材质 | 43 | 01:23:35–01:26:43 | 188.6 s | 199.9 s | 1,964,166 | `304ec5f758c60c36667aa6d1d848b62010c9fa3ce39dd55772062ee34ced3183` | `matrix-product_count_material-s43-43` |
| 产品计数/材质 | 44 | 01:26:58–01:30:08 | 190.0 s | 201.2 s | 1,996,044 | `2bfd37e0d4a25e0ad171dd140c86bebe5ed4536b5d1022c0eaaf66a3f2b7eaec` | `matrix-product_count_material-s44-44` |
| 风景纵深 | 42 | 01:30:22–01:33:30 | 188.2 s | 199.5 s | 2,224,530 | `c01cb60323cfd4500d475462e258fa8ef26cc6be07f98698a4c7b6499da90711` | `matrix-landscape_depth-s42-42` |
| 风景纵深 | 43 | 01:33:45–01:36:55 | 190.0 s | 201.2 s | 2,225,031 | `bf2d4d4d885bd0a4b66ea6b62158c8228ed26cd60891388638074177335dd2ab` | `matrix-landscape_depth-s43-43` |
| 风景纵深 | 44 | 01:37:09–01:40:18 | 189.4 s | 200.6 s | 2,044,235 | `f91c23e3587134dee61e095014914e65ce407115f3815b1695ea5c08cf39b722` | `matrix-landscape_depth-s44-44` |
| 多物体空间 | 42 | 01:40:32–01:43:41 | 189.1 s | 200.4 s | 2,556,439 | `6a560e521fa7361fb2c99704da2066c0dba3cb993c019e301825c2c396a012dd` | `matrix-multi_object_spatial-s42-42` |
| 多物体空间 | 43 | 01:43:55–01:47:03 | 187.7 s | 199.0 s | 2,581,486 | `cf013538a7a9eb21f19e9dd33df6e9bba6b144f4c6438b09b6f2efa8767b1e8b` | `matrix-multi_object_spatial-s43-43` |
| 多物体空间 | 44 | 01:47:18–01:50:26 | 188.1 s | 199.6 s | 2,506,081 | `f67025dbb23ec2f046eac2641758fa427cf1d2145bef0c04ff1678b6be04baf8` | `matrix-multi_object_spatial-s44-44` |

- 矩阵窗口：00:50:10–01:50:26；「单物体/颜色」与「人物结构」之间约 10 分钟间隔为测试脚本/设备交互停顿，非生成耗时。
- 15/15 全部 `COMPLETED`，无失败、无超时、无回退；`unetExecutionCount=60`、`profileId=generic.compat.qnn_htp.sdxl`、`modelFingerprint=f34b01b337473a2c2b172e14a7694ebb225bbb2192226bde71c00eb6a63b7c19` 全部一致。
- 每张实际返回的 `data[0]` 均为 `mime_type=image/png`、`width=1024`、`height=1024`、`seed` 匹配；PNG 解码后 SHA-256 与 journal `outputArtifacts[0]` 一致，字节数一致。
- 接触表：`matrix-contact-sheet.jpg`（5 行 × 3 列，带中英文类别与 seed 标签）；逐张 512 px 预览见 `previews/` 选中项，完整单张 512 px 缩略图保留在测试机临时目录，未入 git。

## 4. 生产 UI 模板（本轮新跑 7/8）

### 4.1 逐模板结果

模板切换不会重置 seed，因此本轮 7 次全部为 seed 43；参数为 1024×1024、30 steps、CFG 7、`dpmpp_2m_sde`。每次 UI 完成提示均为 `已生成图片并保存到图片库：Local Image <hhmmss>.png`，随后从 `files/image_assets` 回读资产并核对 SHA。

| 模板 | journal 窗口 | 活跃 | PNG 字节 | SHA-256 | request_id |
| --- | --- | --- | --- | --- | --- |
| 液态金属花园（`jinshu`） | 03:02:23–03:05:28 | 184.6 s | 2,246,621 | `c9458d8c2b26e7cdb824e573b612782f837800681817d0cf18ec01fdf282ffad` | `ui-img-f16be6f2-0324-459a-8d40-77ef7ba7faad` |
| 山海便签（`shanhai`） | 02:23:27–02:26:29 | 182.2 s | 2,393,000 | `be989642de0d9e9afd9fc4631938a9ee9761489b3c76555f398f0ffa868d619a` | `ui-img-fa641dfa-190c-4e4f-9d60-08a0404298ab` |
| 纸雕分身（`zhidiao`） | 02:26:50–02:29:53 | 182.6 s | 2,010,770 | `99abc4a091089526a27aa66734e7f422bddabb7bb56a4f2927e136a2ab8cf5d2` | `ui-img-0225e986-be01-4ad1-97ed-413c8e766c5a` |
| 旅行手帐（`lvxing`） | 02:41:22–02:44:26 | 183.9 s | 2,589,412 | `9adc4ba9fb6c51a74b9b9e5d22edb9fb2be95edcf1bc43110428b9a5e4c3cdd1` | `ui-img-77b90782-c286-445d-8064-31032b2b381c` |
| 未来城市（`weilai`） | 02:30:13–02:33:16 | 182.5 s | 2,426,130 | `67f1e7c8dfb7b30d68111b3610418208ffc334e33fe2a625fc28ff9ed61d9295` | `ui-img-dbb712a8-fa6c-4be5-9fa0-70b469641c02` |
| 黑白漫画感（`manhua`） | 02:46:51–02:49:55 | 183.7 s | 1,557,060 | `e2df4ef8c5993371df66b7e441f22df9585cffa4681c2b175f3fe1bb7665bcb4` | `ui-img-fb5d3a87-8c7f-4972-af29-88ddb4d52372` |
| 陶瓷甜点（`taoci`） | 02:33:37–02:36:40 | 183.0 s | 2,019,009 | `c3615782bb7b8a83091e084d578ac2006e5b65d4d093db9f6792efe6bfbe8e17` | `ui-img-daaaba53-46fc-46f5-b060-ed11af3ea13f` |

全部 7 次：`phase=COMPLETED`、`runtime=QNN_HTP`、`fallback=false`、`unetExecutionCount=60`、`profileId=generic.compat.qnn_htp.sdxl`；资产回读 SHA 与 journal `outputArtifacts[0]` 一致；输出尺寸 1024×1024。7 次运行均新增 1 个 `local-image-*.png` 资产，`files/image_assets` 总数由 7 增至 14；未单独核对系统相册/MediaStore 条目。

正向提示词（界面输入，来自模板卡片；负向词见对应 `journals/ui-*.json` 的 `requested.negativePrompt`）：

| 模板 | 正向提示词 |
| --- | --- |
| 液态金属花园 | `luminous blue-white liquid metal garden, flowing chrome blossoms, polished silver petals, soft studio lighting, delicate cinematic 3D render, shallow depth of field, pristine reflective surfaces, elegant futuristic atmosphere` |
| 山海便签 | `mountain and sea sticky-note collage, misty blue ink-wash painting style, embossed paper texture, layered memo cards, tranquil distant landscape, soft fog, delicate brushwork, harmonious balanced composition` |
| 纸雕分身 | `paper-cut character portrait, layered pale blue background, glowing blue pencil accent, delicate cut-paper shadows, crisp clean silhouette, dreamy studio lighting, minimal elegant illustration, subtle paper grain` |
| 旅行手帐 | `travel journal collage, mountain and sea vista, warm analog film tones, vintage paper ticket and map layers, sunlit horizon, nostalgic handmade texture, rich layered composition, gentle photographic grain` |
| 未来城市 | `glass-domed futuristic city, blue-white soft lighting, lush green plants along clean boulevards, soaring transparent architecture, morning mist, optimistic sci-fi atmosphere, detailed wide cinematic 3D render` |
| 黑白漫画感 | `black and white comic illustration, small hand-drawn robot character, bold clean ink lines, white background, expressive pose, retro manga style, strong visual hierarchy, no text, crisp monochrome artwork` |
| 陶瓷甜点 | `delicate pale blue ceramic dessert, pastel glaze, soft morning window light, minimalist still life photography, gentle shadows, smooth porcelain texture, airy elegant styling, high-end food photography` |

负向提示词（`ui-templates-summary.json` 与各 `journals/ui-*.json` 留有原文）：

| 模板 | 负向提示词 |
| --- | --- |
| 液态金属花园 | `blurry, low quality, distorted geometry, warped metal, misshapen flowers, oversaturated colors, harsh shadows, watermark, text, logo, jpeg artifacts` |
| 山海便签 | `sharp harsh edges, overly bright, low contrast, smudged notes, illegible handwriting, cluttered layout, blurry, watermark, text, logo, jpeg artifacts` |
| 纸雕分身 | `low resolution, blurry edges, torn paper fragments, distorted face, harsh shadows, oversaturated colors, text, watermark, logo, messy composition` |
| 旅行手帐 | `cold blue cast, washed-out colors, cluttered layout, unreadable text, low quality, blurry, watermark, logo, oversaturated highlights, harsh contrast` |
| 未来城市 | `dark grungy dystopia, neon overload, smog, low quality, blurry, warped buildings, text, watermark, logo, overcrowded scene, harsh shadows` |
| 黑白漫画感 | `color, text, speech bubbles, sound effects, watermark, noise, blurry, awkward anatomy, broken linework, low quality, gray gradient` |
| 陶瓷甜点 | `harsh shadows, overexposed, dull colors, cracked ceramic, messy background, text, watermark, logo, low quality, blurry, plasticky texture` |

### 4.2 自动化与目视观察

- 模板 2「晨光工作岛」本轮未复跑；12-16 报告 B2（seed 42）与 C（seed 43）均为同一构建、同一模板、同参数下的完成记录，可直接引用。模板 1「液态金属花园」旧报告 A 为上一构建 seed 42，本轮 `jinshu` 为当前构建 seed 43。
- 「黑白漫画感」首次模板点击未选中（输入框为空），连续两次点击后成功；属于自动化点击/界面选中时序问题，未复现为产品缺陷。
- 7 模板接触表：`ui-templates-contact.jpg`；结果页截图示例：`ui-jinshu-result.jpg`（含提示词、输出图、保存提示 `Local Image 030538.png`）。
- 单审阅者目视：`jinshu`、`zhidiao`、`lvxing`、`manhua`、`weilai`、`taoci` 与模板语义基本一致；`shanhai` 呈现蓝白水墨山水/雾气/圆月，**未见明显“便签纸/拼贴/浮雕纸层次”元素**，属提示词部分偏离（非执行失败）。详见 §15。

## 5. 图生图与局部重绘（API）

输入均为矩阵 `single_object_color-s42.png`（SHA-256 `33f84614e5d22d64568530a531be79def98849442dd6461d84064b9113c015f0`，1,952,275 B，1024×1024）。请求使用 OpenAI 兼容的 `/v1/images/generations`，`task_mode=img2img|inpaint`，响应为 `b64_json`。

### 5.1 图生图（img2img）

- request_id：`matrix-img2img-vase-swan-45`；prompt：`A white ceramic swan sculpture on a plain white table, soft studio light, centered composition, no text.`；negative 同上矩阵；`strength=0.65`；30 steps；CFG 7；`dpmpp_2m_sde`；seed 45。
- HTTP 200，端到端 151.1 s；journal 02:06:14–02:08:34，活跃 139.6 s；`phase=COMPLETED`、`taskMode=img2img`、`runtime=QNN_HTP`、`nativeExecution=true`、`npuActive=true`、`qnnGraphExecution=true`、`fallback=false`、`unetExecutionCount=60`。
- 输出 2,031,556 B，1024×1024，SHA-256 `3cb29b5f4e9d2a2c31734f5295c680491c6c570b1bde9f28ab3bf0fb6ca13d4a`，与 journal 一致。
- journal `requested.productInput.inputImage.sha256` 与输入一致；`maskImage=null`；`nativeEffective.taskMode=img2img`、`maskImageExecutionCount=0`。
- 定量：与输入逐像素平均绝对差 12.2/255（p99=134），全通道完全相同像素仅 0.159%——确实重新生成了画面，而非原图回传。
- 单审阅者目视：蓝色花瓶被保留，瓶口处生成了白色天鹅/羽翼造型；提示词只要求“白瓷天鹅摆件”，**未要求保留蓝瓶**，属提示词忠实度偏差；img2img 管线本身工作正常。

### 5.2 局部重绘（inpaint）

- request_id：`matrix-inpaint-vase-daisies-46`；prompt：`A blue ceramic vase with a bouquet of white daisies, soft studio light, centered composition, no text.`；negative 同上；`strength=0.85`；30 steps；CFG 7；`dpmpp_2m_sde`；seed 46；mask 为 1024×1024 黑底白椭圆（白=重绘，符合 QNN `white_repaint_black_preserve` 约定；白区占 21.91%，mask SHA-256 `c1f49b3d9f8c4798762b302c720454be71d6cc78c4e7543cf31ef6b80beff107`）。
- HTTP 200，端到端 183.0 s；journal 02:09:30–02:12:21，活跃 171.5 s；`phase=COMPLETED`、`taskMode=inpaint`、`runtime=QNN_HTP`、`fallback=false`、`unetExecutionCount=60`。
- 输出 1,968,927 B，1024×1024，SHA-256 `f266add80f6f11da2d4249baecc5ec7fa22ca945791e9d516c4c355684cd1ca9`，与 journal 一致。
- journal `requested.productInput.inputImage.sha256` 与输入一致，`maskImage.sha256` 与 mask 文件一致；`nativeEffective` 关键字段：
  - `maskImageExecutionCount=1`、`maskImageRepaintPixelCount=229729`、`maskImageLatentRepaintPixelCount=3709`；
  - `inpaintTopology=latent_blend_4`、`inpaintPreserveStepCount=26`、`inpaintLatentBlendCount=26`、`inpaintSourceEncoderExecutionCount=1`；
  - `inpaintFinalMode=per_step_source_latent_blend_then_final_vae_laplacian_pixel_blend`、`inpaintPixelBlendLevels=7`；
  - `inpaintMaskConsumed=true`、`inpaintUnmaskedPreservationApplied=true`、`inpaintPixelBlendApplied=true`。
- 定量：mask 外平均绝对差 0.25/255（p99=5，max=42，84.44% 像素完全相同）；mask 内平均绝对差 36.57/255。
- 单审阅者目视：蓝瓶保留，瓶口处生成一束白色雏菊，mask 外大体保留，边缘可见过渡混合；提示词语义基本满足。

## 6. ESRGAN 超分（Local API）

### 6.1 成功请求

接口：`POST /v1/images/upscale`（别名 `/upscale`），Bearer 鉴权；`scale` 2–4；`upscaler` 可选（不传时选择已选中的 `RealESRGAN_x4plus_anime_6B`）。journal 的 `requested/resolved.operation=ESRGAN_UPSCALE`，`resolved.runtime=STABLE_DIFFUSION_CPP`（不是 `QNN_HTP`；该超分器的生产路径是 sdcpp 运行时，符合当前实现）。

| 输入 | scale | HTTP | journal 活跃 | 输出 | 字节 | SHA-256 |
| --- | --- | --- | --- | --- | --- | --- |
| 128×128 合成红圆蓝底 | 2x | 13.6 s | 12.7 s | 256×256 | 19,367 | `8fe309b72f9368df7f280fed6623b6567ea5a1f08613996fdfa9310063f5de88` |
| 同上 | 3x | 13.6 s | 12.7 s | 384×384 | 33,534 | `f5523177f9bae4670926c9ca181eb624846cdcdfef2c438cb1ddb5fb90195f9e` |
| 同上 | 4x | 13.8 s | 12.5 s | 512×512 | 79,833 | `5bf050cbce145e16dc8d8ca6558f5370aeaf6fbf55cc5cf104ccae8973887e93` |
| 同上（不传 `upscaler`） | 2x | 13.8 s | 12.5 s | 256×256 | 19,367 | `8fe309b7…`（与指定 upscaler 的 2x **同一 SHA**） |
| 同上（`/upscale` 别名） | 2x | 未单独记录 | 未单独记录 | 256×256 | 19,367 | `8fe309b7…`（同上；`upscale-alias-probe.json`） |
| 1024×1024 矩阵 s42 输出 | 2x | 329.3 s | 328.0 s | 2048×2048 | 1,774,894 | `ecd6c7724a72ecb67212572ee297f299065fe5de51e9491f0bdd3737e27858cf` |

- 128² 输入 SHA-256 `1827af2c3aa1d3468e5cd8b6ca9b531147269e322b0432c7494309ea478d10d1`；1024² 输入 SHA-256 `33f84614…`，journal `requested.input.sha256` 均匹配。
- 1024²→2048² 输出缩回 1024 后与输入平均绝对差 2.5/255（p99 较小，未计算），说明超分保留内容而非替换。
- 各 journal：`COMPLETED`、`upscaler.id=47fee9ff-c792-42f7-8346-5ec6f2fbcb2a`、`tileSize=128`、`threads=5`；`resolved.input/output` 与产物一致。
- 1024²→2048² 耗时约 328 s，明显高于 128² 的 12.5–12.7 s，符合 ESRGAN 分块复杂度；未测 3x/4x 大图（`not_run`）。

### 6.2 负向与鉴权

| 请求 | 结果 |
| --- | --- |
| 缺少 `image` | 400 `invalid_input_image`（`image is required: a base64 string or an image data URL.`） |
| `scale=1` / `scale=5` | 400 `unsupported_scale`（`scale must be an integer from 2 to 4.`） |
| 坏 JSON | 400 `invalid_json` |
| 无 Bearer key | 401 `unauthorized` |
| 空 `image` 字符串 | 400 `invalid_input_image` |
| 非法 base64 data URL（`data:image/png;base64,AAAA`） | 500 `image_upscale_failed`（`input image format is invalid or unsupported.`） |
| 不存在的绝对路径 / `file:` 路径 / 裸 `data:image` | 500 `image_upscale_failed`，错误信息却为 `Unsupported image input reference scheme: data. Use data:image, content:, file:, or an absolute readable path.` |

最后一行是**低优先级错误信息缺陷**：对 `data:image/png;base64,...` 解析失败时，后续回退路径把已带 `data:` 的字符串当作输入引用再次解析，报出与实际输入不符的 scheme 提示；错误码 500（`image_upscale_failed`）而非 400，也不够准确。输入确实非法时仍被拒绝，不算功能放行。

### 6.3 QNN 4x tiled 硬件超分（instrumentation 探针）

`ImageParityDeviceTest#qnnHtp4xTiledHardwareUpscalerExecutesOnSnapdragon8EliteNpu` **PASS**（`Time: 1.411`，`am instrument` 总耗时约 2.9 s）。证据：`qnn-upscale-audit.json`、`qnn-upscale-960.png`（546,193 B）、`instrumentation/image-upscaler-qnn-4x.txt`。

- 4x：240×240 → 960×960；`elapsedMs4x=941`；输出 546,193 B，SHA-256 `eb0b90e34c4d4a26f316d14f820652e38daf97fade8cc2d0b6c5a2e262de443c`；`runtime=QNN_HTP`、`operation=QNN_HTP_UPSCALE`、`nativeScale=4`、`physicalComputeCount=4`、`physicalTileComputeCount=4`、`tiledExecution=true`、`fallback=false`、`ok=true`、`nativeExecution=true`。
- 2x：128×128 → 256×256；`physicalComputeCount=1`、`postResizeApplied=true`、`tiledExecution=false`、`elapsedMs=468`；验证了固定 4x 原生图 + 后缩放到 2x 的分支。
- 该 QNN 超分器仅测试/探针使用（`/data/local/tmp/mca-parity-verify/upscaler_8gen4.bin`），**不是**生产 API/UI 的可见超分器；UI 相册放大的生产路径是 ESRGAN，本轮未跑 UI 放大（`not_run`）。

## 7. SD-WebUI 兼容接口

原生支持（`mca_peer_host=true`），全部端点需 Bearer key；与 12-16 报告一致。同时验证了 `/v1/mca/peer/*` 与兼容层。

### 7.1 发现端点

| 端点 | 结果 |
| --- | --- |
| `GET /sdapi/v1/sd-models`（无 key） | 401 `unauthorized` |
| `GET /sdapi/v1/sd-models`（带 key） | 200，2 个模型，`title`/`filename` 含显示名 + `[image:uuid]`，`model_name=image:<uuid>` |
| `GET /sdapi/v1/options` | 200，`sd_model_checkpoint` 为第一模型标题，`mca_peer_host=true`；仅最小字段集 |
| `GET /sdapi/v1/samplers` | 200，10 个 sampler：DPM++ 2M、DPM++ 2M Karras、DPM++ 2M SDE、DPM++ 2M SDE Karras、Euler a、Euler、DDIM、LCM、PLMS、Flow Match Euler（含 aliases） |
| `GET /sdapi/v1/progress` | **404 `not_found`**（未实现） |
| `GET /sdapi/v1/upscalers` | **404 `not_found`**（未实现） |
| `GET /v1/mca/peer/models` | 200，2 个模型（`selected=false`）、`upscalers=[{RealESRGAN_x4plus_anime_6B, selected=true}]`、`selected_model=null` |
| `GET /v1/mca/peer/status` | 200，`busy=false`、`busy_code=idle`、`active_image_requests=0`、`phase=idle` |
| `POST /v1/mca/peer/stop`（无活跃） | 200 `{"object":"mca.peer.stop","cancelled_image_requests":0}` |
| `GET /v1/images/textual-inversions` | 200 空列表 |

### 7.2 txt2img

- **首次运行 `matrix-sdwebui-txt2img-53`**：HTTP 200，端到端 91.2 s；journal 03:12:47–03:14:06，活跃 79.8 s；1024×1024、10 steps、seed 53、`DPM++ 2M SDE`、`unetExecutionCount=20`、`QNN_HTP`、无 fallback；输出 `sdwebui-txt2img-53.png`，2,221,769 B，SHA-256 `10413053e22e1a86fb5363ca047c2f3d90030ee138023ed569fabef810b58c48`。因测试脚本后处理 `NameError`，该次 response JSON 未保存，**提示词文本没有留存**（不臆测）；输出为木桌上黄色杯子，不作语义判定。
- **复跑 `matrix-sdwebui-txt2img-55`**：为补全可复现响应而重跑（同接口、同参数规模）。HTTP 200，端到端 91.4 s；journal 04:51:45–04:53:05，活跃 79.9 s；`QNN_HTP`、`unetExecutionCount=20`、无 fallback。请求 prompt=`A red ceramic teapot on a wooden table, soft morning light, simple composition, no text.`、negative=`blurry, low quality, watermark, text`、1024×1024、10 steps、seed 55、`sampler_name="DPM++ 2M SDE"`、`batch_size=1`、`n_iter=1`。输出 `sdwebui-txt2img-55-0.png`，1,937,795 B，SHA-256 `c1478d5f9f164ff0508a53681041e73adc461f84a104be7a684e4fa1d363d0c7`；响应 `images[0]` 为裸 base64 PNG，解码后 SHA 与 journal 一致；`info` 为字符串化 JSON，包含 prompt/negative_prompt/seed/width/height/steps/cfg_scale/sampler_name/sd_model_name/mca_request_id；`parameters` 为请求对象镜像。
- 单审阅者目视（55）：红色陶瓷茶壶、木桌、窗光；与提示词一致。
- **低优先级兼容缺口**：55 未传 `override_settings.sd_model_checkpoint` 时，`info.sd_model_name` 为空字符串；而 54 传了 `override_settings` 则为 `image:<uuid>`。journal 中 `modelName` 正常，属 `info` 兼容字段填充不一致。

### 7.3 img2img 与并发 busy

- `matrix-sdwebui-img2img-54`：HTTP 200，端到端 81.6 s；journal 03:18:58–03:20:07，活跃 69.6 s；1024×1024、10 steps、seed 54、`denoising_strength=0.6`、`DPM++ 2M SDE`、`unetExecutionCount=20`、`QNN_HTP`、无 fallback；`init_images[0]` 使用矩阵 s42 原图（journal 中 `inputImage.sha256=33f84614…`，strength 0.6）。输出 2,082,845 B，SHA-256 `b499447ddec9ddb8984bce38a98736fc5719c4c3cbced82cedfce481f90d51e9`；`info` 含 `mca_request_id=matrix-sdwebui-img2img-54`、`sd_model_name=image:4e810006-…`。响应 `parameters` 回显 `init_images`（约 2.6 MB base64）与 `override_settings`；证据目录中已剔除 base64，仅保留字段结构、大小与输出 SHA。
- **并发 busy**：在 img2img 运行期间并发提交 OpenAI 格式 `/v1/images/generations`，立即返回 409 `image_generation_busy`、耗时 0.1 s；另有专项复测：请求 A（`matrix-busy-64-a`，10 steps）运行中提交请求 B（`matrix-busy-65-b`），B 0.1 s 返回 409，A 随后 HTTP 200、90.3 s 完成（2,033,984 B，SHA-256 `064513ef71965f96d0ede3da2a4fcdc3abfb30bfa88d8a66a84e018414cf4b26`，journal 活跃 79.1 s，`QNN_HTP`、无 fallback）。
- SD-WebUI 负向：无 `prompt` → 400 `invalid_prompt`；img2img 无 `init_images[0]` → 400 `invalid_input_image`。
- 未覆盖：`n_iter`、`batch_size>1`、`mask`（SD-WebUI inpaint）、`override_settings` 除 checkpoint 外的字段、`/sdapi/v1/progress` 轮询（未实现）、`/sdapi/v1/upscalers`（未实现）。

## 8. Gen5 SD1.5（已安装、当前失败）

- 请求：`model=image:106426ff-39eb-46d3-993a-9af73c23d046`，512×512、20 steps、`pndm`、CFG 7、seed 48、`task_mode=text_to_image`（请求体与 SDXL 同构，仅模型/尺寸/步数/采样器不同）。
- 结果：HTTP **500**，2.5 s，`code=generation_failed`，message：
  `QNN contextCreateFromBinary failed: QNN_CONTEXT_ERROR_CREATE_FROM_BINARY: Failure to create context from binary (0x138d). The context binary may not match this device's QNN runtime, target SoC, or SDK version. Rebuild or download a QNN bundle compiled for the device runtime before enabling NPU image generation. QNN deviceCreate succeeded with default config.`
- journal（`journals/gen5-sd15-500-failed.json`）：`FAILED`、`errorCode=GENERATION_FAILED`、02:13:39–02:13:40、活跃 1.5 s、`runtime=QNN_HTP`、`fallback=false`、`unetExecutionCount=58`、`profileId=generic.compat.qnn_htp.sd15`、`modelFingerprint=3935cc6613b059118f6e81be2d68a169abcb6160adb0f28dd7a28bc8b667a776`，无输出。
- 历史对照：12-15 同一包曾失败于 `QNN CLIP tokenizer returned 0 IDs; expected 154`；现在变为 `0x138d` context create 失败。**结论是当前构建/设备上该包执行失败（`execution_failed`）**，不能写成“不支持”；Gen5 UI 本轮未跑（`not_run`）。
- 未尝试重新下载/替换 Gen5 bundle，也未做其他 QNN 包/设备对照。

## 9. 中文提示词与 Hy-MT2

- `matrix-zh-prompt-59`：prompt=`一只白色瓷杯放在木桌上，柔和晨光，简洁构图，无文字。`，1024×1024、30 steps、seed 59。HTTP **503**，0.2 s，`code=image_prompt_translation_unavailable`，message：`Hy-MT2 离线翻译未能完成（BUNDLE_UNAVAILABLE），原始提示词已保留，尚未启动图片生成。请检查翻译模型后重试。`
- UI 图片页顶部显示「图片提示词翻译 · Hy-MT2 未安装」；本地翻译 bundle 不存在（`OfflinePromptTranslation` 返回 `BUNDLE_UNAVAILABLE`）。
- 结果：中文提示词在 API 被拒绝且**未启动生成**；按代码设计，中文 prompt 需要先经 Hy-MT2 离线翻译，翻译失败即返回 503（`LocalImagePromptPreparation.kt`）。这是**能力被翻译模型缺失阻断（`not_available`）**，不是 SDXL 引擎失败。未测试中文 UI 输入；在安装/补齐 Hy-MT2 bundle 之前，不能声称支持中文提示词。

## 10. 取消、worker 恢复与生命周期

### 10.1 API 取消（干净样本）

- `matrix-cancel-clean-58`：text2img，1024×1024、10 steps、seed 58。请求开始约 8 s 后 `POST /v1/generate/stop {"request_id":"matrix-cancel-clean-58"}`（0.3 s）→ 200 `{"stopped":true,"request_id":"matrix-cancel-clean-58"}`；生成请求在 8.3 s 后返回 **409 `image_generation_cancelled`**（`Local API generation was stopped by the client.`）。
- journal 最终：`INTERRUPTED`、`errorCode=WORKER_INTERRUPTED`、`cancellationRequested=true`、`step=0/10`、无输出；窗口 03:50:21–03:53:15（活跃 174.3 s）。`dumpsys activity exit-info` 显示 `com.muyuchat.mca:local_image` 于 03:50:28 被 `SIGNALED status=9` 终止。
- 即：**客户端约 8.3 s 即拿到取消响应，但 journal 直到约 174 s 后才变为终态**；终态改写时刻与下一次 worker 启动/恢复动作对齐，符合 `LocalImageWorkerService.recoverInterruptedExecutions()` 的路径（service `onCreate` 时扫描非终态 journal，worker PID 不存活则改写为 `INTERRUPTED / WORKER_INTERRUPTED`）。
- 更早样本同样观察到该延迟：`matrix-cancel-49`（30 steps，02:15:01–02:17:11，活跃 130.6 s，`INTERRUPTED`，`journals/early-cancel-49-interrupted.json`）、`matrix-val-steps10`（被误触发后停止，02:19:17–02:23:27，活跃 249.1 s，`INTERRUPTED`，`journals/early-stop-steps10-interrupted.json`）。

### 10.2 UI 取消

- 在模板 1「液态金属花园」seed 43 运行期间点击「停止生成」（物理坐标 2007,2928；UI 自报按钮 bounds `[1980,2901][2035,2956]`）。
- UI 立即显示 **「已取消 / 已取消图片生成 / 按原参数再生成」** 并保留提示词；截图 `ui-cancel2-after.jpg`。
- 请求 `ui-img-7552c7da-87e4-498a-9482-664e1bab755c`：journal 创建 03:59:49，worker 于 04:00:00 被杀（`local_image` SIGKILL status=9）；03:59:52 点击停止，04:03:20 轮询仍为 `SAMPLING step=0/30 cancel=true`；最终 journal `INTERRUPTED / WORKER_INTERRUPTED / cancellationRequested=true`，`updatedAtMs=04:04:04`（活跃 254.9 s）。04:04:04 恰为后续恢复任务开始时刻，与 worker 启动时对账一致。
- 截图时间 04:03:24 时 UI 已明确显示取消；即**产品层取消反馈即时可用**，延迟仅出现在 journal 终态持久化。

### 10.3 取消后的恢复

| 恢复运行 | 触发场景 | HTTP | journal 活跃 | 输出 | 结论 |
| --- | --- | --- | --- | --- | --- |
| `matrix-recovery-50c` | 取消 `matrix-cancel-49` 后 | 200，68.7 s | 57.3 s（img2img，10 steps） | 2,148,801 B，SHA `7a3eed1c7415dceea65e64e965781fab56131eb84dbf1862843e76df3ba180df`（`journals/early-recovery-img2img-50c.json`） | 通过 |
| `matrix-recovery-clean-59` | 取消 `matrix-cancel-clean-58` 后 | 200，90.3 s | 79.0 s（10 steps） | 2,042,394 B，SHA `e84f8d5886a1e8656ac97b4df1e124de60ec64b80d085c29d1af73a91548cff8` | 通过 |
| `matrix-recovery2-52` | 早期 `neg-n2-batch` 超时被停止后 | 200（耗时未单独记录） | 80.1 s（10 steps） | 1,872,670 B，SHA `4e708fbf62b14d2fc6359e500be8405907f9cd8b7a51597d219b34d714925483`（`journals/early-recovery-52.json`） | 通过 |
| `matrix-recovery-after-uicancel-63` | UI 取消后 | 200，90.1 s | 78.8 s（10 steps） | 2,081,815 B，SHA `d752bbf511170482f027029e8f54bbfec67df846efa39156c6aed0b88607e9db` | 通过 |

- 4 次恢复均为 `QNN_HTP`、`nativeExecution=true`、`npuActive=true`、`qnnGraphExecution=true`、`fallback=false`、`unetExecutionCount=20`（10 steps × 2），输出 SHA 与 journal 一致。
- 结论：取消后的 worker 清理与恢复可用；取消后同一 `:local_image` 进程重建、新请求正常完成。

### 10.4 生命周期观察

- 取消后 worker 被 SIGKILL 而非协作退出；journal 终态由下次 worker `onCreate` 对账补写，导致取消样本在取消后一段时间内仍显示 `SAMPLING/CONDITIONING`（非终态）。
- 测试期间曾出现一次 UI 无响应/“正在停止本机 API…”残留，`am force-stop` + 重启后恢复；未定位根因，作为操作性观察记录（12-16 报告亦有类似现象）。本轮无 App 主进程 crash/ANR；instrumentation 多次 force-stop 属测试行为。
- 未验证：App 进程被杀/重启后的 journal 对账窗口、`CANCELLED` 终态（实际看到的是 `INTERRUPTED/WORKER_INTERRUPTED`）、连续取消与快速重启。

## 11. 批量 `n=2`（高优先级缺陷）

- API 能力声明：SDXL `max_batch_count=1`；但输入校验允许 `n in 1..8`（`ImageGenerationApiInputValidation.kt` 中 `MAX_IMAGE_COUNT=8`）。实测 `n=0` → 400 `unsupported_image_count`，**`n=2` 被接受并真实执行**。
- `matrix-batch2-57`：text2img，prompt=`A small red apple on a white table, soft light, no text.`，1024×1024、10 steps、seed 57、`n=2`。
- 实际行为：
  - 03:32:17 生成子任务 `matrix-batch2-57-batch-000`（seed 57），03:33:38 完成，`COMPLETED` 10/10，1,787,393 B，SHA-256 `bfa0c5f1184d7568ee17ae38ef52d1106faf89f4a9f9a6702e06cfd5cba2ca0a`，活跃 80.8 s；
  - 03:33:40 生成子任务 `matrix-batch2-57-batch-001`（seed 58），03:34:59 完成，`COMPLETED` 10/10，1,839,561 B，SHA-256 `5db171701ec3549cb69f7693940aead6f7d4053541ff17f41a1bffc5b46fa115`，活跃 79.1 s；
  - 03:35:11（请求开始后 172.5 s）主请求返回 **HTTP 502**，`code=prompt_processing_execution_mismatch`，message=`prompt_processing is not bound to the profile and prompts executed by the image worker.`；
  - 两个输出曾写入 `cache/local_image_worker_results/`，随后在恢复/清理中被删除，未进入 `files/image_assets`，也未返回客户端。
- 结论：`n>1` 与 `max_batch_count=1` 声明不一致；要么应按声明拒绝 `n>1`，要么应完整返回批量结果。当前“执行完成两张 → 502 → 输出全部丢失”的行为破坏 OpenAI/LangChain 客户端预期，且浪费约 160 s 算力。
- 早期 `neg-n2-batch-000`（30 steps）同样只执行了第一张子任务后被测试侧停止；其 journal 后续被对账为 `INTERRUPTED / WORKER_INTERRUPTED`，不作为 `n=2` 完整结果。

## 12. 非方形分辨率（高优先级缺陷）

三次请求均通过参数校验并真实完成生成，但主请求返回 **HTTP 502 `image_control_mismatch`**（`Native task_mode does not match the request.`），客户端拿不到图：

| request_id | 请求尺寸 | steps | seed | HTTP | journal 窗口 / 活跃 | journal 状态 | 未返回的输出 | 输出 SHA-256 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `matrix-non-square-60` | 768×1024 | 30 | 60 | 502，206.0 s | 03:36:31–03:39:46 / 194.8 s | `COMPLETED` 30/30 | 1,560,173 B | `93543821922d797f614138cd44252c180fc9de85f273b79e0b5d65bff97fdca3` |
| `matrix-nonsquare-steps10-61` | 768×1024 | 10 | 61 | 502，98.1 s | 03:41:51–03:43:18 / 86.9 s | `COMPLETED` 10/10 | 1,347,364 B | `be6d8100a8b87d8a821b14cfd7d6359974b90dd91dc03f82e2b12fe3f4d5aacd` |
| `matrix-nonsquare-tall-62` | 1024×768 | 10 | 62 | 502，97.6 s | 03:43:31–03:44:57 / 86.5 s | `COMPLETED` 10/10 | 1,372,047 B | `78868e3f4ecbc6a1d2dcc460c6141c4172cd7883b2bc7d839923cb0054ad91cb` |

- 提示词（三次相同）：`A red bicycle leaning against a wooden fence, soft daylight, no text.`；journal `requested/resolved` 的 `width/height` 保留为请求的 768×1024 / 1024×768，`resolved.runtime=QNN_HTP`、`unetExecutionCount=60` 或 `20`、`fallback=false`。
- **根因定位（静态代码路径与报错一致）**：SDXL QNN 非方形请求在 `LocalImageGenerationQnnPreparation.kt` 中经 `LocalImageQnnAspectPadAdapter` 改写为固定 1024×1024 画布的 `INPAINT`（padded source + padded mask，生成后按目标几何裁剪，`LocalImageGenerationQnnExecution.kt` 的 `cropPngBytes`）；而 API 证据校验 `validateRequestedControlEvidence`（`ImageGenerationApiRequestEvidenceValidation.kt`）直接把 `nativeEffective.taskMode` 与原始请求的 `text_to_image` 比较，第一处即 `reject("image_control_mismatch", "Native task_mode does not match the request.")`。本次报错文本与该第一处检查完全一致。**观察层面可确认的是 native task 与请求不一致导致 502；aspect-pad 改写路径是最高嫌疑根因，但 502 响应未回传执行证据，因此未在服务端直接读取 nativeEffective 值，结论按“高度指向”表述。**
- 影响：尺寸校验允许非方图（8 的倍数、64–8192）且生成完成，但输出永久不可用；每次浪费约 87–195 s 算力与一次完整采样。另：即使绕过该 502，aspect-pad 的 INPAINT 语义（灰度 pad 区域）是否满足 text2img 质量预期也需单独验证。
- 未测非方形在 UI/其他模型/其他 task（img2img/inpaint）下的行为；未测方形但非 1024 的尺寸（如 512×512、768×768）是否也触发该路径。

## 13. API 表面、鉴权与负向

### 13.1 端点与模型能力

- `GET /health` → 200 `{"status":"ok","name":"MuYu Chat Agent"}`。
- `GET /v1/models` → 200，**无需 key**；返回 11 个模型，其中 2 个 `type=image_generation`（完整 id 带显示名前缀，`aliases` 含 `image:<uuid>`；调用用 `image:<uuid>` 正常）。`/v1/models` 在 `LocalApiCapabilityRegistryEndpoints.kt` 中注册为 `authRequired=false`，是既有设计，不是漏洞。
- SDXL 能力：`family=SDXL`、`task_modes=[text_to_image,img2img,inpaint]`、`max_batch_count=1`、`live_preview=false`、`ultrafix=true`（1024–2048，64 倍数，tile 1024）、`supported_samplers=[euler,euler_a,dpmpp_2m,dpmpp_2m_sde,lcm]`、`defaults.size=1024x1024/steps=30/cfg=7/sampler=euler`。
- Gen5 能力：`family=CUSTOM`、`task_modes=[text_to_image]`、`max_batch_count=1`、`live_preview=true`、`defaults={512x512,20,7,pndm}`、`supported_samplers=[dpmpp_2m,dpmpp_2m_sde,euler,euler_a,ddim,lcm,pndm]`。
- `GET /v1/images/generations` → 404 `not_found`（该路径未实现 GET，正常）。
- `GET /v1/mca/peer/models`、`/v1/mca/peer/status`、`POST /v1/mca/peer/stop`、`GET /v1/images/textual-inversions` 见 §7.1。

### 13.2 生成鉴权与请求负向

| 用例 | 结果 |
| --- | --- |
| 无 key / 错 key 调 `/v1/images/generations` | 401 `unauthorized` |
| 错误 `model` | 404 `image_model_not_found` |
| 错误 `sampler` | 400 `unsupported_sampler` |
| `size=abc` | 400 `invalid_image_size` |
| `size=100x100` | 400 `invalid_image_size`（须 8 的倍数、64–8192、≤64M 像素） |
| `task_mode=edit` 且无输入 | 400 `invalid_image_input_contract`（`edit` 是已支持任务，失败于输入契约） |
| `n=0` | 400 `unsupported_image_count` |
| `seed=-2` | 400 `invalid_seed` |
| `response_format=url` | 400 `unsupported_response_format` |
| img2img 无 input | 400 `invalid_image_input_contract` |
| inpaint 无 mask | 400 `invalid_image_input_contract` |
| `steps=0` | 400 `invalid_steps` |
| `cfg_scale=99` | 400 `invalid_cfg_scale` |
| 坏 JSON | 400 `invalid_json` |
| `steps=1` / `4` / `9` | **422 `invalid_image_execution_profile`**：`SCHEDULER_CONTRACT_INVALID:scheduler:... GENERATION_DEFAULTS_INVALID:defaults:...`；`steps=10` 可正常生成（见下） |

**`steps` 边界契约不一致（低–中优先级）**：解析器接受 `steps in 1..1000`，但 `steps=1/4/9` 在 profile 解析阶段返回 422 `invalid_image_execution_profile`（信息是内部调度器/默认值校验文本，用户不可理解），实测最小可用步数为 10。未系统探测 2/3/5/6/7/8 与 10–20 的边界，也未测 Gen5 的步数下限。建议统一为明确的最小步数并在 400 层报错。

### 13.3 stop 接口

- `POST /v1/generate/stop` 空对象 `{}` → 200 `{"stopped":true,"request_id":null}`（不报错，但也不产生任何动作）。
- 非法 id（含空格/感叹号）→ 400 `invalid_request_id`。
- 无匹配活跃 id → 409 `generation_not_active`（`details.request_id` 回显）。
- 与真实取消的配合见 §10.1；`/v1/mca/peer/stop` 在空闲时返回 `cancelled_image_requests=0`。

## 14. Instrumentation 真机测试

### 14.1 本轮捕获的原始输出（4 通过 / 3 失败）

原始 `am instrument -w -r` 输出保存在 `instrumentation/*.txt`，汇总 `instrumentation/summary.json`。

| 测试 | 结果 | JUnit `Time` | `am instrument` 耗时 | 说明 |
| --- | --- | --- | --- | --- |
| `ImageParityDeviceTest#qnnHtp4xTiledHardwareUpscalerExecutesOnSnapdragon8EliteNpu` | ✅ PASS | 1.411 s | 2.9 s | QNN HTP 4x tiled 超分，见 §6.3 |
| `ImageParityDeviceTest#aspectPad1024AndChamferCropStitchExecuteOnRealAndroidBitmaps` | ✅ PASS | 0.423 s | 2.2 s | 真 Android Bitmap 上验证 768×1024 居中 pad→1024、裁回 768×1024，以及 1024×768 局部分块羽化拼接 |
| `ImageParityDeviceTest#nativeBridgesLoadAndReportArm64Capabilities` | ✅ PASS | 19.182 s | 20.8 s | QNN/MNN/StableDiffusion 三个原生桥可加载；ARM64 含 GGML Hexagon；QNN HTP 运行时 ready/loadable |
| `ImageParityDeviceTest#lanPeerSdWebUiEndpointsServeOnDeviceAndRoundTripWithClientTransport` | ✅ PASS | 0.125 s | 1.8 s | 设备内 LAN peer SD-WebUI 端点与客户端回环 |
| `ImageParityDeviceTest#sketchEditorOpensFromImagesWorkspaceAndExportsOwnedPng` | ❌ FAIL | 18.855 s | 20.4 s | `AssertionError: Expected open-history button in probe host`。该测试先启动 `com.muyuchat.mca.debug.ImageParityProbeActivity`（仅 `src/debug` 与 `src/deviceTest` 有 manifest），当前安装的是 **diagnostic** 构建；`cmd package resolve-activity --brief …ImageParityProbeActivity` 返回 `No activity found`。属**构建变体不匹配**，不是画板功能失败。 |
| `ProductionImageGalleryWorkflowTest#galleryPreviewFavoriteAndReturnRemainBoundToTheSelectedAsset` | ❌ FAIL | 0.037 s | 1.6 s | `NoSuchMethodException: android.hardware.input.InputManager.getInstance []`，由 `androidx.test.espresso.Espresso.onIdle` 触发；Android 17（SDK 37）下 Espresso 兼容问题，**未进入产品逻辑**。 |
| `ProductionImageSubmitAccessibilityTest#productionImageSubmitReachesTheRealImageOwner` | ❌ FAIL | 30.729 s | 32.3 s | `Timed out: startup completed`（`waitFor` 第 149 行：等待「生成方式」或「打开历史」）。App 进程与其主 Activity 均已启动，但 30 s 内未出现启动完成节点。该测试在 12-16 曾 3 次同样超时（30.5/30.7/30.7 s）；启动时反复出现的「发现新版本」更新弹窗是最大嫌疑，但未用日志/截图证实根因，故记为测试/环境阻断、不判定为功能失败。 |

- 仪器化会 force-stop/重启 App；测试后已重新启动 App 并关闭更新弹窗。证据 `instrumentation/` 中保留了上述 7 份原始输出；gallery 测试日志约 25 KB（含完整 Espresso 栈），其余为小文件。
- 本轮未做 `am instrument` JSON 报告解析；以上结果为 `INSTRUMENTATION_RESULT` 文本判定（`OK (1 test)` / `FAILURES!!!`）。

### 14.2 未运行

| 测试 | 原因 |
| --- | --- |
| `ImageParityDeviceTest#qnnDiffusionBundleExecutesAndReusesPromptCacheOnDevice` | 需要 `/data/local/tmp/mca-parity-verify/qnn_bundle`，设备上不存在（该目录仅有 `upscaler_8gen4.bin`） |
| `ImageParityDeviceTest#qnnCommunityZstdPatchExecutesAcrossResolutionsOnDevice` | 需要 `NaiAnimeV2_qnn2.28_8gen2.zip`，未 staged |
| `ImageParityDeviceTest#qnnSdxlCommunityBundleAndAspectPadExecuteOnDevice` | 需要 `realvis_xl_v5_dmd2_qnn2.28_8gen3.zip`，未 staged |
| `ImageParityDeviceTest#sdcppFlux2KleinDitExecutesWithHexagonAndOpenClOnDevice` | 需要 `flux2_klein_4b_q4`，未 staged（且 FLUX.2 模型未安装） |
| `FrontendImageParityDeviceTest` 全部 6 个方法 | 未运行；其中 `frontendSdxlBaseQnn` 会删除/清理本地模型，按测试安全约束不得运行；其余方法需要对应前端/模型资源，未 staged |

## 15. 单审阅者语义观察与客观指标（非正式质量门）

> 以下为执行者本人对输出的目视记录，用于缺陷线索与回归判断；**不是**产品化计划中的两名独立审阅者、隐藏 backend/文件名的 5 维评分（prompt fidelity / composition / subject structure / artifact freedom / visual coherence，每张 ≥3.5、中位数 ≥4.0、每维 ≥3.0、critical defect 0）。该正式门本轮 **`not_run`**。逐张观察原文见 `single-reviewer-observations.json`。

### 15.1 矩阵

| 类别 | 观察 | 判定 |
| --- | --- | --- |
| 单物体/颜色 | s42/s43/s44 均为白/浅灰台面上的蓝色陶瓷花瓶，居中、无文字；s42/s44 带花枝（提示词未禁止），s43 纯瓶。 | 符合 |
| 人物结构 | s42 半身近景，双手在口袋附近不清晰；s43 全身站姿，但双手仍偏腰部/口袋；s44 半身、双手在画面底部被裁切。`full body, both hands visible` 在 s42、s44 明确不满足，s43 仅部分满足。 | 提示词忠实度缺陷（系统性） |
| 产品计数/材质 | s42：3 个盒 + 3 只散落耳机；s43：3 个盒 + 2 只散落耳机；s44：约 2 个盒 + 约 5 只散落耳机。提示词要求“恰好 3 个盒、其中一个打开且内有 2 只耳机”，未要求散落耳机；s44 盒数量直接错误。 | **critical** 数量/构成缺陷（3/3 seed 偏离） |
| 风景纵深 | s42/s43/s44 均为日出山湖、层叠雾山、前景木船与倒影；船位分别偏左/居中/偏右，均在画面内；未见明显伪影。 | 符合 |
| 多物体空间 | s42：红自行车偏左/中、绿电车背景、人物居中但**红伞（要求黄伞）**，人物与自行车/电车重叠，黑栏杆与空间关系不清；s43：大黄/绿电车在左，人物骑自行车在右、**黑伞**，无红自行车靠左栏杆、无黄伞，人物/电车左右反转；s44：黄伞人物在左、红绿电车在右、黑栏杆在左，**没有红自行车**，人物与电车左右关系与提示词相反。 | **critical** 对象/颜色/空间关系缺陷（3/3 seed 严重偏离） |

### 15.2 模板、编辑与 SD-WebUI

- UI 模板：`jinshu`（铬金属/蓝花与倒影）、`zhidiao`（蓝色纸雕侧脸）、`lvxing`（手帐地图/照片/票根拼贴）、`manhua`（黑白机器人漫画、粗线稿、白底）、`weilai`（玻璃穹顶未来城市与绿植）、`taoci`（淡蓝陶瓷茶具/甜点）与模板语义基本一致；`shanhai` 为蓝白水墨山水/雾气/圆月，构图协调，**但未见明显“便签纸/拼贴/浮雕纸层次”**，属部分提示词偏离。
- img2img：保留蓝瓶并生成白色天鹅/羽翼（提示词只要求白瓷天鹅摆件）→ 提示词忠实度偏差；管线成功。
- inpaint：白雏菊替换/加入瓶口，蓝瓶与 mask 外保留 → 语义基本满足。
- SD-WebUI txt2img 55：红色陶瓷茶壶、木桌、窗光 → 符合。img2img 54：输出为白/蓝花瓶与天鹅造型（响应 `info` 提示为白瓷天鹅雕塑），提示词忠实度有偏差（与 §5.1 同源）；未单独进行语义评分。
- 历史遗留（12-16 报告，同一构建）：B2 负向 `logo` 未阻止 Apple 标志；进度卡在文件落盘前约 10 s 同时显示「正在创建图片」与「本地生图完成」。本轮未复测这两项。

### 15.3 指标声明

`metrics-all.json` 中的 Laplacian 方差、亮度动态范围、饱和度、色度等只用于发现损坏/退化/异常（如全黑、全白、极低对比、噪声），**不构成语义质量评分**；画面是否符合提示词只能由人工按审阅规范判定。本轮未做双审，故不得声称“质量门通过”。

## 16. 缺陷与严重度

| # | 缺陷 | 严重度 | 证据 | 状态 |
| --- | --- | --- | --- | --- |
| 1 | `n>1` 被接受并生成，随后 502 `prompt_processing_execution_mismatch`，输出丢失；与 `max_batch_count=1` 声明不一致 | **高** | `journals/batch2-57-batch-000/001.json`、`logs/batch2-log.txt` | 未修复 |
| 2 | 非方形 768×1024 / 1024×768 生成完成但 502 `image_control_mismatch`（native task 与请求不一致；高度指向 aspect-pad→INPAINT 改写与 API 校验冲突） | **高** | `journals/non-square-*.json`、`logs/nonsquare-log.txt`、`logs/extra-log.txt` | 未修复 |
| 3 | `multi_object_spatial` 3/3 seed 颜色/对象/空间关系严重偏离（红/黑/黄伞错误、缺红自行车、左右反转） | **高**（语义） | `previews/multi_object_spatial-s4{2,3,4}.jpg`、`single-reviewer-observations.json` | 单审阅者发现；需双审确认 |
| 4 | `product_count_material` 3/3 seed 数量/构成错误（多出散落耳机；s44 仅约 2 个盒） | **高**（语义） | `previews/product_count_material-s44.jpg`、`single-reviewer-observations.json` | 单审阅者发现；需双审确认 |
| 5 | `person_structure` `full body, both hands visible` 系统性不满足（s42/s44 明确，s43 部分） | 中–高（语义） | `previews/person_structure-s4{2,4}.jpg`、`single-reviewer-observations.json` | 单审阅者发现；需双审确认 |
| 6 | 中文提示词被 Hy-MT2 缺失阻断（503 `image_prompt_translation_unavailable`），未启动生成 | 高（能力缺口/依赖缺失） | `logs/extra-log.txt`、`gen5-error.json` 同批记录、源码 `LocalImagePromptPreparation.kt` | `not_available`（翻译模型未安装） |
| 7 | Gen5 SD1.5 执行失败（HTTP 500 / `QNN_CONTEXT_ERROR_CREATE_FROM_BINARY 0x138d`） | 中–高（已安装模型不可用） | `journals/gen5-sd15-500-failed.json`、`gen5-error.json` | `execution_failed`，未修复 |
| 8 | `steps` 1/4/9 → 422 `invalid_image_execution_profile`（内部调度器/默认值报错），解析器宣称 1–1000，实际最小约 10 | 中（契约/提示） | `steps-probe.json` | 未修复 |
| 9 | SD-WebUI `/progress`、`/upscalers` 返回 404；`options` 仅最小字段；不传 `override_settings` 时 `info.sd_model_name` 为空 | 中（兼容缺口） | `api-surface-trimmed.json`、`sdwebui-clean-55-summary.json` | 未实现/未修复 |
| 10 | 取消后 journal 终态延迟（API 8.3 s 响应取消，journal 约 174 s 后才 `INTERRUPTED`；UI 取消同理 255 s）；终态靠下次 worker 启动对账 | 中（遥测/状态一致） | `journals/cancel-clean-58-interrupted.json`、`journals/ui-cancel-interrupted.json`、`logs/clean-cancel-log.txt`、exit-info | 未修复（取消/恢复本身可用） |
| 11 | UI 模板「山海便签」缺少便签/拼贴/浮雕纸层次 | 中（语义，单审阅者） | `previews`/`ui-templates-contact.jpg`、`single-reviewer-observations.json` | 单审阅者观察 |
| 12 | img2img 保留/引入蓝瓶，提示词只要求白瓷天鹅 | 低–中（语义，单审阅者） | `previews/img2img-vase-swan-45.jpg` | 单审阅者观察 |
| 13 | ESRGAN 超分非法输入报错信息与输入不符（`Unsupported image input reference scheme: data`，且 HTTP 500 而非 400） | 低 | `upscale-auth-negatives*.json` | 未修复 |
| 14 | 启动时「发现新版本」弹窗反复出现，阻断自动化（`ProductionImageSubmitAccessibilityTest` 超时嫌疑） | 低（操作性/测试） | `instrumentation/image-submit-accessibility.txt`、测试记录 | 未定位 |
| 15 | `ProductionImageGalleryWorkflowTest` 在 Android 17 因 Espresso `InputManager.getInstance()` 反射失败 | 低（测试基础设施） | `instrumentation/image-gallery-workflow.txt` | 未修复（测试代码/依赖） |
| 16 | 12-16 遗留：B2 负向 `logo` 未阻止 Apple 标志；进度文案「正在创建图片」+「本地生图完成」并存 | 低–中 | 12-16 报告及旧证据 | 未复测/未修复 |

说明：语义类缺陷（#3–#5、#11–#12）均来自**单一执行者目视**，未经独立双审；它们足以作为缺陷线索和发布阻断候选，但不能替代正式质量门结论。执行/接口类缺陷（#1、#2、#6–#10、#13）有直接请求/响应/journal 证据。

## 17. 未运行、不可用与限制

### 17.1 `not_run`（本轮未执行）

- 正式质量门：两名独立审阅者、隐藏 backend/文件名的 `image_generation_v1` 5 维评分。
- 生产 UI 的图生图、局部重绘、相册 ESRGAN 放大（API/探针已覆盖，UI 未操作）。
- Gen5 SD1.5 的 UI 生成。
- SD-WebUI 的 `n_iter>1`、`batch_size>1`、`mask` inpaint、`/progress`、`/upscalers`（后两者未实现）。
- 非方形在 UI、img2img/inpaint、其他模型上的行为；方形非 1024（512×512、768×768）尺寸。
- ESRGAN 3x/4x 的 1024² 大图；1024² 以外的超分输入。
- 同一输入重复多次的稳定性/离散度/内存曲线；cold start / 模型切换 / 连续多次生成后的恢复。
- 其他 SoC/HTP 世代/设备矩阵；其他运行时（MNN、sdcpp、OpenCL）的生成。
- 系统相册/MediaStore 条目核对。
- `steps` 2/3/5/6/7/8/11… 的完整边界探测；`n=3..8` 的行为。
- 取消后的 `CANCELLED` 终态（实际为 `INTERRUPTED/WORKER_INTERRUPTED`）、App 进程被杀/重启对账窗口。
- 4 个需 staged fixture 的 `ImageParityDeviceTest` 方法与 `FrontendImageParityDeviceTest` 全部方法（见 §14.2）。

### 17.2 `not_available`（设备/安装缺失）

- MNN Diffusion、sdcpp/FLUX.2 Klein、Sana、Qwen-Image、Anima、SD1.5 社区 QNN：**未安装**。
- Hy-MT2 离线翻译 bundle：未安装，导致中文提示词被阻断。

### 17.3 限制与注意事项

- 本轮只在 **SM8750P / HTP79** 一台设备、一个 diag 构建上；**不能**外推到其他芯片/设备/HTP 世代。
- APK 缺少 build record，安装包身份仅靠 `lastUpdateTime` 与 APK 产物 SHA 绑定；未从设备 `/data/app` 回读哈希。
- 单审阅者目视可能受缩略图/显示缩放影响；正式结论需按质量门规范由两名独立审阅者在隐藏 backend/文件名的条件下复核。
- journal 中 `resolved.profileFingerprint` 每次都不同，本轮只核对 `profileId`、`modelFingerprint` 与 `unetExecutionCount`。
- UI 自动化依赖物理坐标与固定模板行位置，模板切换、弹窗、启动时序会引入重试；重试均记录在日志中。
- 证据目录未包含完整 15+7 张原始 PNG（体积约 32 MB+），仅保留接触表与选中预览；完整字节数/SHA 在 journal 与汇总 JSON 中。

## 18. 证据索引

目录：`docs/verification/assets/image-exhaustive-2026-12-17/`（100 个文件，约 2.1 MB）

| 文件/目录 | 说明 |
| --- | --- |
| `environment.json` | 设备、App、APK、模型、测试窗口与 API 状态快照 |
| `matrix-summary.json` | 15 次矩阵的提示词、seed、窗口、活跃秒、HTTP 秒、字节、SHA、request_id、执行字段与 SHA 核对 |
| `metrics-all.json` | 15 张矩阵 + 18 张补充/UI 输出的可解码性、尺寸、亮度/Laplacian/色度指标与说明 |
| `matrix-contact-sheet.jpg` | 矩阵 5×3 接触表（带类别/seed 标签） |
| `ui-templates-summary.json` | 7 个 UI 模板的提示词、窗口、活跃秒、字节、SHA、request_id 与 SHA 核对 |
| `ui-templates-contact.jpg` | 7 个 UI 模板输出接触表（4×2） |
| `ui-jinshu-result.jpg` | 液态金属花园结果页截图（含保存提示 `Local Image 030538.png`） |
| `ui-cancel2-after.jpg` | UI 取消后的「已取消 / 按原参数再生成」截图 |
| `single-reviewer-observations.json` | 单审阅者对矩阵/模板/编辑/SD-WebUI 的逐项观察（明确非正式门） |
| `response-summary.json` | 15 矩阵 + 编辑/恢复/超分/SD-WebUI 响应的关键字段（剔除 base64 与 Windows 路径） |
| `api-surface-trimmed.json` | 各端点探测结果（含 404 缺口、鉴权、容量字段） |
| `peer-and-model-capabilities.json` | `/v1/models` 图像模型能力、`/v1/mca/peer/*`、`textual-inversions` |
| `negatives.json` | 生成接口 17 个负向/鉴权用例 |
| `steps-probe.json` | `steps=1/4/9` 的 422 契约错误证据 |
| `busy-test-result.json` | 并发 busy：A 成功、B 409 |
| `stop-and-sdwebui-negatives.json` | stop 空/非法/非活跃；SD-WebUI 无 prompt/无 init；`/progress`、`/upscalers` 404；无鉴权对照 |
| `upscale-auth-negatives*.json` | 超分鉴权、非法 base64、路径 scheme 的失败证据 |
| `gen5-error.json` | Gen5 HTTP 500 错误体 |
| `qnn-upscale-audit.json`、`qnn-upscale-960.png` | QNN 4x tiled 超分 4x/2x 原生元数据与输出 |
| `sdwebui-clean-55-summary.json` | SD-WebUI txt2img 55 的请求、info、输出 SHA 与 journal 摘要 |
| `journals/`（47 个） | 矩阵 15、UI 7、编辑 2、超分 5、SD-WebUI 3、Gen5 1、取消/恢复 8（API 取消、UI 取消、clean 恢复、UI 取消后恢复，以及 4 个早期停止/恢复样本）、批量 2、非方 3、busy 1 |
| `logs/`（8 个 `.txt`，原 `.log` 因 `.gitignore` 改为 `.txt`） | matrix / batch2 / nonsquare / extra / clean-cancel / ui / ui2 / ui-cancel2 运行日志 |
| `previews/`（13 个） | 缺陷类别与编辑/超分/SD-WebUI 的 384–512 px 预览 |
| `instrumentation/`（8 个） | 7 份 `am instrument` 原始输出 + `summary.json` |

未入证据目录：完整 15 张矩阵 PNG、7 张 UI 原始 PNG、APK、模型、`build/`、任何 key/prefs、本地测试脚本与 Windows 绝对路径。证据中已扫描确认不含 API key、`mca_api.xml` 或 Windows 绝对路径；journal 为原样 JSON，保留了设备内临时路径（如 `/data/data/com.muyuchat.mca/cache/...`，与 12-16 提交的 journal 同口径），这些路径不包含用户数据或密钥。

## 19. 与 2026-12-16 报告的关系

- 同一构建（`lastUpdateTime=2026-12-16 19:45:46`，APK SHA `a182cc43…`）：12-16 报告 B2/C/D 与本轮全部证据可以合并引用。
- 12-16 报告覆盖：UI 模板 2「晨光工作岛」B2（seed 42）/C（seed 43）在当前构建；UI 模板 1「液态金属花园」A 在上一构建（seed 42）；Local API 雪林红狐 D（seed 44）。
- 本轮补齐：SDXL 矩阵 15 次、UI 模板 1 在当前构建重跑（seed 43）与其余 6 模板、img2img/inpaint、ESRGAN 超分、QNN 4x 超分、SD-WebUI 全端点、Gen5、批量/非方/中文、取消/恢复、负向/鉴权、instrumentation。
- 两报告均未运行正式双审语义质量门；12-16 的 B2 负向 `logo` 未生效、进度文案冲突仍是未复测的遗留观察。
- 12-16 报告中“未覆盖”的多数项目已在本轮覆盖；仍保留的未运行/不可用项以 §17 为准。

## 20. 测试后清理与状态

- App 菜单 → 本地 API → 关闭「本机调用」；确认 `mca_api.xml` 中 `api_enabled=false`、`rest_enabled=false`、`a2a_enabled=false`，开放端口保持关闭。
- `adb forward --remove tcp:11435`，`adb forward --list` 为空。
- 删除临时 `api-key.txt`、`mca_api2.xml` 与任何 key 副本；确认不存在；证据目录未包含 key/prefs。
- App 已重启并停留在主界面（聊天页）；关闭启动时的「发现新版本」弹窗；无残留 worker 进程。
- Local API 已确认回到空闲（测试结束前最后一次检查：`busy=false`、`active_image_requests=0`）。
- 未 push；本轮只新增 `docs/verification/IMAGE_EXHAUSTIVE_2026-12-17.md` 与 `docs/verification/assets/image-exhaustive-2026-12-17/`。

## 21. 建议下一步

1. **修复 `n>1` 契约**：在 API 输入层按模型 `max_batch_count` 拒绝 `n>1`（400 `unsupported_image_count`），或完整返回批量结果并修正 `prompt_processing` 绑定；同时检查 `max_batch_count` 与模型能力是否应在 `/v1/models` 之外也用于校验。
2. **修复非方形 QNN 文本生图**：在请求证据校验中识别 aspect-pad→INPAINT 的内部改写（按 `targetWidth/Height` 与原始 task 校验，或把 aspect-pad 作为执行层透明变换），并在请求/响应中记录原始 task_mode；补充 768×1024、1024×768、512×512、768×768 与 img2img/inpaint 非方形用例。
3. **语义缺陷回归**：优先对 `multi_object_spatial`、`product_count_material`、`person_structure` 做同提示词/同 seed 的重复与变更 seed 复核，并纳入正式双审；评估是否需要更明确的计数/空间提示策略、负向词或质量门提示词集调整。
4. **中文提示词**：安装/补齐 Hy-MT2 离线翻译 bundle 后重测 API 与 UI 中文输入；在文档/UI 中明确“未安装时中文提示词不可用”。
5. **Gen5 SD1.5**：确认该 Gen5 bundle 与当前 QNN 运行时/SoC 的匹配性（0x138d）；修复后补 UI 与 API 512×512 生成测试；在修复前不要把它当可用模型对外宣告。
6. **步数契约**：把最小步数（当前约 10）在解析阶段以 400 `invalid_steps` 明确返回，并让错误信息可读；补边界测试。
7. **取消终态**：在 worker 收到取消/被杀前写终态，或由主进程及时对账，减少最长约 3 分钟的“运行中”幽灵状态；补充 UI 取消后立即查询 journal 的用例。
8. **SD-WebUI 兼容**：按需实现 `/sdapi/v1/progress` 与 `/sdapi/v1/upscalers`，补齐 `options` 常用字段与 `info.sd_model_name`；文档明确列出的支持子集。
9. **超分错误处理**：非法图像输入返回 400 与准确原因；修正 `data:` scheme 的重复解析。
10. **测试基础设施**：修复 Android 17 下 Espresso `InputManager` 兼容问题；为 diagnostic 构建提供可用的 probe host 或跳过依赖 debug activity 的 sketch 测试；排查「发现新版本」弹窗对启动自动化测试的影响。
11. **补 build record**：为 19:43 这类 diag 构建记录 APK SHA/提交号/构建时间，并保证安装包与产物一一对应。
