package com.muyuchat.mca.agent.inference

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 模型租约获取**不得把协程取消记成业务失败**。
 *
 * ## 为什么
 *
 * ```kotlin
 * runCatching { signal.await() }.getOrElse { failure ->
 *     outcome = LeaseAcquisition.Failed(failure.message ?: ...)
 * }
 * ```
 *
 * `getOrElse` 会拿到 `CancellationException`，于是**被取消的一次尝试被记成一次业务失败**。
 * 后果不是崩溃，而是更隐蔽的：失败统计与预算判断被污染，用户看到"模型加载失败"，
 * 而实际上只是他切了会话/取消了这次运行。
 *
 * ## 边界处理为什么不一刀切
 *
 * 同一文件里还有一处 `runCatching { signal.await() }.getOrNull()`，那是**清理路径**
 * （释放一个从未被调度的租约）。清理必须尽力完成，吞掉取消在那里是正确的语义。
 * 所以这条测试只钉"失败归因"那处，不要求全文件禁止 `runCatching`。
 */
class AgentLeaseCancellationTest {

    private fun adapter(): String = File(
        projectRoot(),
        "app/src/main/java/com/muyuchat/mca/agent/inference/McaAgentLocalModelAdapter.kt"
    ).readText(Charsets.UTF_8)

    @Test
    fun `lease acquisition rethrows cancellation instead of recording a failure`() {
        val source = adapter()
        assertTrue(
            "the lease await must catch CancellationException",
            source.contains("} catch (cancelled: CancellationException) {")
        )
        assertTrue(
            "cancellation must be rethrown",
            source.contains("throw cancelled")
        )
        assertFalse(
            "the lease await must not attribute cancellation to failure",
            source.contains("val lease = runCatching { signal.await() }.getOrElse { failure ->")
        )
    }

    @Test
    fun `the cleanup path keeps swallowing cancellation on purpose`() {
        // 清理必须尽力完成：释放一个从未被调度的租约。这条防止有人"为了统一"把它也改掉，
        // 那样取消中的释放会被跳过，租约泄漏。
        val source = adapter()
        assertTrue(
            "the cleanup release must still swallow cancellation so the lease is released",
            source.contains("runCatching { signal.await() }.getOrNull()?.let { late ->")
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
}
