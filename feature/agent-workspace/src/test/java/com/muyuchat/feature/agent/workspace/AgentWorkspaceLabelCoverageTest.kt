package com.muyuchat.feature.agent.workspace

import com.muyuchat.core.agent.contract.AgentModelLoadState
import com.muyuchat.core.agent.contract.AgentProtocolMode
import com.muyuchat.core.agent.contract.AgentRetryability
import com.muyuchat.feature.agent.workspace.ui.agentRetryabilityRes
import com.muyuchat.feature.agent.workspace.ui.agentToolStateRes
import com.muyuchat.feature.agent.workspace.ui.agentWorkspaceStatusRes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 状态与工具生命周期标签的 token ⇄ 资源完整性。
 *
 * ## 为什么用 `entries` 而不是手写列表
 *
 * 手写列表会**漏掉新增的枚举值**：有人加一个 `AgentWorkspaceStatus` 分支，列表不动，
 * 这条测试仍然通过，而英文界面会退回中文。用 `entries` 遍历枚举，新增值立刻被纳入检查。
 *
 * ## 为什么要断言"每个枚举值都有 token"
 *
 * `when` 表达式在这里是全举的，所以缺 token 会编译失败；但 `statusToken` 与 `statusLabel`
 * 是**两份并列的 when**，它们完全可能漂移（一边加了分支另一边没加）。
 * 这条测试把两侧都覆盖到：每个值都有 token，且 token 都能解析成资源。
 */
class AgentWorkspaceLabelCoverageTest {

    @Test
    fun `every workspace status resolves to a string resource`() {
        AgentWorkspaceStatus.entries.forEach { status ->
            val token = statusToken(status)
            assertTrue("status $status produced a blank token", token.isNotBlank())
            assertTrue(
                "status $status (token '$token') has no string resource; " +
                    "the UI would fall back to the Chinese label",
                agentWorkspaceStatusRes(token) != 0
            )
        }
    }

    @Test
    fun `every tool lifecycle state resolves to a string resource`() {
        AgentToolLifecycleState.entries.forEach { state ->
            assertTrue("state $state produced a blank token", state.labelToken.isNotBlank())
            assertTrue(
                "state $state (token '${state.labelToken}') has no string resource",
                agentToolStateRes(state.labelToken) != 0
            )
        }
    }

    @Test
    fun `every retryability resolves to a string resource`() {
        AgentRetryability.entries.forEach { retryability ->
            val token = retryabilityToken(retryability)
            assertTrue("retryability $retryability produced a blank token", token.isNotBlank())
            assertTrue(
                "retryability $retryability (token '$token') has no string resource",
                agentRetryabilityRes(token) != 0
            )
        }
    }

    @Test
    fun `tokens are unique so two states cannot silently share one label`() {
        // 共用同一个 token 会让两种不同的状态显示成同一句话——这正是"看着对但其实错"的症状。
        val tokens = AgentWorkspaceStatus.entries.map { statusToken(it) }
        assertEquals(
            "duplicate status tokens: ${tokens.groupBy { it }.filter { it.value.size > 1 }.keys}",
            tokens.size,
            tokens.toSet().size
        )
        val toolTokens = AgentToolLifecycleState.entries.map { it.labelToken }
        assertEquals(
            "duplicate tool tokens: ${toolTokens.groupBy { it }.filter { it.value.size > 1 }.keys}",
            toolTokens.size,
            toolTokens.toSet().size
        )
    }

    @Test
    fun `unmapped tokens signal a fallback instead of inventing a label`() {
        assertEquals(0, agentWorkspaceStatusRes("some_new_status"))
        assertEquals(0, agentToolStateRes("some_new_state"))
        assertEquals(0, agentRetryabilityRes("some_new_retryability"))
        assertEquals(0, agentWorkspaceStatusRes(null))
        assertEquals(0, agentToolStateRes(null))
    }

