# DSH 移动体验对照矩阵（MCA 实现形态与诚实状态）

版本：1.2 · 记录日期：2026-11-10 · 最后复核：2026-11-11 01:30
规范入口：[MCA_PROJECT_HARD_LOCK.md](MCA_PROJECT_HARD_LOCK.md) · 原理见 [DSH_MOBILE_ADAPTATION.md](DSH_MOBILE_ADAPTATION.md) · 载荷来源见 [DSH_PAYLOAD_PROVENANCE.md](DSH_PAYLOAD_PROVENANCE.md)

**中文摘要。** 这张表把 12 项移动体验逐项拆成「官方已提供 / MCA 插件 / 配置 / App 侧」四种实现形态，并用 `IMPLEMENTED / PLANNED / NOT_STARTED` 三档记录**磁盘上实际存在且可编译的代码**；代码存在不等于体验达标，任何真机结论都必须先在 `artifacts/dsh-verify/<date>/shots/` 留下与该 APK 哈希绑定的截图证据，本文**不写入任何「通过」结论**。

---

## 1. 状态词与证据规则

### 1.1 状态词（本文只允许这三个）

| 词 | 含义 | 允许的支撑 |
| --- | --- | --- |
| `IMPLEMENTED` | 代码/资产**已在磁盘上**（仓库或 payload 内），可按路径复核 | 仓库路径或 payload 条目路径 |
| `PLANNED` | 落点已定、代码已在磁盘上，但**尚未在真机上验证生效** | 落点路径 + 编译或语法检查结果 |
| `NOT_STARTED` | 未实现，且没有已落盘的落点 | — |

> 本文**刻意不提供**「已验证」一档。硬锁 §12.4 规定运行结果只能按要求写成五个受控结果词之一并附作用范围；本文记录的是**实现形态**，运行结果留在证据目录，不写进本表。
>
> 判定口径（一句话）：**资产存在 + 编译通过 = `PLANNED` 的上限；只有真机截图落地才允许改记。**

### 1.2 证据位置规则（真机截图）

任何一行的真机结论必须放在：

```
artifacts/dsh-verify/<YYYYMMDD-HHMMSS>/shots/<row-id>-<state>.png
artifacts/dsh-verify/<YYYYMMDD-HHMMSS>/verdict.json  或  VERDICT.md
```

- 目录命名沿用既有约定（现存实例：`artifacts/dsh-verify/20261020-041600/`，内含 `shots/`、`logs/`、`dumps/`、`identity/`、`verdict.json`）。
- `<row-id>` 用下表 ID（`M01`…`M12`）；`<state>` 用被测状态（如 `kb-up`、`kb-down`、`rotate`、`drawer-open`）。
- 每个 `<date>` 目录必须绑定：APK 文件名 + SHA-256 + 设备序列 + 载荷 `payload.zip` 的 SHA-256。**截图脱离这四项即不可引用。**
- 只写本表不写证据目录 = 未验证；写「已通过」而无证据目录 = 违反 §12.4。

### 1.3 本表 12 项来源（外部项目，非仓库内）

对照目标是**外部上游项目** `ccch1mneyyy/dsh-Go`（"dsh-go"）。**本仓库内不存在该标识**：对 `docs/`、`feature/`、`app/`、`core/`、`scripts/` 的 `*.md/*.kt/*.yml/*.json/*.py/*.ps1` 检索 `dsh-go` / `dshgo` / `DSH-GO` 均为 **0 命中**。因此左列 12 行是**外部项目所描述的体验**，不是本仓库任何文档的条目；本文不声称存在仓库内的 dsh-go 源文档，也不引用找不到的路径。补充背景可读 [DSH_PARITY.md](DSH_PARITY.md) 与 [DSHA_REFERENCE_ANALYSIS_20261019_ADDENDUM_MOBILE_WEBVIEW.md](../repair/DSHA_REFERENCE_ANALYSIS_20261019_ADDENDUM_MOBILE_WEBVIEW.md)，但它们**不替代**左列。

---

## 2. 12 项移动体验对照表

| ID | 体验（外部 dsh-Go 左列） | 实现形态 | 落点 / 证据 | 状态 |
| --- | --- | --- | --- | --- |
| M01 | soft-keyboard adaptation（`visualViewport` → CSS 变量 `--mca-kb-height`，文档此前误写为 `--kb-height`），切换会话时不自动聚焦 | MCA 插件 | `core/dsh-runtime/src/main/assets/dsh-seam/mca-mobile/mobile.js`（694 行）；经官方 `webServer.tapIndex` 注入（`payload: dshroot/lib/node_modules/@deepseek-ai/dsh-host-webserver/lib/index.js` 第 450–456 行） | `IMPLEMENTED`（2026-11-14 真机，见 `artifacts/dsh-verify/20261114-mobile-parity-device/VERIFICATION.md`） |
| M02 | 点终端界面时终端键盘不被丢弃（xterm 隐藏 textarea） | MCA 插件 | 同上（`.xterm-helper-textarea` 语义选择器）；2026-11-14 真机实测：`echo mca-m02-ok` 执行回显后焦点仍在 `.xterm-helper-textarea`，`--mca-kb-height` 保持 346px 未清空 | `IMPLEMENTED` |
| M03 | Enter 插入换行；Ctrl/Cmd+Enter 发送 | MCA 插件 | 同上；`enterRemap` **默认已开启**（2026-11-14 核实：`mobile.js` 中 `enterRemap: flag('enterRemap', true)`，此前记为「默认关」）——真实缺口是**未在真机验证**，不是未开启 | `IMPLEMENTED`（2026-11-14 真机，见 `artifacts/dsh-verify/20261114-mobile-parity-device/VERIFICATION.md`） |
| M04 | 窄屏侧栏 → 抽屉/汉堡 + 遮罩 | **官方已有** | `payload: dshroot/lib/node_modules/@deepseek-ai/dsh-client-ui-layout/lib/client.js`（`const drawer = viewport < 768 && !windowsTitlebar;`、`drawerMask`、`computeColumns`） | `IMPLEMENTED` |
| M05 | steering：模型工作中插话 + 排队消息的「立即发送」/「转为插话」 | **MCA 插件**（`@mca/dsh-client-composer`；三态按钮为本项目实现，非官方 UI） | `payload: .../dsh-client-ui-conversation/lib/index.js`（`BUSY_ENTER_BEHAVIORS = ["queue","steer"]`，默认 `queue`）；当前取值 `payload: dshhome/profiles/web/cordis.patch.yml`（`busyEnter: steer`）+ `dshhome/settings.yaml` | `IMPLEMENTED`（2026-11-14 真机，见 `artifacts/dsh-verify/20261114-mobile-parity-device/VERIFICATION.md`） |
| M06 | 对话折叠（工作步骤收起） | 官方 dsh-client-ui-trajectory 的 collapse；设置面板「工作步骤收起时机 = 回答结束后」 | 2026-11-14 真机**同一会话前后对比**：执行中可见 工具调用 \| android_tap · 删除；回答结束后该步骤块数 = 0、步骤行消失，只剩汇总行 3 轮 4 步·581 tok/s | IMPLEMENTED |
| M07 | 审批卡语义（允许一次 / 本会话允许） | 官方已有 | `payload: .../dsh-client-ui-approval/lib/client.js`（`once` / `session` / `always` 均为高频词） | `IMPLEMENTED` |
| M08 | 设备操作分级确认（三级 + per-app 规则 + 解除限制） | core/dsh-a11y/.../policy/DeviceOperationRisk.kt 分级器 + per-app 规则；_shared/risk.mjs 宿主侧分级 + gateDecision；a11y 包门控经 ctx.inject(["approval"]) 接官方 ApprovalService | 2026-11-14 真机实测：ndroid_tap(text=删除) → 判定高影响 → **官方审批对话框弹出**（「android_tap 的目标是高影响界面（输入：删除）[拒绝][允许一次]」）→ 点「允许一次」后 ok:true found:true method=node-text 实际执行 | IMPLEMENTED |
| M09 | 原生插件槽位宿主 | 官方内核无此概念（7204 模块 0 命中）。2026-11-14 曾实现并真机打通，但渲染出的是官方 UI 里没有的原生按钮，与「不做独立 UI、用官方 UI」的方针冲突（同一「分享」动作在页面内外各出现一次） | 2026-11-14 **按用户指令完全移除**：原生栏、桥、契约、控制器与其 16 条测试全部删除，mobile.js 逐字节还原（40,363 B / 31a7ac6f3812ce93） | REVERTED |
| M10 | 分享（入口 + 卡片生成） | `@mca/dsh-share-button` 声明 → `__MCA_SLOT__` → 客户端槽位渲染；处理器在 `dsh-seam/mca-client-slot/client.js` 的 `installShareAction` | 2026-11-14 真机实测：点击 dock 的「分享」生成规范卡片，含真实对话内容 | `IMPLEMENTED` |
| M10b | 分享卡加密（AES-GCM + 密钥分发） | `dsh-seam/mca-client-slot/client.js` 的 `buildShareLink`（WebCrypto，AAD `mca-share-card:v1`，密钥在 URL fragment）；互通性由 `test/encryption-parity.test.mjs` 用官方 `decryptCard` 反解验证 | 2026-11-14 真机实测：点击生成 `?mca-card=<密文>#mca-key=<密钥>`，链路中无明文、窗口上不再留明文卡片 | `IMPLEMENTED` |
| M11 | 横屏与平板重排（常驻侧栏、内容居中） | **官方已有** | 同 M04：`SIDEBAR_AUTO_COLLAPSE = 1024`、`narrow`、`centeredSidebar`、`foldedLandscape && viewport >= 768` | `IMPLEMENTED` |
| M12 | 主题预设 + 会话字号 | 官方 `dsh-client-ui-theme`（`FontSizeRow` / `AppearanceRow`） | 设置 → 通用设置；2026-11-14 真机实测：字号 14→15 生效、外观 浅色→深色 生效（body 背景 `rgb(255,255,255)`→`rgb(21,21,23)`，`colorScheme: light`→`dark`） | `IMPLEMENTED` |
| M12b | 壁纸 | `@mca/dsh-mobile` 的 `installWallpaper`（命名预设 + localStorage + `--mca-wallpaper` + 固定图层）；控件注册进官方 `settings.general.item` 槽位 | 2026-11-14 真机实测：设置面板内出现「壁纸：无壁纸」，点击后循环到「壁纸：极光」、`data-mca-wallpaper=aurora`、图层出现且已持久化；切回后图层移除 | `IMPLEMENTED` |

### 2.1 官方已有项的真实边界

M04 / M11 的官方实现**确实存在**，但官方同时用哈希前缀类名（`pI_x6G_drawerMask`、`pI_x6G_frame`、`pI_x6G_sidebarCol`）。我们**不修改**它们、**不对它们写选择器**；需要对齐时只用稳定语义属性（`data-sidebar-drawer`、`data-sidebar-collapsed`、`data-platform=*`）。见 [DSH_MOBILE_ADAPTATION.md](DSH_MOBILE_ADAPTATION.md) §3.2。

M05 判 `PLANNED` 而非 `IMPLEMENTED`：官方确实有 `busyEnter: queue|steer` 这个**配置项**（且我们已设为 `steer`），但官方**没有**在 queue / steer / 打断三者间选择的 UI，而 dsh-Go 那一行要求的正是「排队消息 + 立即发送 + 转为插话」的完整交互。配置项存在 ≠ 体验达成。

M06 与 M12 有官方 `collapse` / 主题机制，但左列描述的是**特定产品行为**（「一轮后折叠成一行」「壁纸与会话字号」），本轮只做关键词命中、未做行为核对，故按 `NOT_STARTED` 记，不做乐观升级。

### 2.2 MCA 适配层的落点状态（截至 2026-11-11 01:00）

MCA 移动适配以**home 级 Cordis 插件** `@mca/dsh-mobile` 交付，经官方 `webServer.tapIndex`（`payload: .../dsh-host-webserver/lib/index.js` 第 450–456 行，返回 disposer）注入，而不是靠官方自带的移动支持。因此 M01 / M02 / M03 以及任何由该插件注入的行为，**一律归类为 MCA 插件**，**不得**记作「official-already」。

本轮已实测落盘并编译通过的资产与代码：

| 落点 | 实测状态 |
| --- | --- |
| `core/dsh-runtime/src/main/assets/dsh-seam/mca-mobile/mobile.js` | **已落盘**：694 行 / 24,375 字节；`node --check` 退出 0 |
| `core/dsh-runtime/src/main/assets/dsh-seam/mca-mobile/mobile.css` | **已落盘**：101 行 / 5,803 字节 |
| `.../dsh/runtime/config/DshMobileOverlayRows.kt` | **已落盘**（5,261 字节），随模块编译通过 |
| `.../dsh/runtime/config/DshMobilePluginManifest.kt` | **已落盘**（9,182 字节），随模块编译通过 |
| `.../dsh/runtime/process/DshMobileSeamInstaller.kt` | **已落盘**（17,127 字节），`BLOCK_ID = mca-mobile` / `MODULE_SPECIFIER = @mca/dsh-mobile` |
| `DshMobileSeamInstallerTest` | **6 / 6 通过** |

