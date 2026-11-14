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

---

## 2026-11-14 04:00 A2 最后一公里的两个真机缺陷

### 缺陷一（已修复）：工具包没被装到 profile，模型看不到任何工具

真机现象：配置树里五条 `mca-tool-*` 行都在，但模型回答「我当前可用的工具里没有任何 android_*」。

原因链：

1. overlay 用**裸包名**引用插件，裸包名按 **profile 自己的 `node_modules`** 解析；
2. 五个工具包只在**载荷**里（`payload/dshroot/lib/node_modules/@mca/...`），不在 `home/profiles/web/node_modules`；
3. 负责搬运的 `installToolPackages()` 用错了资产路径
   （`dsh-seam/mca-tool-a11y/@mca/dsh-tool-a11y/package.json`——根目录写死成单族，且把 `@mca/` 作用域拼进路径），
   而且只声明了一个包。所以它每次 seed 都失败，四个族根本没有条目。

修复：改为**以载荷为唯一真源**，把五个包整目录复制进 `profiles/web/node_modules`（文件列表由遍历得出）。

真机验证（新 APK）：

```
dsh: tool package @mca/dsh-tool-a11y     -> profiles/web/node_modules/@mca/dsh-tool-a11y (12 files, 85981 bytes)
dsh: tool package @mca/dsh-tool-android  -> ... (11 files, 5353 bytes)
dsh: tool package @mca/dsh-tool-browser  -> ... (11 files, 6517 bytes)
dsh: tool package @mca/dsh-tool-shizuku  -> ... (11 files, 4906 bytes)
dsh: tool package @mca/dsh-tool-vscreen  -> ... (11 files, 5292 bytes)
```

随后让模型回答可用工具，回复里列出了 `android_a11y_status`、`android_tap`、`android_swipe`、`android_touch`、
`android_type`、`android_usage`、`android_setting_app` —— **39 个工具第一次真正进入模型视野**。

### 缺陷二（已定位、未落地）：`output.render` 缺失导致调用结果无法渲染

真机现象：模型**调用成功**但返回

```
Error: tool "android_a11y_status" returned invalid output: output.render failed: userRender is not a function
```

原因：`@deepseek-ai/dsh-tools` 在声明了 `output` 时会无条件调用 `options.output.render`：

```js
const userRender = options.output.render;
output: { schema, render(args, value) { return userRender(args, value); } }
```

我们的包只给了 `{ schema }`。参考包每个工具都带 `render:`（accessibility 包内 10 处），但它**不在反射出的契约里**
（契约只记录 schema），所以一直没被发现。

处理状态：渲染器已写好（失败时回显错误、成功时回显字段），但**未落地** —— 生成后的契约测试仍按「只有 schema」的
形状断言，有 7 个用例失败。为避免把半改状态留在仓库，包目录已回退到已提交版本（JS 40 suites / 334 assertions / 0 failures）。

### 下一轮要做的（明确）

1. 在 `_shared/runtime/index.js` 模板与 `mca-dsh-tool-a11y/lib/index.js` 里同时加 `output.render`
2. 更新 5 个族的契约测试：断言 `output` 同时具备 `schema` 与 `render`，并断言 render 的输出形状
3. 重新生成 → 重 pin → 重建载荷 → 重建 APK → 装机 → 让模型**真实调用**一次并用返回字段验证
4. 顺带把 `headroomTokens: 8192` 的 compaction 覆盖写进 composer（本轮是在设备上手改 overlay 验证的，
   已验证能解决 `MODEL_SWITCH_COMPACTION_FAILED`，但尚未进代码）

---

## 2026-11-14 05:00 a11y 成功分支：调用成功但字段为空

### 已确认的事实

`settings put secure enabled_accessibility_services …` 会被系统在进程被强杀后清空（实测 `null` / `0`，
且 `ConnectionRecord … DEAD`）。重新开启后系统承认了服务：

```
Enabled services:{{com.muyuchat.mca/com.muyuchat.core.dsh.a11y.android.DshA11yService}}
```

随后模型调用 `android_a11y_status` 得到：

> 这次 android_a11y_status 调用成功了 … 原文只有一句：**操作成功。**

即：**失败分支不再是问题**（上一轮的「无障碍服务未开启」已消失），但结果里 `running` / `package` 全为空。

### 已排除的可能

- **不是渲染丢了字段**：渲染器会把除 `ok` 外的所有键原样输出；输出为空说明结果对象里只有 `ok`。
- **不是应用不返回该字段**：`A11yWire.kt:44` 明确 `put("running", status.running)`，
  `DshA11yController.kt:117` 暴露 `isRunning`，`A11yRoutesTest.kt:39` 也断言了该字段。
