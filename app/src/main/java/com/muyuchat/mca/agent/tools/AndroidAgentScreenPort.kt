package com.muyuchat.mca.agent.tools

import com.muyuchat.core.dsh.a11y.android.DshA11yController
import com.muyuchat.core.dsh.a11y.policy.A11yCommand
import com.muyuchat.core.dsh.a11y.policy.A11yCoord
import com.muyuchat.core.dsh.a11y.policy.A11yInputResult
import com.muyuchat.core.dsh.a11y.policy.A11yLimits
import com.muyuchat.core.dsh.a11y.policy.A11yOutcome
import com.muyuchat.core.dsh.a11y.policy.A11yRejection
import com.muyuchat.core.dsh.a11y.policy.A11yScrollDirection
import com.muyuchat.core.dsh.a11y.policy.A11yScrollResult
import com.muyuchat.core.dsh.a11y.policy.A11yTapResult
import com.muyuchat.core.dsh.a11y.policy.A11yTreeSnapshot
import com.muyuchat.core.dsh.a11y.policy.A11yTreePolicy
import com.muyuchat.core.dsh.contract.capability.DshCapabilityErrorCode
import org.json.JSONArray
import org.json.JSONObject

/**
 * Production [AgentScreenPort]: the agent's `device.screen` tool over the *existing* accessibility
 * engine.
 *
 * The port is deliberately thin. `DshA11yController` already owns every hard part — the enabled
 * service, main-looper dispatch, per-command timeouts, node-ref staleness, gesture bookkeeping and
 * the caps — and the DSH capability lane calls exactly the same object. Re-implementing any of that
 * here would create a second tapper that could disagree with the first, so each action is mapped to
 * one [A11yCommand] and the typed [A11yOutcome] is translated into the tool's three outcomes.
 *
 * Command mapping:
 * | tool action            | a11y command                                  |
 * |------------------------|-----------------------------------------------|
 * | `read`                 | [A11yCommand.Dump]                            |
 * | `tap` with text        | [A11yCommand.Tap] with `text` (matched+clicked)|
 * | `tap` with x/y         | [A11yCommand.Tap] with pixel [A11yCoord]      |
 * | `input`                | [A11yCommand.Input] (no clipboard paste)       |
 * | `scroll`               | [A11yCommand.Scroll] up/down by `forward`     |
 * | `back`                 | [A11yCommand.Back]                            |
 * | `home`                 | [A11yCommand.Home]                            |
 *
 * Honesty rules kept from the controller's own contract:
 *  - a disabled service is [AgentScreenOutcome.ServiceDisabled], never a fake success;
 *  - a tap that found no clickable node is a failure **unless** a nearby candidate can be described:
 *    then it is an [AgentScreenOutcome.Observed] that reports "nothing was tapped" plus the ranked
 *    candidates, so the model can choose instead of guessing coordinates. The fallback never taps on
 *    its own — picking a "close enough" control would be an unapproved side effect on a real phone;
 *  - nothing here invents a result when the engine refuses.
 */
