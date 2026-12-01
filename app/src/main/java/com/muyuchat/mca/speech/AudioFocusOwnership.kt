package com.muyuchat.mca.speech

import java.util.concurrent.atomic.AtomicLong

/**
 * 焦点所有权账本：谁申请的焦点，只能由谁释放。
 *
 * ## 要解决的问题
 *
 * `OfflineTtsSpeaker` 允许新一次 `speak` 直接作废上一条（`generation++`），两条朗读会在
 * worker 上短暂重叠。上一条朗读的收尾分支若直接 `abandon()`，会把**新一次朗读刚申请的**焦点
 * 一起还掉——新朗读随后无焦点播放，来电时就会和通话抢音。
 *
 * 这里用递增的 owner（朗读代次）记录当前焦点属于谁：
 * - [claim] 记下新 owner；
 * - [release] 只有 owner **仍然是它** 时才真正释放（CAS，旧朗读的迟到释放是空操作）；
 * - [releaseCurrent] 给 `stop()`/`release()` 用：释放当前任何 owner 持有的焦点。
 *
 * 纯 JVM 类（只依赖 `AtomicLong`），可在单测里覆盖“旧代次不能释放新代次”这条竞态规则。
 */
internal class AudioFocusOwnership {

    private val activeOwner = AtomicLong(NO_OWNER)

    /** 记录 [owner] 现在持有焦点（会覆盖前一个 owner，等价于焦点被新朗读接手）。 */
    fun claim(owner: Long) {
        activeOwner.set(owner)
    }

    /** [owner] 是否是当前焦点持有者。 */
    fun isHeldBy(owner: Long): Boolean = activeOwner.get() == owner

    /**
     * 释放 [owner] 的焦点：仅当它仍是当前持有者时返回 true 并清空；
     * 过期 owner（已被新朗读接手，或从未持有）返回 false，**绝不释放别人的焦点**。
     */
    fun release(owner: Long): Boolean = activeOwner.compareAndSet(owner, NO_OWNER)

    /** 放弃当前仍在持有的焦点（若有）；返回是否真的释放过一个 owner。 */
    fun releaseCurrent(): Boolean = activeOwner.getAndSet(NO_OWNER) != NO_OWNER

    private companion object {
        /** owner 来自朗读代次（从 1 递增），-1 是不可能冲突的“无 owner”哨兵。 */
        const val NO_OWNER: Long = -1L
    }
}
