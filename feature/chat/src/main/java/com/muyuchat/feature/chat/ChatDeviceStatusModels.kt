package com.muyuchat.feature.chat

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp

/**
 * One visible fragment of the device status panel, described as data instead of as finished copy.
 *
 * [ChatUiState.deviceStatusItems] is a pure projection with no composition context, so it must not
 * decide words: it returns a resource id plus its arguments and [ChatDeviceStatusScreens] resolves
 * the sentence with `stringResource` at the Compose edge. A Chinese or English interface therefore
 * swaps resources only, and no branch in this chain ever reads rendered text.
 */
internal sealed interface ChatDeviceStatusText {
    /**
     * A localized sentence or label.
     *
     * [args] fill the `%1$s` / `%2$s` positions in order. An argument may itself be a [Res]
     * fragment, which the panel resolves first, so a temperature band label can sit inside the
     * sensor sentence without either side knowing the locale.
     */
    data class Res(
        @StringRes val resId: Int,
        val args: List<ChatDeviceStatusText> = emptyList()
    ) : ChatDeviceStatusText

    /**
     * A value that carries no translatable copy: a formatted reading, a backend id, a layer count or
     * a native evidence string. Copy never belongs here; it belongs in [Res].
     */
    data class Data(val value: String) : ChatDeviceStatusText
}

internal data class ChatDeviceStatusItem(
    val key: String,
    /** Row heading, for example the localized "Memory". */
    val label: ChatDeviceStatusText,
    /** The reading on the right of the heading, for example "Running" or "6.0 GB / 8.0 GB". */
    val value: ChatDeviceStatusText,
    /**
     * Evidence fragments in display order. The panel joins them with one separator, so the proof
     * fragment stays first and a two-line truncation cannot hide it behind support/selection.
     */
    val detail: List<ChatDeviceStatusText>,
    val active: Boolean,
    val known: Boolean = true,
    val tone: ChatDeviceStatusTone =
        if (known) ChatDeviceStatusTone.NEUTRAL else ChatDeviceStatusTone.UNKNOWN
)

/**
 * How loudly one status row is drawn.
 *
 * Deliberately separate from [ChatDeviceStatusItem.active]: `active` records whether an
 * accelerator is executing *with native proof*, while `tone` decides emphasis.  Keeping
 * them apart is what lets unprobed evidence be drawn as unknown instead of being painted
 * like a reading, so the panel cannot dress configuration up as execution.
 */
internal enum class ChatDeviceStatusTone { NEUTRAL, ACTIVE, WARN, CRITICAL, UNKNOWN }

internal data class ChatDeviceMemorySample(
    val totalKb: Long,
    val availableKb: Long,
    val lowMemory: Boolean
)

internal data class ChatDeviceTemperatureSample(
    val celsius: Float,
    val source: String
)

internal data class ChatDeviceTemperatureSamples(
    val soc: ChatDeviceTemperatureSample?,
    val battery: ChatDeviceTemperatureSample?
)

internal data class ChatDeviceUsageSample(
    val cpuPercent: Float?,
    val memoryPercent: Float?,
    val gpuPercent: Float?,
    val npuPercent: Float?,
    val gpuEstimated: Boolean = false,
    val npuEstimated: Boolean = false,
    val processCpu: Boolean = false
)

/**
 * Absolute ball-size presets.
 *
 * The chosen size is stored as an absolute dp value rather than a fraction of the screen.
 * A screen fraction made the same setting produce 21.6dp on a 360dp phone and 26.9dp on a
 * 448dp one, and let the soft keyboard resize the ball whenever it changed the overlay
 * host's height.  An absolute value means the number the user picks is the size they get,
 * on every device, in every orientation.
 *
 * The presets carry no copy: the panel maps each constant to its own string resource, so the
 * enum stays a pure size model that is identical in every interface language.
 */
internal enum class FloatingDeviceStatusSize(val dp: Float) {
    SMALL(28f),
    MEDIUM(36f),
    LARGE(44f),
    EXTRA_LARGE(52f);

    companion object {
        fun nearest(storedDp: Float): FloatingDeviceStatusSize =
            entries.minByOrNull { kotlin.math.abs(it.dp - storedDp) } ?: LARGE
    }
}

internal const val DEFAULT_FLOATING_DEVICE_STATUS_SIZE_DP = 44f
/**
 * 悬浮设备状态球的默认横向位置，以及"操作列起点"。
 *
 * ## 为什么从 0.82 改到 0.55
 *
 * 上一版注释写着"停在消息操作列左侧"、值取 0.82 —— **实际并没有**。会话里的可点元素集中在
 * 右侧操作列（复制 / 重新生成 / 查看轨迹 / 朗读回答 / 沉淀为技能），大约从屏幕宽度的 0.70
 * 开始；球体半径约 70px，停在 0.82 时正好压住「朗读回答」（真机截图可见），
 * 表现就是"点这个按钮没反应"。
 *
 * 0.55 虽然避开了操作列，却落在了**屏幕中间**——把正文从中间劈开，更难读（2026-11-14 截图确认）。
 * 0.0 是贴左边缘：正文左边距约 120px，球体宽约 121px，只压住最左侧一小条，
 * 既不挡按钮、也不劈开正文。
 * 球可以拖动且位置持久化，这里只决定**初始**落点。
 */
internal const val DEFAULT_FLOATING_X_FRACTION = 0.0f

/** 会话右侧操作列大约从这里开始；球体不得停在其上。 */
internal const val ACTION_COLUMN_START_FRACTION = 0.70f

/**
 * Content tiers, one per preset.
 *
 * The previous single `ballSize >= 32.dp` branch made the ball's contents reflow all at
 * once part-way through the range.  Each tier now has a designed layout, so growing the
 * ball adds detail progressively instead of jumping.
 */
internal enum class FloatingDeviceStatusBallTier { COMPACT, STANDARD, FULL }
