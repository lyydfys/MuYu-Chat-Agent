package com.muyuchat.core.agent.runtime.run

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设备资源锁的语义。
 *
 * 这些用例钉的不是"能不能加锁"，而是三件在真实运行里会咬人的事：
 *
 * 1. **互斥真的生效**（否则两个工具同时点屏幕，比排队更糟）；
 * 2. **可重入**（同一个 run 的顺序工具会重复申请同一块资源，把自家人挡在门外等于自锁）；
 * 3. **释放幂等**（调用方在 `finally` 统一释放，而 run 终止路径可能已经释放过——
 *    此时抛异常会把清理变成新的失败点）。
 */
class AgentDeviceResourceLockTest {

    private val phoneScreen = AgentDeviceResourceLock.ResourceKey("screen", "com.tencent.mobileqq")

    @Test
    fun `a second owner is refused and told who holds the key`() {
        val lock = AgentDeviceResourceLock()

        assertTrue(lock.acquire(phoneScreen, "run-a") is AgentDeviceResourceLock.Acquire.Granted)
        val refused = lock.acquire(phoneScreen, "run-b")

        assertTrue(refused is AgentDeviceResourceLock.Acquire.Busy)
        assertEquals("run-a", (refused as AgentDeviceResourceLock.Acquire.Busy).heldBy)
    }

    @Test
    fun `different keys do not block each other`() {
        val lock = AgentDeviceResourceLock()
        val otherApp = AgentDeviceResourceLock.ResourceKey("screen", "com.tencent.mm")

        assertTrue(lock.acquire(phoneScreen, "run-a") is AgentDeviceResourceLock.Acquire.Granted)
        assertTrue(lock.acquire(otherApp, "run-b") is AgentDeviceResourceLock.Acquire.Granted)
        assertEquals(2, lock.size())
    }

    @Test
    fun `the same owner may re-enter without deadlocking itself`() {
        val lock = AgentDeviceResourceLock()

        val first = lock.acquire(phoneScreen, "run-a")
        val second = lock.acquire(phoneScreen, "run-a")

        assertTrue(first is AgentDeviceResourceLock.Acquire.Granted)
        assertFalse((first as AgentDeviceResourceLock.Acquire.Granted).reentrant)
        assertTrue(second is AgentDeviceResourceLock.Acquire.Granted)
        assertTrue((second as AgentDeviceResourceLock.Acquire.Granted).reentrant)
        assertEquals("run-a", lock.holderOf(phoneScreen))
    }

    @Test
    fun `re-entrant grants need matching releases before the key frees up`() {
        val lock = AgentDeviceResourceLock()
        repeat(3) { lock.acquire(phoneScreen, "run-a") }

        lock.release(phoneScreen, "run-a")
        lock.release(phoneScreen, "run-a")
        assertTrue("still held after two of three releases", lock.isHeld(phoneScreen))

        lock.release(phoneScreen, "run-a")
        assertFalse("third release frees the key", lock.isHeld(phoneScreen))
        assertNull(lock.holderOf(phoneScreen))
    }

    @Test
    fun `release is idempotent and never throws on a free or foreign key`() {
        val lock = AgentDeviceResourceLock()

        // 从未持有：静默无副作用（finally 里统一释放时会遇到这种情况）。
        lock.release(phoneScreen, "run-a")
        assertFalse(lock.isHeld(phoneScreen))

        // 由别人持有：不得代他人释放。
        assertTrue(lock.acquire(phoneScreen, "run-a") is AgentDeviceResourceLock.Acquire.Granted)
        lock.release(phoneScreen, "run-b")
        assertTrue("a foreign owner must not free someone else's key", lock.isHeld(phoneScreen))
        assertEquals("run-a", lock.holderOf(phoneScreen))

        // 重复释放：第二次是空操作。
        lock.release(phoneScreen, "run-a")
        lock.release(phoneScreen, "run-a")
        assertFalse(lock.isHeld(phoneScreen))
    }

    @Test
    fun `a waiter can take the key once the holder releases`() {
        val lock = AgentDeviceResourceLock()
        assertTrue(lock.acquire(phoneScreen, "run-a") is AgentDeviceResourceLock.Acquire.Granted)
        assertTrue(lock.acquire(phoneScreen, "run-b") is AgentDeviceResourceLock.Acquire.Busy)

        lock.release(phoneScreen, "run-a")

        assertTrue(
            "the refused owner may take the key after the release",
            lock.acquire(phoneScreen, "run-b") is AgentDeviceResourceLock.Acquire.Granted
        )
    }

    @Test
    fun `exactly one of many concurrent owners wins the key`() = runBlocking {
        val lock = AgentDeviceResourceLock()
        val owners = (1..16).map { "run-$it" }

        val results = owners
            .map { owner -> async(Dispatchers.Default) { owner to lock.acquire(phoneScreen, owner) } }
            .awaitAll()

        val granted = results.filter { it.second is AgentDeviceResourceLock.Acquire.Granted }
        val refused = results.filter { it.second is AgentDeviceResourceLock.Acquire.Busy }

        assertEquals("a single winner is the whole point of the lock", 1, granted.size)
        assertEquals(15, refused.size)
        assertEquals(granted.single().first, lock.holderOf(phoneScreen))
    }
}
