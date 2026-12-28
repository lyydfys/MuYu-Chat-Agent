package com.muyuchat.mca

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class PreparedLocalImageUi(
    val capabilities: LocalImageUiCapabilitiesSnapshot?,
    val readiness: String?,
    val label: String
)

private const val TRANSIENT_IMAGE_PREP_RETRY_DELAY_MS = 1_500L
private const val TRANSIENT_IMAGE_PREP_MAX_ATTEMPTS = 5
private const val TRANSIENT_IMAGE_FILE_CHANGED_MARKER = "校验期间发生变化"

internal fun isTransientLocalImagePreparationError(readiness: String?): Boolean =
    readiness != null && TRANSIENT_IMAGE_FILE_CHANGED_MARKER in readiness

internal suspend fun prepareLocalImageUiMapWithRetry(
    localImageModels: List<LocalImageModelRecord>,
    qnnImageVerificationCurrentByModelId: Map<String, Boolean>,
    previous: Map<String, PreparedLocalImageUi>,
    maxAttempts: Int = TRANSIENT_IMAGE_PREP_MAX_ATTEMPTS,
    retryDelayMs: Long = TRANSIENT_IMAGE_PREP_RETRY_DELAY_MS,
    prepare: (LocalImageModelRecord, Boolean?) -> PreparedLocalImageUi = ::prepareLocalImageUi,
    waitBeforeRetry: suspend (Long) -> Unit = ::delay,
    onSnapshot: (Map<String, PreparedLocalImageUi>) -> Unit
) {
    val latest = LinkedHashMap<String, PreparedLocalImageUi>(localImageModels.size)
    var pending = localImageModels
    val attempts = maxAttempts.coerceAtLeast(1)
    for (attempt in 1..attempts) {
        val nextPending = mutableListOf<LocalImageModelRecord>()
        for (model in pending) {
            val prepared = prepare(model, qnnImageVerificationCurrentByModelId[model.id])
            if (attempt < attempts && isTransientLocalImagePreparationError(prepared.readiness)) {
                nextPending += model
                previous[model.path]?.let { latest[model.path] = it }
            } else {
                latest[model.path] = prepared
            }
        }
        onSnapshot(latest.toMap())
        if (nextPending.isEmpty()) return
        pending = nextPending
        waitBeforeRetry(retryDelayMs)
    }
}

/**
 * Re-reads immutable local image capabilities on IO whenever the catalog changes, the caller bumps
 * [refreshNonce] (e.g. entering the Image workspace or switching models), or the host Activity
 * resumes so manually pushed single-file weights appear without restarting the app.
 */
@Composable
internal fun rememberPreparedLocalImageUi(
    localImageModels: List<LocalImageModelRecord>,
    qnnImageVerificationCurrentByModelId: Map<String, Boolean>,
    refreshNonce: Int
): State<Map<String, PreparedLocalImageUi>> {
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumeNonce by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeNonce += 1
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return produceState<Map<String, PreparedLocalImageUi>>(
        initialValue = emptyMap(),
        localImageModels,
        qnnImageVerificationCurrentByModelId,
        refreshNonce,
        resumeNonce
    ) {
        val previous = value
        withContext(Dispatchers.IO) {
            prepareLocalImageUiMapWithRetry(
                localImageModels = localImageModels,
                qnnImageVerificationCurrentByModelId = qnnImageVerificationCurrentByModelId,
                previous = previous,
                onSnapshot = { snapshot -> value = snapshot }
            )
        }
    }
}

/** Call on IO. Compose consumes only the immutable result, never the model filesystem. */
internal fun prepareLocalImageUi(model: LocalImageModelRecord, verified: Boolean?): PreparedLocalImageUi =
    try {
        val capabilities = model.imageCapabilitiesForUi()
        PreparedLocalImageUi(capabilities,
            model.localImageReadinessForUi(verified, capabilities),
            model.localImageReadinessLabelForUi(verified, capabilities))
    } catch (error: Exception) {
        PreparedLocalImageUi(null, "无法读取模型配置：${error.message}。请在模型页刷新或重新导入。", "读取失败")
    }
