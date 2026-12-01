package com.muyuchat.mca.speech

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 焦点所有权账本的竞态契约测试。
 *
 * 真实场景：用户连续点两条消息的「朗读」，第一次朗读还在 worker 上收尾，第二次已经申请到焦点。
 * 如果旧朗读的 `finally` 直接 `abandon()`，会把新朗读的焦点一起还掉——随后新朗读无焦点播放，
 * 来电时会抢音。这里把“旧 owner 的迟到释放必须是空操作”钉死。
 */
class AudioFocusOwnershipTest {

    @Test
    fun onlyTheCurrentOwnerCanReleaseItsFocus() {
        val ownership = AudioFocusOwnership()
        ownership.claim(1L)

        assertTrue("当前 owner 释放应成功", ownership.release(1L))
        assertFalse("同一 owner 重复释放必须为空操作", ownership.release(1L))
        assertFalse("释放后不再持有", ownership.isHeldBy(1L))
    }

    @Test
    fun aStaleOwnerMustNeverReleaseANewerOwnersFocus() {
        val ownership = AudioFocusOwnership()
        ownership.claim(1L)
        ownership.claim(2L)

        assertFalse("旧代次的迟到释放绝不能掐掉新代次的焦点", ownership.release(1L))
        assertTrue("新代次的焦点必须还在", ownership.isHeldBy(2L))

        assertTrue(ownership.release(2L))
        assertFalse(ownership.isHeldBy(2L))
    }

    @Test
    fun claimingANewOwnerSupersedesTheOldOneWithoutReleasingThePlatformFocus() {
        val ownership = AudioFocusOwnership()
        ownership.claim(1L)
        ownership.claim(2L)

        assertFalse("claim 之后旧 owner 不再持有", ownership.isHeldBy(1L))
        assertTrue(ownership.isHeldBy(2L))
        assertFalse("旧 owner 的释放仍是空操作", ownership.release(1L))
        assertTrue("新 owner 的焦点没有被旧 owner 的释放影响", ownership.isHeldBy(2L))
    }

    @Test
    fun releaseCurrentDropsAnyOwnerAndLeavesStaleReleasesAsNoOps() {
        val ownership = AudioFocusOwnership()
        ownership.claim(7L)

        assertTrue("stop()/release() 要能释放当前任何 owner", ownership.releaseCurrent())
        assertFalse("释放过的 owner 再释放仍是空操作", ownership.release(7L))
        assertFalse(ownership.isHeldBy(7L))
    }

    @Test
    fun releasingAnEmptyLedgerIsANoOp() {
        val ownership = AudioFocusOwnership()

        assertFalse(ownership.release(1L))
        assertFalse(ownership.releaseCurrent())
        assertFalse(ownership.isHeldBy(1L))
    }

    @Test
    fun theLedgerCanBeReusedForTheNextReading() {
        val ownership = AudioFocusOwnership()
        ownership.claim(1L)
        assertTrue(ownership.release(1L))

        ownership.claim(2L)
        assertTrue(ownership.isHeldBy(2L))
        assertTrue(ownership.release(2L))
        assertFalse(ownership.isHeldBy(2L))
    }
}