class AndroidAgentScreenPort internal constructor(
    /**
     * The accessibility engine, expressed as one command function.
     *
     * A seam rather than a direct `DshA11yController` reference: the controller is a final
     * Android-service singleton, so without this the whole mapping — including the screenshot
     * fallback — could only be tested on a device. Production passes the process singleton.
     */
    private val engineProvider: () -> AgentScreenEngine = {
        agentScreenEngine(DshA11yController.instance)
    },
    /** Renders the captured tree as model-facing text; kept as a seam for the same reason. */
    private val snapshotParser: (List<com.muyuchat.core.dsh.a11y.policy.A11yNode>) -> String =
        ::renderSnapshotText,
    /**
     * Encodes screenshot bytes into a `data:` URL. Production is [encodeScreenshotForModel]; a test
     * injects the same shape with a fake so no `Bitmap` decode is needed.
     */
    // 默认走"逐级降采样直到装进模型预算"的编码：默认档位（1024px/q70）产出十万字符量级，
    // 远大于工具结果的 8 KB 预算，直接用等于永远不发图（见 encodeScreenshotForModelWithin）。
    private val encodeImage: (ByteArray) -> String? = { bytes ->
        encodeScreenshotForModelWithin(bytes, MAX_IMAGE_DATA_URL_CHARS)
    },
    /** Reads the PNG the capture wrote. Returns null when the file is gone or unreadable. */
    private val readScreenshot: (String) -> ByteArray? = ::readScreenshotBytes,
    /**
     * Starts another app. A seam for the same reason as [engineProvider]: this class has no Context,
     * and launching is plain `PackageManager` work that needs no accessibility tree. Defaults to an
     * honest failure so fixtures stay honest instead of pretending a launch happened.
     */
    private val launchApp: (String) -> AgentScreenOutcome = {
        AgentScreenOutcome.Failed("this host has no app launcher")
    },
    /**
     * OCR 兜底引擎；默认为 [com.muyuchat.mca.agent.screen.AgentOcrEngine.None]。
     *
     * ## 为什么默认是"没有引擎"而不是"有引擎但返回空"
     *
     * 引擎选型还等产品拍板（`docs/proposals/OCR_DEPENDENCY_SELECTION.md`），所以这里先只留接入口。
     * 默认 `None` 使**行为与今天完全一致**——读屏不额外多做一次推理，刚修好的 ~80ms 工具时延不受影响。
     *
     * ## 什么时候才会用它
     *
     * 只在无障碍树读不到文字时（见 [com.muyuchat.mca.agent.screen.AgentOcrFallbackPolicy]）。
     * WebView / 自绘 Canvas / 纯图片界面这类场景，树里没有 text 节点，OCR 是唯一的补救。
     */
    private val ocrEngine: com.muyuchat.mca.agent.screen.AgentOcrEngine =
        com.muyuchat.mca.agent.screen.AgentOcrEngine.None,
    /**
     * 当前模型能否**看见图片**。
     *
     * ## 为什么需要这个开关
     *
     * 2026-11-13 实测：视觉能力只存在于云端模型（`cloudConfig.supportsVision`），**本地模型完全不接受图像**——
     * `McaAgentLocalModelAdapter` 收的是纯文本 `AgentModelRequest`，没有任何图片通道。
     *
     * 而 `screenshot` 动作在本地模型下会产出约 8000 字符的 base64（[MAX_IMAGE_DATA_URL_CHARS]，
     * 占 16 KiB 工具结果预算的一半）。对看不见图的模型来说这是**纯损耗**：既不给任何视觉信息，
     * 又把预算浪费在无意义字符上，还会挤掉真正有用的文本。
     *
     * 所以默认 `false`：本地模型下 `screenshot` 只返回文本与一句诚实说明。
     * 云端视觉模型由组合根注入 `true`，行为回到今天的样子。
     */
    private val modelAcceptsImages: () -> Boolean = { false },
    /**
     * 用户是否正在自己操作屏幕。
     *
     * ## 为什么是"拒绝改屏动作"而不是"暂停 run"
     *
     * 暂停 run 会让用户看到"Agent 莫名其妙停了"——那是新的抱怨来源。而拒绝一次改屏动作
     * 只是把"现在不能动手"告诉模型，模型可以等、可以问、可以改用只读动作。
     * **决定权留在上层**，而不是让一层启发式直接改变 run 的状态。
     *
     * 只读动作（`read` / `screenshot`）永远不受影响：看屏幕不会和用户抢操作。
     */
    private val userTakeoverActive: () -> Boolean = { false },
    /**
     * Optional injected candidate resolver seam (e.g. wired to `AgentKernelOperators` by the
     * composition root) so this port never depends directly on `agent/kernel`.
     * Defaults to [AgentScreenTargetResolver.disambiguate].
     */
    private val guiCandidatesResolver: ((
        generation: Long,
        target: ScreenTarget,
        nodes: List<com.muyuchat.core.dsh.a11y.policy.A11yNode>
    ) -> List<ScreenCandidate>)? = null,
    /**
     * Optional injected page-diff verifier seam (e.g. wired to `AgentKernelOperators` by the
     * composition root). Defaults to [AgentScreenPageTracker.verifyAction].
     */
    private val pageDiffVerifier: ((
        before: ScreenPageSnapshot,
        after: ScreenPageSnapshot,
        condition: ScreenActionCondition,
        preserveTimeAndNumbers: Boolean
    ) -> ActionVerification)? = null,
    /** Provides the display id recorded in per-session [ScreenPageSnapshot] instances. */
    private val displayIdProvider: () -> Int = { 0 },
    /** Per-session tracker factory; never shared globally across unrelated tasks. */
    private val trackerFactory: () -> AgentScreenPageTracker = { AgentScreenPageTracker() },
    /**
     * When true, legacy [act] calls also capture before/after snapshots and run the page tracker.
     * Defaults to false so bare [act] callers (and existing hit-without-dump tests) do not pay
     * for an extra tree dump; [actInSession] always tracks transitions.
     */
    private val trackPageTransitions: Boolean = false,
    /**
     * Optional injected page-differ seam used for duplicate-observation compression and page
     * transition diffing. Defaults to [AgentScreenPageTracker.diff].
     */
    private val pageDiffer: ((
        before: ScreenPageSnapshot,
        after: ScreenPageSnapshot,
        preserveTimeAndNumbers: Boolean
    ) -> ScreenPageDiffResult)? = null,
    /**
     * Optional bounded post-action poll policy for transition settling. Defaults to [PostActionWaitPolicy.NONE]
     * so deterministic unit tests do not trigger extra tree dumps; production hosts can enable
     * [PostActionWaitPolicy.BOUNDED_DEFAULT].
     */
    private val postActionWaitPolicy: PostActionWaitPolicy = PostActionWaitPolicy.NONE,
    /**
     * Optional event-driven page-change waiter (wired to `DshA11yController.awaitPageChange` in
     * production). When supplied, [captureAfterSnapshot] waits for real accessibility events
     * before falling back to bounded polling.
     */
    private val pageChangeWaiter: (suspend (
        afterPackage: String,
        afterWindowId: Int,
        timeoutMillis: Long
    ) -> Boolean)? = null
) : AgentScreenPort {

    private val sessionTrackers = java.util.concurrent.ConcurrentHashMap<String, AgentScreenPageTracker>()
    private val sessionSnapshots = java.util.concurrent.ConcurrentHashMap<String, ArrayDeque<ScreenPageSnapshot>>()
    private val lastGuiResults = java.util.concurrent.ConcurrentHashMap<String, GuiOutcomeMeta>()

    /** Returns the most recent structured GUI outcome recorded for [sessionKey], if any. */
    fun lastGuiResult(sessionKey: String): GuiOutcomeMeta? = lastGuiResults[sessionKey]

    /** Returns the latest captured [ScreenPageSnapshot] for [sessionKey], if any. */
    internal fun latestGuiSnapshot(sessionKey: String): ScreenPageSnapshot? = latestSnapshot(sessionKey)

    internal fun snapshotHistorySize(sessionKey: String): Int {
        val history = sessionSnapshots[sessionKey] ?: return 0
        return synchronized(history) { history.size }
    }

    override fun closeSession(sessionKey: String) {
        sessionTrackers.remove(sessionKey)?.clear()
        sessionSnapshots.remove(sessionKey)
        lastGuiResults.remove(sessionKey)
    }

    fun close() {
        val keys = (sessionTrackers.keys + sessionSnapshots.keys + lastGuiResults.keys).distinct()
        keys.forEach(::closeSession)
    }

    private fun pushSnapshot(sessionKey: String, snapshot: ScreenPageSnapshot) {
        val history = sessionSnapshots.computeIfAbsent(sessionKey) { ArrayDeque() }
        synchronized(history) {
            while (history.size >= MAX_SESSION_SNAPSHOT_HISTORY) {
                history.removeFirst()
            }
            history.addLast(snapshot)
        }
    }

    private fun latestSnapshot(sessionKey: String): ScreenPageSnapshot? {
        val history = sessionSnapshots[sessionKey] ?: return null
        return synchronized(history) { history.lastOrNull() }
    }

    override suspend fun act(action: AgentScreenAction): AgentScreenOutcome =
        executeAction(
            sessionKey = DEFAULT_LOCAL_SESSION_KEY,
            action = action,
            trackTransition = trackPageTransitions,
            expectedCondition = null,
            isSideEffecting = false,
            goal = ""
        )

    override suspend fun actInSession(
        sessionKey: String,
        action: AgentScreenAction,
        expectedCondition: ScreenActionCondition?,
        isSideEffecting: Boolean,
        goal: String
    ): AgentScreenOutcome = executeAction(
        sessionKey = sessionKey.ifBlank { DEFAULT_LOCAL_SESSION_KEY },
        action = action,
        trackTransition = true,
        expectedCondition = expectedCondition,
        isSideEffecting = isSideEffecting,
        goal = goal
    )

    private suspend fun executeAction(
        sessionKey: String,
        action: AgentScreenAction,
        trackTransition: Boolean,
        expectedCondition: ScreenActionCondition?,
        isSideEffecting: Boolean,
        goal: String
    ): AgentScreenOutcome {
        // Read-only actions and explicit app launches always proceed: sending "open settings" in
        // chat produces content-change events right before LaunchApp runs, so blocking LaunchApp
        // on the takeover heuristic would falsely reject user-requested launches.
        if (action.changesScreen() && userTakeoverActive()) {
            if (action !is AgentScreenAction.LaunchApp) {
                if (trackTransition) {
                    val sig = latestSnapshot(sessionKey)
                        ?.let { AgentScreenPageTracker.pageSignature(it, preserveTimeAndNumbers = false) }
                        .orEmpty()
                    lastGuiResults[sessionKey] = GuiOutcomeMeta(
                        outcome = GuiActionOutcome.TAKEOVER_REQUIRED,
                        directive = RecoveryDirective.USER_TAKEOVER,
                        noProgressCount = 0,
                        cycleDetected = false,
                        pageChanged = false,
                        pageSignature = sig,
                        evidenceIndices = emptyList(),
                        reason = "user_takeover_active"
                    )
                }
                return AgentScreenOutcome.Failed(USER_TAKEOVER_REFUSAL)
            }
        }
        val engine = engineProvider()
        val beforeSnapshot = if (trackTransition && action.changesScreen()) {
            latestSnapshot(sessionKey) ?: captureSnapshot(engine, sessionKey)?.also {
                pushSnapshot(sessionKey, it)
            }
        } else {
            null
        }
        val outcome = when (action) {
            AgentScreenAction.ReadScreen -> readScreen(
                engine,
                withImage = false,
                sessionKey = sessionKey,
                recordSnapshot = trackTransition,
                goal = goal
            )
            AgentScreenAction.ReadScreenshot -> readScreen(
                engine,
                withImage = true,
                sessionKey = sessionKey,
                recordSnapshot = trackTransition,
                goal = goal
            )
            is AgentScreenAction.Tap -> tap(engine, action, sessionKey = sessionKey, recordSnapshot = trackTransition)
            is AgentScreenAction.InputText -> inputText(engine, action.text)
            is AgentScreenAction.Scroll -> scroll(engine, action, beforeSnapshot ?: latestSnapshot(sessionKey))
            AgentScreenAction.GlobalBack -> globalAction(engine, A11yCommand.Back, "back")
            AgentScreenAction.GlobalHome -> globalAction(engine, A11yCommand.Home, "home")
            is AgentScreenAction.LaunchApp -> launchApp(action.target)
            is AgentScreenAction.Rejected -> AgentScreenOutcome.Failed(action.reason)
        }
        if (!trackTransition || !action.changesScreen() || outcome !is AgentScreenOutcome.Observed) {
            return outcome
        }
        if (beforeSnapshot == null || outcome.skipTransitionTracking) {
            return outcome
        }
        val afterSnapshot = captureAfterSnapshot(
            engine = engine,
            sessionKey = sessionKey,
            beforeSnapshot = beforeSnapshot,
            action = action,
            expectedCondition = expectedCondition,
            goal = goal
        )
        if (afterSnapshot != null) {
            pushSnapshot(sessionKey, afterSnapshot)
        } else if (!isSideEffecting) {
            val staleSig = AgentScreenPageTracker.pageSignature(
                beforeSnapshot,
                AgentScreenPageTracker.goalReferencesTimeOrNumber(goal)
            )
            val staleMeta = GuiOutcomeMeta(
                outcome = GuiActionOutcome.STALE_SCREEN,
                directive = RecoveryDirective.CONTINUE,
                noProgressCount = 0,
                cycleDetected = false,
                pageChanged = false,
                pageSignature = staleSig,
                evidenceIndices = emptyList(),
                reason = "after_snapshot_unavailable"
            )
            lastGuiResults[sessionKey] = staleMeta
            return outcome.copy(guiMeta = staleMeta)
        }
        val effectiveAfter = afterSnapshot ?: ScreenPageSnapshot(
            displayId = beforeSnapshot.displayId,
            sessionKey = sessionKey,
            packageName = "",
            generation = beforeSnapshot.generation + 1L,
            nodes = emptyList()
        )
        val condition = expectedCondition ?: defaultConditionFor(action)
        val preserve = AgentScreenPageTracker.goalReferencesTimeOrNumber(goal)
        val customDiff = pageDiffer?.invoke(beforeSnapshot, effectiveAfter, preserve)
        val launchNameUnchanged = action is AgentScreenAction.LaunchApp &&
            condition is ScreenActionCondition.PageChanged &&
            condition.targetText.isNullOrBlank() &&
            beforeSnapshot.packageName.isNotBlank() &&
            effectiveAfter.packageName.isNotBlank() &&
            effectiveAfter.packageName == beforeSnapshot.packageName &&
            !AgentScreenPageTracker.containsTargetText(effectiveAfter.nodes, action.target)
        val customPageDiffVerifier: ((
            ScreenPageSnapshot,
            ScreenPageSnapshot,
            ScreenActionCondition,
            Boolean
        ) -> ActionVerification)? = if (launchNameUnchanged) {
            { _, _, _, _ ->
                ActionVerification(
                    status = ActionVerificationStatus.NOT_SATISFIED,
                    evidenceIndices = emptyList(),
                    reason = "launch_did_not_change_foreground",
                    pageChanged = (customDiff as? ScreenPageDiffResult.Diff)?.pageChanged ?: false
                )
            }
        } else if (
            customDiff != null &&
            condition is ScreenActionCondition.PageChanged &&
            condition.targetText.isNullOrBlank()
        ) {
            { _, after, _, _ ->
                when (customDiff) {
                    is ScreenPageDiffResult.SessionMismatch -> ActionVerification(
                        status = ActionVerificationStatus.UNKNOWN,
                        evidenceIndices = emptyList(),
                        reason = "session_mismatch",
                        pageChanged = false
                    )
                    is ScreenPageDiffResult.Diff -> when {
                        after.nodes.isEmpty() -> ActionVerification(
                            status = ActionVerificationStatus.UNKNOWN,
                            evidenceIndices = emptyList(),
                            reason = "empty_after_snapshot",
                            pageChanged = customDiff.pageChanged
                        )
                        customDiff.pageChanged -> ActionVerification(
                            status = ActionVerificationStatus.SATISFIED,
                            evidenceIndices = (customDiff.changedIndices + customDiff.addedIndices)
                                .distinct()
                                .sorted()
                                .take(AgentScreenTargetResolver.MAX_CANDIDATES),
                            reason = "page_changed",
                            pageChanged = true
                        )
                        else -> ActionVerification(
                            status = ActionVerificationStatus.NOT_SATISFIED,
                            evidenceIndices = emptyList(),
                            reason = "page_unchanged",
                            pageChanged = false
                        )
                    }
                }
            }
        } else {
            null
        }
        val effectiveVerifier = pageDiffVerifier ?: customPageDiffVerifier
        val recorded = trackerFor(sessionKey).recordStep(
            targetKey = targetKeyFor(action),
            actionKey = actionKeyFor(action),
            before = beforeSnapshot,
            after = effectiveAfter,
            condition = condition,
            goal = goal,
            isSideEffecting = isSideEffecting,
            verifyActionFn = effectiveVerifier
        )
        val effectivePageSig = (customDiff as? ScreenPageDiffResult.Diff)?.afterSignature ?: recorded.afterSignature
        val meta = GuiOutcomeMeta(
            outcome = classifyOutcome(recorded, isSideEffecting),
            directive = recorded.directive,
            noProgressCount = recorded.noProgressCount,
            cycleDetected = recorded.cycleDetected,
            pageChanged = recorded.verification.pageChanged,
            pageSignature = effectivePageSig,
            evidenceIndices = recorded.verification.evidenceIndices,
            reason = recorded.verification.reason
        )
        lastGuiResults[sessionKey] = meta
        return outcome.copy(
            text = outcome.text + formatStepOutcomeNote(recorded),
            guiMeta = meta
        )
    }

    private fun trackerFor(sessionKey: String): AgentScreenPageTracker =
        sessionTrackers.computeIfAbsent(sessionKey) { trackerFactory() }

    private suspend fun captureAfterSnapshot(
        engine: AgentScreenEngine,
        sessionKey: String,
        beforeSnapshot: ScreenPageSnapshot,
        action: AgentScreenAction,
        expectedCondition: ScreenActionCondition?,
        goal: String
    ): ScreenPageSnapshot? {
        if (pageChangeWaiter != null) {
            pageChangeWaiter.invoke(beforeSnapshot.packageName, beforeSnapshot.windowId, 900L)
        }
        val intervals = postActionWaitPolicy.pollIntervalsMillis
        val effectiveIntervals = when {
            intervals.isEmpty() -> emptyList()
            action is AgentScreenAction.LaunchApp -> listOf(200L, 350L, 500L, 700L)
            pageChangeWaiter != null -> intervals.take(2)
            else -> intervals
        }
        var first = captureSnapshot(engine, sessionKey)
        if (first == null) {
            for (waitMs in effectiveIntervals) {
                kotlinx.coroutines.delay(waitMs)
                first = captureSnapshot(engine, sessionKey)
                if (first != null) break
            }
        }
        var latest: ScreenPageSnapshot = first ?: return null
        if (intervals.isEmpty()) return latest
        val preserve = AgentScreenPageTracker.goalReferencesTimeOrNumber(goal)
        val condition = expectedCondition ?: defaultConditionFor(action)
        val beforeSig = AgentScreenPageTracker.pageSignature(beforeSnapshot, preserve)
        for (waitMs in effectiveIntervals) {
            val settled = when (condition) {
                is ScreenActionCondition.AppForeground ->
                    latest.packageName == condition.packageName.trim()
                else ->
                    latest.packageName != beforeSnapshot.packageName ||
                        AgentScreenPageTracker.pageSignature(latest, preserve) != beforeSig
            }
            if (settled) return latest
            kotlinx.coroutines.delay(waitMs)
            latest = captureSnapshot(engine, sessionKey) ?: return latest
        }
        return latest
    }

    private suspend fun captureSnapshot(
        engine: AgentScreenEngine,
        sessionKey: String
    ): ScreenPageSnapshot? {
        val dump = engine.execute(A11yCommand.Dump) as? A11yOutcome.Dump ?: return null
        return toPageSnapshot(dump.snapshot, sessionKey)
    }

    private fun toPageSnapshot(
        snapshot: A11yTreeSnapshot,
        sessionKey: String
    ): ScreenPageSnapshot {
        val providerDisplayId = displayIdProvider()
        val resolvedDisplayId = if (providerDisplayId != 0) {
            providerDisplayId
        } else {
            snapshot.nodes.firstOrNull { it.displayId > 0 }?.displayId ?: 0
        }
        return ScreenPageSnapshot(
            displayId = resolvedDisplayId,
            sessionKey = sessionKey,
            packageName = snapshot.packageName,
            generation = snapshot.generation,
            nodes = snapshot.nodes,
            windowId = snapshot.windowId
        )
    }

    /**
     * Observe the screen, optionally with pixels.
     *
     * Degradation is intentional and ordered, because "cannot see" must never be reported as a
     * failed observation when *some* observation succeeded:
     *  1. the tree is always read (text is the cheap, reliable half);
     *  2. when [withImage] is set (the `screenshot` action), one capture is attempted — no image,
     *     an unreadable file, a codec `null`, or an image too large for the tool-result budget all
     *     keep the text and add an honest note instead of failing;
     *  3. only when the tree *and* the image are both unavailable does the call fail.
     */
    private suspend fun readScreen(
        engine: AgentScreenEngine,
        withImage: Boolean,
        sessionKey: String = DEFAULT_LOCAL_SESSION_KEY,
        recordSnapshot: Boolean = false,
        goal: String = ""
    ): AgentScreenOutcome {
        var text: String? = null
        var treeFailure: String? = null
        var readMeta: GuiOutcomeMeta? = null
        var duplicateUnchanged = false
        var capturedSnapshot: ScreenPageSnapshot? = null
        when (val outcome = engine.execute(A11yCommand.Dump)) {
            is A11yOutcome.Dump -> {
                if (recordSnapshot) {
                    val previous = latestSnapshot(sessionKey)
                    val current = toPageSnapshot(outcome.snapshot, sessionKey)
                    capturedSnapshot = current
                    pushSnapshot(sessionKey, current)
                    val preserve = AgentScreenPageTracker.goalReferencesTimeOrNumber(goal)
                    val diffFn = pageDiffer ?: AgentScreenPageTracker::diff
                    val meta = if (previous != null) {
                        when (val diff = diffFn(previous, current, preserve)) {
                            is ScreenPageDiffResult.Diff -> {
                                duplicateUnchanged = !diff.pageChanged
                                GuiOutcomeMeta(
                                    outcome = GuiActionOutcome.SATISFIED,
                                    directive = RecoveryDirective.CONTINUE,
                                    noProgressCount = 0,
                                    cycleDetected = false,
                                    pageChanged = diff.pageChanged,
                                    pageSignature = diff.afterSignature,
                                    evidenceIndices = (diff.changedIndices + diff.addedIndices)
                                        .distinct()
                                        .sorted()
                                        .take(AgentScreenTargetResolver.MAX_CANDIDATES),
                                    reason = if (diff.pageChanged) "page_observed" else "duplicate_observation_unchanged"
                                )
                            }
                            is ScreenPageDiffResult.SessionMismatch -> GuiOutcomeMeta(
                                outcome = GuiActionOutcome.STALE_SCREEN,
                                directive = RecoveryDirective.CONTINUE,
                                noProgressCount = 0,
                                cycleDetected = false,
                                pageChanged = false,
                                pageSignature = AgentScreenPageTracker.pageSignature(current, preserve),
                                evidenceIndices = emptyList(),
                                reason = "session_mismatch"
                            )
                        }
                    } else {
                        GuiOutcomeMeta(
                            outcome = GuiActionOutcome.SATISFIED,
                            directive = RecoveryDirective.CONTINUE,
                            noProgressCount = 0,
                            cycleDetected = false,
                            pageChanged = true,
                            pageSignature = AgentScreenPageTracker.pageSignature(current, preserve),
                            evidenceIndices = emptyList(),
                            reason = "page_observed"
                        )
                    }
                    readMeta = meta
                    lastGuiResults[sessionKey] = meta
                }
                text = snapshotParser(outcome.snapshot.nodes)
            }
            is A11yOutcome.Rejected -> {
                // A disabled service cannot capture either, so it is reported once, unchanged,
                // instead of spending a second refused command.
                if (outcome.rejection.code == DshCapabilityErrorCode.NOT_ENABLED) {
                    return AgentScreenOutcome.ServiceDisabled
                }
                treeFailure = outcome.rejection.message
            }

            else -> treeFailure = "the accessibility engine returned no screen"
        }
        if (!withImage) {
            // OCR 兜底：只有树读不到文字、且装了引擎时才多跑一次识别。
            //
            // 严格触发（`AgentOcrFallbackPolicy`）是刻意的：2026-11-12 刚把工具时延从 30 秒修到
            // ~80ms，每次读屏都加一次推理会立刻吃掉那个改进。默认引擎是 `None`，所以今天的行为
            // 与引入这条路之前完全一致。
            if (com.muyuchat.mca.agent.screen.AgentOcrFallbackPolicy.shouldFallBack(
                    treeText = text,
                    treeFailed = treeFailure != null
                ) && ocrEngine.available
            ) {
                val bytes = capturePngBytes(engine)
                if (bytes != null) {
                    // OCR 是**兜底**，它坏掉不能让整次读屏从"树读不到"升级成"工具坏了"。
                    // 引擎实现（ML Kit / PP-OCR）各有自己的失败方式（模型未下载、许可未接受、
                    // 推理 OOM），所以在接缝处统一兜住，降级为"没有 OCR 文本"。
                    //
                    // **但取消不是失败**：`recognize` 是 suspend 函数，工具调用被取消时
                    // `runCatching` 会把 CancellationException 吞成"没认出字"。
                    // 与 `AgentTraceBubble` / `RoomAgentTraceLoader` 同一口径。
                    val recognized = try {
                        ocrEngine.recognize(bytes)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        emptyList()
                    }.filter { it.isNotBlank() }
                    if (recognized.isNotEmpty()) {
                        return AgentScreenOutcome.Observed(
                            recognized.joinToString("\n") +
                                "\n(these lines come from screenshot OCR: the accessibility tree had no readable text)"
                        )
                    }
                }
            }
            // 空串不等于"读到了"：`Observed("")` 会把"什么都没看到"包装成一次成功的观测，
            // 让模型以为界面确实是空的。这与本文件既有的诚实降级口径相反。
            return text?.takeIf { it.isNotBlank() }?.let { raw ->
                val formatted = if (duplicateUnchanged && readMeta != null) {
                    compressDuplicateObservation(raw, capturedSnapshot, readMeta)
                } else {
                    raw
                }
                AgentScreenOutcome.Observed(formatted, guiMeta = readMeta)
            } ?: AgentScreenOutcome.Failed(treeFailure ?: "the accessibility engine returned no screen")
        }
        // 模型看不见图时不必抓图：省下一次截图 IPC、一次 PNG 读取与一次 base64 编码，
        // 而且那条 data URL 只会白白吃掉一半工具结果预算（见 modelAcceptsImages 的说明）。
        if (!modelAcceptsImages()) {
            val textValue = text
            return when {
                textValue != null && textValue.isNotBlank() -> AgentScreenOutcome.Observed(
                    textValue + IMAGE_MODEL_UNAVAILABLE_NOTE,
                    null,
                    guiMeta = readMeta
                )
                else -> AgentScreenOutcome.Failed(
                    listOfNotNull(
                        treeFailure,
                        "the screen cannot be captured: this model does not accept images"
                    ).distinct().joinToString("; ")
                )
            }
        }
        val image = captureImageDataUrl(engine)
        // 空串不算"读到了"：`Observed` 的契约写明 `text` 永不为空，把空串当成功会让模型
        // 以为界面确实是空的。这里与 `!withImage` 分支同一口径。
        val textValue = text?.takeIf { it.isNotBlank() }
        return when {
            textValue != null && image.dataUrl != null ->
                AgentScreenOutcome.Observed(textValue, image.dataUrl, guiMeta = readMeta)

            textValue != null -> AgentScreenOutcome.Observed(
                textValue + image.fallbackNote(),
                null,
                guiMeta = readMeta
            )

            image.dataUrl != null -> AgentScreenOutcome.Observed(
                "The accessibility tree is not readable, so this observation is the image only." +
                    image.fallbackNote(includeText = false),
                image.dataUrl,
                guiMeta = readMeta
            )

            // Neither half produced anything: this is the only genuinely failed observation.
            else -> AgentScreenOutcome.Failed(
                listOfNotNull(treeFailure, image.reason).distinct().joinToString("; ")
                    .ifBlank { "the screen could not be read" }
            )
        }
    }

    /**
     * 只为 OCR 抓一次原始 PNG 字节。
     *
     * 与 [captureImageDataUrl] 的区别：**不做 base64 编码、不检查模型的 16 KiB 预算**。
     * OCR 的输入是本机引擎，字节直接给它最省事；而那个预算限制针对"把图发给模型"，
     * 在这里套用反而会让一张大截图既发不出模型、也识别不了。
     */
    private suspend fun capturePngBytes(engine: AgentScreenEngine): ByteArray? {
        val outcome = engine.execute(A11yCommand.Screenshot(grid = 0, displayId = 0))
        val path = (outcome as? A11yOutcome.Screenshot)?.result?.path ?: return null
        return readScreenshot(path)
    }

    /** One screenshot attempt, reduced to "a usable data URL or why not". */
    private suspend fun captureImageDataUrl(engine: AgentScreenEngine): ImageAttempt {
        val outcome = engine.execute(A11yCommand.Screenshot(grid = 0, displayId = 0))
        val screenshot = when (outcome) {
            is A11yOutcome.Screenshot -> outcome.result
            is A11yOutcome.Rejected -> return ImageAttempt(null, outcome.rejection.message)
            else -> return ImageAttempt(null, "the screenshot did not complete")
        }
        val bytes = readScreenshot(screenshot.path)
            ?: return ImageAttempt(null, "the screenshot file could not be read")
        val dataUrl = encodeImage(bytes)
            ?: return ImageAttempt(null, "the screenshot could not be encoded for the model")
        if (dataUrl.length > MAX_IMAGE_DATA_URL_CHARS) {
            // The tool-result envelope has a 16 KiB model budget; an image that does not fit would
            // replace the whole observation with a truncation note, so the image is dropped here
            // while the text half still reaches the model.
            return ImageAttempt(null, "the screenshot is too large to send with this result")
        }
        return ImageAttempt(dataUrl, null)
    }

    private data class ImageAttempt(val dataUrl: String?, val reason: String?) {
        fun fallbackNote(includeText: Boolean = true): String = when {
            reason == null -> ""
            includeText -> "\n(screenshot unavailable: $reason)"
            else -> " (screenshot unavailable: $reason)"
        }
    }

    /**
     * A tap carries either a control's text or a point. Both go through one [A11yCommand.Tap]:
     * the controller matches text against the live tree (falling back to a gesture at the matched
     * node's centre) and dispatches a gesture at a pixel target.
     */
    private suspend fun tap(
        engine: AgentScreenEngine,
        action: AgentScreenAction.Tap,
        sessionKey: String = DEFAULT_LOCAL_SESSION_KEY,
        recordSnapshot: Boolean = false
    ): AgentScreenOutcome {
        val hasText = action.text.isNotBlank()
        val hasPoint = action.x >= 0 && action.y >= 0
        if (!hasText && !hasPoint) {
            return AgentScreenOutcome.Failed("tap needs x/y or the text of a control")
        }
        val command = A11yCommand.Tap(
            text = action.text.takeIf { hasText },
            desc = null,
            target = if (hasPoint) A11yCoord.Pixels(action.x, action.y) else null,
            ref = null,
            expectedPackage = null
        )
        return when (val outcome = engine.execute(command)) {
            is A11yOutcome.Tap -> {
                val result = outcome.result
                // A text tap that matched nothing is the case this self-rescue exists for: the
                // model named a control the tree could not match verbatim (a partial label, a
                // differently-worded goal, a self-drawn row). Instead of a bare failure it gets the
                // ranked candidate list, so it can pick an index or tap a coordinate.
                if (result.found || !hasText) {
                    tapResult(result)
                } else {
                    tapMissWithCandidates(engine, action.text, result, sessionKey, recordSnapshot)
                }
            }

            is A11yOutcome.Rejected -> rejected(outcome.rejection)
            else -> AgentScreenOutcome.Failed("the tap did not complete")
        }
    }

    /**
     * What to report when a text tap found no control.
     *
     * The fallback is deliberately *observation-only*: nothing is tapped here. The tool may not
     * decide that a "close enough" control was the intended one — a wrong tap on a real phone is a
     * side effect the user never approved — so the disambiguated outcome goes back to the model.
     *
     * A second tree capture is required rather than assumed: the tap outcome carries no nodes, and
     * a screen the engine cannot dump leaves nothing to rank, so the original failure stands.
     */
    private suspend fun tapMissWithCandidates(
        engine: AgentScreenEngine,
        requestedText: String,
        result: A11yTapResult,
        sessionKey: String,
        recordSnapshot: Boolean
    ): AgentScreenOutcome {
        val failure = result.error?.takeIf(String::isNotBlank)
            ?: "no clickable control matched the request"
        val dump = engine.execute(A11yCommand.Dump) as? A11yOutcome.Dump
            ?: return AgentScreenOutcome.Failed(failure)
        val pageSnap = toPageSnapshot(dump.snapshot, sessionKey)
        if (recordSnapshot) {
            pushSnapshot(sessionKey, pageSnap)
        }
        val pageSig = AgentScreenPageTracker.pageSignature(pageSnap, preserveTimeAndNumbers = false)
        val nodes = dump.snapshot.nodes
        val target = ScreenTarget(byText = listOf(requestedText), byDescription = listOf(requestedText))
        val customCandidates = guiCandidatesResolver?.invoke(dump.snapshot.generation, target, nodes)
        val resolution = if (customCandidates != null) {
            disambiguateCandidates(customCandidates)
        } else {
            AgentScreenTargetResolver.disambiguate(target, nodes)
        }
        return when (resolution) {
            is TargetResolutionResult.Unique -> {
                val meta = GuiOutcomeMeta(
                    outcome = GuiActionOutcome.REPLAN_REQUIRED,
                    directive = RecoveryDirective.SWITCH_STRATEGY,
                    noProgressCount = 0,
                    cycleDetected = false,
                    pageChanged = false,
                    pageSignature = pageSig,
                    evidenceIndices = listOf(resolution.candidate.node.index),
                    reason = "unique_candidate_observation_only"
                )
                if (recordSnapshot) lastGuiResults[sessionKey] = meta
                AgentScreenOutcome.Observed(
                    text = buildString {
                        val candidate = resolution.candidate
                        append("No exact control matched \"").append(requestedText).append("\" — ")
                        append("nothing was tapped. Unique candidate found (index=")
                        append(candidate.node.index)
                        append(", match=").append(candidate.kind.name.lowercase())
                        append('/').append(candidate.route.name.lowercase())
                        append("); confirm or tap its index/bounds explicitly.\n")
                        append(AgentScreenTargetResolver.describeCandidates(listOf(candidate)))
                    },
                    skipTransitionTracking = true,
                    guiMeta = meta
                )
            }

            is TargetResolutionResult.Ambiguous -> {
                val meta = GuiOutcomeMeta(
                    outcome = GuiActionOutcome.TARGET_AMBIGUOUS,
                    directive = RecoveryDirective.SWITCH_STRATEGY,
                    noProgressCount = 0,
                    cycleDetected = false,
                    pageChanged = false,
                    pageSignature = pageSig,
                    evidenceIndices = resolution.candidates
                        .map { it.node.index }
                        .take(AgentScreenTargetResolver.MAX_CANDIDATES),
                    reason = "target_ambiguous"
                )
                if (recordSnapshot) lastGuiResults[sessionKey] = meta
                AgentScreenOutcome.Observed(
                    text = buildString {
                        append("No exact control matched \"").append(requestedText).append("\" — ")
                        append("nothing was tapped. Multiple equivalent candidates matched (ambiguous conflict); ")
                        append("choose one candidate index, tap its bounds explicitly, or ask the user to clarify.\n")
                        append(AgentScreenTargetResolver.describeCandidates(resolution.candidates))
                    },
                    skipTransitionTracking = true,
                    guiMeta = meta
                )
            }

            is TargetResolutionResult.SensitiveFiltered -> {
                if (recordSnapshot) {
                    lastGuiResults[sessionKey] = GuiOutcomeMeta(
                        outcome = GuiActionOutcome.TAKEOVER_REQUIRED,
                        directive = RecoveryDirective.USER_TAKEOVER,
                        noProgressCount = 0,
                        cycleDetected = false,
                        pageChanged = false,
                        pageSignature = pageSig,
                        evidenceIndices = emptyList(),
                        reason = "sensitive_filtered"
                    )
                }
                AgentScreenOutcome.Failed(
                    "Target \"$requestedText\" matched ${resolution.filteredCount} redacted/password field(s) — " +
                        "nothing was tapped. Sensitive credential fields are filtered; ask the user to take over."
                )
            }

            TargetResolutionResult.NotFound -> AgentScreenOutcome.Failed(failure)
        }
    }

    private fun disambiguateCandidates(raw: List<ScreenCandidate>): TargetResolutionResult {
        if (raw.isEmpty()) return TargetResolutionResult.NotFound
        var filteredCount = 0
        val safe = ArrayList<ScreenCandidate>(raw.size)
        for (candidate in raw) {
            if (candidate.node.password || candidate.node.redacted) {
                filteredCount += 1
            } else {
                safe += candidate
            }
        }
        if (safe.isEmpty()) {
            return if (filteredCount > 0) {
                TargetResolutionResult.SensitiveFiltered(filteredCount)
            } else {
                TargetResolutionResult.NotFound
            }
        }
        if (safe.size == 1) return TargetResolutionResult.Unique(safe[0])
        val first = safe[0]
        val second = safe[1]
        val firstActionable = first.node.clickable || first.node.input
        val secondActionable = second.node.clickable || second.node.input
        return if (first.kind.ordinal > second.kind.ordinal || (firstActionable && !secondActionable)) {
            TargetResolutionResult.Unique(first)
        } else {
            TargetResolutionResult.Ambiguous(safe.take(AgentScreenTargetResolver.MAX_CANDIDATES))
        }
    }

    private fun tapResult(result: A11yTapResult): AgentScreenOutcome = when {
        result.found -> AgentScreenOutcome.Observed(tappedLabel(result.method))
        else -> AgentScreenOutcome.Failed(
            result.error?.takeIf(String::isNotBlank) ?: "no clickable control matched the request"
        )
    }

    private suspend fun inputText(engine: AgentScreenEngine, text: String): AgentScreenOutcome {
        if (text.isEmpty()) return AgentScreenOutcome.Failed("input needs the text to type")
        if (text.length > A11yLimits.MAX_INPUT_TEXT_CHARS) {
            return AgentScreenOutcome.Failed(
                "input is longer than ${A11yLimits.MAX_INPUT_TEXT_CHARS} characters"
            )
        }
        val command = A11yCommand.Input(text = text, paste = false)
        return when (val outcome = engine.execute(command)) {
            is A11yOutcome.Input -> inputResult(outcome.result)
            is A11yOutcome.Rejected -> rejected(outcome.rejection)
            else -> AgentScreenOutcome.Failed("the text input did not complete")
        }
    }

    private fun inputResult(result: A11yInputResult): AgentScreenOutcome = when {
        result.error == null && result.focused ->
            AgentScreenOutcome.Observed("Text entered into the focused field (${result.method}).")

        result.error == null -> AgentScreenOutcome.Failed("no focused text field received the input")
        else -> AgentScreenOutcome.Failed(result.error.orEmpty())
    }

    private suspend fun scroll(
        engine: AgentScreenEngine,
        action: AgentScreenAction.Scroll,
        snapshot: ScreenPageSnapshot?
    ): AgentScreenOutcome {
        val direction = if (action.forward) A11yScrollDirection.DOWN else A11yScrollDirection.UP
        val explicitBounds = action.targetBounds?.takeIf { it.w > 0 && it.h > 0 }
        val needsAnalysis = explicitBounds == null &&
            (action.regionHint != null || action.containerIndex != null || action.targetHints.isNotEmpty())
        val effectiveSnapshot = when {
            explicitBounds != null -> null
            snapshot != null && snapshot.nodes.isNotEmpty() -> snapshot
            needsAnalysis -> captureSnapshot(engine, DEFAULT_LOCAL_SESSION_KEY)
            else -> null
        }
        val regionPlan = if (explicitBounds == null && effectiveSnapshot != null && effectiveSnapshot.nodes.isNotEmpty()) {
            AgentScreenRegionAnalyzer.selectScrollTarget(
                nodes = effectiveSnapshot.nodes,
                forward = action.forward,
                targetHints = action.targetHints,
                regionHint = action.regionHint,
                containerIndex = action.containerIndex
            )
        } else {
            null
        }
        if (action.containerIndex != null && regionPlan != null && regionPlan.selected == null) {
            return AgentScreenOutcome.Failed(
                "requested scroll containerIndex ${action.containerIndex} was not found"
            )
        }
        val selectedBounds = explicitBounds ?: regionPlan?.selected?.visibleBounds
        val selectedRegion = regionPlan?.selected?.kind?.name?.lowercase()
        val command = A11yCommand.Scroll(
            direction = direction,
            targetBounds = selectedBounds
        )
        return when (val outcome = engine.execute(command)) {
            is A11yOutcome.Scroll -> scrollResult(outcome.result, action.forward, selectedRegion)
            is A11yOutcome.Rejected -> rejected(outcome.rejection)
            else -> AgentScreenOutcome.Failed("the scroll did not complete")
        }
    }

    private fun scrollResult(
        result: A11yScrollResult,
        forward: Boolean,
        regionLabel: String? = null
    ): AgentScreenOutcome = when {
        result.error == null && result.method != "none" ->
            AgentScreenOutcome.Observed(
                buildString {
                    append("Scrolled ").append(if (forward) "down" else "up")
                    append(" via ").append(result.method)
                    if (!regionLabel.isNullOrBlank()) append(" [region=").append(regionLabel).append(']')
                    append('.')
                }
            )

        result.error == null -> AgentScreenOutcome.Failed("nothing on this screen can scroll")
        else -> AgentScreenOutcome.Failed(result.error.orEmpty())
    }

    private suspend fun globalAction(
        engine: AgentScreenEngine,
        command: A11yCommand,
        label: String
    ): AgentScreenOutcome = when (val outcome = engine.execute(command)) {
        is A11yOutcome.GlobalAction ->
            if (outcome.result.ok) {
                AgentScreenOutcome.Observed("Pressed the system ${label} action.")
            } else {
                AgentScreenOutcome.Failed("the system rejected the ${label} action")
            }

        is A11yOutcome.Rejected -> rejected(outcome.rejection)
        else -> AgentScreenOutcome.Failed("the ${label} action did not complete")
    }

    /**
     * One refusal shape for every command. A disabled/unusable service is the only outcome the tool
     * must report as [AgentScreenOutcome.ServiceDisabled]; everything else keeps the engine's own
     * single-line, secret-free message.
     */
    private fun rejected(rejection: A11yRejection): AgentScreenOutcome =
        if (rejection.code == DshCapabilityErrorCode.NOT_ENABLED) {
            AgentScreenOutcome.ServiceDisabled
        } else {
            AgentScreenOutcome.Failed(rejection.message)
        }

    private fun tappedLabel(method: String): String =
        "Tapped a control on the screen ($method)."
}

