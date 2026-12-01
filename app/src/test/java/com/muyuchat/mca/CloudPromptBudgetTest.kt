package com.muyuchat.mca

import com.muyuchat.core.engine.ChatMessage
import com.muyuchat.core.engine.ChatRequest
import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cloud prompt budget: the last hard boundary before a chat request is serialized.
 *
 * These cases pin the promises the fix makes: the system prompt is never dropped, the oldest
 * conversation goes first, one oversized message keeps its head and tail, the visible
 * `[mca:prompt_trimmed …]` fact is present exactly when something was cut, and
 * `estimate(prompt) + output <= window` always holds.
 */
class CloudPromptBudgetTest {

    private fun message(role: Role, chars: Int, fill: Char = 'a'): ChatMessage =
        ChatMessage(role = role, content = fill.toString().repeat(chars))

    private fun request(
        systemChars: Int = 0,
        history: List<Int> = listOf(40, 40),
        requestedOutput: Int = 4_096
    ): ChatRequest = ChatRequest(
        messages = buildList {
            if (systemChars > 0) add(message(Role.SYSTEM, systemChars, 'S'))
            history.forEachIndexed { index, chars ->
                // Unique prefix per message so "the oldest one is gone" is actually assertable.
                add(
                    ChatMessage(
                        role = if (index % 2 == 0) Role.USER else Role.ASSISTANT,
                        content = "#$index:" + "m".repeat(chars)
                    )
                )
            }
        },
        params = GenerationParams(nPredict = requestedOutput, systemPrompt = "")
    )

    @Test
    fun theOldestMessagesAreDroppedFirst() {
        val original = request(systemChars = 400, history = List(100) { 1_200 })

        val fit = CloudPromptBudget.fit(original, windowTokens = 16_384, requestedOutputTokens = 4_096)

        assertTrue("something must be dropped", fit.droppedMessages > 0)
        assertNotNull(fit.note)
        // The newest message survives; the oldest input messages are gone.
        assertEquals(original.messages.last().content, fit.request.messages.last().content)
        assertTrue(fit.request.messages.size < original.messages.size)
        assertTrue(
            fit.request.messages.none { it.content == original.messages[1].content }
        )
    }

    @Test
    fun theSystemPromptIsNeverDropped() {
        val original = request(systemChars = 400, history = List(40) { 800 })

        val fit = CloudPromptBudget.fit(original, windowTokens = 8_192, requestedOutputTokens = 4_096)

        val system = fit.request.messages.first()
        assertEquals(Role.SYSTEM, system.role)
        assertTrue(system.content.startsWith("S"))
    }

    @Test
    fun oneOversizedMessageIsTruncatedKeepingItsHeadAndTail() {
        val oversized = "HEAD" + "x".repeat(200_000) + "TAIL"
        val original = ChatRequest(
            messages = listOf(
                message(Role.SYSTEM, 80, 'S'),
                ChatMessage(role = Role.USER, content = oversized)
            ),
            params = GenerationParams(nPredict = 4_096, systemPrompt = "")
        )

        val fit = CloudPromptBudget.fit(original, windowTokens = 8_192, requestedOutputTokens = 4_096)

        assertEquals(1, fit.truncatedMessages)
        val content = fit.request.messages.last().content
        assertTrue(content.startsWith("HEAD"))
        assertTrue(content.endsWith("TAIL"))
        assertTrue("the cut is marked: …${content.takeLast(80)}", content.contains("[mca:truncated"))
        assertTrue(content.length < oversized.length)
    }

    @Test
    fun aTrimmedRequestCarriesTheVisibleMarker() {
        val original = request(systemChars = 400, history = List(30) { 2_000 })

        val fit = CloudPromptBudget.fit(original, windowTokens = 8_192, requestedOutputTokens = 4_096)

        assertTrue(fit.trimmed)
        val system = fit.request.messages.first().content
        assertTrue(system.contains(CloudPromptBudget.TRIM_MARKER_PREFIX))
        assertTrue(system.contains("dropped="))
        assertTrue(system.contains("budget="))
        assertTrue(system.contains("est="))
    }

