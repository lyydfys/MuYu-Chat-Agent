package com.muyuchat.feature.video.workspace

import androidx.lifecycle.SavedStateHandle
import com.muyuchat.core.video.contract.CloudVideoConfig
import com.muyuchat.core.video.contract.CloudVideoExecutionResult
import com.muyuchat.core.video.contract.CloudVideoPort
import com.muyuchat.core.video.contract.CloudVideoProgress
import com.muyuchat.core.video.contract.CloudVideoRequest
import com.muyuchat.core.video.contract.CloudVideoStage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** All state writes are confined to the ViewModel dispatcher, including provider callbacks. */
internal class CloudVideoRunOwner(
    private val scope: CoroutineScope,
    private val saved: SavedStateHandle,
    private val port: CloudVideoPort?,
) {
    private val current = MutableStateFlow(CloudVideoProgress(CloudVideoStage.IDLE))
    private val last = MutableStateFlow<CloudVideoExecutionResult?>(null)
    val progress = current.asStateFlow()
    val result = last.asStateFlow()
    private var active: Job? = null
    private val pending = MutableStateFlow<List<String>>(emptyList())
    val history = pending.asStateFlow()
    private var historyRead: Job? = null
    private val historyFailure = MutableStateFlow(false)
    val historyFailed = historyFailure.asStateFlow()
    private var historyScope: String? = null
    private fun CloudVideoConfig.scopeKey() = listOf(
        credentialScope, modelId, customStatusPathTemplate
    ).joinToString("\u0000")
    private var deleting: Job? = null

    private fun matches(config: CloudVideoConfig) =
        saved.get<String>(ENDPOINT) == config.credentialScope && saved.get<String>(MODEL) == config.modelId &&
            (saved.get<String>(STATUS_PATH) ?: config.customStatusPathTemplate) == config.customStatusPathTemplate

    fun refresh(config: CloudVideoConfig) {
        historyRead?.cancel()
        historyScope = config.scopeKey()
        historyFailure.value = false
        pending.value = emptyList()
        if (!config.isConfigured || port == null || active != null) return
        val read = scope.launch(start = CoroutineStart.LAZY) {
            val ids = try {
                port.pendingJobs(config)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (historyRead === coroutineContext[Job]) historyFailure.value = true
                emptyList()
            }
            if (historyRead === coroutineContext[Job] && active == null) {
                pending.value = (ids + listOfNotNull(saved.get<String>(JOB)?.takeIf { matches(config) })).distinct()
            }
        }
        historyRead = read
        read.start()
    }

    fun resume(config: CloudVideoConfig, id: String) {
        if (config.scopeKey() == historyScope && config.isConfigured && id in pending.value) start(config, null, id) {}
    }

    fun forget(config: CloudVideoConfig, id: String) {
        if (active != null || config.scopeKey() != historyScope || id !in pending.value || port == null || deleting?.isActive == true) return
        deleting = scope.launch {
            try {
                if (!port.forgetJob(config, id)) {
                    if (config.scopeKey() == historyScope) historyFailure.value = true
                    return@launch
                }
                if (matches(config) && saved.get<String>(JOB) == id) saved.remove<String>(JOB)
                if (config.scopeKey() == historyScope) pending.value = pending.value - id
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (config.scopeKey() == historyScope) historyFailure.value = true
            }
        }
    }

    fun reject(code: String, message: String, done: (CloudVideoExecutionResult) -> Unit) {
        if (active != null) return
        val failure = CloudVideoExecutionResult.Failed(code, message)
        current.value = CloudVideoProgress(CloudVideoStage.FAILED, detail = message)
        last.value = failure
        done(failure)
    }

    // Only resume on explicit re-entry into cloud mode. Never replay a billable submission.
    fun restore(config: CloudVideoConfig) {
        val id = saved.get<String>(JOB) ?: return
        if (config.isConfigured && matches(config) && saved.get<Boolean>(PAUSED) != true) {
            start(config, null, id) {}
        }
    }

    private fun remember(config: CloudVideoConfig, id: String) {
        saved[ENDPOINT] = config.credentialScope
        saved[MODEL] = config.modelId
        saved[STATUS_PATH] = config.customStatusPathTemplate
        saved[JOB] = id
    }

    fun start(
        config: CloudVideoConfig,
        request: CloudVideoRequest?,
        resumeId: String? = null,
        done: (CloudVideoExecutionResult) -> Unit,
    ) {
        if (active != null || deleting?.isActive == true) return
        val target = port ?: return reject("CLOUD_UNWIRED", "Cloud video port is not wired", done)
        historyRead?.cancel()
        historyRead = null
        historyFailure.value = false
        pending.value = emptyList()
        saved.remove<Boolean>(PAUSED)
        if (resumeId == null) saved.remove<String>(JOB) else remember(config, resumeId)
        last.value = null
        current.value = CloudVideoProgress(CloudVideoStage.PREPARING, 0.02f, resumeId)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val owner = coroutineContext[Job]!!
            val update: (CloudVideoProgress) -> Unit = { event ->
                scope.launch {
                    if (active === owner) {
                        current.value = event
                        event.providerJobId?.let { remember(config, it) }
                    }
                }
            }
            val outcome = try {
                if (resumeId != null) target.resumeJob(config, resumeId, update)
                else target.submitAndAwait(config, checkNotNull(request), update)
            } catch (e: CancellationException) {
                if (active === owner) {
                    active = null
                    current.value = CloudVideoProgress(CloudVideoStage.CANCELED)
                }
                throw e
            } catch (e: Exception) {
                CloudVideoExecutionResult.Failed("CLOUD_EXCEPTION", e.javaClass.simpleName, current.value.providerJobId)
            }
            if (active !== owner) return@launch
            active = null
            if (outcome !is CloudVideoExecutionResult.Failed || outcome.code == "PROVIDER_FAILED") {
                saved.remove<String>(JOB)
            } else {
                outcome.providerJobId?.let { remember(config, it) }
            }
            last.value = outcome
            current.value = when (outcome) {
                is CloudVideoExecutionResult.Succeeded -> CloudVideoProgress(CloudVideoStage.SUCCEEDED, 1f, outcome.providerJobId)
                is CloudVideoExecutionResult.Canceled -> CloudVideoProgress(CloudVideoStage.CANCELED, 0f, outcome.providerJobId)
                is CloudVideoExecutionResult.Failed -> CloudVideoProgress(CloudVideoStage.FAILED, 0f, outcome.providerJobId, outcome.message)
            }
            if (config.scopeKey() == historyScope) refresh(config)
            done(outcome)
        }
        active = job
        job.start()
    }

    fun cancel() {
        val running = active ?: return
        active = null
        val id = current.value.providerJobId
        saved[PAUSED] = true
        // Local stop does not cancel billing or invalidate the remote job.
        running.cancel()
        current.value = CloudVideoProgress(CloudVideoStage.CANCELED, providerJobId = id)
        last.value = CloudVideoExecutionResult.Canceled(id)
    }

    private companion object {
        const val PAUSED = "video.cloud.paused"
        const val JOB = "video.cloud.pending"
        const val STATUS_PATH = "video.cloud.statusPath"
        const val MODEL = "video.cloud.model"
        const val ENDPOINT = "video.cloud.endpoint"
    }
}
