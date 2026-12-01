# OCR 依赖选型（决策文档）

> 2026-11-13 Round 54。目的：给"引入 OCR 兜底"这件事一个可直接拍板的比较。
> **本文件只做选型分析，未安装任何依赖、未改动构建。**

## 1. 先说清需求边界（这决定选型，不是反过来）

### 1.1 我们已经有两条读屏路径

| 路径 | 实现 | 输出 |
| --- | --- | --- |
| 无障碍树转文本 | `AndroidAgentScreenPort.renderSnapshotText`（`:355`） | 结构化文本 + 坐标 |
| 截图 | `encodeScreenshotForModel`（`:66`） | `data:` URL 交给模型的视觉能力 |

### 1.2 因此 OCR 的真实价值是**兜底**，不是替代

它要解决的唯一场景：**无障碍树拿不到文字时**——
- WebView / 自绘 Canvas 界面（节点没有 text）；
- 纯图片界面（截图里的文字）；
- 系统弹窗被裁剪、只给出部分节点。

这带来两个重要收敛：
1. **精度要求不高**：兜底结果允许不完美，只要"能读到大致内容"；
2. **调用频率低**：只在读屏失败/文本为空时触发，不是每帧都跑。

### 1.3 硬约束（来自本项目）

| 约束 | 值 | 影响 |
| --- | --- | --- |
| `AgentRunPolicy.networkPolicy` | `LOCAL_ONLY` | **禁止运行时从网络下载模型** |
| `AgentRunPolicy.offlineForced` | `true`（默认） | 同上，必须完全离线 |
| APK 现状 | 950 MB（debug，含双 ABI 与全部引擎） | 体积不是主要矛盾，但要看增量价值 |
| 架构规则 | `core:agent-runtime` 禁止 Android 依赖 | OCR 必须放在 app 层或独立模块 |

## 2. 三个候选的实测数据

