package com.muyuchat.mca

import android.app.Application
import com.muyuchat.core.engine.McaInferenceService
import com.muyuchat.mca.agent.inference.AgentNativeToolEvidenceStore
import com.muyuchat.mca.composition.AgentHostAssembly
import com.muyuchat.mca.presentation.AgentMemoryAdminService
import com.muyuchat.mca.presentation.AgentModelCatalogAdapter
import com.muyuchat.mca.presentation.AgentToolPackageAdminService
import java.io.File
import kotlinx.coroutines.flow.StateFlow

/** Lazy app-facing adapters for the one process-owned Agent host. */
internal class MainViewModelAgentPorts(
    application: Application,
    private val host: AgentHostAssembly,
    engine: McaInferenceService,
    state: StateFlow<MainUiState>
) {
    val runtime by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { host.runtime() }

    /** Latest validated task template id bound from the composer (read at turn submission). */
    fun selectedTemplateId(): String? = host.lastSelectedTemplateId

    fun updateSelectedTemplateId(templateId: String?) {
        host.lastSelectedTemplateId = templateId
    }

    suspend fun switchRunToMainScreen(runId: String): Boolean = host.switchRunToMainScreen(runId)
    suspend fun retryVirtualScreen(runId: String) = host.retryVirtualScreen(runId)
    suspend fun endRunFromMismatch(runId: String) = host.endRunFromMismatch(runId)
    suspend fun recoverRun(runId: String): Boolean = host.recoverRun(runId)
    suspend fun recoverUnappliedInterjection(runId: String, commandId: String): Boolean =
        host.recoverUnappliedInterjection(runId, commandId)
    suspend fun editQueuedInterjection(
        runId: String,
        expectedRunRevision: Long,
        interjectionId: String,
        text: String
    ): String? = host.editQueuedInterjection(runId, expectedRunRevision, interjectionId, text)
    suspend fun retractQueuedInterjection(
        runId: String,
        expectedRunRevision: Long,
        interjectionId: String
    ): String? = host.retractQueuedInterjection(runId, expectedRunRevision, interjectionId)
    val packageActions by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { host.packageService() }
    val skillAdmin by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { host.skillAdminService() }
    val mcpAdmin by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { host.mcpAdminService() }
    val workflowAdmin by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { host.workflowAdminService() }
    val workflowSchedule by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { host.workflowScheduleAdminService() }
    val memoryAdmin by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { AgentMemoryAdminService.create(application) }
    val toolPackageAdmin by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AgentToolPackageAdminService.create(application, host.toolPackageLifecycle())
    }
    /**
     * 「沉淀为技能」的 UI 端口。
     *
     * 真正干活的是 [AgentHostAssembly.distillSkillFromRun]（它同时握有 journal 与 skillManager）；
     * 这里只把内部的 outcome 映射成 UI 关心的三种结局，不泄漏异常细节。
     */
    val skillDistillation by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        object : com.muyuchat.feature.chat.ChatSkillDistillation {
            override suspend fun distill(
                runId: String
            ): com.muyuchat.feature.chat.ChatSkillDistillResult =
                when (val outcome = host.distillSkillFromRun(runId)) {
                    is com.muyuchat.mca.agent.composition.AgentSkillDistillOutcome.Installed ->
                        com.muyuchat.feature.chat.ChatSkillDistillResult.Installed(
                            name = outcome.name,
                            enabled = outcome.enabled
                        )

                    com.muyuchat.mca.agent.composition.AgentSkillDistillOutcome.NotApplicable ->
                        com.muyuchat.feature.chat.ChatSkillDistillResult.NotApplicable

                    is com.muyuchat.mca.agent.composition.AgentSkillDistillOutcome.Failed -> {
                        // 失败原因必须留在日志里：「沉淀失败」四个字对用户和排障者都没有信息量。
                        android.util.Log.w("MCA-SKILL", "distill failed: " + outcome.reason)
                        com.muyuchat.feature.chat.ChatSkillDistillResult.Failed
                    }
                }
        }
    }

    val modelCatalog by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AgentModelCatalogAdapter(
            engine = engine,
            state = state,
            includeCloudModels = host.cloudModelRoutingWired,
            nativeToolEvidence = AgentNativeToolEvidenceStore(File(application.filesDir, "agent"))
        )
    }
}
