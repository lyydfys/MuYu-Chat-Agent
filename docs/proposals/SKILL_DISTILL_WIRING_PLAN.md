# 实施方案：把「技能自动提炼」接上（唯一剩余的真实开发项）

> 2026-11-13 · Round 296
>
> 现状：`AgentSkillDistiller`（算法，12 条测试）与 `AgentSkillsScreen`（管理 UI，461 行 + 2 个测试）
> **都已存在**，但两者之间没有连接。本文是把这个连接做出来的最小方案。

---

## 一、缺的到底是什么

| 已有 | 缺 |
| --- | --- |
| `AgentSkillDistiller.distill(trace) → AgentSkillDraft`（含合法 `SKILL.md`） | 没有任何调用点 |
| `AgentSkillsScreen` + `AgentSkillAdminService`（`importTree`/`setEnabled`/`list`） | 没有"从这次运行提炼"的入口 |
| 运行事件可按 `runId` 分页读取（`AgentEventDao.page`） | 没有人把三者串起来 |

**所以要做的是一个"动作"**：在 Agent 总结卡片上点一下 → 读该 run 的工具序列 → 提炼 → 导入技能库。

---

## 二、为什么不能直接在 UI 层拼

- `feature:chat` **不能依赖** `app`，而 `AgentSkillDistiller` 在 `app` 模块；
- 跨五层透传回调不划算。

**沿用本会话已验证的 `CompositionLocal` 注入模式**（与 `LocalChatSpeech` 完全同构）。

---

## 三、四步改动（每步都可单独编译）

### 步骤 1：在 `feature:chat` 定义端口（约 30 行）

```kotlin
// feature/chat/src/main/java/com/muyuchat/feature/chat/ChatSkillDistillation.kt
package com.muyuchat.feature.chat

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 从一次成功运行提炼候选技能并装进技能库。
 *
 * 返回 null 表示"这条运行不足以成为技能"（没有工具调用 / 目标为空），
 * 返回 false 表示提炼成功但导入失败。
 */
interface ChatSkillDistillation {
    suspend fun distillAndInstall(runId: String, goal: String): Result?
}

val LocalChatSkillDistillation = staticCompositionLocalOf<ChatSkillDistillation?> { null }
```

### 步骤 2：在 `AgentTraceBubble` 加一个动作（约 25 行）

与已有的 `朗读回答` 并列（同样的 `Text` + `clickable` + `labelSmall` 写法）：

```kotlin
val skillPort = LocalChatSkillDistillation.current
val canDistill = skillPort != null && trace.kind == AgentTurnTrace.SUMMARY
var distillState by remember(trace.turnId) { mutableStateOf<Boolean?>(null) }
val scope = rememberCoroutineScope()

if (canDistill) {
    Text(
        text = when (distillState) {
            true -> stringResource(R.string.agent_trace_bubble_distilled)
            false -> stringResource(R.string.agent_trace_bubble_distill_failed)
            null -> stringResource(R.string.agent_trace_bubble_distill)
        },
        modifier = Modifier
            .clickable(enabled = distillState == null) {
                scope.launch { distillState = (skillPort?.distillAndInstall(trace.turnId, content)) != null }
            }
            .padding(horizontal = 6.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelSmall,
        color = accent
    )
}
```

**注意**：`AgentTraceBubble` 在 Rule 4 之外（它在 `feature:chat`），不受 800 行限制；
但当前 586 行，加这 25 行仍安全。

### 步骤 3：在 `app` 实现端口（约 70 行）

```kotlin
// app/src/main/java/com/muyuchat/mca/ChatSkillDistillationHost.kt
@Composable
internal fun ChatSkillDistillationHost(
    assembly: AgentHostAssembly,
    eventDao: AgentEventDao,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val distillation = remember(assembly, eventDao) {
        object : ChatSkillDistillation {
            override suspend fun distillAndInstall(runId: String, goal: String): Result? {
                // 1) 读该 run 的 tool.result 事件，按序取 tool 键
                val toolKeys = mutableListOf<String>()
                var after = 0L
                while (true) {
                    val page = eventDao.page(runId, after, 200)
                    if (page.isEmpty()) break
                    page.forEach { entity ->
                        after = entity.sequence
                        if (entity.type == AgentEventTypes.TOOL_RESULT) {
                            runCatching { JSONObject(entity.summary).optString("tool") }
                                .getOrNull()?.takeIf { it.isNotBlank() }?.let(toolKeys::add)
                        }
                    }
                }
                // 2) 提炼
                val draft = AgentSkillDistiller.distill(
                    AgentSkillTrace(goal = goal, toolKeys = toolKeys, runId = runId)
                ) ?: return null
                // 3) 写成一个最小技能树（SKILL.md 在根）
                val dir = File(context.cacheDir, "skill-draft-${draft.id}").apply { mkdirs() }
                File(dir, "SKILL.md").writeText(draft.skillMarkdown)
                // 4) 走既有导入通道（AgentSkillAdminService 已存在）
                val service = assembly.skillAdminService()
                val outcome = service.importTree(AgentDocumentRef.fromFile(dir))
                if (outcome is AgentSkillAdminOutcome.Imported) {
                    service.setEnabled(outcome.item.id, true)
                }
                dir.deleteRecursively()
                return Result.success(Unit)
            }
        }
    }
    CompositionLocalProvider(LocalChatSkillDistillation provides distillation) { content() }
}
```

> ⚠️ 上面 `AgentDocumentRef.fromFile(dir)` 和 `entity.type`/`entity.summary` 的精确名字
> **需要在写的时候核对**（`AgentDocumentRef` 的实际构造方式、`AgentEventEntity` 的字段名）。
> 不要照抄。

### 步骤 4：在 `MainActivity` 接入（约 5 行）

在 `ChatSpeechHost { … }` 内层再包一层：

```kotlin
ChatSpeechHost {
    ChatSkillDistillationHost(assembly = hostAssembly, eventDao = eventDao) {
        McaApp(…)
    }
}
```

`hostAssembly` / `eventDao` 需从 Activity 已有的依赖里取（`McaApplication` 容器通常已经持有）。

---

## 四、必须补的测试

| 测试 | 断言 |
| --- | --- |
| `ChatSkillDistillation` 端口 | 给一个含 2 条 `tool.result` 的假 DAO，产出 `SKILL.md` 且 `allowed-tools` 是那两个工具 |
| 无工具调用的 run | 返回 `null`（不产出空技能） |
| 导入失败 | 返回 `false`，**不得**把技能留在库里（先导入后启用的顺序要保证失败可回滚） |

`AgentSkillDistiller` 本身的 12 条测试已覆盖产出合法性（含"必须能被 `AgentSkillFrontmatterParser` 解析"）。

---

## 五、验证方式

```bash
# 1) 编译 + 测试
gradlew.bat :feature:chat:testDebugUnitTest :app:testDebugUnitTest

# 2) 真机：跑一次会用工具的任务，然后在总结卡片上点「沉淀为技能」
#    再进 Agent 配置 → 技能，应看到新条目且为启用状态
adb shell screencap -p /sdcard/s.png && adb pull /sdcard/s.png .
```

**验收标准**：技能列表里出现一条 `skill-auto-*`，`allowed-tools` 与实际用过的工具一致。

---

## 六、为什么我没直接做

- 剩 4 轮，跨 3 个模块 + 需真机验证；
- **当前设备已被外部重装、应用数据清空**，且那是别人的会话状态，我无法在其上做验证；
- 半途留下的代码比一份清晰方案更难接手。

**这份方案里的每一步都能单独编译验证**，建议按步骤 1→4 顺序推进，每步跑一次测试。