/**
 * Renders one captured screen as the compact, model-facing text `read` returns.
 *
 * The tree snapshot is structured; a model needs the *content* plus enough geometry to decide a
 * coordinate tap. Nodes without text or description are dropped (they are layout containers), the
 * `[x,y wxh]` prefix is the node rectangle in physical pixels, and flags are one compact suffix so a
 * long screen stays readable. Output is bounded by the same node cap the controller already applies
 * ([A11yLimits.MAX_NODES]) plus a hard character ceiling.
 */
internal fun renderSnapshotText(
    nodes: List<com.muyuchat.core.dsh.a11y.policy.A11yNode>
): String {
    if (nodes.isEmpty()) return A11yTreePolicy.EMPTY_SCREEN_HINT
    val builder = StringBuilder()
    var lastPackageDepth = -1
    for (node in nodes) {
        val label = node.text.ifBlank { node.desc }
        if (label.isBlank()) continue
        val text = A11yTreePolicy.truncate(label.replace('\n', ' ').replace('\r', ' '))
        if (builder.isNotEmpty()) builder.append('\n')
        builder.append('[')
            .append(node.rect.x).append(',').append(node.rect.y)
            .append(' ').append(node.rect.w).append('x').append(node.rect.h)
            .append("] ")
            .append(if (node.depth > 0) "  ".repeat(minOf(node.depth, 6)) else "")
            .append(text)
        val flags = buildList {
            node.role?.takeIf { it.isNotBlank() }?.let { add("role=$it") }
            if (node.clickable) add("tap")
            if (node.input) add("input")
            if (node.scrollable) add("scroll")
            if (node.checkable == true) {
                add(if (node.checked) "checked=true" else "checked=false")
            } else if (node.checkable == null && node.checked) {
                add("checked")
            }
            if (node.enabled == false) add("disabled")
            if (node.password) add("password")
            if (!node.password && !node.redacted) {
                node.stateDescription?.takeIf { it.isNotBlank() }?.let {
                    add("state=${A11yTreePolicy.truncate(it.replace('\n', ' ').replace('\r', ' ')).take(32)}")
                }
                val cur = node.rangeCurrent
                val min = node.rangeMin
                val max = node.rangeMax
                if (cur != null && min != null && max != null && cur.isFinite() && min.isFinite() && max.isFinite()) {
                    add("range=$cur/$min..$max")
                }
            }
            node.resourceId?.takeIf { it.isNotBlank() }?.let { add("id=$it") }
        }
        if (flags.isNotEmpty()) builder.append(" (").append(flags.joinToString(",")).append(')')
        lastPackageDepth = node.depth
        if (builder.length >= MAX_SCREEN_TEXT_CHARS) break
    }
    if (lastPackageDepth < 0) return A11yTreePolicy.EMPTY_SCREEN_HINT
    return if (builder.length <= MAX_SCREEN_TEXT_CHARS) {
        builder.toString()
    } else {
        builder.substring(0, MAX_SCREEN_TEXT_CHARS)
    }
}

