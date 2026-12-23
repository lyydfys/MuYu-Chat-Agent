package com.muyuchat.feature.chat

import androidx.annotation.StringRes
import org.json.JSONObject

/** Normalizes a user/native backend label to the accelerator family it names. */
internal fun normalizeChatAcceleratorBackend(raw: String?): String? {
    val value = raw?.trim()?.lowercase().orEmpty()
    if (value.isBlank() || value == "unknown" || value == "unavailable" || value == "none") return null
    return when {
        value == "cpu" || value.contains("cpu") -> "cpu"
        value == "gpu" || value.contains("gpu") || value.contains("opencl") ||
            value.contains("vulkan") || value.contains("adreno") ||
            value.contains("mali") || value.contains("immortalis") -> "gpu"
        value == "npu" || value.contains("npu") || value.contains("htp") ||
            value.contains("qnn") || value.contains("qairt") -> "npu"
        else -> value
    }
}

/**
 * Pure projection for one accelerator row.  `supported`, `selectedBackend`,
 * and `actualBackend` are intentionally independent so a configured delegate
 * cannot be presented as an executing delegate without native proof.
 *
 * The row carries resource ids and data arguments, never finished copy: the panel resolves
 * [ChatDeviceStatusItem.label] / `.value` / `.detail` at the Compose edge, so the same projection
 * renders correctly under every interface language.
 */
internal fun chatAcceleratorStatusItem(
    key: String,
    label: ChatDeviceStatusText,
    accelerator: String,
    cloud: Boolean,
    supported: Boolean?,
    selectedBackend: String?,
    actualBackend: String?,
    executionObserved: Boolean,
    @StringRes unavailableValue: Int = R.string.chat_device_status_value_unavailable,
    @StringRes unknownValue: Int = R.string.chat_device_status_value_pending,
    @StringRes idleValue: Int = R.string.chat_device_status_value_idle,
    extraDetail: ChatDeviceStatusText? = null
): ChatDeviceStatusItem {
    val selected = normalizeChatAcceleratorBackend(selectedBackend)
    val actual = normalizeChatAcceleratorBackend(actualBackend)
    val running = !cloud && executionObserved && actual == accelerator
    val selectedHere = !cloud && selected == accelerator
    val valueRes = when {
        cloud -> idleValue
        running -> R.string.chat_device_status_value_running
        supported == false -> unavailableValue
        selectedHere -> R.string.chat_device_status_value_selected
        supported == true -> R.string.chat_device_status_value_available
        else -> unknownValue
    }
    val supportLabel = ChatDeviceStatusText.Res(
        when (supported) {
            true -> R.string.chat_device_status_support_available
            false -> R.string.chat_device_status_support_unavailable
            null -> R.string.chat_device_status_support_unknown
        }
    )
    // Backend names are identifiers, not copy: they are passed through as data so a translated
    // template can still name the delegate that the runtime reported.
    val selectedName = selectedBackend?.trim().orEmpty()
    val actualName = actualBackend?.trim().orEmpty()
    val selectedLabel = when {
        cloud -> ChatDeviceStatusText.Res(R.string.chat_device_status_selected_cloud)
        selectedHere -> ChatDeviceStatusText.Res(
            R.string.chat_device_status_selected_backend,
            listOf(ChatDeviceStatusText.Data(selectedName.ifBlank { accelerator }))
        )
        selected != null -> ChatDeviceStatusText.Res(
            R.string.chat_device_status_selected_backend,
            listOf(ChatDeviceStatusText.Data(selectedName))
        )
        else -> ChatDeviceStatusText.Res(R.string.chat_device_status_selected_unspecified)
    }
    val actualLabel = when {
        cloud -> ChatDeviceStatusText.Res(R.string.chat_device_status_actual_cloud)
        running -> ChatDeviceStatusText.Res(
            R.string.chat_device_status_actual_native_proof,
            listOf(ChatDeviceStatusText.Data(actualName.ifBlank { accelerator }))
        )
        actual != null -> ChatDeviceStatusText.Res(
            R.string.chat_device_status_actual_unconfirmed_execution,
            listOf(ChatDeviceStatusText.Data(actualName))
        )
        else -> ChatDeviceStatusText.Res(R.string.chat_device_status_actual_unconfirmed)
    }
    // Proof first.  This line is the narrowest thing in the panel, so whichever fragment
    // survives must be the one that says whether execution was actually proven.
    val details: List<ChatDeviceStatusText> = buildList {
        add(actualLabel)
        add(supportLabel)
        add(selectedLabel)
        extraDetail?.let(::add)
    }
    val known = cloud || supported != null || selected != null || actual != null || executionObserved
    return ChatDeviceStatusItem(
        key = key,
        label = label,
        value = ChatDeviceStatusText.Res(valueRes),
        detail = details,
        active = running,
        known = known,
        tone = when {
            running -> ChatDeviceStatusTone.ACTIVE
            !known -> ChatDeviceStatusTone.UNKNOWN
            else -> ChatDeviceStatusTone.NEUTRAL
        }
    )
}

