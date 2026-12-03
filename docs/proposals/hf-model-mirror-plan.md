# HF 模型镜像方案（草案，未执行任何上传）

- 状态：**草案 / 未执行**。本文件只描述目标形态、命名规则、数据契约和脚本骨架；本次任务未向 Hugging Face 或任何镜像上传任何字节，也没有修改生产下载链路。
- 日期：2026-12-03
- 任务：SP-MODEL-CATALOG
- 前置材料：[推荐模型自建魔塔镜像评估（2026-12-03）](model-mirror-assessment-2026-12-03.md)；推荐目录见 [ModelScopeRecommendationCatalogPart1.kt](../../core/download/src/main/java/com/muyuchat/core/download/ModelScopeRecommendationCatalogPart1.kt)、[Part2](../../core/download/src/main/java/com/muyuchat/core/download/ModelScopeRecommendationCatalogPart2.kt)、[Part3](../../core/download/src/main/java/com/muyuchat/core/download/ModelScopeRecommendationCatalogPart3.kt)。

## 0. 为什么需要镜像，以及本方案不解决什么

App 现在的搬运路径有两条真实存在的单点：

1. 走 Hugging Face 的条目，实际流量落在 `hf-mirror.com`（[HuggingFaceTransferUrl.kt](../../core/download/src/main/java/com/muyuchat/core/download/HuggingFaceTransferUrl.kt) 把 `huggingface.co` 上的 `resolve` URL 改写到 `DEFAULT_HUGGING_FACE_ENDPOINTS` 的第一项）。它是第三方公益镜像，**不可控、不可承诺 SLA**。
2. 走 ModelScope 的条目依赖魔塔的匿名下载额度，大文件（3–11 GiB）经常限速或中途失败。

镜像的目标只是**多一个可选源**，不是替换上游。本方案不承诺：不做内容审核判决、不做许可证法律判断、不改变「硬件只排序不拦截」的准入规则、不在 App 内新增强制镜像源。

## 1. 目标组织与仓库布局

建议组织：`mca-models`（或任意 `<org>`），所有镜像仓库**公开**，敏感条目除外（见第 6 节）。

| 布局 | 仓库名 | 内容 | 适用 |
| --- | --- | --- | --- |
| A（主推） | `<org>/mca-<entry-id>` | 该条目的**主产物**，文件名**逐字保持**仓库内原名/相对路径 | 单文件条目；LiteRT-LM、GGUF、单 zip |
| B（共享依赖） | `<org>/mca-deps-<upstream-owner>-<upstream-repo>` | 被多条目录条目共用的组件（文本编码器、VAE），文件名逐字保持 | 多组件 bundle 的 `TEXT_ENCODER` / `VAE` |
| C（仅登记） | 不建仓库 | Release 资产型条目（见 1.1）只登记 `manifest.json`，不复制权重 | QAIRT / Gen5 |

`entry-id` 直接取 `ModelScopeRecommendedModel.id`（例如 `mca-qwen-image-2-1-q4-k-m`），因为它已经是一份稳定、唯一、与 UI 无关的标识。

### 1.1 两条不能按「一条目一仓库」硬套的例外

- **Release 资产型（不是仓库文件）**：`qwen3_vl_4b_qairt_w4a16`、`qwen3_06b_qairt_w4a16`、`qwen3_4b_2507_qairt_w4a16`、`qwen3_8b_qairt_w4a16`、`qwen25_vl_7b_qairt_w4a16`、`qualcomm_sd15_gen5_qnn`、`qualcomm_sd21_gen5_qnn`、`qualcomm_controlnet_canny_gen5_qnn` 的真实产物由上游 `release_assets.json` 指向 `qaihub-public-assets.s3...`，**根本不在 HF 仓库里**。它们不可能靠「复制仓库文件」镜像；要么镜像这些 zip（如果许可证允许转存），要么只保留直连。目录里已经写明 `recommendedFileName` 是这些资产的确切文件名（见第 2 节）。
- **401 受限仓库**：`Mr-J-369/*` 五条无法匿名读取，镜像前必须先有 Token 且确认上游允许转存（见第 7 节）。

### 1.2 多组件条目的仓库数

目录里 8 条 CPU 生图条目由 1–3 个上游仓库拼包（例如 `longcat_image_q4` = 主模型 + `Comfy-Org/z_image_turbo` 的 VAE + `unsloth/Qwen2.5-VL-7B-Instruct-GGUF` 的文本编码器）。若按布局 B 复用依赖仓库，可省掉重复字节：

