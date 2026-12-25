package com.muyuchat.feature.video.workspace

import com.muyuchat.core.video.contract.CloudVideoConfig
import com.muyuchat.core.video.contract.CloudVideoModelCapabilities
import com.muyuchat.core.video.contract.CloudVideoModelOption
import com.muyuchat.core.video.contract.CloudVideoPort
import com.muyuchat.core.video.contract.CloudVideoProbeResult
import com.muyuchat.core.video.contract.CloudVideoProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keeps credentials, capability selection and provider discovery out of the editor. */
internal class CloudVideoSettings(
    private val scope: CoroutineScope,
    private val cloudVideoPort: CloudVideoPort?,
    private val onLoaded: (CloudVideoConfig) -> Unit,
) {
    private var cloudSaveJob: Job? = null
    private var probeJob: Job? = null
    private var modelJob: Job? = null
    private var edited = false

    private val _cloudConfig = MutableStateFlow(CloudVideoConfig())
    val cloudConfig: StateFlow<CloudVideoConfig> = _cloudConfig.asStateFlow()

    private val _cloudCapabilities = MutableStateFlow(
        cloudVideoPort?.defaultCapabilities(_cloudConfig.value.protocol, _cloudConfig.value.modelId)
            ?: CloudVideoModelCapabilities(),
    )
    val cloudCapabilities: StateFlow<CloudVideoModelCapabilities> = _cloudCapabilities.asStateFlow()

    private val _cloudModels = MutableStateFlow<List<CloudVideoModelOption>>(emptyList())
    val cloudModels: StateFlow<List<CloudVideoModelOption>> = _cloudModels.asStateFlow()

    private val _cloudModelsLoading = MutableStateFlow(false)
    val cloudModelsLoading: StateFlow<Boolean> = _cloudModelsLoading.asStateFlow()

    private val _cloudProbeResult = MutableStateFlow<CloudVideoProbeResult?>(null)
    val cloudProbeResult: StateFlow<CloudVideoProbeResult?> = _cloudProbeResult.asStateFlow()

    private val _cloudProbing = MutableStateFlow(false)
    val cloudProbing: StateFlow<Boolean> = _cloudProbing.asStateFlow()

    private val _cloudAspectRatio = MutableStateFlow("16:9")
    val cloudAspectRatio: StateFlow<String> = _cloudAspectRatio.asStateFlow()

    private val _cloudResolution = MutableStateFlow("720p")
    val cloudResolution: StateFlow<String> = _cloudResolution.asStateFlow()

    private val _cloudDurationSec = MutableStateFlow(5)
    val cloudDurationSec: StateFlow<Int> = _cloudDurationSec.asStateFlow()

    private val _cloudGenerateAudio = MutableStateFlow(false)
    val cloudGenerateAudio: StateFlow<Boolean> = _cloudGenerateAudio.asStateFlow()

    fun setCloudAspectRatio(ratio: String) {
        _cloudAspectRatio.value = ratio
    }

    fun setCloudResolution(resolution: String) {
        _cloudResolution.value = resolution
    }

    fun setCloudDurationSec(seconds: Int) {
        _cloudDurationSec.value = seconds.coerceIn(2, 30)
    }

    fun setCloudGenerateAudio(enabled: Boolean) {
        _cloudGenerateAudio.value = enabled
    }

    fun selectCloudProtocol(protocol: CloudVideoProtocol) {
        val prev = _cloudConfig.value
        val nextBase = if (prev.baseUrl.isBlank() || prev.baseUrl == prev.protocol.defaultBaseUrl) {
            protocol.defaultBaseUrl
        } else {
            prev.baseUrl
        }
        val nextModel = if (prev.modelId.isBlank() || prev.modelId == prev.protocol.defaultModelId) {
            protocol.defaultModelId
        } else {
            prev.modelId
        }
        updateCloudConfig(prev.copy(protocol = protocol, baseUrl = nextBase, modelId = nextModel))
    }

    fun updateCloudConfig(config: CloudVideoConfig, autoDetectProtocol: Boolean = false) {
        val previous = _cloudConfig.value
        val detectedConfig = if (autoDetectProtocol && config.protocol != CloudVideoProtocol.CUSTOM_ASYNC_JSON && cloudVideoPort != null) {
            val detected = cloudVideoPort.detectProtocol(config.baseUrl)
            config.copy(protocol = detected)
        } else {
            config
        }
        val resolved = if (previous.credentialScope != detectedConfig.credentialScope) {
            _cloudModels.value = emptyList()
            _cloudProbeResult.value = null
            detectedConfig.copy(
                apiKey = detectedConfig.apiKey.takeUnless { it == previous.apiKey }.orEmpty(),
                extraHeaders = emptyMap(),
            )
        } else detectedConfig
        edited = true
        if (previous != resolved) {
            probeJob?.cancel()
            modelJob?.cancel()
            _cloudModelsLoading.value = false
            _cloudProbing.value = false
            _cloudProbeResult.value = null
        }
        applyConfig(resolved)
        cloudSaveJob?.cancel()
        cloudSaveJob = scope.launch {
            kotlinx.coroutines.delay(250)
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { cloudVideoPort?.saveConfig(resolved) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                _cloudProbeResult.value = CloudVideoProbeResult(false, resolved.protocol, "Credential save failed")
            }
        }
    }

    private fun applyConfig(resolved: CloudVideoConfig) {
        _cloudConfig.value = resolved
        val caps = cloudVideoPort?.defaultCapabilities(resolved.protocol, resolved.modelId)
            ?: CloudVideoModelCapabilities()
        _cloudCapabilities.value = caps
        if (_cloudAspectRatio.value !in caps.aspectRatios && caps.aspectRatios.isNotEmpty()) {
            _cloudAspectRatio.value = caps.aspectRatios.first()
        }
        if (_cloudResolution.value !in caps.resolutions && caps.resolutions.isNotEmpty()) {
            _cloudResolution.value = caps.resolutions.first()
        }
        if (_cloudDurationSec.value !in caps.durationsSec && caps.durationsSec.isNotEmpty()) {
            _cloudDurationSec.value = caps.durationsSec.first()
        }
        if (!caps.supportsAudio) {
            _cloudGenerateAudio.value = false
        }
    }

    init {
        if (cloudVideoPort != null) scope.launch {
            val loaded = try {
                withContext(Dispatchers.IO) { cloudVideoPort.loadSavedConfig() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!edited) failure("Unable to load cloud credentials")
                return@launch
            }
            if (!edited) {
                applyConfig(loaded)
                onLoaded(loaded)
            }
        }
    }

    private fun failure(message: String) {
        _cloudProbeResult.value = CloudVideoProbeResult(false, _cloudConfig.value.protocol, message)
    }

    fun refreshCloudModels() {
        val target = cloudVideoPort ?: return
        if (modelJob?.isActive == true) return
        val config = _cloudConfig.value
        modelJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            _cloudModelsLoading.value = true
            try {
                val models = target.listModels(config).getOrThrow()
                ensureActive()
                _cloudModels.value = models
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                failure("Could not retrieve cloud models")
            } finally {
                if (modelJob == coroutineContext[Job]) _cloudModelsLoading.value = false
            }
        }
        modelJob?.start()
    }

    fun probeCloudConnection() {
        val target = cloudVideoPort ?: return
        if (probeJob?.isActive == true) return
        val config = _cloudConfig.value
        probeJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            _cloudProbing.value = true
            try {
                val result = target.probe(config)
                ensureActive()
                _cloudProbeResult.value = result
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                failure("Cloud connection failed")
            } finally {
                if (probeJob == coroutineContext[Job]) _cloudProbing.value = false
            }
        }
        probeJob?.start()
    }
}
