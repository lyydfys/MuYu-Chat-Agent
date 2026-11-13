# DSH 对标剩余项审计（2026-11-14）

## 为什么做这次审计

`DSH_MOBILE_PARITY.md`（2026-11-11）与 `DSH_PARITY.md` 是当前唯一的对标进度记录，但本轮抽查已发现**至少两条陈述与现状不符**。
在一份会过期的清单上排优先级，等于按错的信息干活。所以逐条重验：**落点是否存在、有无真机证据、文档说法是否仍然成立**。

## 判定口径（沿用原文档，未放宽）

| 标记 | 含义 |
| --- | --- |
| `IMPLEMENTED` | 有落点 + 有真机证据（截图/日志/VERDICT） |
| `PLANNED` | 落点已在盘上，**真机未验证** |
| `NOT_STARTED` | 无落点 |
| `STALE` | 文档陈述与仓库现状不符，本条记录作废 |

## 12 项移动体验：逐项复核

| ID | 项 | 文档记录 | 审计结论 | 证据 |
| --- | --- | --- | --- | --- |
| M01 | 软键盘适配（visualViewport → CSS 变量） | PLANNED | **PLANNED 确认** | `mca-mobile/mobile.js` 982 行；`visualViewport` 命中 2 处；实际变量名是 **`--mca-kb-height`**（文档写 `--kb-height`，属笔误）；无真机截图 |
| M02 | 终端键盘不被丢弃 | PLANNED | **PLANNED 确认** | `.xterm-helper-textarea` 命中 2 处；无真机截图 |
| M03 | Enter 换行 / Ctrl+Enter 发送 | PLANNED（**默认关**） | **PLANNED 但文档说法错误** | 代码 `enterRemap: flag('enterRemap', true)` —— **默认已开启**；真实缺口是「未在真机验证」，不是「未开启」 |
| M04 | 窄屏侧栏 → 抽屉 | IMPLEMENTED | **IMPLEMENTED** | 官方 `dsh-client-ui-layout`，`drawer`/`narrow` |
| M05 | steering：立即发送 / 转为插话 | PLANNED | **PLANNED 确认** | `DshComposerSendMode.kt` 有实现 + 测试（`queue`/`steer`），但**无 UI 接线**（除自身外零引用）——文档「无选择 UI」准确 |
| M06 | 一轮结束后过程折叠 | NOT_STARTED | **NOT_STARTED 确认** | 官方部分具备；MCA 侧未动。**即决策 2 / #6，仍等你给期望行为** |
| M07 | 审批卡语义 | IMPLEMENTED | **IMPLEMENTED** | 官方 `once`/`session`/`always` |
| M08 | 手机控制：三级确认 / 按应用规则 / 解除限制页 | NOT_STARTED | **NOT_STARTED 确认** | `app/`、`feature/` 中 `三级确认` / `解除限制` / `PerAppRule` **零命中** |
| M09 | 原生插件槽由 App 渲染 | NOT_STARTED | **NOT_STARTED 确认** | 无原生槽位宿主 |
| M10 | 分享卡 + 端到端加密回放 | NOT_STARTED | **NOT_STARTED 确认** | 无落点，且需产品决策 |
| M11 | 横屏/平板重排 | IMPLEMENTED | **IMPLEMENTED** | 官方布局常量 `SIDEBAR_AUTO_COLLAPSE = 1024` 等 |
| M12 | 主题预设 / 壁纸 / 会话字号 | NOT_STARTED | **NOT_STARTED 确认** | `wallpaper` / `会话字号` / `ThemePreset` 零命中 |

**合计：IMPLEMENTED 3 · PLANNED 4 · NOT_STARTED 5。原文档的 9 项剩余量是准确的。**

## 三条过期陈述（本次审计新发现）

| 位置 | 原陈述 | 现状 | 证据 |
| --- | --- | --- | --- |
| `DSH_PARITY.md` L100 | 「启动恢复 / 安全启动 🟡 —— **无安全启动 profile**」 | **STALE**：安全启动已实现并接线 | `DshSafeModePhase`、`DshMaintenanceConsoleIntent.EnterSafeMode`/`ExitSafeMode`、`owner.safeMode.currentState()`；`DSH_100_PERCENT_STATUS.md` L25 记录为已完成，与之矛盾 |
| `DSH_MOBILE_PARITY.md` L170 待办 1 | 「修掉或回退 `agent/projection` 未完成改动，使 `:app:assembleDebug` 成功」 | **STALE**：构建已成功 | `app-debug.apk` 2026-11-13 19:43，1,039.9 MB；本轮多次 `BUILD SUCCESSFUL` |
| `DSH_MOBILE_PARITY.md` M03 行 | 「`enterRemap` 开关，**默认关**，需真机验证后再开」 | **STALE（部分）**：默认已开 | `mobile.js`：`enterRemap: flag('enterRemap', true)` |

## 可靠性（⑧）：NOT_RUN 确认

