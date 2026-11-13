# A2 真机验证发现：4/5 个工具族的参数形状被 DSH 拒绝

## 结果（设备实测，非推断）

在设备上用**载荷自带的 Node**、对**载荷里真实的 `@mca` 包**做契约反射：

```
FAMILY dsh-tool-browser  tools=10   PASS   browser_caps/click/find/nav/open/read/scroll/snapshot/tabs/type
FAMILY dsh-tool-a11y     FAILED     Expected property name or '}' in JSON at position 10 (line 2 column 9)
FAMILY dsh-tool-android  FAILED     unsupported JSON schema: parameters.type must be a value schema object
FAMILY dsh-tool-shizuku  FAILED     同上
FAMILY dsh-tool-vscreen  FAILED     同上
TOTAL tools=10 families=5
```

## 根因

```js
// browser（被接受）
parameters: {}

// android / shizuku / vscreen（被拒绝）
parameters: {"type":"object","properties":{"days":{"type":"number", ...}}}
```

DSH 的 `defineTool` 要求 `parameters` 是**参数名 → 值 schema 的直接映射**。我按标准 JSON-Schema
包装成 `{type:'object', properties:{…}}`，校验器于是读到 `parameters.type === "object"`（字符串），
报 “parameters.type must be a value schema object”。

`a11y` 是另一类错误：它内嵌的 schema 文本有 JSON 语法错误（第 2 行第 9 列）。

## 为什么 121 个断言没抓到

我的测试在**自己的 stub** 里捕获 `defineTool` 参数，再与**自己的**契约 JSON 比对 —— 两侧同源，
所以永远一致。**真正的 `ctx.tools.register` 有单独的 schema 校验器，测试从未让它跑过。**

这是本轮最该记住的教训：**「断言与我自己的契约一致」不等于「被宿主接受」**。真机验证的价值正在于此。

## 修复方案（明确、有限）

1. 生成器把 `parameters` 从 `{type:'object',properties:{…}}` 改写为直接映射 `{…}`（对齐 browser）。
2. 修 a11y 内嵌 schema 的 JSON 语法错误。
3. 每个包加一条**用 DSH 真实值 schema 规则校验**的断言（把宿主的校验器逻辑抄成本地纯函数，
   而非依赖自己的 stub）。
4. 重新生成 → 重 pin → 重建载荷 → 重建 APK → 重跑设备探测，目标是 5 families / 39 tools。

## 本轮其它已完成的验证（PASS）

- 载荷四处 pin 一致：`289,451,484 B / 79e120b4 / 70,317 entries`（payload-lock、资产 MANIFEST、
  payload-sources、record-audit）
- `build-payload.py --check`：**CHECK OK**（330 个 npm 包版本匹配，34 项已知差异复核）
- Kotlin：**81 suites / 605 tests / 0 failures / 4 skipped**
- JS：**40 suites / 334 assertions / 0 failures**
- `check --all`：**ok**（10 manifest / 92 surface）
- 设备启动链路：`NODE_PROCESS_ALIVE → PORT_LISTENING → HTTP_AUTHENTICATED → PLUGINS_LOADED →
  FIRST_FRAME_RENDERED`，epoch=62，载荷 `79e120b4d1bc`，前端 `readyState=complete`，激活失败 0
- 设备载荷：参考工具包 **0** 个、`@mca` 包 **5** 个；overlay **5 条 `mca-tool-*`、0 条参考行**

## 结论

**载荷脱钩（判据 4）与非参考包供应链（判据 1–3 的构建面）已验证 PASS。**
**判据 5（工具可见且可调用）为 FAIL** —— 5 个族中只有 browser 真正注册成功。
下一轮从上面的修复方案第 1 步开始。
