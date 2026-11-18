# 内置特权通道（Embedded Privileged Channel）

> 目标：**不安装 Shizuku 也能让 Agent 拿到 shell 身份**，从而建虚拟屏、注入输入、截图取帧。
> 本文写清楚它是什么、边界在哪、怎么启动、失败怎么恢复。

## 1. 为什么需要它

`device.virtual_screen` 与虚拟屏上的输入注入需要 **shell(uid 2000)** 身份：

- `DisplayManager.createVirtualDisplay` 的隐藏重载只有 shell 能建出「可承载任务」的屏；
- `input -d <displayId>` 的 `-d` 参数只有 shell 能带。

Shizuku 能提供这个身份，但要用户**再装一个应用**。内置通道把服务端打进 APK，用户只需执行一次启动命令。

### 硬边界（不可绕过）

Android 不允许普通应用自行获得 shell 身份。**第一次启动必须由 ADB 触发**（PC 或已配对的无线调试）。
本通道能消除的是「第二个应用」，不能消除「一次 adb」。

## 2. 组成

```
App(:app)                          shell 进程
┌────────────────────────┐        ┌──────────────────────────┐
│ EmbeddedPrivilegeController     │ app_process + mca-priv.jar│
│  ├ PrivServerStaging   │  TCP   │  com…priv.PrivServer      │
│  ├ SocketPrivTransport ├───────►│   ├ AUTH(token→proof)     │
│  └ PrivProtocol        │127.0.0.1│   ├ EXEC  argv 白名单      │
│ EmbeddedVirtualScreenPort       │   └ VCREATE/VSTART/…      │
│ PrivVirtualScreenRouter ──┬─► 内置通道                    │
│                           └─► Shizuku（后备）             │
└────────────────────────┘        └──────────────────────────┘
```

| 文件 | 职责 |
| --- | --- |
| `priv-server/src/PrivServer.java` | 服务端：握手、argv 白名单执行、虚拟屏会话表、帧缓存 |
| `app/src/main/java/com/muyuchat/mca/priv/PrivProtocol.kt` | 线协议编解码（纯函数） |
| `…/PrivServerStaging.kt` | 落盘：jar / token / proof / start.sh |
| `…/EmbeddedPrivChannel.kt` | socket 传输 + 状态机 + 结果映射 |
| `…/EmbeddedPrivilegeController.kt` | 生命周期、懒连接、重连一次、串行化 |
| `…/EmbeddedPrivShellTransport.kt` + `SimpleShellCommandParser.kt` | 「命令字符串 → argv」窄通道 |
| `…/EmbeddedVirtualScreenPort.kt` | 虚拟屏端口的内置通道实现 |
| `…/PrivVirtualScreenRouter.kt` | 内置通道优先、Shizuku 后备 |
| `…/McaPrivilegedChannelAccess.kt` | Android 入口（asset、外部目录、单例） |
| `…/PrivChannelHints.kt` + `PrivChannelGuideCard` | 状态 → 动作，以及引导卡 |
| `app/build.gradle.kts` 的 `buildPrivServerJar` | javac → d8 → `assets/priv/mca-priv.jar` |

## 3. 启动（用户视角）

App 启动时把四个文件写进外部私有目录（`/sdcard/Android/data/<pkg>/files/priv/`），
「Agent 配置」页的引导卡给出一条可复制的命令：

```sh
adb shell sh /sdcard/Android/data/<pkg>/files/priv/start.sh
```

脚本用 `nohup … &` 常驻（用 `exec` 会随 adb 会话断开而死）。重复执行是安全的：旧进程还在时新进程因端口占用直接退出。

**设备重启后需要再执行一次**（进程不随开机自启）。

## 4. 协议

文本行协议，UTF-8，请求/响应各一行。

