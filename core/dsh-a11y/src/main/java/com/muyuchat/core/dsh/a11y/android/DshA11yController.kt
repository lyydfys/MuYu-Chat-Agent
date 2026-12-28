package com.muyuchat.core.dsh.a11y.android

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.muyuchat.core.dsh.a11y.policy.A11yCommand
import com.muyuchat.core.dsh.a11y.policy.A11yCoord
import com.muyuchat.core.dsh.a11y.policy.A11yEngine
import com.muyuchat.core.dsh.a11y.policy.A11yGlobalActionResult
import com.muyuchat.core.dsh.a11y.policy.A11yInputResult
import com.muyuchat.core.dsh.a11y.policy.A11yLimits
import com.muyuchat.core.dsh.a11y.policy.A11yNodeRef
import com.muyuchat.core.dsh.a11y.policy.A11yOutcome
import com.muyuchat.core.dsh.a11y.policy.A11yPlanResult
import com.muyuchat.core.dsh.a11y.policy.A11yPlannedStroke
import com.muyuchat.core.dsh.a11y.policy.A11yPoint
import com.muyuchat.core.dsh.a11y.policy.A11yRejection
import com.muyuchat.core.dsh.a11y.policy.A11yScreenGeometry
import com.muyuchat.core.dsh.a11y.policy.A11yServiceStatus
import com.muyuchat.core.dsh.a11y.policy.A11yStrokeOp
import com.muyuchat.core.dsh.a11y.policy.A11yTapResult
import com.muyuchat.core.dsh.a11y.policy.A11yTouchAction
import com.muyuchat.core.dsh.a11y.policy.A11yTouchDispatchResult
import com.muyuchat.core.dsh.a11y.policy.A11yTouchTracker
import com.muyuchat.core.dsh.a11y.policy.A11yTreePolicy
import com.muyuchat.core.dsh.a11y.policy.A11yTreeSnapshot
import com.muyuchat.core.dsh.a11y.policy.DshA11yCapabilityRoutes
import com.muyuchat.core.dsh.contract.capability.DshCapabilityErrorCode
import com.muyuchat.core.dsh.contract.capability.DshCapabilityRouteTable
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume

/**
 * Process-local singleton that owns the live accessibility service and executes typed commands.
 *
 * Ownership / state:
 * - created lazily by [DshA11yService.controller]; released only when the process dies;
 * - [attach]/[detach] are driven exclusively by the service lifecycle callbacks on the main thread;
 * - every command runs on the main looper (the framework's gesture/screenshot callbacks require a
 *   Handler and node handles must not be shared across threads), bounded by a per-command timeout;
 * - the touch state is owned by [A11yTouchTracker]; cancellation, timeout and detach lift every
 *   finger that the tracker still holds, so no touch survives a failed request.
 *
 * This class is the module's engine: `DshA11yCapabilityRoutes(controller)` turns it into the
 * platform route table. Nothing here trusts a request after the target window changed: node refs
 * carry the tree generation, coordinates are resolved against the live display, and an explicit
 * `package` guard is compared with the foreground app before the action.
 */
class DshA11yController private constructor() : A11yEngine {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchTracker = A11yTouchTracker()
    private val eventAwaiter = DshA11yEventAwaiter(nowMillis = { SystemClock.uptimeMillis() })
    private val windowMetaCache = ConcurrentHashMap<Int, WindowMeta>()

    private data class WindowMeta(val type: Int, val displayId: Int)

    @Volatile
    private var attached: DshA11yService? = null

    @Volatile
    private var generation: Long = 0L

    @Volatile
    private var lastSnapshot: A11yTreeSnapshot? = null

    @Volatile
    private var foregroundPackage: String = ""

    /**
     * 我们最后一次**自己操作界面**的时刻（单调钟毫秒）。
     *
     * 与 [lastContentChangedMillis] 配合，供 [AgentUserTakeoverSignal] 判断"这次变化是我们
     * 造成的还是用户在操作"。
     */
    private var ownActionAtMillis: Long? = null

    /** 最近一次内容变化的时刻。 */
    private var lastContentChangedMillis: Long? = null

    /** 目前连续观察到的疑似用户操作次数。 */
    private var userChangeStreak: Int = 0

    /**
     * 最近一次判定结果：用户是否正在自己操作屏幕。
     *
     * **只读信号，不改变任何行为**：目前没有任何调用方据此暂停 agent。
     * 是否让它触发暂停，取决于产品是否接受这个启发式（见
     * `docs/proposals/NEXT_CAPABILITIES_DESIGN_2026-11-13.md` §1）。
     */
    val userTakeoverActive: Boolean
        get() {
            val verdict = lastTakeoverVerdict ?: return false
            if (!verdict.isUserTakeover) return false
            val lastChange = lastContentChangedMillis ?: return false
            val now = android.os.SystemClock.uptimeMillis()
            return (now - lastChange) in 0L..AgentUserTakeoverSignal.OBSERVATION_WINDOW_MILLIS
        }