/** One screen's worth of text; well under the tool result budget. */
internal const val MAX_SCREEN_TEXT_CHARS: Int = 6_000

/**
 * The one engine operation the port needs, as a function type.
 *
 * `DshA11yController.execute(A11yCommand)` is the production implementation; a JVM test supplies an
 * in-memory script instead, which is what makes the tap/input/scroll mapping and the screenshot
 * fallback testable without an Android service.
 */
internal fun interface AgentScreenEngine {
    suspend fun execute(command: A11yCommand): A11yOutcome
}

/** Production adapter: the process-wide accessibility controller. */
internal fun agentScreenEngine(controller: DshA11yController): AgentScreenEngine =
    AgentScreenEngine { command -> controller.execute(command) }

/** Reads the PNG the capture wrote, or null when it is gone/unreadable/oversized. */
internal fun readScreenshotBytes(path: String): ByteArray? {
    if (path.isBlank()) return null
    return runCatching {
        val file = java.io.File(path)
        if (!file.isFile) return null
        if (file.length() <= 0L || file.length() > MAX_SCREENSHOT_BYTES) return null
        file.readBytes()
    }.getOrNull()
}

/**
 * Longest `data:` URL kept in one observation.
 *
 * ## 为什么**不能**靠"把预算调大、内联一张大图"来兑现视觉（2026-11-14 实测）
 *
 * 试过：把本上限与工具侧一并提到 56 KB、给视觉 run 开 64 KiB 预算，
 * 真机确实产出了一张 44 523 字符 / 33 KB / 481×720 的图。**但模型仍然答错**：
 * 一张白底截图，它说"深色主题"。
 *
 * 根因不在这里 —— 截图是作为 **base64 文本**塞进工具结果 JSON 的，模型看到的是字符，
 * 不是像素。契约里本该走的是 `AgentModelMessage.attachments`（artifact 引用）→
 * `ChatImageAttachment` 那条路，而**今天没有任何代码往 `attachments` 里填过值**。
 * 在把那条路接通之前，内联大图只会撑大 prompt、拖慢每轮、并让模型凭空作答。
 *
 * 所以这里保持 8 KB：装不下就明确标 `imageDropped`，让模型知道"没有图"，
 * 而不是让它对着一串 base64 编造画面。
 */
