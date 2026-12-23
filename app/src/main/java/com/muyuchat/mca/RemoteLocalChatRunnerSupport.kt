package com.muyuchat.mca

import org.json.JSONObject

/**
 * Remote local-chat runner support (P7/S29), moved verbatim from RemoteLocalChatRunner.kt:
 * loaded-model-loss stats confirmation, the worker load-result disposition classifier and the
 * runner exception type. Consumed by the runner body and the worker state tests, same package.
 */

internal fun workerStatsConfirmLoadedModelLoss(expectedLoaded: Boolean, stats: JSONObject?): Boolean {
    if (!expectedLoaded) return false
    if (stats == null) return true
    return !stats.optBoolean("loaded", false) && !stats.optBoolean("runtimeStatsDeferred", false)
}

/**
 * Native release evidence published by the worker runner, consumed by the main-process proxy.
 *
 * - A missing payload or a deferred stats snapshot is not proof of release (fail closed).
 * - MNN publishes `runtimePortReleaseConfirmed` while a port owner is pending release; GenieX and
 *   LiteRT publish `nativeReleasePending` on every stats read.
 * - Runtimes that expose neither field (llama.cpp) have no asynchronous native owner to fence.
 */
internal fun workerStatsConfirmNativeRelease(stats: JSONObject?): Boolean {
    if (stats == null || stats.length() == 0) return false
    if (stats.optBoolean("runtimeStatsDeferred", false)) return false
    if (stats.has("runtimePortReleaseConfirmed")) {
        return stats.optBoolean("runtimePortReleaseConfirmed", false)
    }
    if (stats.has("nativeReleasePending")) {
        return !stats.optBoolean("nativeReleasePending", true)
    }
    return true
}

/** Prompt-free release reason for the proxy; null when the worker did not publish one. */
internal fun workerStatsNativeReleaseMessage(stats: JSONObject?): String? {
    if (stats == null) return null
    return stats.optString("runtimePortReleaseMessage").takeIf { it.isNotBlank() }
        ?: stats.optString("nativeReleaseFailure").takeIf { it.isNotBlank() }
        ?: stats.optString("lastError").takeIf { it.isNotBlank() }
}

internal enum class WorkerLoadResultDisposition {
    COMMITTED,
    FAILED,
    LOST_AFTER_SUCCESS,
    STALE
}

internal fun classifyWorkerLoadResult(
    nativeResult: Int,
    endpointStillCurrent: Boolean,
    epochStillCurrent: Boolean
): WorkerLoadResultDisposition = when {
    nativeResult != 0 -> WorkerLoadResultDisposition.FAILED
    !endpointStillCurrent -> WorkerLoadResultDisposition.LOST_AFTER_SUCCESS
    !epochStillCurrent -> WorkerLoadResultDisposition.STALE
    else -> WorkerLoadResultDisposition.COMMITTED
}

internal class RemoteLocalChatRunnerException(
    message: String,
    cause: Throwable? = null,
    internal val workerStageDiagnostic: LocalChatWorkerStageDiagnostic? = null
) :
    IllegalStateException(message, cause)
