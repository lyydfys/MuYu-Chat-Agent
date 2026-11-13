package com.muyuchat.core.dsh.a11y.policy

/**
 * How much confirmation a device operation needs.
 *
 * The grading decides how many steps a call takes, NEVER whether it is allowed: the project invariant forbids refusing an
 * operation because of a device model, a chipset or a package name, so even [HighImpact] means "confirm first", not "denied".
 */
enum class DeviceRiskLevel {
    /** Observation only: reading status, dumping the tree, taking a screenshot. */
    ReadOnly,

    /** Acts on what the user can already see: tap, type, swipe, scroll, back. Recorded, not confirmed. */
    SideEffect,

    /** Touches settings, payment or system surfaces, or types destructive/payment semantics. Confirmed via the official UI. */
    HighImpact
}

/**
 * Grades a device operation by tool id and arguments.
 *
 * Pure and dependency-free on purpose: the grading is the part that must be unit-testable on the JVM, while the approval hand-off
 * belongs to the capability path that owns the official permission service.
 */
object DeviceOperationRisk {

    /** Tools that only observe. Anything not listed is treated as at least [DeviceRiskLevel.SideEffect]. */
    private val READ_ONLY_TOOLS: Set<String> = setOf(
        "android_a11y_status",
        "android_screen",
        "android_dump",
        "android_screenshot",
        "android_usage",
        "android_touch_status",
        "android_vscreen_status"
    )

    /** Packages whose contents are settings, payment, or system administration. */
    private val SENSITIVE_PACKAGE_MARKERS: List<String> = listOf(
        "settings",
        "security",
        "permission",
        "packageinstaller",
        "payment",
        "wallet",
        "bank",
        "pay"
    )

    /** Text that, when typed, changes state the user cannot see afterwards. Lower-case, matched as substrings. */
    private val DESTRUCTIVE_INPUT_MARKERS: List<String> = listOf(
        "删除", "卸载", "清空", "格式化", "支付", "转账", "付款", "授权",
        "delete", "uninstall", "erase", "format", "pay", "transfer"
    )

    /**
     * @param toolId the model-facing tool id, e.g. `android_tap`
     * @param packageName the package the operation targets, when the caller knows it
     * @param text the text being typed, for `android_type`
     */
    fun grade(toolId: String, packageName: String? = null, text: String? = null): DeviceRiskLevel {
        if (toolId in READ_ONLY_TOOLS) return DeviceRiskLevel.ReadOnly

        val target = packageName?.trim()?.lowercase().orEmpty()
        if (target.isNotEmpty() && SENSITIVE_PACKAGE_MARKERS.any { target.contains(it) }) {
            return DeviceRiskLevel.HighImpact
        }

        val typed = text?.trim()?.lowercase().orEmpty()
        if (typed.isNotEmpty() && DESTRUCTIVE_INPUT_MARKERS.any { typed.contains(it) }) {
            return DeviceRiskLevel.HighImpact
        }

        return DeviceRiskLevel.SideEffect
    }

    /** True when the call must be confirmed through the official approval UI before it runs. */
    fun requiresApproval(level: DeviceRiskLevel): Boolean = level == DeviceRiskLevel.HighImpact

    /**
     * Applies the user's per-app allow rule on top of the grading.
     *
     * A rule SKIPS the confirmation step for one package; it never upgrades a call to allowed-by-default for a different package,
     * and it never turns a grading into a refusal. That keeps the invariant intact: grading and rules only decide how many steps a
     * call takes.
     *
     * @param allowRulePackages packages the user allowed for this session
     */
    fun effectiveLevel(
        level: DeviceRiskLevel,
        packageName: String?,
        allowRulePackages: Set<String> = emptySet()
    ): DeviceRiskLevel {
        if (level != DeviceRiskLevel.HighImpact) return level
        val target = packageName?.trim()?.lowercase().orEmpty()
        if (target.isEmpty()) return level
        return if (allowRulePackages.any { it.trim().lowercase() == target }) DeviceRiskLevel.SideEffect else level
    }
}
