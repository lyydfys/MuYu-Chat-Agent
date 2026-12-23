package com.muyuchat.feature.settings.search

import androidx.annotation.StringRes
import com.muyuchat.feature.settings.R
import com.muyuchat.feature.settings.SettingsSection

// i18n note: this file is a pure data table with no composition scope, so it cannot call
// `stringResource` itself. Every row below therefore stores `title = ""` plus a `titleRes`, and the
// visible text lives in `res/values/strings_sett_settings_search_entries.xml` with an English mirror
// in `values-en` (same names). Composition resolves the id: `SettingsSearchPage` reads
// `entry.titleRes?.let(context::getString)`, and `SettingsSearchEntry.resolvedTitle` is the shared
// helper for the same job. `SettingsReveal` resolves it the same way for its "located" banner.
//
// The 18 names follow the entry's `spotId`, so a row can be found from either side of the boundary.
//
// Two things here are deliberately not resources, and neither of them is copy:
// - the keyword lists are match data rather than copy: every list carries Chinese synonyms next to
//   English terms so a query in either language finds the row. Routing them through `values-en`
//   would make a Chinese query stop matching under an English UI.
// - the result-group headings are the closed [SettingsSearchGroupKind] enum. A heading is a
//   `@StringRes` pointing at the resource the owning page already draws, so the visible text is
//   translated once in `values-en` and resolved at the UI edge. Nothing compares two headings: the
//   grouping key, the list key and the matcher input are the enum constant.

/**
 * The closed set of result-group headings: one per settings page a search hit can land on.
 *
 * This replaces the five Chinese `String` constants that used to be *both* the printed heading and
 * the `GROUP` match field. That made rendered copy the identity of its own group: an English result
 * list still printed Chinese, and grouping, the LazyColumn key and the matcher all read text the
 * user can see. The enum is now that identity - a compile-time closed set, so a heading can neither
 * be invented nor drift - and the copy is looked up only where it is rendered.
 *
 * [wireName] is the stable ASCII form used for the list key, so a locale change renames the heading
 * without rekeying the row. [headingRes] is the resource the owning page already renders as its own
 * heading (the dashboard's "配置中心" row, the runtime page title, ...), which is why no result group
 * can name a page heading the user never sees; `values-en` translates each one already.
 *
 * [matchTerms] is match data, not copy. Search is a substring match against what the user types, so
 * the terms are the readings a user may type - the Chinese heading, both before and after the About
 * heading was aligned with its section title - in a fixed table that does not change with the UI
 * language. They are never rendered.
 */
internal enum class SettingsSearchGroupKind(
    val wireName: String,
    @StringRes val headingRes: Int,
    val matchTerms: List<String>
) {
    /** The dashboard cards. Matches the "配置中心" heading the hub renders above its grid. */
    HUB("hub", R.string.settings_screens_hub_sections_title, listOf("配置中心")),

    /** Page heading rendered by `RuntimeScreen` (`SettingsRuntimeScreen.kt:100`). */
    RUNTIME("runtime", R.string.settings_runtime_screen_title, listOf("运行状态")),

    /** Page heading rendered by `LogsApiScreen` (`SettingsLogsPrivacyScreens.kt:94`). */
    LOGS("logs", R.string.settings_logs_privacy_screens_logs_api_title, listOf("日志/诊断")),

    /** Page heading rendered by `PrivacyDataScreen` (`SettingsLogsPrivacyScreens.kt:350`). */
    PRIVACY("privacy", R.string.settings_logs_privacy_screens_privacy_title, listOf("隐私与数据")),

    /** Page heading rendered by `SettingsDeviceScreen` (`SettingsDeviceScreen.kt:64`). */
    DEVICE("device", R.string.settings_device_screen_title, listOf("设备与外设")),

    /** Page heading rendered by `SearchSettingsScreen` (`SettingsSearchScreen.kt:161`). */
    SEARCH("search", R.string.settings_search_screen_title, listOf("联网检索")),

    /**
     * Heading of the appearance page. `McaAppearanceSection` draws it itself
     * (`McaAppearanceSection.kt:68`), and the detail header repeats it as
     * `SettingsSection.APPEARANCE.title`.
     */
    APPEARANCE("appearance", R.string.settings_section_appearance_title, listOf("外观")),

    /** Page heading rendered by `ExperimentsScreen` (`SettingsLogsPrivacyScreens.kt:629`). */
    EXPERIMENTS("experiments", R.string.settings_logs_privacy_screens_experiments_title, listOf("实验功能")),

    /**
     * Heading of the about page. There is no heading literal inside `SettingsAboutScreen.kt`: the
     * detail header renders `SettingsSection.ABOUT.title`, so the group heading is that resource.
     * Both the retired short reading ("关于") and the rendered one are accepted as match terms.
     */
    ABOUT(
        "about",
        R.string.settings_section_about_title,
        listOf("关于", "更新与关于")
    )
}