- `Qwen2.5-VL-7B-Instruct-Q4_K_M.gguf`（4,683,072,384 字节 ≈ 4.36 GiB）被 `qwen_image_2512_q2` 与 `longcat_image_q4` 共用；
- `ae.safetensors`（335,304,388 字节 ≈ 0.31 GiB）被 `z_image_turbo_q4` 与 `longcat_image_q4` 共用。

## 2. 文件命名必须与 App 解析规则逐字一致

镜像仓库内的文件名不是自由命名，而是**下载解析契约**。依据是生产代码：

| 规则 | 代码位置 | 对镜像的含义 |
| --- | --- | --- |
| `recommendedFileName` 先按 **完整 path**、再按 **basename** 与仓库文件匹配（忽略大小写） | [ModelScopeClient.kt](../../core/download/src/main/java/com/muyuchat/core/download/ModelScopeClient.kt) `selectRecommendedModelFile` | 主产物必须同名同路径（`comfy/LongCat-Image-Q4_0.gguf` 这种带目录的必须保留目录） |
| LiteRT-LM 条目在**有名字但仓库没这个文件**时直接报错，不降级到别的后缀 | 同上 | NPU/GPU/CPU 变体文件名不能近似，镜像必须逐字复制 |
| bundle 组件按 `path` 匹配，其次按 `fileName` 的 basename 匹配 | [ModelScopeRecommendedOperations.kt](../../core/download/src/main/java/com/muyuchat/core/download/ModelScopeRecommendedOperations.kt) `resolveImageBundleComponents` | 依赖仓库里的组件文件名同样不能改 |
| 组件 `expectedSizeBytes` 必须**相等**，否则报错 | 同上 | 镜像内容必须字节级一致；压过重打包的 zip 会立刻失败 |
| 远端返回 64-hex 的 SHA-256 时与目录 pin 比对（HF 普通文件返回 40-hex Git blob，会被忽略；LFS `oid` 是 SHA-256） | [ModelScopeCatalogParsing.kt](../../core/download/src/main/java/com/muyuchat/core/download/ModelScopeCatalogParsing.kt) `maybeFile` / `normalizedRemoteSha256OrNull` | 镜像必须是 LFS 存储（或至少让 API 报出同一 SHA-256），否则校验退化为「只校验 pin」而不是「校验源」 |
| 已安装 bundle 的复用判定先比 `sourceIdentity`，再退化到 SHA-256 比对 | [ManagedDownloadSupport.kt](../../app/src/main/java/com/muyuchat/mca/ManagedDownloadSupport.kt) `isReusableDownloadedImageCandidate`；identity 见 [RemoteArtifactIdentity.kt](../../core/download/src/main/java/com/muyuchat/core/download/RemoteArtifactIdentity.kt) | 把 `repoId`/`provider` 指向镜像会改变 `sourceIdentity`，但**只要字节与 SHA-256 不变**，已装包仍可复用 |

**因此：镜像不重命名、不重新打包、不重新量化、不改 revision 语义。** manifest 里的 `source.repo` / `source.revision` / `source.path` 记录上游原始坐标。

## 3. 目录条目改造成多源有序列表（草案）

现状：`ModelScopeRecommendedModel.provider` 是**单值枚举**（`MODELSCOPE` / `HUGGING_FACE`），决定用哪家 API 与 URL 模板（[ModelScopeClient.kt](../../core/download/src/main/java/com/muyuchat/core/download/ModelScopeClient.kt) `listModelFiles`、`modelPageUrl`）。它不能表达「同一份字节有多个可取位置」。

草案（**未实现**，仅定义形状）：

```kotlin
enum class RemoteSourceKind { HF_MIRROR, HUGGING_FACE, MODELSCOPE, MIRROR_ORG, UPSTREAM_RELEASE }

data class RemoteSource(
    val kind: RemoteSourceKind,
    val repoId: String,          // 镜像源的 repo 与上游不同
    val revision: String,        // 镜像 revision 必须与 manifest 记录的字节对应
    val baseUrl: String,         // 例如 https://hf-mirror.com
    val requiredToken: Boolean = false
)

// 目录条目新增（全部带默认值，旧条目零改动）：
val alternateSources: List<RemoteSource> = emptyList()
val primarySourceKind: RemoteSourceKind? = null   // null = 沿用 provider
```

