# DSH 移动适配：为什么我们不需要独立 UI

版本：1.1 · 记录日期：2026-11-10 · 性质：**只读证据整理**（未构建、未装机、未改生产代码）
规范入口：[MCA_PROJECT_HARD_LOCK.md](MCA_PROJECT_HARD_LOCK.md) · 相邻文档：[DSH_CONTAINER.md](DSH_CONTAINER.md) / [DSH_PAYLOAD_PROVENANCE.md](DSH_PAYLOAD_PROVENANCE.md) / [DSH_MOBILE_PARITY.md](DSH_MOBILE_PARITY.md)

> 载荷版本快照：本文写作时 `payload.zip` 已应用索引修复，当前为 **181,284,144 字节 / `sha256=879c64a428a426300a6a76b87e7741df759c60a925db2ce104292a4006742ee7`**；修复前的旧值为 181,284,150 字节 / `5ac97c44…`。两者的条目路径与包清单相同，本文引用的源码事实在新旧两版中均可复核。来源与修复细节见 [DSH_PAYLOAD_PROVENANCE.md](DSH_PAYLOAD_PROVENANCE.md)。

**中文摘要。** 官方的 DeepSeek Harness 前端本身就是一棵 Cordis 客户端插件树，而且它的 `dsh-client-ui-layout` 已经内置了窄屏抽屉断点（视口 < 768 走 drawer、< `SIDEBAR_AUTO_COLLAPSE` 自动收起、`drawerMask` 遮罩、`computeColumns` 三栏计算），宿主侧又以结构化注入（`webServer.tapIndex` + `webserver/index-inject` 的 6 种行）和 `renderIndex` 渲染 index，因此 MCA 完全不必要维护另一套独立移动 UI —— 我们只要以**并列的 Cordis 插件**注入自己的适配层，并把差异留在配置层即可。三条底线：① 不改 `@deepseek-ai/**` 任何文件；② 不针对哈希类名写选择器；③ 每个新能力都是一个并列新增的 Cordis 插件，而不是对官方树的原地改造。

---

## 1. 事实链：官方前端是一棵可组合的插件树

以下每条事实都可以在 `core/dsh-runtime/src/main/assets/dsh/payload.zip` 内按“条目路径”复核（Python 3 标准库，无第三方依赖）：

```python
import zipfile
zf = zipfile.ZipFile(r"<repo>/core/dsh-runtime/src/main/assets/dsh/payload.zip")
pref = "dshroot/lib/node_modules/@deepseek-ai/"
dirs = {n[len(pref):].split("/")[0] for n in zf.namelist() if n.startswith(pref)}
print(len([d for d in dirs if d.startswith("dsh-client-ui-")]))   # -> 60
```

### 1.1 官方 UI 由 60 个 `@deepseek-ai/dsh-client-ui-*` 包组成

| 事实 | 数值 | 复核位置 |
| --- | --- | --- |
| payload 条目总数 | 42,228 | `payload.zip` 中央目录 |
| `@deepseek-ai` 顶层包数 | 334 | `dshroot/lib/node_modules/@deepseek-ai/<pkg>/package.json` |
| 其中 name 以 `@deepseek-ai/dsh-client-ui-` 开头的包 | **60** | 同上；另有 5 个 `dsh-experimental-client-ui-*` 包存在，**不计入** |
| 声明 `dsh.client` 的包总数 | 88 | 各包 `package.json` 的 `dsh.client` 字段 |
| `dsh-web-app` 声明依赖的 client-ui 包 | 56 | `dshroot/lib/node_modules/@deepseek-ai/dsh-web-app/package.json` |
| web 组合的 client-ui 装配行 | 54 | `dshroot/lib/node_modules/@deepseek-ai/dsh-web-app/cordis.patch.yml` |

**口径说明（可审计）**：60 = `dsh-web-app` 显式声明的 56 个 client-ui 依赖 **+ 4 个仅存在于 payload、由其它 bundle 提供的包**（`dsh-client-ui-action-cards`、`dsh-client-ui-creation-recommendations`、`dsh-client-ui-plugin-market`、`dsh-client-ui-plugin-recommendations`）= 60。三种枚举方式（目录名 / `package.json.name` / `.package-lock.json`）都得到同一数字。

第二张诚实数字：**60 个 client-ui 包；另有 5 个 `dsh-experimental-client-ui-*` 包存在，但不计入**（混算得 65 是错误口径）。

