package com.muyuchat.feature.chat

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 运行卡状态行的同一条边界（第二处）。
 *
 * 与任务列表同源的问题：`RoomAgentLiveRunLoader` 曾经在数据层拼出 14 条中文状态行，
 * 是 i18n 迁移里另一处跟不上的角落。现在数据层只搬 `statusToken` + `awaitingUser`，
 * 译文在 `AgentRunStatusText` 完成——所以同样要钉住两件事：
 * 数据层不再产文案、渲染层覆盖全部 token。
 */
class AgentLiveRunStatusLocalizationContractTest {

    @Test
    fun `the live run loader hands over tokens instead of Chinese status lines`() {
        val loader = source(LOADER)
        listOf("Agent 排队中", "Agent 正在执行", "Agent 已暂停", "等待你授权").forEach { copy ->
            assertFalse("live run loader must not carry copy '$copy'", loader.contains("\"$copy\""))
        }
        assertTrue("loader must forward the contract token", loader.contains("statusToken = snapshot.run.state.name"))
        assertTrue(
            "the awaiting-user bit must travel separately from the token",
            loader.contains("awaitingUser = waitingOnUser")
        )
    }

    @Test
    fun `every live-run token the renderer can receive is mapped`() {
        val text = source(TEXT)
        listOf(
            "QUEUED", "RUNNING", "WAITING_RESOURCE", "PAUSING", "STOPPING", "PAUSED", "NEEDS_REVIEW",
            "WAITING_APPROVAL", "WAITING_USER"
        ).forEach { token ->
            assertTrue("live-run token $token needs a resource mapping", text.contains("\"$token\""))
        }
        assertTrue("unknown tokens must stay diagnosable", text.contains("else -> run.statusToken"))
    }

    @Test
    fun `both locales declare the same live-run status keys`() {
        assertEquals(stringKeys(source(RES_ZH)), stringKeys(source(RES_EN)))
        // 只要求"覆盖全部状态 token"，不锁死总数：新增一档文案（如静默时长的秒/分/时）
        // 是正常演进，把 8 写死会让每次扩充都要改这条测试。
        assertTrue(
            "the card's whole status vocabulary stays translated",
            stringKeys(source(RES_ZH)).size >= 8
        )
    }

    @Test
    fun `all 9 steering lifecycle states are mapped with strict locale parity and no CJK in en`() {
        val text = source(TEXT)
        listOf(
            "SUBMITTING", "ACCEPTED", "QUEUED", "CLAIMED", "INCLUDED",
            "APPLIED", "WITHDRAWN", "REJECTED", "INEFFECTIVE"
        ).forEach { token ->
            assertTrue("steering lifecycle token $token must be mapped", text.contains("\"$token\""))
        }
        val zhXml = source(CARD_RES_ZH)
        val enXml = source(CARD_RES_EN)
        assertEquals(stringKeys(zhXml), stringKeys(enXml))
        listOf(
            "提交中",
            "已接收",
            "等待安全点",
            "已纳入执行",
            "已应用",
            "已撤回",
            "未生效",
            "已拒绝",
            "恢复未应用指令"
        ).forEach { zhLabel ->
            assertTrue("values card strings must contain '$zhLabel'", zhXml.contains(zhLabel))
        }
        assertTrue(stringKeys(zhXml).contains("agent_live_run_card_recover_unapplied"))
        val cjk = Regex("[\\u4e00-\\u9fff]")
        val badEn = Regex("""<(?:string|item)[^>]*>([^<]*)</(?:string|item)>""")
            .findAll(enXml)
            .map { it.groupValues[1] }
            .filter { cjk.containsMatchIn(it) }
            .toList()
        assertTrue("values-en card strings must not contain CJK: $badEn", badEn.isEmpty())
    }

    private fun stringKeys(xml: String): Set<String> =
        Regex("""<string name="([a-z_]+)">""").findAll(xml).map { it.groupValues[1] }.toSet()

    private fun source(relativePath: String): String =
        File(projectRoot(), relativePath).readText(Charsets.UTF_8)

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val LOADER = "app/src/main/java/com/muyuchat/mca/agent/projection/RoomAgentLiveRunLoader.kt"
        /** 译文在 R16 从卡片抽成独立文件：断言跟着代码搬家，而不是削弱断言。 */
        const val TEXT = "feature/chat/src/main/java/com/muyuchat/feature/chat/AgentRunStatusText.kt"
        const val RES_ZH = "feature/chat/src/main/res/values/strings_agent_live_run_status.xml"
        const val RES_EN = "feature/chat/src/main/res/values-en/strings_agent_live_run_status.xml"
        const val CARD_RES_ZH = "feature/chat/src/main/res/values/strings_chat_agent_live_run_card.xml"
        const val CARD_RES_EN = "feature/chat/src/main/res/values-en/strings_chat_agent_live_run_card.xml"
    }
}