与 `provider` 的兼容策略（这是本草案唯一必须写死的约束）：

1. `provider` **保留为「主源 + API 方言」的唯一权威**。解析文件列表、构造 `modelPageUrl`、选择 QAIRT `release_assets.json` 仍然只看 `provider`。
2. `alternateSources` 只用于**降级重试**：主源列表/下载失败且失败原因可归因于网络或源不可用时，按顺序尝试下一个源；**每个源都必须回到同一套 size/SHA-256 校验**，因此换源不可能装入不同权重。
3. `alternateSources` 不参与 `apply/eligibility`，不参与芯片/机型排序，不改变任何下载准入结论。
4. 未填写 `alternateSources` 的条目行为与今天完全一致（默认空列表）。
5. 顺序固定为 `hf-mirror → huggingface.co → 自建镜像 → 上游 release/ModelScope`，或按 manifest 里 `source.priority` 显式声明；**不允许把自建镜像排在 hf-mirror 之前**，因为自建镜像的可用性只由我们承担。

需要显式说明的副作用：`sourceIdentity()` 会把 `provider.name` 和 `repoId` 算进身份，所以「主源换成镜像」会让旧下载状态失去 identity 匹配。第 2 节表格已确认这不会导致重复下载，只要 SHA-256 校验仍然通过；但**不要为了镜像去改条目的 `provider` 和 `repoId`**，用 `alternateSources` 作为附加源更安全。

## 4. `manifest.json` schema

每条目一份，放在镜像仓库根目录 `manifest.json`，同时汇总一份 `index.json` 供脚本使用。

```json
{
  "schemaVersion": 1,
  "entryId": "qwen_image_21_q4_k_m",
  "title": "Qwen-Image-2.1 · Q4_K_M GGUF",
  "mirrorRepo": "mca-models/mca-qwen_image_21_q4_k_m",
  "mirrorRevision": "0123456789abcdef0123456789abcdef01234567",
  "generatedAtUtc": "2026-12-03T06:00:00Z",
  "sensitive": false,
  "gated": false,
  "license": {
    "id": "qwen-research",
    "name": "Qwen Research License",
    "url": "https://huggingface.co/Qwen/Qwen-Image-2.1/blob/main/LICENSE",
    "files": ["LICENSE", "NOTICE"]
  },
  "files": [
    {
      "role": "DIFFUSION",
      "path": "qwen-image-2.1-Q4_K_M.gguf",
      "sizeBytes": 4199565024,
      "sha256": "631d532e7ca71e8d90a87c71d3699761a812039d22e3370e87498d87754660fe",
      "source": {
        "provider": "MODELSCOPE",
        "repo": "unsloth/Qwen-Image-2.1-GGUF",
        "revision": "master",
        "path": "qwen-image-2.1-Q4_K_M.gguf",
        "sizeBytes": 4199565024,
        "sha256": "631d532e7ca71e8d90a87c71d3699761a812039d22e3370e87498d87754660fe",
        "sha256Origin": "modelscope:Sha256"
      }
    }
  ]
}
```

字段规则：

| 字段 | 规则 |
| --- | --- |
| `entryId` | 必须等于目录里的 `id`；镜像仓库名由它派生 |
| `mirrorRepo` / `mirrorRevision` | 镜像侧坐标；`mirrorRevision` 必须是**不可变** commit（不能用 `main`），否则 manifest 与字节会漂移 |
| `files[].path` | 镜像仓库内的相对路径，**逐字等于**上游 path 或上游 basename（第 2 节） |
| `files[].sizeBytes` | 逐字节精确；必须等于目录 `expectedSizeBytes`（若目录有 pin） |
| `files[].sha256` | 64 位小写 hex。**HF LFS 的 `lfs.oid` 就是 SHA-256，ModelScope `repo/files` 的 `Sha256` 字段也是 SHA-256**，两者都可直接采信；普通（非 LFS）HF 文件只有 40-hex Git blob，**不能**填进这里，必须下载实算 |
| `files[].source` | 上游原始坐标 + 该 SHA-256 的取值来源，便于审计复算 |
| `license` | 许可证 id + 条款 URL + 随附文件名；`other` / `creativeml-openrail-m` / `qwen-research` 必须随附 LICENSE 与 NOTICE，不能只写一个 id |
| `gated` | 受限仓库或敏感内容：仓库需开 gated，下载需要 Token 并接受条款 |

