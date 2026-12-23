package com.muyuchat.mca

import com.muyuchat.mca.priv.PrivChannelState
import org.junit.Assert.assertEquals
import org.junit.Test

class PrivChannelActionResolverTest {

    @Test
    fun `requests external permission only when binder is alive and neither channel is ready`() {
        assertEquals(
            PrivChannelTapAction.REQUEST_EXTERNAL_PERMISSION,
            PrivChannelActionResolver.resolveTapAction(
                embeddedState = PrivChannelState.AwaitingStart("/sdcard/Android/data/pkg/files/priv/start.sh"),
                externalBinderAlive = true,
                externalAuthorized = false
            )
        )
    }

    @Test
    fun `opens setup dialog when binder is absent even if external app might not exist`() {
        assertEquals(
            PrivChannelTapAction.OPEN_SETUP_DIALOG,
            PrivChannelActionResolver.resolveTapAction(
                embeddedState = PrivChannelState.AwaitingStart("/sdcard/Android/data/pkg/files/priv/start.sh"),
                externalBinderAlive = false,
                externalAuthorized = false
            )
        )
        assertEquals(
            PrivChannelTapAction.OPEN_SETUP_DIALOG,
            PrivChannelActionResolver.resolveTapAction(
                embeddedState = PrivChannelState.Probing,
                externalBinderAlive = false,
                externalAuthorized = false
            )
        )
    }

    @Test
    fun `opens setup dialog when external service is already authorized or stalled`() {
        assertEquals(
            PrivChannelTapAction.OPEN_SETUP_DIALOG,
            PrivChannelActionResolver.resolveTapAction(
                embeddedState = PrivChannelState.AwaitingStart("/sdcard/Android/data/pkg/files/priv/start.sh"),
                externalBinderAlive = true,
                externalAuthorized = true
            )
        )
        assertEquals(
            PrivChannelTapAction.OPEN_SETUP_DIALOG,
            PrivChannelActionResolver.resolveTapAction(
                embeddedState = PrivChannelState.Failed("probe_timeout"),
                externalBinderAlive = true,
                externalAuthorized = true
            )
        )
    }

    @Test
    fun `opens setup dialog when built-in channel is already ready`() {
        assertEquals(
            PrivChannelTapAction.OPEN_SETUP_DIALOG,
            PrivChannelActionResolver.resolveTapAction(
                embeddedState = PrivChannelState.Ready,
                externalBinderAlive = true,
                externalAuthorized = false
            )
        )
    }
}
