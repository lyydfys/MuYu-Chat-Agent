package com.muyuchat.mca

import com.muyuchat.core.engine.NativeModelLoadFailure
import org.json.JSONObject

internal const val MAIN_ONLY_PREFIX = "gguf-main-only-"

internal fun loadFailureMessage(error: Throwable, stage: String?, context: String): String {
    val native = error as? NativeModelLoadFailure
    val failure = LocalModelLoadFailureClassifier.classify(error.message, native?.failureStats ?: "{}")
    val message = when {
        failure.kind != LocalModelLoadFailureKind.NATIVE_LOAD_FAILURE -> failure.userMessage
        native != null -> "引擎加载返回错误码 ${native.returnCode}。请展开诊断查看错误详情，或改用兼容配置重试。"
        else -> "请查看诊断或恢复该模型的默认配置后重试。"
    }
    val step = stage?.removePrefix("正在")?.substringBefore("，")?.takeIf { it.isNotBlank() } ?: "模型加载"
    return "$step 失败（${failure.kind.name}）。$context$message"
}

// Only a real failed native load may trigger a second attempt. Never retry a
// failed release, identity check, signature proof, transaction or cancellation.
internal fun canRetryGgufLoad(error: Throwable, values: JSONObject, overrides: Set<String>): Boolean {
    if (error !is NativeModelLoadFailure) return false
    if (overrides.any { it in setOf("n_gpu_layers", "main_gpu", "split_mode", "moe_cache_mib", "n_cpu_moe") }) return false
    if (values.optInt("n_gpu_layers") !in setOf(-1, 0)) return false
    val spec = values.optString("spec_type", "none")
    if (spec == "none" && values.optInt("n_gpu_layers") == 0 && values.optInt("moe_cache_mib") == 0) return false
    return retryableLoadKind(LocalModelLoadFailureClassifier.classify(error.message, error.failureStats).kind)
}

internal fun retryableLoadKind(failure: LocalModelLoadFailureKind): Boolean = failure in setOf(
        LocalModelLoadFailureKind.BACKEND_UNAVAILABLE,
        LocalModelLoadFailureKind.MEMORY_PRESSURE,
        LocalModelLoadFailureKind.CONTEXT_CREATION_FAILED,
        LocalModelLoadFailureKind.UNSUPPORTED_QUANTIZATION_OR_OPERATION,
        LocalModelLoadFailureKind.UNSUPPORTED_RUNTIME_CONFIG,
        LocalModelLoadFailureKind.NATIVE_LOAD_FAILURE
    )

// Use a separate resolved profile. Never accept a signature mismatch as a fallback.
internal fun ggufMainOnlyValues(values: JSONObject): JSONObject = JSONObject(values.toString()).apply {
    put("spec_type", "none")
    put("spec_draft_n_max", 0)
    put("moe_cache_mib", 0)
    remove("moe_cache_elastic")
    put("n_gpu_layers", 0)
    put("main_gpu", 0)
    put("n_cpu_moe", 0)
    put("split_mode", "none")
    put("mmap", true)
    put("mlock", false)
}

internal fun miniCpmStatus(capabilities: Collection<String>, profileId: String?, spec: String): String = when {
    "minicpm5_lco_unpaired" in capabilities ->
        "MiniCPM5 主模型校验通过，DSpark 草稿缺失或不匹配。请在推荐页重新下载极速版补齐草稿。"
    profileId?.startsWith(MAIN_ONLY_PREFIX) == true ->
        "加速配置加载失败，已切换到 CPU 主模型，未启用草稿。"
    "minicpm5_lco_dspark" !in capabilities -> ""
    spec == "draft-dspark" -> "主模型和 DSpark 校验通过，已启用草稿。"
    else -> "主模型和 DSpark 校验通过，当前配置未启用草稿。"
}
