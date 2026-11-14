# MCA DSH 插件套件（SDK）

Mca 自有的 DSH 插件开发约定。本协议为 MCA 独立实现，语义参考外部社区项目，未复制其代码、文案或资源。

本文件描述两件事：

1. **清单（manifest）格式 v1**：一个包要贡献给 DSH Web 客户端些什么，以及宿主如何校验它。
2. **宿主侧实际能力边界**：`@mca/dsh-slot` 0.1.0 真的做了什么、没做什么。两者必须一致，
   不允许把"已解析"写成"已挂载"。

---

## 1. 一个包怎么声明

把声明写进该包自己的 `package.json`，字段名固定为 `mcaDsh`（大小写敏感）：

```json
{
  "name": "@mca/my-package",
  "version": "0.1.0",
  "mcaDsh": {
    "version": 1,
    "actions": {
      "conversation.composer": [
        { "id": "my-send", "label": "立即发送", "labelLong": "立即发送当前草稿" }
      ]
    },
    "strip": [{ "id": "my-strip", "text": "BETA 构建" }],
    "panels": [{ "id": "my-panel", "title": "我的面板" }]
  }
}
```

要点：

- 清单**必须**写在 `package.json` 的 `mcaDsh` 字段里。运行时由宿主插件扫描
  `profiles/web/node_modules/` 下的 `package.json` 并解析，扫描上限 400 个包。
- `mcaDsh.version` 是**数字**，不是字符串。当前只实现 `1`。
- 所有字段、上限、错误码都在下面给出；未列出的字段会被忽略并留下 `unknown-field` 记录。

## 2. 字段与上限表

| 字段 | 类型 | 必填 | 上限 | 说明 |
| --- | --- | --- | --- | --- |
| `version` | 整数 | 是 | 只能等于 `1` | 协议版本；其它值返回 `unsupported-version` |
| `actions` | 对象 | 否 | 每个 surface 最多 **2** 条 | 键必须是本文第 3 节列出的官方槽位名 |
| `actions[surface][]` | 数组 | — | 2 | 每个元素是一个 action 条目 |
| `strip` | 数组 | 否 | 最多 **1** 条 | 常驻文本条 |
| `panels` | 数组 | 否 | 最多 **4** 条 | 面板入口 |
| action `id` | 字符串 | 是 | 见下 | 插件内唯一（跨 `actions`/`strip`/`panels` 全局唯一） |
| action `label` | 字符串 | 是 | **10** 个码点 | 短标签；超长会截断并记 `too-long` |
| action `labelLong` | 字符串 | 否 | **12** 个码点 | 长标签/无障碍文本 |
| strip `text` | 字符串 | 是 | **24** 个码点 | 常驻文本 |
| panel `title` | 字符串 | 是 | **16** 个码点 | 面板标题 |
| 整份清单 | — | — | **16 KB** | `JSON.stringify(mcaDsh)` 的 UTF-8 字节数；超限整份作废 |

`id` 规则：`^[A-Za-z0-9][A-Za-z0-9_.-]{0,39}$` —— 最多 40 个 ASCII 字符，首字符必须是字母或数字。
不允许空格、下划线以外的空白、非 ASCII、以及以 `-` `.` 开头的写法。

字符串内容不允许包含控制字符（U+0000–U+001F、U+007F）：这些值最终会进入页面文本。

## 3. 可用 surface（一一实测，不是推测）

以下 91 个键是从当前载荷 `0.2.2-rc.3` 的官方客户端产物里实测出来的：
`dshroot/lib/node_modules/@deepseek-ai/dsh-client-ui-*/lib/client.js` 中所有
`ctx.slots.register({ name: ... })` 的 `name` 值。列表外的键返回 `unknown-surface`，整桶丢弃。

> 计数从 81 修正为 92（rc.1），再按 rc.3 重测为 91：新增 7 个键、移除 8 个；对全载荷重扫 `slots.register({ name })` 后发现 11 个键被遗漏
> （`conversation.approval.detail`、`conversation.chat.flow`、`conversation.composer.bar`、
> `conversation.composer.dock`、`conversation.header`、`conversation.hero.agentPreset`、
> `conversation.input.model`、`conversation.session`、`conversation.session.header`、
> `main.conversation`、`plugins.add.actions`）。其中 `conversation.composer.bar` /
> `conversation.composer.dock` 正是 #9 胶囊需要的挂载点——列表缺项会让合法声明被静默丢弃，
> 所以这份列表是**完整性契约**，不是抽样。

