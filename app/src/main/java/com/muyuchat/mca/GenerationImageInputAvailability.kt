package com.muyuchat.mca

import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import java.io.File
import java.util.Locale

/**
 * 生图输入引用的提交前可用性判定（app 侧）。
 *
 * 与 feature:chat 的工作台体检互补：工作台在点击「生成」时检查并清掉失效引用；这里在唯一执行
 * owner 的准入处再做一次，覆盖工作台以外的入口（历史重试、Local API、助手工具续跑）。缺失的
 * 输入不再进入队列，从而不会留下一条「任务失败 + 悬空引用」的循环；提示词与模型选择保持不变。
 *
 * 纯函数只接收 `isReadable` 探针，JVM 测试不需要 Context。
 */

/** 生图输入引用的角色。标签是 `@StringRes`，控制流只依赖枚举值本身。 */
internal enum class GenerationInputAssetRole(@StringRes val fieldLabelRes: Int) {
    INPUT(R.string.generation_image_input_availability_role_input),
    MASK(R.string.generation_image_input_availability_role_mask),
    CONTROL(R.string.generation_image_input_availability_role_control),
}

internal data class GenerationInputReference(
    val role: GenerationInputAssetRole,
    val reference: String?,
)

/** 所有非空且探针判定不可读的角色；空引用（该任务不需要这类输入）被忽略。 */
internal fun missingGenerationImageInputRoles(
    references: List<GenerationInputReference>,
    isReadable: (String) -> Boolean,
): List<GenerationInputAssetRole> = references
    .filter { (_, reference) -> !reference.isNullOrBlank() }
    .filterNot { (_, reference) -> isReadable(requireNotNull(reference)) }
    .map { (role, _) -> role }

/**
 * 缺失输入提示的结构化描述：资源 id + 角色列表。
 *
 * 判定与提示都是纯函数，取不到 `stringResource`，所以这里只给出信号；调用方在 UI 边缘用
 * [localizedText] 渲染，英文界面下显示的就是英文。
 */
internal data class GenerationInputMissingMessage(
    @StringRes val messageRes: Int,
    val roles: List<GenerationInputAssetRole>,
)

/** 在 UI 边缘把结构化提示渲染成当前语言的一句话。 */
internal fun GenerationInputMissingMessage.localizedText(context: Context): String =
    context.getString(
        messageRes,
        roles.joinToString(
            context.getString(R.string.generation_image_input_availability_separator)
        ) { role -> context.getString(role.fieldLabelRes) },
    )

/** 可操作原因的结构化描述；空列表返回 null。 */
internal fun generationImageInputMissingMessage(
    roles: List<GenerationInputAssetRole>,
): GenerationInputMissingMessage? {
    if (roles.isEmpty()) return null
    return GenerationInputMissingMessage(
        R.string.generation_image_input_availability_missing,
        roles,
    )
}

/** 引用是否仍可被本进程读取：file/绝对路径看文件，content 看打开流，data URL 只校验结构。 */
internal fun generationImageReferenceReadable(
    context: Context,
    reference: String?,
): Boolean {
    val value = reference?.trim().orEmpty()
    if (value.isEmpty()) return false
    if (value.startsWith("data:image/", ignoreCase = true)) {
        return value.substringAfter("base64,", missingDelimiterValue = "").isNotBlank()
    }
    val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return false
    val appContext = context.applicationContext
    return when (uri.scheme?.lowercase(Locale.US)) {
        "content" -> runCatching {
            appContext.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true }
                ?: appContext.contentResolver.openInputStream(uri)?.use { true }
                ?: false
        }.getOrDefault(false)
        "file" -> {
            val file = File(uri.path.orEmpty())
            file.isFile && file.canRead()
        }
        null, "" -> {
            val file = File(value)
            file.isAbsolute && file.isFile && file.canRead()
        }
        else -> false
    }
}

/** 一份 [LocalImageInputDraft] 的全部输入引用（角色顺序固定，便于提示文案稳定）。 */
internal fun localImageInputReferences(
    draft: LocalImageInputDraft,
): List<GenerationInputReference> = listOf(
    GenerationInputReference(GenerationInputAssetRole.INPUT, draft.inputImageReference),
    GenerationInputReference(GenerationInputAssetRole.MASK, draft.maskImageReference),
    GenerationInputReference(GenerationInputAssetRole.CONTROL, draft.controlImageReference),
)
