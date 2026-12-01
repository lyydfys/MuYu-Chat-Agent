package com.muyuchat.mca.agent.screen

/**
 * OCR 兜底引擎的接入口。
 *
 * ## 为什么要先定接口
 *
 * 选型（ML Kit bundled / PP-OCR + ONNX Runtime / Tesseract）还等产品拍板
 * （`docs/proposals/OCR_DEPENDENCY_SELECTION.md`）。接口先把形状定住，于是选型落地时
 * 只需要写一个实现类，**不动读屏链路与触发策略**。
 *
 * ## 为什么默认实现是"没有引擎"而不是"空结果"
 *
 * `None` 与"调用了但没认出字"是两件不同的事：前者意味着这次读屏本来就不该有兜底，
 * 后者是引擎工作后确实没有文字。如果默认返回空列表，调用方无法区分"没装引擎"和
 * "装了但没识别到"，会把一个未实现的路径伪装成一次成功的空观测。
 */
internal interface AgentOcrEngine {

    /** 引擎是否可用（模型已加载、许可已接受等）。不可用时调用方不得再尝试。 */
    val available: Boolean

    /**
     * 对一张已编码的截图做文本识别。
     *
     * @return 识别到的行文本（已按阅读顺序）；没有文字时返回空列表。
     *         引擎内部失败应当自行降级为空列表并记录，而不是抛异常——
     *         读屏路径不能因为 OCR 失败而整体失败。
     */
    suspend fun recognize(pngBytes: ByteArray): List<String>

    companion object {
        /**
         * 未安装任何引擎。
         *
         * `available = false` 让调用方一眼看出"兜底路径尚未就绪"，而不是得到一次空的成功观测。
         */
        val None: AgentOcrEngine = object : AgentOcrEngine {
            override val available: Boolean = false
            override suspend fun recognize(pngBytes: ByteArray): List<String> = emptyList()
        }
    }
}
