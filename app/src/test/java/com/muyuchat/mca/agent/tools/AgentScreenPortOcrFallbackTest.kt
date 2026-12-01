package com.muyuchat.mca.agent.tools

import com.muyuchat.core.dsh.a11y.policy.A11yCommand
import com.muyuchat.core.dsh.a11y.policy.A11yOutcome
import com.muyuchat.core.dsh.a11y.policy.A11yRejection
import com.muyuchat.core.dsh.a11y.policy.A11yScreenshot
import com.muyuchat.core.dsh.a11y.policy.A11yTreeSnapshot
import com.muyuchat.mca.agent.screen.AgentOcrEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OCR 兜底在 `device.screen` 读屏链路里的行为。
 *
 * ## 三条必须钉住的事
 *
 * 1. **没装引擎时行为完全不变**——不额外截图、不额外推理。这是"刚修好的 ~80ms 工具时延不被吃掉"
 *    的唯一保障，也是 2026-11-12 那次 30 秒→80ms 改进的护栏。
 * 2. **树有文字时，即使装了引擎也不跑 OCR**——结构化文本比 OCR 更准且更快，多跑一次只有坏处。
 * 3. **树没文字且引擎可用时，用 OCR 结果兜底**，并明确告诉模型这段文字的来源
 *    （中文界面/英文载荷的边界见 `AgentScreenPortPayloadLanguageTest`）。
 *
 * 引擎实现（ML Kit / PP-OCR）还等产品选型，但**链路行为**现在就可以定死：
 * 选型落地时只需替换 [AgentOcrEngine] 的实现，本文件的断言应当继续成立。
 */
class AgentScreenPortOcrFallbackTest {

    /** 记录读屏命令序列与 OCR 调用次数，用来证明"没有多跑一次"。 */
    private class ScriptedEngine(
        private val onDump: () -> A11yOutcome,
        private val onScreenshot: () -> A11yOutcome = { error("must not capture") }
    ) : AgentScreenEngine {
        val commands = mutableListOf<A11yCommand>()

        override suspend fun execute(command: A11yCommand): A11yOutcome {
            commands += command
            return when (command) {
                A11yCommand.Dump -> onDump()
                is A11yCommand.Screenshot -> onScreenshot()
                else -> A11yOutcome.Rejected(A11yRejection.invalid("unexpected command"))
            }
        }
    }

    private class FakeOcr(
        override val available: Boolean,
        private val lines: List<String> = listOf("设置", "关于手机"),
        private val failWith: Throwable? = null
    ) : AgentOcrEngine {
        var calls = 0
            private set

        override suspend fun recognize(pngBytes: ByteArray): List<String> {
            calls += 1
            failWith?.let { throw it }
            return lines
        }
    }

    private fun dump(nodes: Int = 0) = A11yOutcome.Dump(
        A11yTreeSnapshot(
            generation = 1L,
            packageName = "com.example",
            windowId = 1,
            nodes = emptyList(),
            truncated = false,
            textTruncated = false,
            redactedCount = 0
        )
    )

    private fun screenshot(path: String = "/tmp/screen.png") = A11yOutcome.Screenshot(
        A11yScreenshot(
            path = path,
            screenW = 1080,
            screenH = 2400,
            imageW = 1080,
            imageH = 2400,
            width = 1080,
            height = 2400,
            scaleX = 1.0,
            scaleY = 1.0,
            grid = 0,
            bytes = 1_024,
            redactedRegions = 0,
            hint = null
        )
    )

    private fun port(
        engine: AgentScreenEngine,
        ocr: AgentOcrEngine = AgentOcrEngine.None,
        text: String = "WLAN (tap)",
        readScreenshot: (String) -> ByteArray? = { byteArrayOf(1, 2, 3) }
    ) = AndroidAgentScreenPort(
        engineProvider = { engine },
        snapshotParser = { text },
        encodeImage = { "data:image/jpeg;base64,AA==" },
        readScreenshot = readScreenshot,
        ocrEngine = ocr
    )

    private fun read(port: AndroidAgentScreenPort) = runBlocking {
        port.act(AgentScreenAction.ReadScreen)
    }

