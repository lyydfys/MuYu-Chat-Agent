# 推荐模型自建魔塔镜像评估（2026-12-03）

## 结论先行

**可以搬，但只能搬一部分。** 54 条推荐模型里，**33 条适合自建镜像**（其中 23 条体积可精确核定为 **约 69.8 GiB**），
**10 条因内容政策不能托管**，**6 条许可证待核**，**5 条上游需要授权**。

| 分类 | 条目 | 体积 | 含义 |
| --- | --- | --- | --- |
| ✅ 可镜像候选（文件已固定） | **23** | **≈69.8 GiB** | 许可证可再分发、内容合规、链接已验证 |
| ⚠️ 可镜像候选（未固定文件名） | 10 | 无法精确（仓库总量 0–25 GiB） | 目录没写文件名，**必须先补**，否则 App 会挑错变体 |
| ⚠️ 许可证待核 | 6 | ≈15.3 GiB | `creativeml-openrail-m` / 空白的 `unknown` |
| ❌ 内容政策不允许 | **10** | **≈34.5 GiB** | uncensored / abliterated，魔塔会审核下架 |
| ❌ 无可用链接 | **5** | — | HF 返回 401，需登录并接受许可 |

全部 54 条的仓库体积合计 ≈174.3 GiB（含未固定文件名条目的仓库总量，实际不会全量下载）。

---

## 一、明确不能托管的 10 条（≈34.5 GiB）

内容属性与魔塔审核冲突，**即使许可证允许也不要放到实名账号上**：

| 条目 | 体积 | 说明 |
| --- | --- | --- |
| `gemma4_26b_a4b_abliterated_gguf` | 15.64 GiB | Gemma4-26B abliterated |
| `gemma4_e4b_uncensored_gguf` | 4.97 GiB | 无审查 |
| `ling30_tiny_qnn` | 3.71 GiB | Ling-3.0-tiny **abliterated** |
| `gemma4_e4b_litertlm_cpu` | 3.41 GiB | abliterated LiteRT |
| `gemma4_e2b_uncensored_gguf` | 3.19 GiB | 无审查 |
| `gemma4_e2b_litertlm_cpu` | 2.37 GiB | 无审查 LiteRT |
| `qwen35_2b_abliterated_gguf` | 1.18 GiB | abliterated |
| `qwen35_08b_uncensored_mnn` / `_4b_` / `_9b_` | 0 | 无审查 MNN |

**处置**：保留上游直连；需要 HF Token 的走用户自带凭据。

## 二、5 条上游需要授权（无法匿名下载）

```
Mr-J-369/CyberRealistic_Final-SD1.5-qnn2.28
Mr-J-369/RealisticVisionHyper-SD1.5-qnn2.28
Mr-J-369/DreamShaper-SD1.5-qnn2.28
Mr-J-369/MeinaMix-SD1.5-qnn2.28
Mr-J-369/RealismByStableYogiV8.0_DMD2_ALT-SDXL-qnn2.28
```

**处置**：App 里标注「需要 HF Token」，或换公开镜像源。

## 三、6 条许可证要人工核

| 条目 | 体积 | 许可证 |
| --- | --- | --- |
| `sd_turbo_512_experimental` | 4.86 GiB | 未声明 |
| `sdxl_base_qnn228` | 3.50 GiB | 未声明 |
| `animagine_xl_v4_qnn228` | 3.49 GiB | creativeml-openrail-m |
| `cyberrealisticxl_qnn228` | 3.49 GiB | 未声明 |
| `qualcomm_sd15_gen5_qnn` / `qualcomm_sd21_gen5_qnn` | 0 | creativeml-openrail-m |

`creativeml-openrail-m` 属于"可商用但有使用限制"的一类，镜像前要读条款并随附 LICENSE。

## 四、最值得先镜像的大包（23 条候选里排前 12）

