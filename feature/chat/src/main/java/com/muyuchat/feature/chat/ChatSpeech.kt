package com.muyuchat.feature.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.muyuchat.core.designsystem.LocalMcaChatReading

/**
 * 朗读能力（IRIDIS 有、MCA 此前没有的能力）。
 *
 * ## 为什么用 CompositionLocal 而不是参数
 *
 * 真正会朗读的实现要 `android.speech.tts.TextToSpeech`，属于 `app` 层；
 * 而这条操作行在 `feature:chat`，**不能反向依赖 app**。如果按普通参数串联，
 * 就要在 `app → 会话屏 → 消息列表 → 气泡 → 操作行` 每一层都加一个透传参数 ——
 * 五个文件只为了搬一个回调。
 *
 * 用 CompositionLocal 的话，`app` 在根部提供一次，操作行自己取：
 * 中间层一行都不用改。
 *
 * ## 默认是 null = 不显示
 *
 * 没有提供实现时，「朗读回答」这一项**根本不出现**，而不是显示一个点了没反应的按钮。
 * 这样预览、测试和未接线的宿主都不会暴露假入口。
 */
interface ChatSpeech {

    /**
     * 当前是否正在朗读（可观察）。
     *
     * 气泡菜单靠它把「朗读回答」切换成「停止朗读」；播完后自动切回。**只读**：UI 不写这个状态，
     * 写入方是宿主注入的朗读实现（生产为 `ChatSpeechHost`）。
     *
     * 默认实现是一个永远 false 的静态 State，让没接线朗读的预览/旧测试保持“没有朗读”的行为；
     * 生产实现必须覆盖它并随真实引擎更新，否则停止入口不会出现。
     */
    val speaking: State<Boolean>
        get() = NotSpeaking

    /**
     * 朗读一段文本。返回是否**成功入队**：
     * `false` 表示引擎不可用、或清理后没有可朗读的内容。
     */
    fun speak(text: String): Boolean

    /** 停止当前朗读。必须幂等：重复调用不能崩，也不能影响下一次朗读。 */
    fun stop()
}

/** 默认 `speaking` 的共享只读状态：未接线朗读的宿主永远显示「朗读回答」。 */
private val NotSpeaking: State<Boolean> = mutableStateOf(false)

val LocalChatSpeech = staticCompositionLocalOf<ChatSpeech?> { null }

/**
 * 生成结束后自动朗读。
 *
 * ## 为什么按 [messageKey] + [isComplete] 做 key
 *
 * `LaunchedEffect` 只在 key 变化时重跑，所以同一段文本不会在每次重组时重念一遍；换一条消息
 * （id 变化）或同一条消息从"生成中"变"已完成"时各触发一次，正是用户期望的时机。
 *
 * ## 为什么不在生成过程中念
 *
 * 流式文本每几十毫秒变一次，逐段朗读会变成噪音（引擎会不断被打断重念）。整段完成后再念，
 * 用户听到的是完整回答。
 */
@Composable
internal fun AutoReadAloudEffect(messageKey: String, text: String, isComplete: Boolean) {
    // 开关来自宿主注入的朗读偏好（默认关闭 = 旧行为）。
    val autoReadAloud = LocalMcaChatReading.current.autoReadAloud
    val speech = LocalChatSpeech.current
    if (!autoReadAloud || speech == null) return
    // 只有"从生成中变成完成"这一次才念。历史消息一进入列表就是完成态，如果只按 isComplete
    // 判断，打开任何会话都会把已有回答挨个念一遍——那不是用户想要的"读完再听"。
    var wasComplete by remember(messageKey) { mutableStateOf(isComplete) }
    LaunchedEffect(messageKey, isComplete) {
        val plan = autoReadAloudPlan(
            autoReadAloud = autoReadAloud,
            isComplete = isComplete,
            hasText = text.isNotBlank(),
            wasComplete = wasComplete
        )
        // 只念**整段完成**的回答；新轮开始且自动朗读开启时先停掉上一轮，避免两条叠在一起念。
        // 关闭自动朗读时不停：用户手动发起的朗读不该被无关的重新生成打断。
        if (plan.stop) speech.stop()
        if (plan.speak) speech.speak(text)
        wasComplete = isComplete
    }
}
/**
 * 自动朗读在某一帧该做什么：纯函数，便于用 JVM 测试钉住"何时念、何时停"。
 *
 * 三条规则：
 * 1. 只有**自动朗读开启**且**整段完成**且有正文时才念——流式过程中不出声；
 * 2. 新一轮生成开始（未完成）且自动朗读开启时才停——关闭时不能打断手动朗读；
 * 3. 其余情况什么都不做（不念也不停），避免对无关消息产生副作用。
 */
internal data class AutoReadAloudPlan(val speak: Boolean = false, val stop: Boolean = false)

/**
 * [wasComplete] 是这条消息在**上一帧**是否已经完成：只有"生成中 → 完成"的那一次才 `speak`。
 * 历史消息首帧就是完成态，因此不会在被复用到列表时被念出来。
 */
internal fun autoReadAloudPlan(
    autoReadAloud: Boolean,
    isComplete: Boolean,
    hasText: Boolean,
    wasComplete: Boolean = false
): AutoReadAloudPlan = when {
    autoReadAloud && isComplete && !wasComplete && hasText -> AutoReadAloudPlan(speak = true)
    autoReadAloud && !isComplete -> AutoReadAloudPlan(stop = true)
    else -> AutoReadAloudPlan()
}