本仓库内**没有**任何文档声称“63 个”：交接里出现的 63 经复核为误计（很可能是把 `dshroot/lib/node_modules/@deepseek-ai/dsh/node_modules/@deepseek-ai/` 下的嵌套副本重复计数）；任何引用 63 的表述都应改回 60 并附上式。

这 60 个包覆盖了会话、消息渲染、输入框、侧栏、设置面板、插件市场、审批、计划、子代理、工作流等全部可见面。**结论：我们要做的“移动适配”不是一个 UI 项目，而是往这棵树里加插件。**

### 1.2 `dsh-client-ui-layout` 已内置移动断点

全部证据在单一条目 `dshroot/lib/node_modules/@deepseek-ai/dsh-client-ui-layout/lib/client.js`（39,084 字节）：

| 机制 | 源码原文（节选，均在 `lib/client.js`） |
| --- | --- |
| 抽屉断点 768 | `const drawer = viewport < 768 && !windowsTitlebar;` |
| 窄屏自动收起 | `const SIDEBAR_AUTO_COLLAPSE = 1024;` … `const narrow = viewport < SIDEBAR_AUTO_COLLAPSE;` |
| 抽屉遮罩 | `.pI_x6G_drawerMask{inset:...;z-index:70;...}` + `[data-sidebar-drawer]:not([data-sidebar-collapsed]) .pI_x6G_drawerMask{opacity:1;pointer-events:auto}` |
| 三栏计算 | `function computeColumns(viewport, sidebar, rightbar, collapsedWidth = 56, centeredSidebar = false)` |
| 抽屉态折叠宽度 | `const collapsedWidth = drawer \|\| darwin \|\| windowsTitlebar ? 0 : 56;` |
| 桌面标题栏豁免 | `document.documentElement.hasAttribute("data-windows-titlebar")` |

窄屏行为**已经在官方树里实现**（手机走 drawer + mask，平板在 768–1024 之间自动收成窄条）。我们额外要做的只是官方没覆盖的那部分（软键盘视口、安全区、终端聚焦、老 WebView 兼容），且必须以插件形式并列新增（见 §3）。

> 上表 CSS 里的 `pI_x6G_` 是**当前构建的哈希前缀**，逐版本变化；我们自己的代码一律不写它 —— 见 §3 第 2 条。

### 1.3 宿主侧提供结构化注入，而不是“只能改 dist 文件”

证据：`dshroot/lib/node_modules/@deepseek-ai/dsh-host-webserver/lib/index.js`（26,614 字节）。

- `class WebServer extends Service`，服务名 `webServer`：`super(ctx, "webServer");`（第 335 行）。
- `tapIndex(transform)` 注册 HTML→HTML 纯函数变换并**返回 disposer**：`tapIndex(transform) { this.indexTaps.push(transform); return () => {...}; }`（第 450–456 行）。
- `webserver/index-inject` 事件逐渲染收集行：`this.ctx.emit("webserver/index-inject", table, peer);`（第 648 行）。
- 行共 6 种：`global` / `script` / `script-src` / `script-preload` / `style` / `html`（`renderRow()` 第 29–57 行）。
- 渲染顺序固定：head 行插在 `<head...>` 之后，body 行插在 `<body...>` 之后，最后追加 `READY_MARKUP`（`renderIndexInjections()` 第 79–98 行；`READY_MARKUP` 在第 70 行）。
- 总装顺序：先结构化行、再按注册顺序跑 `tapIndex`：`renderIndex(html, peer) { return this.applyIndexTaps(renderIndexInjections(html, this.collectIndexInjections(peer))); }`（第 658–660 行）。

`tapIndex` 源码注释称其为 "escape hatch for markup no IndexInjection row expresses"（第 443–449 行）—— 这正是我们注入移动适配层的合法入口。

### 1.4 index 是**渲染**出来的，不是静态直出

证据：`dshroot/lib/node_modules/@deepseek-ai/dsh-host-frontend-static/lib/index.js`（5,617 字节）。

- 配置只有一项：`const Config = z.object({ distIndex: z.string().required() });`
- 命中 index 时**先渲染再返回**：`body = renderIndex(await readFile(distIndex, "utf8"));`
- `renderIndex` 即 `ctx.webServer.renderIndex(html, peer ?? ctx.connection.browserPeer)`，并额外插入 `<base href="./">`。
- 非 index 资源才走静态字节 + 弱 ETag + `no-cache`；index 不带缓存头。

