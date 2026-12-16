# DSH 启动卡顿/闪退、启动进度与手机设置入口修复（2026-12-16）

本记录对应第 3 轮用户问题：DSH 启动经常闪退/卡顿、进入时缺少加载进度条、以及手机上
“左下角 … → 设置”点击无反应。ComfyUI/工作流导入功能没有改动。

## 1. 现场与证据

- 设备：Xiaomi Pad 7（`25091RP04C` / `piano`，2136×3200 @440dpi，WebView CSS 视口
  776×1115，dpr 2.75；`0.4.4-diag`，DSH 0.3.0-rc.2）。该设备是平板，不是用户反馈中
  “完全没反应”的手机；手机未接入 adb。
- 失败启动（2026-12-16 11:02:42 点击 DSH）：
  - 11:02:48.493 `McaDshLocalGate`；11:02:51.008 与 11:02:53.5 两次
    `MIUIScout App: APP_SCOUT_WARNING`，主线程各阻塞约 2.5s；主线程栈落在
    `MainRuntimeAssembly.dshHost$lambda → McaDshGatewayBackend.catalog →
    ModelStoreRepository.listModels → ModelStoreManifestCodecKt.listModelsImpl(13)`。
  - 11:03:00.064 gateway READY（点击后约 17s）；11:03:01.57 DSH service、node 启动；
    11:03:06.601 `McaDshSeeder` 报 `SocketTimeoutException` → `CATALOG_UNAVAILABLE` →
    `FAILED GATEWAY_UNAVAILABLE`，界面显示“DSH 模型网关不可用 … 错误代码：
    GATEWAY_UNAVAILABLE”，体感为闪退。
  - 正常启动对照：node 启动到 READY 约 4.4–5s，到首帧约 5–7s；点击到首帧约 7–9s，
    最坏（冷启动/模型生成 I/O 叠加）约 17s。
- `listModels()` 扫描的模型目录约 57GB / 10 个文件，其中包含未登记/导入中的模型
  （`qwen4-hexq2k` 约 24GB），且当时本地模型生成正在读写磁盘；单次 `listModels()`
  实测 2.5–5s+。
- 手机设置问题：用户确认“…”菜单能弹出，“意见反馈/登录”有反应，只有“设置”完全无变化；
  菜单是否收起用户后续回答为“仍开着”（与官方代码 `selectMenuItem` 先
  `setOpen(false)` 再 `openSettings()` 的行为不一致，见 §4 待确认项）。

## 2. 启动卡顿/闪退根因与修复

### 根因

1. `DshGatewayAssembly.startGenerationLocked()` 在调用方（主线程）先调用
   `backend.catalog()`；`DshGatewayServer.start()` 又调用一次；seeder 访问
   `/v1/models` 触发第三次。`catalog()` 内部同步调用 `listModels()`，在主线程上
   造成两次约 2.5s 的阻塞（MIUIScout 警告的栈可直接对上）。
2. 网关启动变慢后，seeder 的 `CATALOG_TIMEOUT_MILLIS = 5000` 且无重试，5s 未返回就
   判 `CATALOG_UNAVAILABLE`，最终映射为 `GATEWAY_UNAVAILABLE`；用户看到“启动失败/闪退”。
3. 启动壳只有转圈和固定文案“正在启动 DSH / 首次启动会准备官方 DSH 运行时，可能需要
   几秒”，无法区分正常加载与卡住。

### 修复

- 网关读取目录统一走 IO：`DshGatewayAssembly` 的 `catalog()` 调用放到
  `Dispatchers.IO`（`readCatalog()`），`CancellationException` 重抛，失败语义保持
  （启动返回 null；刷新保持 `Unreadable(retained)`）。
- 去重：`DshGatewayAssembly` 把启动时读到的目录作为 `initialCatalog` 传给
  `DshGatewayServer.start()`；server 用它计算初始 revision，不再二次读取；默认
  `start()` 也在 IO 读取。`/v1/models` 与调用前模型解析仍实时读取，运行中新增/删除模型
  对下一次列表/调用可见。
