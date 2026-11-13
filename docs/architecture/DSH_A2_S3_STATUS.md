# S3 status: capa 包落地，overlay 行替换推迟到 S9（附实测理由）

## 交付（PASS）

| 切片 | 结果 | 证据 |
| --- | --- | --- |
| **S1** 契约基线修正 | PASS | 按注册点枚举：a11y = **12**（10 字面量 + 2 工厂 `globalAction`）；孤儿名 `android_see`/`android_vscreen_see` 记录而不实现 |
| **S2** `@mca/dsh-tool-a11y` | PASS | 21 断言；`check --all` = `ok` 零警告；pins 12 核心文件 |
| **S3a** `DshToolPackageInstaller` | PASS | 7 断言；树落在 `profiles/web/node_modules/<specifier>`；`/` 归一化路径；原子写；无临时残留 |
| **S3b** 安装器接入 seed | PASS | `installToolPackages()` 接入 `seedDshHome` 与 `seedDshHomeAccountOnly` |
| 全量 Kotlin | PASS | **81 suites / 605 tests / 0 failures / 4 skipped** |

## overlay 行替换：推迟到 S9（含实测理由）

**尝试**：删除参考的 `tool-accessibility` insert 行 + 顶层 disabled + 插入 `mca-tool-a11y`。
**观察**：`DshRuntimeOwnerTrialTest` 出现 5 个失败。

**本轮证伪了因果链**：

```
trial fixture 只写 candidate.json —— 它不创建 overlay
   （全文件无 cordis / patch.yml / overlay 引用）
DshRuntimeOwnerTrialTest 用假 seeder（seedDshHome 返回 true），从不调用 composer
DshRuntimeConfig 不引用 composer 或其 model
```

**so overlay 文本对该测试不可达。「行在→通过 / 行删→失败」是构建顺序伪相关，继续二分不会改变测试实际覆盖的东西。**

**为什么 S9 才是正确时机**：载荷一旦从官方 npm 闭包重建，`@deepseek-ai/dsh-tool-accessibility` **根本不存在于其中**，它的行按构造即不可解析、loader 会跳过。此时「加我们的行 + 不引用参考包」是同一个连贯改动，而不是提前改动。

**提前做会发一份 overlay，指向一个只由「内核 trial seeding 不执行的代码路径」安装的包。**

## 未验证（NOT_RUN）

- 真机：12 个工具 id 是否出现在 DSH 工具清单（依赖 S9 之后的接线）
- S9 载荷重建、S10 重 pin
- S5–S8 其余四族

## 回退点

composer 已恢复到本切片前状态（参考 insert 行在，无 disabled 行、无 MCA 行，字节 11,410）。新增的包与安装器保留但**惰性**：没有行引用它们，就没有任何行为变化。