```text
root  main  main.conversation  rightbar  sidebar  shell.bottom  shell.overlay  shell.leading
sidebar.brand.mark  sidebar.brand.name  sidebar.chat.conversation  sidebar.footer.action
sidebar.panellist  sidebar.panellist.actions  sidebar.settings  sidebar.toggle.badge
sidebar.workspaces  sidebar.workspaces.directoryFlow  sidebar.workspaces.session.row.action
sidebar.session.row.hover  sidebar.session.row.leading  sidebar.session.row.trailing
sidebar.right.pane.tab  sidebar.right.pane.tab.title  sidebar.right.tab.document
sidebar.right.tab.document.action  sidebar.right.tab.document.actions
sidebar.right.tab.document.office.pdf  sidebar.right.tab.document.unpreviewable
sidebar.right.tab.files.actions  sidebar.right.tab.guide.actions  sidebar.right.tab.guide.entry
conversation.view  conversation.composer  conversation.composer.bar  conversation.composer.dock
conversation.chat.node  conversation.chat.flow  conversation.chat.turnTail
conversation.chat.user.before  conversation.chat.user.images  conversation.chat.message.images
conversation.chat.assistant-actions  conversation.chat.reasoning.body  conversation.chat.text-interaction
conversation.hero.options  conversation.hero.agentPreset
conversation.hero.workspace  conversation.hero.workspace.directoryFlow
conversation.header  conversation.session  conversation.session.header
conversation.session.header.actions
conversation.session.header.corner  conversation.session.header.lineage
conversation.session.header.utilities  conversation.session.header.views.actions
conversation.input.activity  conversation.input.attachments  conversation.input.dock
conversation.input.model  conversation.input.overlay  conversation.input.permission
conversation.input.plan  conversation.plan-review.actions  conversation.approval.detail
conversation.trajectory.images  conversation.user.text.node
settings.action  settings.close  settings.general.item  settings.header  settings.launcher
settings.models.sign-in  settings.onboarding  settings.plugins.tab  settings.section  settings.trigger
plugins.item  plugins.add.actions  plugins.tab  plugins.bundle.activation  plugins.bundle.config
deliverables.file.actions  deliverables.review.file.actions
tool.call.images  tool.call.toolview  contextMenu.content  contextMenu.icon  workspace.toast
shell.quota-notice  rightbar.session
```

载荷升级（内核版本变化）后必须重新实测这份列表：官方可能新增、改名或移除键。
列表过期会让合法声明被静默丢弃，所以新版本落地时必须同步更新 `lib/manifest.mjs` 的 `SURFACES`。

## 4. issue 码表

`parseManifest(packageJson)` 返回 `{ state, plugin, issues }`。`issues` 每项形如：

```js
{ path: "/mcaDsh/actions/conversation.composer/0/label", code: "too-long", severity: "error", message: "..." }
```

（本示例原先写作 `severity: "warning"`，与下方码表的 `error` 矛盾；以码表为准，示例已修正。）

`path` 是相对 `package.json` 的 JSON Pointer（RFC 6901），不是相对 `mcaDsh`。

| code | severity | 含义 | 处置 |
| --- | --- | --- | --- |
| `invalid-manifest` | error | 无法解释：没有 `mcaDsh`、不是对象、无法序列化、超过 16 KB、`version` 缺失或非整数 | 整份作废，`plugin` 为 `null` |
| `unsupported-version` | error | `version` 是整数但不是 `1` | 整份作废，`plugin` 为 `null` |
| `missing-field` | error | 必填字段缺失 | 丢弃该条目 |
| `invalid-field` | error | 类型/取值非法（含 `id` 不符合模式、空串、控制字符） | 丢弃该条目 |
| `duplicate-id` | error | `id` 与更早的条目重复 | 丢弃**后出现**的那条，保留先出现的 |
| `unknown-surface` | error | `actions` 的键不是第 3 节里的官方槽位 | 丢弃该桶 |
| `unknown-field` | warning | 出现了 v1 未定义的字段 | 忽略该字段，条目保留 |
| `too-many` | error | 数量超限（每 surface 2 / strip 1 / panels 4） | 只丢弃超出的部分 |
| `too-long` | error | 字符串超过码点上限 | **截断并保留**，作者必须自行修短 |

### 逐项校验，不整份作废

除 `invalid-manifest` 与 `unsupported-version` 外，一个坏条目只丢它自己：

