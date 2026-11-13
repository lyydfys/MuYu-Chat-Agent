# MCA DSH 插件示例

这四个例子是「**最小可跑声明**」：每个只做一件事，并且全部能被 `sdk/plugin-kit` 的 `check` 自检通过。

它们的用途不是好看，而是**把 README 里的字段表变成可验证的样本**：作者复制一个最接近自己需求的例子，
改 `id` 和文案，跑自检，就知道自己有没有越界。

```bash
node third_party/mca-dsh/sdk/plugin-kit/check.mjs --all
```

## 四个例子分别覆盖什么

| 目录 | 覆盖字段 | 对应体验清单 | 关键约束 |
| --- | --- | --- | --- |
| `usage-capsule/` | `actions` + `label` + `labelLong` | **#9 胶囊**（`conversation.composer.bar`） | 每个 surface 最多 2 条；`label` ≤ 10 码点 |
| `message-actions/` | `actions` 两条 | **#9 消息菜单**（`conversation.chat.assistant-actions`） | 同上；两条正好用满预算 |
| `status-strip/` | `strip` | **#9 状态条** | 最多 **1** 条；`text` ≤ 24 码点 |
| `session-panel/` | `panels` | **#9 面板** | 最多 **4** 条；`title` ≤ 16 码点 |

四个加起来覆盖了 v1 清单的全部四种贡献类型，没有一个例子用到清单外的字段。

## 为什么这些 surface 名字是对的

`conversation.composer.bar`、`conversation.chat.assistant-actions` 等不是编出来的：它们来自载荷
`0.2.2-rc.1` 里官方客户端产物实际传给 `ctx.slots.register({ name })` 的值。完整 92 个可用名字见
`../sdk/plugin-kit/README.md` 第 3 节，`SURFACES` 常量是这些名字的唯一来源，并由
`packages/mca-dsh-slot/test/surfaces-payload.test.mjs` 在每次测试运行时从 `payload.zip` 重新推导校验。

写一个清单外的名字不会“自动出现”，它会得到 `unknown-surface` 并且**整桶被丢弃**。

## 边界：这些例子现在不会渲染任何东西

`@mca/dsh-slot` 0.1.0 是宿主侧插件，它做的是**扫描并解析**这些 `mcaDsh` 声明，把结果发布到页面上的一个
只读注册表。它**不**负责把贡献项挂进官方 UI 渲染树——那需要 `dsh.client` bundle 在客户端模块系统里执行，
而 0.1.0 不提供这种 bundle（见 `../sdk/plugin-kit/README.md` 第 6 节）。

所以：**示例能通过自检，说明声明合法；不说明界面上已经生效。** 把 `state: ok` 读成“已渲染”是错的。

## 加一个新例子时

1. 只用 `../sdk/plugin-kit/README.md` 第 3 节列出的 surface 名；
2. `id` 必须匹配 `^[A-Za-z0-9][A-Za-z0-9_.-]{0,39}$`，且在整个清单内唯一（跨 `actions`/`strip`/`panels`）；
3. `label` / `text` / `title` 都是**用户可见文本**，按界面语言写；
4. 跑 `check.mjs --all`，`exit 0` 才算完成；有告警（`exit 2`）也要修，不是“能用就行”。
