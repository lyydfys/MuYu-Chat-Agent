package com.muyuchat.mca.video.remote

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteWorkflowCancelPolicyTest {

    @Test
    fun targetedInterruptRequiresPromptAndServerCapability() {
        assertTrue(RemoteWorkflowCancelPlan.plan("p1", allowTargetedCancel = true).targetedInterrupt)
        assertFalse(RemoteWorkflowCancelPlan.plan("p1", allowTargetedCancel = false).targetedInterrupt)
        assertFalse(RemoteWorkflowCancelPlan.plan(null, allowTargetedCancel = true).targetedInterrupt)
    }

    @Test
    fun queueDeleteRequiresKnownPrompt() {
        assertTrue(RemoteWorkflowCancelPlan.plan("p1", allowTargetedCancel = false).deleteFromQueue)
        assertFalse(RemoteWorkflowCancelPlan.plan(null, allowTargetedCancel = true).deleteFromQueue)
    }

    @Test
    fun localStopDetailNeverClaimsRemoteCancellation() {
        assertTrue(
            RemoteWorkflowCancelPlan.plan("p1", allowTargetedCancel = false)
                .localStopDetail
                .contains("远端可能仍在运行"),
        )
        assertTrue(
            RemoteWorkflowCancelPlan.plan("p1", allowTargetedCancel = true)
                .localStopDetail
                .contains("远端停止未确认"),
        )
        assertTrue(
            RemoteWorkflowCancelPlan.plan(null, allowTargetedCancel = false)
                .localStopDetail
                .contains("提交结果未知"),
        )
    }
}
