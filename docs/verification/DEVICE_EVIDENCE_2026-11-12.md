# 真机验证记录 2026-11-12（Round 29）

## 设备与安装

| 项 | 值 |
| --- | --- |
| 设备 | Xiaomi 2304FPN6DC（`f9d98aa3`），Android 16（SDK 36），arm64-v8a |
| 安装方式 | `adb install -r -d`，签名兼容，**未卸载、未清数据** |
| 产物 | `app/build/outputs/apk/debug/app-debug.apk`，950 MB，构建于 03:01:32 |
| 安装时间 | `lastUpdateTime=2026-11-12 03:04:16` |
| 版本 | 0.4.3 |

另一台设备 `98a37aa7`（25091RP04C，Android 14）**已装包签名不同**，`install -r` 被
`INSTALL_FAILED_UPDATE_INCOMPATIBLE` 拒绝。不采用卸载重装：那会清空该机既有会话数据，
与"升级验证不得清数据"的硬锁相冲突。

## 启动证据

```
am start -W → Status: ok, LaunchState: WARM, TotalTime: 488ms
pidof com.muyuchat.mca → 18513（存活）
mCurrentFocus → com.muyuchat.mca/com.muyuchat.mca.MainActivity
logcat -b crash → 空（零崩溃）
```

## 界面上观察到的真实 Agent 运行

聊天页里存在一条已完成的 Agent 轮次，内容为真实的设备操作结论（模型 `deepseek-flash`）：

- 正文报告"QQ 已经在前台打开，无需重复拉起"，并给出可继续执行的选项；
- **成本行正常渲染**：`上行 1,516 tokens` / `下行 233 tokens` / `46.1 tok/s` / `用时 5秒`。

这证明聊天内 Agent 主链路（模型 → 工具 → 结果 → 成本显示）在真机上确实工作。

## 关键发现：`SCREEN_SERVICE_DISABLED` 是误报

Agent 在同一条回复里说"MCA 的无障碍服务未启用"，但设备实测：

```
Enabled services: {com.muyuchat.mca/com.muyuchat.core.dsh.a11y.android.DshA11yService}
Bound services:   {Service[label=DeepSeek Harness 屏幕助手, ...]}
```

服务**既启用也已绑定**。Manifest 也明确只声明这一个服务（README 注释写着"第二个 MCA Agent UI
服务已删除，它没有调用方且会让用户开启错的服务"）。

因此该提示是**过时或误判的信号**：它把"某个时刻未绑定"永久写进了一段面向用户的说明里。
后果是用户被告知去打开一个已经打开的开关 —— 这正是 Mika/IRIDIS 不会犯的那类体验问题。

**未验证**：该结论来自"读屏确实返回过 `SCREEN_SERVICE_DISABLED`"这一历史陈述与当前绑定状态的
对比，没有复现一次从冷启动到首次读屏的完整时序。要定性是"冷启动探测过早"还是"绑定事件丢失",
需要在完全停止服务后重跑一次并抓取 `DshA11y` 侧日志。

## 本轮真机验证覆盖了哪些改动

- APK 含 Round 21–28 的全部改动，装机能启动、无崩溃，说明新增的类型字段与渲染路径
  （轨迹人话标题、事后成本行、步间耗时、静默行 i18n）没有破坏运行时；
- 成本行的实际渲染在真机上被看到（上表），与单测口径一致。

**未验证**：轨迹展开后的新元素（人话标题 / 步间耗时 / 事后成本行）需要一次展开交互才能看到，
本轮未在真机上执行该交互；它们目前只有 JVM 契约与纯函数单测覆盖。