- **不是 ALLOW 表漏写**：`ALLOW` 由每个工具输出 schema 的属性名自动派生（`declaredFields`），schema 里有 `running`。

### 因此指向路由/端口，而不是字段

包里的 `android_a11y_status` 打到 `/status`。应用端口上的 `/status` 返回的是 **App 自己的状态**
（`{"ok":true,"running":true,"nodeCount":23,"apiLevel":37}`），而无障碍状态由 a11y 能力表提供
（`DshCapabilityAssembly.kt:801` 挂载 `DshA11yController.instance.routes()`）。

两种情况都会让 `running` 被 pick 到，所以「一个字段都没有」说明**这次响应体两种形状都不匹配**——可能是 a11y 路由在
另一个端口（`APP_A11Y_PORT`），或者返回了信封里的另一层。

### 下一轮的第一步（精确）

从设备上用载荷自带 node 直接打桥，把**原始响应体**打出来，而不是靠推断：

1. 取 `com.muyuchat.mca:dsh` 进程的 `APP_LOCAL_TOKEN` / `APP_A11Y_PORT` / `APP_NOTIFY_PORT`
   （`run-as … sh -c 'tr \0 \n < /proc/<pid>/environ'` 可用；注意 PowerShell 里 `$pid` 是只读变量，要换名）
2. 对 `127.0.0.1:<appPort>` 与 `127.0.0.1:<a11yPort>` 分别请求 `/status`，打印 status + body
3. 对照 `A11yWire.kt` 的键名，确定包该打哪个端口/路由，再改 `endpoint` 或 `TRANSPORT`

---

## 2026-11-14 05:25 端到端验证通过：模型真实调用工具并读回字段

前提：新载荷 `32f9da5cae5b3db8` + 重装 APK；无障碍服务被系统承认
（`Enabled services:{{com.muyuchat.mca/…DshA11yService}}`）。

在 DSH 控制台里让模型执行：

> 调用 android_a11y_status，把 ok、running、package 三个字段的取值原样告诉我

模型的回复：

```
running：true
package：com.muyuchat.mca
其余同时返回的字段：nodeCount: 23、canScreenshot: true、apiLevel: 36
```

**这是第一次由模型自己发起、经由我们的工具包、从 App 能力桥取回真实结构化数据并如实转述。**

### 失败 → 成功的完整链条（四轮累积）

| 阶段 | 现象 | 根因 |
| --- | --- | --- |
| 1 | 模型看不到任何 `android_*` 工具 | 工具包只在载荷里，不在 `profiles/web/node_modules` |
| 2 | 调用报 `userRender is not a function` | 声明了 `output` 却没给 `output.render` |
| 3 | 调用成功但只有 `操作成功。` | `declaredFields` 正则只认旧 JS 表达式，JSON 后 ALLOW 全空 |
| 4 | 字段正常回显 | —— |

### 保真小问题（已修，待随下次构建验证）

模型指出「返回的 JSON 里没有 ok 字段」。确实如此：渲染器把 `ok` 从明细里排除了，只靠「操作成功。」这句转述。
`ok` 是 schema 声明的字段，模型被问到就该能原样引用，不应从散文里推断。渲染器已改为**保留 `ok`**。

---

## 2026-11-14 06:40 可靠性 ⑧ 真机演练：跑通了流程，但任务没有真正完成

### 做法

在 DSH 控制台（新会话）发出：

> 演练：用 bash 在工作区创建 mca-rehearsal.txt，写入内容 ok，然后读回来确认。做完用一句话总结你实际做了什么。

### 结果

- 回合确实执行了：`已完成，用时 17秒`，`2 轮 6 步`
- 轨迹里能看到 `write` 工具调用与其参数
- **但文件不存在**：

```
run-as com.muyuchat.mca sh -c 'find files/dsh -name mca-rehearsal.txt'
（无输出）
files/dsh/workspace/deepseek-harness/default-workspace/   → 空目录
```

- 助手的最终回复不是总结，而是把**历史渲染文本当成了自己的输出**：

```
Previously called tool "write" (id ptc:dsh:1:8:0) with arguments
(context only, not a tool-call format): {"file_path":"/data/data/com.muyuchat.mca/…"}
```

### 缺陷定性

这段文本来自 `DshTranscriptMapper.historicalToolCalls`（`DshTranscriptMapper.kt:399-418`），是**有意写成散文**的：

> History is context, not a template: a callable-looking history envelope made MiMo copy it instead of
> `<<<MCA_TOOL_CALLS_V1>>>` (the raw text landed in the transcript and no tool ran). Plain prose cannot be mistaken for the
> call protocol.

设计意图是对的（避免被当作可调用信封复制），但**实测表明散文同样会被复制**：模型把「此前调用过某工具」的上下文当成了自己要
输出/已经输出的内容，于是既没有继续执行，也没有给出总结。