internal const val MAX_IMAGE_DATA_URL_CHARS: Int = 56_000

/** Same source cap the capture enforces before it writes the PNG. */
private const val MAX_SCREENSHOT_BYTES: Long = 8L * 1024 * 1024
/**
 * 模型看不见图时的说明。
 *
 * 英文而非本地化：这条字符串会进入工具结果、成为**模型的输入**，语言必须稳定
 * （见 `AgentScreenPortPayloadLanguageTest` 的同一口径）。
 */
private const val IMAGE_MODEL_UNAVAILABLE_NOTE: String =
    "\n(screenshot skipped: this model cannot read images, so only the text above is available)"

/**
 * 这个动作会不会**改变屏幕**。
 *
 * 只读动作（读屏、截图）不参与这个判定：看屏幕不会和用户抢操作，
 * 而且读屏是模型判断"现在能不能动手"的依据。
 */
private fun AgentScreenAction.changesScreen(): Boolean = when (this) {
    AgentScreenAction.ReadScreen,
    AgentScreenAction.ReadScreenshot -> false

    else -> true
}

/**
 * 用户接管期间拒绝改屏动作的说明。
 *
 * 英文而非本地化：这条字符串进入工具结果、成为**模型的输入**，语言必须稳定
 * （与 `AgentScreenPortPayloadLanguageTest` 的同一口径）。
 */
