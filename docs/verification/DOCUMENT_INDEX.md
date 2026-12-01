# 文档索引（先读这个）

> 2026-11-14 · 三项差距 + 四项缺陷 + 体验层十轮全部闭环 · MCA `enterprise-refactor`
>
> 证据文档有过多次演进，文件之间容易混淆。**按用途选一份，不要全部读。**

## 我要做什么 → 读哪份

| 你的目的 | 读这份 | 大小 |
| --- | --- | --- |
| **我要动手做点什么**（启无障碍 / 导模型 / 装 Shizuku） | [`NEXT_ACTIONS_FOR_OWNER.md`](NEXT_ACTIONS_FOR_OWNER.md) | 7 KB |
| **Agent 有哪些能力、证据在哪、和 Mika 差什么** | [`CAPABILITY_EVIDENCE_TABLE.md`](CAPABILITY_EVIDENCE_TABLE.md) | 62 KB |
| **目标完成了多少、什么已验证/未验证/判定不做** | [`FINAL_DELIVERY_2026-11-13-v2.md`](FINAL_DELIVERY_2026-11-13-v2.md) | 43 KB |
| **要看某一轮的完整推理与真机 dump 原文** | [`DELIVERY_AGENT_IN_CHAT_2026-11-13.md`](DELIVERY_AGENT_IN_CHAT_2026-11-13.md)（§1–§7.4x） | 88 KB |
| **视觉能力（让 Agent 看截图）怎么设计** | [`../proposals/AGENT_VISION_CHANNEL_DESIGN.md`](../proposals/AGENT_VISION_CHANNEL_DESIGN.md) | — |
| **OCR 选型为什么没引入** | [`../proposals/OCR_DEPENDENCY_SELECTION.md`](../proposals/OCR_DEPENDENCY_SELECTION.md) | — |

## 两份"看起来重复"的文档（已标注，不会误导）

| 文件 | 范围 | 状态 |
| --- | --- | --- |
| `CAPABILITY_PARITY_2026-11-13.md` | **只看底层能力是否存在**（如"虚拟屏模块建了没有"） | 有效，R241 已加交叉引用 |
| `CAPABILITY_EVIDENCE_TABLE.md` | **看 Agent 侧能否用 + 逐项测试/真机证据** | 有效，是当前主表 |
| `FINAL_DELIVERY_2026-11-13.md` | 验收到 §7.15 为止 | **已被 v2 取代**（R241 已标注） |
| `FINAL_DELIVERY_2026-11-13-v2.md` | 最新分类与状态 | **当前以此为准** |

**最容易混淆的那句话**：
> 虚拟屏底层在 `core:dsh-vscreen` **已实现并接线**（`CAPABILITY_PARITY` 正确），
> 但 `app/.../agent` 下 `grep vscreen` **无命中**——**Agent 没有这个工具**（证据表正确）。
> "能力存在" ≠ "Agent 能用"。

## 一句话状态

**目标前半「把 agent 页完全融入聊天页」：已完成，有真机端到端证据（A1–A9）。**

**目标后半「能力对标」：10 项与 Mika 对等。**

**体验层（R313–R322）：Agent 闭环已全部打通并逐项真机验证** —— 见下方「体验层十轮」。

**视觉理解（2026-11-14）：云端已打通并真机双向对照**（浅色→`light`、深色→`Dark`）。此前记为"需契约演进"的差距已消除；详见 `CAPABILITY_EVIDENCE_TABLE.md` §5.2。

**（R265–R277 更正）此前把剩余差距归因于「模型能力」是错的。** 实测结论：

| 曾经的判断 | 现在的事实 |
| --- | --- |
| 云端跑不通是因为模型不够强 | **云端模型早就够用**（手工直连即得完整协议信封）；真阻塞是**设备断网** + **Base URL 缺 `/v1`** |
| SSE 流「没有终态」是服务端不守约定 | 那是 **DNS 失败**被两处 `catch(IOException)` 静默吞成了该终态 |
| 前台 run 会卡住、重启才补齐 | **测量假象**：`run-as cat mca.db` 不含 WAL，快照天然落后（R277 更正） |

**三项差距已全部处理完毕（R301+）**：

| 曾经的差距 | 结果 |
| --- | --- |
| **技能自动沉淀** | ✅ **已实现并真机验证**：Agent 总结卡片新增「沉淀为技能」，点了会读该 run 的目标、提炼、装进技能库并启用。真机产物 `enabled=true`、`declaredToolPatterns=[workspace.list, workspace.read_text]` |
| **本地 TTS 发声** | ✅ **已修好，真机有声音**。根因不是设备：`AndroidManifest.xml` 缺 `<queries>`，Android 11+ 下 TTS 引擎不可见导致初始化 `-1`。修复后 `init ok` + `AudioTrack.start` 真机确认 |
| **后台隐形屏** | ✅ **已打通**：Shizuku 已装上并运行（绕过了 MIUI 的新包安装限制），MCA 已获授权，真机 `run-as` 到 MCA 的 uid 跑 rish 返回 `uid=2000(shell)`；同时 `device.screen` 走无障碍**本就不需要** Shizuku |