`sha256Origin` 允许的取值：`hf:lfs-oid`、`modelscope:Sha256`、`downloaded:Get-FileHash`、`catalog:pin`。最后一种只能用于**核对**，不能作为生成依据。

## 5. 上传顺序

三条试点（体积中等、国内高频、许可证相对清晰、且分别覆盖三种打包形态）。**可见性以 `plan.ps1` 的实测分类为准**：试点 1 是 Qwen Research License（非商业/研究用途），必须做成 **gated** 仓库；试点 2、3 是 Apache-2.0，可公开。

| # | 条目 | 形态 | 主产物字节 | 主产物 | 整包（含依赖） | 可见性 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | `qwen_image_21_q4_k_m` | 3 组件跨 3 仓库 | 4,199,565,024（≈3.91 GiB） | `qwen-image-2.1-Q4_K_M.gguf` | 10,023,773,168（≈9.33 GiB） | **gated**（Qwen Research License，随附 LICENSE + NOTICE） |
| 2 | `gemma4_12b_litertlm_gpu` | 单文件 LiteRT-LM | 6,195,740,192（≈5.77 GiB，由 manifest 从上游 `Sha256`/size 核定） | `gemma-4-12B-it-gpu.litertlm` | 同一文件 | 公开（Apache-2.0） |
| 3 | `longcat_image_q4` | 3 组件跨 3 仓库 | 3,591,090,400（≈3.34 GiB） | `comfy/LongCat-Image-Q4_0.gguf` | 8,609,467,172（≈8.02 GiB） | 公开（Apache-2.0；VAE/文本编码器同为 Apache-2.0 上游） |

三条试点总字节 24,828,980,532（≈23.13 GiB）。说明：目录评估把 `longcat_image_q4` 记作 3.31 GiB，此处按目录 `expectedSizeBytes` 复算为 3.34 GiB，差异来自四舍五入口径，字节数以 `expectedSizeBytes` 为准。

`plan.ps1` 的实测分类把试点 1 归入 `gated`（非商业许可），试点 2、3 归入公开候选——这正是本方案要求的行为：**先按要求完成许可判断，再决定仓库可见性**，而不是先公开再补文件。

试点通过后的扩张顺序 = **体积从大到小**。口径必须说清：`plan.ps1` 按**目录 pin 的字节数**排序，把目录里没有 pin（体积要等 `manifest.ps1` 从上游核定）的条目排在已核定条目之后。因此真实执行顺序是「先已核定的大包，再核定其余条目后按体积插入」。

审计文档给出的候选降序（含待核定条目，仅供排序参考）：

1. 大于 5 GiB：`qwen35_35b_a3b_iq2_xxs`(10.88)、`google_gemma4_26b_a4b_iq2_xxs`(8.99)、`glm47_flash_tq1`(7.76)、`qwen_image_2512_q2`(7.21)、`gemma4_12b_litertlm_cpu`(6.41)、`gemma4_12b_litertlm_gpu`(5.77，试点 2)；
2. 2–5 GiB：`mediatek_anima_npu_np9`(两变体合计 4.77)、`qwen_image_21_q4_k_m`(3.91，试点 1)、`longcat_image_q4`(3.34，试点 3)、`gemma4_e4b_litertlm_gpu`(3.08)、`z_image_turbo_q4`(2.41)、`flux2_klein_4b_q4`(2.29)、`bitcpm4_cann_8b_tq2`(2.21)、`gemma4_e2b_litertlm_gpu`(2.18)；
3. 小于 2 GiB：`gemma4_e2b_litertlm_npu`（新核定 2,722,352,245 字节 ≈2.53 GiB，原先只能按整仓 25 GiB 估）、`anima_preview_q4`、`bitcpm4_cann_3b_tq2`、`bitcpm4_cann_1b_tq2`、`minicpm_v46_q4`；
4. `config.json` 型 MNN 包（`gemma4_e2b_iq4`、`gemma4_e4b_iq4`、`qwen35_08b_mnn36`、`qwen35_2b_q4`、`qwen35_4b_uncensored_mnn`、`qwen35_9b_uncensored_mnn`、`sd15_mnn_512_quality`、`mnn_sana_edit_v2`）：**最后做**。它们是多文件包，单个 `config.json` 之外还有权重与分词器，必须先补全组件清单才能算准体积。

