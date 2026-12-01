package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 轨迹加载必须区分**取消**与**失败**。
 *
 * ## 为什么
 *
 * `runCatching { withTimeout { load() } }.getOrNull()` 会把 `CancellationException`
 * 一并吞掉。协程取消在 Compose 里是**正常控制流**（用户收起卡片、列表回收 item、
 * 组合重启），不是错误。把它当 null 的后果是：
 *
 * 1. 在**已被取消**的作用域里继续写 `loaded` / `loading`；
 * 2. 之后组合重建时，那份写入可能被当成"已加载但没有步骤"，让用户看到
 *    "没有可显示的步骤"——而实际上只是那次展开被取消过。
 *
 * 项目其余协程调用点都显式区分了取消（例如 `AssistantMemoryManagerDialog` 的
 * `catch (cancelled: CancellationException)`），这里按同一口径处理。
 */
class AgentTraceLoadCancellationTest {

    @Test
    fun `cancellation is rethrown instead of becoming a null result`() {
        val bubble = File(
            projectRoot(),
            "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentTraceBubble.kt"
        ).readText(Charsets.UTF_8)

        assertTrue(
            "the trace load must catch CancellationException explicitly",
            bubble.contains("catch (cancelled: kotlinx.coroutines.CancellationException)")
        )
        assertTrue(
            "cancellation must be rethrown so it does not write state",
            bubble.contains("throw cancelled")
        )
        assertFalse(
            "the load must not swallow cancellation through runCatching",
            bubble.contains(""""        loaded = runCatching {""")
        )
    }

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }

    @Test
    fun `the interaction loader in the message list also rethrows cancellation`() {
        // 同一类问题在消息列表里也有一处：`LazyColumn` 回收 item 会取消这个 effect。
        val section = File(
            projectRoot(),
            "feature/chat/src/main/java/com/muyuchat/feature/chat/ChatMessageListSection.kt"
        ).readText(Charsets.UTF_8)
        assertTrue(
            "the interaction load must catch CancellationException",
            section.contains("catch (cancelled: kotlinx.coroutines.CancellationException)")
        )
        assertTrue(
            "cancellation must be rethrown",
            section.contains("throw cancelled")
        )
        assertFalse(
            "the interaction load must not swallow cancellation",
            section.contains("interaction = runCatching {")
        )
    }

    @Test
    fun `the trace snapshot loader also rethrows cancellation`() {
        val loader = File(
            projectRoot(),
            "app/src/main/java/com/muyuchat/mca/agent/projection/RoomAgentTraceLoader.kt"
        ).readText(Charsets.UTF_8)
        assertTrue(
            "the snapshot load must catch CancellationException",
            loader.contains("catch (cancelled: kotlinx.coroutines.CancellationException)")
        )
        assertFalse(
            "the snapshot load must not swallow cancellation through runCatching",
            loader.contains("val snapshot = runCatching {")
        )
    }
}
