# 聊天正文外观与自动朗读：实现与验证记录

- 分支 / 起点 revision：`enterprise-refactor` @ `a4755e70`（工作区含本任务改动）
- 日期：2026-11-24
- 范围：`:core:designsystem`、`:feature:chat`、`:feature:settings`、`:app`

## 1. 做了什么

### 1.1 可调正文字号与正文颜色

| 层 | 文件 | 职责 |
| --- | --- | --- |
| 契约 | [McaChatTextAppearance.kt](../../core/designsystem/src/main/java/com/muyuchat/core/designsystem/appearance/McaChatTextAppearance.kt) | 倍数 0.85–1.4（步进 0.05）、颜色 ARGB、线格式与逐字段回落；`LocalMcaChatTextAppearance` + 写端口 `LocalMcaChatTextAppearanceControl` |
| 渲染 | [ChatTextMetrics.kt](../../feature/chat/src/main/java/com/muyuchat/feature/chat/ChatTextMetrics.kt) | **唯一乘法点**：`scaled()` 按倍数换算 sp；`bodyColor()` 返回用户色或主题色；`userBody()` 提供用户气泡 16sp/24sp 口径 |
| 渲染 | [ChatMarkdownBlockRenderers.kt](../../feature/chat/src/main/java/com/muyuchat/feature/chat/ChatMarkdownBlockRenderers.kt)、[RichBlockView.kt](../../feature/chat/src/main/java/com/muyuchat/feature/chat/RichBlockView.kt)、[ChatMessageBubbleScreens.kt](../../feature/chat/src/main/java/com/muyuchat/feature/chat/ChatMessageBubbleScreens.kt) | 正文（段落/列表/富文本/用户气泡）使用统一度量与颜色；代码块、表格、引用保持各自语义色 |
| 存储 | [AppearancePreferences.kt](../../app/src/main/java/com/muyuchat/mca/appearance/AppearancePreferences.kt) | `mca_appearance` 新增 `appearance_chat_text_scale` / `appearance_chat_text_color`；清颜色时删除键而非写空串 |
| 持有 | [AppearanceController.kt](../../app/src/main/java/com/muyuchat/mca/appearance/AppearanceController.kt) | 唯一权威值 `chatTextAppearance`（StateFlow）+ 归一写入 |
| 注入 | [ChatTextAppearanceHost.kt](../../app/src/main/java/com/muyuchat/mca/appearance/ChatTextAppearanceHost.kt) | 在 [FirstRunHost.kt](../../app/src/main/java/com/muyuchat/mca/FirstRunHost.kt) 的 app body 外包一层，提供值与写端口 |
| 界面 | [SettingsChatTextAppearanceCard.kt](../../feature/settings/src/main/java/com/muyuchat/feature/settings/SettingsChatTextAppearanceCard.kt) | 外观页新增卡片：滑杆 + 实时预览 + 4 个主题感知色块 + 恢复默认 |

**默认值 = 旧行为**：倍数为 1.0、颜色为 `null`（跟随主题）。未接线、预览、golden 基线渲染不变。

### 1.2 自动朗读

复用既有 `ChatTtsSpeaker` / `ChatSpeechHost` / `TtsTextPreparer` 管线，新增：

- [McaChatReading.kt](../../core/designsystem/src/main/java/com/muyuchat/core/designsystem/McaChatReading.kt)：自动朗读开关 + 语速 0.5–2.0（步进 0.1），默认关闭；`LocalMcaChatReading` / `LocalMcaChatReadingControl`
- [ChatSpeech.kt](../../feature/chat/src/main/java/com/muyuchat/feature/chat/ChatSpeech.kt)：`AutoReadAloudEffect`，按「消息 id + 是否完成」触发；生成结束念整段，**新一轮生成开始时先 `stop()`**（只在自动朗读开启时，避免打断用户手动发起的朗读）
- [ChatBubbleMessageBlocks.kt](../../feature/chat/src/main/java/com/muyuchat/feature/chat/ChatBubbleMessageBlocks.kt)：助手气泡内接线
- [ChatTtsSpeaker.kt](../../app/src/main/java/com/muyuchat/mca/agent/speech/ChatTtsSpeaker.kt)：`setSpeechRate()`，引擎初始化完成后补用
- [ChatSpeechHost.kt](../../app/src/main/java/com/muyuchat/mca/ChatSpeechHost.kt)：按偏好把语速推到引擎

## 2. 验证结果