`plan.ps1` 实测的已核定体积排序（前 4 名）：`qwen_image_2512_q2` 11.43 GiB、`longcat_image_q4` 8.02 GiB、`z_image_turbo_q4` 5.05 GiB、`flux2_klein_4b_q4` 4.93 GiB（均为整包合计，含文本编码器/VAE）。其余条目体积为 `size?`，等 `manifest.ps1` 核定。

**不要按「先小后大」排**：小包省不了多少带宽，却同样要占用审核与维护注意力；大包才是用户当前最容易失败的地方。

## 6. 敏感内容：建议 gated，而不是公开

按名称特征（`uncensored` / `abliterated` / `nsfw`，见评估文档第八节方法）命中 10 条：

```
gemma4_e2b_litertlm_cpu (2.37 GiB)   gemma4_e4b_litertlm_cpu (3.41 GiB)
gemma4_e2b_uncensored_gguf (3.19 GiB) gemma4_e4b_uncensored_gguf (4.97 GiB)
gemma4_26b_a4b_abliterated_gguf (15.64 GiB)  qwen35_2b_abliterated_gguf (1.18 GiB)
ling30_tiny_qnn (3.71 GiB)  qwen35_08b_uncensored_mnn / _4b_ / _9b_ (体积 0，整包未固定)
```

处置建议：

- 这些条目**永远不公开托管**；如果确实要放，必须开 HF **gated** 仓库（用户接受条款后才有权访问），并保持 `gated: true` 与 `license.files` 齐全。
- 目录侧只保留「需要登录/需接受许可」的说明，**不提供绕过上游许可的下载路径**。
- 更简单的做法是**什么都不做**：这些条目继续直连上游，下游用户自带凭据。
- 内容风险按名称判定，不等于逐条读过模型卡；最终合规判断必须人工复核，脚本不得自动把它降级为可公开。

同样按 `gated` 处理的还有 5 条 `Mr-J-369/*`（上游本身 401）：它们的产物文件名已 pin 且带 SHA-256，但**匿名不可获取**；镜像前必须先确认上游是否允许转存。

## 7. 仍无法镜像 / 需要人工决策的条目

| 类别 | 条目 | 原因 | 脚本行为 |
| --- | --- | --- | --- |
| 上游 401 | 5 条 `Mr-J-369/*` | 匿名列目录即 401（`hf-mirror.com` 与 `huggingface.co` 都 401） | 跳过，`upstream-401` |
| 无可用产物 | `gemma4_e4b_litertlm_npu`、`gemma4_12b_litertlm_npu` | 仓库确实没有对应 Qualcomm 文件（详见任务报告） | 跳过，`artifact-absent` |
| Release 资产型 | 8 条（5 QAIRT chat + 3 Gen5 image） | 产物不在仓库里，而是 publisher `release_assets.json` 指向的 S3 资产 | 跳过，`release-asset`（manifest 只能登记上游坐标，不能复制权重） |
| 组件由代码构建 | 10 条（MNN / `config.json` 型包） | 文件清单在 Kotlin helper 里，目录文本读不出体积 | 跳过，`components-unknown`，需先补组件清单 |
| 许可证待核 | `sd_turbo_512_experimental`、`sdxl_base_qnn228`、`cyberrealisticxl_qnn228` | 上游未声明许可证 | 跳过，`license-unverified`（人工决定后才能镜像；脚本没有放行开关） |

> 这些跳过都是**脚本的默认行为**，没有「强制放行」开关：需要例外时改脚本参数并写进评审记录，而不是让默认路径越过许可与 401。

## 8. 脚本骨架（`scripts/model-mirror/`）

| 脚本 | 作用 | 网络 | 是否会写远端 |
| --- | --- | --- | --- |
| [plan.ps1](../../scripts/model-mirror/plan.ps1) | 读目录 Kotlin 源 → 排序后的上传清单（体积、许可证、敏感标记、跳过原因） | 可选 `-ProbeAccess` | 不会 |
| [manifest.ps1](../../scripts/model-mirror/manifest.ps1) | 从上游 API 取 `Sha256` / LFS `oid` + size → 生成 `manifest.json` | 是（只读） | 不会（默认只输出到 `build/tmp`） |
| [upload.ps1](../../scripts/model-mirror/upload.ps1) | 生成 `huggingface-cli upload` 命令；**默认 dry-run，只打印** | 否 | **只有同时给 `-Apply -ConfirmUpload` 才执行** |

### 8.1 使用顺序

