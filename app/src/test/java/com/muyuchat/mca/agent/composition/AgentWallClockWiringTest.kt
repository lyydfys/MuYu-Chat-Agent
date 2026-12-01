package com.muyuchat.mca.agent.composition

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 生产装配**必须**注入真实墙钟，并安装可疑值报告器。
 *
 * ## 为什么这条测试必须存在
 *
 * `AgentRunOwner.wallClockMillis` 的默认实现是 `{ clock.nowMillis() }`（**单调钟**）——
 * 保留这个默认是为了不改动既有测试夹具的断言。代价是：**一旦生产装配漏注入，
 * 行为会静默降级**，而所有单元测试仍然全绿（因为夹具本来就喂单调钟）。
 *
 * 2026-11-12 与 2026-11-13 两次在真机数据里看到同一个后果：
 * `agent_runs.createdAt = 899181375`（开机毫秒）与 `updatedAt = 1794518401840`（墙钟）
 * 相差约 57 年，界面把「活跃时长」显示成 `498227小时33分20秒`。
 * 两次都是靠**读真机数据库倒推**发现的，没有一次被测试拦住。
 *
 * 所以这条测试把"装配必须正确"钉成 CI 事实，而不是靠人去记得。
 *
 * ## 为什么用源码断言而不是运行期
 *
 * 装配点是一个巨大的构造调用（`AgentRunOwner(...)`），在 JVM 测试里把它跑起来需要
 * 伪造整个数据层与 Android 上下文。而这里要钉的是**"这一行必须这么写"**这个静态事实，
 * 直接读源码既精确又不会因为依赖变化而变脆。
 */
class AgentWallClockWiringTest {

    private fun assembly(): String = File(
        projectRoot(),
        "app/src/main/java/com/muyuchat/mca/agent/composition/AgentRuntimeAssembly.kt"
    ).readText(Charsets.UTF_8)

    @Test
    fun `the wall clock source is a real wall clock, not the monotonic clock`() {
        val source = assembly()
        // 断言"用系统墙钟"，而不是锁定某种具体写法：
        // R194 曾把 `= System::currentTimeMillis` 这个**函数引用写法**写死，
        // 于是 R219 把探针包进 lambda 时这条测试就误报了 ——
        // 这正是"锁定实现形状而非语义"的教训。
        assertTrue(
            "the assembly must source the wall clock from System.currentTimeMillis",
            source.contains("System.currentTimeMillis()")
        )
        // 防回归：绝不能把墙钟定义成 owner 的单调钟（那正是 R97 之前的缺陷形态）。
        assertFalse(
            "the wall clock must not be derived from AgentMonotonicClock",
            source.contains("private val wallClock: () -> Long = { clock.nowMillis() }")
        )
    }

    @Test
    fun `the owner is constructed with that wall clock injected`() {
        val source = assembly()
        assertTrue(
            "AgentRunOwner must receive the injected wall clock",
            source.contains("wallClockMillis = wallClock,")
        )
    }

    @Test
    fun `a suspicious wall clock is reported to logcat`() {
        val source = assembly()
        assertTrue(
            "the sanity sink must be installed in production",
            source.contains("AgentWallClockSanity.installSink")
        )
        assertTrue(
            "the report must reach logcat so a leak is observable on device",
            source.contains("Log.w(\"MCA-CLOCK\"")
        )
    }

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found from ${System.getProperty("user.dir")}")
    }

    @Test
    fun `the probe is on the injected path, not on the owner default`() {
        // R191-R219 的真实缺陷：`AgentWallClockSanity.check` 曾挂在
        // `AgentRunOwner.wallClockMillis` 的**默认实现**里；但生产显式注入了
        // `wallClockMillis = wallClock`，默认实现从不执行，于是守卫一次都没跑过
        // （真机 `MCA-CLOCK` 始终零输出，探针加了也没用）。
        //
        // 这条断言钉住"检查必须在生产必经的那个函数里"。
        val source = assembly()
        assertTrue(
            "the injected wall clock must run the sanity check",
            source.contains("AgentWallClockSanity.check(value)")
        )
        assertTrue(
            "the sink must be installed so the check has an output",
            source.contains("AgentWallClockSanity.installSink")
        )
        // 防回归：不得把探针只留在 owner 的默认实现里（那里生产走不到）。
        val owner = File(
            projectRoot(),
            "core/agent-runtime/src/main/java/com/muyuchat/core/agent/runtime/run/AgentRunOwner.kt"
        ).readText(Charsets.UTF_8)
        // 默认实现里保留 check 是兼容性选择（测试夹具会走），这没问题；
        // 但**只**靠它不行——所以上面两条断言才是关键。
        assertTrue(
            "the owner default still guards fixture paths",
            owner.contains("AgentWallClockSanity.check(value)")
        )
    }
}