    private var lastTakeoverVerdict: AgentUserTakeoverSignal.Verdict? = null

    @Volatile
    private var windowId: Int = -1

    @Volatile
    private var lastGeometry: A11yScreenGeometry? = null

    /** True only while the user has the service enabled and the system has bound it. */
    val isRunning: Boolean
        get() = attached != null

    /** Current event-driven observation state for GUI action verification. */
    fun currentObservationState(): GuiObservationState = eventAwaiter.currentState()

    /**
     * Event-driven wait for a page/window/content transition after a screen-changing action.
     *
     * Uses public `AccessibilityEvent` callbacks with coalescing, stale-event rejection, and a
     * bounded polling fallback when no event arrives. Propagates [CancellationException].
     */
    suspend fun awaitPageChange(
        afterPackage: String,
        afterWindowId: Int,
        timeoutMillis: Long = DshA11yEventAwaiter.DEFAULT_TIMEOUT_MILLIS,
        expectedStateCheck: (() -> Boolean)? = null
    ): A11yWaitResult {
        val now = SystemClock.uptimeMillis()
        val actionAt = eventAwaiter.lastActionDispatchedAtMillis()
            ?.takeIf { now - it in 0L..OWN_ACTION_LOOKBACK_MILLIS }
            ?: now
        val displayId = resolveDisplayIdForWindow(afterWindowId)
        return eventAwaiter.awaitChange(
            A11yWaitRequest(
                afterPackage = afterPackage,
                afterWindowId = afterWindowId,
                expectedDisplayId = displayId,
                actionDispatchedAtMillis = actionAt,
                timeoutMillis = timeoutMillis,
                isCancelled = { attached == null },
                expectedStateCheck = expectedStateCheck
            )
        )
    }

    /** Convenience for the app composition root; equivalent to wrapping this engine. */
    fun routes(): DshCapabilityRouteTable = DshA11yCapabilityRoutes(this).routeTable()

    /**
     * The floating status capsule shown while an agent task drives the phone.
     *
     * Owned here rather than in the app because the capsule must be hidden around screenshots, and
     * every screenshot goes through [dispatch] below. Hosting it anywhere else would mean the model
     * could observe a bar describing itself.
     */
    private val agentOverlay: A11yAgentOverlay?
        get() = attached?.let { service ->
            overlayRef ?: A11yAgentOverlay(service).also { overlayRef = it }
        }

    private var overlayRef: A11yAgentOverlay? = null

    /**
     * Shows or refreshes the agent capsule over whatever app is in front.
     *
     * A no-op when the accessibility service is not bound: without it there is no window to attach
     * to, and the caller (the chat card) still shows the same information in-app.
     */
    fun showAgentOverlay(headline: String, detail: String, stop: () -> Unit) {
        // Remembered so a rebind can restore the capsule. Android unbinds and rebinds an
        // accessibility service routinely (config change, memory pressure, MIUI power policy), and
        // without this the capsule vanished mid-run while the agent kept working — the exact
        // "I cannot see what it is doing" state this surface exists to prevent.
        overlayContent = OverlayContent(headline, detail, stop)
        agentOverlay?.show(headline, detail, stop)
    }

    /** Hides the capsule; safe to call when nothing is showing. */
    fun hideAgentOverlay() {
        overlayContent = null
        agentOverlay?.hide()
    }

    /** Latest capsule content, replayed after a rebind. */
    private var overlayContent: OverlayContent? = null

    private class OverlayContent(
        val headline: String,
        val detail: String,
        val stop: () -> Unit
    )

    internal fun attach(service: DshA11yService) {
        attached = service
        windowMetaCache.clear()
        invalidateTree()
        lastGeometry = null
        touchTracker.releaseAll()
        // Restore the capsule if a run was showing one when the service was rebound.
        overlayContent?.let { content ->
            agentOverlay?.show(content.headline, content.detail, content.stop)
        }
    }

    internal fun detach(service: DshA11yService) {
        if (attached !== service) return
        // The window belongs to this service: leaving it registered across an unbind would leak a
        // view into a dead WindowManager.
        overlayRef?.hide()
        overlayRef = null
        attached = null
        windowMetaCache.clear()
        eventAwaiter.interruptActive()
        invalidateTree()
        lastGeometry = null
        touchTracker.releaseAll()
    }

