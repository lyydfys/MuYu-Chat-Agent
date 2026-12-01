package com.muyuchat.mca.agent.screen

/**
 * 何时该把"读屏"交给 OCR 兜底。
 *
 * ## 为什么先做这层而不引依赖
 *
 * OCR 引擎的选型（ML Kit bundled / PP-OCR + ONNX Runtime / Tesseract）还等产品拍板
 * （见 `docs/proposals/OCR_DEPENDENCY_SELECTION.md`）。但**触发条件**与选型无关：
 * 无论最终用哪个引擎，"什么时候调用它"都必须先定清楚。
 *
 * 先把它做成纯函数，等于把决策留给"引擎实现"，而把风险（什么时候跑、跑不跑）先钉住。
 *
 * ## 为什么必须严格
 *
 * 2026-11-12 刚把工具时延从 30 秒修到 ~80ms（结构化并发里的 timer 陪跑，见
 * `P0_TOOL_30S_STALL_2026-11-12.md`）。若每次读屏都多跑一次 OCR 推理（通常几十到上百毫秒），
 * 那个改进会被立刻吃掉。所以 OCR 只允许在**无障碍树确实给不出文字**时触发。
 */
internal object AgentOcrFallbackPolicy {

    /**
     * 决定这次读屏是否需要 OCR 兜底。
     *
     * @param treeText 无障碍树解析出的文本（`null` 表示读屏失败，不是"读到空"）
     * @param treeFailed 读屏本身失败（拒绝/无引擎）
     * @return true 时才调用 OCR 引擎
     *
     * 规则：
     * - **树文本非空白 → 不兜底**。哪怕只有一行字，那也是可信的结构化文本，比 OCR 更准，
     *   而且更快；多跑一次推理只有坏处。
     * - **树失败 → 兜底**。这最典型：WebView / Canvas / 自绘界面根本没有 text 节点。
     * - 树文本为空串/纯空白 → 兜底（同"失败"，它等价于"没拿到文字"）。
     *
     * 注意与服务未启用的区别：`ServiceDisabled` 是**能力缺失**，不是"读不到文字"，
     * 那种情况下 OCR 也拿不到截图（截图同属该服务），所以由调用方在更早的分支直接返回，
     * 不进本函数。
     */
    fun shouldFallBack(treeText: String?, treeFailed: Boolean): Boolean {
        // 树给出了任何非空白文本：它是结构化结果，优先保留。
        if (!treeText.isNullOrBlank()) return false
        // 走到这里意味着"没有任何可用文字"：读屏失败、读到空串、或读到纯空白。
        // `treeFailed` 只影响事后如何解释失败原因，不影响是否兜底。
        return true
    }
}