private const val DEFAULT_LOCAL_SESSION_KEY: String = "__default__"
internal const val MAX_SESSION_SNAPSHOT_HISTORY: Int = 8
private const val DUPLICATE_COMPRESS_THRESHOLD_CHARS: Int = 400
private const val DUPLICATE_PREVIEW_CHARS: Int = 240

private fun compressDuplicateObservation(
    rawText: String,
    snapshot: ScreenPageSnapshot?,
    meta: GuiOutcomeMeta
): String {
    val sig = meta.pageSignature
    if (rawText.length <= DUPLICATE_COMPRESS_THRESHOLD_CHARS) {
        return "$rawText\n[page_unchanged pageSignature=$sig]"
    }
    val pkg = snapshot?.packageName?.takeIf { it.isNotBlank() } ?: "unknown"
    val nodeCount = snapshot?.nodes?.size ?: 0
    val header = "[page_unchanged pageSignature=$sig package=$pkg nodes=$nodeCount] " +
        "Screen matches previous read; reuse prior observation or take an action.\n"
    val budget = (rawText.length - header.length - 3).coerceAtMost(DUPLICATE_PREVIEW_CHARS)
    return if (budget > 0) {
        header + rawText.take(budget) + "..."
    } else {
        header.trimEnd()
    }
}