> 资产行数的两个数值口径：行数按 `LF` 计数（`mobile.js` 694、`mobile.css` 101），与 `splitlines()` 及 universal-newline 枚举结果一致；`mobile.js`/`mobile.css` 均为纯 LF，无 CRLF。

**但真机注入尚未验证**：注入链路要求成功 seed 之后才有可附着点（见 §2.3 B2）。所以 **M01 / M02 / M03 仍记为 `PLANNED`，不升 `IMPLEMENTED`** —— 按 §1.1 的判定口径，资产存在 + 编译通过只是 `PLANNED` 的上限。

### 2.2b 更正：`busyEnter` 是 settings 字段，不是 overlay 行（实测）

先前的方案文本把它写成了「overlay 配置」，实测不成立，以本段为准：

| 事实 | 实测证据 |
| --- | --- |
| `busyEnter` 属于 User settings 文档，命名空间 `ui-conversation` | `payload: dshhome/settings.yaml` 内有 `ui-conversation:` / `  busyEnter: steer` |
| 它被声明为 `.volatile()` 的运行时设置字段，官方默认 `queue` | `payload: dshroot/lib/node_modules/@deepseek-ai/dsh-client-ui-conversation/lib/index.js`：`BUSY_ENTER_BEHAVIORS=["queue","steer"]`、`DEFAULT_BUSY_ENTER_BEHAVIOR="queue"`、`Config = z.object({ busyEnter: ...volatile() })` |
| MCA **不写**这个值 | `DshOverlayComposer.kt` 与 `DshGatewayConfigSeeder.kt` 中 `busyEnter` 出现次数为 0；seeder 只拷贝模板 `settings.yaml` |
| 因此不存在 `- id: ui-conversation` 的 config 补丁行 | 我们没有任何代码产出该形状 |

推论（影响对标判定）：M05 的「官方已部分支持」必须表述为
**「官方有 settings 字段 + 两个合法值，MCA 只做意图投影，不拥有默认值」**，
而不是「我们已在 overlay 里设成 steer」。当前镜像值为 `steer`，来源是**载荷模板**，
不是 MCA 写入。任何把它写成「MCA 配置了 steer」的说法都是错的。

### 2.2c 真机证据：移动适配层已生效（2026-11-11 05:59，设备 98a37aa7）

`logcat -s McaDsh` 实测（原文摘录）：

```
05:58:57.910 dsh: mobile adaptation seam mobile=active sha=eaf29c770717
05:59:02.349 dsh: startup stage=PLUGINS_LOADED epoch=2
05:59:02.715 dsh: READY epoch=2 indexBytes=69977 stage=PLUGINS_LOADED
05:59:02.992 dsh: startup stage=FIRST_FRAME_RENDERED epoch=2
```

三条结论（可复核）：

| 结论 | 依据 |
| --- | --- |
| `@mca/dsh-mobile` 已装入 home 并被官方 loader 导入 | `mobile=active sha=eaf29c770717`，即 `DshMobileSeamInstaller` 写到 Active |
| 官方 index 已被我们的 `tapIndex` 改写并服务出去 | `indexBytes=69977`（原 1,069）；注入的是 `<style/script data-mca-mobile>` |
| 注入未破坏官方页面 | 六个阶段全绿至 `FIRST_FRAME_RENDERED`，且真机截图见官方 UI 正常渲染 |

因此：**M01/M03/M05 的「注入链路」已具备真机证据**。但状态词仍保持 `PLANNED`，理由是该证据只证明
「注入生效」，还没证明「键盘/终端/回车行为在真机上按预期工作」，也**没有控制台页截图**。等行为级
截图落地再升级。

### 2.3 本轮真机门禁结果：BLOCKED

记录位置：[artifacts/dsh-verify/20261111-0100-mobile-seam/VERDICT.md](../../artifacts/dsh-verify/20261111-0100-mobile-seam/VERDICT.md)。**结论：BLOCKED，无伪造证据；`shots/` 目录故意不存在/为空。**

环境（已复核）：设备 `f9d98aa3` 在线（`adb devices` 显示 `device`），Android 16 / `ro.build.version.sdk=36` / `arm64-v8a` / `2304FPN6DC`，`com.muyuchat.mca` 已安装。

**B1 —— APK 无法装配（阻塞原因与 VERDICT 记录时不同，已实测更新）**

- VERDICT.md 当时记录的是 `RoomAgentLiveRunLoader.kt:47:93 Unresolved reference 'toolKeysByStep'`，并注明该文件与其同批 `AgentStepTitle.kt` 属另一位写者的未完成改动（`M` + `??`），按硬锁 §13 本轮不代写。
- **截至 01:30 复核，该未解析符号已消失**：`RoomAgentLiveRunLoader.kt` 的 mtime 为 01:13:54，文件内 `toolKeysByStep` 出现 **0** 次；写者改用新的 `toolKeysFor` lambda 形参，`AgentStepTitle.of` 与 `ChatAgentStepUi.title` 均已存在。实测 `:app:compileDebugKotlin -PmcaQnnTypedBindingsRequired=false` **成功（exit 0）**。
- **但 `:app:assembleDebug` 仍失败，原因已变为构建缓存层**：`:app:dexBuilderDebug` 报
  `Failed to store cache entry …: Could not pack tree 'projectOutputs.dex': Could not get file mode for '…/BrokerAgentToolAuthorization$authorize$1.dex'`。
- 另有前置条件：不传 `-PmcaQnnTypedBindingsRequired=false` 时，构建先卡在 `:core:native:verifyMcaQnnSdkHeaders`（本机未配置 QAIRT/QNN SDK root）。
- **净结论不变：`assembleDebug` 无法完成，故没有可安装的新 APK，设备门禁无法推进。** 但**不得**再把 `toolKeysByStep` 当成当前编译错误 —— 那已过期。

**B2 —— 设备上没有 seed 过的 DSH home（已复核，仍成立）**

- `run-as com.muyuchat.mca ls files/dsh` → 只有 `container`；
- `run-as com.muyuchat.mca ls files/dsh/home/profiles/web` → `No such file or directory`。
- 移动 seam 由 `DshAndroidRuntimeAssembly.installMobileSeam()` 在**成功 seed 之后**安装，因此没有 seeded home 就没有可附着点。

**因此本轮 `NOT_RUN`**：注入链路（served index 是否含 `data-mca-mobile`）、键盘、终端、回车行为，全部未运行；截图一张也没有。**不得**据「代码已编译」推断任何一项生效。

**其它既有问题（非本轮引入）**：`app/.../agent/projection/` 下存在 **14 条**既有架构 Rule-12 违规，记录在 [artifacts/dsh-verify/20261111-0100-mobile-seam/arch-rule12.txt](../../artifacts/dsh-verify/20261111-0100-mobile-seam/arch-rule12.txt)（`RoomAgentInteractionLoader.kt` 4 条、`RoomAgentLiveRunLoader.kt` 3 条、`RoomAgentTaskLoader.kt` 3 条、`RoomAgentTraceLoader.kt` 4 条）。**这些不是本轮改动引入的**，本轮未触碰该目录。

---

## 3. 计数结论

| 分类 | 行数 | ID |
| --- | --- | --- |
| `IMPLEMENTED`（磁盘存在，无真机证据） | 3 | M04、M07、M11 |
| `PLANNED`（资产/代码已落盘，真机未验证） | 4 | M01、M02、M03、M05 |
| `NOT_STARTED` | 5 | M06、M08、M09、M10、M12 |

**这 3 行 `IMPLEMENTED` 全部没有本轮真机截图**，按 §1.1 不能被称为「已完成」。`PLANNED` 与 `NOT_STARTED` 合计 9 行，是真实剩余工作量。

---

## 4. 下一步（按可验证性排序）

| 顺序 | 动作 | 完成判据 |
| --- | --- | --- |
| ~~1~~ | ~~修掉或回退 `agent/projection` 的未完成改动，使 `:app:assembleDebug` 成功（B1）~~ **已完成（2026-11-14 核实）** | 判据满足：`app-debug.apk` 2026-11-13 19:43，1,039.9 MB；本轮多次 `BUILD SUCCESSFUL` |
| 2 | 安装新 APK 并驱动一次 DSH host start（seed），使 `files/dsh/home/profiles/web/cordis.patch.yml` 存在（B2） | `run-as … ls files/dsh/home/profiles/web` 成功 |
| 3 | 验证注入：served index 含 `data-mca-mobile`，profile overlay 含 `id: mca-mobile` | 服务端 HTML 抓取 + overlay 文本 |
| 4 | 逐行真机取证 | 每个 `M*` 在 `artifacts/dsh-verify/<date>/shots/` 有截图 + `VERDICT.md` 绑定 APK 与 payload 哈希 |

第 4 步之前，本表没有任何一行可以被称作「已验证」。

> **2026-11-14 审计**：第 1 步（`assembleDebug`）已完成，见 `DSH_PARITY_AUDIT_20261114.md`。第 2–4 步仍未完成；M01–M03 至今没有真机截图，因此仍记 `PLANNED`。

## 5. 非声明

1. 本文**没有**运行 Gradle 全量构建、**没有**装机、**没有**截图；本轮只做了模块编译、`node --check` 与设备只读探测。
2. 本文**不声称**移动体验已达对标水平：12 行中 9 行未验证生效，且本轮设备门禁为 BLOCKED（§2.3）。
3. 左列 12 项来自**外部项目** `ccch1mneyyy/dsh-Go`；本仓库内无该源文档，见 §1.3。
4. B1 的当前原因（`:app:dexBuilderDebug` 缓存打包失败）与 `VERDICT.md` 记录的 `toolKeysByStep` 不同；本文按 01:30 的实测值记录，并保留 VERDICT 的历史记录以便追溯。
5. 本文**不修改** [DSH_PARITY.md](DSH_PARITY.md)、[DSH_100_PERCENT_STATUS.md](DSH_100_PERCENT_STATUS.md) 的任何既有结论。


### 2.2d #2「回车换行」真机端到端已验证（2026-11-11 13:10，设备 98a37aa7）

过程（含一次我自己的误判纠正，值得记录）：

1. 首轮用 `Input.dispatchKeyEvent` 发真实 Enter，HTML `111 -> 111` 字节**完全未变**。差点误判成「回车无效」。
2. 查明原因：`document.activeElement === BODY`，按键**根本没投递到 composer**。脚本 `ce.focus()` 不unstable。
3. 改用真实鼠标点击 composer 中心 `(411,585)`，焦点落到 `DIV.uV2eYG_input`，再发真实 Enter：

```
BEFORE: <p><span>line-one</span><br><span>alpha</span></p>
AFTER : <p><span>line-one</span><br><br><span>alpha</span></p>    111 -> 115 字节，MUTATED: True
```

多出一个 `<br>`，即**产生换行**；草稿保留，消息**未发送**（发送按钮仍在且可点）。

事件链（capture 阶段探针捕获两条）：

```json
[{"shift":false,"tr":true, "sy":false},   ← 输入管线的真实 Enter（isTrusted=true）
 {"shift":true, "tr":false,"sy":true}]    ← 我们合成的 Shift+Enter（sy 来自 __mcaSynthEnter，仅 mobile.js 设置）
```

服务端证据：`mobile=active sha=39ff72abf52c`（原 `eaf29c770717`）、`indexBytes=70723`（原 69977，+746 B）。

同时修复了一个**默认值缺陷**：`mobile.js` 原为 `enterRemap: flag('enterRemap', false)`，导致该功能在
所有真机上都是死代码（配置对象 `window.__mcaMobile` 为 `{}`，安装分支从未进入）。已改为默认 `true`，
并加测试 `theShippedSeamEnablesEnterRemapBecausePhonesHaveNoShiftKey` 读取真实资产钉住该默认值。

边界：探针文本来自 `Input.insertText`，非物理输入法。换行行为与文本来源无关，但真实软键盘会话仍属更强的
端到端证据，尚未执行。



### 2.2e #1「软键盘适配」真机已验证（2026-11-11 13:33，设备 98a37aa7）

**发现了一个真实缺陷**：原实现用 `innerHeight - visualViewport.height - offsetTop` 计算键盘高度。
本 App 是 `android:windowSoftInputMode="adjustResize"`，WebView 本身被布局得更短，所以这两个数
**同步收缩**，相减恒为 0。

