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
    private val userTakeoverActive: () -> Boolean = { false }
) : AgentScreenPort {

    override suspend fun act(action: AgentScreenAction): AgentScreenOutcome {
        // 只读动作永远放行；改屏动作在用户自己操作时拒绝。
        // 这是**拒绝**而非暂停：把"现在不能动手"告诉模型，由它决定等待/改用只读/提问。
        if (action.changesScreen() && userTakeoverActive()) {
            return AgentScreenOutcome.Failed(USER_TAKEOVER_REFUSAL)
        }
        val engine = engineProvider()
        return when (action) {
            AgentScreenAction.ReadScreen -> readScreen(engine, withImage = false)
            AgentScreenAction.ReadScreenshot -> readScreen(engine, withImage = true)
            is AgentScreenAction.Tap -> tap(engine, action)
            is AgentScreenAction.InputText -> inputText(engine, action.text)
            is AgentScreenAction.Scroll -> scroll(engine, action)
            AgentScreenAction.GlobalBack -> globalAction(engine, A11yCommand.Back, "back")
            AgentScreenAction.GlobalHome -> globalAction(engine, A11yCommand.Home, "home")
            is AgentScreenAction.LaunchApp -> launchApp(action.target)
            is AgentScreenAction.Rejected -> AgentScreenOutcome.Failed(action.reason)
        }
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
        withImage: Boolean
    ): AgentScreenOutcome {
        var text: String? = null
        var treeFailure: String? = null
        when (val outcome = engine.execute(A11yCommand.Dump)) {
            is A11yOutcome.Dump -> text = snapshotParser(outcome.snapshot.nodes)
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
            return text?.takeIf { it.isNotBlank() }?.let { AgentScreenOutcome.Observed(it) }
                ?: AgentScreenOutcome.Failed(treeFailure ?: "the accessibility engine returned no screen")
        }
        // 模型看不见图时不必抓图：省下一次截图 IPC、一次 PNG 读取与一次 base64 编码，
        // 而且那条 data URL 只会白白吃掉一半工具结果预算（见 modelAcceptsImages 的说明）。
        if (!modelAcceptsImages()) {
            val textValue = text
            return when {
                textValue != null && textValue.isNotBlank() -> AgentScreenOutcome.Observed(
                    textValue + IMAGE_MODEL_UNAVAILABLE_NOTE,
                    null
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
                AgentScreenOutcome.Observed(textValue, image.dataUrl)

            textValue != null -> AgentScreenOutcome.Observed(
                textValue + image.fallbackNote(),
                null
            )

            image.dataUrl != null -> AgentScreenOutcome.Observed(
                "The accessibility tree is not readable, so this observation is the image only." +
                    image.fallbackNote(includeText = false),
                image.dataUrl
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
        action: AgentScreenAction.Tap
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
                    tapMissWithCandidates(engine, action.text, result)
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
     * side effect the user never approved — so the candidates go back to the model, which picks.
     *
     * A second tree capture is required rather than assumed: the tap outcome carries no nodes, and
     * a screen the engine cannot dump leaves nothing to rank, so the original failure stands.
     */
    private suspend fun tapMissWithCandidates(
        engine: AgentScreenEngine,
        requestedText: String,
        result: A11yTapResult
    ): AgentScreenOutcome {
        val failure = result.error?.takeIf(String::isNotBlank)
            ?: "no clickable control matched the request"
        val nodes = when (val dump = engine.execute(A11yCommand.Dump)) {
            is A11yOutcome.Dump -> dump.snapshot.nodes
            else -> return AgentScreenOutcome.Failed(failure)
        }
        val candidates = AgentScreenTargetResolver.candidates(
            ScreenTarget(byText = listOf(requestedText), byDescription = listOf(requestedText)),
            nodes
        )
        if (candidates.isEmpty()) return AgentScreenOutcome.Failed(failure)
        return AgentScreenOutcome.Observed(
            buildString {
                append("No exact control matched \"").append(requestedText).append("\" — ")
                append("nothing was tapped. Choose one candidate index or tap its bounds.\n")
                append(AgentScreenTargetResolver.describeCandidates(candidates))
            }
        )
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
        action: AgentScreenAction.Scroll
    ): AgentScreenOutcome {
        // The tool's `forward` flag is "towards the end of the content", which is a downward scroll;
        // `distance` has no a11y equivalent (the engine pages a scrollable node), so it is validated
        // but never silently reinterpreted as a gesture length.
        val command = A11yCommand.Scroll(
            direction = if (action.forward) A11yScrollDirection.DOWN else A11yScrollDirection.UP
        )
        return when (val outcome = engine.execute(command)) {
            is A11yOutcome.Scroll -> scrollResult(outcome.result, action.forward)
            is A11yOutcome.Rejected -> rejected(outcome.rejection)
            else -> AgentScreenOutcome.Failed("the scroll did not complete")
        }
    }

    private fun scrollResult(result: A11yScrollResult, forward: Boolean): AgentScreenOutcome = when {
        result.error == null && result.method != "none" ->
            AgentScreenOutcome.Observed(
                "Scrolled ${if (forward) "down" else "up"} via ${result.method}."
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
            if (node.clickable) add("tap")
            if (node.input) add("input")
            if (node.scrollable) add("scroll")
            if (node.checked) add("checked")
            if (node.password) add("password")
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
private const val USER_TAKEOVER_REFUSAL: String =
    "The person is using the phone right now, so this action was not performed. " +
        "Wait for them to finish, or ask them to confirm, instead of repeating the same action."
