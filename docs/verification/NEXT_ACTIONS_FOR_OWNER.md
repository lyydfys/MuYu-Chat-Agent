# 你需要做的事（2026-11-13 · Round 281 重写）

> MCA `enterprise-refactor`
>
> **这份文档在 R232 写过一版，已严重过时**（那时云端尚未验证、基线是 7535）。
> 本次按实测重写。上一版最有价值的部分（无障碍服务的三个坑、Shizuku 的对比）保留。

---

## 前提：当前基线（实测）

| 项 | 值 |
| --- | --- |
| 测试 | **7615 用例，0 失败**（`app` 5846 / `core:agent-runtime` 531 / `core:agent-contract` 43 / `feature:chat` 736 / `feature:agent-workspace` 377 / `core:dsh-a11y` 82） |
| 架构门禁 | 仅既有 Rule 4（`AgentPromptedLoopCoordinator` 833>800，EX-002 已登记；**本会话未改该文件**） |
| i18n | 中英成对且无中文残留 |
| 真机 | `98a37aa7`（Snapdragon 8 Elite / 15 GB / 62–69 GB 可用） |

---

## ✅ 已完成（不用你做了）

### 云端推理已配好并跑通

`deepseek-v4.1-flash`（OpenAI-compatible，`https://mac-api.xyz`）已接入。
修复后的实测结果：

| 时间窗 | run 数 | 结果 |
| --- | --- | --- |
| 修复前（03:16–15:22） | 18 | 3 SUCCEEDED，**0 次工具调用** |
| **修复后（16:03–19:16）** | **4** | **4/4 SUCCEEDED，全部真实执行工具** |

全库健康：`tool.started` 8 / `tool.result` 8（**差 0**）、工具结果 **8/8 SUCCEEDED**、
**0 个滞留 RUNNING**、修复后 **0 条 `protocol.error`**。

---

## 🔴 动作 1（必做，2 分钟）：开启无障碍服务

**为什么需要**：Agent 的读屏 / 点击 / 输入能力（`device.screen` 等）全部依赖它。
这是**唯一还没端到端跑通**的一环 —— 不是代码没写，是服务没开。

**准确路径**：

```
设置 → 无障碍 → 已下载的应用 → 「DeepSeek Harness 屏幕助手」 → 打开开关
```

**四个坑（都踩过）**：

| 坑 | 正确做法 |
| --- | --- |
| 找 "MCA 无障碍服务" | **找不到**。只声明一个服务，显示名是「**DeepSeek Harness 屏幕助手**」 |
| 点开关没反应 | **点整行空白处**（开关左侧），不要点开关本身 |
| 风险确认里「确定」是灰的 | 两个复选框用**键盘**（`KEYCODE_DPAD_CENTER`），`input tap` 点不动 |
| 每次装新包后又失效 | Android 正常行为（包被替换 → 授权失效）。**装包后需重开一次** |

**验证**：

```bash
adb shell dumpsys accessibility | grep "Enabled services"
# → Enabled services:{{com.muyuchat.mca/…DshA11yService}}
```

---

## 🔴 动作 2（必做，1 分钟）：确认设备网络通

**这是本次排查花时间最多的一件事**，务必先确认。

**症状**：`Wi-Fi` 显示 `CONNECTED · VALIDATED · INTERNET`，但 Agent 全部失败。

**实际原因**：整机出网被阻断（不是 DNS 配置问题）：

```bash
adb shell ping -c 1 -W 3 8.8.8.8        # 修复前 100% packet loss
adb shell curl -s -o /dev/null -w '%{http_code}' -m 10 https://www.baidu.com   # 修复前 000
```

**修复**（无需 root）：

```bash
adb shell svc wifi disable
sleep 4
adb shell svc wifi enable
sleep 15
adb shell ping -c 1 -W 3 8.8.8.8        # 应变 0% loss
```

**同时请顺便确认云端 Base URL 填的是 `https://mac-api.xyz/v1`（**必须带 `/v1`**）。**

> 为什么强调：填成 `https://mac-api.xyz` 时，请求会落到 `https://mac-api.xyz/chat/completions`，
> 那个路径返回的是 **`text/html`**（一个普通网页），不是事件流。表现是"模型不断返回格式错误"，
> 极易被误判成模型能力问题。现在代码已会自动补 `/v1`，但仍建议直接填对。

---

## 🟡 动作 3（可选，15 分钟）：装 Shizuku 以启用后台虚拟屏

**为什么需要**：虚拟屏的 8 个动作代码完整，但需要**特权通道**（root 或 Shizuku）。

**当前实测**：`uid=2000(shell)`、无 `su`、无 Magisk/KernelSU、未装 Shizuku —— 两条通道都不可用。

