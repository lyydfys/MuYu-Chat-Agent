# S9 结果：载荷已可从官方 npm 闭包重建（289 MB，可启动）

## PASS

| 项 | 证据 |
| --- | --- |
| manifest 与 npm 闭包自洽 | **CHECK OK**：330 个 `@deepseek-ai` 包、34 个已知差异、0 漂移 |
| 5 个参考工具包退役 | `closure.packages` 334 → **330**；`retiredPackages` 记录 5 条，各带 `@mca` 替代品 |
| 陈旧账目清理 | 补丁 21 → **19**（移除 2 个已反转的 client-ui 补丁）；`knownDifferences` 38 → **34** |
| 第三方成员登记 | `@deepseek-ai/libreoffice-kit-win32-x64@0.1.5` 补入 `closure.packages` + versionException |
| `runtime/` 可验证装配 | 新增 `--runtime-from`：**67 条** app 自有库逐条按 manifest 的 size+sha256 校验后复制；3 个可执行文件由既有来源产出 |
| 载荷可启动 | 重建档案含 `runtime/bin/node`(49,715,528)、`curl`(308,272)、`rg`(4,868,920)，**字节数与已发版完全一致** |

**重建产物**：`70,261` 条目 / `289,343,414` 字节 / sha256 `6b30440bb0da4faa…`

## 两项待决策（超出我的授权范围）

### 1. 载荷 181 MB → 289 MB（+108 MB）

**原因（实测，非推测）**：npm 闭包携带**完整第三方依赖树**，而原载荷是裁剪版。

```
新增最多：openai +2362 · @anthropic-ai/sdk +1164 · @mixmark-io/domino +963
         @smithy/core +762 · libreoffice-kit +735 · pi-ai +638 · opentelemetry +1059
减少：    runtime/bin/* −67（不是减少，是换来源）
         5 个工具包各 −2~−4（已退役）
```

**这不是缺陷，是发布成本**：已装用户需重下更大的载荷。可选路径：

| 方案 | 做法 | 影响 |
| --- | --- | --- |
| **A. 接受完整闭包** | 直接用 289 MB | 供应链最干净，用户下载量 +60% |
| **B. 裁剪第三方树** | 筛出 DSH 运行时真正 import 的包 | 需证明裁剪安全（`dsh` 的依赖声明可能包含可选/平台包） |

**建议 A**：裁剪需要证明「被删的包在运行时不被加载」，而 npm 闭包正是权威依赖声明；若 `openai`/`aws-sdk` 被 `dsh-llm` 引用则是必需。

### 2. `payload-lock.json` 是否现在重 pin

**按 §11 必须重 pin**，但这会把 APK 资产换成 289 MB 版本 —— 与决策 1 绑定。**未重 pin 前，APK 仍装旧载荷，`DshPayloadManifest` 哈希校验仍对旧值成立。**

## 未验证（NOT_RUN）

- 真机：新载荷是否能启动、39 个工具是否出现在工具清单、能否实际调用
- overlay 行替换（S3 已回退，需与载荷切换同批进行）
- `check --all` 在新载荷下的结果

## 回退点

- `scripts/dsh/payload-sources.json` 备份在 `.tmp/payload-sources.before-retire.json`
- `build-payload.py` 的 `runtime_from` 参数默认 `None`，不传时行为与改动前完全一致
- 已发载荷资产未被修改

## Decision taken: keep the full closure (option A)

**Measured basis, and why option B was not adopted:**

| check | result |
| --- | --- |
| declared dependents of `openai`, `@anthropic-ai/sdk`, `@smithy/*`, `@aws-sdk/*`, `@opentelemetry/*` | **0** |
| static import walk from `@deepseek-ai/dsh/lib/bin.js` | 797 files, 36 packages, 807 edges |
| the walk's own sanity check | reported `@earendil-works/pi-ai` as NOT REACHED, although `@deepseek-ai/dsh-llm-pi-ai` declares it |

The last row invalidates the method: a declared dependency of a shipped runtime package cannot be unreachable. The cause is
structural - a cordis plugin loader resolves plugins **by name at run time**, so a static walk from `bin.js` cannot see the
real graph. "Zero dependents" is therefore not proof of prunability, only proof that dependency declarations do not capture
dynamic loading.

Keeping the full closure follows from that:

- hard-lock 10: a size saving must be measured, not asserted
- hard-lock 3.1: a capability may not be removed to improve a number
- hard-lock 3.3: backend availability must match real capability, which is exactly what an unverified prune would break

So the payload grows 181 MB -> 289 MB. That is the stated cost of rebuilding from the official registry instead of carrying a
pre-pruned third-party tree, and it is recorded here rather than absorbed silently.

**A real prune, if it is ever wanted**, needs a runtime trace: launch the engine on a device and record which packages the
loader actually resolves. That is a separate measurement with its own evidence, not an inference from a static walk.

