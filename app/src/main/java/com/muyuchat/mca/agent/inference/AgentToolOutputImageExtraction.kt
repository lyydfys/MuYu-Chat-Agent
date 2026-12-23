package com.muyuchat.mca.agent.inference

import com.muyuchat.core.engine.ChatImageAttachment

/**
 * 从工具输出正文里把内联截图**提取成附件**，并从正文里剥掉。
 *
 * ## 为什么需要这个桥（2026-11-14 真机验证）
 *
 * `device.screen` 把截图以 `"imageDataUrl":"data:image/jpeg;base64,…"` 的形式放进工具结果 JSON。
 * 但模型的**视觉通道**在引擎侧是 `ChatMessage.imageAttachments`
 * （`messagesJson(multimodal = true)` 会把 `hasInlineData` 的附件拼成 `image_url` 部件），
 * 而 Agent 契约里的 `AgentModelMessage.attachments` **从来没有写入方**。
 *
 * 结果就是：模型收到的是一长串 base64 **字符**，不是像素。真机实测对一张白底截图回答
 * "深色主题" —— 它根本没"看见"，只是在对着乱码猜。而把图留在正文里还有一个副作用：
 * 每轮 prompt 都被几十 KB 的 base64 撑大。
 *
 * 所以在**组装模型请求**这一处做桥：把正文里的 data URL 摘出来变成附件，
 * 正文只留 `"imageAttached":true` —— 既让模型真的看到图，也不再浪费正文预算。
 *
 * ## 为什么在应用层而不是契约层
 *
 * 契约里正确的位置是 `attachments`（artifact 引用）。那条路要动 artifact 提交、
 * 运行时消息组装、以及引擎对 artifact id 的解析，是三处联动改造。
 * 这里先用一个**可测的纯函数**把通道接通、把真机行为验证出来；等 artifact 通道落地后，
 * 这个桥可以整体删掉而不影响调用方。
 *
 * 只处理 data URL 形态（不带引号、不含空白），不符合就原样返回 —— 绝不猜。
 */
internal data class InlineImageExtraction(
    /** 剥掉图片字段后的正文。没有图片时与输入完全相同。 */
    val content: String,
    /** 提取出的附件；没有可识别的内联图时为 null。 */
    val attachment: ChatImageAttachment?
)

private val INLINE_IMAGE_FIELD: Regex =
    Regex("\"imageDataUrl\"\\s*:\\s*\"(data:(image/[a-zA-Z0-9.+-]+);base64,([A-Za-z0-9+/=]+))\"")
private val IMAGE_DROPPED_FIELD: Regex = Regex("\"imageDropped\"\\s*:\\s*(true|false)")

/**
 * @param name 附件的显示名，用于诊断（引擎侧按 `uriString`/内联数据读取，名字不参与解码）。
 */
internal fun extractInlineImage(content: String, name: String = "device-screen"): InlineImageExtraction {
    val match = INLINE_IMAGE_FIELD.find(content) ?: return InlineImageExtraction(content, null)
    val dataUrl = match.groupValues[1]
    val mimeType = match.groupValues[2]
    // 正文里改成明示"图已经作为图片给出"，模型才知道自己有画面可看；
    // 同时去掉可能存在的 imageDropped 标记，避免同一条结果自相矛盾。
    val stripped = content
        .replace(match.value, "\"imageAttached\":true")
        .let { IMAGE_DROPPED_FIELD.replace(it, "\"imageAttached\":true") }
    return InlineImageExtraction(
        content = stripped,
        attachment = ChatImageAttachment(
            name = name,
            mimeType = mimeType,
            dataBase64 = dataUrl
        )
    )
}

/**
 * Strips an obsolete inline screenshot from an earlier step so multi-step screen runs retain the
 * accessibility/OCR text without feeding redundant base64 payloads or hitting per-request image caps.
 */
internal fun stripInlineImageAsStale(content: String): String {
    val match = INLINE_IMAGE_FIELD.find(content) ?: return content
    return content
        .replace(match.value, "\"imageAttached\":false,\"staleScreenshotOmitted\":true")
        .let { IMAGE_DROPPED_FIELD.replace(it, "\"imageAttached\":false") }
}
