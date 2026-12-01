package com.muyuchat.mca

import com.muyuchat.core.deviceprofile.DeviceProfile
import com.muyuchat.core.modelstore.ChatModelRuntime
import com.muyuchat.core.modelstore.ModelManifest
import com.muyuchat.core.modelstore.sparseMoeInfo

internal enum class LocalModelMemoryAdmissionMode {
    ALLOW,
    SPARSE_MOE_MMAP,
    DENY
}

internal data class LocalModelMemoryAdmission(
    val mode: LocalModelMemoryAdmissionMode,
    val blocker: String? = null,
    val advisory: String? = null,
    val estimatedDenseNeedBytes: Long = 0L
) {
    val allowed: Boolean
        get() = mode != LocalModelMemoryAdmissionMode.DENY
}

/**
 * Product load admission. File-backed mmap pages and anonymous runtime memory
 * are deliberately not treated as the same thing.
 *
 * A metadata-identified sparse MoE on llama.cpp is admitted in supervised mmap
 * mode even when the GGUF is larger than the generic dense-model budget. The
 * runtime profile coordinator forces mmap on and mlock off for this capability;
 * native/runtime pressure guards remain authoritative after admission.
 */
internal object LocalModelMemoryAdmissionPolicy {
    /**
     * QAIRT allocates the whole labelled graph as one contiguous DMA-BUF region before it can
     * create the LLM. The measured ratio for a w4a16 ~3 GB bundle is about 2.25x (6.65 GiB of
     * DMA-BUF for the Qwen3-4B package), which is why a 12 GB phone must start a QAIRT load
     * immediately after a reboot instead of with a full set of background apps resident.
     *
     * The estimate is advisory only: universal device admission still lets the native load decide,
     * because a failing graph create is reported by the runtime itself.
     */
    internal fun estimateQairtDmaBufBytes(bundleBytes: Long): Long =
        maxOf(QAIRT_MIN_DMA_BUF_BYTES, (bundleBytes * 9L) / 4L)

    fun evaluate(model: ModelManifest, device: DeviceProfile): LocalModelMemoryAdmission {
        if (model.runtime == ChatModelRuntime.GENIEX_QAIRT) {
            val estimatedDmaBuf = estimateQairtDmaBufBytes(model.sizeBytes)
            val advisory = if (device.availableRamBytes in 1 until estimatedDmaBuf) {
                "QAIRT NPU 需要约 ${formatBytes(estimatedDmaBuf)} 连续 DMA-BUF，" +
                    "当前可用内存约 ${formatBytes(device.availableRamBytes)}；" +
                    "加载可能被系统回收，建议重启设备后立即加载。"
            } else {
                null
            }
            return LocalModelMemoryAdmission(
                mode = LocalModelMemoryAdmissionMode.ALLOW,
                advisory = advisory,
                estimatedDenseNeedBytes = estimatedDmaBuf
            )
        }

        val sparseMoe = model.sparseMoeInfo()
        if (model.runtime == ChatModelRuntime.LLAMA_CPP && sparseMoe.isSparseMoe) {
            val totalParametersB = sparseMoe.totalParametersB
            val activeParametersB = sparseMoe.activeParametersB
            val scale = if (activeParametersB != null && totalParametersB != null) {
                "总 ${formatScale(totalParametersB)}B / 每 token 激活约 ${formatScale(activeParametersB)}B"
            } else {
                "GGUF 架构已确认为稀疏 MoE"
            }
            val pressureAdvisory = when {
                device.isLowMemory ->
                    "系统当前报告低内存，仍将按 mmap 模式尝试；建议先关闭后台应用。"
                device.availableRamBytes in 1 until 2L * GIB ->
                    "当前可用内存偏低，仍将按 mmap 模式尝试。"
                else -> null
            }
            return LocalModelMemoryAdmission(
                mode = LocalModelMemoryAdmissionMode.SPARSE_MOE_MMAP,
                advisory = listOfNotNull(
                    "$scale；使用 mmap 文件页按需调入，不按完整 GGUF 大小做静态拒绝。",
                    pressureAdvisory
                ).joinToString(" ")
            )
        }

        val totalRam = device.displayTotalRamBytes
        val availableRam = device.availableRamBytes
        val modelBudget = device.modelMemoryBudgetBytes.takeIf { it > 0L }
            ?: maxOf(availableRam, (device.totalRamBytes * 0.70).toLong())
        val estimatedNeed = denseEstimate(model.sizeBytes)
        // A file-size/total-RAM estimate cannot prove that mmap, KV cache, or the selected
        // backend will fail. Keep pressure as a warning and let the real native load/graph result
        // decide; static RAM checks previously rejected viable large quantized models.
        val advisory = when {
            totalRam > 0L && estimatedNeed > (totalRam * 0.88).toLong() ->
                "模型约需 ${formatBytes(estimatedNeed)}，接近本机总内存 ${formatBytes(totalRam)}；将继续尝试原生 mmap 加载，失败时再根据实际错误处理。"
            device.isLowMemory ->
                "系统当前处于低内存状态（可用约 ${formatBytes(availableRam)}）；仍将尝试原生加载，建议关闭后台应用。"
            estimatedNeed > modelBudget ->
                "当前系统可用内存约 ${formatBytes(availableRam)}，运行预算偏紧；将以原生加载结果为准。"
            else -> null
        }
        return LocalModelMemoryAdmission(
            mode = LocalModelMemoryAdmissionMode.ALLOW,
            advisory = advisory,
            estimatedDenseNeedBytes = estimatedNeed
        )
    }

    private fun denseEstimate(fileBytes: Long): Long {
        if (fileBytes <= 0L) return 768L * MIB
        val scaled = if (fileBytes > Long.MAX_VALUE / 118L) {
            Long.MAX_VALUE
        } else {
            fileBytes * 118L / 100L
        }
        return if (scaled > Long.MAX_VALUE - 768L * MIB) Long.MAX_VALUE else scaled + 768L * MIB
    }

    private fun formatScale(value: Double): String =
        if (value % 1.0 == 0.0) value.toInt().toString() else "%.1f".format(value)

    private fun formatBytes(bytes: Long): String {
        val gib = bytes / GIB.toDouble()
        val mib = bytes / MIB.toDouble()
        return if (gib >= 1.0) "%.2f GB".format(gib) else "%.1f MB".format(mib)
    }

    private const val MIB = 1024L * 1024L
    private const val QAIRT_MIN_DMA_BUF_BYTES = 1536L * MIB
    private const val GIB = 1024L * 1024L * 1024L
}