**因此：改 dist 文件既不是唯一路径、也不是正确路径**；所需注入全部可落在 §1.3 的两个入口上。

### 1.5 注入被允许：没有任何 CSP 头

在 `dsh-host-webserver`、`dsh-host-frontend-static` 与 `dist/index.html` 三处检索 `content-security-policy` 均为 **0 次**（大小写不敏感）。payload 内 17 个含该字符串的文件全部是无关库（`send`、`serve-static`、`undici`、devtools 资源等）。故内联 `<script>` / `<style>` 注入不会被 CSP 拦下。

### 1.6 行为差异走配置，不代码

`busyEnter` 是官方插件配置项，不是我们的私有开关。证据 `dshroot/lib/node_modules/@deepseek-ai/dsh-client-ui-conversation/lib/index.js`：

```js
const CONVERSATION_SETTINGS_NAMESPACE = "ui-conversation";
const BUSY_ENTER_FIELD = "busyEnter";
const BUSY_ENTER_BEHAVIORS = ["queue", "steer"];
const DEFAULT_BUSY_ENTER_BEHAVIOR = "queue";
```

官方默认 `queue`；我们改成 `steer` 的位置是 **payload 内的 profile 补丁层**，不是官方文件：payload 条目 `dshhome/profiles/web/cordis.patch.yml`（与 `dshroot/` 同级）写 `- id: ui-conversation` / `name: "@deepseek-ai/dsh-client-ui-conversation"` / `config: { busyEnter: steer }`，同一取值也在 `dshhome/settings.yaml`。仓库侧的播种/读取逻辑在 `core/dsh-runtime/src/main/java/com/muyuchat/core/dsh/runtime/config/`（`DshGatewayConfigSeeder.kt` 等），测试里有 `busyEnter: queue|steer` 的读写断言。

**交接提醒**：仓库根目录**没有** `profiles/` 目录；`profiles/web/cordis.patch.yml` 只是 payload 内路径的口语化简称，复核时必须按 `dshhome/profiles/web/cordis.patch.yml` 去找。

---

## 2. 我们真正要补的缺口（官方没有的部分）

以下四类官方树不覆盖，属于**我们**的适配范围，且全部可落在 §1.3 的注入点上：

| 缺口 | 官方现状 | 我们的落点（均为 `NOT_STARTED`） |
| --- | --- | --- |
| 软键盘视口 / 弹层被裁 | 无 `visualViewport` 处理 | 插件注入 `--mca-kb-height` px 变量 + 选择器纪律 |
| 页面级安全区 | viewport 为 `maximum-scale=1.0, user-scalable=no`，无 `env(safe-area-inset-*)` | 插件注入成对规则（`box-sizing:border-box` + padding） |
| 老 WebView 缺 `Iterator.prototype.join` | `dsh-client-ui-sidebar-documentpreview/lib/client.js` 顶层直接调用 | 插件在**模块脚本之前**补 polyfill |
| 终端隐藏 textarea 聚焦被抢 | 无 | 插件对 `.xterm-helper-textarea` 做显式例外 |

这四行**不是**对官方能力的否定 —— 官方能力（抽屉、窄屏、三栏、断点）已在 §1.2 证明存在；这里列的是 MCA 侧仍需自己交付的部分。

---

## 3. 三条纪律（写代码前先读）

### 3.1 绝不修改 `@deepseek-ai/**` 内的任何文件

- 官方包以 npm 闭包分发（`@deepseek-ai/dsh@0.2.2-rc.1`，`third_party/dsh/MANIFEST.json` 的 `source.officialPackage`）。原地改包会让下一版升级变成不可合并的分支，也让“官方签名/来源”失效。
- 现存的 Android 移植补丁（17 个包）是**历史载荷**的既成事实，记在 `docs/releases/v0.4.1.md` §4②；那是升级路径的一次性移植，不是可以继续扩张的许可（硬锁 §14 “已有欠债不是扩张许可”）。
- 允许改的位置只有：payload 内的 profile 补丁层（如 `dshhome/profiles/web/cordis.patch.yml`）、我们自己的插件目录、`core/dsh-runtime/src/main/assets/dsh-seam/`。

### 3.2 绝不针对哈希前缀类名写选择器