/**
 * Converts the native runtime evidence already present in [ChatUiState] into
 * concise status rows. Unknown GPU/NPU evidence stays visibly unknown; it is
 * never presented as a device rejection.
 */
internal fun ChatUiState.deviceStatusItems(
    memorySample: ChatDeviceMemorySample? = null,
    temperatureSample: ChatDeviceTemperatureSample? = null,
    temperatureSamples: ChatDeviceTemperatureSamples? = null
): List<ChatDeviceStatusItem> {
    val (cpuActive, gpuActualBackend, npuActualBackend, gpuExecutionObserved, npuExecutionObserved) = executionRows()
    val selectedLocalModel = localModels.firstOrNull { it.id == selectedModelId }
    val selectedBackend = if (selectedModelIsCloud) {
        null
    } else {
        selectedLocalModel?.selectedBackendId
            ?: runCatching { JSONObject(generationParams.advancedJson.ifBlank { "{}" }) }
                .getOrNull()
                ?.let { root ->
                    root.optString("backend")
                        .ifBlank { root.optString("backend_type") }
                        .takeIf(String::isNotBlank)
                }
    }
    val nativeExecutionEvidence = stats.backendExecutionEvidence?.takeIf(String::isNotBlank)
    val gpuExtraDetail: ChatDeviceStatusText? = when {
        !gpuExecutionObserved -> null
        stats.hasVerifiedGpuExecution && stats.gpuOffloadLayersKnown ->
            ChatDeviceStatusText.Res(
                R.string.chat_device_status_gpu_layers_verified,
                listOf(ChatDeviceStatusText.Data(stats.gpuOffloadLayers.toString()))
            )
        stats.hasVerifiedGpuExecution ->
            ChatDeviceStatusText.Res(R.string.chat_device_status_gpu_execution_verified)
        // The native evidence string is a wire value, not copy: it is shown verbatim in any locale.
        nativeExecutionEvidence != null -> ChatDeviceStatusText.Data(nativeExecutionEvidence)
        else -> null
    }
    val gpuItem = chatAcceleratorStatusItem(
        key = "gpu",
        label = ChatDeviceStatusText.Data("GPU"),
        accelerator = "gpu",
        cloud = selectedModelIsCloud,
        supported = if (gpuExecutionObserved) true else stats.gpuOffloadSupported,
        selectedBackend = selectedBackend,
        actualBackend = gpuActualBackend,
        executionObserved = gpuExecutionObserved,
        extraDetail = if (selectedModelIsCloud) null else gpuExtraDetail
    )
    val npuItem = chatAcceleratorStatusItem(
        key = "npu",
        label = ChatDeviceStatusText.Data("NPU"),
        accelerator = "npu",
        cloud = selectedModelIsCloud,
        supported = if (npuExecutionObserved) true else stats.npuSupported,
        selectedBackend = selectedBackend,
        actualBackend = npuActualBackend,
        executionObserved = npuExecutionObserved,
        // Without an explicit capability probe or execution proof, NPU is
        // idle/unknown.  A configured LiteRT NPU delegate is not execution.
        unknownValue = R.string.chat_device_status_value_idle,
        extraDetail = nativeExecutionEvidence?.takeIf { npuExecutionObserved && !selectedModelIsCloud }?.let { ChatDeviceStatusText.Data(it) }
    )
    val freshMemory = memorySample?.takeIf { it.totalKb > 0L }
    val memoryTotal = freshMemory?.totalKb ?: stats.totalMemKb
    val memoryAvailable = (freshMemory?.availableKb ?: stats.availMemKb)
        .coerceIn(0L, memoryTotal.coerceAtLeast(0L))
    val memoryUsed = (memoryTotal - memoryAvailable).coerceAtLeast(0L)
    val memoryValue: ChatDeviceStatusText = if (memoryTotal > 0L) {
        // A formatted reading, not a sentence: the same digits and units in every language.
        ChatDeviceStatusText.Data(
            "${formatMemoryMb(memoryUsed)} / ${formatMemoryMb(memoryTotal)}"
        )
    } else {
        ChatDeviceStatusText.Res(R.string.chat_device_status_value_pending)
    }
    val memoryDetail: List<ChatDeviceStatusText> = if (memoryTotal > 0L) {
        listOf(
            ChatDeviceStatusText.Res(
                R.string.chat_device_status_memory_available,
                listOf(ChatDeviceStatusText.Data(formatMemoryMb(memoryAvailable)))
            )
        )
    } else {
        listOf(ChatDeviceStatusText.Res(R.string.chat_device_status_memory_not_reported))
    }
    return listOf(
        ChatDeviceStatusItem(
            key = "cpu",
            label = ChatDeviceStatusText.Data("CPU"),
            value = ChatDeviceStatusText.Res(
                if (cpuActive) {
                    R.string.chat_device_status_value_running
                } else {
                    R.string.chat_device_status_value_online
                }
            ),
            // CPU previously carried an unconditional "系统线程与回退执行" blurb, so the one
            // backend that is always available was the only one with no proof statement.
            detail = when {
                selectedModelIsCloud -> listOf(
                    ChatDeviceStatusText.Res(R.string.chat_device_status_actual_cloud),
                    ChatDeviceStatusText.Res(R.string.chat_device_status_support_available)
                )
                cpuActive -> listOf(
                    ChatDeviceStatusText.Res(R.string.chat_device_status_actual_cpu_native_proof),
                    ChatDeviceStatusText.Res(R.string.chat_device_status_support_available)
                )
                else -> listOf(
                    ChatDeviceStatusText.Res(R.string.chat_device_status_support_available),
                    ChatDeviceStatusText.Res(R.string.chat_device_status_actual_unconfirmed)
                )
            },
            active = cpuActive,
            tone = if (cpuActive) {
                ChatDeviceStatusTone.ACTIVE
            } else {
                ChatDeviceStatusTone.NEUTRAL
            }
        ),
        gpuItem,
        npuItem,
        ChatDeviceStatusItem(
            key = "memory",
            label = ChatDeviceStatusText.Res(R.string.chat_device_status_label_memory),
            value = memoryValue,
            detail = memoryDetail,
            active = freshMemory?.lowMemory ?: stats.isLowMemory,
            known = memoryTotal > 0L,
            tone = when {
                memoryTotal <= 0L -> ChatDeviceStatusTone.UNKNOWN
                freshMemory?.lowMemory ?: stats.isLowMemory -> ChatDeviceStatusTone.CRITICAL
                else -> ChatDeviceStatusTone.NEUTRAL
            }
        ),
        temperatureRow(if (temperatureSamples == null) temperatureSample else temperatureSamples.soc)
    ) + if (temperatureSamples != null) listOf(temperatureRow(temperatureSamples.battery, true)) else emptyList()
}