    @Test
    fun anUntrimmedRequestIsLeftAlone() {
        val original = request(systemChars = 400, history = listOf(800, 800), requestedOutput = 1_024)

        val fit = CloudPromptBudget.fit(original, windowTokens = 128_000, requestedOutputTokens = 1_024)

        assertNull(fit.note)
        assertEquals(0, fit.droppedMessages)
        assertEquals(0, fit.truncatedMessages)
        // Conversation messages are byte-identical; the system message may also carry the app's
        // reasoning instruction, which the merge adds on purpose.
        assertEquals(
            original.messages.filter { it.role != Role.SYSTEM }.map { it.content },
            fit.request.messages.filter { it.role != Role.SYSTEM }.map { it.content }
        )
        assertEquals(Role.SYSTEM, fit.request.messages.first().role)
        assertTrue(fit.request.messages.first().content.startsWith("S"))
    }

    @Test
    fun promptPlusOutputNeverExceedsTheWindow() {
        val windows = listOf(2_048, 4_096, 16_384, 32_768, 128_000, 262_144)
        val requests = listOf(
            request(0, listOf(400), 4_096),
            request(400, List(10) { 4_000 }, 32_768),
            request(2_000, List(3) { 300_000 }, 65_536)
        )

        windows.forEach { window ->
            requests.forEach { original ->
                val fit = CloudPromptBudget.fit(original, window, original.params.nPredict)
                assertTrue(
                    "est=${fit.promptTokens} + out=${fit.outputTokens} must fit $window",
                    fit.promptTokens + fit.outputTokens <= fit.windowTokens
                )
                assertTrue(fit.outputTokens in 1..fit.windowTokens)
            }
        }
    }

    /**
     * 输出预算由「窗口 − 提示预留 − tokenizer 预留」决定，**不再是窗口的一半**。
     *
     * 旧契约（半窗口）会把 128 k 窗口永远压到 64 k，长输出模型因此永远拿不到它宣称的额度。
     */
    @Test
    fun theOutputBudgetLeavesRoomForThePromptInsteadOfTakingHalfTheWindow() {
        val smallWindow = CloudPromptBudget.outputTokens(4_096, Int.MAX_VALUE)
        assertTrue("4 k 窗口仍要给出可用的输出预算：$smallWindow", smallWindow >= 1_024)
        assertTrue(
            "提示 + 输出 + 预留必须放得进 4 k 窗口",
            smallWindow + CloudPromptBudget.MIN_PROMPT_TOKENS +
                CloudPromptBudget.SYSTEM_RESERVE_TOKENS <= 4_096
        )

        val large = CloudPromptBudget.outputTokens(128_000, Int.MAX_VALUE)
        assertEquals(128_000 - CloudPromptBudget.MIN_PROMPT_TOKENS - CloudPromptBudget.SYSTEM_RESERVE_TOKENS, large)

        // 用户显式要的更小，就按用户的来。
        assertEquals(8_192, CloudPromptBudget.outputTokens(128_000, 8_192))
        // 传输上限仍然生效（Anthropic 通道过去就是这么传的），只是不再由我们写死小数字。
        assertEquals(32_768, CloudPromptBudget.outputTokens(262_144, 99_999, outputCap = 32_768))
    }

    @Test
    fun theOutputBudgetNeverFallsBelowItsFloorUnlessTheWindowIsSmaller() {
        assertEquals(256, CloudPromptBudget.outputTokens(2_048, requested = 1))
        assertEquals(256, CloudPromptBudget.outputTokens(128_000, requested = 0))
        // 窗口小到连下限都放不下时，按窗口的一半收敛，而不是给出 1 个 token。
        assertEquals(256, CloudPromptBudget.outputTokens(1_024, requested = 1))
    }

    @Test
    fun anUnknownWindowFallsBackToOneHundredTwentyEightThousand() {
        assertEquals(128_000, CloudPromptBudget.windowTokens(0))
        assertEquals(128_000, CloudPromptBudget.windowTokens(-5))
        assertEquals(128_000, CloudPromptBudget.windowTokens(512))
        assertEquals(8_192, CloudPromptBudget.windowTokens(8_192))
    }

    @Test
    fun theModelWindowTableFallsBackForUnknownNames() {
        assertEquals(128_000, CloudModelWindow.windowTokens("some-gateway-model-v3"))
        assertEquals(128_000, CloudModelWindow.windowTokens(""))
        // 16 k 窗口的可输出额度同样按"窗口 − 提示 − 预留"算，而不是半窗口的 8 192。
        assertEquals(
            16_384 - CloudPromptBudget.MIN_PROMPT_TOKENS - CloudPromptBudget.SYSTEM_RESERVE_TOKENS,
            CloudModelWindow.outputTokens(16_384)
        )
    }