/**
 * The single source of truth for settings search: one row per jumpable spot on the settings surface.
 *
 * **Coverage rule.** The dashboard in `SettingsScreens.kt` renders exactly one clickable card per
 * [SettingsSection] (`SettingsSectionGrid` -> `SettingsSection.entries`), and each card opens a
 * section page whose real rows live in the sibling `Settings*Screen.kt` files. Level one of this
 * table is one entry per dashboard card, derived from [SettingsSection.entries], so the card list
 * and the index cannot drift. The rest are the concrete rows those pages render. Every entry below
 * names a row that exists in the source at the cited line - nothing here is invented, and a row
 * that gets deleted from the UI must lose its entry here. The visible title is not spelled here:
 * a hub entry reuses the section's own id, and a row entry points at
 * `strings_sett_settings_search_entries.xml`, so the copy has one declaration per language.
 *
 * **Hub cards are derived, never listed by hand.** [settingsHubEntries] maps the real enum through
 * [hubEntry], so a new section automatically gets its `hub.<wireName>` entry, and [hubSearchKeywords]
 * is an exhaustive `when` that fails to compile until the new value has search vocabulary. That is
 * the whole point of deleting the mirrored enum that used to live in this package: a mirrored list
 * silently stayed at six entries when `APPEARANCE` was added.
 *
 * **Split across two files, never inside one section.** A section's rows all live in one file:
 * `RUNTIME`, `LOGS` and `PRIVACY` here, `SEARCH`, `APPEARANCE`, `EXPERIMENTS` and `ABOUT` in
 * [settingsSectionPageEntries]. The split is a pure-data line-budget split (see
 * `docs/architecture/MCA_PROJECT_HARD_LOCK.md` section 8), not a responsibility split; callers only
 * ever read [SettingsSearchEntries].
 *
 * Adding a row that does not exist on screen would make search jump to a row with no anchor, so
 * only add an entry together with the rendered row.
 */
internal val SettingsSearchEntries: List<SettingsSearchEntry> = buildList {
    addAll(settingsHubEntries())
    addAll(settingsRuntimeLogsPrivacyEntries())
    addAll(settingsSectionPageEntries())
}

/**
 * One entry per dashboard card, in dashboard order: `hub.runtime`, `hub.logs`, ... .
 *
 * The title and the section come from the enum, so a renamed label or a dropped section cannot leave
 * a stale card in the index. Only the search vocabulary is local, because the enum must not carry
 * search concerns into the UI file.
 *
 * A function rather than a `val` so [SettingsSearchEntries] can be documented above the table
 * without depending on top-level initialisation order (a forward reference in an initialiser does
 * not compile).
 */
private fun settingsHubEntries(): List<SettingsSearchEntry> =
    SettingsSection.entries.map { it.hubEntry() }

private fun SettingsSection.hubEntry(): SettingsSearchEntry = SettingsSearchEntry(
    spotId = "hub.$wireName",
    section = this,
    // The card title is the section's own resource, not a copy of it: `titleRes` keeps one
    // declaration, and an empty literal here makes a second copy impossible to introduce.
    title = "",
    titleRes = title,
    keywords = hubSearchKeywords(),
    group = SettingsSearchGroupKind.HUB
)

/**
 * Search vocabulary of one dashboard card: English terms, Chinese synonyms and the pre-rename names
 * that other screens still print.
 *
 * Match data, not copy. The user types the query, so a term has to match whichever language the
 * query arrives in; that is exactly why the list is bilingual in code instead of a translatable
 * resource - routing it through `values-en` would make a Chinese query stop matching under an
 * English UI (and the reverse). Nothing in this list is ever rendered.
 *
 * The `when` is exhaustive on purpose and must stay that way - an `else` branch would let a new
 * [SettingsSection] enter the index with no vocabulary at all.
 */
private fun SettingsSection.hubSearchKeywords(): List<String> = when (this) {
    SettingsSection.RUNTIME -> listOf(
        "runtime", "模型与运行", "运行状态", "模型加载", "生成参数", "后端", "内存", "model", "应用更新"
    )
    SettingsSection.LOGS -> listOf(
        // "日志与接口" is the pre-rename name still printed by SettingsRuntimeScreen.kt:227.
        "logs", "log", "日志与排错", "日志与接口", "接口", "运行日志", "API 日志", "诊断导出", "备份"
    )
    SettingsSection.PRIVACY -> listOf("privacy", "本机数据", "清理", "缓存边界", "数据")
    SettingsSection.DEVICE -> listOf(
        "device", "设备与外设", "传感器", "定位", "手电筒", "短信", "sensor", "sms", "权限", "外设"
    )
    SettingsSection.SEARCH -> listOf(
        "search", "web search", "联网与检索", "搜索服务", "触发策略", "来源质量", "搜索"
    )
    SettingsSection.APPEARANCE -> listOf(
        "appearance", "外观", "主题", "theme", "跟随系统", "浅色", "深色", "深色模式", "暗色"
    )
    SettingsSection.EXPERIMENTS -> listOf(
        "experiments", "experimental", "对话与生成", "预览", "beta", "实验", "本地工具", "富文本"
    )
    SettingsSection.ABOUT -> listOf(
        "about", "更新与关于", "版本更新", "开源许可", "项目信息", "version", "license"
    )
}