| 检查 | 结果 | 范围 |
| --- | --- | --- |
| `:core:designsystem:testDebugUnitTest --tests McaChatTextAppearanceTest` | PASS 10/0 | 倍数收敛、量化、线格式、颜色解析、逐字段回落 |
| `:core:designsystem:testDebugUnitTest --tests McaChatReadingTest` | PASS 6/0 | 默认关闭、语速收敛、`only true enables` |
| `:feature:chat:testDebugUnitTest`（全量） | PASS 752/0 | 含新增 3 条 `ChatTextMetricsContractTest` 断言 |
| `:feature:settings:testDebugUnitTest`（全量） | PASS 122/0 | 含文案金样与覆盖面（新源文件已入 `SOURCE_FILES`） |
| `:app:testDebugUnitTest --tests AppearanceChatTextPreferencesTest` | PASS 6/0 | 键互不干扰、清颜色删键、脏值不越界 |
| `:app:testDebugUnitTest --tests AppearancePreferencesTest / AppearanceControllerTest` | PASS 10/0、8/0 | 既有契约未回归 |
| `:app:testDebugUnitTest --tests AppearanceWiringContractTest / FirstRunStateTest / TypedDependencyInjectionContractTest` | PASS 8/0、14/0、3/0 | 装配与首屏状态契约未回归 |
| `:app:assembleDebug` | PASS | APK 1333.7 MB，2026-11-24 12:50 |
| 真机安装（XSpace / user 999） | PASS | `install --user 999 -r -g -t` → Success |
| 真机冷启动 | PASS | `am start --user 999 -n com.muyuchat.mca/.MainActivity` → `LaunchState: COLD`，日志无 `FATAL`/`AndroidRuntime` |
| 真机渲染对比（字号 + 颜色 + 设置卡片） | PASS | `AppearancePreviewActivity` 截图 [09-final-settings-card.png](../../build/device-proof/appearance/09-final-settings-card.png) |
| 真机偏好往返 | PASS | `scale before=1.35 after=1.35`，随后自动恢复 `1.0/null` |
| 真机自动朗读链路 | PASS | `MCA-TTS init ok zh-CN` → `speak result=0` → `SPEAK_STARTED/SPEAK_DONE` |
| `:feature:chat:testDebugUnitTest` 全量（本轮最终） | PASS **756/0** | 含 `AutoReadAloudPlanTest` 4 例 |
| `:feature:settings:testDebugUnitTest` 全量（本轮最终） | PASS **122/0** | 含文案金样与覆盖面 |

### 真机渲染证据（本轮补）

XSpace（user 999）的窗口可以被 `screencap` 抓到，但 `adb shell input` 的触摸事件**到不了**它的窗口
（MIUI 分身把输入通道留在机主空间），所以"点开外观页再截图"在本机不可行。

改用渲染取证入口 [AppearancePreviewActivity.kt](../../app/src/debug/java/com/muyuchat/mca/debug/AppearancePreviewActivity.kt)
（仅 debug 变体）+ [ChatTextAppearancePreview.kt](../../feature/chat/src/debug/java/com/muyuchat/feature/chat/ChatTextAppearancePreview.kt)：
把同一段文字按「默认 1.0×/跟随主题」与「1.3×/深蓝正文」各画一遍，两栏都走真实
`ChatTextMetrics.body()` / `userBody()` / `bodyColor()` / `code()` 路径。

```text
adb shell am start -W --user 999 -n com.muyuchat.mca/.debug.AppearancePreviewActivity
adb shell screencap -p /sdcard/prev.png
```

截图：[chat-text-1.0-vs-1.3.png](../../build/device-proof/appearance/chat-text-1.0-vs-1.3.png)
（真机 2136×3200）。可见：下栏正文与用户消息明显放大、正文变深蓝，而代码行保持自己的语义色。

### NOT_RUN / 边界

1. **外观页交互未验证**：XSpace 收不到 adb 触摸事件（见上），所以滑杆拖动、色块点选、设置页布局的**交互**仍未验证；渲染结果已用上面的入口在真机取证。
2. **自动朗读是否出声未验证**：本机唯一 TTS 引擎 `com.xiaomi.mibrain.speech` 在 2026-11-13 的真机记录中 `TextToSpeech` 初始化稳定返回 `-1`，设备上没有第二个引擎可回退。功能链路已接好，但"这台机器能否出声"需要用户实际点一次「朗读回答」确认；若无声，方案是内置离线 TTS（尚未开始）。
3. **视觉 golden 未重算**：`SettingsSurfaceGoldenTest` 是文案金样（文本清单），不是像素图；本次只按契约把新文案加入 `settings-surface.golden.txt`，未做像素级前后对比。

### 真机功能链路证据（第二轮补）

XSpace 里 `adb shell input` 的触摸事件到不了 user 999 的窗口（在机主空间前台时，`am switch-user 999`
在本 MIUI 上也失败），所以**交互事件**无法由脚本注入；但两条功能的**执行链路**都在真机上跑过：

1. **偏好落盘往返**：`AppearancePreferences` 写 `scale=1.35`、`color=0xFF1A73E8` 后立即重读：

   ```text
   W/MCA-AUTOREAD-PROBE: scale before=1.35 after=1.35 colorAfter=-15043608
   ```

   随后探测入口把值恢复默认，日志确认 `restored scale=1.0 color=null isDefault=true`，设备未留测试值。