private fun temperatureRow(sample: ChatDeviceTemperatureSample?, battery: Boolean = false): ChatDeviceStatusItem {
    val band = sample?.let {
        when {
            !battery -> chatTemperatureBand(it.celsius)
            it.celsius >= 45f -> TemperatureBand.HOT
            it.celsius >= 40f -> TemperatureBand.WARM
            else -> TemperatureBand.NORMAL
        }
    }
    return ChatDeviceStatusItem(
        key = if (battery) "battery" else "temperature",
        label = ChatDeviceStatusText.Res(
            if (battery) R.string.chat_device_status_label_battery else R.string.chat_device_status_label_temperature
        ),
        value = sample?.let { ChatDeviceStatusText.Data("%.1f°C".format(java.util.Locale.US, it.celsius)) }
            ?: ChatDeviceStatusText.Res(R.string.chat_device_status_value_unavailable),
        detail = listOf(if (sample != null && band != null) {
            ChatDeviceStatusText.Res(
                R.string.chat_device_status_temperature_detail,
                listOf(ChatDeviceStatusText.Data(sample.source), ChatDeviceStatusText.Res(band.labelRes))
            )
        } else ChatDeviceStatusText.Res(R.string.chat_device_status_temperature_no_sensor)),
        active = band != null && band != TemperatureBand.NORMAL,
        known = sample != null,
        tone = when (band) {
            TemperatureBand.HOT -> ChatDeviceStatusTone.CRITICAL
            TemperatureBand.WARM -> ChatDeviceStatusTone.WARN
            TemperatureBand.NORMAL -> ChatDeviceStatusTone.NEUTRAL
            null -> ChatDeviceStatusTone.UNKNOWN
        }
    )
}