- 缓存：新增 `DshInstalledModelsCache`（10s TTL、单快照、单飞、失败不缓存；注入时钟与
  读取函数），`MainRuntimeAssembly.installedLocalModels` 改用它；loaded/cloud 模型仍
  实时。
- seeder：`CATALOG_TIMEOUT_MILLIS = 15_000`、`CATALOG_MAX_ATTEMPTS = 2`（最多重试
  1 次，间隔 300ms），仅对 `IOException` 重试；HTTP 非 200/坏 JSON 不重试；超时/延迟
  可注入；`CATALOG_UNAVAILABLE` 语义与日志保留。

预期效果：启动期模型目录只读一次且不再阻塞主线程；网关/进度回调可正常推进；seeder
不再被 5s 超时误杀。未在真机安装新包验证实际耗时。

## 3. 启动进度条

- 启动阶段模型迁入 `:core:dsh-contract` 的 `com.muyuchat.core.dsh.contract.startup`
  （`DshStartupStage`/`DshStartupEvent`/`DshStartupProgress` + 可选的
  `DshStartupProgressSource`）；旧 runtime 包保留别名，冻结的 `DshRuntimeClient` /
  `DshRuntimeSnapshot` 未改。
- `DshRuntimeIpc` 新增 `MSG_STARTUP_PROGRESS = 17` 与纯编解码
  `DshStartupIpcCodec`（拒绝非正 epoch、未知/回退/不一致阶段、乱序/缺失事件）；
  `DshRuntimeService` 收集 owner 的 `startupProgress` 并向已注册客户端推送，注册时回放
  最后一次进度；客户端实现 `DshStartupProgressSource`，按 epoch/阶段单调性过滤并
  在断连/绑定失效/停止/失败/终态快照时复位。
- `DshWorkspaceViewModel` 仅在客户端实现进度源时收集并暴露 `startupProgress`；页面
  `state` 仍是 `Starting` data object。`DshStartingShell` 改为标题 + 4dp 圆角确定进度条
  + 阶段文案 + 已等待秒数（≥1s）+ 超过 12s 的慢启动提示 + 返回；阶段映射：
  无阶段 8% 准备运行时、`NODE_PROCESS_ALIVE` 25%、`PORT_LISTENING` 45%、
  `HTTP_AUTHENTICATED` 60%、`PLUGINS_LOADED` 78%、`FIRST_FRAME_RENDERED` 92%。
  进度条不按时间自行推进；启动失败仍由失败壳替换，`fail()` 清空进度，重试只接受新
  epoch；未增加客户端超时。
- 中英文案与测试：`DshStartingProgressTest`（6）及 `DshWorkspaceViewModelTest`
  新增用例；`DshStartupIpcCodecTest`；`DshRuntimeOwnerTest` 等。

## 4. 手机“设置”无反应

### 已确认的根因（可复现，非猜测）

- 官方 `dsh-client-ui-settings-general` 的 `SettingsRoot.module.css`：
  基础 `.overlay { position: fixed; inset: 0; z-index: 1000 }`，但在
  `@media (width<=767px)` 改为 `.overlay { position: absolute; height: 100%;
  background: layer-2 }`，`.panel` 也 `height: 100%`。0.2.2-rc.5 与 0.3.0-rc.2 规则一致。
- 设置弹层通过 `useDocumentPortal()` 挂到 `document.body`（0.3.0 为
  `display: contents` 的 `[data-document-portal]` 包装，0.2.2 直接挂 body）；
  `html,body,#root{height:100%}` 但都没有定位。因此绝对定位的 `.overlay` 以
  **initial containing block** 为包含块。
