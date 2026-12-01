package com.muyuchat.mca.agent.screen

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OCR 兜底的触发口径。
 *
 * ## 为什么这条口径必须严格
 *
 * 2026-11-12 刚把工具时延从 30 秒修到 ~80ms（结构化并发里的 timer 陪跑）。OCR 推理通常是
 * 几十到上百毫秒；若每次读屏都跑一遍，那个改进会被立刻吃掉。所以只允许在**无障碍树确实
 * 给不出文字**时触发。
 *
 * 这里把口径钉成纯函数：引擎选型（ML Kit / PP-OCR / Tesseract）尚未拍板，但"什么时候调用"
 * 与选型无关，可以先定死。
 */
class AgentOcrFallbackPolicyTest {

    @Test
    fun `any usable tree text suppresses the fallback`() {
        // 哪怕只有一行字，那也是结构化结果：比 OCR 更准，而且更快。
        assertFalse(AgentOcrFallbackPolicy.shouldFallBack("设置\n关于手机", treeFailed = false))
        assertFalse(AgentOcrFallbackPolicy.shouldFallBack("x", treeFailed = true))
    }

    @Test
    fun `a failed tree read falls back`() {
        // WebView / Canvas / 自绘界面：树里没有 text 节点，这是 OCR 唯一的用武之地。
        assertTrue(AgentOcrFallbackPolicy.shouldFallBack(null, treeFailed = true))
    }

    @Test
    fun `empty or whitespace-only tree text falls back`() {
        // "读到空"与"读不到"在用户眼里是同一件事：都没有文字。
        assertTrue(AgentOcrFallbackPolicy.shouldFallBack("", treeFailed = false))
        assertTrue(AgentOcrFallbackPolicy.shouldFallBack("   \n ", treeFailed = false))
    }

    @Test
    fun `no engine means the port behaves exactly as before`() {
        // 默认引擎是 None：available = false，调用方永远不会为它多做一次截图与推理。
        assertFalse("the shipped default must stay disabled", AgentOcrEngine.None.available)
    }
}