private data class ExecutionRows(
    val cpuActive: Boolean = false,
    val gpuBackend: String? = null,
    val npuBackend: String? = null,
    val gpuObserved: Boolean = false,
    val npuObserved: Boolean = false
)

internal fun ChatUiState.hasCurrentDeviceStats(): Boolean =
    stats.loaded && !selectedModelIsCloud &&
        (selectedModelId == null || localModels.none { it.loaded && it.id != selectedModelId })

private fun ChatUiState.executionRows(): ExecutionRows {
    if (!hasCurrentDeviceStats()) return ExecutionRows()
    val backend = stats.backend.trim().lowercase()
    val nativeActualBackend = stats.actualBackend
    val actual = normalizeChatAcceleratorBackend(nativeActualBackend)
    val npuExecutionObserved = stats.npuExecutionObserved || (stats.htpCompletedBatches ?: 0) > 0 ||
        (stats.backendExecutionObserved && actual == "npu")
    val gpuExecutionObserved = (stats.gpuCompletedKernels ?: 0) > 0 || (!npuExecutionObserved &&
        ((stats.hasVerifiedGpuExecution && actual != "npu") || (stats.backendExecutionObserved && actual == "gpu")))
    val gpuActualBackend = when {
        gpuExecutionObserved && actual == "gpu" -> nativeActualBackend
        gpuExecutionObserved -> "gpu"
        npuExecutionObserved -> null
        else -> nativeActualBackend
    }
    val npuActualBackend = when {
        npuExecutionObserved && (stats.htpCompletedBatches ?: 0) > 0 -> "HTP"
        npuExecutionObserved && actual != "npu" -> "npu"
        gpuExecutionObserved && !npuExecutionObserved -> null
        else -> nativeActualBackend
    }
    val cpuActive = !gpuExecutionObserved && !npuExecutionObserved &&
        (backend.contains("cpu") || (stats.backendExecutionObserved && actual == "cpu"))
    return ExecutionRows(cpuActive, gpuActualBackend, npuActualBackend, gpuExecutionObserved, npuExecutionObserved)
}