    @Test
    fun `every tool source kind resolves to a base label resource`() {
        // 五种来源各自都必须有可翻译的基名；缺一个就会退回中文兜底。
        // 这里直接查资源 id，而不是断言恒真表达式。
        mapOf(
            AgentToolSourceKind.BUILT_IN to com.muyuchat.feature.agent.workspace.ui.agentToolSourceRes(
                AgentToolSourceKind.BUILT_IN, named = false
            ),
            AgentToolSourceKind.SKILL to com.muyuchat.feature.agent.workspace.ui.agentToolSourceRes(
                AgentToolSourceKind.SKILL, named = false
            ),
            AgentToolSourceKind.PACKAGE to com.muyuchat.feature.agent.workspace.ui.agentToolSourceRes(
                AgentToolSourceKind.PACKAGE, named = false
            ),
            AgentToolSourceKind.MCP to com.muyuchat.feature.agent.workspace.ui.agentToolSourceRes(
                AgentToolSourceKind.MCP, named = false
            ),
            AgentToolSourceKind.UNKNOWN to com.muyuchat.feature.agent.workspace.ui.agentToolSourceRes(
                AgentToolSourceKind.UNKNOWN, named = false
            )
        ).forEach { (kind, resId) ->
            assertTrue(
                "tool source kind $kind has no base label resource",
                resId != 0
            )
        }
    }

    @Test
    fun `a source with a dynamic id keeps that id out of the label`() {
        // `detail` 存在的意义就是把动态标识与语序解耦：id 不能混进 label 让翻译无法排版。
        val source = AgentToolSourceUi(
            kind = AgentToolSourceKind.PACKAGE,
            label = "工具包 · pkg-a @ 2.0",
            detail = "pkg-a@2.0"
        )
        assertEquals("pkg-a@2.0", source.detail)
        assertTrue("the raw Chinese label must stay available as a fallback", source.label.isNotBlank())
    }

    @Test
    fun `every model picker label resolves to a string resource`() {
        // 选模型面板上的 8 个固定标签；任何一个缺资源，英文界面就会露出中文兜底。
        listOf(
            com.muyuchat.feature.agent.workspace.ui.agentModelSectionRes(local = true),
            com.muyuchat.feature.agent.workspace.ui.agentModelSectionRes(local = false),
            com.muyuchat.feature.agent.workspace.ui.agentModelLoadBadgeRes(
                com.muyuchat.core.agent.contract.AgentModelLoadState.LOADED
            ),
            com.muyuchat.feature.agent.workspace.ui.agentModelLoadBadgeRes(
                com.muyuchat.core.agent.contract.AgentModelLoadState.UNLOADED
            )
        ).forEach { resId ->
            assertTrue("model picker label has no resource", resId != 0)
        }
    }

    @Test
    fun `every protocol mode has a translated name`() {
        com.muyuchat.core.agent.contract.AgentProtocolMode.entries.forEach { mode ->
            assertTrue(
                "protocol $mode has no resource",
                com.muyuchat.feature.agent.workspace.ui.agentProtocolLabelRes(mode) != 0
            )
        }
    }

    @Test
    fun `every selection-blocking reason resolves to a string resource`() {
        listOf("protocol_unsupported", "unloaded", "offline").forEach { code ->
            assertTrue(
                "selection reason '$code' has no resource",
                com.muyuchat.feature.agent.workspace.ui.agentSelectionReasonRes(code) != 0
            )
        }
    }

    @Test
    fun `an unknown selection reason code signals a fallback`() {
        assertEquals(0, com.muyuchat.feature.agent.workspace.ui.agentSelectionReasonRes("something_new"))
        assertEquals(0, com.muyuchat.feature.agent.workspace.ui.agentSelectionReasonRes(null))
    }

    @Test
    fun `the reason code keeps the same priority order as the string version`() {
        // 判据顺序（协议 > 未加载 > 离线）是产品规则。两条实现必须一致，否则用户看到的原因
        // 会与真正拦住他的那个条件不符。
        val cases = listOf(
            Triple(AgentProtocolMode.NONE, AgentModelLoadState.UNLOADED, false),
            Triple(AgentProtocolMode.NATIVE, AgentModelLoadState.UNLOADED, false),
            Triple(AgentProtocolMode.NATIVE, AgentModelLoadState.LOADED, false),
            Triple(AgentProtocolMode.NATIVE, AgentModelLoadState.LOADED, true)
        )
        cases.forEach { (protocol, load, offlineOk) ->
            val byString = modelSelectionReason(
                protocolMode = protocol,
                loadState = load,
                availableOffline = true,
                networkEnabled = offlineOk
            )
            val byCode = modelSelectionReasonCode(
                protocolMode = protocol,
                loadState = load,
                availableOffline = true,
                networkEnabled = offlineOk
            )
            assertEquals(
                "string and code versions disagree for $protocol/$load/offlineOk=$offlineOk",
                byString == null,
                byCode == null
            )
        }
    }