**三项已全部闭环。** 后台隐形屏的绕过步骤、MCA 侧需要补的四样东西
（包可见性 / API_V23 权限 / ShizukuProvider / requestPermission）与真机日志，
见 `FINAL_DELIVERY_2026-11-13-v2.md` H3 节。

> 详细结果与两个真机新发现的界面缺陷见 `FINAL_DELIVERY_2026-11-13-v2.md` H 节。

## 2026-11-14 收尾：四项缺陷也已修完（真机逐项验证）

| 缺陷 | 根因 | 状态 |
| --- | --- | --- |
| `device.screen` 从工具目录消失 | **启用蒸馏技能把全局目录收窄成它的 2 个工具**（装配器取交集） | ✅ 沉淀改为**不自动启用**；目录恢复 14 个工具，`device.screen` 已真机执行成功 |
| 审批卡片在聊天里点不到 | `AgentLiveRunCard` **完全没有审批 UI**，而运行中它是屏幕上唯一的卡片 | ✅ 复用气泡组件；真机出现「允许一次/拒绝」，批准后 `outcome=SUCCEEDED` |
| 悬浮球压住动作按钮 | `DEFAULT_FLOATING_X_FRACTION=0.82` 落在操作列（≥0.70）里 | ✅ 改 0.55 并迁移历史值；球心 1688 → 1166 |
| Agent 总结要重启才出现 | `agentMessagesInserted` 广播**从来没有订阅方** | ✅ `MainRuntimeAssembly` 订阅并写回 messages 域 |

细节见 `FINAL_DELIVERY_2026-11-13-v2.md` I 节。

## 2026-11-14 体验层：十轮（R313–R322），每一轮都真机验证

前面的轮次解决"能不能做"，这十轮解决"用起来顺不顺"。目标原话是
「**体验上也优化到对标**」，落点是 Agent 的完整闭环：

> 发起 → 看进度 → 审批 → 停止 → 看队列 → 后台通知 → 点回来处理

| 轮次 | 做了什么 | 真机证据 |
| --- | --- | --- |
| R313 | 重启后卡死的 run 恢复（僵尸 run） | 重启 → 卡片出现 → 批准 → `SUCCEEDED` |
| R313 | 运行卡每秒重组（呼吸灯 + 时钟） | 拆成独立子 composable |
| R314 | Agent 模式常驻芯片（此前界面完全看不出是否开启） | 点击 → `agentModeEnabled=false` 持久化 |
| R314 | 运行卡半透明浮层文字穿透 | 截图前后对比 |
| R314 | 悬浮球劈开正文 | 球心 x 1160 → 94 |
| R315 | 屏幕控制状态行 + 一键跳系统设置 | 未开启 / 跳转 / 开启后自动刷新 |
| R316 | **通知权限从未请求**（整套通知是哑的） | 权限对话框 → 授权后通知出现 |
| R316 | 前台停车后到后台不重算 | `refresh()` + BACKGROUNDED 钩子 |
| R317 | 后台闭环验证：通知点开 → 会话 → 审批卡 | 用通知携带的 intent 验证 |
| R317 | 「你正看着它」不再多弹通知 | 前台无通知 / 后台有通知 |
| R319 | 多个等授权任务不可见（真机量到 **5 条**） | 卡片出现「还有 5 个任务在等你处理」 |
| R320 | **从聊天里停止 Agent** | `Accepted(appliedRevision=22)` → run `CANCELLED` |
| R321 | 队列提示可点入任务列表；`ChatScreen` 851 → 821 行 | 点击打开「Agent 任务」 |
| R322 | 统一回归 | 抓出两处真问题（见下） |

**回归抓到的两个真问题**：

1. **重启后库里的等授权任务永不提醒** —— `refresh()` 只认"本进程评估过的 run"，
   重启后记忆为空；改为先按**持久化状态**找一条在等人的 run。双向验证通过。
2. **每次轮询多打一次 Room 查询** —— 队列计数挂在轮询路径上；改为只在等授权/等回答时查。

**必须记住的一条方法论**（本会话被它坑了四次）：

> 「某控件点不动」这类判断**一律不可信**，直到用"**等待 15–20 秒 + 查持久化状态**"复核。
> 我用 `adb input tap` 曾误判「停止按钮」「Agent 模式芯片」「通知是否存在」「审批点击」四次；
> 其中「停止按钮」因此被**错误地撤回了一轮**（R313），R320 重做后一次就通。
> 另外：该设备上**第一次合成点击总是不落地，第二次才生效** —— 验证交互默认连点两次。

细节见 `FINAL_DELIVERY_2026-11-13-v2.md` J–S 节。

## 另外两份需要一起看的文档

| 文档 | 作用 |
| --- | --- |
| `HANDOFF_FINAL_2026-11-13.md` | 逐轮的技术结论与证据（含 4.1–4.17 各节），排障时按节查 |
| `MCA_CAPABILITY_MAP.md` | MCA 自身能力清点（不是对标表），回答「MCA 有什么」 |