| 体积 | 条目 | 许可证 | 源 |
| --- | --- | --- | --- |
| 10.88 GiB | `qwen35_35b_a3b_iq2_xxs` | apache-2.0 | ModelScope |
| 8.99 GiB | `google_gemma4_26b_a4b_iq2_xxs` | apache-2.0 | HuggingFace |
| 7.76 GiB | `glm47_flash_tq1` | mit | ModelScope |
| 7.21 GiB | `qwen_image_2512_q2` | apache-2.0 | ModelScope |
| 6.41 GiB | `gemma4_12b_litertlm_cpu` | apache-2.0 | ModelScope |
| 5.77 GiB | `gemma4_12b_litertlm_gpu` | apache-2.0 | ModelScope |
| 3.91 GiB | `qwen_image_21_q4_k_m` | other（需随附许可） | ModelScope |
| 3.31 GiB | `longcat_image_q4` | apache-2.0 | ModelScope |
| 3.08 GiB | `gemma4_e4b_litertlm_gpu` | apache-2.0 | ModelScope |
| 2.41 GiB | `z_image_turbo_q4` | apache-2.0 | ModelScope |
| 2.29 GiB | `flux2_klein_4b_q4` | apache-2.0 | ModelScope |
| 2.21 GiB | `bitcpm4_cann_8b_tq2` | apache-2.0 | ModelScope |

前 12 条合计约 **64 GiB**，已覆盖"用户最可能下载的大包"的绝大部分。

## 五、10 条未固定文件名的候选（必须先补数据）

```
gemma4_e2b_litertlm_npu     gemma4_e4b_litertlm_npu    gemma4_12b_litertlm_npu
qwen3_vl_4b_qairt_w4a16     qwen3_06b_qairt_w4a16      qwen3_4b_2507_qairt_w4a16
qwen3_8b_qairt_w4a16        qwen25_vl_7b_qairt_w4a16   qualcomm_controlnet_canny_gen5_qnn
mediatek_anima_npu_np9
```

这些条目 `recommendedFileName` 为空。App 目前只能"挑第一个文件"，而 CPU/GPU/NPU 的图不同，**挑错就是装错变体**。
镜像前必须补文件名（这一步是纯数据改动，不依赖托管，价值最高）。

## 六、如果全镜像，成本与风险

| 项 | 估算 |
| --- | --- |
| 存储 | 固定文件候选 ≈70 GiB；若含未固定文件名条目，可能再 +30 GiB |
| 带宽 | 魔塔免费额度有限，被大量拉取可能限速，反而比 hf-mirror 慢 |
| 维护 | 上游更新需重抓、重算 SHA、重传，必须自动化，否则半年后过期 |
| 账号风险 | 内容审核；误传"无审查"权重可能限流或下架 |
| 合规 | `other` / `openrail` / `qwen-research` 都要随附 LICENSE 与 NOTICE |

## 七、建议落地顺序

1. **补 10 条文件名**（数据改动，立刻提升 App 可用性）
2. **5 条 401 加「需 HF Token」标注**，或换公开源
3. **试点镜像 3 条**：`qwen_image_21_q4_k_m`、`gemma4_12b_litertlm_gpu`、`longcat_image_q4`
   （大体积 + 国内高频 + 许可清晰），验证魔塔实际速度与稳定性
4. 试点 OK 再扩到其余候选；**敏感 10 条永不托管**
5. 同步脚本 + SHA-256 manifest 随试点一起做

## 八、方法说明

本表由脚本按**生产同款解析路径**产出：

1. 列仓库文件（ModelScope `Recursive=true`、HF `tree?recursive=true`）
2. 按 `recommendedFileName` 匹配真实路径
3. 读文件体积 / 仓库总量
4. 读许可证元数据（HF `cardData.license`、ModelScope `License`），并做别名归一化
   （`Apache License 2.0` → `apache-2.0`，`openrail` → `creativeml-openrail-m`）
5. 按仓库名/文件名/路径中的 `uncensored`、`abliterated`、`nsfw` 打内容风险标

产物：

- `build/tmp/rec-audit.csv` —— 逐条链接审计（OK / 401 / 未列出）
- `build/tmp/mirror-inventory.csv` —— 本表原始数据（含每个条目的体积来源与许可证原文）

## 九、已知局限

- 10 条未固定文件名的条目只知道仓库总量，不知道单次下载量
- `qualcomm/Stable-Diffusion-v1.5`、`v2.1` 这类把权重放在 Release 资产的仓库，本表按 0 GiB 记；
  实际体积需按 Release 资产核算（App 若走 release-asset 分支则仍可用）
- 内容风险按**名称特征**判定，不是逐条读模型卡；最终合规应由人复核