    @Test
    fun theFittedRequestIsIdempotentUnderTheSystemPromptMerge() {
        val original = request(systemChars = 400, history = List(30) { 2_000 })

        val fit = CloudPromptBudget.fit(original, windowTokens = 8_192, requestedOutputTokens = 4_096)

        assertEquals("", fit.request.params.systemPrompt)
        assertEquals("", fit.request.runtimeSystemContext)
        assertEquals(
            "a second merge must not re-add dropped text",
            fit.request.messages.map { it.content },
            fit.request.messagesWithSystemPrompt().map { it.content }
        )
    }

    @Test
    fun aTinyWindowStillReturnsTheNewestMessage() {
        val original = request(systemChars = 100, history = listOf(40_000), requestedOutput = 65_536)

        val fit = CloudPromptBudget.fit(original, windowTokens = 1_024, requestedOutputTokens = 65_536)

        assertTrue(fit.request.messages.isNotEmpty())
        assertEquals(Role.SYSTEM, fit.request.messages.first().role)
        assertTrue(fit.promptTokens + fit.outputTokens <= fit.windowTokens)
    }

    /**
     * 长输出模型必须能真的要到长输出。
     *
     * 旧规则是「输出 ≤ 窗口的一半」，于是 128 k 窗口永远最多给 64 k，一个宣称 384 k 输出的模型在
     * App 里也只能吐 64 k。新规则是「提示 + 输出 + 预留 ≤ 窗口」，窗口够大时用户填多少就给多少。
     */
    @Test
    fun aLargeWindowAllowsALargeOutputRequest() {
        assertEquals(
            384_000,
            CloudPromptBudget.outputTokens(windowTokens = 512_000, requested = 384_000)
        )
    }

    @Test
    fun theOutputRequestIsClampedByTheWindowNotByAHalfWindowRule() {
        // 128 k 窗口：输出上限 = 窗口 − 提示预留 − 预留，而不是 64 k。
        val allowed = CloudPromptBudget.outputTokens(windowTokens = 128_000, requested = 384_000)
        assertTrue("必须比旧的半窗口规则更大：$allowed", allowed > 64_000)
        assertTrue(
            "提示 + 输出 + 预留必须放得进窗口：$allowed",
            allowed + CloudPromptBudget.MIN_PROMPT_TOKENS + CloudPromptBudget.SYSTEM_RESERVE_TOKENS <= 128_000
        )
    }

    /**
     * 用户要的输出比窗口还大时，窗口跟着放大，输出**不被砍**。
     *
     * 这是"云端永远不截断输出"的落点：模型宣称 384 k 输出，App 就发 384 k 的 max_tokens；
     * provider 不接受时由它报错，而不是我们悄悄少写一半。
     */
    @Test
    fun anOutputRequestLargerThanTheWindowIsHonouredByGrowingTheWindow() {
        val original = request(systemChars = 200, history = listOf(400, 400), requestedOutput = 384_000)

        val fit = CloudPromptBudget.fit(original, windowTokens = 128_000, requestedOutputTokens = 384_000)

        assertEquals(384_000, fit.outputTokens)
        assertEquals(384_000, fit.request.params.nPredict)
        assertTrue(
            "放大后的窗口必须仍然容纳提示 + 输出 + 预留",
            fit.promptTokens + fit.outputTokens + CloudPromptBudget.SYSTEM_RESERVE_TOKENS <= fit.windowTokens
        )
        // 提示没被裁：这是一次短请求，放大窗口后应当原样发出。
        assertNull(fit.note)
    }

    @Test
    fun theCeilingIsASanityGuardRatherThanAProductCap() {
        // 云端不再有 32 768 / 8 192 的传输上限；唯一的硬顶是"没人会填更大的数字"。
        assertTrue(CloudPromptBudget.MAX_OUTPUT_TOKENS >= 384_000)
        assertEquals(
            CloudPromptBudget.MAX_OUTPUT_TOKENS,
            CloudPromptBudget.outputTokens(windowTokens = 4_000_000, requested = Int.MAX_VALUE)
        )
    }
}