| 命令 | 响应 |
| --- | --- |
| `AUTH <token>` | `OK <proof>`（**必须校验 proof**，见 §5） |
| `PING` | `OK pong` |
| `EXEC <base64(["input","-d","3","tap","1","2"])>` | `OK <base64({"code":0,"stdout":"…","stderr":"…","truncated":false})>` |
| `VCREATE <w> <h> <dpi>` | `OK <displayId>` |
| `VSTART <id> <pkg 或 pkg/component>` | `OK <exitCode> <pkg>`（裸包名自动解析 launcher 组件） |
| `VFRAME <id> [quality]` | `OK <base64 jpeg>`（无新帧时回退上一帧） |
| `VDESTROY <id>` | `OK destroyed <id>` |

## 5. 安全模型

| 措施 | 说明 |
| --- | --- |
| 只绑回环 | `127.0.0.1`，外部不可达 |
| 双向密钥 | `token`（客户端→服务端）+ `proof`（服务端→客户端），都在 `Android/data/<pkg>` 下，只有本 App 与 shell 可读；常量时间比较 |
| 为什么需要 proof | 本机任何应用都能**抢先绑住**回环端口；只验 token 的话，我们的 token 会先被它拿走 |
| argv 白名单 | `input/screencap/am/cmd/dumpsys/getprop/id/echo/settings/wm`；参数里的控制字符一律拒绝 |
| 禁 shell 元字符 | 上层的命令字符串由 `SimpleShellCommandParser` 拆 argv，遇到 `\| & ; < > $ \` ( ) { } * ? ~` 直接失败，**不会**退化成 `sh -c` |
| 输出上限 | 单流 1 MiB，超了截断并杀子进程 |
| 串行化 | 控制器公开方法 `@Synchronized`：任一时刻只可能有一条活跃连接 |

## 6. 失效与恢复

| 现象 | 处理 |
| --- | --- |
| 服务端被系统回收 | 下次调用探活失败 → 自动重连一次；仍失败则报 `channel-not-running` |
| 设备重启 | 重新执行一次启动命令 |
| 用户删了 `priv/` 目录 | App 启动时会重新落盘；token/proof 保持稳定（文件存在即复用） |
| 端口被抢占 | 客户端校验 proof 失败 → 视为不可用，不会把假响应当真 |

## 7. 真机证据

见 `docs/verification/FINAL_DELIVERY_2026-11-13-v2.md`：

| 节 | 内容 |
| --- | --- |
| CV | 可行性探测 + 服务端 8/8 |
| CW–DB | 构建集成、客户端协议、控制器、面板接入、命令通道 |
| DE | 不装 Shizuku 建虚拟屏并抓到帧（含帧图） |
| DF–DJ | 虚拟屏服务端落地、App 侧端口、会话并发与帧缓存 13/13 |
| DK | 双向握手 4/4 |
| DL | 「一条命令」全链路 7/7（含帧图） |
| DQ | 鲁棒性压测 12/12 + 输出上限 |
| DR | 并发安全 |

## 8. 已知限制

1. 首次启动必须 adb（Android 权限模型决定）；
2. 重启后需重新执行；
3. 虚拟屏的**建屏**在内置通道里，但 `device.screen`（无障碍读屏）仍取决于用户是否开启无障碍服务 —— 两者互不替代。

## 本提交的范围（2026-11-19）

**已包含**：服务端（priv-server）、客户端协议与落盘、连接/重连/超时、命令通道、
引导卡与文案、构建期打包、启动时落盘，以及 `core/agent-runtime` 的四处提示/校验修复。

**未包含（仍在工作区、尚未提交）**：虚拟屏工具栈本身 ——
`AgentVirtualScreenPort` / `AndroidAgentVirtualScreenPort` / `AgentVirtualScreenTool` /
`AgentVirtualScreenArgumentNormalizer` / `ShellAgentVirtualScreenPort`（含 `ShellDisplayGateway`）、
以及 `priv/EmbeddedVirtualScreenPort.kt`、`priv/PrivVirtualScreenRouter.kt` 和
`AgentHostAssembly` 里的接线。原因是它们引用的大批文件都还没有进入仓库基线，
单独提交会让仓库在干净检出下编译失败。等虚拟屏工具栈整体落地后，这两层再接上。

