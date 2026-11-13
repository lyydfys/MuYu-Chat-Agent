# MCA ⇄ DSH 完美对标 — 交接清单

生成于 2026-11-14，第 23 轮末尾。目标是让下一轮**不必重新推导**，直接从这里继续。

## 一、已完成且有真机证据（11 项）

| 项 | 关键证据 |
| --- | --- |
| M01 软键盘适配 | `--mca-kb-height` 0→346/351px，visualViewport 857→506，`mInputShown=true` |
| M02 终端键盘保持 | `echo mca-m02-ok` 回显后焦点仍在 `.xterm-helper-textarea`，`--mca-kb-height` 保持 346px |
| M03 Enter 语义 | Enter 换行不发送；Ctrl+Enter 清空并创建回合 |
| M04 / M11 布局与侧栏 | 官方 layout 常量核对（`SIDEBAR_AUTO_COLLAPSE=1024`、narrow、centeredSidebar） |
| M05 steering 三态 | 三个按钮由我们的 `@mca/dsh-client-composer` 渲染，`aria-pressed` 随点击切换 |
| M07 审批 | 官方 `dsh-client-ui-approval`（once/session/always） |
| M10 分享入口 | 点击 dock 生成规范卡片，含真实对话 |
| M10b 分享加密 | `?mca-card=<密文>#mca-key=<密钥>`，无明文泄漏；互通性由官方 `decryptCard` 反解验证 |
| M12 字号/主题 | 字号 14→15 生效；外观 浅色→深色（`rgb(255,255,255)`→`rgb(21,21,23)`，`colorScheme` light→dark） |
| M12b 壁纸 | 设置面板内「壁纸：无壁纸」→ 点击→「壁纸：极光」，图层出现并持久化 |

## 二、未完成（3 项）

### M06 工作步骤折叠 — `PLANNED`
- 设置值已确认：`工作步骤收起时机=回答结束后`、`收起后显示的回复=全部回复`
- **两次观测均未取得行为证据**：会话 DOM 里没有折叠控件；最接近的只有一个 36px `stepper`
- 观测协议（下轮按此做）：新会话 → 发起必然多次工具调用的任务 → 回合结束后断言**步骤容器高度**或**是否存在展开/收起按钮**，不要用「文本里有没有某个词」判断

### M08 设备操作分级确认 — `NOT_STARTED`（地基已就位）
- ✅ 已完成：`core/dsh-a11y/.../policy/DeviceOperationRisk.kt` 三级分级器 + 7 个单测，模块 89 tests / 0 failures
- ⬜ 待做：把 `HighImpact` 接到能力桥调用路径，经官方 permission 服务请求审批
- ⬜ 待验：真机上 L3 操作时**官方审批对话框出现**且可允许/拒绝
- ⚠️ 铁律：分级只决定「几步确认」，绝不决定「是否允许」（不得以包名/设备拒绝）

### M09 原生槽位宿主 — `NOT_STARTED`
- 官方 0 命中，需新建
- 建议先做最小可用通道：注册 → 渲染 → 回传，不做全套

## 三、本轮之前的重大修复（都已提交、有真机证据）

这些不是"对标项"，但都是让产品真正可用的前提：

1. **工具包没装到 profile** → 模型看不到 39 个工具（`cbd74b7e`）
2. **`output.render` 缺失** → 每次调用报 `userRender is not a function`（`282b8b5d`）
3. **允许字段表正则失效** → 39 个工具全部只返回 `{ok}`，字段全丢（`660f6350`）
4. **`payload/bin` 是占位文件** → shell 完全起不来，`spawn bash EACCES`（`41543ed5`）
5. **compaction 预留不可配** → 128k/64k 模型直接不可选，控制台发不出对话（`e8d07db1`）

## 四、方法论（踩过的坑，别重犯）

- **坐标派发的指针事件打不动这些控件**，必须 `element.click()`；两种都测过，结论明确
- **同名按钮有两个**（侧边栏开关、`更多`），去重会选到隐藏的那个 → 坐标全错
- **界面显示「已完成」不等于做完**：必须核对副作用（文件、进程、日志）。曾出现「回合完成但文件不存在」
- **改动会被生成器覆盖**：断言要改进模板（`_shared/runtime/*.template.mjs.txt`），不能只改生成物
- **多帧 zstd**：会话记录 `session.v4.jsonl.zstd` 需逐帧解压
- **先证明官方没有，再动手写**：M02/M05/M06/M12 都曾被误判为「缺失」，实际是没找到入口

## 五、当前构建身份

- 载荷：`49fed1da…`（70,317 entries），四处置位一致
- 门禁：JS 41 suites / 343 assertions / 0 failures；Kotlin 605 tests / 0 failures；契约 39 tools / 20 checks / 0 problems
- 设备：`f9d98aa3`（Xiaomi 2304FPN6DC，1440×3200，Android 16）
- 注意：`force-stop` 会清空无障碍服务设置，需重新 `settings put secure enabled_accessibility_services …`