    internal fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        event.packageName?.toString()?.takeIf { it.isNotBlank() }?.let { foregroundPackage = it }
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                windowId = event.windowId
                windowMetaCache.clear()
                invalidateTree()
            }

            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                windowId = event.windowId
                windowMetaCache.clear()
                invalidateTree()
            }

            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                // 不在这里 invalidateTree：内容变化非常频繁（每帧都可能来），
                // 只做归因记录，避免把树缓存打穿影响工具调用时延。
                recordContentChanged()
            }
        }
        forwardObservedEvent(event)
    }

    private fun forwardObservedEvent(event: AccessibilityEvent) {
        val mappedType = when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> DshA11yEventAwaiter.TYPE_WINDOW_STATE_CHANGED
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> DshA11yEventAwaiter.TYPE_WINDOWS_CHANGED
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> DshA11yEventAwaiter.TYPE_WINDOW_CONTENT_CHANGED
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> DshA11yEventAwaiter.TYPE_VIEW_SCROLLED
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> DshA11yEventAwaiter.TYPE_VIEW_TEXT_CHANGED
            AccessibilityEvent.TYPE_VIEW_CLICKED -> DshA11yEventAwaiter.TYPE_VIEW_CLICKED
            else -> return
        }
        val pkg = event.packageName?.toString().orEmpty()
        val eventWindowId = event.windowId
        val inspectMeta = mappedType == DshA11yEventAwaiter.TYPE_WINDOW_STATE_CHANGED ||
            mappedType == DshA11yEventAwaiter.TYPE_WINDOWS_CHANGED ||
            eventAwaiter.isTracking()
        val meta = if (inspectMeta) resolveWindowMeta(eventWindowId) else null
        if (meta != null && (
                meta.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD ||
                    meta.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                )
        ) {
            return
        }
        val timestamp = event.eventTime.takeIf { it > 0L } ?: SystemClock.uptimeMillis()
        eventAwaiter.onEvent(
            A11yObservedEvent(
                eventType = mappedType,
                packageName = pkg,
                windowId = eventWindowId,
                displayId = meta?.displayId ?: 0,
                timestampMillis = timestamp
            )
        )
    }

    private fun resolveWindowMeta(targetWindowId: Int): WindowMeta? {
        if (targetWindowId < 0) return null
        windowMetaCache[targetWindowId]?.let { return it }
        val service = attached ?: return null
        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        for (window in windows) {
            val id = runCatching { window.id }.getOrDefault(-1)
            if (id < 0) continue
            val type = runCatching { window.type }.getOrDefault(AccessibilityWindowInfo.TYPE_APPLICATION)
            val displayId = if (Build.VERSION.SDK_INT >= 30) {
                runCatching { window.displayId }.getOrDefault(0)
            } else {
                0
            }
            windowMetaCache[id] = WindowMeta(type = type, displayId = displayId)
        }
        return windowMetaCache[targetWindowId]
    }

    private fun resolveDisplayIdForWindow(targetWindowId: Int): Int =
        resolveWindowMeta(targetWindowId)?.displayId ?: 0

    /** 记录一次内容变化并更新"用户是否正在操作"的判定。 */
    private fun recordContentChanged() {
        val now = android.os.SystemClock.uptimeMillis()
        val previousAt = lastContentChangedMillis
        val verdict = AgentUserTakeoverSignal.onContentChanged(
            changeAtMillis = now,
            ownActionAtMillis = ownActionAtMillis,
            previousStreak = userChangeStreak,
            previousAtMillis = previousAt
        )
        lastContentChangedMillis = now
        userChangeStreak = verdict.ongoingStreak
        lastTakeoverVerdict = verdict
    }

    internal fun onConfigurationChanged() {
        windowMetaCache.clear()
        invalidateTree()
        releaseHeldFingers()
    }

    internal fun onInterrupt() {
        touchTracker.releaseAll()
    }

    override suspend fun execute(command: A11yCommand): A11yOutcome {
        // 记录"我们自己刚动过界面"的时刻：之后的界面变化在冷却期内都归因于我们自己。
        ownActionAtMillis = android.os.SystemClock.uptimeMillis()
        userChangeStreak = 0
        lastTakeoverVerdict = null
        val service = attached ?: return A11yOutcome.Rejected(A11yRejection.notEnabled())
        if (isScreenChanging(command)) {
            eventAwaiter.markActionDispatched()
        }
        return try {
            withTimeout(timeoutFor(command)) {
                withContext(Dispatchers.Main.immediate) { dispatch(service, command) }
            }
        } catch (timedOut: TimeoutCancellationException) {
            withContext(NonCancellable + Dispatchers.Main.immediate) { releaseHeldFingers() }
            A11yOutcome.Rejected(A11yRejection.timedOut("accessibility request timed out"))
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable + Dispatchers.Main.immediate) { releaseHeldFingers() }
            throw cancelled
        } catch (failure: Throwable) {
            Log.w(TAG, "accessibility command ${commandName(command)} failed: ${failure.javaClass.simpleName}")
            A11yOutcome.Rejected(A11yRejection.internal("accessibility command failed"))
        }
    }

    private suspend fun dispatch(service: DshA11yService, command: A11yCommand): A11yOutcome {
        if (attached !== service) return A11yOutcome.Rejected(A11yRejection.notEnabled())
        val geometry = refreshGeometry(service)
        return when (command) {
            A11yCommand.Status -> status(service)
            A11yCommand.Dump -> dump(service)
            A11yCommand.TouchStatus -> A11yOutcome.TouchStatus(touchTracker.report(geometry))
            A11yCommand.TouchRelease -> releaseAllFingers(service)
            A11yCommand.Back -> A11yOutcome.GlobalAction(
                A11yGlobalActionResult(service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
            )

            A11yCommand.Home -> A11yOutcome.GlobalAction(
                A11yGlobalActionResult(service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME))
            )

            is A11yCommand.Tap -> tap(service, command, geometry)
            is A11yCommand.Input -> input(service, command)
            is A11yCommand.Scroll -> scroll(service, command, geometry)
            is A11yCommand.Screenshot -> {
                // The capsule must not be part of the model's own observation: a bar describing
                // what the agent is doing would appear in the screenshot it reasons about.
                agentOverlay?.setHiddenForCapture(true)
                try {
                    DshA11yScreenshotCapture.capture(
                        service = service,
                        displayId = command.displayId,
                        grid = command.grid,
                        geometry = geometry,
                        mainHandler = mainHandler
                    )
                } finally {
                    agentOverlay?.setHiddenForCapture(false)
                }
            }

            is A11yCommand.Swipe -> executeOps(
                service,
                listOf(
                    A11yStrokeOp.Swipe(
                        finger = command.finger ?: -1,
                        from = command.from,
                        to = command.to,
                        durationMs = command.durationMs
                    )
                ),
                geometry,
                command.expectedPackage
            )

            is A11yCommand.Hold -> executeOps(
                service,
                listOf(
                    A11yStrokeOp.Hold(
                        finger = command.finger ?: -1,
                        point = command.target,
                        durationMs = command.durationMs
                    )
                ),
                geometry,
                command.expectedPackage
            )

            is A11yCommand.Touch -> {
                val ops = touchOps(command)
                    ?: return A11yOutcome.Rejected(
                        A11yRejection.invalid("touch ${command.action.name.lowercase()} needs x/y or fx/fy")
                    )
                executeOps(service, ops, geometry, command.expectedPackage)
            }

            is A11yCommand.Gesture -> executeOps(service, command.ops, geometry, command.expectedPackage)
        }
    }

    // ------------------------------------------------------------------ status / dump

    private fun status(service: DshA11yService): A11yOutcome = A11yOutcome.Status(
        A11yServiceStatus(
            running = attached === service,
            packageName = currentPackage(service),
            nodeCount = DshA11yTreeReader.countNodes(service),
            apiLevel = Build.VERSION.SDK_INT,
            canScreenshot = Build.VERSION.SDK_INT >= 30,
            windowId = windowId
        )
    )

    private fun dump(service: DshA11yService): A11yOutcome {
        invalidateTree()
        val capture = DshA11yTreeReader.capture(service, generation, windowId)
        lastSnapshot = capture.snapshot
        DshA11yTreeReader.recycle(capture)
        return A11yOutcome.Dump(capture.snapshot)
    }

    // ------------------------------------------------------------------ tap

    private suspend fun tap(
        service: DshA11yService,
        command: A11yCommand.Tap,
        geometry: A11yScreenGeometry
    ): A11yOutcome {
        checkTarget(service, command.expectedPackage)?.let { return A11yOutcome.Rejected(it) }
        command.ref?.let { return tapByRef(service, it, geometry) }

        val point = command.target?.resolve(geometry)
        if (command.text == null && command.desc == null && point == null) {
            return A11yOutcome.Rejected(A11yRejection.invalid("tap target is outside the current screen"))
        }
        val capture = DshA11yTreeReader.capture(service, generation, windowId)
        try {
            val method = if (command.text != null || command.desc != null) "node-text" else "node-coord"
            val match = if (command.text != null || command.desc != null) {
                A11yTreePolicy.findBestMatch(capture.snapshot, command.text ?: command.desc)
            } else {
                point?.let { A11yTreePolicy.nodeAtPoint(capture.snapshot, it) }
            }
            if (match != null) {
                val handle = capture.handles.getOrNull(match.index)
                val clicked = handle != null && performClickWithClickableAncestor(handle)
                if (clicked) {
                    return A11yOutcome.Tap(A11yTapResult(true, method, null))
                }
                if (point == null && !match.password && match.rect.w > 0 && match.rect.h > 0) {
                    val center = A11yPoint(
                        match.rect.x + match.rect.w / 2,
                        match.rect.y + match.rect.h / 2
                    )
                    return gestureTapAt(service, center, geometry)
                }
            }
            if (point != null) {
                return gestureTapAt(service, point, geometry)
            }
            return A11yOutcome.Tap(
                A11yTapResult(false, method, "no clickable node matched the request")
            )
        } finally {
            DshA11yTreeReader.recycle(capture)
        }
    }

    /**
     * Clicks [handle] if it is clickable, or walks up to the nearest clickable ancestor (up to 6
     * hops) so preference/list row labels (`TextView` with `clickable=false`) trigger their row
     * listener instead of silently returning `true` on a non-clickable child.
     */
    private fun performClickWithClickableAncestor(handle: AccessibilityNodeInfo): Boolean =
        DshA11yScrollHelper.performClickWithClickableAncestor(handle)

    private suspend fun tapByRef(
        service: DshA11yService,
        ref: A11yNodeRef,
        geometry: A11yScreenGeometry
    ): A11yOutcome {
        val previous = lastSnapshot
        val currentGeneration = generation
        val stale = previous == null ||
            previous.generation != ref.generation ||
            ref.generation != currentGeneration ||
            previous.packageName != currentPackage(service)
        if (stale) {
            return A11yOutcome.Rejected(
                A11yRejection.targetChanged("node ref is stale; call /dump again before tapping")
            )
        }
        val capture = DshA11yTreeReader.capture(service, generation, windowId)
        try {
            val old = previous!!.nodes.firstOrNull { it.index == ref.index }
            val fresh = capture.snapshot.nodes.firstOrNull { it.index == ref.index }
            if (old == null || fresh == null || !A11yTreePolicy.matchesIdentity(old, fresh)) {
                return A11yOutcome.Rejected(
                    A11yRejection.targetChanged("the referenced node changed; call /dump again")
                )
            }
            val handle = capture.handles.getOrNull(ref.index)
            val clicked = handle != null && runCatching {
                handle.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }.getOrDefault(false)
            if (clicked) {
                return A11yOutcome.Tap(A11yTapResult(true, "node-ref", null))
            }
            val center = A11yPoint(
                fresh.rect.x + fresh.rect.w / 2,
                fresh.rect.y + fresh.rect.h / 2
            )
            return gestureTapAt(service, center, geometry)
        } finally {
            DshA11yTreeReader.recycle(capture)
        }
    }

    private suspend fun gestureTapAt(
        service: DshA11yService,
        point: A11yPoint,
        geometry: A11yScreenGeometry
    ): A11yOutcome {
        val outcome = executeOps(
            service,
            listOf(
                A11yStrokeOp.Tap(
                    finger = -1,
                    point = A11yCoord.Pixels(point.x, point.y),
                    durationMs = A11yLimits.DEFAULT_TAP_MILLIS
                )
            ),
            geometry,
            expectedPackage = null
        )
        return when (outcome) {
            is A11yOutcome.Touch -> A11yOutcome.Tap(A11yTapResult(true, "gesture", null))
            is A11yOutcome.Rejected -> A11yOutcome.Tap(
                A11yTapResult(false, "none", outcome.rejection.message)
            )

            else -> A11yOutcome.Tap(A11yTapResult(false, "none", "tap gesture did not complete"))
        }
    }

    /**
     * 往当前焦点输入框写文字，供 App 自己的分享入口使用。
     *
     * 走的是与 a11y 工具完全相同的通道（ACTION_SET_TEXT，失败回退剪贴板粘贴）：DSH 的输入框是一个
     * contenteditable 编辑器，页面里的 execCommand 和合成事件都会被它忽略，只有真实的输入通路才生效。
     * 返回是否写入成功——调用方据此决定要不要清掉待插入的分享内容。
     */
    internal fun typeIntoFocused(service: DshA11yService, text: String): Boolean {
        if (text.isEmpty()) return false
        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return false
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFirstEditable(root)
            ?: return false
        if (!target.isFocused) runCatching { target.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val accepted = runCatching {
            target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
        }.getOrDefault(false)
        // ACTION_SET_TEXT 会对某些节点返回 true 却什么也不写（WebView 的 contenteditable 就是真机实测的一例），
        // 所以一律回读校验；没写进去就走剪贴板粘贴，再校验一次。返回值必须反映真实结果。
        if (accepted && nodeContains(target, text)) return true
        if (runCatching { pasteInto(service, target, text) }.getOrDefault(false)) {
            if (nodeContains(target, text)) return true
        }
        val refreshed = runCatching {
            service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        }.getOrNull()
        return refreshed != null && nodeContains(refreshed, text)
    }

    /** Reads the node's own text back; used to prove a write actually happened. */
    private fun nodeContains(node: AccessibilityNodeInfo, text: String): Boolean {
        val current = runCatching { node.text?.toString() }.getOrNull()
        return current?.contains(text) == true
    }

    // ------------------------------------------------------------------ input

    private fun input(service: DshA11yService, command: A11yCommand.Input): A11yOutcome {
        checkTarget(service, command.expectedPackage)?.let { return A11yOutcome.Rejected(it) }
        val root = service.rootInActiveWindow
            ?: return A11yOutcome.Rejected(
                A11yRejection(
                    DshCapabilityErrorCode.CAPABILITY_UNAVAILABLE,
                    "no active window to type into"
                )
            )
        val target = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFirstEditable(root)
            ?: return A11yOutcome.Input(
                A11yInputResult(false, "none", "no focused or editable input field")
            )
        if (!target.isFocused) {
            runCatching { target.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        }

        var method = "set"
        var accepted: Boolean
        if (command.paste) {
            method = "paste"
            accepted = pasteInto(service, target, command.text)
        } else {
            val arguments = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    command.text
                )
            }
            accepted = runCatching {
                target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
            }.getOrDefault(false)
            if (!accepted) {
                method = "paste"
                accepted = pasteInto(service, target, command.text)
            }
        }
        if (!accepted) {
            return A11yOutcome.Input(
                A11yInputResult(
                    focused = target.isFocused,
                    method = method,
                    error = "the target field rejected text input; injecting key events needs the privileged channel"
                )
            )
        }
        return A11yOutcome.Input(A11yInputResult(focused = true, method = method, error = null))
    }

    private fun pasteInto(
        service: DshA11yService,
        target: AccessibilityNodeInfo,
        text: String
    ): Boolean {
        val clipboard = service.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        return runCatching {
            clipboard.setPrimaryClip(ClipData.newPlainText(CLIPBOARD_LABEL, text))
            target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }.getOrDefault(false)
    }

    // ------------------------------------------------------------------ scroll

    private suspend fun scroll(
        service: DshA11yService,
        command: A11yCommand.Scroll,
        geometry: A11yScreenGeometry
    ): A11yOutcome {
        checkTarget(service, command.expectedPackage)?.let { return A11yOutcome.Rejected(it) }
        return DshA11yScrollHelper.executeScroll(
            direction = command.direction,
            targetBounds = command.targetBounds,
            geometry = geometry,
            readRoots = { DshA11yTreeReader.sameTaskRoots(service) },
            waitForTransition = { awaitScrollTransition(service) },
            dispatchSwipe = { swipeOps -> executeOps(service, swipeOps, geometry, command.expectedPackage) }
        )
    }

    private suspend fun awaitScrollTransition(service: DshA11yService): Boolean {
        if (attached !== service) return false
        val now = SystemClock.uptimeMillis()
        val actionAt = eventAwaiter.lastActionDispatchedAtMillis()
            ?.takeIf { now - it in 0L..OWN_ACTION_LOOKBACK_MILLIS }
            ?: now
        val waitResult = eventAwaiter.awaitChange(
            A11yWaitRequest(
                afterPackage = currentPackage(service),
                afterWindowId = windowId,
                expectedDisplayId = resolveDisplayIdForWindow(windowId),
                actionDispatchedAtMillis = actionAt,
                timeoutMillis = DshA11yScrollHelper.TRANSITION_WAIT_TIMEOUT_MILLIS,
                settleQuietMillis = DshA11yScrollHelper.TRANSITION_SETTLE_QUIET_MILLIS,
                pollFallbackMillis = DshA11yScrollHelper.TRANSITION_POLL_FALLBACK_MILLIS,
                isCancelled = { attached !== service },
                expectedStateCheck = {
                    attached === service &&
                        runCatching { service.rootInActiveWindow != null }.getOrDefault(false)
                }
            )
        )
        return waitResult.state != GuiObservationState.INTERRUPTED && attached === service
    }

    // ------------------------------------------------------------------ gestures / touch

    private fun touchOps(command: A11yCommand.Touch): List<A11yStrokeOp>? =
        when (command.action) {
            A11yTouchAction.DOWN -> command.target?.let { listOf(A11yStrokeOp.Down(command.finger, it)) }
            A11yTouchAction.MOVE -> command.target?.let {
                listOf(A11yStrokeOp.Move(command.finger, it, A11yLimits.DEFAULT_MOVE_MILLIS))
            }
            A11yTouchAction.UP -> listOf(
                A11yStrokeOp.Up(command.finger, command.target, A11yLimits.DEFAULT_UP_MILLIS)
            )
            A11yTouchAction.RELEASE -> listOf(
                A11yStrokeOp.Up(command.finger, null, A11yLimits.DEFAULT_UP_MILLIS)
            )
        }

    private suspend fun executeOps(
        service: DshA11yService,
        ops: List<A11yStrokeOp>,
        geometry: A11yScreenGeometry,
        expectedPackage: String?
    ): A11yOutcome {
        checkTarget(service, expectedPackage)?.let { return A11yOutcome.Rejected(it) }
        return when (val plan = touchTracker.planAndApply(ops, geometry)) {
            is A11yPlanResult.Rejected -> A11yOutcome.Rejected(plan.rejection)
            is A11yPlanResult.Planned -> {
                val completed = dispatchGesture(service, plan.strokes)
                if (!completed) {
                    releaseHeldFingers()
                    A11yOutcome.Rejected(
                        A11yRejection(
                            DshCapabilityErrorCode.USER_CANCELLED,
                            "gesture was cancelled by the system; every finger was released"
                        )
                    )
                } else {
                    A11yOutcome.Touch(
                        A11yTouchDispatchResult(
                            durationMs = plan.totalMs,
                            held = touchTracker.report(geometry).held
                        )
                    )
                }
            }
        }
    }

    private suspend fun dispatchGesture(
        service: DshA11yService,
        strokes: List<A11yPlannedStroke>
    ): Boolean {
        val gesture = buildGesture(strokes) ?: return false
        return suspendCancellableCoroutine { continuation ->
            val callback = object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription) {
                    if (continuation.isActive) continuation.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription) {
                    if (continuation.isActive) continuation.resume(false)
                }
            }
            val dispatched = runCatching {
                service.dispatchGesture(gesture, callback, mainHandler)
            }.getOrDefault(false)
            if (!dispatched && continuation.isActive) continuation.resume(false)
        }
    }

    private fun buildGesture(strokes: List<A11yPlannedStroke>): GestureDescription? = runCatching {
        val builder = GestureDescription.Builder()
        strokes.forEach { stroke ->
            val first = stroke.points.first()
            val path = Path().apply {
                moveTo(first.x.toFloat(), first.y.toFloat())
                stroke.points.drop(1).forEach { point ->
                    lineTo(point.x.toFloat(), point.y.toFloat())
                }
            }
            builder.addStroke(
                GestureDescription.StrokeDescription(
                    path,
                    stroke.startMs,
                    stroke.durationMs,
                    stroke.willContinue
                )
            )
        }
        builder.build()
    }.getOrNull()

    private fun releaseAllFingers(service: DshA11yService): A11yOutcome {
        releaseHeldFingers()
        return A11yOutcome.Touch(A11yTouchDispatchResult(durationMs = 0L, held = emptyList()))
    }

    /** Lifts every finger the tracker still holds; safe to call from timeout/cancel paths. */
    private fun releaseHeldFingers() {
        val service = attached ?: return
        val held = touchTracker.releaseAll()
        if (held.isEmpty()) return
        val gesture = runCatching {
            val builder = GestureDescription.Builder()
            held.forEach { state ->
                val path = Path().apply { moveTo(state.x, state.y) }
                builder.addStroke(GestureDescription.StrokeDescription(path, 0L, RELEASE_MILLIS))
            }
            builder.build()
        }.getOrNull() ?: return
        runCatching { service.dispatchGesture(gesture, null, null) }
    }

    // ------------------------------------------------------------------ helpers

    private fun refreshGeometry(service: DshA11yService): A11yScreenGeometry {
        val geometry = geometryOf(service)
        val previous = lastGeometry
        if (previous != null && previous != geometry) {
            // Rotation or display change invalidates every stored coordinate.
            touchTracker.releaseAll()
            invalidateTree()
        }
        lastGeometry = geometry
        return geometry
    }

    @Suppress("DEPRECATION")
    private fun geometryOf(service: DshA11yService): A11yScreenGeometry {
        val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (Build.VERSION.SDK_INT >= 30) {
            val bounds = runCatching { windowManager?.currentWindowMetrics?.bounds }.getOrNull()
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return A11yScreenGeometry(bounds.width(), bounds.height())
            }
        }
        val metrics = DisplayMetrics()
        runCatching { windowManager?.defaultDisplay?.getRealMetrics(metrics) }
        if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
            return A11yScreenGeometry(metrics.widthPixels, metrics.heightPixels)
        }
        val fallback = service.resources.displayMetrics
        return A11yScreenGeometry(fallback.widthPixels, fallback.heightPixels)
    }

    private fun currentPackage(service: DshA11yService): String {
        val fromRoot = service.rootInActiveWindow?.packageName?.toString().orEmpty()
        return fromRoot.ifBlank { foregroundPackage }
    }

    private fun checkTarget(service: DshA11yService, expected: String?): A11yRejection? {
        if (expected == null) return null
        if (currentPackage(service) == expected) return null
        return A11yRejection.targetChanged(
            "foreground app is no longer the requested package; the action was not sent"
        )
    }

    private fun findFirstEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        findFirst(root) { node ->
            runCatching {
                node.isEditable || node.className?.toString() == EDIT_TEXT_CLASS
            }.getOrDefault(false)
        }

    private fun findFirst(
        root: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < MAX_INPUT_SEARCH_NODES) {
            visited++
            val node = stack.removeLast()
            if (predicate(node)) return node
            val childCount = runCatching { node.childCount }.getOrDefault(0)
            for (index in 0 until childCount) {
                runCatching { node.getChild(index) }.getOrNull()?.let { stack.addLast(it) }
            }
        }
        return null
    }

    private fun invalidateTree() {
        synchronized(this) {
            generation++
            lastSnapshot = null
        }
    }

    private fun timeoutFor(command: A11yCommand): Long = when (command) {
        A11yCommand.Status -> A11yLimits.STATUS_TIMEOUT_MILLIS
        A11yCommand.Dump -> A11yLimits.DUMP_TIMEOUT_MILLIS
        is A11yCommand.Tap -> A11yLimits.TAP_TIMEOUT_MILLIS
        is A11yCommand.Input -> A11yLimits.INPUT_TIMEOUT_MILLIS
        is A11yCommand.Scroll -> A11yLimits.SCROLL_TIMEOUT_MILLIS
        A11yCommand.Back, A11yCommand.Home -> A11yLimits.GLOBAL_ACTION_TIMEOUT_MILLIS
        is A11yCommand.Screenshot -> A11yLimits.SCREENSHOT_TIMEOUT_MILLIS
        A11yCommand.TouchStatus -> A11yLimits.TOUCH_STATUS_TIMEOUT_MILLIS
        A11yCommand.TouchRelease -> A11yLimits.TOUCH_TIMEOUT_MILLIS
        is A11yCommand.Swipe, is A11yCommand.Hold, is A11yCommand.Touch ->
            A11yLimits.TOUCH_TIMEOUT_MILLIS

        is A11yCommand.Gesture ->
            A11yLimits.MAX_GESTURE_TOTAL_MILLIS + A11yLimits.GESTURE_SLACK_MILLIS
    }

    private fun isScreenChanging(command: A11yCommand): Boolean = when (command) {
        A11yCommand.Status,
        A11yCommand.Dump,
        A11yCommand.TouchStatus,
        A11yCommand.TouchRelease,
        is A11yCommand.Screenshot -> false

        A11yCommand.Back,
        A11yCommand.Home,
        is A11yCommand.Tap,
        is A11yCommand.Input,
        is A11yCommand.Scroll,
        is A11yCommand.Swipe,
        is A11yCommand.Hold,
        is A11yCommand.Touch,
        is A11yCommand.Gesture -> true
    }

    private fun commandName(command: A11yCommand): String = when (command) {
        A11yCommand.Status -> "status"
        A11yCommand.Dump -> "dump"
        A11yCommand.TouchStatus -> "touch-status"
        A11yCommand.TouchRelease -> "touch-release"
        A11yCommand.Back -> "back"
        A11yCommand.Home -> "home"
        is A11yCommand.Tap -> "tap"
        is A11yCommand.Input -> "input"
        is A11yCommand.Scroll -> "scroll"
        is A11yCommand.Screenshot -> "screenshot"
        is A11yCommand.Swipe -> "swipe"
        is A11yCommand.Hold -> "hold"
        is A11yCommand.Touch -> "touch"
        is A11yCommand.Gesture -> "gesture"
    }

    companion object {
        /** One controller per process: the platform wraps exactly this engine. */
        val instance: DshA11yController by lazy { DshA11yController() }

        private const val TAG = "dsh-a11y"
        private const val EDIT_TEXT_CLASS = "android.widget.EditText"
        private const val CLIPBOARD_LABEL = "dsh-input"
        private const val RELEASE_MILLIS = 80L
        private const val MAX_INPUT_SEARCH_NODES = 4_000
        private const val OWN_ACTION_LOOKBACK_MILLIS = 500L
    }
}
