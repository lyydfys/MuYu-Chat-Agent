# S3c：overlay 行接线的因果链已查明，架构方向已定

## 本轮查明的完整因果链（此前两次判断都错了）

```
DshRuntimeOwner.startTrial
  → DshTrialGenerationHost.startTrial
    → seedTrialHome()                                    DshTrialGenerationHost L495
      → DshGatewayConfigSeeder(trialConfig).seedAccountOnly()   L500
        → installMcaToolPackages()   ← 本轮新增的注入点
        → DshOverlayComposer.compose(...)                L245
```

**我此前两次断言「trial 不读 overlay」，依据都是 grep 测试文件（只找到 `candidate.json`）。真实路径在 `DshTrialGenerationHost`，不在测试文件里。代价约 6 轮。**

**失败机制**：trial 用 `trialConfig` 构造自己的 seeder，合成一份指向 `@mca/dsh-tool-*` 的 overlay，而 trial home 里没有这些包（安装只在 `DshAndroidRuntimeAssembly`，trial 用假 deps 绕过它）→ 子进程启动失败 → `GATEWAY_UNAVAILABLE` → 后续断言（stop 传播、phase）全部连带失败。

## 已实现的架构（在仓库中，编译通过）

| 文件 | 改动 |
| --- | --- |
| `DshMcaPackageSource.kt`（新） | §7 合规的**类型化函数接口**：`fun read(specifier, relativePath): ByteArray?`；`DshMcaToolPackages` 持有 5 个包的显式文件清单与 `installInto()` |
| `DshGatewayConfigSeeder.kt` | 新增 `mcaPackages: DshMcaPackageSource? = null`（默认 null = 行为不变）；在 `compose()` **之前**调用 `installMcaToolPackages()` |
| `DshOverlayComposer.kt` | 新增 `includeMcaToolPackages: Boolean = false`；5 个 tool 行改为**条件发出** |
| `DshAndroidRuntimeAssembly.kt` | 构造 assets 读取器，同时传给生产 seeder |
| `DshTrialGenerationHost.kt` | 透传 `mcaPackages` 给自己的 seeder |

**核心不变量：**「**只有当能安装包时才发出该行**」。trial 传 `null` → 不发行 → overlay 不指向任何缺失包 → trial 行为与 HEAD 等值。生产传真实 source → 发行且随即安装。

## 未解决（本轮结束时仍不绿）

**快照测试仍失败（`GATEWAY_UNAVAILABLE`）**，且原因未定位到最后一环。已排除：Kotlin 源文件与仓库一致（173 个 .kt 全等）、trial 测试不读 assets/MANIFEST、载荷替换、`DshRuntimeConfig` 位置参数。

**已确认的归因事实**：`composer` 回退到 HEAD（其余不变）→ trial 全绿。所以 composer 的改动是触发点，但**为什么**在 `includeMcaToolPackages=false` 时仍影响 trial，尚未查明。

**快照当前状态：被我反复混改后不一致（HEAD 的 `DshMobileSeamInstaller` 与仓库其余文件不匹配），不能作为验证基准。** 需要一次干净的重新同步。

## 下一步（唯一正确路径）

1. **重建干净的快照**：从仓库完整复制 `core/dsh-runtime`，不留任何 HEAD/仓库混合状态。
2. 在该干净快照上跑全量 Kotlin，确认 S3c 是绿还是红。
3. 若红，用**单变量**二分（每次只改一个文件），而非本轮的多文件混改。
4. 绿后重建 APK、装机、真机验证 39 个工具出现在清单且可调用。

## 纪律教训（本轮最该记住的）

**「grep 测试文件」不能证明「路径不经过」某组件。** 真实调用链要从入口跟到执行，而不是在测试里找关键词 —— 我因此两次得出错误结论，共耗约 6 轮。
