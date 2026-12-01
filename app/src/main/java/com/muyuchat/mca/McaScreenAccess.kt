package com.muyuchat.mca

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.muyuchat.core.dsh.a11y.android.DshA11yService

/**
 * 「屏幕控制」能力的状态与入口。
 *
 * ## 为什么需要它
 *
 * `device.screen` / 点击 / 滑动都走无障碍服务。服务没开时，Agent 只能**用文字**告诉用户
 * "请到系统设置里开启"，而用户接下来要自己找：设置 → 无障碍 → 已下载的应用 → MCA → 开启。
 * 真机实测这条路很容易走丢（尤其在 MIUI 上，无障碍藏在二级菜单）。
 *
 * 所以这里提供两个能力：
 * - [isEnabled]：判断本应用的无障碍服务是否已被系统启用；
 * - [openSettings]：直接跳到系统无障碍设置页。
 *
 * ## 为什么用 `Settings.Secure` 而不是 Service 连接状态
 *
 * 连接状态（`AccessibilityManager` 里是否 bound）有一个延迟窗口：用户刚开启时服务可能还没
 * 绑定完成。而用户真正关心的是"我开了没有"，那正是 `ENABLED_ACCESSIBILITY_SERVICES` 记录的
 * 事实。用连接状态判断会把"刚开启"误报成"未开启"。
 */
internal object McaScreenAccess {

    /**
     * 本应用无障碍服务的组件名（形如 `com.muyuchat.mca/com.muyuchat.core...DshA11yService`）。
     *
     * 由 [DshA11yService] 反推而不是写死包名：applicationId 带 flavor 后缀时，
     * 手写字符串会立刻对不上，而这类错误只会表现为"永远显示未开启"。
     */
    private fun componentName(context: Context): String =
        ComponentName(context, DshA11yService::class.java).flattenToString()

    /** 系统当前是否已启用本应用的无障碍服务。 */
    fun isEnabled(context: Context): Boolean {
        val enabled = runCatching {
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        }.getOrNull()
        return isListedIn(enabled, componentName(context))
    }

    /**
     * 纯判断：`ENABLED_ACCESSIBILITY_SERVICES` 的原始值里是否列出 [target] 组件。
     *
     * ## 为什么单独抽出来
     *
     * `Settings.Secure` 的原始值是一串**冒号分隔的扁平组件名**，而且系统与各厂商 ROM 在
     * 大小写、空白、条目顺序上并不统一。这段解析是本能力里最容易被一个边界情况弄错的地方，
     * 而它夹在 `Settings.Secure.getString` 后面就没法做纯 JVM 测试（真机上本轮拿不到
     * 仪器化测试的运行条件，见文档）。
     *
     * 抽成纯函数后可以用 `app/src/test` 直接钉住：空值、空串、前后空白、大小写、
     * 子串误命中（`...DshA11yService2` 不能被当成 `...DshA11yService`）。
     */
    internal fun isListedIn(enabledServices: String?, target: String): Boolean {
        if (enabledServices.isNullOrEmpty() || target.isEmpty()) return false
        return enabledServices
            .split(':')
            // 必须是**整条相等**，不是包含：组件名变长（如末尾多一位）不能被认成同一个。
            .any { entry -> entry.trim().equals(target, ignoreCase = true) }
    }

    /**
     * 打开系统无障碍设置页。
     *
     * 用 `FLAG_ACTIVITY_NEW_TASK` 是因为这里可能拿到的是 applicationContext；
     * 目标 Activity 不存在的极端情况（个别定制 ROM 删了该页）只记为失败，不抛给界面。
     */
    fun openSettings(context: Context): Boolean = runCatching {
        context.startActivity(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    }.getOrDefault(false)
}