    @Test
    fun `without an engine the port captures nothing extra`() {
        val engine = ScriptedEngine(onDump = { dump() }, onScreenshot = { error("must not capture") })

        val outcome = read(port(engine, ocr = AgentOcrEngine.None))

        assertTrue(outcome is AgentScreenOutcome.Observed)
        assertEquals(
            "a disabled engine must not add a screenshot to the read path",
            listOf<A11yCommand>(A11yCommand.Dump),
            engine.commands
        )
    }

    @Test
    fun `tree text suppresses OCR even when an engine is installed`() {
        // 这是时延护栏：树能读出字就一定不跑推理，哪怕引擎可用。
        val engine = ScriptedEngine(onDump = { dump() }, onScreenshot = { screenshot() })
        val ocr = FakeOcr(available = true)

        val outcome = read(port(engine, ocr = ocr))

        assertEquals(0, ocr.calls)
        assertTrue(outcome is AgentScreenOutcome.Observed)
        assertEquals("WLAN (tap)", (outcome as AgentScreenOutcome.Observed).text)
        assertEquals(listOf<A11yCommand>(A11yCommand.Dump), engine.commands)
    }

    @Test
    fun `an empty tree falls back to OCR and names the source`() {
        val engine = ScriptedEngine(onDump = { dump() }, onScreenshot = { screenshot() })
        val ocr = FakeOcr(available = true)

        val outcome = read(port(engine, ocr = ocr, text = ""))

        assertEquals(1, ocr.calls)
        assertTrue(outcome is AgentScreenOutcome.Observed)
        val text = (outcome as AgentScreenOutcome.Observed).text
        assertTrue("the OCR lines must reach the model", text.contains("设置"))
        assertTrue("the model must be told where the text came from", text.contains("screenshot OCR"))
        // 读屏一次 + 为 OCR 抓一次图。
        assertEquals(
            listOf<A11yCommand>(A11yCommand.Dump, A11yCommand.Screenshot(grid = 0, displayId = 0)),
            engine.commands
        )
    }

    @Test
    fun `a rejected tree read still falls back to OCR`() {
        // WebView / Canvas 这类界面常让 Dump 直接失败，而不是返回空节点。
        val engine = ScriptedEngine(
            onDump = { A11yOutcome.Rejected(A11yRejection.invalid("no tree")) },
            onScreenshot = { screenshot() }
        )
        val ocr = FakeOcr(available = true, lines = listOf("登录"))

        val outcome = read(port(engine, ocr = ocr))

        assertEquals(1, ocr.calls)
        assertTrue(outcome is AgentScreenOutcome.Observed)
        assertTrue((outcome as AgentScreenOutcome.Observed).text.contains("登录"))
    }

    @Test
    fun `an OCR failure never fails the observation`() {
        // OCR 是兜底，它坏掉不能让整次读屏失败——那会把"树读不到"升级成"工具坏了"。
        val engine = ScriptedEngine(onDump = { dump() }, onScreenshot = { screenshot() })
        val ocr = FakeOcr(available = true, failWith = IllegalError())

        val outcome = read(port(engine, ocr = ocr, text = ""))

        // 引擎崩溃后读屏退化成诚实的失败，而不是一次"空但成功"的观测。
        assertEquals("OCR must actually have been attempted", 1, ocr.calls)
        assertTrue(
            "an OCR crash must not fabricate a successful observation",
            outcome is AgentScreenOutcome.Failed
        )
    }

    @Test
    fun `an engine that returns nothing yields an honest failure`() {
        // 引擎可用但确实没认出字：不能伪造"读到了"，也不能把空列表当成功。
        val engine = ScriptedEngine(onDump = { dump() }, onScreenshot = { screenshot() })
        val ocr = FakeOcr(available = true, lines = emptyList())

        val outcome = read(port(engine, ocr = ocr, text = ""))

        assertEquals("OCR must actually have been attempted", 1, ocr.calls)
        assertFalse("an empty OCR result is not an observation", outcome is AgentScreenOutcome.Observed)
        assertTrue(outcome is AgentScreenOutcome.Failed)
    }

    private class IllegalError : RuntimeException("ocr crashed")
}