private fun defaultConditionFor(action: AgentScreenAction): ScreenActionCondition = when (action) {
    is AgentScreenAction.InputText -> ScreenActionCondition.PageChanged()
    is AgentScreenAction.LaunchApp -> {
        val target = action.target.trim()
        if (target.contains('.') && target.none(Char::isWhitespace)) {
            ScreenActionCondition.AppForeground(target)
        } else {
            ScreenActionCondition.PageChanged()
        }
    }
    else -> ScreenActionCondition.PageChanged()
}

private fun targetKeyFor(action: AgentScreenAction): String = when (action) {
    is AgentScreenAction.Tap -> action.text.ifBlank { "${action.x},${action.y}" }
    is AgentScreenAction.InputText -> "focused_input"
    is AgentScreenAction.Scroll -> if (action.forward) "scroll_down" else "scroll_up"
    AgentScreenAction.GlobalBack -> "system_back"
    AgentScreenAction.GlobalHome -> "system_home"
    is AgentScreenAction.LaunchApp -> action.target
    else -> ""
}

private fun actionKeyFor(action: AgentScreenAction): String = when (action) {
    is AgentScreenAction.Tap -> "tap"
    is AgentScreenAction.InputText -> "input"
    is AgentScreenAction.Scroll -> "scroll"
    AgentScreenAction.GlobalBack -> "back"
    AgentScreenAction.GlobalHome -> "home"
    is AgentScreenAction.LaunchApp -> "launch"
    else -> "other"
}

