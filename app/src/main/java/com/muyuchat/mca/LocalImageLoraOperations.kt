package com.muyuchat.mca

import com.muyuchat.feature.chat.ImageAdapterNoticeKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal fun downloadOfficialViggleLoraFor(
    store: UiStateWriter<LocalImageAdapterFields>,
    scope: CoroutineScope,
    localImageLoraStore: LocalImageLoraStore
) {
    if (store.state.value.localImageLoraImporting) return
    store.update {
        it.copy(
            localImageLoraImporting = true,
            localImageLoraMessage = "正在下载 Viggle v0.2.1 LoRA…",
            localImageLoraMessageKind = ImageAdapterNoticeKind.NEUTRAL
        )
    }
    scope.launch(Dispatchers.IO) {
        var lastReported = -1L
        runCatching {
            ViggleV021LoraDownloader.download(localImageLoraStore) { bytes ->
                val mb = bytes / (1024L * 1024L)
                if (mb != lastReported) {
                    lastReported = mb
                    store.update {
                        it.copy(
                            localImageLoraMessage =
                                "正在下载 Viggle v0.2.1 LoRA… ${bytes * 100 / ViggleV021LoraDownloader.EXPECTED_SIZE_BYTES}%",
                            localImageLoraMessageKind = ImageAdapterNoticeKind.NEUTRAL
                        )
                    }
                }
            }
        }.onSuccess { record ->
            store.update {
                it.copy(
                    localImageLoras = localImageLoraStore.load(),
                    localImageLoraImporting = false,
                    localImageLoraMessage = "已下载并校验 Viggle v0.2.1 LoRA：${record.name}",
                    localImageLoraMessageKind = ImageAdapterNoticeKind.NEUTRAL
                )
            }
        }.onFailure { error ->
            if (error is CancellationException) throw error
            store.update {
                it.copy(
                    localImageLoraImporting = false,
                    localImageLoraMessage = "Viggle LoRA 下载失败：${error.message ?: "网络或文件校验错误"}",
                    localImageLoraMessageKind = ImageAdapterNoticeKind.ERROR
                )
            }
        }
    }
}

internal fun downloadOfficialLightX2vLoraFor(
    store: UiStateWriter<LocalImageAdapterFields>,
    scope: CoroutineScope,
    localImageLoraStore: LocalImageLoraStore,
    variantId: String
) {
    val variant = QwenImage21LightningSchedule.findVariantById(variantId) ?: return
    val shortLabel = when (variant) {
        LightX2vQwenImage21Variant.V1_LIGHTNING_4STEP -> "LightX2V v1 (4步)"
        LightX2vQwenImage21Variant.V2_RL_4STEP -> "LightX2V v2 RL (4步)"
    }
    if (store.state.value.localImageLoraImporting) return
    store.update {
        it.copy(
            localImageLoraImporting = true,
            localImageLoraMessage = "正在下载 $shortLabel LoRA…",
            localImageLoraMessageKind = ImageAdapterNoticeKind.NEUTRAL
        )
    }
    scope.launch(Dispatchers.IO) {
        var lastReported = -1L
        runCatching {
            LightX2vQwenImage21LoraDownloader.download(variant, localImageLoraStore, onProgress = { bytes ->
                val mb = bytes / (1024L * 1024L)
                if (mb != lastReported) {
                    lastReported = mb
                    store.update {
                        it.copy(
                            localImageLoraMessage =
                                "正在下载 $shortLabel LoRA… ${bytes * 100 / variant.expectedSizeBytes}%",
                            localImageLoraMessageKind = ImageAdapterNoticeKind.NEUTRAL
                        )
                    }
                }
            })
        }.onSuccess { record ->
            store.update {
                it.copy(
                    localImageLoras = localImageLoraStore.load(),
                    localImageLoraImporting = false,
                    localImageLoraMessage = "已下载并校验 $shortLabel LoRA：${record.name}",
                    localImageLoraMessageKind = ImageAdapterNoticeKind.NEUTRAL
                )
            }
        }.onFailure { error ->
            if (error is CancellationException) throw error
            store.update {
                it.copy(
                    localImageLoraImporting = false,
                    localImageLoraMessage = "$shortLabel LoRA 下载失败：${error.message ?: "网络或文件校验错误"}",
                    localImageLoraMessageKind = ImageAdapterNoticeKind.ERROR
                )
            }
        }
    }
}
