package com.muyuchat.mca.agent.tools

import com.muyuchat.core.dsh.browser.DshBrowserClickDispatch
import com.muyuchat.core.dsh.browser.DshBrowserEngineCaps
import com.muyuchat.core.dsh.browser.DshBrowserEnginePort
import com.muyuchat.core.dsh.browser.DshBrowserLoadOutcome
import com.muyuchat.core.dsh.browser.DshBrowserLoadState
import com.muyuchat.core.dsh.browser.DshBrowserNavOp
import com.muyuchat.core.dsh.browser.DshBrowserNavResult
import com.muyuchat.core.dsh.browser.DshBrowserObservation
import com.muyuchat.core.dsh.browser.DshBrowserScrollDirection
import com.muyuchat.core.dsh.browser.DshBrowserScrollPosition
import com.muyuchat.core.dsh.browser.DshBrowserTarget
import com.muyuchat.core.dsh.browser.DshBrowserTextRead
import com.muyuchat.core.dsh.browser.DshBrowserTypeDispatch
import com.muyuchat.core.dsh.browser.DshBrowserViewport

/**
 * Minimal in-test browser engine for the Agent tool test.
 *
 * `:core:dsh-browser`'s own `FakeBrowserEngine` lives in that module's `test` source set and is not
 * on this module's test classpath, so this file carries just enough behaviour for the cases here:
 * `open` reports a loaded page, and every other port member answers a neutral value because these
 * tests stop at scope construction, URL policy and the no-page guard.
 */
internal class AgentBrowserTestEngine : DshBrowserEnginePort {

    val loaded = mutableListOf<String>()

    override suspend fun createTab(tabId: String, startUrl: String?) = Unit

    override suspend fun closeTab(tabId: String) = Unit

    override suspend fun load(tabId: String, url: String): DshBrowserLoadOutcome {
        loaded += url
        return DshBrowserLoadOutcome(
            state = DshBrowserLoadState.READY,
            url = url,
            title = "Test page",
            ready = true
        )
    }

    override suspend fun observe(tabId: String, includeText: Boolean): DshBrowserObservation =
        DshBrowserObservation(
            url = loaded.lastOrNull() ?: "about:blank",
            title = "Test page",
            viewport = VIEWPORT,
            nodes = emptyList(),
            textLines = emptyList(),
            mutationCount = 0L
        )

    override suspend fun resolve(tabId: String, ref: String): DshBrowserTarget? = null

    override suspend fun click(tabId: String, target: DshBrowserTarget): DshBrowserClickDispatch =
        DshBrowserClickDispatch(via = "test", clickedAt = null)

    override suspend fun type(
        tabId: String,
        target: DshBrowserTarget,
        text: String,
        replace: Boolean
    ): DshBrowserTypeDispatch = DshBrowserTypeDispatch(
        value = text,
        via = "test",
        dispatched = true
    )

    override suspend fun read(tabId: String, ref: String?): DshBrowserTextRead = DshBrowserTextRead(
        text = "",
        isField = false,
        tag = "div",
        type = "",
        value = "",
        placeholder = "",
        disabled = false
    )

    override suspend fun navigate(tabId: String, op: DshBrowserNavOp): DshBrowserNavResult =
        DshBrowserNavResult(noHistory = false)

    override suspend fun scroll(
        tabId: String,
        direction: DshBrowserScrollDirection,
        amount: Int
    ): DshBrowserScrollPosition = DshBrowserScrollPosition(
        scrollY = 0,
        innerHeight = VIEWPORT.height,
        docHeight = VIEWPORT.height
    )

    override fun capabilities(): DshBrowserEngineCaps = DshBrowserEngineCaps(
        engine = "test",
        userAgent = null,
        viewport = VIEWPORT,
        processIsolation = true,
        overlayAvailable = true,
        downloadsPolicy = "none"
    )

    override suspend fun close() = Unit

    private companion object {
        val VIEWPORT = DshBrowserViewport(width = 1080, height = 1920)
    }
}
