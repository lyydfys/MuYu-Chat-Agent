package com.muyuchat.mca.speech

/**
 * 两种云端语音接口风格共用的传输决策：**选哪个实现**、**状态码怎么分类**。
 *
 * ## 为什么单独一个文件
 *
 * [CloudSpeechClient] 是稳定契约（两个调用 + 错误枚举 + WAV 编解码），行数预算按 port 计算。
 * 这里的两项是实现层的公共决策，不属于契约：新增对话接口风格时加进来，音频接口风格的语义一行不改。
 *
 * ## 为什么这两项必须集中
 *
 * - **客户端选择**：朗读侧、语音输入侧、设置页音色建议都从同一个
 *   [CloudSpeechConfig.interfaceStyle] 派生；各自 `when` 一次就会分歧（“界面是音频接口、
 *   请求却打到对话接口”）。
 * - **状态码分类**：401/403 是鉴权、429 是限流（带 `Retry-After`）、5xx 是服务端不可用、
 *   其余 4xx 是请求不被接受。同一状态码在两种风格下语义相同，不允许各自解释。
 */

/**
 * 按这次判据解析出的接口风格选择客户端实现。
 *
 * 集中在一处而不是让每个调用方自己 `when`：朗读侧与语音输入侧都必须与设置页显示的接口风格、
 * 音色建议同源，否则会出现“界面是音频接口、请求却打到对话接口”的分裂。
 */
internal fun cloudSpeechClientFor(config: CloudSpeechConfig): CloudSpeechClient =
    when (config.interfaceStyle) {
        CloudSpeechStyle.AUDIO ->
            OkHttpCloudSpeechClient(config.baseUrl, config.apiKey)

        CloudSpeechStyle.CHAT ->
            ChatAudioCloudSpeechClient(config.baseUrl, config.apiKey)
    }

/**
 * HTTP 状态码 → [CloudSpeechException] 的唯一映射。
 *
 * 两种风格实现共用：`detail` 已由各实现脱敏并截断（绝不包含 API Key），本函数只做分类，
 * 不改写文案格式。
 *
 * @param callKind `text` / `bytes`，只用于“意外状态码”这一条文案。
 */
internal fun cloudSpeechFailure(
    endpoint: String,
    statusCode: Int,
    retryAfterSeconds: Long?,
    detail: String,
    callKind: String
): CloudSpeechException = when {
    statusCode == 401 || statusCode == 403 ->
        CloudSpeechException.Unauthorized(endpoint, statusCode, detail)

    statusCode == 429 ->
        CloudSpeechException.RateLimited(endpoint, statusCode, retryAfterSeconds, detail)

    statusCode in 500..599 ->
        CloudSpeechException.ServerError(endpoint, statusCode, detail)

    statusCode in 400..499 ->
        CloudSpeechException.ClientError(endpoint, statusCode, detail)

    // 3xx 不跟随 / 1xx 等异常状态：不能当成功，也没有更准确的分类，按协议不兼容记录。
    else -> CloudSpeechException.ResponseParse(
        endpoint,
        "unexpected HTTP $statusCode for $callKind: $detail"
    )
}
