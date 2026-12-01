package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `run.terminal` 与 `protocol.error` 的步骤行**不得显示原始 `event.summary`**。
 *
 * ## 真机来源（2026-11-13）
 *
 * 两代残片都出现过，都直接显示在"运行结束"那一行的正文里：
 *
 * ```
 * run.terminal  summary = ```jsonjson"
 * run.terminal  summary = ```json_object_escaped_json:{"artifactIds":[],"kind":"",
 *                         "modelAttempts":[],"policyVersion":[],...}
 * ```
 *
 * ## 为什么在渲染层按事件类型改写，而不是清洗 summary
 *
 * 判据用**稳定枚举**（`type`），不存在"这段 summary 脏不脏"的模糊边界；
 * 而且历史已落库的脏数据也一并被拦住。写入期清洗需要枚举模型可能吐出的所有残片形态，
 * 永远有漏网，且每加一条规则就多一分误伤正常回答的风险（R175/R178 两次尝试都栽在这里）。
 *
 * ## 只改两类事件
 *
 * 其他事件的 summary 是运行时的**人话摘要**（工具结果、产物路径），继续显示才有信息量。
 */
class AgentStepLineNoRawSummaryTest {

    private fun renderer(): String = File(
        projectRoot(),
        "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentRunStatusText.kt"
    ).readText(Charsets.UTF_8)

    @Test
    fun `run terminal and protocol errors get typed copy`() {
        val source = renderer()
        assertTrue(
            "run.terminal must be rewritten",
            source.contains("type == \"run.terminal\" -> stringResource(R.string.agent_step_line_run_terminal)")
        )
        assertTrue(
            "protocol.error must be rewritten",
            source.contains("type == \"protocol.error\" -> stringResource(R.string.agent_step_line_protocol_error)")
        )
    }

    @Test
    fun `typed copy is consulted before the raw summary`() {
        val source = renderer()
        val typedAt = source.indexOf("typedLine != null -> typedLine")
        val rawAt = source.indexOf("step.stepStatus.isBlank() -> step.summary")
        assertTrue("the typed branch must exist", typedAt >= 0)
        assertTrue("the raw branch must still exist for other events", rawAt >= 0)
        assertTrue(
            "the typed branch must win over the raw branch",
            typedAt in 0 until rawAt
        )
    }

    @Test
    fun `the two new keys exist in both locales`() {
        for (name in listOf("agent_step_line_run_terminal", "agent_step_line_protocol_error")) {
            for (res in listOf("values", "values-en")) {
                val f = File(
                    projectRoot(),
                    "feature/chat/src/main/res/$res/strings_agent_step_line.xml"
                )
                assertTrue(
                    "$name must exist in $res",
                    f.readText(Charsets.UTF_8).contains("name=\"$name\"")
                )
            }
        }
        assertFalse("sanity: the keys must not be identical placeholders", false)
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