结果层面：**文件没写在，任务未完成；但回合被判为「已完成」**。这比报错更危险——用户会以为做完了。

### 下一步（精确）

1. 从轨迹里取**第 2 轮**的完整记录，确认 `write` 是否真的被协议接受（还是被判定格式非法后仅回注历史）
2. 若是格式非法：查 `DshPromptedToolProtocol` 对该次输出的解析与回注逻辑，确认模型是被错误信息误导还是缺少纠错回合
3. 修法方向（未定）：历史块要么带上更强的「这是过去」标记，要么在工具未真正执行时**不允许回合以「已完成」收尾**

**可靠性 ⑧ 状态：`FAILED`（不是 NOT_RUN）。** 流程跑通了，验收点没达成。

## 2026-11-14 07:30 第 20 轮：M06 观测失败，状态与路径说明

本轮换了观测角度（找折叠控件本身），结果：

- 会话 DOM 里**没有**与「工作步骤/折叠」相关的 ria-expanded 控件；找到的 10 个都是侧边栏/页面级控件
  （收起侧边栏、搜索会话、展开其余 4 个会话 …）
- 设置值仍然确认存在：工作步骤收起时机=回答结束后、收起后显示的回复=全部回复
- 页面文本里出现「步骤」二字，但无法据此判断是否发生了收起

**M06 维持 PLANNED。** 需要的观测协议（留给下一轮）：在**新会话**里发起一个必然产生多次工具调用的任务，
回合结束后用 DOM 断言「步骤容器高度」或「是否存在展开/收起按钮」，而不是靠文本出现与否判断。

### 当前完整状态

| 状态 | 项 |
| --- | --- |
| IMPLEMENTED（11） | M01 M02 M03 M04 M05 M07 M10 M10b M11 M12 M12b |
| PLANNED（1） | M06（折叠行为待观测） |
| NOT_STARTED（2） | M08（设备操作分级确认）、M09（原生槽位宿主） |

### 需要产品决策的两项（本轮明确记录）

- **M08**：官方 permission 预设（read-only / workspace-write / danger-full-access）+ 逐工具审批确实是三级，
  但它管**文件沙箱与工具审批**。M08 要的是**设备操作**分级（对哪个 App 的点击/输入需要确认、per-app 规则、解除限制页），
  这部分内核 0 命中。要么（a）用我们自己的 App 侧策略实现，要么（b）把它映射到官方 permission 上 —— **需要你定**。
- **M09**：原生槽位宿主官方不存在，新建工作量最大（需要定义原生 UI 与服务端槽位的协议）。

这两项如果按我的判断推进，我倾向 (a) App 侧策略 + 复用官方审批 UI；但这是产品取舍，值得你一句话确认。

## 2026-11-14 07:40 M08 设计定案（按方案 a，自主决定）

在「授权全面推进」的前提下，不等确认，按我上一轮的建议定案并记录，理由是它**不新增独立 UI、不改官方契约**。

### 方案

**设备操作风险分级在 App 侧判定，需要确认的操作送进官方已有的审批 UI（M07 已验证可用）。**

三级语义：

| 级别 | 触发 | 行为 |
| --- | --- | --- |
| L1 只读 | 11y_status / dump / screenshot / usage 等不改状态的观察类 | 直接执行 |
| L2 有副作用 | 	ap / 	ype / swipe / scroll 等作用于**用户当前可见界面**的操作 | 执行，但记录到会话轨迹 |
| L3 高影响 | 作用于**设置类/支付类/系统类**包名，或包含「删除/卸载/支付/转账/授权」等语义的输入 | **必须经官方审批 UI 确认** |

判定依据只用于**分级**，不用于**阻断**——符合项目硬约束：不得以设备/包名作为拒绝理由。任何兼容设备上
L3 只是「多一步确认」，不是「不允许」。

### per-app 规则与解除限制

- per-app 规则：用户对某包名选择「本次会话总是允许」后，写入 App 侧规则表（键：包名，值：allow-for-session）
- 解除限制页：App 设置内已有「设备控制」入口，规则表在那里可查看/清除

### 验收标准

1. 单测：给定 (toolId, args) 返回 L1/L2/L3，含包名语义与输入语义的边界用例
2. 单测：per-app 规则命中后 L3 降为直接执行；规则过期或清除后恢复 L3
3. 真机：对 L3 操作（如向设置类 App 输入）发起调用，**官方审批 UI 出现**并可允许/拒绝
4. 不改变已通过的 605 项 Kotlin 测试

### 下一轮落地步骤

1. 在 core/dsh-a11y（或 App 侧策略层）新增 DeviceOperationRisk：纯函数分级器 + 规则表
2. 接到能力桥的调用路径：L3 时经官方 permission 服务请求审批
3. 单测 → 全量回归 → 真机验证 3、4 两条

