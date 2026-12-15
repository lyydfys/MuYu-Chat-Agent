package com.muyuchat.mca

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 加载失败后的恢复结算合同：只收尾“本次加载消费的、仍然待处理”的授权；
 * 只有真正恢复到授权回滚 profile 时才记为回滚成功，否则按失败收尾并从待恢复表移除。
 */
class RecoveryPlanSettlementTest {

    private fun plan(
        transactionId: String = "tx-1",
        identityKey: String = "identity-1",
        rollbackProfileId: String? = "profile-1"
    ) = RuntimeRecoveryPlan(
        transactionId = transactionId,
        identityKey = identityKey,
        rejectedProfileId = "rejected-1",
        rollbackProfileId = rollbackProfileId,
        recoveryAttempt = 1
    )

    @Test
    fun pendingPlanIsSettledWithTheAuthorizedRollback() = runBlocking {
        val map = mutableMapOf("identity-1" to plan())
        val calls = mutableListOf<Pair<String, String?>>()

        settleRecoveryPlanAfterFailedLoad(map, plan(), "profile-1") { transactionId, restored ->
            calls += transactionId to restored
        }

        assertEquals(listOf<Pair<String, String?>>("tx-1" to "profile-1"), calls)
        assertTrue(map.isEmpty())
    }

    @Test
    fun aDifferentRestoredProfileIsSettledAsFailedRecovery() = runBlocking {
        val map = mutableMapOf("identity-1" to plan())
        var recorded: String? = "not-called"

        settleRecoveryPlanAfterFailedLoad(map, plan(), "another-profile") { _, restored ->
            recorded = restored
        }

        assertNull(recorded)
        assertTrue(map.isEmpty())
    }

    @Test
    fun anAlreadyCompletedPlanIsNotSettledTwice() = runBlocking {
        val map = mutableMapOf<String, RuntimeRecoveryPlan>()
        var calls = 0

        settleRecoveryPlanAfterFailedLoad(map, plan(), "profile-1") { _, _ -> calls++ }

        assertEquals(0, calls)
        assertTrue(map.isEmpty())
    }

    @Test
    fun aSupersededPlanLeavesTheNewerPlanUntouched() = runBlocking {
        val newer = plan(transactionId = "tx-2")
        val map = mutableMapOf("identity-1" to newer)
        var calls = 0

        settleRecoveryPlanAfterFailedLoad(map, plan(transactionId = "tx-1"), "profile-1") { _, _ -> calls++ }

        assertEquals(0, calls)
        assertEquals("tx-2", map["identity-1"]?.transactionId)
    }
}