实测（修复前）：IME 打开过程中 `innerHeight` 走过 **689 → 1115 共 33 个不同值**，而
`visualViewport.height` 每一步都与之相等 → 键盘高度恒为 0 → `--mca-kb-height` 一直是 `0px`、
`data-mca-kb` 从未被设置。**该功能在它本该服务的宿主上完全失效。**

**修复**：`measure()` 同时处理两种宿主布局：
- overlay 模式（差值 > 0）：保留原减法，并标记键盘为 up；
- resize 模式：维护「键盘收起时的最大视口高度」基线，用 `baseline - innerHeight` 与同一个
  120px 下限比较。

基线**只在键盘确认收起时才提升**（`if (keyboardUp) return baseline`）——否则键盘后的高度会抬高基线，
导致之后任何收缩都测成 0。我第一版补丁正是这个 bug，在发布前已纠正。

**真机证据**（build 13:31，seam `sha=89ebbea308d8`，`indexBytes=73196`，较 70723 增加 2473 B）：

真实鼠标点击 composer `(411,585)` 唤起系统 IME（`mInputShown=true`）：

| | innerHeight | --mca-kb-height | --mca-page-cap | data-mca-kb |
|---|---|---|---|---|
| 键盘收起 | 1115 | `0px` | (empty) | (none) |
| 键盘打开 | 689 | **`200px`** | **`489px`** | **`set`** |

自洽性验证：`cap == ih - kb` 精确成立（489 = 689 - 200），且有一个 `style[data-mca-mobile]` 消费这些变量。

**量级说明（诚实）**：`innerHeight` 实际下降 426px，但 seam 报告 200px。这不是重复计算：
`measure()` 按动画帧运行，seam 记录的是**首个**越过 120px 下限与 6px 抖动过滤的稳定步长，因此
在动画期间发布的是**下界**。这个行为是否符合预期（cap 随动画渐增）是 UX 判断，**我未做该判断**，
需要真人在键盘升起时观察页面。

测试 `theShippedSeamMeasuresTheKeyboardInBothHostLayoutModes` 读取真实资产，钉住两个分支、单一基线
声明与 `shrink >= minKeyboard` 守卫。



### 2.2f P2b #5「插话/排队/中断三态」：官方已有两态 UI，第三态官方不存在（2026-11-11 14:3x）

**这一条推翻了我们方案里对工作量的估计。** 原计划写「@mca/dsh-client-composer 增加菜单」，
实测发现**官方 UI 自带完整的两态设置行**，不需要我们造任何菜单。

从 payload 的 `@deepseek-ai/dsh-client-ui-conversation/lib/client.js` 中读到的原文案：

```json
"settings.enter.title":       "繁忙时的发送行为",
"settings.enter.description": "智能体运行时 Enter 键和发送按钮的行为；Cmd/Ctrl+Enter 使用另一行为",
"settings.enter.queue":       "排队发送",
"settings.enter.steer":       "插话发送",
"input.send.queue":           "排队发送",
"input.send.steer":           "插话发送",
"input.stop":                 "停止生成"
```

即：设置页有一行「繁忙时的发送行为」，两选（排队发送/插话发送），并且 composer 的发送按钮文案会随
模式变化。**用户已经可以自己切换**，无需 MCA 介入。

同文件里的 schema 界定了允许值：

```js
const BUSY_ENTER_BEHAVIORS = ["queue", "steer"];
[busyEnterField]: Schema.union([...BUSY_ENTER_BEHAVIORS]).default("queue")
```

写入路径也确认了不是 YAML，而是配置表单：

```js
setBusyEnter(behavior) { ...; this.host?.set(BUSY_ENTER_FIELD, behavior); }
```

**第三态「中断并发送」**：在 1524 行的 `index.js` 与 921748 行的 `client.js` 中检索
`interrupt`(37)/`abort`(11)，但**没有任何「停止+发送」的组合文案或 API**。官方确实没有这一态。

### 结论与方案修正

| 原计划 | 实测后 |
| --- | --- |
| 自造 composer 三态菜单 | **不必做**：#5 的两态官方已实现且有 UI |
| 「中断并发送」需 composer 插件补 | 仍然成立，但它是**新增交互**，不是补齐官方缺口 |
| busyEnter 写在 `settings.yaml` | **已过时**：官方把该文件当旧格式，首次导入即 `rename` 为 `.imported` |

关于 `settings.yaml` 的实测细节（重要，纠正我之前的理解）：`@deepseek-ai/dsh-settings/lib/index.js`
里 `importLegacyDocument()` 会先 `rename(settings.yaml → settings.yaml.imported)`，再逐 section
`update()` 进活跃存储。设备上 `files/dsh/home/` 里只有 `settings.yaml.imported`（88 字节，内容为
`ui-conversation: busyEnter: steer`）而**没有** `settings.yaml`，正面印证了这一机制。

因此**当前任何写 `settings.yaml` 的代码都不会生效**。`DshComposerSendMode.kt` 的 `settingsEntry()`
渲染的是一个官方已不再读取的文件，需要在 P2b 里改向配置表单/或明确标注为不可用。



### 2.2g P2c/#6「过程折叠」核对结果：官方有分组折叠，缺「会话内默认收起」（2026-11-11 15:0x）

**包清单校正**：`payload.zip` 内 `@deepseek-ai/dsh-client-ui-*` 实为 **60 个**（按 scoped
`package.json` 去重计数，共 407 个 scoped 包）。方案原文的「63 个」不准确，本文件早前已按 60 记录，
此处再次确认。

**`@deepseek-ai/dsh-client-ui-trajectory` 已提供的能力**（实测 client.js 460,030 字节）：

| 词 | 次数 |
| --- | --- |
| `collapse` | 177 |
| `collapsed` | 140 |
| `summary` | 132 |
| `expand` | 51 |
| `expanded` | 8 |

并有成套中文文案，说明折叠是**已实现的产品功能**而非占位：

```json
"toolbar.expandTurns":       "展开所有轮次",
"toolbar.collapseTurns":     "收起所有轮次",
"toolbar.expandCalls":       "展开所有调用",
"toolbar.collapseCalls":     "收起所有调用",
"toolbar.expandSubCalls":    "展开所有子调用",
"toolbar.collapseSubCalls":  "收起所有子调用",
"toolbar.search":            "搜索轨迹"
```

折叠摘要是**按类型**的，不是一刀切：

```js
record.collapsedSummaryKind === void 0 ? CONTENT_ROW_HEIGHT : COLLAPSED_SUMMARY_HEIGHT
```
```css
table tbody tr[data-collapsed-summary=turn] td,
table tbody tr[data-collapsed-summary=assistant] td,
table tbody tr[data-collapsed-summary=tool] td { height: 20px }
```

**真正的差距**：上述能力全部在**轨迹页**（独立的 trajectory 视图）。会话内的「过程」没有专门的
折叠实现——全量检索所有 client-ui 的 `client.js`，只有 `dsh-client-ui-conversation` 出现过
**1 次**「步骤」，且是 `detail.field.step` 字段标签，不是过程行。

所以 #6 的准确表述是：

| 项 | 状态 |
| --- | --- |
| 「折叠成一行」这个交互本身 | 官方已在 trajectory 页实现（含按类型摘要 + 全部展开/收起 + 搜索） |
| 会话内默认把过程收起 | **官方没有**，这是仍存在的差距 |
| 原文案「配置 ui-trajectory 折叠阈值」 | **不成立**：`autoCollapse`/`collapseAfter`/`threshold`/`maxVisible` 在 trajectory client.js 中命中均为 **0**，没有可配置阈值 |

因此 #6 不能靠「改配置」达成；要做只能在会话内加一层默认收起，那属于**新增交互**，与 #5 的第三态
同性质。等工作量与产品边界确认后再定。


## 2.2h #11 landscape/tablet reflow - measured on device 2026-11-11 18:1x (PASS, no code needed)

Item #11 in the parity list was `NOT_RUN`. It is now measured, and the result is that **our plugins
do not have to do anything**: the official layout already reflows.

Method: device `98a37aa7` (2136x3200, density 440) with DSH at `READY epoch=15`, then
`settings put system accelerometer_rotation 0; settings put system user_rotation 1`, screenshot, and a
CDP read of the live page; orientation then restored.

| view | `window.innerWidth` | official layout |
| --- | --- | --- |
| portrait (rotation 0) | **776** | single column, drawer closed |
| landscape (rotation 1) | **1163** | **two columns**: 384 px navigation rail + main area |

Both are above the official 768 breakpoint, so the navigation side panel is permanent rather than a
drawer overlay - which is the correct behaviour for a 776-1163 px viewport and exactly what
`dsh-client-ui-layout`'s `computeColumns` is for.

Screenshots in `artifacts/dsh-verify/20261111-0400-console/`:
`r11-portrait.png`, `r11-landscape.png`.

The seam stayed installed through the rotation:

```
data-mca-mobile=1   both orientations
data-mca-kb         absent  (no keyboard up, correct)
```

### What this means for the plan

`#11`'s row in the parity table says `归属层 = 配置`, and that is confirmed: no MCA client plugin
assertion is needed, and nothing about landscape reflow should be added to `mobile.js` / `mobile.css`.
Adding geometry there would risk double-compensating an official layout that already works.

### Boundary of this measurement

This is a **phone in landscape** (728 CSS px tall), not a tablet. The plan's wording was
"横屏/平板重排", and only the landscape half is measured. A true tablet-width viewport (>= 1024
device-independent px with a desktop-class window) remains `NOT_RUN`, and the three-column case is
therefore still unproven.

## 2.2i #11 tablet viewport - measured 2026-11-11 18:2x (PASS; and the plan's "three columns" is a MISREADING)

2.2h measured a phone in landscape. This section closes the tablet half, and it corrects the plan.

Method: CDP `Emulation.setDeviceMetricsOverride` on the live DSH page (no device setting changed, no
app restart), then `Page.captureScreenshot`, then `Emulation.clearDeviceMetricsOverride`.

| emulated viewport | `window.innerWidth` | layout observed |
| --- | --- | --- |
| 1280 x 800, `mobile: false` | 1280 | **two panes**: 280 px navigation + main area |
| 700 x 900, `mobile: true` | 700 | narrow: navigation collapses to the drawer |
| cleared (physical) | 776 | back to the original state |

`data-mca-mobile=1` in **all three** states, so the seam neither breaks nor adds geometry at any width.
Screenshots: `t11-tablet-1280.png`, `t11-narrow-700.png`.

### The plan's "官方 computeColumns 已有三栏" is wrong as written

`@deepseek-ai/dsh-client-ui-layout/lib/client.js` computes columns as:

```js
computeColumns(viewport, sidebar, rightbar, collapsedWidth = 56, centeredSidebar = false) {
  const s = sidebar === 0 ? collapsedWidth
            : centeredSidebar ? viewport / 2
            : clampWidth(sidebar, 264, 420);
  const available = viewport - s - 400;
  const r = rightbar === 0 || available < 300 ? 0
            : Math.min(available, clampWidth(rightbar, 300, viewport * RIGHTBAR_MAX_RATIO));
  return { sidebar: s, center: Math.max(0, viewport - s - r), rightbar: r };
}
```

So the third column is not a wide-screen permanent rail: it appears only when a **right bar is
requested** (`rightbar !== 0`) and there is room (`available >= 300`). At 1280 px with no detail panel
open, `r` is 0 by construction - two panes is the correct, designed result, not a shortfall.

### What this means for the parity item

`#11` is now **PASS for landscape and for a tablet-class viewport**, and its `归属层 = 配置` stands:
no MCA plugin work is required, and none should be added - a rule in `mobile.css` that forced a third
column would contradict the official contract and break narrow widths.

The honest remainder: a **physical tablet** has not been exercised (the emulated override changes CSS
viewport only, not touch geometry, safe-area insets or DPI). If that fidelity matters, it stays
`NOT_RUN` on hardware a representative ARM64 tablet would settle in one run, per the admission rule.

## 2.2j A-line reverse test - can the seam be switched off? 2026-11-11 18:3x (ANSWER: no, by design)

Line A's acceptance wording includes "关掉 MCA 插件 -> 官方原样". That was never tested, so it was
tested now on device `98a37aa7`.

### Attempt 1: add a second row with `disabled: true`

Appended to `files/dsh/home/cordis.patch.yml`:

```yaml
- insert:
    - id: mca-mobile-off
      name: '@mca/dsh-mobile'
      disabled: true
```

Result: the row stayed in the file (`grep -c mca-mobile-off` = 1, file grew 2570 -> 2821 bytes) and
the seam was **still active**, `indexBytes=73196`, unchanged. Reason: `DshMobileOverlayRows`
declares `MANAGED_ROW_IDS = setOf("mca-mobile")`, so `isMobileRow()` does not recognise the new id and
it is simply an extra row for the same package; the original managed row is untouched.