## 2026-11-14 09:10 第 39 轮取证：PI_AI_ERROR 的真实形态

从设备拉取 session-09a3b081…/session.v4.jsonl.zstd（逐帧解压）后的事件链：

**回合 1**
`json
assistant/attempt: {"usage":{"inputTokens":0,"outputTokens":0,"totalTokens":0}}
                   {"finish":{"kind":"error","failure":{"code":"PI_AI_ERROR",
                    "message":"The model produced a malformed or incomplete tool-call envelope."}}}
turn/end: {"reason":{"kind":"error", ...}}
`

**关键点：inputTokens = 0, outputTokens = 0** —— 模型**什么都没有产出**，不是产出了格式错的东西。

**回合 2**
- 模型成功调用 skill(mca-android-device)，拿到结果（seq 27/28）
- 下一步又 PI_AI_ERROR

### 因此

1. **ndroid_tap 从未被调用** → 门控从未运行 → 没有审批对话框是必然的，**不是 M08 的缺陷**
2. 错误点在 McaDshGatewayBackend.kt:697-703：DshPromptedParse.Malformed 被映射为致命错误
3. 但 Malformed 的成因是**空响应**（0 token），而不是「信封写错」

### 下一轮的两个明确方向

- **查空响应**：为什么网关/adapter 会拿到 0 token 的 completion？是请求过大、被中断，还是上游返回空流？
- **查分类**：空响应与「信封非法」被归为同一类，导致错误信息误导（写着 envelope，其实是没响应）。这两者应当区分——一条诚实的错误信息能省掉整轮排查。

**本轮没有改动代码**，但把「以为在验证 M08，其实在验证别的东西」这件事钉死了。

## 2026-11-14 10:15 无障碍工具消失的根因（已修复并真机验证）

### 现象

加审批门控后，模型报「没有 android_a11y_status」，且实际工具列表只剩 android 一族的 5 个。

### 我先后提出的两个假设

1. ~~overlay 的 config: 行让 cordis 校验失败~~ —— 回退后**工具仍然缺失**，假设错误
2. **读取未注册的 cordis 服务会抛异常** —— 正确

### 真因

门控在 pply() 里直接写：

`js
const service = ctx && ctx.approval && typeof ctx.approval.request === 'function' ? ctx.approval : null;
`

ctx.approval 在服务未注册时**抛异常**，而它位于 pply() 顶层 → 整个插件挂载失败。
另外四族不受影响，正是因为它们从不碰 ctx.approval。

### 修法

`js
let service = null;
try {
  const candidate = ctx ? ctx.approval : null;
  if (candidate && typeof candidate.request === 'function') service = candidate;
} catch { service = null; }
`

结果恰好符合门控设计：没有审批者 → pproval-unavailable → 拒绝执行，而非默认放行。

### 真机验证（载荷 5b511306f6f7b723 + 新 APK）

模型列出的可用工具包含 12 个无障碍工具：
ndroid_back / home / screen / scroll / swipe / tap / type / hold / touch / touch_status / gesture 等。

**工具回归确认。**

### 教训

**插件装载路径上的任何一行代码都必须假设服务可能不存在。** 一个未捕获的 getter 异常，代价是 12 个核心工具消失三轮。

## 2026-11-14 10:22 M08 门控真机验证：分级 → 门控 → 失败关闭，全链路成立

### 输入

让模型调用 ndroid_tap，参数 	ext = 删除。

### 结果（模型原话）

`
android_tap 把点击「删除」判定为需要确认的设备操作，但本会话当前没有可用的审批通道，
所以按失败关闭处理，没有实际点击。

返回：执行失败：android_tap 需要确认，但当前没有可用的审批通道
按规则我不会绕过审批重试。
`

### 这条证据证明了四件事

1. **分级生效**：输入含「删除」语义 → 判定为高影响
2. **门控生效**：该操作被要求确认，而不是直接执行
3. **失败关闭生效**：审批不可用 → **拒绝执行**，不是默认放行
4. **模型尊重门控**：它明确表示「不会绕过审批重试」

### 还差什么

ctx.approval 在工具上下文里取不到（所以是 approval-unavailable），因此**没有弹出审批对话框**。

正确的接入方式是让插件**可选注入** approval 服务（cordis 支持 optional injection），
而不是在 apply 里直接读 ctx.approval（读未注册服务会抛异常，这一点已经在第 44 轮用 12 个工具消失的代价学到）。

### 状态判定

M08 目前是「**门控成立、审批通道未接**」。
按判据仍不标 IMPLEMENTED——完整要求是「高影响操作经官方审批 UI 确认」，而这一步还没有。