- 本 MCA Android WebView 的 initial containing block 高度为 0（既有记录：
  `docs/proposals/agent-dsh-embedded-v1/VERIFICATION_PLAN.md` §10.8、§10.9；
  `feature/dsh-workspace/.../web/DshPageLayoutShim.kt` 已说明 `innerHeight` 正常而
  `100vh`/百分比链为 0、fixed 层仍可绘制，shim 只修复 html/body/#root 百分比链和
  `vh` 改写，不修复绝对定位包含块）。
- 于是 ≤767 CSS px 时 `.overlay` 高度 = 0，`.panel` 100% = 0（`overflow: hidden`），
  什么都不绘制。`设置`点击后存储置 open、面板挂载但 0 高；`登录` 用的是 fixed 的
  `Modal` 原语，`意见反馈` 是离开页面的动作，所以只有“设置”表现为无反应。
  776 CSS px 的平板走 `position: fixed`，因此一直可用；若平板进入分屏/窄姿态
  <768 也可能触发同一问题（对应“时好时坏”）。

### 修复

- `core/dsh-runtime/src/main/assets/dsh-seam/mca-mobile/mobile.css`：
  - 段 H：把左下角 `sidebar.settings` 触发的 `data-collapsed='true'` 命中区由
    36×36 扩为 48×48 CSS（伪元素，不改变视觉和宽屏/抽屉布局）；针对平板“时好时坏”
    的触控点偏小问题（未真机复测）。
  - 段 I：窄屏下把官方设置弹层固定为视口定位（`position: fixed; inset: 0;
    height: auto`），结构选择器
    `html:not([data-windows-titlebar]):not([data-platform='darwin']) body
    div[role='presentation']:has(> [data-shortcut-modal='settings'])`，同时覆盖 0.2.2
    直接 body portal 与 0.3.0 `[data-document-portal]`。不改 DSH 源码/hash 类名。
- `third_party/mca-dsh/packages/mca-dsh-client-mobile/pins.json`：`pins.py --write`
  重锁 mobile.css（6545 → 11346 B；sha256 `2aa9c434…9094`）；mobile.js 未变。
- 无头 Chromium 复现（settings-tap）：修复前 390×844、740×1000 下 overlay/panel
  高度 0、`elementFromPoint(center)` 为 HTML；修复后 fixed、面板全屏且中心/四边命中
  PANEL；768/776 桌面布局不变（728×800 面板），且无 JS 错误。
- **真机 WebView 复现（旧 `0.4.4-diag`，尚无本次修复）**：用 CDP
  `Emulation.setDeviceMetricsOverride(390×844, dpr 2.75)` 让平板进入手机宽度/抽屉模式，
  依次点“打开侧边栏”→“更多”→“设置”。点击后菜单收起，`role=dialog` 的设置面板已挂载，
  但 overlay 计算 `position:absolute; height:0px`、panel rect `[0,0,390,0]`，
  `elementFromPoint(195,422)` 命中的是页面底层 `DIV …scrollArea`，屏幕上完全没有设置
  界面（截图 `docs/verification/assets/dsh-settings-mobile-before-fix-2026-12-16.png`）。
  注入段 I 规则后重测：overlay `position:fixed; height:844px`、panel
  `[0,0,390,844]`，中心点命中设置面板内按钮；关闭后重新走“更多”→“设置”同样得到
  390×844 面板（截图 `…/dsh-settings-mobile-after-fix-2026-12-16.png`）。这同时证明
  `:has()` 结构选择器在该 WebView 上生效。
- 段 H 命中区真机验证（776 CSS px、注入段 H 规则前后）：原 36×36 触发框 rect
  `[9.8,1062,36,36]`，中心命中 TRIGGER，但上方 8px、左右 4px 均落到
  `settingsArea`/rail 背景；注入后用 `adb shell input tap 77 2990`（原触发框上方）真实
  触摸，菜单成功打开并列出“设置/意见反馈/登录”。下方 8px 仍不命中（保持原底边不变）。

### 待确认项（如实记录）

