package com.muyuchat.mca.agent.screen

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * OCR 兜底引擎：可单测的部分 + 生产接线契约。
 *
 * ML Kit 的识别本身是 Android/原生依赖，进不了 JVM 单测（真机验证在 FINAL_DELIVERY 的 BW 节）。
 * 这里覆盖两件能确定的事：
 *
 * 1. 「块 → 行」的压平规则（顺序、去空白）；
 * 2. 生产装配真的注入了引擎 —— 否则接口写好了、`None` 还在跑，等于没接。
 */
class AgentOcrEngineTest {

    @Test
    fun `blocks flatten into reading order and drop blank lines`() {
        val blocks = listOf(
            listOf("设置", "网络与互联网"),
            listOf("   ", ""),
            listOf("WLAN", " 已连接 ")
        )

        assertEquals(
            listOf("设置", "网络与互联网", "WLAN", "已连接"),
            flattenOcrBlocks(blocks)
        )
    }

    @Test
    fun `no blocks means no lines`() {
        assertEquals(emptyList<String>(), flattenOcrBlocks(emptyList()))
    }

    @Test
    fun `an empty screenshot short-circuits before touching android graphics`() = runBlocking {
        // 读屏路径拿到的字节可能为空（截图失败但没抛异常）。引擎必须在**碰 BitmapFactory 之前**
        // 就返回空列表：那样这条路径在纯 JVM 单测里也能跑，真机上也不会为一张空图启动推理。
        assertEquals(emptyList<String>(), MlKitAgentOcrEngine().recognize(ByteArray(0)))
    }

    @Test
    fun `the shipped default stays disabled`() {
        // `None` 必须继续声明自己不可用：调用方据此区分「没装引擎」与「装了但没认到字」。
        assertEquals(false, AgentOcrEngine.None.available)
    }

    @Test
    fun `production wiring injects a real engine`() {
        val assembly = listOf(
            File("src/main/java/com/muyuchat/mca/composition/AgentHostAssembly.kt"),
            File("app/src/main/java/com/muyuchat/mca/composition/AgentHostAssembly.kt")
        ).firstOrNull { it.isFile }

        assertTrue("找不到 AgentHostAssembly.kt", assembly != null)
        val source = assembly!!.readText()

        assertTrue(
            "组合根必须给 deviceScreenPort 注入非 None 的 OCR 引擎，否则兜底路径永远不会触发",
            source.contains("ocrEngine = com.muyuchat.mca.agent.screen.MlKitAgentOcrEngine()")
        )
    }

    @Test
    fun `the bundled chinese model is the declared dependency`() {
        val catalog = listOf(
            File("../gradle/libs.versions.toml"),
            File("gradle/libs.versions.toml")
        ).firstOrNull { it.isFile }

        assertTrue("找不到 libs.versions.toml", catalog != null)
        val source = catalog!!.readText()

        assertTrue(
            "必须用 bundled 的中文模型：latin 读不出汉字，Play Services 变体首次使用要联网下载",
            source.contains("com.google.mlkit:text-recognition-chinese")
        )
    }
}