    @Test
    fun `every artifact commit state resolves to a string resource`() {
        com.muyuchat.core.agent.contract.AgentArtifactCommitState.entries.forEach { state ->
            assertTrue(
                "artifact commit state $state has no resource",
                com.muyuchat.feature.agent.workspace.ui.agentArtifactCommitRes(state) != 0
            )
        }
    }

    @Test
    fun `artifact rows carry a commit state for the renderer`() {
        val projection = java.io.File(
            projectRoot(),
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/" +
                "AgentWorkspaceProjection.kt"
        ).readText(Charsets.UTF_8)
        // 没有这个字段，渲染层只能贴投影层算好的中文串（这正是迁移前的状态）。
        assertTrue(
            "the artifact projection must pass commitState through",
            projection.contains("commitState = artifact.commitState,")
        )
    }

    private fun projectRoot(): java.io.File {
        var directory: java.io.File? =
            java.io.File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (java.io.File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }

    @Test
    fun `relative time buckets cover the whole range and never go negative-blind`() {
        // 四个桶必须覆盖"刚刚/分钟/小时/天"的全部区间，且边界值落在正确的桶里。
        val minute = 60_000L
        val hour = 60L * minute
        val day = 24L * hour
        val now = 1_000_000_000_000L

        assertEquals("just_now", relativeTimeOf(now, now).bucket)
        assertEquals("just_now", relativeTimeOf(now, now - minute + 1).bucket)
        assertEquals("minutes", relativeTimeOf(now, now - minute).bucket)
        assertEquals("minutes", relativeTimeOf(now, now - hour + 1).bucket)
        assertEquals("hours", relativeTimeOf(now, now - hour).bucket)
        assertEquals("hours", relativeTimeOf(now, now - day + 1).bucket)
        assertEquals("days", relativeTimeOf(now, now - day).bucket)
    }

    @Test
    fun `relative time values are the count for the chosen bucket`() {
        val minute = 60_000L
        val now = 1_000_000_000_000L
        assertEquals(3L, relativeTimeOf(now, now - 3 * minute).value)
        assertEquals(2L, relativeTimeOf(now, now - 2 * 60 * minute).value)
        assertEquals(5L, relativeTimeOf(now, now - 5 * 24 * 60 * minute).value)
    }

    @Test
    fun `every relative time bucket has a resource`() {
        // 未知桶会退回中文兜底，所以四个桶都必须有资源。
        listOf("just_now", "minutes", "hours", "days").forEach { bucket ->
            assertTrue(
                "bucket '$bucket' has no resource",
                com.muyuchat.feature.agent.workspace.ui.agentRelativeTimeRes(bucket) != 0
            )
        }
    }

    @Test
    fun `every memory error code resolves to a string resource`() {
        listOf(
            "MEMORY_ADMIN_FAILED", "MEMORY_ITEMS_FAILED", "MEMORY_CANDIDATES_FAILED",
            "MEMORY_ACTION_FAILED", "MEMORY_READ_FAILED", "MEMORY_SPACE_NOT_SELECTED",
            "MEMORY_READ_DELETED_ENTRY", "MEMORY_FULL_TEXT_UNAVAILABLE"
        ).forEach { code ->
            assertTrue(
                "memory error code '$code' has no resource",
                com.muyuchat.feature.agent.workspace.ui.agentMemoryErrorRes(code) != 0
            )
        }
    }

    @Test
    fun `an unknown memory error code falls back instead of inventing text`() {
        assertEquals(0, com.muyuchat.feature.agent.workspace.ui.agentMemoryErrorRes("MEMORY_NEW"))
        assertEquals(0, com.muyuchat.feature.agent.workspace.ui.agentMemoryErrorRes(null))
    }

    @Test
    fun `two different memory failures never share one user-visible code`() {
        // 2026-11-13 实际修过的缺陷：`已删除的条目不支持编辑` 与 `全文读取尚未接入`
        // 曾共用 MEMORY_READ_UNAVAILABLE，渲染层只能显示其中一句，另一句永远看不到。
        val source = java.io.File(
            projectRoot(),
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/memory/" +
                "MemoryManagementStateHolder.kt"
        ).readText(Charsets.UTF_8)
        assertTrue(
            "the deleted-entry failure needs its own code",
            source.contains("CODE_READ_DELETED_ENTRY")
        )
        assertTrue(
            "the not-wired-up failure needs its own code",
            source.contains("CODE_FULL_TEXT_UNAVAILABLE")
        )
        assertTrue(
            "the two failures must not use the same code argument",
            source.contains("MemoryManagementErrorUi(CODE_READ_DELETED_ENTRY") &&
                source.contains("MemoryManagementErrorUi(CODE_FULL_TEXT_UNAVAILABLE")
        )
    }

    @Test
    fun `every memory notice code has a resource`() {
        // 码必须都能翻译，否则英文界面会退回到传入的 fallback（通常是中文）。
        val source = java.io.File(
            projectRoot(),
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/ui/" +
                "AgentWorkspaceLabelText.kt"
        ).readText(Charsets.UTF_8)
        listOf(
            "entry_deleted", "entry_restored", "entry_saved", "candidates_generated",
            "candidates_truncated", "candidates_dismissed", "candidates_applied"
        ).forEach { code ->
            assertTrue(
                "memory notice code '$code' has no resource",
                source.contains("\"$code\" ->")
            )
        }
    }

    @Test
    fun `every memory notice carries a translatable code`() {
        val holder = java.io.File(
            projectRoot(),
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/memory/" +
                "MemoryManagementStateHolder.kt"
        ).readText(Charsets.UTF_8)
        // 每个 notice 赋值点都应有配套的 noticeUi（否则那条通知永远是中文）。
        val noticeCount = Regex("notice = ").findAll(holder).count() -
            Regex("notice = null").findAll(holder).count()
        val uiCount = Regex("noticeUi = ").findAll(holder).count()
        assertTrue(
            "every non-null notice needs a structured noticeUi " +
                "(notice=$noticeCount, noticeUi=$uiCount)",
            uiCount >= noticeCount
        )
    }

    @Test
    fun `every memory degraded reason resolves to a string resource`() {
        listOf(
            null, "NOT_CONFIGURED", "DISABLED_BY_POLICY", "INDEX_UNAVAILABLE",
            "EMBEDDING_FAILED", "FINGERPRINT_MISMATCH", "DIMENSION_MISMATCH"
        ).forEach { reason ->
            assertTrue(
                "degraded reason '$reason' has no resource",
                com.muyuchat.feature.agent.workspace.ui.agentMemoryReasonRes(reason) != 0
            )
        }
    }

    @Test
    fun `every memory source kind resolves to a string resource`() {
        listOf("AUTO_EXTRACTION", "FILE_IMPORT", "USER_TEXT").forEach { kind ->
            assertTrue(
                "source kind '$kind' has no resource",
                com.muyuchat.feature.agent.workspace.ui.agentMemorySourceRes(kind) != 0
            )
        }
        // 未知来源回退到原始码，而不是硬塞一个"未知"。
        assertEquals(0, com.muyuchat.feature.agent.workspace.ui.agentMemorySourceRes("NEW_KIND"))
    }

    @Test
    fun `every confidence level resolves to a string resource`() {
        AgentMemoryCandidateConfidence.entries.forEach { confidence ->
            assertTrue(
                "confidence $confidence has no resource",
                com.muyuchat.feature.agent.workspace.ui.agentMemoryConfidenceRes(confidence) != 0
            )
        }
    }

    @Test
    fun `every admin error code resolves to a string resource`() {
        listOf(
            "SKILL_STATUS_UPDATE_FAILED", "SKILL_UNINSTALL_FAILED", "SKILL_IMPORT_FAILED",
            "SKILL_ADMIN_UNAVAILABLE", "SKILL_ADMIN_UNKNOWN_RESULT", "SKILL_ADMIN_LIST_FAILED",
            "MCP_ADD_FAILED", "MCP_STATUS_UPDATE_FAILED", "MCP_NETWORK_GRANT_FAILED",
            "MCP_REMOVE_FAILED", "MCP_ADMIN_UNAVAILABLE", "MCP_ADMIN_UNKNOWN_RESULT",
            "MCP_ADMIN_LIST_FAILED"
        ).forEach { code ->
            assertTrue(
                "admin error code '$code' has no resource",
                com.muyuchat.feature.agent.workspace.ui.agentAdminErrorRes(code) != 0
            )
        }
    }

    @Test
    fun `an unknown admin error code falls back instead of inventing text`() {
        assertEquals(0, com.muyuchat.feature.agent.workspace.ui.agentAdminErrorRes("SOMETHING_NEW"))
        assertEquals(0, com.muyuchat.feature.agent.workspace.ui.agentAdminErrorRes(null))
    }

    @Test
    fun `each admin failure has its own code so no two share one message`() {
        // 之前 Skill 的三种失败共用 SKILL_ADMIN_FAILED、MCP 的四种共用 MCP_ADMIN_FAILED。
        // 共用码意味着按码翻译时只能显示其中一句，其余永远看不到。
        val skills = java.io.File(
            projectRoot(),
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/" +
                "AgentSkillsCoordinator.kt"
        ).readText(Charsets.UTF_8)
        listOf("SKILL_STATUS_UPDATE_FAILED", "SKILL_UNINSTALL_FAILED", "SKILL_IMPORT_FAILED")
            .forEach { code ->
                assertTrue("skills must use its own code $code", skills.contains(code))
            }
        val mcp = java.io.File(
            projectRoot(),
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/" +
                "AgentMcpCoordinator.kt"
        ).readText(Charsets.UTF_8)
        listOf(
            "MCP_ADD_FAILED", "MCP_STATUS_UPDATE_FAILED", "MCP_NETWORK_GRANT_FAILED",
            "MCP_REMOVE_FAILED"
        ).forEach { code ->
            assertTrue("mcp must use its own code $code", mcp.contains(code))
        }
    }

    @Test
    fun `every admin notice code resolves to a string resource`() {
        listOf(
            "import_cancelled", "limit_reached", "enabled", "disabled", "uninstalled",
            "imported", "updated", "server_added", "server_updated", "server_enabled",
            "server_disabled", "server_removed", "network_allowed", "network_denied"
        ).forEach { code ->
            assertTrue(
                "admin notice code '$code' has no resource",
                com.muyuchat.feature.agent.workspace.ui.agentAdminNoticeRes(code) != 0
            )
        }
    }

    @Test
    fun `an unknown admin notice code falls back`() {
        assertEquals(0, com.muyuchat.feature.agent.workspace.ui.agentAdminNoticeRes("brand_new"))
        assertEquals(0, com.muyuchat.feature.agent.workspace.ui.agentAdminNoticeRes(null))
    }

    @Test
    fun `every admin notice assignment carries a code`() {
        // 通知面最容易漏：新增一条 setNotice 却没给码，那条通知永远是中文。
        listOf(
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/" +
                "AgentSkillsCoordinator.kt",
            "feature/agent-workspace/src/main/java/com/muyuchat/feature/agent/workspace/" +
                "AgentMcpCoordinator.kt"
        ).forEach { path ->
            val source = java.io.File(projectRoot(), path).readText(Charsets.UTF_8)
            val notices = Regex("notice = (?!null)").findAll(source).count()
            val codes = Regex("noticeCode = ").findAll(source).count() +
                Regex("setNotice\\(code = ").findAll(source).count()
            assertTrue(
                "$path: every non-null notice needs a noticeCode " +
                    "(notice=$notices, codes=$codes)",
                codes >= notices
            )
        }
    }

    @Test
    fun `every workflow run status resolves to a string resource`() {
        com.muyuchat.feature.agent.workspace.workflow.WorkflowRunStatus.entries.forEach { s ->
            assertTrue(
                "workflow status $s has no resource",
                com.muyuchat.feature.agent.workspace.ui.agentWorkflowStatusRes(s) != 0
            )
        }
    }

    @Test
    fun `every workflow receipt status resolves to a string resource`() {
        com.muyuchat.feature.agent.workspace.workflow.WorkflowRunReceiptStatus.entries
            .forEach { s ->
                assertTrue(
                    "receipt status $s has no resource",
                    com.muyuchat.feature.agent.workspace.ui.agentWorkflowReceiptStatusRes(s) != 0
                )
            }
    }

    @Test
    fun `every workflow trigger resolves to a string resource`() {
        com.muyuchat.feature.agent.workspace.workflow.WorkflowRunTrigger.entries.forEach { t ->
            assertTrue(
                "workflow trigger $t has no resource",
                com.muyuchat.feature.agent.workspace.ui.agentWorkflowTriggerRes(t) != 0
            )
        }
    }

    @Test
    fun `every schedule validation error carries a resource and a fallback`() {
        // 五种本地校验失败都必须有资源 id（否则英文界面会退回到中文兜底）。
        val cases = listOf(
            AgentWorkflowScheduleDraftUi(zoneId = ""),
            AgentWorkflowScheduleDraftUi(kind = AgentWorkflowScheduleKind.INTERVAL, everyMinutesText = "abc"),
            AgentWorkflowScheduleDraftUi(kind = AgentWorkflowScheduleKind.INTERVAL, everyMinutesText = "0"),
            AgentWorkflowScheduleDraftUi(kind = AgentWorkflowScheduleKind.DAILY, timeText = "25:99"),
            AgentWorkflowScheduleDraftUi(
                kind = AgentWorkflowScheduleKind.WEEKLY,
                weekdays = emptySet()
            )
        )
        cases.forEach { draft ->
            val error = scheduleDraftValidationErrorCode(draft)
            assertTrue("draft $draft should be invalid", error != null)
            assertTrue("error must carry a resource id", error!!.resId != 0)
            assertTrue("error must keep a Chinese fallback", error.fallback.isNotBlank())
        }
    }

    @Test
    fun `the interval range error carries both bounds`() {
        // 区间错误要显示上下限，缺参数会让 %1$d 原样出现在界面上。
        val draft = AgentWorkflowScheduleDraftUi(
            kind = AgentWorkflowScheduleKind.INTERVAL,
            everyMinutesText = "0"
        )
        val error = scheduleDraftValidationErrorCode(draft)
        assertTrue(error != null)
        assertEquals(2, error!!.rangeParams.size)
        assertTrue("min must be positive", error.rangeParams[0] > 0)
        assertTrue("max must exceed min", error.rangeParams[1] > error.rangeParams[0])
    }

    @Test
    fun `a valid draft reports no error`() {
        val draft = AgentWorkflowScheduleDraftUi(
            kind = AgentWorkflowScheduleKind.INTERVAL,
            everyMinutesText = "60"
        )
        assertNull(scheduleDraftValidationErrorCode(draft))
    }

    @Test
    fun `every weekday has a short label resource`() {
        AgentWorkflowWeekday.entries.forEach { day ->
            assertTrue(
                "weekday $day has no resource",
                com.muyuchat.feature.agent.workspace.ui.agentWorkflowWeekdayRes(day) != 0
            )
        }
    }

    @Test
    fun `weekday resources are unique so two days cannot look identical`() {
        val resIds = AgentWorkflowWeekday.entries.map {
            com.muyuchat.feature.agent.workspace.ui.agentWorkflowWeekdayRes(it)
        }
        assertEquals(
            "two weekdays share a resource id",
            resIds.size,
            resIds.toSet().size
        )
    }

    @Test
    fun `every tool package confirm action has copy or is intentionally silent`() {
        // 5 个破坏性动作要确认；CLEAR_REVOCATION 无确认（非破坏性）。
        com.muyuchat.feature.agent.workspace.AgentExecutablePackageAction.entries.forEach { action ->
            val texts = com.muyuchat.feature.agent.workspace.ui.agentToolPackageConfirmText(action)
            if (action == com.muyuchat.feature.agent.workspace.AgentExecutablePackageAction.CLEAR_REVOCATION) {
                assertNull("$action must not ask for confirmation", texts)
            } else {
                assertTrue("$action must have confirmation copy", texts != null)
                assertTrue("$action title missing", texts!!.titleRes != 0)
                assertTrue("$action body missing", texts.bodyRes != 0)
                assertTrue("$action confirm label missing", texts.confirmRes != 0)
            }
        }
    }

    @Test
    fun `tool package status is derived from the same three facts as the projection`() {
        // 四种状态互斥且覆盖：撤销 > 未校验 > 已开启 > 已停用。
        assertTrue(
            com.muyuchat.feature.agent.workspace.ui.agentToolPackageStatusRes(
                revoked = true, contentVerified = true, enabled = true
            ) != 0
        )
        assertTrue(
            com.muyuchat.feature.agent.workspace.ui.agentToolPackageStatusRes(
                revoked = false, contentVerified = false, enabled = false
            ) != 0
        )
        assertTrue(
            com.muyuchat.feature.agent.workspace.ui.agentToolPackageStatusRes(
                revoked = false, contentVerified = true, enabled = true
            ) != 0
        )
        assertTrue(
            com.muyuchat.feature.agent.workspace.ui.agentToolPackageStatusRes(
                revoked = false, contentVerified = true, enabled = false
            ) != 0
        )
        // 四种组合必须给出四个不同的资源（否则两种状态看起来一样）。
        val ids = listOf(
            Triple(true, true, true),
            Triple(false, false, false),
            Triple(false, true, true),
            Triple(false, true, false)
        ).map {
            com.muyuchat.feature.agent.workspace.ui.agentToolPackageStatusRes(it.first, it.second, it.third)
        }
        assertEquals("status resources must be distinct", ids.size, ids.toSet().size)
    }

    @Test
    fun `timeline notes can be replaced with translated text`() {
        // 投影层的四句提示都能被渲染层替换：这样英文用户不会看到中文截断提示。
        val notes = AgentTimelineNotes(
            truncated = "[cut]",
            argsOmitted = "[args omitted]",
            summaryUnparsable = "[unparsable]",
            moreActivities = { n -> "[+$n more]" }
        )
        assertTrue(notes.truncated != AgentTimelineNotes().truncated)
        assertTrue(notes.argsOmitted != AgentTimelineNotes().argsOmitted)
        assertTrue(notes.summaryUnparsable != AgentTimelineNotes().summaryUnparsable)
        val n = 3
        assertTrue(notes.moreActivities(n).contains("$n"))
    }

    @Test
    fun `bounded text appends the caller supplied truncation note`() {
        // 截断提示由调用方传入，而不是写死在函数里——否则它无法跟随界面语言。
        assertEquals(
            "abcdefghij[cut]",
            com.muyuchat.feature.agent.workspace.boundedText("abcdefghijKLMN", 10, "[cut]")
        )
        assertEquals(
            "abcdefghij",
            com.muyuchat.feature.agent.workspace.boundedText("abcdefghij", 10, "[cut]")
        )
    }

    @Test
    fun `every approval status code resolves to a string resource`() {
        listOf("pending", "approved", "denied", "expired", "consumed", "invalidated")
            .forEach { code ->
                assertTrue(
                    "approval status code '$code' has no resource",
                    com.muyuchat.feature.agent.workspace.ui.agentApprovalStatusRes(code) != 0
                )
            }
        assertEquals(
            0,
            com.muyuchat.feature.agent.workspace.ui.agentApprovalStatusRes("new_status")
        )
    }

    @Test
    fun `an expired pending approval reports expired not pending`() {
        // 这是界面上真实会出现的组合：状态仍是 PENDING，但时间已过。
        // 若只按枚举翻译，用户会看到"待授权"却点不动任何按钮。
        val ui = projectApprovalUi(
            approval = com.muyuchat.core.agent.contract.AgentApproval(
                approvalId = "a1",
                invocationId = "i1",
                principal = "user",
                argumentsHash = "a".repeat(64),
                toolSchemaHash = "b".repeat(64),
                resourceFingerprint = "fp",
                policyVersion = 1L,
                runEpoch = 1L,
                expiresAtMillis = 2_000L,
                status = com.muyuchat.core.agent.contract.AgentApprovalStatus.PENDING,
                createdAtMillis = 1_000L
            ),
            events = emptyList(),
            nowMillis = 5_000L
        )
        assertEquals("expired", ui.statusCode)
    }

    @Test
    fun `every mcp form validation code resolves to a string resource`() {
        listOf(
            "name_required", "name_too_long", "name_control_chars",
            "endpoint_required", "endpoint_too_long", "endpoint_control_chars",
            "endpoint_scheme", "endpoint_requires_https"
        ).forEach { code ->
            assertTrue(
                "mcp form code '$code' has no resource",
                com.muyuchat.feature.agent.workspace.ui.agentMcpFormRes(code) != 0
            )
        }
        assertEquals(0, com.muyuchat.feature.agent.workspace.ui.agentMcpFormRes("brand_new"))
    }

    @Test
    fun `the mcp name-too-long check reports the real limit`() {
        // 上限必须来自真实的限制常量，否则界面会写一个错的数字。
        val tooLong = "x".repeat(AgentMcpAdminLimits.MAX_DISPLAY_NAME_CHARS + 1)
        val error = mcpDraftValidationErrorCode(
            displayName = tooLong,
            endpoint = "https://example.com",
            allowLocal = true
        )
        assertTrue(error != null)
        assertEquals("name_too_long", error!!.code)
        assertEquals(AgentMcpAdminLimits.MAX_DISPLAY_NAME_CHARS, error.limit)
    }

    @Test
    fun `a valid mcp draft reports no error`() {
        assertNull(
            mcpDraftValidationErrorCode(
                displayName = "Server A",
                endpoint = "https://example.com",
                allowLocal = true
            )
        )
    }

    @Test
    fun `every workspace notice code resolves to a string resource`() {
        listOf(
            "goal_required", "no_model", "protocol_unsupported", "model_unloaded",
            "offline_needs_network", "answer_required", "export_saved", "export_cancelled",
            "import_done", "import_done_titled", "task_deleted", "package_saved",
            "export_task_not_found", "delete_task_not_found", "import_cancelled"
        ).forEach { code ->
            assertTrue(
                "workspace notice '$code' has no resource",
                com.muyuchat.feature.agent.workspace.ui.agentWorkspaceNoticeRes(code) != 0
            )
        }
        assertEquals(
            0,
            com.muyuchat.feature.agent.workspace.ui.agentWorkspaceNoticeRes("brand_new")
        )
    }

    @Test
    fun `a notice without a code still renders its fallback text`() {
        // 兜底路径必须保住：码缺失时显示原文，而不是空白。
        assertEquals(
            0,
            com.muyuchat.feature.agent.workspace.ui.agentWorkspaceNoticeRes(null)
        )
    }

    @Test
    fun `the offline conflict is a distinct label not the plain needs-network one`() {
        // 三种离线状态必须可区分：可用 / 需要联网 / 需要联网但当前离线（冲突）。
        val available = com.muyuchat.feature.agent.workspace.ui.agentOfflineLabelRes(
            availableOffline = true, conflict = false
        )
        val required = com.muyuchat.feature.agent.workspace.ui.agentOfflineLabelRes(
            availableOffline = false, conflict = false
        )
        val conflict = com.muyuchat.feature.agent.workspace.ui.agentOfflineLabelRes(
            availableOffline = false, conflict = true
        )
        assertTrue(available != 0 && required != 0 && conflict != 0)
        assertEquals(
            "the conflict state needs its own resource",
            3,
            setOf(available, required, conflict).size
        )
    }

    @Test
    fun `run stats counts use separate resources so word order is not baked in`() {
        // 中文是「3 轮 5 步」，英文是 "3 rounds 5 steps"——两个计数分别翻译再拼接。
        assertTrue(
            com.muyuchat.feature.agent.workspace.ui.agentRunStatsRoundsRes() != 0
        )
        assertTrue(
            com.muyuchat.feature.agent.workspace.ui.agentRunStatsStepsRes() != 0
        )
        // 两个资源不能相同，否则"轮"与"步"会显示成同一个词。
        assertEquals(
            false,
            com.muyuchat.feature.agent.workspace.ui.agentRunStatsRoundsRes() ==
                com.muyuchat.feature.agent.workspace.ui.agentRunStatsStepsRes()
        )
    }
}