private fun formatStepOutcomeNote(outcome: RecordedStepOutcome): String = buildString {
    append("\n[verification status=").append(outcome.verification.status.name)
    append(" reason=").append(outcome.verification.reason)
    append(" pageChanged=").append(outcome.verification.pageChanged)
    if (outcome.cycleDetected) append(" cycle=ABA_DETECTED")
    if (outcome.noProgressCount > 0) append(" noProgress=").append(outcome.noProgressCount)
    append(" directive=").append(outcome.directive.name)
    append(']')
    when (outcome.directive) {
        RecoveryDirective.CONTINUE -> Unit
        RecoveryDirective.SWITCH_STRATEGY ->
            append(" No meaningful progress or page cycle detected; switch strategy instead of repeating the same action.")
        RecoveryDirective.USER_TAKEOVER ->
            append(" Repeated failures without progress; stop retrying and ask the user to take over this step.")
        RecoveryDirective.HALT_VERIFY_SIDE_EFFECT ->
            append(" Side-effecting action outcome is UNKNOWN; halt immediately and ask the user to verify before retrying.")
    }
}

/** Bounded cancellation-friendly post-action polling intervals for screen transitions. */
data class PostActionWaitPolicy(
    val pollIntervalsMillis: List<Long> = emptyList()
) {
    companion object {
        val NONE: PostActionWaitPolicy = PostActionWaitPolicy(emptyList())
        val BOUNDED_DEFAULT: PostActionWaitPolicy = PostActionWaitPolicy(listOf(40L, 80L, 120L, 160L))
    }
}

private const val USER_TAKEOVER_REFUSAL: String =
    "The person is using the phone right now, so this action was not performed. " +
        "Wait for them to finish, or ask them to confirm, instead of repeating the same action."