/**
 * Rows rendered by the runtime, logs and privacy pages.
 *
 * Titles are `R.string.settings_search_entries_*` ids declared in
 * `strings_sett_settings_search_entries.xml` (default Chinese) and its `values-en` mirror, so no
 * row title is spelled in Kotlin. The `keywords` lists are retrieval vocabulary, not copy: they hold
 * the terms a user may type in either language and are never rendered. The `group` slot is the
 * closed [SettingsSearchGroupKind], so the heading comes from the resource the owning page already
 * draws rather than from a second literal declared here.
 *
 * Kept as a function rather than a top-level `val` so [SettingsSearchEntries] can be declared and
 * documented above the table without depending on top-level initialisation order.
 */
private fun settingsRuntimeLogsPrivacyEntries(): List<SettingsSearchEntry> = listOf(
    // -- RUNTIME (page heading: SettingsRuntimeScreen.kt:100) -----------------------------------
    // SettingsRuntimeScreen.kt:103
    SettingsSearchEntry(
        spotId = "runtime.offline_translation",
        section = SettingsSection.RUNTIME,
        title = "",
        titleRes = R.string.settings_search_entries_runtime_offline_translation,
        keywords = listOf("翻译", "translation", "Hy-MT3", "Hy-MT2", "图片提示词", "离线翻译", "下载", "导入"),
        group = SettingsSearchGroupKind.RUNTIME
    ),
    // SettingsRuntimeScreen.kt:376
    SettingsSearchEntry(
        spotId = "runtime.app_update",
        // Round 7: the update card now lives on the About page (G8), so the jump target moved with it.
        // The spotId stays stable on purpose: it is persisted in nothing, but logs and bug reports
        // already quote it.
        section = SettingsSection.ABOUT,
        title = "",
        titleRes = R.string.settings_search_entries_runtime_app_update,
        keywords = listOf("update", "更新", "自动检查", "GitHub Releases", "检查更新"),
        group = SettingsSearchGroupKind.RUNTIME
    ),
    // SettingsRuntimeScreen.kt:179
    SettingsSearchEntry(
        spotId = "runtime.model",
        section = SettingsSection.RUNTIME,
        title = "",
        titleRes = R.string.settings_search_entries_runtime_model,
        keywords = listOf("model", "模型", "已加载", "本地模型"),
        group = SettingsSearchGroupKind.RUNTIME
    ),
    // SettingsRuntimeScreen.kt:191
    SettingsSearchEntry(
        spotId = "runtime.performance",
        section = SettingsSection.RUNTIME,
        title = "",
        titleRes = R.string.settings_search_entries_runtime_performance,
        keywords = listOf("performance", "速度", "首 token", "ttft", "token/s", "解码"),
        group = SettingsSearchGroupKind.RUNTIME
    ),
    // SettingsRuntimeScreen.kt:201
    SettingsSearchEntry(
        spotId = "runtime.memory",
        section = SettingsSection.RUNTIME,
        title = "",
        titleRes = R.string.settings_search_entries_runtime_memory,
        keywords = listOf("memory", "RSS", "PSS", "占用", "可用内存"),
        group = SettingsSearchGroupKind.RUNTIME
    ),
    // SettingsRuntimeScreen.kt:215
    SettingsSearchEntry(
        spotId = "runtime.load",
        section = SettingsSection.RUNTIME,
        title = "",
        titleRes = R.string.settings_search_entries_runtime_load,
        keywords = listOf("cpu", "gpu", "npu", "负载", "占用率"),
        group = SettingsSearchGroupKind.RUNTIME
    ),
    // SettingsRuntimeScreen.kt:224 (static label; the row retitles itself to "最近问题" on error)
    SettingsSearchEntry(
        spotId = "runtime.diagnostic",
        section = SettingsSection.RUNTIME,
        title = "",
        titleRes = R.string.settings_search_entries_runtime_diagnostic,
        keywords = listOf("最近问题", "error", "错误", "排错", "故障"),
        group = SettingsSearchGroupKind.RUNTIME
    ),

    // -- LOGS (page heading: SettingsLogsPrivacyScreens.kt:94) ----------------------------------
    // SettingsLogsPrivacyScreens.kt:139
    SettingsSearchEntry(
        spotId = "logs.diagnostic_report",
        section = SettingsSection.LOGS,
        title = "",
        titleRes = R.string.settings_search_entries_logs_diagnostic_report,
        keywords = listOf("报告", "复制", "导出", "export", "diagnostics"),
        group = SettingsSearchGroupKind.LOGS
    ),
    // SettingsLogsPrivacyScreens.kt:155
    SettingsSearchEntry(
        spotId = "logs.runtime_records",
        section = SettingsSection.LOGS,
        title = "",
        titleRes = R.string.settings_search_entries_logs_runtime_records,
        keywords = listOf("logs", "运行日志", "刷新", "runtime log"),
        group = SettingsSearchGroupKind.LOGS
    ),
    // SettingsLogsPrivacyScreens.kt:178 heading, :189 row title
    SettingsSearchEntry(
        spotId = "logs.agent_records",
        section = SettingsSection.LOGS,
        title = "",
        titleRes = R.string.settings_search_entries_logs_agent_records,
        keywords = listOf("智能调参", "agent", "调参", "记录"),
        group = SettingsSearchGroupKind.LOGS
    ),
    // SettingsLogsPrivacyScreens.kt:220
    SettingsSearchEntry(
        spotId = "logs.backup",
        section = SettingsSection.LOGS,
        title = "",
        titleRes = R.string.settings_search_entries_logs_backup,
        keywords = listOf("backup", "restore", "备份", "恢复", "导出备份包", "JSON"),
        group = SettingsSearchGroupKind.LOGS
    ),

    // -- PRIVACY (page heading: SettingsLogsPrivacyScreens.kt:350) ------------------------------
    // SettingsLogsPrivacyScreens.kt:353
    SettingsSearchEntry(
        spotId = "privacy.memory",
        section = SettingsSection.PRIVACY,
        title = "",
        titleRes = R.string.settings_search_entries_privacy_memory,
        keywords = listOf("记忆", "memory", "助手记忆"),
        group = SettingsSearchGroupKind.PRIVACY
    ),
    // SettingsLogsPrivacyScreens.kt:363
    SettingsSearchEntry(
        spotId = "privacy.local_data",
        section = SettingsSection.PRIVACY,
        title = "",
        titleRes = R.string.settings_search_entries_privacy_local_data,
        keywords = listOf("数据", "占用", "图片", "文件", "聊天"),
        group = SettingsSearchGroupKind.PRIVACY
    ),
    // SettingsLogsPrivacyScreens.kt:370
    SettingsSearchEntry(
        spotId = "privacy.file_index",
        section = SettingsSection.PRIVACY,
        title = "",
        titleRes = R.string.settings_search_entries_privacy_file_index,
        keywords = listOf("文件索引", "index", "上传", "文本索引"),
        group = SettingsSearchGroupKind.PRIVACY
    ),
    // SettingsLogsPrivacyScreens.kt:495
    SettingsSearchEntry(
        spotId = "privacy.prefix_cache",
        section = SettingsSection.PRIVACY,
        title = "",
        titleRes = R.string.settings_search_entries_privacy_prefix_cache,
        keywords = listOf("前缀缓存", "prefix cache", "kv cache", "命中率", "缓存"),
        group = SettingsSearchGroupKind.PRIVACY
    ),
    // SettingsLogsPrivacyScreens.kt:570
    SettingsSearchEntry(
        spotId = "privacy.cleanup",
        section = SettingsSection.PRIVACY,
        title = "",
        titleRes = R.string.settings_search_entries_privacy_cleanup,
        keywords = listOf("清理", "清空", "clear", "删除", "聊天记录"),
        group = SettingsSearchGroupKind.PRIVACY
    ),
    // SettingsDeviceScreen.kt:220
    SettingsSearchEntry(
        spotId = "privacy.device_access",
        // Round 7: sensors/定位/手电筒 moved to the new 设备与外设 page; the stable id keeps its
        // historical prefix so existing logs still resolve.
        section = SettingsSection.DEVICE,
        title = "",
        titleRes = R.string.settings_search_entries_device_access,
        keywords = listOf(
            "sensor", "传感器", "定位", "手电筒", "陀螺仪", "加速度", "磁力计", "气压", "步数", "光线"
        ),
        group = SettingsSearchGroupKind.DEVICE
    ),
    // SettingsDeviceScreen.kt:287
    SettingsSearchEntry(
        spotId = "privacy.sms",
        section = SettingsSection.DEVICE,
        title = "",
        titleRes = R.string.settings_search_entries_privacy_sms,
        keywords = listOf("短信", "sms", "只读", "权限"),
        group = SettingsSearchGroupKind.DEVICE
    )
)