2. **自动朗读链路**（生产 `AutoReadAloudEffect` + 真 `ChatTtsSpeaker`）：

   ```text
   W/MCA-TTS: init attempt=0 engine=<system default> candidates=[null, com.xiaomi.mibrain.speech]
   W/MCA-AUTOREAD-PROBE: speech.speak accepted=true chars=17
   W/MCA-TTS: init ok language=zh-CN supported=true
   W/MCA-TTS: speak result=0 chars=17 utterance=mca-tts-1
   W/MCA-TTS: SPEAK_STARTED → SPEAK_DONE   （TtsProbeActivity 单测引擎时的回调）
   ```

   **重要更正**：项目此前记录的"本机 TTS 初始化稳定返回 -1"在当前固件上已不成立——引擎初始化成功
   （`result=0`）、中文可用（`supported=true`）、引擎回调 `SPEAK_STARTED`/`SPEAK_DONE`。自动朗读会
   真的出声。

3. **外观页渲染**：`AppearancePreviewActivity` 截图（[09-final-settings-card.png](../../build/device-proof/appearance/09-final-settings-card.png)）
   同时显示两套字号/颜色对比与完整设置卡片：字号滑杆「当前 1.2×」、5 个色块（默认/深灰/深蓝/墨绿/
   **自定义**）、「语音朗读」开关与语速滑杆、「恢复默认」。

### 真机手势验证（第三轮：真实点击/拖动）

`adb shell input` 的触摸事件在 **XSpace（user 999）** 到不了窗口，但在 **机主空间（user 0）** 同一份
debug 构建上可以注入。下面全部是生产 `MainActivity` 的真实 UI，不是预览页：

| 手势 | 结果 |
| --- | --- |
| 字号滑杆拖动（`当前 1.0×` → `1.25×`） | `shared_prefs/mca_appearance.xml` 写入 `appearance_chat_text_scale=1.25` |
| 点「自定义」色块 | 写入 `appearance_chat_text_color=#FF6D5BD0`，R/G/B 三根滑杆展开（R109/G91/B208） |
| 拖/点 R 通道 | 颜色更新为 `#FFB15BD0`（R=177），写盘同步 |
| 自动朗读开关（TAB 聚焦 + DPAD_CENTER） | 写入 `appearance_chat_auto_read_aloud=true`，并写入 `appearance_chat_speech_rate=1.0` |
| 消息操作「朗读回答」 | `MCA-TTS: init ok zh-CN` → `speak result=0 chars=598`（引擎真的开始朗读） |

**注入操作的实测技巧**（MIUI 上 `input tap` 经常不生效，但按下 150–300ms 的 `input swipe x y x y N`
等于一次可靠的短按）：这一条对后续自动化验收有用。

### 自动朗读的两处实测修正

1. **历史消息不再被念**：`AutoReadAloudEffect` 原本只要 `isComplete` 就念，打开任何会话都会把已完成的
   回答逐个念一遍。现在只认 "生成中 → 完成" 的那一次（`wasComplete` 快照）。
   真机验证：把 `appearance_chat_auto_read_aloud` 置 true 后打开会话，**没有**任何 `MCA-TTS` 日志。
2. **流式收尾会念**：探测入口先以"生成中"渲染 1.5 秒再翻成"完成"，真机日志出现
   `MCA-TTS: speak result=0 chars=17` 与 `speech.speak accepted=true`。

### 已知限制（如实记录）

- XSpace（user 999）的窗口仍无法接收 `adb shell input` 的触摸事件；本轮手势验证是在**机主空间**
  的同一份 debug 构建上完成的（真实 `MainActivity` UI）。
- 像素级视觉 golden 未重算（`settings-surface.golden.txt` 是文案清单，不是截图基线）。

## 3. owner / 状态 / 资源边界

- 唯一权威值：`AppearanceController`（进程级，`FirstRunState` 持有，applicationContext）
- 写权限：只有 `AppearanceController` 的 `setChatTextScale` / `setChatTextColor` / `setAutoReadAloud` / `setSpeechRate`
- 读：`LocalMcaChatTextAppearance` / `LocalMcaChatReading`（值）与两个 `*Control`（写端口）分离，渲染点拿不到写权限
- TTS 引擎生命周期不变：仍由 `ChatSpeechHost` 的 `DisposableEffect` 释放，懒初始化
- 未新增反向依赖：`feature:settings` 未依赖 `feature:chat`（朗读能力本身不在设置页引用）

## 4. 回退点

- 功能级：不提供 `LocalMcaChatTextAppearanceControl` / `LocalMcaChatReadingControl` 即整卡片不渲染；不提供 `LocalMcaChatTextAppearance` 即倍数 1.0、颜色跟随主题
- 代码级：本次改动集中在 9 个文件 + 4 个测试文件 + 2 个字符串资源 + 1 个 golden fixture