| | Shizuku | root |
| --- | --- | --- |
| 需要刷机 | ❌ | ✅ |
| 需要解锁 BL | ❌ | 通常需要 |
| 步骤 | 装 App → adb 授权一次 | 刷 Magisk / KernelSU |

**注意**：这是**后台**隐形屏。前台读屏（动作 1）不需要 Shizuku。

---

## 📋 需要你决定的两件事

### 1. 历史脏数据修复（低优先级）

早期有一批 run 的 `createdAt` 用的是**单调时钟**（开机毫秒），显示层已拦截，
新写入全部正确。修复 SQL 已备在 `DEFECT_AGENT_RUN_CREATED_AT_REPAIR_PLAN_2026-11-13.md`，**未执行**。

> ⚠️ 顺带提醒：这类单调时钟值在库里看起来像 `1970-01-xx`。
> **排查时不要按时间排序判断先后**，应按 `runId` 关联——本次就因此差点得出错误结论。

### 2. 视觉通道（让 Agent 能"看"截图）—— **云端已完成，无需你再做什么**

真机双向对照（2026-11-14）：

| 系统主题 | 背景实测 | Agent 回答 |
| --- | --- | --- |
| 浅色 | `R246 G247 B249` | **light** |
| 深色 | `R18 G18 B18` | **Dark（深色）…近黑色背景、深灰面板、浅色文字，仅有蓝色气泡/按钮等强调色。** |

**实现路线与最初设想不同**：没有走 `AgentArtifact`，而是"工具输出内联图 →
模型请求附件"（`AgentToolOutputImageExtraction.kt`），因此少了 artifact 往返，
后续要换成引用形态也不影响调用方。

一共修掉四个缺陷，每个单独存在都会造成"图发了但模型看不见"：

| # | 缺陷 |
| --- | --- |
| 1 | 内联图片上限 8 KB，而默认编码是十万字符量级 → 真实截图永远被丢弃 |
| 2 | 工具输出的 base64 从未转成 `ChatImageAttachment`（`attachments` 无写入方） |
| 3 | Agent 云端 wire 写死 `multimodal = false` |
| 4 | 消息对象带 `id`/`created_at` 时网关会丢图片部件（二分实测） |

**还剩的只有本地视觉**（MNN 适配器里没有图片代码）——那需要本地视觉模型，不是代码缺口。
所以你不需要为云端视觉再做任何配置。

---

## 附：本轮新增的可用入口

Agent 的「Agent 总结」卡片头部现在有三个入口：

```
🔧 Agent 总结  run-xxxxx                          查看轨迹  朗读回答
```

- **查看轨迹**：展开步骤时间线 + 成本行（token / 耗时 / 往返次数）
- **朗读回答**：用系统 TTS 朗读这条回答（Markdown 已剥离）

> **朗读在本机不发声**：`com.xiaomi.mibrain.speech` 这个引擎对第三方应用初始化返回 `-1`。
> 代码路径已用日志验证正确（`MCA-TTS` 打出 `chars=302`），换一台有可用 TTS 引擎的设备即可。

---

## 一页速查

| 优先级 | 动作 | 时间 | 验证方式 |
| --- | --- | --- | --- |
| 🔴 1 | 开无障碍服务 | 2 分钟 | `dumpsys accessibility \| grep "Enabled services"` |
| 🔴 2 | 确认设备出网 + Base URL 带 `/v1` | 1 分钟 | `ping 8.8.8.8` 应 0% loss；Agent 轨迹应出现工具调用行 |
| 🟡 3 | 装 Shizuku（可选） | 15 分钟 | `DshEnvironmentProbe` 的 `shizukuShell = GRANTED` |
| ✅ 4 | 视觉通道 | — | **云端已完成**（真机双向验证）；本地视觉需本地视觉模型 |

---

## 排查时最有用的三条经验（血换来的）

1. **读数据库必须连 WAL 一起拉**
   `run-as cat databases/mca.db` **不含** `-wal`，运行中的写入都在 WAL 里。
   只看主文件会看到"落后的快照"，从而把一切正常误判为"卡住"。
   正确做法：先 `am force-stop`（会 checkpoint），或把 `mca.db` + `mca.db-wal` 一起拉。

2. **`uiautomator dump` 会漏掉视觉上存在的东西**
   验证 UI 用 `adb shell screencap -p` 后看图，比 XML 可靠得多。
   本次两个关键发现（Agent 总结卡片没有操作行、轨迹真实样式）都是靠截图拿到的。

3. **静默的 `catch (IOException)` 会把网络故障伪装成协议故障**
   网络层的 `UnknownHostException` 曾被两处 `catch` 吞成"流没有终态"，
   于是整整一段时间都在错误的方向上排查。现在两处都会打印异常类型。