```text
actions.conversation.composer = [ 坏 id, 好 id ]   -> 丢掉坏 id，保留好 id
panels[0].title 过长                              -> 截断到 16 码点，panel 仍在
actions["no.such.surface"]                        -> 只丢这个桶，其余 surface 全部保留
```

`state` 三态：`ok`（无 error）、`degraded`（解析成功但有条目被丢弃/截断）、
`unsupported-version`、`invalid-manifest`。

## 5. 宿主侧真实能力（0.1.0）

`@mca/dsh-slot` 是一个 **home-level Cordis 插件**，以 `profiles/web/node_modules/@mca/dsh-slot/`
的形式安装，由 `cordis.patch.yml` 的 insert 行按包名引入：

```yaml
- insert:
    - id: mca-dsh-slot
      name: '@mca/dsh-slot'
```

它**不使用** `dsh.bundle.patch` 字段：官方 loader 只对 `dsh.profile.bundles` 里列出的包才认
`dsh.bundle`；通过 overlay insert 行引入的包只需要 `name` 加上导出 `name`/`apply` 的模块。
多写一个 bundle 反而有被应用两次的风险。这一点与 `DshMobilePluginManifest` 的既有结论一致。

`apply(ctx, config)` 做的事，按实际代码顺序：

1. 扫描 `profiles/web/node_modules/`（含一层 `@scope`），读取每个 `package.json`；
   只处理带 `mcaDsh` 的包，用 `lib/manifest.mjs` 校验，聚合成一份 payload。
2. `ctx.inject(['webServer'], ...)`：**有就跑**。cordis 0.2.2 没有可选依赖语法，
   `ctx.inject(['webServer?'], ...)` 会去等一个名叫 `webServer?` 的服务、永不执行，
   所以这里必须写成不带 `?` 的形式。
3. `webServer.tapIndex(transform)` 注入两行到 index 页面：
   - `head` 里一段 `global` 行，挂 `__MCA_SLOT__`（解析结果）；
   - `body` 里一段经典脚本，立即执行并挂 `window.__mcaSlot`。
   两行都带 `data-mca-slot` 标记，**幂等**：第二次 transform 原样返回。
4. 若 `tapIndex` 不存在，退化为 `webCtx.on('webserver/index-inject', rows => ...)`，
   push `{ kind: 'global', name, value }` 与 `{ kind: 'script', placement: 'body', text }`
   两行 —— 仍然是同样的两段内容，不是另一套实现。

页面侧 `window.__mcaSlot` 的实际形状：

```js
{
  protocol: 'mca-dsh-slot/v1',
  installed: true,
  contributions: [ { id, surface, label } ],   // 最多 16 条
  packages: [ { name, state, issues } ],        // 每个声明了 mcaDsh 的包
  errors: [ { code, message } ],
  officialSlots: 'not-wired'                    // 诚实的占位标记
}
```

## 6. 已实现 / 未实现（v1 边界，逐项诚实）

下面按**包**分开写，因为同一个能力在两处状态不同，合并成一句话必然误导：

- `@mca/dsh-slot` —— 宿主侧插件：扫描 + 解析 + 在 index 页面发布只读注册表。
- `@mca/dsh-host-slot` —— 宿主侧协议层：跨包聚合、视图、限流、`invoke` 执行。
- （尚无）`@mca/dsh-client-slot` —— 浏览器侧 bundle：真正把贡献项挂进官方渲染树。

| 项目 | 状态 | 在哪 | 说明 |
| --- | --- | --- | --- |
| 挂进官方槽位渲染树 | **NOT_IMPLEMENTED** | 无 | 需要 `dsh.client` bundle 在客户端模块系统里执行（`ctx.slots.register` 在那里才存在）。目前没有任何包提供它。 |
| 调用官方 `renderSlot` / `renderSlotChain` | **NOT_IMPLEMENTED** | 无 | 它们是 renderer 内部 per-registration 的绑定，且 `@deepseek-ai/dsh-client-ui-slots` 并未作为独立包安装（代码已 bundle 进 `dsh-client-ui-renderer/lib/client.js`），宿主进程无从 import。 |
| effect 白名单 | **NOT_IMPLEMENTED** | 无 | 组件的 `hooks`/`keyedHooks` 校验属于官方槽位 registry，本侧没有自己的机制。 |
| **HTTP 路由表** | **IMPLEMENTED（数据面）** | `@mca/dsh-host-slot` | 提供 `composeContributions` + `viewOf`，即路由要返回的数据与形状；**不**注册路由本身。 |
| **流式通道** | **IMPLEMENTED（拉取模型）** | `@mca/dsh-host-slot` | 采用快照进、视图出，**没有** socket：调用方每次拿一份重算的表。 |
| **`invoke(id)` 执行 action** | **IMPLEMENTED** | `@mca/dsh-host-slot` | 身份 + 按 provider 限流（3 秒窗口）+ 错误隔离。状态值只有 `ok` / `unknown-action` / `throttled` / `degraded` / `not-implemented`，**没有**假装成功的分支。 |
| 配置项 | 无 | `@mca/dsh-slot` | `apply(ctx, config)` 的 config 一律忽略，非空时只记一条日志。 |

