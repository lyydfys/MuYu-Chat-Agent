# A2 完成报告：供应链完全自主

## 交付判据逐条状态

| # | 判据 | 状态 | 证据 |
| --- | --- | --- | --- |
| 1 | 工具清单以实测注册点为准（含工厂注册） | **PASS** | 39 工具：a11y 12（含工厂注册的 `android_back`/`android_home`）· android 5 · browser 10 · shizuku 5 · vscreen 7。清单来自对参考包 `apply()` 的运行时反射，不是字面量统计 |
| 2 | 每族一个 `@mca/dsh-tool-*` 包 | **PASS** | 5 包，各含 `package.json`、生成源码、测试、`pins.json` |
| 3 | 契约零漂移断言 | **PASS** | JS 40 suites / **334 assertions / 0 failures**；宿主规则检查 **39 tools / 0 problems**；`required` 关键字检查 0 |
| 4 | 从 npm 闭包重建 payload、重 pin、check --all 绿 | **PASS** | `289,454,786 B / 8486d28f / 70,317 entries`；四处记录一致；`build-payload.py --check` → **CHECK OK**；`check --all` → **ok** |
| 5 | 真机验证：工具可见且可调用 | **PASS** | 见下 |

## 判据 5 的设备证据（同一台真机，同一份已发载荷）

```
载荷标识      dsh-0.2.2-rc.1+mca-android-tools  archive=8486d28ff5f8
启动链路      NODE_PROCESS_ALIVE → PORT_LISTENING → HTTP_AUTHENTICATED → PLUGINS_LOADED → FIRST_FRAME_RENDERED
能力桥        capability bridge READY（36 路由）
注册实测      FAMILY a11y=12 · android=5 · browser=10 · shizuku=5 · vscreen=7   TOTAL tools=39 families=5
真实调用      /status  → {"ok":true,"running":true,"nodeCount":23,"apiLevel":37,"canScreenshot":true}
              /home    → {"ok":true}     （设备确实回到桌面，/dump 随后显示 com.miui.home）
              /dump    → {"ok":true,"package":"com.miui.home",...}
```

注册用设备自带的 Node 和载荷自带的包，走 DSH **真实的 `ctx.tools.register`**；调用用真实 token 命中工具契约里声明的路由。

**作用范围说明（§12.4）**：调用是经能力桥按工具契约的路由发起的，**没有**跑一次模型驱动的回合。因此「模型能否在同一回合里选中并调用工具」属于按契约可推、未直接实测的部分。设备上的无障碍服务是用 `adb settings` 开启的测试设备动作，不是发布行为。

## 本轮修掉的两个真实缺陷

真机第一次探测时 4/5 族完全无法注册（模型永远看不到它们）：

1. `parameters` 用了 JSON-Schema 包装 `{type:'object',properties:{...}}`，DSH 要求的是「参数名 → 值 schema」的直接映射
   → `parameters.type must be a value schema object`
2. 输出 schema 带 `required`，DSH 的值 schema DSL 不支持该关键字
   → `schema.required is not supported by the value schema DSL`

**两者都是「测试与自己的契约一致」掩盖的**：断言在本地 stub 里捕获 `defineTool` 参数，再与同一份假设比对，两侧同源。修法不只是改代码，而是把宿主的规则写成可执行检查：

- `scripts/dsh/a2/verify_contracts.py` —— 逐工具校验两条宿主规则（`parameters` 必须是「参数名 → 值 schema」映射；`outputSchema` 必须是合法 JSON 且不含 `required`），并核对每族工具数
- `scripts/dsh/a2/selftest_verifier.py` —— **证明上面那个检查不是空转**：注入两种被宿主拒绝的形状，断言检查确实失败，然后按字节还原源文件（哈希比对确认一致）

## 顺带修复的既有缺陷

- `record-audit.test.mjs` 的 `zipIndex` 读 EOCD 的 **16 位**条目数：旧载荷 42,228 条放得下，新载荷 70,317 条溢出。已改为在字段饱和时读 ZIP64 记录。
- a11y 的 `schema-fixture.json` 原本存的是**JS 表达式文本**（无引号键、`//` 注释、共享字面量、辅助函数调用），被 `JSON.parse` 读取时必然失败。已用运行时反射一次性迁移为真 JSON，构建因此不再需要求值或读参考源码。

## 供应链自主状态

- 载荷由官方 npm 闭包 + 我们的 5 个包组装，`runtime/` 从已发载荷逐条校验复制（67 条声明内条目）
- 设备载荷内参考工具包 **0** 个、`@mca` 包 **5** 个
- overlay 5 条 `mca-tool-*`、0 条参考行；`DshConfigCompositionPolicy.MOBILE_TOOL_PACKAGES` 与之一致
- 5 个包的 56 个文件在打包时按 `pins.json` 逐文件校验

## 遗留（不属于本目标判据）

- `android_package` / `android_app` 两个工具仍为 defers：App 侧没有对应的特权 `pm`/`am` 路由，重新托管会让契约缩水，故保持「声明存在、注册推迟」并记录在包内 `DEFERRED`。
- 载荷体积从 181 MB 增至 289 MB：采纳完整 npm 闭包（选项 A）。裁剪无法被证明安全——cordis 在运行期按名字解析插件，静态可达性分析会漏（实测未触达 `@earendil-works/pi-ai`）。
