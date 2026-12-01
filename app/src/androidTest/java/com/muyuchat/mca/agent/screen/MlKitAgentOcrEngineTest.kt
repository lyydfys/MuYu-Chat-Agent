package com.muyuchat.mca.agent.screen

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OCR 兜底的真机验证（跑在设备上，不是 JVM）。
 *
 * ## 为什么要 instrumentation 测试而不是只靠读屏链路
 *
 * 读屏链路的 OCR 只在「无障碍树读不到文字」时触发，用真实应用复现这个条件很不稳定
 * （哪个画布应用、什么字号、系统是否给了 contentDescription 都会影响）。
 * 而真正要证明的是**引擎本身能认出截图里的中文** —— 那就可以直接构造一张带中文的位图喂给它。
 *
 * 这比「打开某个人工界面肉眼看一眼」更可重复：同一张图、同一段断言，谁跑都一样。
 */
@RunWith(AndroidJUnit4::class)
class MlKitAgentOcrEngineTest {

    @Test
    fun recognizesChineseTextFromABitmap() {
        val expected = listOf("设置", "网络")
        val bytes = renderPng(listOf("设置", "网络 与互联网", "已连接 WLAN"))

        val lines = runBlocking { MlKitAgentOcrEngine().recognize(bytes) }
        val joined = lines.joinToString("\n")

        assertTrue("识别结果不应为空（空结果说明模型没加载或推理失败）：$joined", lines.isNotEmpty())
        assertTrue("应至少认出一个中文词，实际：$joined", expected.any { joined.contains(it) })
    }

    @Test
    fun anUnrelatedBitmapYieldsNoChineseText() {
        // 空白图不应该被"认出"任何字：这条防止「引擎返回固定文本」这类假通过。
        val blank = ByteArrayOutputStream().also { out ->
            Bitmap.createBitmap(600, 300, Bitmap.Config.ARGB_8888).let { bitmap ->
                Canvas(bitmap).drawColor(Color.WHITE)
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                bitmap.recycle()
            }
        }.toByteArray()

        assertEquals(emptyList<String>(), runBlocking { MlKitAgentOcrEngine().recognize(blank) })
    }

    private fun renderPng(lines: List<String>): ByteArray {
        val width = 900
        val height = 140 * lines.size + 80
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 72f
            typeface = Typeface.DEFAULT
        }
        lines.forEachIndexed { index, line ->
            canvas.drawText(line, 48f, 120f + index * 140f, paint)
        }
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }
}
