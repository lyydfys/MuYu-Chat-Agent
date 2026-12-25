package com.muyuchat.core.designsystem

/**
 * Shared accessibility action vocabulary.
 *
 * The chat workspace and the shared design-system components describe the same action in several
 * places (icon buttons, overlay scrims, menu rows). Keeping the verbs in one place stops the same
 * action from being announced as "关闭" in one surface and "关闭菜单" in another purely by drift.
 *
 * These are accessible labels, not visible text: changing a constant changes what TalkBack says,
 * not what is drawn, so the frozen visual contract is untouched. Context-specific names are still
 * allowed ("关闭研究模式选择", "复制代码"); they must start from the canonical verb below.
 */
public object McaActionLabels {
    /** Navigate back to the preceding screen. */
    public const val BACK: String = "返回"

    /** Close/dismiss a layer that has no more specific subject. */
    public const val CLOSE: String = "关闭"

    /** Cancel a transient dialog or a pending non-destructive action. */
    public const val CANCEL: String = "取消"

    /** Retry a failed load or render (not "重新生成", which repeats a model turn). */
    public const val RETRY: String = "重试"

    /** Copy the current subject to the clipboard. */
    public const val COPY: String = "复制"

    /** Ask the model for another answer to the same turn. */
    public const val REGENERATE: String = "重新生成"

    /** Start a normal send. */
    public const val SEND: String = "发送"

    /** Stop the in-flight generation. */
    public const val STOP: String = "停止"

    /** Open the overflow menu of the current surface. */
    public const val OPEN_MORE: String = "打开更多操作"

    /**
     * Empty a text field in one tap.
     *
     * Used by [McaTextField]'s clear affordance and by the few search bars that already carry their
     * own variant, so the same action is not announced as "清空搜索" in one place and "清除" in
     * another. Context-specific names may extend it ("清空搜索") but must start from this verb.
     */
    public const val CLEAR: String = "清空输入"
}