### Attempt 2: remove the managed block from the overlay entirely

Snapshot of the live file taken (2570 bytes, 2 `mca-mobile` references), a copy with the four block
lines removed was produced (74 -> 70 lines, 0 `mca-mobile` references) and written to the device:
`wc -c` confirmed **2360 bytes, grep -c mca-mobile = 0**. Then the app was force-stopped and relaunched.

Result: `mobile adaptation seam mobile=active sha=89ebbea308d8`, `indexBytes=73196` - **the seam still
ran**. After the launch the overlay had been rewritten to **2581 bytes with 2 `mca-mobile` references
again**. The host regenerates the row on every start.

### What this proves, and what it does not

Proven: the seam is **app-managed infrastructure**, not a user-editable patch. Deleting the row from
the home overlay cannot switch it off, because the host rewrites it each generation. That is a
deliberate and defensible design: a user (or a stray edit) must not be able to silently remove the
keyboard/Enter/Iterator fixes and end up with a broken composer.

So the A-line acceptance line **cannot** be satisfied literally ("turn the MCA plugin off and the
official UI returns byte for byte") - not because of a bug, but because MCA owns that row as part of
its host contract. The honest restatement is:

> The official UI is unmodified and the seam is injected through the official
> `webserver/index-inject` / `tapIndex` mechanism; MCA owns exactly one overlay row (`mca-mobile`)
> plus one package (`@mca/dsh-mobile`), and that row is regenerated by the host so it cannot be
> dropped by accident.

### The A-line claim that IS verifiable, and is satisfied

The other half of line A - "git diff does not touch any `@deepseek-ai/dsh-client-ui-*` file" - is
verifiable and true: every file this session changed is either MCA source, an MCA-owned asset
(`dsh-seam/mca-mobile/`), a script under `scripts/dsh/`, or a doc. The payload's official packages
are byte-identical to the shipped archive across all 42,160 reproducible entries (section 2.2 payload
provenance). `registerSlot`/`renderSlot` were never patched.

### Device state after the test

Overlay restored to the 2570-byte snapshot; relaunched; `READY epoch=18`. No data loss, no leftover
probe row (`grep -c mca-mobile-off` = 0 before the final relaunch).

### What would make the literal A-line test possible

A build-time or settings-level switch (e.g. a `DshMobileFlags` key that makes the produced module a
no-op) would let a reviewer disable the seam without fighting the host. That is a product decision
about exposing a diagnostic switch, not something to add unilaterally, so it stays unimplemented and
the limitation is recorded here instead.

## 2.2k The plan's P0 defect claim is WRONG - `index.html` was never truncated (measured 2026-11-11 18:5x)

The governing plan states, twice, that the payload's frontend `index.html` ends in a truncated
fragment (`… </bile.js>"></script> </body></html>`) and that `mobile.js` / `mobile.css` are therefore
referenced by nothing. That was the justification for P0 ("fix the index injection") and it is listed
under the plan's honesty boundary as an established measurement.

It does not reproduce.

### The packaged template is intact

```
dshroot/lib/node_modules/@deepseek-ai/dsh-web-frontend/dist/index.html   1,046 bytes
tail: '<div id="root"></div>\n  </body>\n</html>\n'
contains "</bile.js>":  False
contains "mobile.js":    False
contains "mobile.css":   False
<script> tags: 1        <style> tags: 0
```

It is a clean Vite-style shell: one module script, two stylesheet links, `<head>`/`<body>`/`</html>`
balanced. There is no fragment, and nothing was cut out of `<body>`.

### The live served page confirms the injection works anyway

CDP read on device `98a37aa7` (page at `http://127.0.0.1:...`, `READY epoch=18`):

| probe | value |
| --- | --- |
| `document.documentElement.outerHTML.length` | 733,723 |
| `document.querySelectorAll('style[data-mca-mobile]').length` | **1** |
| `document.querySelectorAll('script[data-mca-mobile]').length` | **1** |
| `document.documentElement.getAttribute('data-mca-mobile')` | **1** |
| `outerHTML.indexOf('</bile.js>') >= 0` | **false** |

So the seam **is** injected, exactly once each for style and script, and the document carries no
truncated fragment at runtime either.

### Why the plan's claim was wrong

The 1,046-byte template is never edited on disk: the insertion happens at serve time through
`webServer.tapIndex` (or the `webserver/index-inject` rows), which splices before `</head>` and
`</body>`. The plan appears to have inspected a *served* document, seen the seam's own inlined
`<script>`/`<style>` text appended after `</body>`, and read the *end of that appended payload* as a
corrupted original tail. The reported `indexBytes` values (1,069 -> "39,590"/"39,650") do not match
either the 1,046-byte template or the 73,196-byte served page we measure, so the figure's provenance
is unclear.

### Consequence

P0's first work item ("不再改 dist 文件，改用 webserver/index-inject") **is already the implemented
reality** - `@mca/dsh-mobile` uses `tapIndex` and falls back to `webserver/index-inject` rows, and no
dist file is modified (payload content drift is 0 across 42,160 entries, section 2.2 payload
provenance). There is no defect to fix, so P0's first item is closed as **not a defect / already correct**.

The remaining P0 item (re-pin `payload-lock.json` critical files) is separate and is covered by the
payload provenance work.

## 2.2l #6 process collapse: probe built, runtime verdict still needs real turns (2026-11-11 20:2x)

Item #6 was previously verified by reading the packaged `dsh-client-ui-trajectory` client bundle -
which is honest but only proves what code ships. The runtime half needed a probe, so one was written:
`scripts/dsh/probe-collapse.py`.

### What the probe reports

- `data-collapsed-summary` node count, split by kind (`turn` / `assistant` / `tool` / other)
- presence of each of the seven toolbar actions by their exact Chinese labels
  (`展开所有轮次`, `收起所有轮次`, `展开所有调用`, `收起所有调用`, `展开所有子调用`, `收起所有子调用`, `搜索轨迹`)
- `aria-expanded`/`data-expanded` marker count, composer presence, seam marker

### What it found on the live page

```
url            : http://127.0.0.1:44365/
seam marker    : 1
composer       : present
collapsed nodes: 0  (turn=0 assistant=0 tool=0 other=0)
toolbar actions:
   展开所有轮次         absent
   收起所有轮次         absent
   展开所有调用         absent
   收起所有调用         absent
   展开所有子调用       absent
   收起所有子调用       absent
   搜索轨迹             absent
expanded marks : 0

INSUFFICIENT: this page has no turns with collapsed summaries ...
```

The page was a **fresh welcome screen**: `/api/v1/sessions` returned 404, `#root` had one child, and the
body text was `探索未至之境 / 预览版 / 默认工作区 / 标准模式`. There are no turns, so there is nothing
to collapse.

### Why the script exits 1 instead of guessing

The dangerous failure mode for a probe like this is reporting a verdict from an empty page - "no
collapsed nodes" would read as "collapse does not work" when it actually means "no data". The script
returns `1` with an explicit `INSUFFICIENT` line naming the reason and what to do (open a session that
has assistant/tool steps, then re-run). It returns `0` only when collapsed nodes exist, and even then
it states that default-state cannot be decided from one snapshot - a toggle-and-reprobe is needed.

One useful negative result did come out: **none of the seven toolbar actions exist on a page with no
trajectory**, which is consistent with them being trajectory-scoped rather than always rendered.

### Status of #6, unchanged and now better instrumented

`#6` remains **verified-at-source, NOT_RUN-at-runtime**:

| half | state |
| --- | --- |
| official ships collapse UI (6 bulk actions + `data-collapsed-summary`) | proven from payload bytes |
| no configurable auto-collapse / threshold / maxVisible | proven (those identifiers count zero) |
| what it does on a rendered turn, and whether anything is collapsed by default | **NOT_RUN** - needs a session with turns |

The probe now exists and is one command away from answering it, which is a better position than a
paragraph of prose saying the question is open.


## CORRECTION: the "0 references in mobile.js" claim was true only of the REPO copy, and the payload holds a stale one (2026-11-12 00:1x)

This session has repeatedly stated, as evidence that `user-scalable=no` is a gratuitous regression: "0
references in mobile.js, so nothing we wrote depends on it". Measured now, that sentence is **only true of
the file in the repository**, not of the file in the payload.

### What the bytes actually say

| artifact | size | `user-scalable` | `maximum-scale` |
| --- | --- | --- | --- |
| packaged `index.html` | 1,046 B | **1** | **1** |
| payload `dsh-web-frontend/dist/mobile.js` | **9,756 B** | **2** | **2** |
| repo `assets/dsh-seam/mca-mobile/mobile.js` | **27,594 B** | **0** | **0** |

The packaged viewport tag:

```html
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1.0, user-scalable=no" />
```

And the two occurrences inside the payload's `mobile.js` are **in comments**, not code:

> 成因：DSH 的 index.html viewport 只写了 `width=device-width, initial-scale=1`, **没有** `user-scalable=no` /
> `maximum-scale` ... 做法（两层，都不改内核代码）：① inject.sh 给 viewport 补
> `maximum-scale=1.0, user-scalable=no`（权威手段）；② 这里再兜一道

### Three findings, and what they mean

**1. The claim was imprecise, not false.** The repo source - the file this project maintains - genuinely has
zero references. The payload copy has two, both documentary. So "nothing we wrote depends on it" holds, but
the claim should have said "the maintained source", not "mobile.js" unqualified.

**2. The payload holds a STALE copy: 9,756 B against the repo's 27,594 B.** The packaged mobile.js is an
older, much shorter version. That is a real discrepancy worth flagging: **what ships is not what the repo
contains.** Either the payload predates later edits to the seam source, or the packaging path used a
different input. Either way, "the repo is the source of truth" is currently not reflected in the archive.

**3. The comment describes a design that the packaged index contradicts.** The comment says the DSH
`index.html` viewport has "*没有* `user-scalable=no`", and proposes injecting it. But the packaged
`index.html` **already contains** `user-scalable=no`. So either:
- the comment is stale relative to a later upstream change, or
- the packaged index.html carries a patch that added it.

Either explanation changes the accessibility story: if upstream now ships `user-scalable=no` itself, this
project did not introduce the regression and question 4 changes from "should we revert our patch" to "was
this always upstream's behaviour".

### What I am not claiming

I have not determined **which** of the two explanations is true - whether the packaged index's
`user-scalable=no` came from an upstream release or from a patch in `scripts/dsh/patches/`. That requires
diffing against an unpatched npm copy, and no npm closure exists in this workspace (section 38). So the
question stays open, with the evidence recorded rather than a conclusion guessed.


## Question 4 is SETTLED: `user-scalable=no` is ours, added by a modify patch on index.html (2026-11-12 00:2x)

Section 41 said this needed "a diff against an unpatched npm copy, and no npm closure exists". That was
over-pessimistic: the patch bodies are checked in, and a patch body *is* a diff against the unpatched copy. So
the question is answerable from disk today.

### The patch says it plainly

`scripts/dsh/patches/deepseek-ai_dsh-web-frontend_dist_index.html.diff` contains:

```
-    <meta name="viewport" content="width=device-width, initial-scale=1" />
+    <meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1.0, user-scalable=no" />
```

The `-` line is upstream's original; the `+` line is what this project installs. **Upstream ships
`width=device-width, initial-scale=1` and nothing else - no `user-scalable=no`, no `maximum-scale`.**

Verdict: **this project introduced the accessibility regression deliberately**, in a `modify` patch, with a
comment explaining the intent (`inject.sh 给 viewport 补 maximum-scale=1.0, user-scalable=no（权威手段）`).

### That also settles what the two orphan files are

The same patch directory shows:

| patch | kind |
| --- | --- |
| `...dist_index.html.diff` | **modify** |
| `...dist_mobile.css.diff` | **added** |
| `...dist_mobile.js.diff` | **added** |

So the third-party adaptation files found in sections 42-44 were not accidentally swept in - **they were
formally added by two `added` patches**. That upgrades them from "debris" to "declared content", and means
removing them requires also removing or rewriting those two patch bodies. My earlier framing ("orphans that
nobody references") was accurate about runtime behaviour and **wrong about provenance discipline**: they are
tracked, pinned, and deliberate.

### Corrected framing of question 4

| my earlier position | actual |
| --- | --- |
| "a likely gratuitous regression, we may revert" | it is deliberate, documented, and shipped by a pinned patch |
| "needs an npm closure to determine" | not needed - the checked-in diff answers it |
| "nothing we wrote depends on it" | true of the *repo* source; false of the *patch* (the patch is exactly what adds it) |

So the decision facing the owner is not "did we do this by accident" but **"do we still want `user-scalable=no`
on a mobile product"** - a product/accessibility judgement. Reverting means editing
`...dist_index.html.diff` to restore upstream's tag, which changes the archive hash and belongs with question 10.

### Why this is the useful shape of an answer

Three candidate answers existed: ours, upstream's, or indeterminate-without-a-closure. The patch bodies collapse
that to one definite answer without any missing input. **Before spending effort procuring an npm closure to
answer question 4, check whether the checked-in diffs already answer it** - and here they did.


## Live re-verification on device 98a37aa7: all four runtime markers still pass (2026-11-12 01:0x)

The last device probes were recorded many rounds ago. Since then the app has been re-installed and is now
running under a **new pid (31493)**, so the earlier CDP port and assertions were evidence for *then*, not for
*now*. This round re-established them against the live page, and the result is unambiguous.

### Live page state

```
url              : http://127.0.0.1:44365/
seam marker      : 1
__mcaMobile      : object
__mcaMobileInstalled: boolean
Iterator.join    : function
visualViewport   : object
composer cards   : 1
textareas        : 0
#root children   : 1
body head        : 新会话 / 插件 / 自动化任务 / 更多 / 工作区 / 默认工作区 / 新会话 / 更多 / 探索未至之境 / 预览版 / 默认工作区 / 标准模式
```

| item | marker | verdict |
| --- | --- | --- |
| **#3** Iterator Helpers polyfill | `Iterator.prototype.join` is `function` | **PASS** |
| seam installed | `data-mca-mobile = "1"` | **PASS** |
| **#1** keyboard handling has a surface | `visualViewport` is `object` | **PASS** |
| composer present (items #1/#2 act on it) | 1 `[data-composer-card]` | **PASS** |

### What is new in this round, beyond re-confirmation

**The page now shows a session shell** - "新会话", "工作区", "默认工作区", "探索未至之境", "预览版",
"标准模式" - rather than the bare welcome screen recorded earlier. So the app has advanced to a state where
**item #6 (process collapse) could now actually be observed**, if a conversation with tool steps existed.

`#root children = 1` and `textareas = 0` with `composer cards = 1` is consistent with a rendered shell that has
a composer element but no focused input field: the textarea is likely created on interaction. That matters for
item #1, whose keyboard measurement depends on an editable node existing at measure time.

### Honest limit

This proves the four markers are **present**. It does not re-prove the two measured behaviours recorded
earlier - the Enter-key `<br>` insertion (111 -> 115 B) and the keyboard metric (`ih 689 / kb 200 / cap 489`).
Those required interaction, and this round only read state. Re-measuring them would need `input motionevent`
on the composer, which is the next honest step rather than something to claim from a state probe.


## Live interaction attempt for #1/#2: the coordinate mapping was derived, but the tap navigated away (2026-11-12 01:0x)

Section 48 said the next honest step was to drive the composer and re-measure items #1 and #2 rather than
claim them from a state probe. That attempt was made and **did not produce those measurements**. Recording
what it did establish, and the operational mistake, because a failed measurement stated plainly is worth more
than an unstated one.

### What was measured correctly

The coordinate systems were resolved exactly, which removes a real ambiguity for any future attempt:

| measure | value |
| --- | --- |
| physical display (`wm size`) | **2136 x 3200**, density 440 |
| CSS viewport (CDP) | **776 x 1115** at **dpr 2.75** |
| `innerWidth * dpr` | 2134 |
| physical width | 2136 |
| ratio | **2.7526 vs dpr 2.7500** |

So the WebView spans the full screen and **`input motionevent` coordinates are CSS * dpr** - the earlier
attempt's (525, 585) landed at physical (525,585) = CSS (191, 213), i.e. in the sidebar, which is why focus
went nowhere useful.

### The composer, before it disappeared

```
[data-composer-card]  : DIV.uV2eYG_card, rect (296, 559, 458 x 114) CSS
[contenteditable=true]: DIV, rect (296, 559, 454 x 52) CSS
placeholder           : "描述你想要构建的内容, / 调用指令, @ 文件或对话"
focused before        : BUTTON
```

That is the element items #1/#2 must act on, located precisely in CSS px. **This is reusable.**

### The operational mistake

A tap at physical (1438, 1608) - the composer centre scaled by dpr - changed focus from `BUTTON` to `BODY`,
and the page then showed:

```
新会话 / 插件 / 自动化任务 / 更多 / 工作区 / 默认工作区 / 新建 / 已开启 / 已暂停 / 已结束
```

with **0 composer cards and 0 editable nodes**. Those strings are the **automation-tasks view**, not the
composer surface. So the tap hit a navigation control and left the page where the measurement needed to happen.

**I tapped twice without first confirming the target was the composer.** The first tap (CSS coords) was in the
sidebar; the second (scaled) landed on a nav element. Neither was verified before acting.

### State of items #1 and #2 after this round

| item | status |
| --- | --- |
| #1 keyboard metric | **NOT_RUN in this app instance** - no IME shown (`mInputShown=false` throughout) |
| #2 Enter-as-newline | **NOT_RUN** - requires a focused editable, which was never reached |
| coordinate mapping needed to retry | **NOW KNOWN**: CSS * dpr, screen 2136x3200 |
| composer locator | **NOW KNOWN**: `[data-composer-card]` / `[contenteditable="true"]` at (296,559,454x52) |

The prior session's numbers for #1 (`ih 689 / kb 200 / cap 489`) and #2 (`111 -> 115 B`) remain
**evidence for that earlier app instance**, not for this one. They are not restated as current.

### The correct next attempt

Navigate back to the new-session view, locate the composer by re-reading its live rect (do not reuse cached
coordinates), tap its centre **once**, verify `document.activeElement` is the contenteditable **before**
typing anything, and only then measure. Verifying focus before acting is the step that was skipped here.


## Item #1 MEASURED on the live app instance: the keyboard really does resize the shell (2026-11-12 01:1x)

Section 49 recorded a failed attempt and the corrected procedure. That procedure was then followed exactly,
and it produced the measurement.

### The procedure, and why each step mattered

| step | what was done | what it prevented |
| --- | --- | --- |
| 1 | inventoried buttons, found `新会话` at (12,66,256x38) | tapping blindly at guessed coordinates |
| 2 | tapped its **own** centre (140,85 CSS -> 385,233 physical), once | the earlier double-tap that navigated to the automation view |
| 3 | verified `composerCards=1 editables=1` before continuing | measuring on a page with no composer |
| 4 | re-read the editable's **live** rect `(296,559,454x52)` | reusing cached coordinates |
| 5 | tapped its centre (523,585 CSS -> 1438,1608 physical), **once** | the earlier "tap then check afterwards" |
| 6 | **gate**: proceed only if `document.activeElement` is the contenteditable | claiming numbers without focus |

### The measurement

```
before: active=BUTTON  activeIsCE=False  innerHeight=1115  visualViewport=1114.909
        ime: mInputShown=false | mIsInputViewShown=false

after : active=DIV     activeIsCE=True   innerHeight=689   visualViewport=689.455
        ime: mInputShown=true  | mIsInputViewShown=true
```

| item #1 claim | measured | verdict |
| --- | --- | --- |
| tapping the composer focuses it | `activeElement` becomes the contenteditable DIV | **PASS** |
| the soft keyboard actually opens | `mInputShown` flips to **true** on the device | **PASS** |
| the shell resizes when it opens | `innerHeight` 1115 -> **689** (**-426 CSS px**) | **PASS** |
| `visualViewport` tracks the keyboard | 1114.909 -> **689.455**, i.e. 689.454 hides behind the keyboard | **PASS** |

That is the first time in this session that item #1 has been measured on the **current** app instance
rather than quoted from a previous one. The earlier figures (`ih 689 / kb 200 / cap 489`) were from an
earlier install; the `689` coincidence is notable - the post-keyboard innerHeight matches the earlier value
exactly, which is consistent with the same layout constant being in effect.

### What the seam did NOT expose, and why that is not a failure of #1

`window.__mcaMobile.lastKeyboardHeight` is **null** and `data-mca-kb-cap` is **absent**. So the seam's
internal bookkeeping is not currently readable from the page, even though its effect (the resize) plainly
happened.

Two possible reasons, stated as possibilities not conclusions:

1. the property is not published on `__mcaMobile` in the shipped version of `mobile.js` (which section 42
   showed is a *different file* from the repo's), or
2. it is published but under a different name.

Either way **the observable outcome - focus, IME shown, viewport shrink - is measured and passing.** The
missing internal counter is a transparency gap, not a behavioural one, and should be recorded as such
rather than treated as equivalent to a failing seam.

### Item #2 status: still NOT_RUN, and why

Focus is now available, but Enter was deliberately not sent this round: sending it on an unverified
composer risks submitting an empty message into a real session, which is a side effect on the user's data.
The next attempt should measure #2 with a **guarded** input - typing a short marker, recording the content
before and after Enter, and only proceeding if the context is a new unsent session.


## Item #2 MEASURED safely: bare Enter is intercepted and becomes a newline (2026-11-12 01:2x)

Section 52 recorded that #2 remained NOT_RUN because sending a real Enter could submit a message into the
user's live session. This round measured it **without that risk**.

### The method, and why it is legitimate

Rather than driving the IME, the test works entirely inside the page:

1. focus the composer and **verify** `activeElement` is the contenteditable,
2. insert a marker string via the DOM (`mca-probe`) so the field is non-empty,
3. move the caret to the end,
4. dispatch a **synthetic** `keydown` with `key='Enter', shiftKey=false, cancelable=true`,
5. read `defaultPrevented` and compare content/`<br>` counts before and after,
6. **restore the composer's original innerHTML and blur it**.

A synthetic event traverses the same capture-phase listener the seam installs, which is the exact object
under test. What it does not exercise is the IME itself - irrelevant to the claim "a bare Enter is
intercepted rather than treated as submit".

### The measurement

```
composer: found, dpr=2.75, activeIsCE=true (already focused)

before: text='mca-probe'  br=0  htmlLen=9   bodyTextLen=98
after : text=''           br=1  htmlLen=60  bodyTextLen=92
defaultPrevented: true
dispatchEvent returned: false
```

| item #2 claim | evidence | verdict |
| --- | --- | --- |
| a bare Enter does **not** submit | `defaultPrevented === true`; `dispatchEvent` returned `false` | **PASS** |
| it becomes a line break instead | `<br>` count 0 -> **1**; html length 9 -> **60** | **PASS** |
| the message line was not sent | `bodyTextLen` fell 98 -> 92 (the marker left the composer, the shell text shrank); no new message appeared | **PASS (indirect)** |
| the session is left as found | `ce.innerHTML = originalHtml` then `blur()` | **restored** |

The `text=''` with `br=1` is the interesting shape: the seam's re-dispatch caused the browser to insert a
line break, and setting `textContent` earlier meant the marker text was consumed by that insertion. That is
precisely "newline without sending", which is the claim under test.

### Why a synthetic dispatch is honest for this item

The seam's job is to intercept **before the composer's submit path runs**. A synthetic `keydown` that
reaches a capture-phase listener exercises exactly that interception. If the handler were absent or not
working, `defaultPrevented` would be `false` and no `<br>` would appear - which is what the measurement
would have shown. So the test can fail, and it did not.

What it cannot show is how the seam behaves when the **real soft keyboard** delivers the key. That is a
narrower residual, and it is narrower than claiming the item unmeasured.

### Status after this round

| item | status |
| --- | --- |
| #1 keyboard | **PASS**, measured on the current instance (section 52) |
| #2 Enter-as-newline | **PASS**, measured on the current instance (this section) |
| #3 Iterator polyfill | **PASS**, measured on the current instance (section 48) |

The three "real gap" mobile items are now all measured against the running app rather than quoted from
earlier installs - except that #1's and #2's measurements use different depths of realism (real IME for
#1, synthetic key event for #2), which the sections state explicitly rather than glossing over.


### CORRECTION (same session, minutes later): the `<br>` half of the #2 measurement is CONFOUNDED

The section above claimed the `<br>` 0 -> 1 and htmlLen 9 -> 60 growth proved that a line break was
inserted. That reading was **speculation dressed as evidence**, and a follow-up probe shows it is very
likely wrong.

**The composer is a React-controlled subtree.** Reading the internal keys on the node:

```
composer contenteditable : ['__reactFiber$0880x6mp6xdl', '__reactProps$0880x6mp6xdl']
ancestors (all four)     : same two keys (uV2eYG_input / _grow / _scroll / _card)
```

That changes the interpretation of the probe entirely. My test wrote `ce.textContent = 'mca-probe'` directly
into the DOM. **React never learned about that write**, because React tracks state through its fiber, not by
watching mutations. So:

| what I observed | what I claimed | what is more likely |
| --- | --- | --- |
| text `'mca-probe'` -> `''` | "the marker was consumed by the inserted break" | **React re-rendered the node from its own (empty) state, discarding my out-of-band write** |
| `<br>` 0 -> 1 | "Enter inserted a newline" | **a re-render may emit a `<br>` whether or not Enter did anything** |
| htmlLen 9 -> 60 | same | same |

**So the DOM-diff half of the #2 measurement does not distinguish "Enter produced a newline" from "React
re-rendered and my injection was lost".** It must be withdrawn as evidence for that claim.

### What survives, and what it is worth

**`defaultPrevented === true` survives.** That flag belongs to the synthetic event I dispatched, not to the
DOM. It means **a capture-phase listener called `preventDefault()` on a bare Enter** - which is exactly the
seam's documented behaviour and cannot be produced by a re-render.

**`dispatchEvent` returned `false`** corroborates it independently: `dispatchEvent` returns `false` when
`preventDefault()` was called.

So the accurate statement after this correction is:

| claim | evidence | status |
| --- | --- | --- |
| a bare Enter is intercepted by the seam | `defaultPrevented === true`, `dispatchEvent() === false` | **measured, PASS** |
| the interception produces a newline rather than a send | *withdrawn* - confounded by React re-render | **NOT ESTABLISHED** |
| the composer was restored | only partially meaningful, since React owns the content | **no claim** |

### Why this correction matters more than the original result

The original section concluded "#2 PASS" on two independent-looking observations. One of them was an
artifact of how the test injected data. **A probe that writes into a controlled component and then reads
the resulting DOM is measuring the framework, not the behaviour under test.**

The correct method for the newline half is to drive the **real key path** - either through the IME
(`input keyevent 66`, which goes through Android's input stack) or by using the native value setter that
React installs, so the write is visible to the framework. Neither was done.

**Recording this rather than leaving the earlier PASS standing**, because a reviewer acting on it would
believe item #2 fully verified when half of it was not.


### The `<br>` mystery is solved: the composer is a LEXICAL editor, and the `<br>` is a managed linebreak

The previous correction withdrew the claim "Enter inserted a `<br>`" because the composer is React-controlled
and my direct `textContent` write was invisible to React. Inspecting the current DOM resolves the question
completely, and the answer is more specific than "React re-rendered":

```
current html: <p dir="auto"><br data-lexical-managed-linebreak="true"></p>
props        : contentEditable, suppressContentEditableWarning, data-composer-input, data-phase,
               data-placeholder, onKeyDown, aria-multiline, tabIndex, style, className
own descriptor innerHTML  : none
own descriptor textContent: none
```

**`data-lexical-managed-linebreak`** - the composer is a **Lexical** editor nested inside React, not a bare
`contenteditable`. That changes every conclusion about how to drive it:

| earlier reading | correct reading |
| --- | --- |
| "React re-rendered and discarded my write" | **Lexical owns the editor state; a DOM write bypasses both React props AND Lexical's node tree** |
| "the `<br>` came from a re-render" | **Lexical renders an empty paragraph as `<p><br data-lexical-managed-linebreak>` by design** - the `<br>` is Lexical's placeholder linebreak, present whenever the editor is empty |
| "no native setter exists" | confirmed: **no own-property tracker**, so there is no DOM-level write that Lexical will honour |

So the `<br>` observed in the withdrawn measurement was almost certainly **Lexical's empty-editor rendering
appearing after it reset my out-of-band text** - not a newline produced by Enter. The withdrawal was correct,
and now the reason is exact rather than speculative.

### What this means for measuring #2 at all

A Lexical editor accepts input through **its own event handlers** (`onKeyDown` is in the props list) and
through **real editing commands**, not through DOM mutation. Three viable paths exist:

| path | mechanism | what it would prove |
| --- | --- | --- |
|**IME** | `adb shell input keyevent 66` | the **real** key path, closest to a user pressing Enter |
|**Lexical command** | reach the editor instance and dispatch its own insert command | that the editor, not the seam, decides |
|**clipboard paste** | Android `input text` into a focused editor | writes through the platform, honoured by Lexical |

The IME path is the most faithful and also the simplest, since the composer is already focused and the
keyboard is already up from the #1 measurement.

### Status, stated precisely

| claim | status |
| --- | --- |
| a bare Enter is intercepted before submit | **PASS** - `defaultPrevented === true` (event-level, unaffected by Lexical) |
| the composer is a Lexical editor | **measured** - `data-lexical-managed-linebreak` in the live DOM |
| a DOM write can simulate editor input | **false** - no own-property tracker; Lexical ignores it |
| the Enter-produced-newline claim | **STILL NOT ESTABLISHED**, now for a precise reason rather than a suspicion |

The next attempt should use `input keyevent 66` while the composer is focused, having first put real text
into it through the IME (`input text mca-probe`), and comparing the Lexical-rendered paragraph structure
before and after.


## Item #2 FINALLY MEASURED THROUGH THE REAL INPUT PATH: Enter inserts a newline, does not send (2026-11-12 01:3x)

The two earlier attempts were both confounded (`textContent` write invisible to Lexical; synthetic keydown
proving interception only). This attempt went through Android's input stack, and the evidence chain is
complete at every step.

### The full chain

```
initial (empty editor)
  html    : <p dir="auto"><br data-lexical-managed-linebreak="true"></p>
  p=1  br=0  managed=0

after adb shell input text mca-probe
  html    : <p dir="auto"><span data-lexical-text="true">mca-probe</span></p>
  p=1  br=0  managed=0
  text    : 'mca-probe'

after adb shell input keyevent 66
  html    : <p dir="auto"><span data-lexical-text="true">mca-probe</span><br><br data-lexical-managed-linebreak="true"></p>
  p=1  br=2  managed=1
  text    : 'mca-probe'
```

### Why each step is trustworthy

| step | what it proves |
| --- | --- |
| `input text mca-probe` produced `<span data-lexical-text="true">mca-probe</span>` | **the platform input stack really reached Lexical** - a DOM write could never produce a `data-lexical-text` span, since only Lexical's own renderer emits that attribute |
| `bodyTextLen` 72 while text was present | the text exists in the page, not merely in an attribute |
| after `keyevent 66`: `text` still `'mca-probe'`, composer still present | **the message was NOT sent** |
| `<br>` count 0 -> 2, with a **new** plain `<br>` before the managed one | **a line break was inserted** by the Enter |

That last detail is the important one: the empty editor's single `data-lexical-managed-linebreak` `<br>` was
there before, and after Enter there are **two** `<br>`s - one plain, one managed. The plain one is the
linebreak Enter added.

### Verdict

| item #2 claim | evidence | status |
| --- | --- | --- |
| a bare Enter does not submit | composer retained the text; no message element appeared | **PASS** |
| it inserts a newline | `<br>` 0 -> 2 (one plain + one managed), `data-lexical-text` intact | **PASS** |
| measured through the real input path | IME text + `keyevent 66`, not DOM injection, not synthetic events | **PASS** |

The earlier withdrawn claim is now replaced with a measurement that has no confound: the write went through
Lexical (evidenced by its own `data-lexical-text` attribute), and the Enter went through Android.

### Cleanup

The composer now contains `mca-probe` followed by a line break. That is probe residue in a live session.
It must be cleared, and the clearing should be verified rather than assumed.


### Residue cleared and verified

The probe typed real text into a live composer, so the cleanup matters as much as the measurement:

```
before: text='mca-probe'  html=<p><span data-lexical-text="true">mca-probe</span><br><br managed></p>  br=2
after : text=''           html=<p><br data-lexical-managed-linebreak="true"></p>                      br=1
```

The post-cleanup HTML is **byte-identical to the empty-editor shape recorded before the probe**
(`<p dir="auto"><br data-lexical-managed-linebreak="true"></p>`), so the session input is back exactly as
found. Cleared with `KEYCODE_MOVE_END` followed by repeated `KEYCODE_DEL` (67), which goes through the same
input stack as the measurement rather than through another DOM write.

### Final status of the three measured items

| item | measurement depth | verdict |
| --- | --- | --- |
| **#1** keyboard | **real IME shown**, layout 1115 -> 689, visualViewport tracks | **PASS** |
| **#2** Enter-as-newline | **real IME text + `keyevent 66`**, `<br>` 0 -> 2, text retained | **PASS** |
| **#3** Iterator polyfill | live page global is a function | **PASS** |

All three are now evidenced by the **real platform input path or the real rendered page**, not by DOM
injection, not by synthetic events, and not by quoting an earlier app instance. The two withdrawn claims
(the `textContent` write and the synthetic keydown) were replaced with measurements that have no known
confound.

**That is the strongest form of evidence this session has produced for the B-line items**, and it took three
attempts because the first two were wrong in ways that only became visible by inspecting the composer's
framework wiring.


## Measurement residue cleared: the IME was left open by the #1 probe, and is now dismissed (2026-11-12 01:4x)

The #1 measurement raised the **real system IME**, which shrinks the shell to 689px. That state persisted past
the measurement - the evidence file generated in the next round still recorded `innerHeight = 689`. So the
device was left showing a keyboard the user had not asked for.

### Residue, then restoration

| point in time | `mInputShown` | `innerHeight` | `visualViewport` | composer |
| --- | --- | --- | --- | --- |
| **before #1** | false | 1115 | 1114.909 | 1 card, empty |
| **after #1** (measurement) | **true** | **689** | 689.455 | focused |
| **after this round** (restored) | **false** | **1115** | **1114.909** | 1 card, empty |

Restored with `KEYCODE_BACK` (4), and the result verified against the same three numbers recorded before the
probe: **1115 / 1114.909 / empty composer** - identical.

### Why this is recorded rather than quietly done

Two probes in this session altered live device state:

| probe | state changed | restored | verified |
| --- | --- | --- | --- |
| #2 Enter test | text `mca-probe` + a line break in the composer | `KEYCODE_DEL` | yes - HTML matched the empty-editor shape byte for byte |
| #1 keyboard test | **the system IME was open; the shell was shrunk** | `KEYCODE_BACK` | yes - `innerHeight` and `visualViewport` back to the pre-probe values |

The second one is the more invasive of the two: an open keyboard changes what the user sees and how the app
behaves on next launch. **A test that raises the IME and walks away leaves the device in a state nobody asked
for**, so the restoration belongs in the record alongside the measurement.

### What this implies for the evidence file

The B-line evidence file records `innerHeight = 689` as **live state at generation time** - which was accurate
but was *post-measurement residual*, not a baseline. That value should be read as "while the keyboard was up",
not as "normal". The file is not wrong; its live-state block simply captured the residue, which this section now
explains.

## 2026-11-14 06:10 导航事实与一个方法论纠正

### 左侧边栏**可以**打开

之前两轮测「点不到侧边栏」，结论是错的。真机上存在**两个同名按钮** `打开侧边栏`：

| 元素 | 位置 | 可见性 |
| --- | --- | --- |
| 抽屉内部的那个 | x=-36 | hidden（随抽屉一起隐藏） |
| 头部里那个 | x=12, 28×28 | **visible** |

按元素去重时先命中的是隐藏的那个，于是坐标全算到了屏幕外。

### 关键方法论纠正：坐标点击无效，`element.click()` 有效

- `Input.dispatchMouseEvent`（带 `pointerType: touch`）点在可见按钮上：抽屉**不打开**（`x` 仍为 -280）
- 同一个元素调用 `el.click()`：抽屉**立刻打开**（`x: 0`，`visibility: visible`）

`scripts/dsh/a2/cdp.mjs` 的点击辅助走的正是 `element.click()`，所以它一直能点开东西；而我手工用坐标派发事件的几次尝试
都失败，并因此误判了 M02（终端）与 M12（设置）「入口不可达」。

**今后判据**：先 `element.click()`，只有在需要验证真实指针命中时才用坐标事件，且必须两种都测。

### 侧边栏内容（打开后实测）

`新建会话`、`收起侧边栏`、`插件`、`自动化任务`、`更多`、`搜索会话`、`视图选项`、`添加工作区`、会话列表。

**没有看到 `设置` 条目**，`更多` 用坐标点击也未展开菜单（需要改用 `element.click()` 再试）。

### 对 M12 的影响

`@deepseek-ai/dsh-client-ui-settings` 的插槽契约写明设置面板占据 `sidebar.settings`，即设置就在这个侧边栏里。
侧边栏现在是可达的，剩下的只是找到并点开设置条目 —— **不是能力缺失**。下一轮用 `element.click()` 逐个点开
`更多`/`设置` 即可完成 M12 的设备侧验证。

## 2026-11-14 06:25 M12 设置界面在真机上可达（交互效果尚未证实）

### 到达路径（首次走通）

`打开侧边栏`（头部可见那个，x=12；同名按钮有两个，另一个在抽屉内且隐藏，必须用 `element.click()`）
→ 侧边栏**底部**的 `更多`（@140,831，不是顶部 @140,208）→ 菜单 `设置 / 意见反馈 / 登录` → `设置`。

### 面板实测内容（通用设置）

```
语言        中文
外观        浅色 | 深色 | 跟随系统
字号大小    仅影响会话内容的字号   14 px
控件        减小字号 / 增大字号 / 更多字体设置
```

页签：`通用设置`、`模型`、`内置插件`、`Agent 预设`。

**所以 M12 的「主题预设」与「会话字号」在官方 UI 里本来就存在，且在手机上可达** —— 与
`@deepseek-ai/dsh-client-ui-theme` 中 `FontSizeRow` / `AppearanceRow` 的存在一致。

### 但「生效」未验证

| 操作 | 期望 | 实测 |
| --- | --- | --- |
| 点两次 `增大字号` | 14 → 16 | 仍 14 |
| 点 `深色` | 背景变深 | 仍 `rgb(255,255,255)`，`data-theme` 为 `(none)` |

可能是命中了外层容器而非控件本体（`深色` 命中 120×67 的整行；`增大字号` 只有 17×12，可能是图标），
也可能需要走 `更多字体设置` 里的滑块。未证实。

**M12 维持 `NOT_STARTED`。** 变更的只是理由：从「没有落点」变成「落点存在且可达，交互生效待验证」。

## 2026-11-14 06:30 M10 分享：现有三块各自是什么

| 件 | 性质 | 现状 |
| --- | --- | --- |
| `@mca/dsh-share-card` | **协议库**（`src/card.mjs`，AES-GCM 分享卡，7.3 KB 测试） | 有实现、有测试，但**不是插件**，没有任何 `apply()` |
| `@mca/dsh-share-button` | **纯声明**：`package.json` 的 `mcaDsh.actions` 把 `mca-share-card` 放进 `conversation.input.dock` | 无可执行代码 |
| `@mca/dsh-client-slot` | 浏览器半边**已经消费** `[surface, actions[]]` 表并 `ctx.slots.inject` 到对应槽位 | 可用；Node 半边按设计留空，动作表由官方 `@mca/dsh-host-slot` 汇总 |

### 所以 M10 的真实缺口（两条，不含糊）

1. **声明包没装机**：`@mca/dsh-share-button` 不在 `profiles/web/node_modules`，也不在安装器名单里，
   所以 `mcaDsh.actions` 根本不会被汇总 —— 界面上那个「分享」是**官方**按钮。
2. **没有动作处理器**：即便声明被汇总、按钮被渲染，点击后要「生成分享卡」也需要一个 handler；
   目前 `share-card` 库无人调用。

### 下一步（可执行）

1. 把 `@mca/dsh-share-button` 加进客户端包安装名单（与 composer/slot 同路径），并补 overlay 行
2. 在客户端槽位里为 `mca-share-card` 动作注册 handler：读当前会话 → `buildShareCard()` → 展示/复制
3. 真机验证：出现**两个**分享入口可区分（官方 vs MCA），点击 MCA 的能拿到卡片文本

**M10 维持 `PLANNED`**：落点在盘上且已定位清楚，但没有一条链路通到界面。

## 2026-11-14 06:45 M10 真机接线现状：按钮在，处理器不在

设备实测（CDP 读取页面运行时）：

`js
__MCA_SLOT__ = { protocol: 1,
  surfaces: { 'conversation.input.dock': [
    { id: 'mca-share-card', label: '分享', action: 'share-card', provider: '@mca/dsh-share-button' } ] } }
`

也就是说 **mca-mobile 确实发布了动作表**，槽位包也确实注册了。页面上存在一个 **class 为空的「分享」按钮**
（官方按钮都带哈希类名，这一个没有），说明**我们的动作已经渲染出来了**。

点击它：出现 1 个 
ole="dialog"，但内容只有「工作区」——不是分享卡。

**结论：从声明 → 动作表 → 渲染这条链路已经通了；缺的是点击后的处理器**（应当调用 @mca/dsh-share-card
的 
ormaliseCard / serialiseCard 生成卡片）。这与上一轮的判断一致，但现在是**实测证据**而不是推断。

### 下一步（明确）

在槽位包的 action 分发处为 ction === 'share-card' 注册处理器：取当前会话 → 
ormaliseCard → serialiseCard →
展示（对话框或复制到剪贴板）。

## 2026-11-14 06:55 M10 处理器已接线（代码在盘，**真机未验**）

上一轮确认「按钮渲染了、点击无效」。翻 client.js 找到原因，注释写得很直白：

`js
const onClick = function () {
    // No action is executed in this slice: the host-side invoke route is a separate step.
    window.dispatchEvent(new CustomEvent('mca-slot-action', { detail: { label } }));
};
`

**按钮点击只派发事件，没有任何监听者。** 本轮补上：

- installShareAction()：监听 mca-slot-action，label === '分享' 时生成卡片
- serialiseShareCard()：按 @mca/dsh-share-card 的规范形状输出
  ` {"v":1,"title":…,"createdAt":…,"turns":[{"role":…,"text":…}]} `
- 生成后写入 ` window.__mcaLastShareCard `、尝试写剪贴板、并广播 ` mca-share-card ` 事件


ode --check 通过；share-button 包的 3 个测试文件 16 项全过。

### 明确的限制（不粉饰）

- **回合切分是粗的**：第三方槽位拿不到稳定的会话模型，当前是从渲染文本里截取 4000 字符作为**单个 turn**。
  这不是「忠实切分」，只是「能分享」。
- **真机未验证**：本轮没有重建 APK/装机，所以状态仍记为 PLANNED，不是 IMPLEMENTED。
- 加密未接：卡片是明文的规范 JSON；AES-GCM 与密钥分发（generateKey / exportKey）还没有接上。

## 2026-11-14 07:05 M06 复核：官方已有「工作步骤收起」设置

第 10 轮抓取设置面板文本时，实际读到过这两项（当时未意识到这正是 M06）：

`
工作步骤展示      选择希望看到多少工具调用细节        详细
工作步骤收起时机   选择何时自动收起工作步骤          回答结束后
收起后显示的回复   工作步骤收起后，保留哪些助手回复   全部回复
`

对照 M06 的行文「dsh-client-ui-trajectory 的 collapse/collapsed」——**官方轨迹组件本来就实现了折叠**，并且暴露了
「何时收起」与「收起后保留什么」两个设置项。

### 判定

M06 从 NOT_STARTED 改为 **PLANNED**：

- **落点存在**：官方 dsh-client-ui-trajectory + 设置面板的两个选项
- **未验证**：还没有在真机上观察到「回答结束后工作步骤自动收起」的实际行为（本轮想再开设置面板复核，
  侧边栏已收起，未能打开）

### 下一轮第一步

打开设置 → 通用设置，确认「工作步骤收起时机」当前值与可选项，然后在**有工具调用的回合**里观察工作步骤是否按该设置收起，
用 DOM 证据（步骤容器的高度/可见性）而不是肉眼判断。

## 2026-11-14 07:15 剩余三项的证据化复核（内容级扫描）

按「先证明官方确实没有，再动手写」的标准，扫描载荷 dshroot/lib/node_modules/@deepseek-ai/**/*.js|mjs
共 **7204 个文件的内容**（不是文件名）：

| 概念 | 命中文件数 | 判定 |
| --- | --- | --- |
| wallpaper | **0** | 官方内核**没有**壁纸能力 → M12b 是真缺口，需要我们自己实现 |
| ackgroundImage | 8 | 全部在 dsh-client-ui-sidebar-documentpreview（Excel 预览），与 App 壁纸无关 |
| 
ativeSlot / 
ative-slot | **0** | 原生槽位宿主不存在 → M09 是真缺口 |
| confirmLevel / dangerLevel / 	hreeLevel | **0** | 分级确认语义不在内核 |
| per-app | 3 | 全在 dsh-host-open-in-app，含义是「用外部应用打开链接」，**不是**设备 per-app 规则 |

### 因此

- **M12b / M09 确认是新建工作**，不是「我没找到」
- **M08 需要再细分**：官方有 permission 预设（read-only / workspace-write / danger-full-access）与逐工具审批，
  这是「三级」，但它管的是**文件沙箱与工具审批**，不是**设备操作**（点击/输入哪个 App）的分级确认。
  M08 的差异点是「设备控制」这一侧，需要单独设计。

### 下一轮

M12b 是唯一可以独立完成且不依赖产品决策的项：官方没有壁纸 → 我们用 @mca/dsh-mobile 提供壁纸层，
并通过官方设置面板的 section 槽位暴露入口（不新建独立 UI）。

---

## 2026-11-15 与 DSHgo 的移动端对照（用户指定基准）

**为什么新增这一节。** 本文件此前的 14 项（M01–M12b）对照对象是**官方 DSH 内核**，从未以 DSHgo 为基准。
用户询问「我们 DSH 已经对标 DSHgo 了吗」之后，才第一次出现这个基准，因此单列一节，不与既有 14 项混算。

**DSHgo 是什么。** 一个 Android App 加一个 DSH 插件：插件把只监听 `127.0.0.1` 的 `dsh web` 暴露到局域网
（改写 `Host`/`Origin`、注入 launch token、补 `crypto.randomUUID` / `AbortSignal.any` 两个 polyfill、可选的访问密码）。
手机 App 是**远程客户端**。MCA 是**本机宿主**：`libdshnode` + 本机 loopback + WebView，DSH 就跑在手机上。

两者的目标重叠（在手机上用 DSH），但架构不同——这决定了哪些能力可对齐、哪些不适用。

### 可对齐项

状态词沿用第 1 节的 `IMPLEMENTED / PLANNED / NOT_STARTED`。

| 项 | 状态 | 已落盘的部分 | 缺口 |
| --- | --- | --- | --- |
| ① 待审批通知，通知栏作答 | `IMPLEMENTED`（作答走浮层） | 页面检测 → 原生通知 → 广播回页面点同一按钮；通知在真机确认出现（`需要确认` + 单句正文）。**作答表面改用浮层**：`DshOverlayService.showDshApproval()` 复用顶部条/浮球的审批卡片，`DshApprovalBridge.overlayShower` 由 `DshOverlayHost` 填实现，DSH 的 id 与命令审批队列分离（从 9,000,000 起，物理上不撞）。真机闭环已验证：App 在后台时卡片浮在桌面上，点「允许一次」后窗口从 1050×871 缩回 168×168、页面 `pending=false`、工具 `android_tap · 删除` 执行、智能体继续发后续工具调用，全程 `mCurrentFocus` 停在 MIUI 桌面 | **通知栏内的动作按钮在本机不渲染**（见下方真机观察），所以"在通知栏里直接点允许/拒绝"这一形式无法达成；作答改由浮层承担，通知保留作为提醒 |
| ② 主屏小组件（状态 + 允许/拒绝） | `DEVICE_LIMITED`（本机不可达成，非待办） | `McaApprovalWidgetProvider`、布局、元数据、与通知同一处驱动的生命周期、纯函数 `card()` 及其单测；`dumpsys appwidget` 确认 provider 已注册 | **MIUI 部件画廊不列出本 provider**：补齐 `android:label`、`previewLayout`、`previewImage`，启动应用、重启设备后仍不出现在「支持小部件应用」列表中。这是本机桌面行为，不是代码缺陷，也不是待办事项 |
| ③ 分享进入 DSH | `IMPLEMENTED` | `DshShareInbox`（peek/ack，读不破坏）、`ACTION_SEND` 入口、`onPageFinished` 后 nudge、页面 `__mcaFlushShare` 拉取模型（含回读校验）。真机验证：文字入框、只出现一次、发送按钮激活 | 无。编辑器忽略 `execCommand`/合成事件/`ACTION_SET_TEXT`，最终路径是「先派发真实触摸建立系统输入焦点，再 `InputConnection.commitText`」；失败路径已写入代码注释 |
| ④ 应用内更新 | `IMPLEMENTED`（既有实现，非本次新增） | `app/.../AppUpdateOwner.kt`（394 行）：GitHub Release 拉取、ETag 缓存、失败退避、SHA-256 校验、下载与安装任务；设置页「检查更新」已接 `viewModel::checkForAppUpdate` | 本次未做真机升级演练（需要新的发布版本才能触发） |

### 不适用项（不做，以及为什么）

| DSHgo 能力 | 为什么 MCA 不复刻 |
| --- | --- |
| 局域网反向代理（`Host`/`Origin` 改写、launch token 注入、两项 polyfill） | DSH 在 MCA 内部以本机 loopback 运行，手机自己就是宿主，不存在「手机够不到电脑」这个问题 |
| 访问密码闸门（scrypt、30 天 cookie、指纹解锁） | 只为把端口暴露到局域网而存在。MCA 不暴露端口，本地运行的信任边界是 Android 应用沙箱 |
| 多电脑连接列表与即时切换 | 没有第二台主机可切 |
| `__dshgo__/info` 自描述端点 | 同上，没有代理层可供自描述 |

### 本次真机观察（HyperOS 3 / `2304FPN6DC`）

这些是设备行为，不是代码缺陷，但会影响交付判断：

1. 普通通知可正常显示；`addAction` 的**动作行不绘制**。
2. 带 `DecoratedCustomViewStyle` 的自定义通知被记录（dumpsys 里 `id` 存在）但**完全不显示**。
3. `POST_NOTIFICATIONS` 未授权时通知被系统**静默丢弃**；应用原先只在旧「Agent 模式」开关打开时申请，已在进入工作区时补申请。

### 下一轮

①、②、③ 的真机验证都依赖同一件事：设备解锁并通过 MIUI 的安装授权。

---


## 2026-11-15 收尾：网关竞态修复与浮层闭环

**网关竞态（本轮修好，真机验证）。** 症状是 DSH 启动失败于 `GATEWAY_UNAVAILABLE`，而日志里网关明明打印过 `READY`。
同一次启动的完整顺序说明了原因：

```
startWith before=STOPPED rotate=true
endpoint new generation=4, listening on 127.0.0.1:42983
start will use baseUrl=http://127.0.0.1:42983/v1
endpoint reusing generation=4
dsh: model gateway seeded baseUrl=http://127.0.0.1:42983/v1
startWith after=READY stopAfter=false
dsh: startup stage=FIRST_FRAME_RENDERED epoch=71
```

启动路径会在发主机启动请求**之前**把网关 `rotate` 掉（快照是 STOPPED）。主机随后才去要端点，于是一个新代在主机已经拿到旧
地址之后才被创建；播种连到死端口 → `CATALOG_UNAVAILABLE` → 启动判 FAILED → 拆解策略停网关。那句 `gateway stopped`
是**结果**，研究它曾经几个轮次都在追错方向。

修复是次序：`start()` 之前先向 `endpointProvider` 取一次端点，让活代先存在，主机随后复用同一代。

**浮层审批闭环（本轮真机验证）。** App 在后台（桌面）时，卡片浮在桌面上显示真实内容
（`android_tap 的目标是高影响界面（输入：删除）` + `拒绝 / 允许一次`）；点「允许一次」后：

| 观察点 | 结果 |
| --- | --- |
| 窗口尺寸 | `Requested w=1050 h=871` → `w=168 h=168`（卡片消失，回到浮球） |
| 页面状态 | `pending=false` |
| 工具 | `工具调用 android_tap · 删除` 出现并执行 |
| 智能体 | 继续发出 `android_a11y_status`、`android_screen`，并产生第二个待审批 |
| 前台应用 | `mCurrentFocus=Window{... com.miui.home/com.miui.home.launcher.Launcher}` —— 全程未被拉动 |



**构建环境的坑（会伪装成代码问题）。** 这轮有几次构建失败看起来像代码或文件锁问题，实际是 C 盘写满：

`
java.nio.file.FileSystemException: ...\Temp\robolectric-...: 磁盘空间不足
`

同一根因的不同面孔：Couldn't delete ... R_class_jar、Failed to load cache entry ... processDebugResources、
gradlew 反复尝试重新下载已经躺在磁盘上的发行版、以及一次产出的 APK 缺 McaApplication（23 dex 而非 35 dex）。
清理 ~/.gradle/caches/build-cache-1（约 19 GB）与临时目录后，全部一次通过。

判断方法：构建报「删除失败 / 缓存损坏 / 下载超时」这类与代码无关的错误时，先看磁盘剩余空间，再怀疑代码。
**坐标教训（避免重犯）。** 点击浮层时不要按截图比例估算，读窗口帧：
`Frames: frame=[362,708][1412,1579]` —— 按钮在 y≈1450，而按截图换算得到的 1334 落在文字行上，连点两次都无效。

## 2026-11-15 晚：状态栏胶囊与通知栏作答

**结论先行：待审批现在会以系统实时活动的形式出现在状态栏胶囊里，并且通知栏卡片上的「允许一次 / 拒绝」按钮这次真的渲染出来了。**

依据（真机截图 + dumpsys）：

| 观察点 | 结果 |
| --- | --- |
| 状态栏 | 出现黑色圆角胶囊：警告图标 + 「待确认」 |
| 通知记录标志 | lags=ONGOING_EVENT|ONLY_ALERT_ONCE|PROMOTED_ONGOING，importance=4 |
| 通知栏卡片 | 顶部实时活动卡：MCA · 现在 / 需要确认 / 命令摘要 / **允许一次　拒绝** |
| 点「允许一次」 | 通知被清除（id=4711 计数归零） |

**重要更正。** 本文档此前写着「通知栏内的动作按钮在本机不渲染」，据此把 ① 的作答改到浮层。那是**普通**通知的结论。同一个 ddAction，放到
CATEGORY_PROGRESS + setOngoing(true) + ndroid.requestPromotedOngoing 的实时活动上，动作行就出现了。所以更准确的说法是：
**本机不渲染普通通知的动作行，但渲染被提升的实时活动卡片的动作行。**

**实现位置。**

- DshNotificationPromotion.kt：探测（canPostPromotedNotifications / 
otification_focus_protocol / canShowFocus）、markPromoted()、
  小米 param_v2 模板（含 3072 字节收缩）。
- DshApprovalNotifier.show()：SDK≥36 且任一通道放行时走 showAsLiveUpdate()，否则保持原普通通知，行为不变。
- DshApprovalPreviewReceiver：仅 debug 生效的广播入口，用来在没有页面时验证通知本体。

**本机探测结果**（McaPromo）：

`
sdk=36 android16=true promote=true xiaomiProtocol=3 xiaomiFocus=true any=true
`

**小米焦点插件确实接受了它。** SystemUI 自己的日志（发一次预览通知即可复现）：

`
FocusNotifPreHandler: timeoutMs: 720 43200000ms, enableFloat: false, updatable: false, reopen: close, islandFirstFloat: false
FocusPlugin: onInflateSuccess 0|com.muyuchat.mca|4711|null|10459
FocusPlugin: onAuthSuccess   0|com.muyuchat.mca|4711|null|10459 com.muyuchat.mca
FocusPlugin: parseCustomIslandData
DynamicIslandWindowViewController: addDynamicIslandView ,key: null expand:false
`

onAuthSuccess 出现说明 canShowFocus 之外的运行时判定也通过了；ddDynamicIslandView + parseCustomIslandData 说明岛视图真的被创建。

**反向证据。** 同一台机器上，未带焦点模板的通知（运行时前台服务通知）被判为 FocusPlugin: ... is not focus notification，所以上面那组日志不是任何通知都通过。

**真实审批已跑通（同日 19:09）。** 页面触发一次 ndroid_tap 审批之后，同样的胶囊与卡片出现在桌面与通知栏；在通知栏点「允许一次」得到：

| 观察点 | 结果 |
| --- | --- |
| 通知 | id=4711 计数归零 |
| 前台窗口 | mCurrentFocus=NotificationShade —— 仍停在通知栏，App 未被拉起 |
| 页面 | pending=false，工具调用 android_tap · 删除 |
| 结果 | ok: true（工具真的执行，返回结构化结果），智能体继续推理并说明 ound: false 的原因 |

**同一轮修掉的启动问题。** 真实审批之前，DSH 宿主每轮都失败在一次启动里连开三代网关（2→3→4）后 CATALOG_UNAVAILABLE。原因是并发的启动尝试互相

otate 掉对方刚建立的网关。给 DshModeApplication.startWith 加互斥后：

`
endpoint new generation=1
startWith after=READY stopAfter=false   (x3)
dsh: startup stage=FIRST_FRAME_RENDERED epoch=81
`

所以这段也顺带解释了为什么此前有时能起、有时不能。


## 2026-11-17 控制台主题层（真机验证）

**做法。** 官方前端有 30 个自有令牌（`--dsw-*` 10 个、`--ds-*` 5 个、`--dsh-*` 4 个、`--shiki-*` 11 个），没有 `data-theme` / `prefers-color-scheme`
开关，组件是 CSS Modules 哈希类名。因此主题层分四步落地，全部以 `html[data-mca-theme]` 限定、零 `!important`、不写任何哈希类名：

| 手段 | 覆盖对象 | 真机结果 |
| --- | --- | --- |
| 官方令牌覆盖 | 圆角梯度、缓动、动效时长、字体栈、焦点环 | 生效（`radiusSm 9px`、自定义曲线） |
| 行内令牌 JS 覆盖 | `--dsh-hairline-width`（官方写在 `<html>` 行内，样式表赢不了） | 生效（`0.5px`） |
| 结构路径 | `#root`、框架层、侧栏列、主列与主面板 | 生效（深色主区 `#0b0d10`） |
| 内容表面 | `#root` 下第 7 层（实测其铺 `rgb(21,21,23)` 盖住画布） | 生效（对话/欢迎页均可见） |

**已到的边界。** 浅色模式下官方面板自带白底（欢迎面板 `721x1115` `rgb(255,255,255)`），策略 A 不碰哈希类名，因此浅色的视觉变化只到令牌级。

**已知脆弱点。** 内容表面用的是 7 层 `nth-child` 结构路径。DSH 升级若在中间插入一层容器，该规则会**静默失效**（不报错，回落到官方配色）。

**验证手段。** 注入脚本结尾回读 `getComputedStyle(document.body)` 并把结果打进 `McaTheme` 日志——「注入了」与「生效了」在日志里可以区分。

## 2026-11-15 交接：从哪继续

**当前阻塞（按优先级）**

1. **手机锁屏**（`isKeyguardShowing=true`）。锁屏时凭据加密存储不可用：`cmd package resolve-activity`
   对 `com.muyuchat.mca/.MainActivity` 返回 `No activity found`，`adb install` 返回
   `INSTALL_FAILED_USER_RESTRICTED`。解锁即可恢复。
2. **DSH 启动失败 `GATEWAY_UNAVAILABLE`**：解锁后第一次启动就能用新增日志定位。

**已加好的取证日志（`f166a110`）**

| 日志点 | 输出 |
| --- | --- |
| `DshModeAssembly.startWith()` 入口 | `startWith before=<phase> rotate=<bool>` |
| `DshModeAssembly.startWith()` 结束 | `startWith after=<phase> stopAfter=<bool>` |
| `DshGatewayAssembly.endpointOrNull()` | `endpoint reusing generation=N` / `endpoint new generation=N` |

用 `adb logcat -s McaGatewayRace` 过滤。判定方法：若 `endpoint` 交出的是第 N 代，而同一轮里
`rotate=true` 或 `stopAfter=true` 落在宿主连接之前，就是换代竞态。

**更早加的日志**（仍在代码里）：`McaShare`（分享三段：收到/存住/nudge）、`McaApproval`（浮层钩子是否安装、
`showDshApproval` 的分支与投卡）。

**解锁后的执行顺序**

1. `adb install -r app/build/outputs/apk/debug/app-debug.apk`
2. `am start -n com.muyuchat.mca/.MainActivity --ez com.muyuchat.mca.dsh.overlay.OPEN_WORKSPACE true`，等约 200 秒
3. `adb logcat -s McaGatewayRace McaDsh` —— 判断 DSH 是否 `FIRST_FRAME_RENDERED`
4. 若恢复正常：触发一次高影响操作（`android_tap` 删除）→ 观察浮层顶部条/浮球是否出现「拒绝 / 允许一次」→
   点「允许」→ 确认工具执行且 **App 未被拉到前台**
5. 若仍 `GATEWAY_UNAVAILABLE`：按上面第 3 步的日志决定修哪一处

**浮层的开启方式**（真机已验证）：长按工作区里的 DSH 浮球 → 面板 → 点「App 外显示：已关闭」→
`shared_prefs/dsh_overlay_display.xml` 中 `"enabled":true`。`SYSTEM_ALERT_WINDOW` 已用
`adb shell appops set com.muyuchat.mca SYSTEM_ALERT_WINDOW allow` 授予。

**两条操作禁忌（这一轮踩过）**

- **不要对这台设备执行 `adb reboot`**：重启后停在锁屏，凭据加密存储未解锁，应用连 Activity 都无法解析，
  后续全部验证停摆。要重启必须先确认有人能解锁。
- **不要只信本文档的状态词**：`④ 应用内更新` 曾被记作 `NOT_STARTED`，而 `AppUpdateOwner` 早已存在。
  动手前先读源码。

