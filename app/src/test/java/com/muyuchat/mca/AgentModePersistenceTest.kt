package com.muyuchat.mca

import android.app.Application
import com.muyuchat.core.engine.ChatMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Agent 模式跨进程记忆的确定性测试。
 *
 * 这里不碰 Android 的持久化实现：`SharedPreferences` 只出现在 `AgentModePreferenceStore` 里，
 * 而协调器只认 [AgentModePreferencePort]。本文件覆盖真正会出错的两处：
 *
 * 1. 切换模式时必须落盘——否则重启静默复位，用户看到的就是「Agent 又坏了」；
 * 2. 冷启动恢复只许写 `agentModeEnabled`，**不许**弹提示、也不许清研究覆盖：
 *    启动不是一次用户动作，替用户做决定比不复位更糟。
 *
 * 持久化文件本身的读写往返另由 `AgentModePreferenceStoreTest` 用假 SharedPreferences 覆盖。
 */
class AgentModePersistenceTest {

    @Test
    fun enablingAgentModePersistsTheChoice() {
        val port = FakeConfigPort(MainUiState())
        val preference = FakePreference(startingRead = false)
        val coordinator = coordinator(port, preference)

        coordinator.changeAgentMode(true)

        assertTrue(port.uiState().agentModeEnabled)
        assertTrue(preference.value)
        assertEquals(1, preference.writeCount)
    }

    @Test
    fun disablingAgentModePersistsTheChoiceToo() {
        val port = FakeConfigPort(MainUiState(agentModeEnabled = true))
        val preference = FakePreference(startingRead = true)
        val coordinator = coordinator(port, preference)

        coordinator.changeAgentMode(false)

        assertFalse(port.uiState().agentModeEnabled)
        assertFalse(preference.value)
    }

    @Test
    fun startupRestoresTheModeThatWasLeftOn() {
        val port = FakeConfigPort(MainUiState())
        coordinator(port, FakePreference(startingRead = true)).restoreAgentMode()

        assertTrue(port.uiState().agentModeEnabled)
    }

    @Test
    fun startupLeavesTheModeOffWhenItWasLeftOff() {
        val port = FakeConfigPort(MainUiState())
        coordinator(port, FakePreference(startingRead = false)).restoreAgentMode()

        assertFalse(port.uiState().agentModeEnabled)
    }

    /** 启动后弹「已开启 Agent 模式」会让用户以为刚点了什么。 */
    @Test
    fun startupRestoreAnnouncesNothing() {
        val port = FakeConfigPort(MainUiState())
        coordinator(port, FakePreference(startingRead = true)).restoreAgentMode()

        val status = port.uiState().statusMessage
        assertTrue("启动恢复不该写状态提示，实际为：$status", status.isNullOrEmpty())
    }

    /** 恢复更不该替用户清掉研究覆盖：那是本轮对话的显式选择。 */
    @Test
    fun startupRestoreKeepsTheResearchOverride() {
        val port = FakeConfigPort(
            MainUiState(webSearchResearchModeOverride = WebSearchResearchMode.DEEP)
        )
        coordinator(port, FakePreference(startingRead = true)).restoreAgentMode()

        assertTrue(port.uiState().agentModeEnabled)
        assertEquals(WebSearchResearchMode.DEEP, port.uiState().webSearchResearchModeOverride)
    }

    /** 幂等：已是开启态时不产生额外提交，重复调用也不累积提示。 */
    @Test
    fun startupRestoreIsIdempotent() {
        val port = FakeConfigPort(MainUiState(agentModeEnabled = true))
        val coordinator = coordinator(port, FakePreference(startingRead = true))

        coordinator.restoreAgentMode()
        coordinator.restoreAgentMode()

        assertTrue(port.uiState().agentModeEnabled)
        assertTrue(port.uiState().statusMessage.isNullOrEmpty())
    }

