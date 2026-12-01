package com.muyuchat.mca

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「无障碍服务是否已启用」的解析口径。
 *
 * ## 为什么这些边界值得单独测
 *
 * 真机上 `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` 是**一串冒号分隔的扁平组件名**，
 * 各厂商 ROM 在大小写、空白、顺序上并不统一。这段解析错一次的后果很隐蔽：
 * Agent 配置页会一直显示"未开启"，用户以为没开、其实开着 —— 或者反过来，
 * 显示"已开启"却拿不到屏幕能力。
 *
 * 本轮（R318）仪器化测试因 MIUI 的安装限制跑不了（见交付文档），
 * 所以这里把能抽成纯函数的部分全部钉在 JVM 测试里。
 */
class McaScreenAccessTest {

    private val target = "com.muyuchat.mca/com.muyuchat.core.dsh.a11y.android.DshA11yService"

    @Test
    fun `the exact component is recognised`() {
        assertTrue(McaScreenAccess.isListedIn(target, target))
    }

    @Test
    fun `a colon separated list is searched entry by entry`() {
        val list = "com.android.talkback/.Service:$target:com.other/.Service"
        assertTrue(McaScreenAccess.isListedIn(list, target))
    }

    @Test
    fun `comparison ignores case because OEMs do not agree on it`() {
        assertTrue(McaScreenAccess.isListedIn(target.uppercase(), target))
    }

    @Test
    fun `surrounding whitespace in an entry does not defeat the match`() {
        assertTrue(McaScreenAccess.isListedIn("  $target  ", target))
    }

    @Test
    fun `a longer component name is not the same component`() {
        // 子串匹配会把这个误判成"已启用"，而它其实是另一个（不存在的）服务。
        assertFalse(McaScreenAccess.isListedIn(target + "2", target))
    }

    @Test
    fun `null and empty values mean disabled`() {
        assertFalse(McaScreenAccess.isListedIn(null, target))
        assertFalse(McaScreenAccess.isListedIn("", target))
    }

    @Test
    fun `a different app's accessibility service is not ours`() {
        assertFalse(
            McaScreenAccess.isListedIn(
                "com.other.app/com.other.app.Service",
                target
            )
        )
    }

    @Test
    fun `an empty target never matches`() {
        assertFalse(McaScreenAccess.isListedIn(target, ""))
    }
}
