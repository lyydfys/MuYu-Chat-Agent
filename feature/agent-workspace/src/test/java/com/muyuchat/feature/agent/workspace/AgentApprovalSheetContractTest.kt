package com.muyuchat.feature.agent.workspace

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * STATIC source contract for the approval sheet.
 *
 * This is not a rendering or interaction proof. It guards the safety-critical text/controls that
 * the UI must keep: the existing test tag, the one-shot allow/deny decisions, the bounded source
 * and bound-identity rows, and the absence of any persistent/automatic approval affordance.
 */
class AgentApprovalSheetContractTest {

    @Test
    fun `sheet keeps its existing tag and one-shot action tags`() {
        val sheet = source(SHEET)

        assertTrue(sheet.contains("testTag(\"agent.approval.sheet\")"))
        assertTrue(sheet.contains("testTag(\"agent.approval.source\")"))
        assertTrue(sheet.contains("testTag(\"agent.approval.binding\")"))
        assertTrue(sheet.contains("testTag(\"agent.approval.deny\")"))
        assertTrue(sheet.contains("testTag(\"agent.approval.allowOnce\")"))
        assertEquals(2, occurrences(sheet, "onDecision("))
    }

    @Test
    fun `sheet offers only allow-once and deny`() {
        val sheet = source(SHEET)

        assertTrue(sheet.contains("AgentApprovalDecision.ALLOW_ONCE"))
        assertTrue(sheet.contains("AgentApprovalDecision.DENY"))
        // The pinned labels are resource-backed now, so the guard follows them instead of the
        // removed literals: the sheet must ask for the two one-shot keys, and each tagged button
        // must render the label of its own one-shot action. A window stops at the first closing
        // brace, so a label can only match inside the button body that owns the preceding tag.
        val denyKey = "agent_approval_sheet_action_deny"
        val allowOnceKey = "agent_approval_sheet_action_allow_once"
        assertTrue(sheet.contains("val denyLabel = stringResource(R.string.$denyKey)"))
        assertTrue(sheet.contains("val allowOnceLabel = stringResource(R.string.$allowOnceKey)"))
        assertTrue(
            "the deny button must render the deny label",
            Regex("""testTag\("agent\.approval\.deny"\)[^}]{0,180}Text\(denyLabel\)""")
                .containsMatchIn(sheet)
        )
        assertTrue(
            "the allow-once button must render the allow-once label",
            Regex("""testTag\("agent\.approval\.allowOnce"\)[^}]{0,180}Text\(allowOnceLabel\)""")
                .containsMatchIn(sheet)
        )
        // The one-shot wording stays bound to its own decision: the allow-once label can never
        // become the deny action (or the reverse).
        assertTrue(
            Regex(
                """onDecision\(AgentApprovalDecision\.ALLOW_ONCE\)[\s\S]{0,240}""" +
                    """testTag\("agent\.approval\.allowOnce"\)"""
            ).containsMatchIn(sheet)
        )
        assertTrue(
            Regex(
                """onDecision\(AgentApprovalDecision\.DENY\)[\s\S]{0,240}""" +
                    """testTag\("agent\.approval\.deny"\)"""
            ).containsMatchIn(sheet)
        )
        // A key that is not declared in both sets would render nothing (or the raw name) at
        // runtime, so presence is asserted, and the visible wording stays the one-shot copy.
        assertEquals("拒绝", AgentStringResourceSource.declaredInBothLocales(denyKey))
        assertEquals("允许一次", AgentStringResourceSource.declaredInBothLocales(allowOnceKey))

        assertFalse(sheet.contains("ALLOW_ALWAYS"))
        assertFalse(sheet.lowercase().contains("always allow"))
        assertFalse(sheet.contains("始终允许"))
        assertFalse(sheet.contains("总是允许"))
        assertFalse(sheet.contains("永久允许"))
        assertFalse(sheet.contains("全部允许"))
        assertFalse(sheet.contains("自动允许"))
        // The copy itself now lives in resources, so the "no persistent approval" guard must
        // follow it there: neither locale may reintroduce an always/permanent allow affordance.
        assertNoForbiddenApprovalCopy(SHEET_RESOURCE)
    }

