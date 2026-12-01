package com.muyuchat.mca

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 启动恢复卡片的按钮布局契约。
 *
 * ## 这条来自真机
 *
 * 用 `wm size 1440x3200; wm density 560`（≈411dp 宽）复现窄屏后，启动恢复卡片上的三个文字按钮
 * 「暂缓模型扫描，继续启动 / 重新启动 / 复制诊断信息」放不下一行，`Row` 把最后一个挤成了
 * **每行一个字**的竖条 —— 文字仍然能读，但完全点不准。
 *
 * 换成 `FlowRow` 后放不下就换行。这类问题在宽屏（800dp）上永远看不到，所以用源码契约把它钉住：
 * 谁把它改回 `Row` 都会红。
 */
class AppStartupScreenLayoutContractTest {

    @Test
    fun `the startup notice wraps its actions instead of squeezing them`() {
        val source = File(projectRoot(), STARTUP_SCREEN).readText(Charsets.UTF_8)
        val noticeCard = functionBody(source, "private fun NoticeCard(")

        assertTrue(
            "NoticeCard 的动作区必须能换行（窄屏 411dp 会把第三个按钮挤成竖排单字）",
            noticeCard.contains("FlowRow(")
        )
        assertTrue(
            "换行仍然要按行尾对齐，否则窄屏上按钮会跑到左边",
            noticeCard.contains("horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)")
        )
    }

    private fun functionBody(source: String, signature: String): String {
        val start = source.indexOf(signature)
        require(start >= 0) { "Missing source signature: $signature" }
        val openingBrace = source.indexOf('{', start)
        require(openingBrace >= 0) { "Missing function body: $signature" }
        var depth = 0
        for (index in openingBrace until source.length) {
            when (source[index]) {
                '{' -> depth += 1
                '}' -> {
                    depth -= 1
                    if (depth == 0) return source.substring(start, index + 1)
                }
            }
        }
        error("Unterminated function body: $signature")
    }

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        repeat(8) {
            val root = directory ?: return@repeat
            if (File(root, "app/src/main/java/com/muyuchat/mca").isDirectory) return root
            directory = root.parentFile
        }
        error("Repository root not found from ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val STARTUP_SCREEN = "app/src/main/java/com/muyuchat/mca/AppStartupScreen.kt"
    }
}