```powershell
$env:TMP = 'E:\MAC\build\tmp'; $env:TEMP = 'E:\MAC\build\tmp'

# 1) 清单（含跳过原因）
.\scripts\model-mirror\plan.ps1

# 2) 元数据复核（可选联网确认可访问性）
.\scripts\model-mirror\plan.ps1 -ProbeAccess

# 3) 生成 manifest（只读上游，写到 build\tmp\model-mirror\manifest）
.\scripts\model-mirror\manifest.ps1 -EntryId qwen_image_21_q4_k_m

# 4) 只看将要执行的命令（默认就是 dry-run）
.\scripts\model-mirror\upload.ps1
```

### 8.2 本次实测输出（骨架已真实跑通，未上传）

`plan.ps1` 对当前目录的实测结果：

| 指标 | 数值 |
| --- | --- |
| 目录条目 | 55 条（3 个 catalog 文件） |
| 可公开镜像 | 16 条（已知体积合计 ≈29.43 GiB；另 12 条体积待 manifest 从上游核定） |
| 需 gated | 11 条（10 条敏感 + 1 条非商业许可；另有 OpenRAIL-M / 非商业条目按 gate 处理） |
| 跳过 | 28 条：`upstream-401` 5、`license-unverified` 3、`artifact-absent` 2、`components-unknown` 10、`release-asset` 8 |

产物：`build/tmp/model-mirror/plan.csv`（逐条）、`plan-files.csv`（逐文件上游坐标与 pin）、`plan-summary.txt`。

`manifest.ps1` 对 4 条（试点 1–3 + `gemma4_e2b_litertlm_npu`）实测生成 manifest，SHA-256 全部取自上游元数据（`modelscope:Sha256` / `hf:lfs-oid`），没有一条需要下载实算；`cyberrealistic_sd15_qnn228`（401）被报告为 `plan skip: upstream-401` 并跳过。

`upload.ps1` 默认 dry-run 打印命令；试跑时 `qwen_image_21_q4_k_m` 因 gated 被 `SKIP`，其余 3 条打印出 `huggingface-cli upload` 命令；`-Apply` 不带 `-ConfirmUpload` 时退出码 3 且不上传。

## 9. 风险与回退

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| `hf-mirror.com` 是第三方单点 | 镜像源本身也可能挂 | **必须保留上游直连与 `huggingface.co` 兜底**；多源列表按第 3 节顺序降级；绝不能在目录里删掉原 `provider` 路径 |
| 自建镜像成为新的单点 | 换一个不可控单点而已 | 三方源并存 + 每次换源都重新校验 size/SHA-256；`alternateSources` 只是附加 |
| 上游更新导致字节漂移 | 已安装包无法复用、manifest 失效 | 所有 pin 用不可变 revision；manifest 记 `mirrorRevision`；漂移时重新生成 manifest 而不是覆盖旧版本 |
| 许可证/条款随附不足 | 合规风险 | `license.files` 强制包含 LICENSE/NOTICE；`other` / `openrail` / `qwen-research` / 非商业模型（Anima、MediaTek 包）逐条人工复核 |
| 敏感内容被公开托管 | 账号被限流/下架 | 第 6 节：默认不托管，必须 gated，且脚本默认跳过 |
| 存储与带宽成本 | 公开仓库配额、下载限速 | 先 3 条试点（≈23 GiB），验证速度与稳定性再扩；依赖仓库去重省 ≈4.67 GiB |
| 违反 HF 条款（转存限制） | 仓库被删 | 上传前逐条确认上游许可允许再分发；无法确认的一律不镜像 |
| 目录数据与镜像不同步 | App 选错文件 | manifest 生成后必须回填/校对 `recommendedFileName`；本任务已把先前 5 条错误的 QAIRT 名称与本条 LiteRT NPU 名称修正为上游真实资产名 |

回退：所有镜像仓库可独立删除，不影响 App（因为 `alternateSources` 为空时行为不变）；manifest 只是文件，不进 APK；脚本不进构建链路。

## 10. 本次交付的边界（NOT_RUN）

- **未上传任何文件**，未创建任何 HF/魔塔仓库，未使用任何 Token。
- 未修改生产下载/解析代码；多源列表（第 3 节）和 `alternateSources` 只是**草案**，没有实现。
- 未做真实速度/稳定性测量（需要真实上传与外部网络时段）。
- 未做许可证法律判断（第 6、9 节的要求都是工程侧的「必须附文件、必须人工复核」）。
- 未在真机上验证镜像源的实际下载成功率。