    @Test
    fun `sheet shows tool action source expiry and bound identity`() {
        val sheet = source(SHEET)

        assertTrue(sheet.contains("approval.toolLabel"))
        assertTrue(sheet.contains("approval.actionLabel"))
        // 来源仍必须显示，但现在经过翻译函数（`detail` 与语序解耦）。
        assertTrue(sheet.contains("agentToolSourceLabel(approval.source)"))
        assertTrue(sheet.contains("approval.expiresText"))
        assertTrue(sheet.contains("approval.principal"))
        assertTrue(sheet.contains("approval.approvalIdShort"))
        assertTrue(sheet.contains("approval.invocationIdShort"))
        assertTrue(sheet.contains("approval.runEpoch"))
        assertTrue(sheet.contains("approval.policyVersion"))
    }

    @Test
    fun `expired or consumed approval is never actionable`() {
        val sheet = source(SHEET)

        assertEquals(2, occurrences(sheet, "enabled = !inFlight && approval.actionable"))
        assertTrue(sheet.contains("if (approval.expired)"))
    }

    @Test
    fun `timeline row renders tool state and bounded source`() {
        val row = source(TIMELINE_ROW)

        // 工具状态仍**必须被渲染**，但现在走 token 翻译；来源标签仍是它自己的中文兜底。
        // 断言从"贴哪个字段"改成"经过哪个函数"，保护的行为没变（状态与来源都要显示）。
        assertTrue(row.contains("agentToolStateLabel(state, state.label)"))
        assertTrue(row.contains("row.source?.let { agentToolSourceLabel(it) }"))
        assertTrue(row.contains("maxLines = 1"))
    }

    @Test
    fun `inline card shows the same bounded source targets and identity`() {
        val card = source(INLINE_CARD)

        assertTrue(card.contains("testTag(\"agent.approval.inline\")"))
        assertTrue(card.contains("approval.toolLabel"))
        assertTrue(card.contains("approval.actionLabel"))
        assertTrue(card.contains("agentToolSourceLabel(approval.source)"))
        assertTrue(card.contains("approval.readTargets"))
        assertTrue(card.contains("approval.writeTargets"))
        assertTrue(card.contains("approval.networkTargets"))
        assertTrue(card.contains("approval.expiresText"))
        assertTrue(card.contains("approval.principal"))
        assertFalse(card.lowercase().contains("always allow"))
        // Same guard as the sheet: the card's copy also moved into resources.
        assertNoForbiddenApprovalCopy(CARD_RESOURCE)
    }

    /**
     * The approval surfaces must never offer a persistent or automatic allow. Once the copy lives
     * in `stringResource` targets, scanning the Kotlin file alone would miss an affordance
     * reintroduced through a resource, so both locale files are checked as text.
     */
    private fun assertNoForbiddenApprovalCopy(resourceFile: String) {
        listOf(
            AgentStringResourceSource.DEFAULT_LOCALE,
            AgentStringResourceSource.ENGLISH_LOCALE
        ).forEach { locale ->
            val copy = AgentStringResourceSource.rawXml(locale, resourceFile)
            FORBIDDEN_APPROVAL_COPY.forEach { phrase ->
                assertFalse(
                    "$locale copy of $resourceFile must not offer \"$phrase\"",
                    copy.contains(phrase, ignoreCase = true)
                )
            }
        }
    }

    private fun source(relativePath: String): String =
        File(projectRoot(), relativePath).readText(Charsets.UTF_8)

    private fun occurrences(source: String, needle: String): Int = source.split(needle).size - 1

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val SHEET =
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui/AgentApprovalSheet.kt"
        const val INLINE_CARD =
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui/AgentApprovalCard.kt"
        const val TIMELINE_ROW =
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui/AgentTimelineRowItem.kt"
        const val SHEET_RESOURCE = "strings_agentw_agent_approval_sheet.xml"
        const val CARD_RESOURCE = "strings_agentw_agent_approval_card.xml"

        /** Any wording that would turn a one-shot decision into a standing permission. */
        val FORBIDDEN_APPROVAL_COPY = listOf(
            "ALLOW_ALWAYS",
            "always allow",
            "allow always",
            "始终允许",
            "总是允许",
            "永久允许",
            "全部允许",
            "自动允许"
        )
    }
}