    /**
     * 恢复只许动 `agentModeEnabled` 这一个字段。
     *
     * `applyRestoreAgentMode` 是一次 `WebSearchFields.copy`，而这批字段与联网检索共用同一个写权限；
     * 只要有人以后在恢复里顺手多写一个字段，用户已经配好的检索参数或本轮的诊断记录就会被启动
     * 悄悄改掉。这里把同一 copy 里的其余 webSearch 字段全部钉住。
     */
    @Test
    fun startupRestoreKeepsEveryOtherWebSearchField() {
        val config = WebSearchConfig(
            enabled = true,
            provider = WebSearchProviderType.SEARXNG,
            endpoint = "https://search.example.test",
            apiKey = "k-1",
            maxResults = 7,
            fetchPageContent = false,
            triggerMode = WebSearchTriggerMode.ALWAYS,
            researchMode = WebSearchResearchMode.DEEP
        )
        val diagnostic = WebSearchDiagnosticRecord(
            providerLabel = "SearXNG",
            triggerModeLabel = "总是",
            query = "上一次的检索",
            success = true,
            message = "上次自检通过"
        )
        val before = MainUiState(
            webSearchConfig = config,
            webSearchTurnMode = WebSearchTurnMode.ON,
            webSearchOneShotEnabled = true,
            webSearchStatusMessage = "本轮将联网检索",
            webSearchDiagnostics = listOf(diagnostic)
        )
        val port = FakeConfigPort(before)

        coordinator(port, FakePreference(startingRead = true)).restoreAgentMode()

        val after = port.uiState()
        assertTrue(after.agentModeEnabled)
        assertEquals(config, after.webSearchConfig)
        assertEquals(WebSearchTurnMode.ON, after.webSearchTurnMode)
        assertTrue(after.webSearchOneShotEnabled)
        assertEquals("本轮将联网检索", after.webSearchStatusMessage)
        assertEquals(listOf(diagnostic), after.webSearchDiagnostics)
    }

    /** 落盘不能反过来改掉「开启 Agent 模式 = 清掉研究覆盖」这条既有互斥语义。 */
    @Test
    fun enablingAgentModeStillClearsTheResearchOverride() {
        val port = FakeConfigPort(
            MainUiState(webSearchResearchModeOverride = WebSearchResearchMode.DEEP)
        )
        val coordinator = coordinator(port, FakePreference(startingRead = false))

        coordinator.changeAgentMode(true)

        assertTrue(port.uiState().agentModeEnabled)
        assertNull(port.uiState().webSearchResearchModeOverride)
    }

    /** 无持久化端口的构造路径（既有测试与无 Context 场景）必须照旧可用。 */
    @Test
    fun unavailablePreferenceKeepsTheOldBehaviour() {
        val port = FakeConfigPort(MainUiState())
        val coordinator = coordinator(port, AgentModePreferencePort.Unavailable)

        coordinator.restoreAgentMode()
        coordinator.changeAgentMode(true)

        assertTrue(port.uiState().agentModeEnabled)
    }

    private fun coordinator(
        port: FakeConfigPort,
        preference: AgentModePreferencePort
    ): WebSearchWorkflowCoordinator = WebSearchWorkflowCoordinator(
        port = port,
        terminalPort = FakeSettlementPort(),
        scope = CoroutineScope(Dispatchers.Unconfined),
        agentModePreference = preference
    )

    /** 记录写入次数，好让「切换模式只写一次」可断言。 */
    private class FakePreference(startingRead: Boolean) : AgentModePreferencePort {
        var value: Boolean = startingRead
        var writeCount: Int = 0

        override fun read(): Boolean = value

        override fun write(enabled: Boolean) {
            value = enabled
            writeCount++
        }
    }

    private class FakeConfigPort(initialState: MainUiState) : WebSearchConfigPort {
        val stateFlow = MutableStateFlow(initialState)
        var savedConfig: WebSearchConfig? = null

        override val context: Application
            get() = throw UnsupportedOperationException("context not needed for unit test")

        override fun uiState(): MainUiState = stateFlow.value

        override fun updateUiState(transform: (WebSearchFields) -> WebSearchFields) {
            stateFlow.update { snapshot ->
                transform(snapshot.toWebSearchFields()).mergeInto(snapshot)
            }
        }

        override fun saveConfig(config: WebSearchConfig) {
            savedConfig = config
        }

        override fun appendDiagnostic(record: WebSearchDiagnosticRecord): List<WebSearchDiagnosticRecord> =
            emptyList()

        override fun clearDiagnostics(): List<WebSearchDiagnosticRecord> = emptyList()

        override val provider: WebSearchProvider
            get() = throw UnsupportedOperationException("provider not needed for unit test")
    }

    private class FakeSettlementPort : ChatTerminalSettlementPort {
        private val stateFlow = MutableStateFlow(MainUiState())

        override fun uiState(): MainUiState = stateFlow.value

        override fun <Result> updateUiStateWithResult(
            transform: (ConversationSettlementFields) -> Pair<ConversationSettlementFields, Result>
        ): Result = throw UnsupportedOperationException("settlement is not used in these tests")

        override val webSearchDiagnosticStore: WebSearchDiagnosticStore
            get() = throw UnsupportedOperationException("diagnostic store not needed")

        override fun currentChatModelId(state: MainUiState): String? = null

        override fun upsertSession(
            state: MainUiState,
            occurredAt: Long,
            sessions: List<ChatSessionRecord>,
            sessionId: String,
            messages: List<ChatMessage>,
            assistantId: String?,
            modelMode: String?,
            modelId: String?
        ): List<ChatSessionRecord> = sessions

        override fun isRunCurrent(runId: Long?): Boolean = true

        override fun discardPendingOutput(runId: Long?) = Unit
    }
}