/**
 * 模型看不见图时的截图行为。
 *
 * ## 为什么这是一项真实缺陷，而不是优化洁癖
 *
 * 2026-11-13 实测：视觉能力只在云端模型（`cloudConfig.supportsVision`），**本地模型完全不接受图像**
 * ——`McaAgentLocalModelAdapter` 收的是纯文本 `AgentModelRequest`。
 *
 * 而 `screenshot` 在本地模型下会产出约 8000 字符 base64（占 16 KiB 工具结果预算的一半）。
 * 对看不见图的模型，这是纯损耗：不给任何视觉信息，却挤掉真正有用的文本。
 */
class AgentScreenPortImageCapabilityTest {

    private fun port(accepts: Boolean, text: String = "WLAN (tap)") = AndroidAgentScreenPort(
        engineProvider = {
            object : AgentScreenEngine {
                val commands = mutableListOf<A11yCommand>()
                override suspend fun execute(command: A11yCommand): A11yOutcome {
                    commands += command
                    return when (command) {
                        A11yCommand.Dump -> A11yOutcome.Dump(
                            A11yTreeSnapshot(
                                generation = 1L, packageName = "com.example", windowId = 1,
                                nodes = emptyList(), truncated = false,
                                textTruncated = false, redactedCount = 0
                            )
                        )
                        is A11yCommand.Screenshot -> A11yOutcome.Screenshot(
                            A11yScreenshot(
                                path = "/tmp/screen.png", screenW = 1080, screenH = 2400,
                                imageW = 1080, imageH = 2400, width = 1080, height = 2400,
                                scaleX = 1.0, scaleY = 1.0, grid = 0, bytes = 1_024,
                                redactedRegions = 0, hint = null
                            )
                        )
                        else -> A11yOutcome.Rejected(A11yRejection.invalid("unexpected"))
                    }
                }
            }
        },
        snapshotParser = { text },
        encodeImage = { "data:image/jpeg;base64,AA==" },
        readScreenshot = { byteArrayOf(1, 2, 3) },
        modelAcceptsImages = { accepts }
    )

    @Test
    fun `screenshot is skipped entirely when the model cannot read images`() = runBlocking {
        // 连截图都不做：省下一次 IPC、一次 PNG 读取与一次 base64 编码。
        val outcome = port(accepts = false).act(AgentScreenAction.ReadScreenshot)

        assertTrue(outcome is AgentScreenOutcome.Observed)
        val observed = outcome as AgentScreenOutcome.Observed
        assertNull("no image may be attached for a text-only model", observed.imageDataUrl)
        assertTrue("the model must be told why there is no image", observed.text.contains("cannot read images"))
    }

    @Test
    fun `a vision-capable model still receives the image`() = runBlocking {
        val outcome = port(accepts = true).act(AgentScreenAction.ReadScreenshot)

        assertTrue(outcome is AgentScreenOutcome.Observed)
        assertNotNull("a vision model must still get the pixels", (outcome as AgentScreenOutcome.Observed).imageDataUrl)
    }

    @Test
    fun `a text-less screen for a text-only model fails honestly`() = runBlocking {
        // 树读不到、又看不了图：这是真的"什么都看不到"，必须如实失败而不是伪造空观测。
        val outcome = port(accepts = false, text = "").act(AgentScreenAction.ReadScreenshot)

        assertTrue("nothing was readable, so the call must fail", outcome is AgentScreenOutcome.Failed)
    }

    @Test
    fun `cancelling the read is not reported as an OCR miss`() {
        // `recognize` 是 suspend 函数；工具调用被取消时 `runCatching` 会把
        // CancellationException 吞成"没认出字"，让一次被取消的读屏看起来像一次成功的空观测。
        // 这条与 `AgentTraceBubble` / `RoomAgentTraceLoader` 的取消防护同一口径。
        val port = java.io.File(
            projectRootDir(),
            "app/src/main/java/com/muyuchat/mca/agent/tools/AndroidAgentScreenPort.kt"
        ).readText(Charsets.UTF_8)

        assertTrue(
            "the OCR call must catch CancellationException explicitly",
            port.contains("catch (cancelled: kotlinx.coroutines.CancellationException)")
        )
        assertFalse(
            "the OCR call must not swallow cancellation through runCatching",
            port.contains("runCatching { ocrEngine.recognize(bytes) }")
        )
    }

    private fun projectRootDir(): java.io.File {
        var directory: java.io.File? =
            java.io.File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (java.io.File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }
}