- 用户反馈点“设置”时菜单仍开着；按 0.3.0/0.2.2 `AccountMenu.selectMenuItem` 代码，
  点击“设置”会先 `setOpen(false)` 再 `openSettings()`，菜单应关闭；真机 390 宽复现中
  菜单也确实收起（`menuStillOpen:false`）。若新包安装后仍出现“菜单不收起”，说明该次
  触摸未落到菜单项上（需再查触控/遮挡），与本次 0 高弹层根因是两件事；本修复仍会消除
  “面板 0 高”的确定性问题。
- 本次修复尚未在手机真机验证；若手机 CSS 宽度实际 ≥768，则该媒体查询不生效，需要
  另行定位（可在页面检查 `window.innerWidth`）。

## 5. 验证与未验证

已验证：

- `.\gradlew.bat :core:dsh-contract:compileDebugKotlin :core:dsh-runtime:compileDebugKotlin
  :api:dsh-gateway:compileDebugKotlin :feature:dsh-workspace:compileDebugKotlin
  :app:compileDebugKotlin`：BUILD SUCCESSFUL（7m31s）。
- 单元测试：`:core:dsh-contract:testDebugUnitTest`、`:core:dsh-runtime:testDebugUnitTest`、
  `:api:dsh-gateway:testDebugUnitTest`、`:feature:dsh-workspace:testDebugUnitTest`
  共 1572 个测试，0 失败/0 错误，4 skipped（含新增 `DshStartupIpcCodecTest`、
  `DshStartingProgressTest`、`DshGatewayConfigSeederTest` 扩充、`DshWorkspaceViewModelTest`
  扩充）。
- `:app:testDebugUnitTest --tests 'com.muyuchat.mca.dsh.*' --tests
  'com.muyuchat.mca.composition.*'`：409 个测试通过（首次运行仅
  `DshGatewayAssemblyTest.startupReadsTheCatalogOnceAndPassesTheSnapshotToTheGateway`
  因测试自身连续发两次 `/v1/models` 却断言只 +1 次读取失败，已改为单次请求后断言，
  单类重跑通过）。
- `pins.py CHECK OK: 4 entries match`；`contract.test.mjs` 8/8；
  `mca-dsh-slot/test/pins.test.mjs` 6/6；`node --check mobile.js`；
  `python tools/architecture/check_architecture_rules.py` 仅剩既有 Rule 16
  （`feature:dsh-workspace` → `:core:dsh-a11y`，非本轮引入）；`git diff --check` 干净。
- 真机（旧 diag 包 + CDP 注入）已复现设置弹层 0 高，并验证段 I 修复与段 H 命中区；
  证据截图见 `docs/verification/assets/dsh-settings-mobile-{before,after}-fix-2026-12-16.png`。
  截图中的“连接异常/刷新重试”是旧 diag 包在 CDP 改视口期间的重连状态，与弹层测量无关。

未验证/遗留：

- 未构建/安装新 APK，未在真机观察新启动耗时、进度条 stage/配色/暗色/大字体、失败壳
  与重试；段 H/I 只在旧包上通过 CDP 注入验证，尚未在手机真机验证“设置”与 48×48 命中区；
  需要新包安装后复测。
- `verify-generated-pins.py` 报告的 `profiles/web/node_modules/@mca/dsh-mobile/index.mjs`
  DRIFT 来自当前设备上已安装的旧 diag 包（设备端 live 检查），不是本次工作区改动。
- `tools/sbom/mca-sbom.spdx.json` 仍为旧证据（mobile.css 旧 sha、已删除的
  `DshStartupStage.kt` 等），发版前用发布脚本统一重生成。
- 既有问题未改：`mobile.js:620` 的 `data-mca-kb='set'` 与 mobile.css 匹配 `'open'`
  不一致；`record-audit.test.mjs` 因 0.3.0 升级过期；Rule 16 基线违规。
- 工作区中另一会话的 LLM/native 改动（`core/engine`、`core/inference-contract`、
  `core/native`）与本轮无关，未纳入本次提交。