数据核对日期 **2026-10-31**（来源：[textdet 对照](https://textdet.com/guides/text-detection-android-ios)、
[ML Kit Android 指南](https://developers.google.com/ml-kit/vision/text-recognition/v2/android)、
[tessdata chi_sim](https://github.com/tesseract-ocr/tessdata/blob/4.1.0/chi_sim.traineddata)）。

| | ML Kit Text Recognition v2（bundled 中文） | PP-OCRv6 tiny + ONNX Runtime | Tesseract4Android（chi_sim） |
| --- | --- | --- | --- |
| 体积（中文，arm64+x86_64） | ≈ **8 MB**（约 4 MB/script/架构） | 模型 **6.4 MB** + runtime **7.5~24.4 MB** | 训练数据 **42.3 MB** + 原生库 |
| 运行时依赖 | Google Play Services 或 bundled AAR | ONNX Runtime AAR | 自带 native（leptonica 等） |
| **离线可用** | bundled ✅ / unbundled ❌（需 Play 下载） | ✅ 完全离线 | ✅ 完全离线 |
| 许可 | ML Kit 服务条款；**模型是封闭组件，禁止逆向工程** | 模型 **Apache-2.0**、运行时 **MIT** | **Apache-2.0** |
| 数据收集 | 条款要求向用户披露：会收集设备信息、应用信息、性能指标、API 配置 | **无** | 无 |
| 中文精度 | 官方支持 `ChineseTextRecognizerOptions`（Hans/Hant） | PP-OCRv6 tiny 覆盖 49 语言，官方称足以做截图/文档 | 需调参，中文优于早期版本但弱于 PP-OCR |
| 控制度 | 几乎无（不能调二值化/阈值/边长） | 完全可控（detThresh 0.3 / boxThresh 0.6 / unclip 1.5 等） | 可控但需自行调 |
| 集成成本 | **最低**（一个 `TextRecognizer` 调用） | 中（预处理、DB 后处理、方向矫正都要自己做） | 中高（训练数据管理、参数调优） |
| minSdk | 23 | 26 | 取决于 AAR |

## 3. 推荐

### 首选：**ML Kit bundled 中文**（`com.google.mlkit:text-recognition-chinese:16.0.1`）

理由（按重要性排序）：

1. **离线合规**：bundled 形式模型随 APK 打包，不需要 Play 下载，满足 `offlineForced`；
2. **集成成本最低**：OCR 只是兜底路径，为它写预处理/后处理流水线不值得；
3. **体积可接受**：约 8 MB，相对于 950 MB 的现状是 0.8%；
4. **中文有官方支持**（`ChineseTextRecognizerOptions`）。

**必须接受的代价（不算轻）**：
- 模型是**封闭组件**，禁止逆向工程，无法自训或微调；
- 条款要求**向用户披露**会收集设备/应用/性能指标——需要在隐私说明里加一段；
- 不能调阈值，兜底遇到低质量截图时只能接受结果。

### 备选：**PP-OCRv6 tiny + ONNX Runtime**

只有当满足以下任一条件时才应该选它：
- 隐私声明**不允许**向 Google 披露指标（那 ML Kit 直接出局）；
- 需要**完全可控**（阈值、方向、box 类型）；
- 未来要给**更多语种**（ML Kit 没有西里尔/阿拉伯/泰文）。

代价是**集成工作量显著更高**，且 ORT runtime 若不做自定义裁剪会到 24 MB（可裁剪到 7.5 MB，
但需用 ORT-format 模型）。

### 不推荐：**Tesseract4Android**

`chi_sim.traineddata` **42.3 MB**——是 ML Kit 的 5 倍，而中文效果并不更好。除非有"必须 Apache-2.0
且不接受 Google 组件"的硬要求，否则没有理由。

## 4. 如果决定做，落点在哪

按硬锁的模块方向：

| 层 | 内容 |
| --- | --- |
| 新模块 `core:ocr-contract` | 纯接口：`OcrEngine.recognize(bytes) -> List<OcrLine>`（无 Android 依赖，可测） |
| 新模块 `core:ocr-mlkit`（或 `app` 内实现） | ML Kit 实现；持有 `TextRecognizer` 生命周期 |
| `app/agent/tools` | 在 `AndroidAgentScreenPort.readScreen` 的**树为空**分支里调用 OCR，把结果并入 `AgentScreenOutcome` 的文本 |

不放在 `core:agent-runtime`（禁止 Android 依赖），也不直接塞进 `feature:chat`。

**触发条件必须严格**：仅在 `Dump` 成功但文本为空、或 `Dump` 返回 `NOT_ENABLED` 之外的失败时兜底。
否则每次读屏多一次推理，会显著拖慢当前的 ~80ms 工具时延（那是刚修好的 400× 改进）。

## 5. 需要你拍板的三件事

1. **是否接受 Google 封闭组件 + 指标披露**（决定 ML Kit 还是 PP-OCR）；
2. 若接受，OCR 是否**只在读屏文本为空时**触发（我建议是）；
3. 中文之外是否需要其他语种（影响 PP-OCR 的模型选择）。

**在你回答之前，本轮及后续不会安装任何 OCR 依赖。**

---

## 6. Round 55：接口层与触发策略已落地（未安装任何依赖）

选型还等拍板，但有两件事与选型无关，已经做完：

### 6.1 `AgentOcrEngine`（接入口）

- `available: Boolean` + `suspend recognize(pngBytes): List<String>`；
- 默认实现 `None`，`available = false`。

**为什么默认是"没有引擎"而不是"空结果"**：`None` 与"调用后没认出字"是两件不同的事。若默认返回空列表，
调用方无法区分"没装引擎"与"装了但没识别到"，会把未实现的路径伪装成一次成功的空观测。

### 6.2 `AgentOcrFallbackPolicy`（触发口径）

纯函数，4 条测试（`AgentOcrFallbackPolicyTest`）：

| 情形 | 是否兜底 | 理由 |
| --- | --- | --- |
| 树文本非空白 | ❌ | 结构化结果比 OCR 更准、更快，哪怕只有一行 |
| 树读取失败 | ✅ | WebView / Canvas / 自绘界面根本没有 text 节点 |
| 树文本为空/纯空白 | ✅ | "读到空"与"读不到"在用户眼里是同一件事 |

### 6.3 接线方式（零行为变化）

`AndroidAgentScreenPort.readScreen` 在 `!withImage` 分支、且树没有文字、且引擎 `available` 时，
才抓一次 PNG 交给 OCR。默认引擎是 `None`，所以**今天的行为与引入之前完全一致**——
刚修好的 ~80ms 工具时延不受任何影响。

另加 `capturePngBytes`：OCR 的输入是本机引擎，**不做 base64、不套用模型的 16 KiB 预算**。
那条预算针对"把图发给模型"；在这里套用会让一张大截图既发不出模型、也识别不了。

### 6.4 剩余工作（等拍板后即可完成）

只需写一个 `AgentOcrEngine` 实现并在装配处注入，**不动读屏链路、不动触发策略**。

| 若选 | 实现内容 |
| --- | --- |
| ML Kit bundled 中文 | `TextRecognizer` + `ChineseTextRecognizerOptions`，`recognize` 里把 Bitmap 喂进去 |
| PP-OCR + ORT | 加载 det/rec 模型，做预处理与 DB 后处理（工作量显著更大） |

`app` 全量 **1512 用例 0 失败**（1508 + 4），runtime 512 / chat 719 全绿。

---

## 7. Round 120：我决定**暂不引入依赖**，理由如下

### 7.1 事实核查

全仓检索 `onnxruntime | mlkit | tensorflow | tesseract` → **零命中**。
项目已含 MNN / QNN / llama.cpp 等多个 NN 运行时，APK 已达 950 MB。

### 7.2 收益 / 风险比

| 维度 | 评估 |
| --- | --- |
| 收益 | OCR 只在"无障碍树读不到文字"时触发（WebView/Canvas/纯图片界面）——这是**低频兜底**，不是主路径 |
| 体积 | PP-OCR：模型 6.4 MB + ORT 运行时 7.5~24 MB；ML Kit：≈8 MB |
| 冲突风险 | 新增第二套原生推理栈，与既有 MNN/QNN 共存，**ABI 与页大小兼容需要验证** |
| 验证条件 | OCR 触发需要特定界面（树为空）；当前真机模型在 Agent 路径上不稳定，**难以端到端验证** |

**结论**：为一低频兜底再引入一套原生推理栈，收益/风险比不佳。

### 7.3 不引入依赖时的替代方案：用**已有**能力

我们**已经有**两条读屏路径，其中"截图交模型视觉识别"在**云端视觉模型**上是可用的
（`supportsVision`）。所以对支持视觉的模型，OCR 能力实际上已经存在，只是走模型而非专用引擎。

因此真正缺的只有一种情况：**本地模型 + 树无文字**。

### 7.4 如果将来要做，正确的前置顺序

1. **先确认本地模型是否会长期保留**（若主推云端，这一项就没有必要）；
2. 选定引擎后，**先做 ABI / 页大小兼容性实测**（这是最大的未知风险）；
3. 只把 OCR 接在 `AgentOcrEngine` 接口后面（接口与触发策略已就绪，见 §6）；
4. 真机验证要专门准备一个"无障碍树为空"的界面（例如自绘 Canvas 页面）。

### 7.5 当前状态

```
AgentOcrEngine.None   ← 生产默认
AgentOcrFallbackPolicy ← 触发口径已测试
6 条链路测试          ← 已证明"没装引擎时行为完全不变"
```

**这是一条干净的接缝：接上引擎就生效，不接就完全无影响。** 保持现状是可接受的交付状态。

