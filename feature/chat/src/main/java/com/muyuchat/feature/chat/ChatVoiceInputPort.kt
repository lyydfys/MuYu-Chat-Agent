package com.muyuchat.feature.chat

/**
 * Why a voice session could not start, or why it ended without a usable transcript.
 *
 * A typed reason instead of a message on purpose: `feature:chat` owns no prose, and the sentence the
 * user reads is resolved from `res/values` at the Compose edge. An unknown platform error therefore
 * cannot leak an English system string into a Chinese UI, and the mapping stays in one place.
 */
enum class ChatVoiceInputNotice {
    /** RECORD_AUDIO is not granted yet; the host asked for it and the user may retry afterwards. */
    PERMISSION_REQUIRED,

    /** This host has no recognizer at all (no service installed, or the port is Unavailable). */
    UNAVAILABLE,

    /** A session was already running; one microphone session at a time. */
    BUSY,

    /** The recognizer heard nothing or gave up waiting for speech. */
    NO_SPEECH,

    /** Anything else from the platform recognizer, kept distinguishable from "no words". */
    RECOGNIZER_ERROR,

    /** A live session did not survive activity recreation; nothing was captured. */
    INTERRUPTED
}

/**
 * The one-shot answer to "may this session start".
 *
 * [NEEDS_PERMISSION] is separate from [UNAVAILABLE] because they call for different UI: the first
 * was already forwarded to the system permission dialog and can be retried after granting, the
 * second means there is nothing to retry on this device.
 */
enum class ChatVoiceInputStart {
    STARTED,
    NEEDS_PERMISSION,
    UNAVAILABLE,
    BUSY
}

/**
 * Callbacks for exactly one voice session.
 *
 * Every callback is delivered on the main thread and belongs to the [inputId] the session started
 * with. A late callback from a cancelled session must be ignored by the caller: [ChatVoiceInputState]
 * already drops partial/final results for a session it no longer owns.
 */
interface ChatVoiceInputListener {
    fun onPartial(text: String)
    fun onFinal(text: String)
    fun onFailure(notice: ChatVoiceInputNotice)

    /**
     * 会话范围内的一句提示，由宿主传入已翻译好的文案。
     *
     * 这里只承载“这次按住的实时字幕为什么没有出现”一类解释，**不改变识别结果**：真正的
     * 最终文本仍只经 [onFinal] 交付。文案属于宿主（`:app` 从资源解析），`feature:chat`
     * 不持有这句中文；空串表示不显示。
     */
    fun onHint(text: String)
}

/**
 * Hold-to-talk microphone port.
 *
 * ## Why `inputId` on every call
 *
 * Recording is a long-lived, cancellable side effect while the composer keeps running. Carrying the
 * session id means a stale release (gesture ended after the state machine moved on) cannot stop a
 * newer session, and the host can drop callbacks for a session it no longer owns instead of guessing
 * from timing.
 *
 * ## Why the port is the capability
 *
 * [Unavailable] is the single spelling of "this host cannot listen": the composer hides the entry on
 * it rather than showing a button that does nothing. A host with a recognizer but no permission is
 * NOT unavailable — it answers [ChatVoiceInputStart.NEEDS_PERMISSION] and asks for the grant only at
 * the moment the user actually presses.
 */
interface ChatVoiceInputPort {
    fun start(inputId: String, listener: ChatVoiceInputListener): ChatVoiceInputStart

    /** Hands the session to the recognizer for its final result. */
    fun stop(inputId: String)

    /** Drops the session: no final result is delivered and nothing is released to the UI. */
    fun cancel(inputId: String)

    companion object {
        /** No recognizer on this host (or none wired by the app). Nothing is ever delivered. */
        val Unavailable: ChatVoiceInputPort = object : ChatVoiceInputPort {
            override fun start(inputId: String, listener: ChatVoiceInputListener): ChatVoiceInputStart =
                ChatVoiceInputStart.UNAVAILABLE

            override fun stop(inputId: String) = Unit

            override fun cancel(inputId: String) = Unit
        }
    }
}
