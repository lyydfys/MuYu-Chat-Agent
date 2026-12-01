package com.muyuchat.core.agent.runtime.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 资源键推导的口径。
 *
 * 两条立场：
 * 1. **屏幕键一律通配** —— 物理屏只有一块，按包名分键会让两条调用"并行"去点同一块屏；
 * 2. **拿不准就不锁** —— 不在名单里的工具返回 null，错误的键比没有键更糟。
 */
class AgentDeviceResourceKeyResolverTest {

    /** app 层真实的屏幕工具键（AgentScreenTool.TOOL_KEY）；测试里用字面量避免跨模块依赖。 */
    private val SCREEN_TOOL = "device.screen"

    /**
     * 显式给出屏幕工具键。
     *
     * 不用 `AgentDeviceResourceKeyResolver.DEFAULT`：那个默认值是**空集合**（运行时不该知道
     * app 的工具名，见该类 KDoc），所以用它会让这条测试恒等于"什么都没锁"。
     */
    private val resolver = AgentDeviceResourceKeyResolver(setOf(SCREEN_TOOL))

    @Test
    fun `a screen action keys on the whole physical screen, not on the app`() {
        val key = resolver.resolve(
            toolKey = SCREEN_TOOL,
            normalizedArgumentsJson = """{"action":"launch","text":"com.tencent.mobileqq"}"""
        )
        assertEquals("screen", key?.kind)
        assertEquals("*", key?.target)
    }

    @Test
    fun `an app label does not narrow the key either`() {
        val key = resolver.resolve(
            toolKey = SCREEN_TOOL,
            normalizedArgumentsJson = """{"action":"launch","text":"QQ"}"""
        )
        assertEquals("*", key?.target)
    }

    @Test
    fun `two different apps still contend the same screen`() {
        // 这条是这轮改动的核心：以前按包名建键，两个 App 的调用互不冲突 —— 但它们打的是同一块屏。
        val first = resolver.resolve(SCREEN_TOOL, """{"action":"launch","text":"com.tencent.mobileqq"}""")
        val second = resolver.resolve(SCREEN_TOOL, """{"action":"launch","text":"com.android.settings"}""")
        assertEquals(first, second)
        assertTrue(AgentAdmissionPlanner(maxConcurrentRuns = 2).conflicts(first!!, second!!))
    }

    @Test
    fun `a target-less screen action keys on the whole screen`() {
        val key = resolver.resolve(SCREEN_TOOL, """{"action":"read"}""")
        assertEquals("screen", key?.kind)
        assertEquals("*", key?.target)
    }

    @Test
    fun `malformed json still yields the whole-screen key instead of throwing`() {
        // 参数已在冻结时校验过；这里定位到的是"解析失败也不能让执行路径抛异常"。
        assertEquals("*", resolver.resolve(SCREEN_TOOL, "not json at all")?.target)
    }

    @Test
    fun `other tools are not locked by this resolver`() {
        // 文件/终端/浏览器的互斥粒度要按各自 normalizer 单独设计；这里臆断一个键会造成假死。
        assertNull(resolver.resolve("workspace.read_text", """{"path":"a.md"}"""))
        assertNull(resolver.resolve("terminal.exec", """{"argv":"ls"}"""))
        assertNull(resolver.resolve("browser", """{"action":"open","url":"https://a.b"}"""))
    }

    @Test
    fun `the hidden virtual screen is not locked here`() {
        // 每个会话一块独立显示，不争物理屏；锁它只会挡住本来安全的并发。
        assertNull(resolver.resolve("device.virtual_screen", """{"action":"open","pkg":"com.a"}"""))
    }
}