- 反例：`dsh-client-ui-layout/lib/client.js` 里的 `.pI_x6G_drawerMask`、`.pI_x6G_frame`、`.pI_x6G_sidebarCol`。`pI_x6G` 是构建哈希，官方前端每次重建都会变。
- 现成的失败记录：payload 内 `dsh-web-frontend/dist/mobile.css` 顶部注释写着“原来写的是 Vite 哈希类名… 0.1.7 升级后实测 **20 个选择器全部失效（0 命中）**”，因此改成了 `[class*="_名字_"]`。这条注释本身就是教训，不需要我们再复现一次。
- 允许的选择器：语义/结构元素（`html`、`body`、`#root`、`textarea`、`.xterm`、`.xterm-helper-textarea`）、官方稳定 `data-*` 属性（`[data-composer-card]`、`[data-sidebar-drawer]`、`[role="searchbox"]`）、以及**我们自己添加**的 `data-mca-*`。
- 定位状态的正确方式是 `data-sidebar-drawer` / `data-sidebar-collapsed` 这类语义属性（§1.2 表格里官方自己就在用它们写规则）。

### 3.3 每个新能力都是一个并列新增的 Cordis 插件

- 形态：独立包 `@mca/dsh-mobile`，`package.json` 声明 `dsh.bundle.patch` 指向自己的 `cordis.patch.yml`，由 profile 的 `node_modules` 解析；装配行写进 profile 补丁层的 `- insert:` 块（`- id: mca-mobile` + `name: '@mca/dsh-mobile'`）。
- `apply(ctx)` 里 `ctx.inject(['webServer'], ...)`；用 `tapIndex` 返回的 disposer 挂在 `ctx.effect(...)`/`dispose` 上，保证热重载与运行时不泄漏变换。
- **幂等**：注入前检查 HTML 是否已含 `data-mca-mobile` 标记，已含则原样返回。
- **能力不足时降级而不崩溃**：`typeof webCtx.tapIndex !== 'function'` 时退化为在 `webserver/index-inject` 事件里 push `{kind:'script',...}` / `{kind:'style',...}` 行。
- 不复制官方业务逻辑、不改官方 UI 结构；我们只做“注入 + 适配”，渲染与交互仍由官方树负责。

---

## 4. 复核清单（给下一位接手者）

```powershell
# 载荷身份（期望修复后 879c64a428a426300a6a76b87e7741df759c60a925db2ce104292a4006742ee7；旧值 5ac97c44…）
python -c "import hashlib;print(hashlib.sha256(open(r'core/dsh-runtime/src/main/assets/dsh/payload.zip','rb').read()).hexdigest())"

# client-ui 计数（期望 60）
python -c "import zipfile;zf=zipfile.ZipFile(r'core/dsh-runtime/src/main/assets/dsh/payload.zip');p='dshroot/lib/node_modules/@deepseek-ai/';d={n[len(p):].split('/')[0] for n in zf.namelist() if n.startswith(p)};print(len([x for x in d if x.startswith('dsh-client-ui-')]))"

# layout 断点仍在（期望 drawer/768、narrow/1024 各一行）
python -c "import zipfile;zf=zipfile.ZipFile(r'core/dsh-runtime/src/main/assets/dsh/payload.zip');t=zf.read('dshroot/lib/node_modules/@deepseek-ai/dsh-client-ui-layout/lib/client.js').decode();print([l.strip() for l in t.split(chr(10)) if 'SIDEBAR_AUTO_COLLAPSE =' in l or 'viewport < 768' in l])"

# 注入契约仍在（期望 tapIndex / index-inject / READY_MARKUP 均命中）
python -c "import zipfile;zf=zipfile.ZipFile(r'core/dsh-runtime/src/main/assets/dsh/payload.zip');t=zf.read('dshroot/lib/node_modules/@deepseek-ai/dsh-host-webserver/lib/index.js').decode();print({k:t.count(k) for k in ['tapIndex','webserver/index-inject','READY_MARKUP','script-preload','script-src']})"
```

## 5. 非声明

1. 本文**没有**构建 APK、**没有**装机、**没有**截图；“官方已有”全部来自 payload 源码静态阅读，不是行为验证。
2. 本文**不声称**移动适配已完成：§2 的四类缺口全部未落盘，体验状态见 [DSH_MOBILE_PARITY.md](DSH_MOBILE_PARITY.md)。
3. §1.1 的 60 与交接里曾出现的 63 不一致。以本文枚举脚本为准；若有人仍拿 63，必须同时给出可比对的枚举规则，否则不采纳。
4. 本文**不改变** [DSH_PARITY.md](DSH_PARITY.md) 与 [DSH_100_PERCENT_STATUS.md](DSH_100_PERCENT_STATUS.md) 的任何结论。