一句话：**页面上的贡献项仍未渲染**（缺 `@mca/dsh-client-slot`）；但**聚合、限流与 `invoke` 已在宿主侧落地并有测试覆盖**
（`packages/mca-dsh-host-slot/test/index.test.mjs`，16 例）。任何把 `state: ok` 当成"已在界面上生效"的解读依然是错的 ——
`state: ok` 只表示**声明合法**。

> 关于 `@mca/dsh-host-slot` 的流式：它不是"没做传输层"，而是**故意不做**。表由调用方按需重算，宿主不缓存、
> 不推送、不持连接，这样过期数据不会存在，也不需要为多页面同步发愁。若将来确实需要推送，那是新增能力，
> 不是补完旧缺口。

## 7. 作者须知与自检

- 声明必须写在 `package.json`，不要写在 README、不要写在 `dsh` 字段里 —— 宿主只读 `mcaDsh`。
- 改完清单先跑一次解析，确认 `state` 是 `ok` 而不是 `degraded`：

```js
import { parseManifest } from '@mca/dsh-slot/lib/manifest.mjs'
const result = parseManifest(JSON.parse(readFileSync('package.json', 'utf8')))
console.log(result.state, result.issues)
```

- `degraded` 是"还能用但要修"，不是"通过"。所有 `severity: 'error'` 的 issue 都要清零。
- 不要依赖布尔类名、哈希类名或官方内部模块路径：它们逐版本变化。本协议只用
  `data-mca-slot` 这类自有属性和公开字段。
- `label` 是用户可见文本，按界面语言写；不要在 `id` 里塞用户可见内容。

## 8. 文件

```text
third_party/mca-dsh/
  packages/mca-dsh-slot/
    package.json        # name/version/type/main/exports/license，无 dsh.bundle
    index.mjs           # home-level Cordis 插件：扫描 + index 注入
    lib/manifest.mjs    # 零依赖纯函数：parseManifest()
    test/
      manifest.test.mjs          # 解析器契约
      index.test.mjs             # 宿主插件行为
      surfaces-payload.test.mjs  # 从 payload.zip 重推词汇表，缺项即失败
  sdk/plugin-kit/
    README.md           # 本文件
    check.mjs           # 自检 CLI：parseManifest 之上的发现 / 报告 / 退出码
    test/
      check.test.mjs    # 四个退出码 0/1/2/3 + README 计数一致性
```

`lib/manifest.mjs` 不 import 任何东西，可以被单测直接 `import`；`index.mjs` 只 import
`node:fs` / `node:path` / `node:url` 与 `./lib/manifest.mjs`。`check.mjs` 只 import
`node:fs` / `node:path` / `node:url` 与同一个 `lib/manifest.mjs` —— **它不重复实现任何规则**。

## 9. 自检 CLI

```bash
# 检查一个包（目录或 package.json 均可）
node third_party/mca-dsh/sdk/plugin-kit/check.mjs third_party/mca-dsh/packages/mca-dsh-slot

# 检查插件区里全部包
node third_party/mca-dsh/sdk/plugin-kit/check.mjs --all
```

退出码（脚本可直接用它当门禁）：

| 码 | 含义 |
| --- | --- |
| `0` | 全部 `ok` |
| `1` | 至少一条 `severity: error` |
| `2` | 仅告警（`degraded`，能用但要修） |
| `3` | 用法错误，或文件读不到 / 不是合法 JSON |

两种模式的区别是**意图**：

- `--all` 是发现模式 —— **没有 `mcaDsh` 的包记为 `SKIP`**，不算失败。宿主插件本身
  （`@mca/dsh-slot`）就不声明槽位，按 §5 它做的是扫描别人。
- 显式路径是你主动问"这个包合法吗" —— 此时缺 `mcaDsh` 是**真错误**（退出 1）。