| 项 | 结论 |
| --- | --- |
| 应急恢复代码 | 6 个文件（决策层 + 执行器 + 适配器），2 个测试文件 |
| 真机端到端演练 | **NOT_RUN**：`artifacts/` 下 `recover`/`emergency` 相关目录 **0 个** |

`DSH_100_PERCENT_STATUS.md` L42 记的「尚无真机端到端演练」经核实**仍然成立**，不是过期条目。

## 移动适配的真机门禁现状

`artifacts/dsh-verify/20261111-0100-mobile-seam/` 只有 `VERDICT.md` + `arch-rule12.txt`，且 VERDICT 结论为 **BLOCKED**
（当时阻塞于 `RoomAgentLiveRunLoader.kt` 的编译错误）。**M01–M03 至今没有一张真机截图**，所以按原判定口径只能是 `PLANNED`。

## 可信剩余清单（按成本排序）

| 优先级 | 项 | 真实工作量 | 说明 |
| --- | --- | --- | --- |
| 1 | **M01 / M02 / M03** | **只需真机验证**，代码已在 | 一次真机巡检即可结案；M03 需先修正文档说法（默认已开） |
| 2 | **可靠性 ⑧ 真机演练** | 一次端到端走查 | 计划生成 → 二次确认 → 执行 → 结果汇总，全程录屏/截图 |
| 3 | **M05** | UI 接线（后端已有） | `DshComposerSendMode` 已实现，缺一个选择控件 |
| 4 | **M12** | 中等 | 壁纸、会话字号、主题预设均无落点 |
| 5 | **M08** | 中等偏大 | 三级确认 + 按应用规则 + 解除限制页，全部未开始 |
| 6 | **M09 / M10** | 大，且 M10 需产品决策 | 原生槽位宿主；加密分享链路 |
| — | **M06（#6）** | 待定义 | 唯一需要改官方包的非中性改动，缺「期望行为 + 验收方式」 |

## 结论

**对标未完成，真实剩余 = 9 项功能位 + 1 项真机演练。** 其中 **3 项（M01/M02/M03）只差一次真机验证**，是性价比最高的一批；
2 项（M09/M10）属新建，1 项（M06）卡在定义。同时**三处文档陈述需要就地修正**，否则下一轮还会按过期信息判断。

---

## 补充：2026-11-14 02:00 真机部署验证

M01–M03 的**部署**已单独验证并归档：rtifacts/dsh-verify/20261114-mobile-seam-deploy/VERIFICATION.md

结论摘要：

- mobile adaptation seam mobile=active，indexBytes=84089（原始 index 约 1 KB）→ 注入生效
- 设备上 @mca/dsh-mobile/index.mjs 含 --mca-kb-height / isualViewport / .xterm-helper-textarea / enterRemap / ocusGuard 全部特征串 → 跑的是仓库这份实现
- overlay 含 - id: mca-mobile；profiles/web/node_modules/@mca/ 有 5 个包

**状态不变**：M01–M03 仍记 ` PLANNED `。部署已证、**行为未证**（键盘避让 / 终端键盘保持 / Enter 语义都需手动操作截图）。
另：sha=9d836e38010a 是**注入后 index 的哈希**，不是 mobile.js 的哈希，两者不可直接比较。

---

## 2026-11-14 03:00 新发现：DSH 工作区无法完成一轮对话（阻塞项）

在真机上尝试让 DSH 工作区跑一轮真实对话时，连续撞到两个错误：

| 顺序 | 现象 | 含义 |
| --- | --- | --- |
| 1 | `MISSING_CREDENTIAL` — llm-deepseek: no API key for provider route "deepseek-official" | 未选模型时，官方默认走 `deepseek-official` 供应商，需要 DEEPSEEK_API_KEY |
| 2 | 选中我们的 `DeepSeekFlash [PROMPTED_TOOL_V1]`（overlay 里配置的 `mca-cloud:…`）后：`MODEL_SWITCH_COMPACTION_FAILED` | 切换模型触发上下文压缩，压缩余量不足 |

- overlay 里**确实配了** MCA 模型（`models: - id: "mca-cloud:2a384a64-…"`、`contextWindow: 128000`）
- 模型选择器里也能看到并选中它（`选择模型，当前 DeepSeekFlash [PROMPTED_TOOL_V1]`）
- 但「新会话 + 选中我们的模型 + 发送」**仍然**报 `MODEL_SWITCH_COMPACTION_FAILED`

**这意味着：DSH 控制台当前发不出一条能跑通的对话。** 这比任何单项 M 项都更影响「体验对标」，也阻塞了
「让模型自己在 DSH 回合里调用 39 个工具」这条验证路径。

### 下一步要查的

1. 该错误发生在切换模型的压缩补偿上，还是请求本身超出 `contextWindow`
2. MCA 网关（`127.0.0.1:46739`）是否收到请求、返回了什么
3. 是否需要给适配器模型声明更大的 `contextWindow`，或调整压缩余量（`headroomTokens`）
4. 若确认是「默认未选模型 → 落到 deepseek-official」，则应让控制台**默认预选** MCA 模型（产品决策）
