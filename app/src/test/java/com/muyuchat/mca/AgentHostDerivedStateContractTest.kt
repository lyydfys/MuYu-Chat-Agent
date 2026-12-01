package com.muyuchat.mca

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pins host-side history parsing outside the hot recomposition and AgentScreen call site. */
class AgentHostDerivedStateContractTest {
    @Test
    fun `agent history formatting is cached by source list and locale`() {
        val source = sourceFile()
        // 缓存键必须包含「源列表 + locale」。i18n 之后键里还多了本地化后的时间列标题，
        // 那是更强的失效条件（文案变则缓存失效），所以这里只要求包含关系，不要求键列表到此为止。
        assertTrue(
            "benchmark history must be cached by source list and locale",
            rememberKeysContain(source, "state.benchmarkHistory", "timestampLocale")
        )
        assertTrue(
            "agent log history must be cached by source list and locale",
            rememberKeysContain(source, "state.agentLogs", "timestampLocale")
        )
        assertTrue(source.contains("remember(state.benchmark) {"))
        assertTrue(source.contains("benchmarkHistory = agentBenchmarkHistory"))
        assertTrue(source.contains("agentDecisionHistory = agentDecisionHistory"))
    }

    @Test
    fun `agent screen construction no longer parses json inline`() {
        val source = sourceFile()
        val callStart = source.indexOf("AgentScreen(")
        val callEnd = source.indexOf("onScan = viewModel::scanAgent", callStart)
        assertTrue(callStart >= 0 && callEnd > callStart)
        assertTrue(source.substring(callStart, callEnd).contains("state = AgentUiState("))
        val call = source.substring(callStart, callEnd)
        assertFalse(call.contains("JSONObject("))
        assertFalse(call.contains("SimpleDateFormat("))
    }


    /**
     * 该 `remember(...)` 的键列表是否同时包含 [required] 里的每一项。
     *
     * 只认「包含」，不认「恰好等于」：缓存键加上更多依赖是更强的失效条件，
     * 用逐字相等去钉会把它误判成回归。
     */
    private fun rememberKeysContain(source: String, vararg required: String): Boolean =
        Regex("remember\\s*\\(([^)]*)\\)")
            .findAll(source)
            .any { match ->
                val keys = match.groupValues[1]
                required.all { keys.contains(it) }
            }

    private fun sourceFile(): String = File(projectRoot(), SOURCE_PATH).readText()

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("Unable to locate the project root from ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val SOURCE_PATH = "app/src/main/java/com/muyuchat/mca/MainActivity.kt"
    }
}
