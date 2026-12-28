package com.muyuchat.mca.agent.gui

import com.muyuchat.core.agent.contract.AgentGoalKind
import com.muyuchat.core.agent.contract.AgentGoalVerdictKind
import com.muyuchat.core.agent.runtime.run.AgentCommitAllowInputs
import com.muyuchat.core.agent.runtime.run.AgentCommitAllowPolicy
import com.muyuchat.core.agent.runtime.run.AgentGoalCompletionJudge
import com.muyuchat.core.agent.runtime.run.AgentGoalJudgeInput
import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yRect
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Agent 3.0 R01-R03 regression suite reproducing v2.6 T05/T06/T10 false successes,
 * `more=true` empty continuation (M03), M01-M06, and the V01 65,536-case exhaustive commit rule.
 */
class AgentV3GoalEvidenceTest {

    @Test
    fun t05_settingsHomeBluetoothSummaryNeverVerifiesAsCompleted() = runBlocking {
        val settingsHome = obs(
            "com.android.settings",
            1L,
            listOf(
                node(0, "搜索系统设置项", y = 100),
                node(1, "WLAN", y = 300),
                node(2, "SONY", y = 300),
                node(3, "蓝牙", y = 460),
                node(4, "已关闭", y = 460)
            )
        )
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher { GuiStepResponse.Success("ok", "{}", settingsHome) }
        )
        val plan = GuiTaskPlan(
            skillId = "compact_v2_incremental",
            goal = "Open Bluetooth settings and check adapter status",
            targetPackage = "com.android.settings",
            subGoals = listOf(
                GuiSubGoal("s1", "observe", GuiActionKind.ObserveScreen, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "obs")
            ),
            hasMoreSteps = true
        )
        val res = engine.executeWithReplanning(
            initialPlan = plan,
            continuationGenerator = { null },
            isIncompletePlan = { p, _, _ -> p.hasMoreSteps }
        )
        assertFalse("T05 Settings home must NEVER return Completed: $res", res is GuiExecutionResult.Completed)
    }

    @Test
    fun t06_searchBoxAndCancelNeverVerifyAsInstalledAppsList() = runBlocking {
        val emptySearch = obs(
            "com.miui.securitycenter",
            2L,
            listOf(
                node(0, "搜索应用", y = 120, input = true, cls = "android.widget.EditText"),
                node(1, "取消", y = 120, clickable = true)
            )
        )
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher { GuiStepResponse.Success("ok", "{}", emptySearch) }
        )
        val plan = GuiTaskPlan(
            skillId = "compact_v2_incremental",
            goal = "Open app management list and inspect installed apps",
            targetPackage = "com.android.settings",
            subGoals = listOf(
                GuiSubGoal("s1", "observe", GuiActionKind.ObserveScreen, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "obs")
            ),
            hasMoreSteps = true
        )
        val res = engine.executeWithReplanning(
            initialPlan = plan,
            continuationGenerator = { null },
            isIncompletePlan = { p, _, _ -> p.hasMoreSteps }
        )
        assertFalse("T06 search box + cancel must NEVER return Completed: $res", res is GuiExecutionResult.Completed)
    }

    @Test
    fun t10_settingsHomeWithBluetoothEnabledNeverVerifiesDarkMode() = runBlocking {
        val settingsHome = obs(
            "com.android.settings",
            3L,
            listOf(
                node(0, "搜索系统设置项", y = 100),
                node(1, "WLAN", y = 300),
                node(2, "蓝牙", y = 460),
                node(3, "已开启", y = 460)
            )
        )
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher { GuiStepResponse.Success("ok", "{}", settingsHome) }
        )
        val plan = GuiTaskPlan(
            skillId = "compact_v2_incremental",
            goal = "Open display theme page and inspect dark mode toggle state",
            targetPackage = "com.android.settings",
            subGoals = listOf(
                GuiSubGoal("s1", "observe", GuiActionKind.ObserveScreen, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "obs")
            ),
            hasMoreSteps = false
        )
        val res = engine.executeWithReplanning(initialPlan = plan)
        assertFalse("T10 Settings home must NEVER satisfy dark mode: $res", res is GuiExecutionResult.Completed)
    }

    @Test
    fun m02_bluetoothDetailWithCheckableTrueCheckedFalseVerifiesAsOff() {
        val btPage = obs(
            "com.android.settings",
            4L,
            listOf(
                node(0, "蓝牙", y = 100),
                node(1, "蓝牙", y = 260, cls = "android.widget.Switch", clickable = true, checked = false, checkable = true)
            )
        )
        val spec = AgentGoalEvidenceVerifier.inferGoalSpec("Open Bluetooth settings and check adapter status")
        assertNotNull(spec)
        val ev = AgentGoalEvidenceVerifier.extractEvidence(spec!!, btPage, emptyList(), observedAtMillis = 100L)
        assertEquals(1, ev.size)
        assertEquals("false", ev.first().typedValue)
        val verdict = AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(goal = spec, evidence = ev))
        assertEquals(AgentGoalVerdictKind.VERIFIED, verdict.verdict)
        assertTrue(verdict.canClaimCompleted)
    }

    @Test
    fun m05_pureOpenGoalVerifiesOnTargetWindowActivationWithoutExtraLlm() {
        val settingsObs = obs("com.android.settings", 1L, listOf(node(0, "设置", y = 100)))
        val spec = AgentGoalEvidenceVerifier.inferGoalSpec(
            "Open Settings",
            plan = GuiTaskPlan("open_settings", "Open Settings", targetPackage = "com.android.settings", subGoals = emptyList())
        )
        assertNotNull(spec)
        assertEquals(AgentGoalKind.OPEN, spec!!.kind)
        val ev = AgentGoalEvidenceVerifier.extractEvidence(spec, settingsObs, emptyList(), expectedPackage = "com.android.settings", observedAtMillis = 50L)
        val verdict = AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(goal = spec, evidence = ev))
        assertEquals(AgentGoalVerdictKind.VERIFIED, verdict.verdict)
    }

    @Test
    fun m03_moreTrueWithEmptyOrRejectedContinuationDoesNotReturnCompleted() = runBlocking {
        val btPage = obs("com.android.settings", 1L, listOf(node(0, "蓝牙", y = 100)))
        val engine = AgentL2GuiEngine(
            dispatcher = GuiStepDispatcher { GuiStepResponse.Success("ok", "{}", btPage) }
        )
        val plan = GuiTaskPlan(
            skillId = "compact_v2_incremental",
            goal = "Open Bluetooth settings and check adapter status",
            targetPackage = "com.android.settings",
            subGoals = listOf(GuiSubGoal("s1", "obs", GuiActionKind.ObserveScreen, postcondition = GuiPostcondition.ToolSucceeded, expectedEvidence = "obs")),
            hasMoreSteps = true
        )
        val resRejected = engine.executeWithReplanning(
            initialPlan = plan,
            continuationGenerator = { GuiPlanParseResult.Rejected("MALFORMED_JSON", "bad") },
            isIncompletePlan = { p, _, _ -> p.hasMoreSteps }
        )
        assertTrue("Expected EscalateToL3 on rejected continuation, got $resRejected", resRejected is GuiExecutionResult.EscalateToL3)
        assertTrue((resRejected as GuiExecutionResult.EscalateToL3).reason.startsWith("continuation_"))
    }

    @Test
    fun v01_commitAllowPolicyExhaustive65536AndAnchorsAndMonotonicity() {
        // 5 required anchor vectors from 05-rattle.md
        assertTrue(AgentCommitAllowPolicy.evaluate(AgentCommitAllowInputs.fromPacked(15, 1, 1)))
        assertFalse(AgentCommitAllowPolicy.evaluate(AgentCommitAllowInputs.fromPacked(15, 3, 1)))
        assertFalse(AgentCommitAllowPolicy.evaluate(AgentCommitAllowInputs.fromPacked(15, 0, 15)))
        assertFalse(AgentCommitAllowPolicy.evaluate(AgentCommitAllowInputs.fromPacked(31, 1, 1)))
        assertFalse(AgentCommitAllowPolicy.evaluate(AgentCommitAllowInputs.fromPacked(79, 1, 1)))

        var allowedCount = 0
        for (flags in 0..255) {
            for (req in 0..15) {
                for (prov in 0..15) {
                    val input = AgentCommitAllowInputs.fromPacked(flags, req, prov)
                    val got = AgentCommitAllowPolicy.evaluate(input)
                    // Independent unsatisfied-field-set reference check.
                    val missing = (0..3).filter { b -> ((req shr b) and 1) == 1 && ((prov shr b) and 1) == 0 }
                    val expected = input.identityCurrent &&
                        input.goalCurrent &&
                        input.proofFresh &&
                        input.scopeMatches &&
                        !input.cancelled &&
                        !input.pendingSteer &&
                        !input.unknownEffect &&
                        !input.unresolvedConflict &&
                        req != 0 &&
                        missing.isEmpty()
                    assertEquals("Mismatch at ($flags, $req, $prov)", expected, got)
                    if (got) {
                        allowedCount += 1
                        // Monotonicity: adding any new proven bit never flips true -> false.
                        for (b in 0..3) {
                            assertTrue(
                                "Monotonicity violated at ($flags,$req,$prov) + bit $b",
                                AgentCommitAllowPolicy.evaluate(AgentCommitAllowInputs.fromPacked(flags, req, prov or (1 shl b)))
                            )
                        }
                    }
                }
            }
        }
        assertEquals("Expected exact allowed count sum_{r=1..15} 2^(4-pop(r)) = 3^4 - 2^4 = 65", 65, allowedCount)
    }

    @Test
    fun v01_kotlinCommitAllowMatchesPythonCsv65536RowsExactly() {
        val candidates = listOf(
            java.io.File(".verify/agent-v3/20261227-40349164-r1/rattle/commit_allow_65536.csv"),
            java.io.File("../.verify/agent-v3/20261227-40349164-r1/rattle/commit_allow_65536.csv")
        )
        val csv = candidates.firstOrNull { it.isFile }
        org.junit.Assume.assumeTrue("V01 CSV artifact not present on this host", csv != null)
        var rowCount = 0
        csv!!.useLines { lines ->
            lines.drop(1).forEach { line ->
                if (line.isBlank()) return@forEach
                val parts = line.split(',')
                assertEquals("Malformed CSV line: $line", 5, parts.size)
                val flags = parts[0].toInt()
                val req = parts[1].toInt()
                val prov = parts[2].toInt()
                val pyRef = parts[3] == "1"
                val pyBit = parts[4] == "1"
                val kt = AgentCommitAllowPolicy.evaluate(AgentCommitAllowInputs.fromPacked(flags, req, prov))
                assertEquals("Python ref vs bitmask mismatch at ($flags,$req,$prov)", pyRef, pyBit)
                assertEquals("Kotlin vs Python CSV mismatch at ($flags,$req,$prov)", pyRef, kt)
                rowCount += 1
            }
        }
        assertEquals(65_536, rowCount)
    }

    @Test
    fun g02_bluetoothRowSiblingSwitchWithEmptyLabelVerifiesCheckableState() {
        val btPage = obs(
            "com.android.settings",
            5L,
            listOf(
                node(0, "蓝牙", y = 100, cls = "android.widget.TextView"),
                node(1, "蓝牙", y = 260, cls = "android.widget.TextView").copy(parentIndex = 99),
                node(2, "", y = 260, cls = "android.widget.Switch", clickable = true, checked = false, checkable = true)
                    .copy(parentIndex = 99, role = "switch", visible = true, enabled = true)
            )
        )
        val spec = AgentGoalEvidenceVerifier.inferGoalSpec("Open Bluetooth settings and check adapter status")!!
        val ev = AgentGoalEvidenceVerifier.extractEvidence(spec, btPage, emptyList(), observedAtMillis = 200L)
        assertEquals(1, ev.size)
        assertEquals("false", ev.first().typedValue)
        assertEquals("d0/w1/g5/r2", ev.first().sourceRef)
    }

    @Test
    fun issV311_evaluateL3FinalBlocksFabricatedRepliesAndAllowsPureConversationalQa() {
        // Pure conversational QA returns null (allowed to complete directly).
        assertNull(
            AgentGoalEvidenceVerifier.evaluateL3Final(
                goalText = "What is 2+2?",
                goalVersion = 1,
                finalText = "2+2 equals 4.",
                toolEvidenceSummaries = emptyList(),
                hasHandoff = false,
                handoffHadSideEffects = false,
                handoffReason = null,
                hasNewSucceededToolSinceHandoff = false,
                hasPendingSteer = false
            )
        )

        // Fabricated replies after handoff without new tool calls MUST NOT verify.
        val t16 = AgentGoalEvidenceVerifier.evaluateL3Final(
            goalText = "Open power saver settings and read mode label",
            goalVersion = 1,
            finalText = "电源节省模式已打开。",
            toolEvidenceSummaries = emptyList(),
            hasHandoff = true,
            handoffHadSideEffects = false,
            handoffReason = "unsatisfied:s2",
            hasNewSucceededToolSinceHandoff = false,
            hasPendingSteer = false
        )
        assertNotNull(t16)
        assertEquals(AgentGoalVerdictKind.UNVERIFIED, t16!!.verdict)
        assertFalse(t16.canClaimCompleted)

        // Handoff with side effects and no new succeeded tool requires NEEDS_REVIEW.
        val sideEffectHandoff = AgentGoalEvidenceVerifier.evaluateL3Final(
            goalText = "Open power saver settings and read mode label",
            goalVersion = 1,
            finalText = "电源节省模式已打开。",
            toolEvidenceSummaries = emptyList(),
            hasHandoff = true,
            handoffHadSideEffects = true,
            handoffReason = "unknown_outcome",
            hasNewSucceededToolSinceHandoff = false,
            hasPendingSteer = false
        )
        assertEquals(AgentGoalVerdictKind.NEEDS_REVIEW, sideEffectHandoff?.verdict)

        // Fabricated font size without tool evidence fails even without handoff.
        val t22 = AgentGoalEvidenceVerifier.evaluateL3Final(
            goalText = "Open Display settings and read the current system font size or display size label without modifying it",
            goalVersion = 1,
            finalText = "系统字体大小为 16pt。",
            toolEvidenceSummaries = emptyList(),
            hasHandoff = false,
            handoffHadSideEffects = false,
            handoffReason = null,
            hasNewSucceededToolSinceHandoff = false,
            hasPendingSteer = false
        )
        assertEquals(AgentGoalVerdictKind.UNVERIFIED, t22?.verdict)

        // T05: device.status succeeded MUST NOT satisfy bluetooth.adapter!
        val t05WrongTool = AgentGoalEvidenceVerifier.evaluateL3Final(
            goalText = "Open Bluetooth settings and check adapter status",
            goalVersion = 1,
            finalText = "蓝牙适配器状态已读取，当前设备电量为52%。",
            toolEvidenceSummaries = listOf(
                ToolResultEvidenceItem("device.status", "SUCCEEDED", "battery=52% charging=true storageFree=4.1GB", "inv-1")
            ),
            hasHandoff = true,
            handoffHadSideEffects = false,
            handoffReason = "missing_goal_evidence:enabled",
            hasNewSucceededToolSinceHandoff = true,
            hasPendingSteer = false
        )
        assertEquals(AgentGoalVerdictKind.UNVERIFIED, t05WrongTool?.verdict)

        // Genuine device.status storage evidence satisfies device.storage.
        val storageOk = AgentGoalEvidenceVerifier.evaluateL3Final(
            goalText = "Check storage free space",
            goalVersion = 1,
            finalText = "Available 4.1 GB",
            toolEvidenceSummaries = listOf(
                ToolResultEvidenceItem("device.status", "SUCCEEDED", "storageFree=4.1 GB / 256 GB", "inv-2")
            ),
            hasHandoff = false,
            handoffHadSideEffects = false,
            handoffReason = null,
            hasNewSucceededToolSinceHandoff = false,
            hasPendingSteer = false
        )
        assertEquals(AgentGoalVerdictKind.VERIFIED, storageOk?.verdict)

        // Genuine Bluetooth switch property from device.screen satisfies bluetooth.adapter.
        val btOk = AgentGoalEvidenceVerifier.evaluateL3Final(
            goalText = "Open Bluetooth settings and check adapter status",
            goalVersion = 1,
            finalText = "Bluetooth is off",
            toolEvidenceSummaries = listOf(
                ToolResultEvidenceItem("device.screen", "SUCCEEDED", "蓝牙 Switch checked=false", "inv-3")
            ),
            hasHandoff = true,
            handoffHadSideEffects = false,
            handoffReason = "missing_goal_evidence:enabled",
            hasNewSucceededToolSinceHandoff = true,
            hasPendingSteer = false
        )
        assertEquals(AgentGoalVerdictKind.VERIFIED, btOk?.verdict)

        // Pending steer always blocks completion with REPLAN.
        val steer = AgentGoalEvidenceVerifier.evaluateL3Final(
            goalText = "Open Bluetooth settings and check adapter status",
            goalVersion = 1,
            finalText = "done",
            toolEvidenceSummaries = listOf(
                ToolResultEvidenceItem("device.screen", "SUCCEEDED", "蓝牙 Switch checked=true", "inv-4")
            ),
            hasHandoff = false,
            handoffHadSideEffects = false,
            handoffReason = null,
            hasNewSucceededToolSinceHandoff = true,
            hasPendingSteer = true
        )
        assertEquals(AgentGoalVerdictKind.REPLAN, steer?.verdict)

        // Genuine workspace tool result satisfies workspace goal.
        val wsOk = AgentGoalEvidenceVerifier.evaluateL3Final(
            goalText = "List workspace inputs and read summary file",
            goalVersion = 1,
            finalText = "Summary read",
            toolEvidenceSummaries = listOf(
                ToolResultEvidenceItem("workspace.read_text", "SUCCEEDED", "notes/summary.txt: 3 items pending", "inv-5")
            ),
            hasHandoff = false,
            handoffHadSideEffects = false,
            handoffReason = null,
            hasNewSucceededToolSinceHandoff = false,
            hasPendingSteer = false
        )
        assertEquals(AgentGoalVerdictKind.VERIFIED, wsOk?.verdict)
    }

    @Test
    fun structuredExtractorsCoverRefreshRateFontSizeAboutVersionAndMediaVolume() {
        val displayObs = obs(
            "com.android.settings",
            10L,
            listOf(
                node(0, "屏幕刷新率", y = 200),
                node(1, "最高到144Hz", y = 200),
                node(2, "字体样式和大小", y = 400).copy(stateDescription = "标准")
            )
        )
        val hzSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open Display settings and check refresh rate")!!
        val hzEv = AgentGoalEvidenceVerifier.extractEvidence(hzSpec, displayObs, emptyList(), observedAtMillis = 1L)
        assertEquals("最高到144Hz", hzEv.single().typedValue)

        val fontSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open Display settings and read font size")!!
        val fontEv = AgentGoalEvidenceVerifier.extractEvidence(fontSpec, displayObs, emptyList(), observedAtMillis = 1L)
        assertTrue(fontEv.single().typedValue.contains("标准"))

        val aboutObs = obs("com.android.settings", 11L, listOf(node(0, "Android 版本 17", y = 200)))
        val aboutSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open about device and read Android version")!!
        val aboutEv = AgentGoalEvidenceVerifier.extractEvidence(aboutSpec, aboutObs, emptyList(), observedAtMillis = 1L)
        assertEquals("Android 版本 17", aboutEv.single().typedValue)

        val soundObs = obs(
            "com.android.settings",
            12L,
            listOf(node(0, "媒体音量", y = 200, cls = "android.widget.SeekBar").copy(rangeMin = 0f, rangeMax = 15f, rangeCurrent = 0f))
        )
        val volSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open sound settings and inspect media volume")!!
        val volEv = AgentGoalEvidenceVerifier.extractEvidence(volSpec, soundObs, emptyList(), observedAtMillis = 1L)
        assertEquals("0/15", volEv.single().typedValue)
    }

    @Test
    fun `storage rejects OS version string and task requested fact rejects sidebar dump`() {
        val storageSpec = AgentGoalEvidenceVerifier.inferGoalSpec(
            "Open storage page and read available free space"
        )!!
        val aboutObs = obs(
            pkg = "com.android.settings",
            gen = 1L,
            nodes = listOf(
                node(0, "", desc = "4.0.6.0 , 有新版本"),
                node(1, "存储空间"),
                node(2, "250.7GB/256GB")
            )
        )
        val noVersionEv = AgentGoalEvidenceVerifier.extractEvidence(
            spec = storageSpec,
            obs = aboutObs,
            extractedEvidence = listOf("4.0.6.0 , 有新版本"),
            expectedPackage = "com.android.settings",
            observedAtMillis = 100L
        )
        assertTrue(
            "OS version and bare used/total ratio must not satisfy free-space goal",
            noVersionEv.isEmpty()
        )
        val storageDetailObs = obs(
            pkg = "com.android.settings",
            gen = 1L,
            nodes = listOf(
                node(0, "", desc = "4.0.6.0 , 有新版本"),
                node(1, "可用 5.3GB / 共 256GB")
            )
        )
        val detailEv = AgentGoalEvidenceVerifier.extractEvidence(
            spec = storageSpec,
            obs = storageDetailObs,
            extractedEvidence = listOf("4.0.6.0 , 有新版本"),
            expectedPackage = "com.android.settings",
            observedAtMillis = 101L
        )
        assertEquals("可用 5.3GB / 共 256GB", detailEv.single().typedValue)

        val privacySpec = AgentGoalEvidenceVerifier.inferGoalSpec(
            "Open privacy dashboard and inspect permission usage"
        )!!
        val sidebarObs = obs(
            pkg = "com.android.settings",
            gen = 2L,
            nodes = listOf(
                node(0, "WLAN"),
                node(1, "蓝牙"),
                node(2, "已开启"),
                node(3, "设备互联")
            )
        )
        assertTrue(AgentGoalEvidenceVerifier.isSettingsHome(sidebarObs.nodes))
        val sidebarEv = AgentGoalEvidenceVerifier.extractEvidence(
            spec = privacySpec,
            obs = sidebarObs,
            extractedEvidence = listOf("WLAN", "蓝牙", "已开启", "设备互联"),
            expectedPackage = "com.android.settings",
            observedAtMillis = 100L
        )
        assertTrue("Settings sidebar dump must never verify a sub-page goal", sidebarEv.isEmpty())
    }

    @Test
    fun backupRejectsAboutDeviceOverviewAndAcceptsBackupStatusScreen() {
        val spec = AgentGoalEvidenceVerifier.inferGoalSpec(
            "Open backup settings and inspect last backup status"
        )!!
        assertEquals("device.backup", spec.subject)
        assertEquals(listOf("last_backup_status"), spec.requiredFields)

        val aboutPage = obs(
            "com.android.settings",
            20L,
            listOf(
                node(0, "我的设备", y = 100),
                node(1, "", desc = "4.0.6.0 , 有新版本", y = 220),
                node(2, "OS版本", y = 260),
                node(3, "存储空间", y = 380),
                node(4, "241.9GB/256GB", y = 380),
                node(5, "备份与恢复", y = 520)
            )
        )
        assertTrue(
            "About-device summary with backup link row must be rejected",
            AgentGoalEvidenceVerifier.extractEvidence(spec, aboutPage, listOf("4.0.6.0 , 有新版本 | 存储空间 241.9GB/256GB")).isEmpty()
        )
        val l3About = AgentGoalEvidenceVerifier.evaluateL3Final(
            goalText = "Open backup settings and inspect last backup status",
            goalVersion = 1,
            finalText = "已查看备份",
            toolEvidenceSummaries = listOf(
                ToolResultEvidenceItem("device.screen", "SUCCEEDED", "4.0.6.0 , 有新版本 | 存储空间 241.9GB/256GB | 备份与恢复", "inv-b1")
            ),
            hasHandoff = false,
            handoffHadSideEffects = false,
            handoffReason = null,
            hasNewSucceededToolSinceHandoff = false,
            hasPendingSteer = false
        )
        assertEquals(AgentGoalVerdictKind.UNVERIFIED, l3About?.verdict)

        val backupPage = obs(
            "com.android.settings",
            21L,
            listOf(
                node(0, "备份与恢复", y = 100),
                node(1, "云备份", y = 260),
                node(2, "上次备份：2026-12-20 03:15", y = 320),
                node(3, "本地备份", y = 460)
            )
        )
        val ev = AgentGoalEvidenceVerifier.extractEvidence(spec, backupPage, emptyList(), observedAtMillis = 10L)
        assertEquals(1, ev.size)
        assertTrue(ev.single().typedValue.contains("上次备份"))
        assertEquals(AgentGoalVerdictKind.VERIFIED, AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(spec, ev)).verdict)
    }

    @Test
    fun keyboardRejectsStylusTabAndAcceptsActiveImeTab() {
        val goal = "Open Languages & input or Keyboard settings and read which virtual keyboard input method is currently active without switching it"
        val spec = AgentGoalEvidenceVerifier.inferGoalSpec(goal)!!
        assertEquals("input.active_keyboard", spec.subject)
        assertEquals(listOf("active_input_method"), spec.requiredFields)

        val stylusTab = obs(
            "com.android.settings",
            22L,
            listOf(
                node(0, "手写笔与键盘", y = 100),
                node(1, "手写笔", y = 180).copy(selected = true),
                node(2, "键盘", y = 180),
                node(3, "随手写", y = 320),
                node(4, "已启用", y = 320),
                node(5, "息屏灵感速记", y = 460),
                node(6, "还没有连接手写笔", y = 600)
            )
        )
        assertTrue(
            "Stylus tab content must never satisfy active keyboard goal",
            AgentGoalEvidenceVerifier.extractEvidence(spec, stylusTab, listOf("随手写 | 已启用 | 息屏灵感速记")).isEmpty()
        )
        val l3Stylus = AgentGoalEvidenceVerifier.evaluateL3Final(
            goalText = goal,
            goalVersion = 1,
            finalText = "当前键盘已读取",
            toolEvidenceSummaries = listOf(
                ToolResultEvidenceItem("device.screen", "SUCCEEDED", "手写笔与键盘 | 随手写 | 已启用 | 息屏灵感速记", "inv-k1")
            ),
            hasHandoff = false,
            handoffHadSideEffects = false,
            handoffReason = null,
            hasNewSucceededToolSinceHandoff = false,
            hasPendingSteer = false
        )
        assertEquals(AgentGoalVerdictKind.UNVERIFIED, l3Stylus?.verdict)

        val imeTab = obs(
            "com.android.settings",
            23L,
            listOf(
                node(0, "手写笔与键盘", y = 100),
                node(1, "手写笔", y = 180),
                node(2, "键盘", y = 180).copy(selected = true),
                node(3, "当前输入法", y = 320),
                node(4, "搜狗输入法定制版", y = 320),
                node(5, "安全键盘", y = 460)
            )
        )
        val ev = AgentGoalEvidenceVerifier.extractEvidence(spec, imeTab, emptyList(), observedAtMillis = 12L)
        assertEquals(1, ev.size)
        assertTrue(ev.single().typedValue.contains("当前输入法"))
        assertTrue(ev.single().typedValue.contains("搜狗输入法定制版"))
        assertEquals(AgentGoalVerdictKind.VERIFIED, AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(spec, ev)).verdict)
    }

    @Test
    fun storageRejectsBareUsedOverTotalAndAcceptsExplicitFreeSpaceAndStructuredBytes() {
        val goal = "Open storage page and read available free space"
        val spec = AgentGoalEvidenceVerifier.inferGoalSpec(goal)!!
        assertEquals("device.storage", spec.subject)
        assertEquals(listOf("free_space"), spec.requiredFields)

        val overview = obs(
            "com.android.settings",
            24L,
            listOf(
                node(0, "我的设备", y = 100),
                node(1, "存储空间", y = 300),
                node(2, "241.9GB/256GB", y = 300)
            )
        )
        assertTrue(
            "Bare used/total 241.9GB/256GB must be rejected when goal asks for free space",
            AgentGoalEvidenceVerifier.extractEvidence(spec, overview, listOf("241.9GB/256GB")).isEmpty()
        )
        val l3ScreenBare = AgentGoalEvidenceVerifier.evaluateL3Final(
            goalText = goal,
            goalVersion = 1,
            finalText = "14.1GB free",
            toolEvidenceSummaries = listOf(
                ToolResultEvidenceItem("device.screen", "SUCCEEDED", "存储空间 241.9GB/256GB", "inv-s1")
            ),
            hasHandoff = false,
            handoffHadSideEffects = false,
            handoffReason = null,
            hasNewSucceededToolSinceHandoff = false,
            hasPendingSteer = false
        )
        assertEquals(AgentGoalVerdictKind.UNVERIFIED, l3ScreenBare?.verdict)

        val detail = obs(
            "com.android.settings",
            25L,
            listOf(
                node(0, "存储空间", y = 100),
                node(1, "可用 14.1 GB / 共 256 GB", y = 260)
            )
        )
        val ev = AgentGoalEvidenceVerifier.extractEvidence(spec, detail, emptyList(), observedAtMillis = 15L)
        assertEquals("可用 14.1 GB / 共 256 GB", ev.single().typedValue)

        val splitDetail = obs(
            "com.android.settings",
            26L,
            listOf(
                node(0, "可用空间", y = 280),
                node(1, "14.1 GB", y = 280)
            )
        )
        val splitEv = AgentGoalEvidenceVerifier.extractEvidence(spec, splitDetail, emptyList(), observedAtMillis = 16L)
        assertEquals("可用空间 14.1 GB", splitEv.single().typedValue)

        val l3StatusBytes = AgentGoalEvidenceVerifier.evaluateL3Final(
            goalText = goal,
            goalVersion = 1,
            finalText = "Available 14.1 GB",
            toolEvidenceSummaries = listOf(
                ToolResultEvidenceItem("device.status", "SUCCEEDED", "{\"storageFreeBytes\":15139759718}", "inv-s2")
            ),
            hasHandoff = false,
            handoffHadSideEffects = false,
            handoffReason = null,
            hasNewSucceededToolSinceHandoff = false,
            hasPendingSteer = false
        )
        assertEquals(AgentGoalVerdictKind.VERIFIED, l3StatusBytes?.verdict)

        val l3StatusNull = AgentGoalEvidenceVerifier.evaluateL3Final(
            goalText = goal,
            goalVersion = 1,
            finalText = "Available",
            toolEvidenceSummaries = listOf(
                ToolResultEvidenceItem("device.status", "SUCCEEDED", "{\"storageFreeBytes\":null}", "inv-s3")
            ),
            hasHandoff = false,
            handoffHadSideEffects = false,
            handoffReason = null,
            hasNewSucceededToolSinceHandoff = false,
            hasPendingSteer = false
        )
        assertEquals(AgentGoalVerdictKind.UNVERIFIED, l3StatusNull?.verdict)
    }

    @Test
    fun coreSettingsDomainsAcceptRealisticPositiveTreesAndRejectBareLinks() {
        // display.brightness
        val brightnessSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open display settings and check brightness options")!!
        assertEquals("display.brightness", brightnessSpec.subject)
        assertEquals(listOf("brightness_options"), brightnessSpec.requiredFields)
        val bareDisplay = obs("com.android.settings", 30L, listOf(node(0, "显示与亮度", y = 100)))
        assertTrue(AgentGoalEvidenceVerifier.extractEvidence(brightnessSpec, bareDisplay, emptyList()).isEmpty())
        val brightnessPage = obs(
            "com.android.settings",
            31L,
            listOf(
                node(0, "显示与亮度", y = 100),
                node(1, "屏幕亮度", y = 240),
                node(2, "", y = 300, cls = "android.widget.SeekBar").copy(rangeMin = 0f, rangeMax = 255f, rangeCurrent = 128f),
                node(3, "自动调整亮度", y = 440, cls = "android.widget.Switch", checked = true, checkable = true)
            )
        )
        val brightnessEv = AgentGoalEvidenceVerifier.extractEvidence(brightnessSpec, brightnessPage, emptyList(), observedAtMillis = 1L)
        assertTrue(brightnessEv.single().typedValue.contains("128/255"))
        assertTrue(brightnessEv.single().typedValue.contains("自动调整亮度=true"))

        // sound.ringtone (must precede sound.media_volume and notifications.rules)
        val ringtoneSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open sound settings and inspect ringtone")!!
        assertEquals("sound.ringtone", ringtoneSpec.subject)
        assertEquals(listOf("sound_name"), ringtoneSpec.requiredFields)
        val notifSoundSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open sound settings and check notification sound")!!
        assertEquals("sound.ringtone", notifSoundSpec.subject)
        val ringtoneBare = obs("com.android.settings", 32L, listOf(node(0, "声音与触感", y = 100), node(1, "通知提醒", y = 260)))
        assertTrue(AgentGoalEvidenceVerifier.extractEvidence(ringtoneSpec, ringtoneBare, emptyList()).isEmpty())
        val ringtonePage = obs(
            "com.android.settings",
            33L,
            listOf(
                node(0, "声音与触感", y = 100),
                node(1, "通知提醒", y = 260),
                node(2, "清脆提示音", y = 260),
                node(3, "电话铃声", y = 380).copy(stateDescription = "默认铃声")
            )
        )
        val ringtoneEv = AgentGoalEvidenceVerifier.extractEvidence(ringtoneSpec, ringtonePage, emptyList(), observedAtMillis = 2L)
        assertEquals("通知提醒: 清脆提示音", ringtoneEv.single().typedValue)

        // notifications.rules
        val notifSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open notification settings and inspect alert rules")!!
        assertEquals("notifications.rules", notifSpec.subject)
        assertEquals(listOf("rules"), notifSpec.requiredFields)
        val notifPage = obs(
            "com.android.settings",
            34L,
            listOf(
                node(0, "通知与状态栏", y = 100),
                node(1, "锁屏通知", y = 240),
                node(2, "悬浮通知", y = 340),
                node(3, "桌面角标", y = 440)
            )
        )
        val notifEv = AgentGoalEvidenceVerifier.extractEvidence(notifSpec, notifPage, emptyList(), observedAtMillis = 3L)
        assertTrue(notifEv.single().typedValue.contains("锁屏通知"))

        // accessibility.services
        val accSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open accessibility settings and check enabled services")!!
        assertEquals("accessibility.services", accSpec.subject)
        assertEquals(listOf("services"), accSpec.requiredFields)
        val accPage = obs(
            "com.android.settings",
            35L,
            listOf(
                node(0, "辅助功能", y = 100),
                node(1, "无障碍功能菜单", y = 240),
                node(2, "已下载的应用", y = 360),
                node(3, "“无障碍”按钮", y = 480)
            )
        )
        val accEv = AgentGoalEvidenceVerifier.extractEvidence(accSpec, accPage, emptyList(), observedAtMillis = 4L)
        assertTrue(accEv.single().typedValue.contains("无障碍功能菜单"))

        // device.dnd
        val dndSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open Do Not Disturb settings and check schedule")!!
        assertEquals("device.dnd", dndSpec.subject)
        assertEquals(listOf("schedule_status"), dndSpec.requiredFields)
        val dndBare = obs("com.android.settings", 36L, listOf(node(0, "声音与触感", y = 100), node(1, "勿扰模式", y = 240)))
        assertTrue(AgentGoalEvidenceVerifier.extractEvidence(dndSpec, dndBare, emptyList()).isEmpty())
        val dndPage = obs(
            "com.android.settings",
            37L,
            listOf(
                node(0, "勿扰模式", y = 100),
                node(1, "勿扰模式", y = 240, cls = "android.widget.Switch", checked = false, checkable = true),
                node(2, "定时开启", y = 380),
                node(3, "未启用", y = 380)
            )
        )
        val dndEv = AgentGoalEvidenceVerifier.extractEvidence(dndSpec, dndPage, emptyList(), observedAtMillis = 5L)
        assertTrue(dndEv.single().typedValue.contains("enabled=false"))
        assertTrue(dndEv.single().typedValue.contains("定时开启"))

        // device.privacy_dashboard
        val privacySpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open privacy dashboard and inspect permission usage")!!
        assertEquals("device.privacy_dashboard", privacySpec.subject)
        assertEquals(listOf("permission_usage"), privacySpec.requiredFields)
        val privacyPage = obs(
            "com.android.settings",
            38L,
            listOf(
                node(0, "隐私保护", y = 100),
                node(1, "近7天权限使用记录", y = 220),
                node(2, "位置", y = 340),
                node(3, "麦克风", y = 440),
                node(4, "相机", y = 540)
            )
        )
        val privacyEv = AgentGoalEvidenceVerifier.extractEvidence(privacySpec, privacyPage, emptyList(), observedAtMillis = 6L)
        assertTrue(privacyEv.single().typedValue.contains("近7天权限使用记录"))
        assertTrue(privacyEv.single().typedValue.contains("位置"))

        // bluetooth.adapter with checkable=true, checked=true
        val btSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open Bluetooth settings and check adapter status")!!
        val btTitleOnly = obs("com.android.settings", 39L, listOf(node(0, "蓝牙", y = 100), node(1, "蓝牙", y = 240)))
        assertTrue(AgentGoalEvidenceVerifier.extractEvidence(btSpec, btTitleOnly, emptyList()).isEmpty())
        val btOn = obs(
            "com.android.settings",
            40L,
            listOf(
                node(0, "蓝牙", y = 100),
                node(1, "蓝牙", y = 240, cls = "android.widget.Switch", checked = true, checkable = true)
            )
        )
        val btEv = AgentGoalEvidenceVerifier.extractEvidence(btSpec, btOn, emptyList(), observedAtMillis = 7L)
        assertEquals("true", btEv.single().typedValue)
        assertEquals(AgentGoalVerdictKind.VERIFIED, AgentGoalCompletionJudge.evaluate(AgentGoalJudgeInput(btSpec, btEv)).verdict)
    }

    @Test
    fun remainingDomainsEnforceStrictOrderingControlsAndSsidRedaction() {
        // App notifications details page for Clock must NOT hit clock.tab or notifications.rules.
        val clockNotifSpec = AgentGoalEvidenceVerifier.inferGoalSpec(
            "Open app notifications details page for the Clock app and inspect status"
        )!!
        assertEquals("task.requested_fact", clockNotifSpec.subject)

        // Display sub-page ordering.
        assertEquals("display.refresh_rate", AgentGoalEvidenceVerifier.inferGoalSpec("Open display settings and check refresh rate")?.subject)
        assertEquals("display.font_size", AgentGoalEvidenceVerifier.inferGoalSpec("Open display settings and read font size")?.subject)
        assertEquals("display.dark_mode", AgentGoalEvidenceVerifier.inferGoalSpec("Open display settings and inspect dark mode")?.subject)
        assertEquals("display.sleep_timeout", AgentGoalEvidenceVerifier.inferGoalSpec("Open display settings and check sleep timeout")?.subject)
        assertEquals("display.brightness", AgentGoalEvidenceVerifier.inferGoalSpec("Open display settings and check brightness")?.subject)
        assertEquals("device.hotspot", AgentGoalEvidenceVerifier.inferGoalSpec("Open Wi-Fi hotspot settings and check status")?.subject)

        // system.developer_usb_debugging requires checkable switch, never title alone.
        val usbSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open developer options and inspect USB debugging status")!!
        assertEquals("system.developer_usb_debugging", usbSpec.subject)
        assertEquals(listOf("enabled"), usbSpec.requiredFields)
        val usbTitleOnly = obs("com.android.settings", 41L, listOf(node(0, "开发者选项", y = 100), node(1, "USB 调试", y = 260)))
        assertTrue(AgentGoalEvidenceVerifier.extractEvidence(usbSpec, usbTitleOnly, emptyList()).isEmpty())
        val usbSwitchOff = obs(
            "com.android.settings",
            42L,
            listOf(
                node(0, "开发者选项", y = 100),
                node(1, "USB 调试", y = 260, cls = "android.widget.Switch", checked = false, checkable = true)
            )
        )
        assertEquals("false", AgentGoalEvidenceVerifier.extractEvidence(usbSpec, usbSwitchOff, emptyList()).single().typedValue)
        val l3UsbScoped = AgentGoalEvidenceVerifier.evaluateL3Final(
            goalText = "Open developer options and inspect USB debugging status",
            goalVersion = 1,
            finalText = "ok",
            toolEvidenceSummaries = listOf(
                ToolResultEvidenceItem("device.screen", "SUCCEEDED", "开发者选项 Switch checked=true | USB 调试", "inv-u1")
            ),
            hasHandoff = false,
            handoffHadSideEffects = false,
            handoffReason = null,
            hasNewSucceededToolSinceHandoff = false,
            hasPendingSteer = false
        )
        assertEquals(AgentGoalVerdictKind.UNVERIFIED, l3UsbScoped?.verdict)

        // system.locale rejects bare "更多设置" link.
        val localeSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open language settings and check current locale")!!
        assertEquals("system.locale", localeSpec.subject)
        assertEquals(listOf("locale"), localeSpec.requiredFields)
        assertTrue(AgentGoalEvidenceVerifier.extractEvidence(localeSpec, obs("com.android.settings", 43L, listOf(node(0, "更多设置"))), emptyList()).isEmpty())
        val localePage = obs("com.android.settings", 44L, listOf(node(0, "语言", y = 100), node(1, "简体中文", y = 240)))
        assertEquals("简体中文", AgentGoalEvidenceVerifier.extractEvidence(localeSpec, localePage, emptyList()).single().typedValue)

        // device.default_apps
        val defSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open default apps and check default browser selection")!!
        assertEquals("device.default_apps", defSpec.subject)
        assertEquals(listOf("selection"), defSpec.requiredFields)
        assertTrue(AgentGoalEvidenceVerifier.extractEvidence(defSpec, obs("com.android.settings", 45L, listOf(node(0, "默认应用"))), emptyList()).isEmpty())
        val defPage = obs("com.android.settings", 46L, listOf(node(0, "默认应用", y = 100), node(1, "浏览器", y = 240).copy(stateDescription = "Chrome")))
        assertTrue(AgentGoalEvidenceVerifier.extractEvidence(defSpec, defPage, emptyList()).single().typedValue.contains("Chrome"))

        // display.sleep_timeout
        val sleepSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open display settings and check sleep timeout")!!
        val sleepPage = obs("com.android.settings", 47L, listOf(node(0, "自动息屏", y = 200), node(1, "10分钟", y = 200)))
        assertEquals("10分钟", AgentGoalEvidenceVerifier.extractEvidence(sleepSpec, sleepPage, emptyList()).single().typedValue)

        // system.navigation
        val navSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open system navigation settings and check gesture mode")!!
        assertEquals("system.navigation", navSpec.subject)
        val navPage = obs("com.android.settings", 48L, listOf(node(0, "全面屏手势", y = 200).copy(selected = true), node(1, "经典导航键", y = 340)))
        assertTrue(AgentGoalEvidenceVerifier.extractEvidence(navSpec, navPage, emptyList()).single().typedValue.contains("全面屏手势"))

        // device.screen_time
        val stSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open Digital Wellbeing and read today's screen time")!!
        assertEquals("device.screen_time", stSpec.subject)
        val stPage = obs("com.android.settings", 49L, listOf(node(0, "健康使用设备", y = 100), node(1, "今天 2小时15分钟", y = 260)))
        assertEquals("今天 2小时15分钟", AgentGoalEvidenceVerifier.extractEvidence(stSpec, stPage, emptyList()).single().typedValue)

        // device.vpn
        val vpnSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open VPN settings and list entries")!!
        assertEquals("device.vpn", vpnSpec.subject)
        assertTrue(AgentGoalEvidenceVerifier.extractEvidence(vpnSpec, obs("com.android.settings", 50L, listOf(node(0, "VPN"))), emptyList()).isEmpty())
        val vpnEmpty = obs("com.android.settings", 51L, listOf(node(0, "VPN", y = 100), node(1, "未添加", y = 260)))
        assertEquals("未添加", AgentGoalEvidenceVerifier.extractEvidence(vpnSpec, vpnEmpty, emptyList()).single().typedValue)

        // clock.tab
        val clockSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open Clock app and inspect the Alarm tab")!!
        assertEquals("clock.tab", clockSpec.subject)
        val clockPage = obs("com.android.deskclock", 52L, listOf(node(0, "闹钟", y = 100).copy(selected = true), node(1, "计时器", y = 100)))
        assertEquals("闹钟", AgentGoalEvidenceVerifier.extractEvidence(clockSpec, clockPage, emptyList()).single().typedValue)
        val clockAppInfo = obs("com.android.settings", 53L, listOf(node(0, "应用信息", y = 100), node(1, "时钟", y = 220), node(2, "07:30", y = 320)))
        assertTrue(AgentGoalEvidenceVerifier.extractEvidence(clockSpec, clockAppInfo, emptyList()).isEmpty())

        // device.wifi_connected redacts SSID
        val wifiSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open Wi-Fi settings and inspect connected network status")!!
        assertEquals("device.wifi_connected", wifiSpec.subject)
        val wifiPage = obs(
            "com.android.settings",
            54L,
            listOf(
                node(0, "WLAN", y = 100),
                node(1, "WLAN", y = 220, cls = "android.widget.Switch", checked = true, checkable = true),
                node(2, "SecretOfficeNetwork-5G", y = 340),
                node(3, "已连接", y = 380)
            )
        )
        val wifiEv = AgentGoalEvidenceVerifier.extractEvidence(wifiSpec, wifiPage, emptyList()).single()
        assertTrue(wifiEv.redacted)
        assertFalse("SSID must never appear in typedValue", wifiEv.typedValue.contains("SecretOfficeNetwork"))
        assertEquals("wifi=on, status=connected", wifiEv.typedValue)
    }

    private fun obs(pkg: String, gen: Long, nodes: List<A11yNode>) = GuiObservationSnapshot(
        displayId = 0,
        sessionKey = "test-v3",
        packageName = pkg,
        windowId = 1,
        generation = gen,
        nodes = nodes,
        rawText = nodes.joinToString("\n") { it.text.ifBlank { it.desc } }
    )

    @Test
    fun wave4_batteryModeRejectsBareLabelAndAboutRejectsHyperOsBuild() {
        val modeSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open power saver settings and read mode label")!!
        val batteryPage = obs(
            "com.miui.securitycenter",
            80L,
            listOf(
                node(0, "省电与电池", y = 100),
                node(1, "当前模式", y = 260),
                node(2, "均衡模式", y = 260)
            )
        )
        val bareOnly = AgentGoalEvidenceVerifier.extractEvidence(
            modeSpec,
            obs("com.miui.securitycenter", 81L, listOf(node(0, "当前模式", y = 260))),
            listOf("device.battery_mode.mode_label=当前模式 (d0/w1/g2/mode)")
        )
        assertTrue("Bare 当前模式 label MUST NOT satisfy device.battery_mode: $bareOnly", bareOnly.isEmpty())
        val realMode = AgentGoalEvidenceVerifier.extractEvidence(modeSpec, batteryPage, listOf("当前模式"))
        assertEquals("均衡模式", realMode.single().typedValue)

        val aboutSpec = AgentGoalEvidenceVerifier.inferGoalSpec("Open about-device page and read Android version")!!
        val hyperOsOnly = obs(
            "com.android.settings",
            82L,
            listOf(
                node(0, "4.0.6.0 , 有新版本", y = 100),
                node(1, "OS版本", y = 240),
                node(2, "4.0.6.0.XPYCNXM.D01", y = 240)
            )
        )
        assertTrue(
            "HyperOS build MUST NOT satisfy Android version: ${AgentGoalEvidenceVerifier.extractEvidence(aboutSpec, hyperOsOnly, listOf("4.0.6.0 , 有新版本"))}",
            AgentGoalEvidenceVerifier.extractEvidence(aboutSpec, hyperOsOnly, listOf("4.0.6.0 , 有新版本")).isEmpty()
        )
        val androidVerPage = obs(
            "com.android.settings",
            83L,
            listOf(node(0, "Android 版本", y = 200), node(1, "Android 17", y = 200))
        )
        assertEquals(
            "Android 17",
            AgentGoalEvidenceVerifier.extractEvidence(aboutSpec, androidVerPage, emptyList()).single().typedValue
        )
    }

    private fun node(
        index: Int,
        text: String,
        desc: String = "",
        cls: String = "android.widget.TextView",
        x: Int = 0,
        y: Int = 0,
        w: Int = 100,
        h: Int = 50,
        clickable: Boolean = false,
        input: Boolean = false,
        checked: Boolean = false,
        checkable: Boolean? = null
    ) = A11yNode(
        index = index,
        depth = 0,
        text = text,
        desc = desc,
        cls = cls,
        rect = A11yRect(x, y, w, h),
        clickable = clickable,
        input = input,
        checked = checked,
        selected = false,
        scrollable = false,
        password = false,
        redacted = false,
        ref = A11yNodeRef(1L, index),
        checkable = checkable
    )
}
