package com.muyuchat.feature.dsh.workspace.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaTextField
import com.muyuchat.core.dsh.contract.console.DshConsoleIntent
import com.muyuchat.core.dsh.contract.console.DshConsoleOfficialSurface
import com.muyuchat.feature.dsh.workspace.DshConsoleRow
import com.muyuchat.feature.dsh.workspace.DshConsoleTone
import com.muyuchat.feature.dsh.workspace.DshConsoleUiState
import com.muyuchat.feature.dsh.workspace.R
import androidx.lifecycle.viewmodel.compose.viewModel
import com.muyuchat.core.dsh.contract.console.DshConsolePort
import com.muyuchat.core.dsh.contract.console.DshEmergencyRecoveryPort
import com.muyuchat.core.dsh.contract.console.DshRecoveryAdvice
import com.muyuchat.core.dsh.contract.console.DshPluginAdminPort
import com.muyuchat.core.dsh.contract.console.DshPluginAdminResult
import com.muyuchat.core.dsh.contract.console.DshPluginName
import com.muyuchat.core.dsh.contract.console.DshPluginOperation
import com.muyuchat.core.dsh.contract.console.DshMaintenanceConsolePort
import com.muyuchat.feature.dsh.workspace.DshConsoleViewModel
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Route wrapper of the DSH-only console.
 *
 * It owns exactly one [DshConsoleViewModel] for the injected projection port and, optionally, the
 * D23 maintenance section driven by [maintenancePort]. The console overlays the official page
 * inside the same tab: the underlying WebView stays composed so returning from the console does
 * not recreate the renderer, lose scroll state or resend DSH work. Notices are shown in this
 * surface's own snackbar, not in the MCA chat shell.
 *
 * When [maintenancePort] is null the maintenance section renders an honest disabled note; the
 * console itself still works from its own port.
 */
@Composable
fun DshConsoleRoute(
    port: DshConsolePort,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    maintenancePort: DshMaintenanceConsolePort? = null,
    /** In-app plugin administration; null keeps the plugin block read-only. */
    pluginAdminPort: DshPluginAdminPort? = null,
    /** Opens the native terminal page; null hides the entry entirely. */
    onOpenTerminal: (() -> Unit)? = null,
    /** Emergency recovery; null hides the block. */
    emergencyRecovery: DshEmergencyRecoveryPort? = null
) {
    val viewModel: DshConsoleViewModel = viewModel(
        key = "dsh-console",
        factory = DshConsoleViewModel.factory(port)
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val notice by viewModel.notice.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    // Re-read on every console entry so a host that changed while the page was hidden is not
    // shown from the first snapshot forever.
    LaunchedEffect(viewModel) { viewModel.start(); viewModel.refresh() }
    // The screen-capture consent dialog is another Activity: this page stops while it is open and
    // resumes when the user answers. Re-project on resume so the consent row and action state show
    // the owner's new fact instead of a stale "waiting" projection.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(notice?.id) {
        val current = notice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(current.text, duration = SnackbarDuration.Short)
        viewModel.consumeNotice(current.id)
    }

    Box(modifier = modifier.fillMaxSize()) {
        DshConsoleScreen(
            state = state,
            onIntent = viewModel::execute,
            onBack = onBack,
            modifier = Modifier.fillMaxSize(),
            maintenanceContent = {
                DshMaintenanceConsoleHost(
                    port = maintenancePort,
                    refreshKey = (state as? DshConsoleUiState.Ready)?.snapshot?.revision
                )
                // Additive device-privilege block of the same console column (Root + ADB status).
                // It adds no destination and does not reorder the existing sections.
                DshDeviceAccessSection()
                DshPictureInPictureSection()
                // Additive container block (proot + user-supplied rootfs): read-only verdict plus
                // the one fixed probe. It adds no destination and no layout change.
                if (onOpenTerminal != null) {
                    DshTerminalEntry(onOpenTerminal)
                }
                if (emergencyRecovery != null) {
                    DshEmergencyRecoveryBlock(emergencyRecovery)
                }
                DshContainerSection()
                // Web kernel choice: system WebView (default) or GeckoView, with the effective
                // kernel reported so an unsupported ABI never looks like a silent failure.
                DshWebKernelSection()
                // Share lives in the console, not in the official conversation.
                DshShareSection()
                // Read-only plugin inventory. The official plugin manager owns installation, so this
                // block only lists what is already there and links to the official page.
                DshPluginsSection(
                    pluginAdminPort = pluginAdminPort,
                    availableIntents = (state as? DshConsoleUiState.Ready)?.availableIntents
                        ?: emptySet(),
                    onIntent = viewModel::execute
                )
            }
        )
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 8.dp)
        )
    }
}

// ---------------------------------------------------------------------------------------------
// 插件只读清单（DSHA ⑦ 的最小对齐）
//
// 事实：`<DSH_HOME>/profiles/web/package.json` 与 `pnpm-workspace.yaml` 在首次 seed 之后归官方插件
// 管理器所有（见 DshConfigCompositionPolicy / DshGatewayConfigSeeder）。MCA 只读展示，不接管安装/删除；
// 「打开官方插件页」只提交既有的 OpenOfficialSurface(PLUGINS) intent，由官方界面自己负责。
// ---------------------------------------------------------------------------------------------

/** One plugin row as listed by the console (name + declared version + source). */
internal data class DshInstalledPlugin(
    val name: String,
    val version: String,
    /** True when the row came from package.json `dependencies`; false for a node_modules directory. */
    val declaredInPackageJson: Boolean
)

/** Result of reading the official plugin inventory; every failure has its own state. */
internal sealed interface DshPluginCatalog {
    data class Listed(val plugins: List<DshInstalledPlugin>, val truncated: Boolean) : DshPluginCatalog
    data object Empty : DshPluginCatalog
    data object MissingDependencies : DshPluginCatalog
    data object NotCreatedYet : DshPluginCatalog
    data class Unreadable(val cause: DshPluginUnreadableCause) : DshPluginCatalog
}

/**
 * Machine-readable cause of an unreadable plugin inventory.
 *
 * [parseInstalledPlugins] and [readPluginInventory] run outside the composition and are given no
 * Context, so they must never build user-facing text: a sentence frozen in the parser stays Chinese
 * on an English device. They report this closed set instead, and the Compose edge turns the value
 * into the matching string resource ([DshPluginUnreadableCause.label]). The console therefore reads
 * a stable signal, never localized copy, and the row follows the device language.
 */
internal enum class DshPluginUnreadableCause {
    /** The document root is not a JSON object. */
    ROOT_NOT_OBJECT,
    /** A complete value was parsed and the document still has content after it. */
    TRAILING_CONTENT,
    /** An object key is not a quoted string. */
    OBJECT_KEY_NOT_QUOTED,
    /** An object key is not followed by `:`. */
    OBJECT_KEY_MISSING_COLON,
    /** `dependencies` exists but is not an object. */
    DEPENDENCIES_NOT_OBJECT,
    /** The dependency list ends with a comma right before `}`. */
    DEPENDENCIES_TRAILING_COMMA,
    /** A dependency name is not a quoted string. */
    DEPENDENCY_NAME_NOT_QUOTED,
    /** A dependency name is not followed by `:`. */
    DEPENDENCY_MISSING_COLON,
    /** A dependency version is neither a string nor a skippable JSON value. */
    DEPENDENCY_VERSION_NOT_PARSABLE,
    /** The dependency list has neither `,` nor `}` where it needs one. */
    DEPENDENCIES_MISSING_SEPARATOR,
    /** The `dependencies` object was opened but never closed. */
    DEPENDENCIES_NOT_CLOSED,
    /** A non-dependency object value could not be skipped structurally. */
    OBJECT_VALUE_NOT_PARSABLE,
    /** The outer object has neither `,` nor `}` where it needs one. */
    OBJECT_MISSING_SEPARATOR,
    /** Reading `package.json` failed (I/O), not a JSON problem. */
    FILE_NOT_READ,
    /** `package.json` is larger than the read ceiling. */
    FILE_OVERSIZED
}

/** Display bound of one plugin list; the parser/render never grows without a ceiling. */
internal const val DSH_PLUGIN_MAX_ROWS: Int = 200

/** Upper bound of one package.json read; a real one is a few KiB. */
internal const val DSH_PLUGIN_PACKAGE_MAX_BYTES: Long = 1L * 1024 * 1024

internal const val DSH_PROFILE_PACKAGE_RELATIVE: String = "dsh/home/profiles/web/package.json"
internal const val DSH_PROFILE_NODE_MODULES_RELATIVE: String = "dsh/home/profiles/web/node_modules"

/**
 * Parses a `package.json` document and extracts its `dependencies` map.
 *
 * The module cannot take a JSON dependency (feature modules stay dependency-narrow), so this is a
 * small, strict recursive-descent reader for the one shape that matters. It never evaluates
 * anything, skips every unrelated value structurally, and reports a typed state for: blank file,
 * missing `dependencies`, malformed JSON and truncation.
 *
 * Every failure is one [DshPluginUnreadableCause] value. This function is pure and non-@Composable,
 * so it deliberately carries no text: the caller resolves the cause to a resource string.
 */
internal fun parseInstalledPlugins(
    packageJsonText: String,
    maxPlugins: Int = DSH_PLUGIN_MAX_ROWS
): DshPluginCatalog {
    val text = packageJsonText.trim()
    if (text.isEmpty()) return DshPluginCatalog.Empty
    val scanner = DshJsonScanner(text)
    scanner.skipWhitespace()
    if (scanner.atEnd() || scanner.peek() != '{') {
        return DshPluginCatalog.Unreadable(DshPluginUnreadableCause.ROOT_NOT_OBJECT)
    }
    scanner.advance() // '{'
    scanner.skipWhitespace()
    if (scanner.peek() == '}') {
        // `{}` is a well-formed document that simply has no dependencies key; reading a key here
        // would report it as malformed JSON instead of MissingDependencies.
        scanner.advance()
        scanner.skipWhitespace()
        if (!scanner.atEnd()) return DshPluginCatalog.Unreadable(
            DshPluginUnreadableCause.TRAILING_CONTENT
        )
        return DshPluginCatalog.MissingDependencies
    }
    var dependencies: List<DshInstalledPlugin>? = null
    var truncated = false
    while (true) {
        scanner.skipWhitespace()
        val key = scanner.readString()
            ?: return DshPluginCatalog.Unreadable(DshPluginUnreadableCause.OBJECT_KEY_NOT_QUOTED)
        scanner.skipWhitespace()
        if (!scanner.consume(':')) {
            return DshPluginCatalog.Unreadable(DshPluginUnreadableCause.OBJECT_KEY_MISSING_COLON)
        }
        scanner.skipWhitespace()
        if (key == "dependencies") {
            if (scanner.peek() != '{') {
                return DshPluginCatalog.Unreadable(DshPluginUnreadableCause.DEPENDENCIES_NOT_OBJECT)
            }
            scanner.advance()
            val rows = mutableListOf<DshInstalledPlugin>()
            // A trailing comma before the closing brace is malformed JSON, not an empty tail.
            var trailingComma = false
            while (true) {
                scanner.skipWhitespace()
                if (scanner.peek() == '}') {
                    if (trailingComma) {
                        return DshPluginCatalog.Unreadable(
                            DshPluginUnreadableCause.DEPENDENCIES_TRAILING_COMMA
                        )
                    }
                    break
                }
                val name = scanner.readString()
                    ?: return DshPluginCatalog.Unreadable(
                        DshPluginUnreadableCause.DEPENDENCY_NAME_NOT_QUOTED
                    )
                scanner.skipWhitespace()
                if (!scanner.consume(':')) {
                    return DshPluginCatalog.Unreadable(DshPluginUnreadableCause.DEPENDENCY_MISSING_COLON)
                }
                scanner.skipWhitespace()
                val version = if (scanner.peek() == '"') {
                    scanner.readString().orEmpty()
                } else {
                    if (!scanner.skipValue()) {
                        return DshPluginCatalog.Unreadable(
                            DshPluginUnreadableCause.DEPENDENCY_VERSION_NOT_PARSABLE
                        )
                    }
                    ""
                }
                if (rows.size < maxPlugins) {
                    rows += DshInstalledPlugin(name, version, declaredInPackageJson = true)
                } else {
                    truncated = true
                }
                trailingComma = false
                scanner.skipWhitespace()
                when (scanner.peek()) {
                    ',' -> {
                        scanner.advance()
                        trailingComma = true
                    }
                    '}' -> break
                    else -> return DshPluginCatalog.Unreadable(
                        DshPluginUnreadableCause.DEPENDENCIES_MISSING_SEPARATOR
                    )
                }
            }
            // The inner loop stops *at* the closing brace of the dependencies object; consuming it
            // here is what keeps the outer loop's own terminator in sync. Leaving it behind made
            // every document look like it had trailing content.
            scanner.skipWhitespace()
            if (!scanner.consume('}')) {
                return DshPluginCatalog.Unreadable(DshPluginUnreadableCause.DEPENDENCIES_NOT_CLOSED)
            }
            dependencies = rows
        } else if (!scanner.skipValue()) {
            return DshPluginCatalog.Unreadable(DshPluginUnreadableCause.OBJECT_VALUE_NOT_PARSABLE)
        }
        scanner.skipWhitespace()
        when (scanner.peek()) {
            ',' -> scanner.advance()
            '}' -> {
                scanner.advance()
                break
            }
            else -> return DshPluginCatalog.Unreadable(DshPluginUnreadableCause.OBJECT_MISSING_SEPARATOR)
        }
    }
    scanner.skipWhitespace()
    if (!scanner.atEnd()) return DshPluginCatalog.Unreadable(
        DshPluginUnreadableCause.TRAILING_CONTENT
    )
    return when {
        dependencies == null -> DshPluginCatalog.MissingDependencies
        dependencies.isEmpty() -> DshPluginCatalog.Empty
        else -> DshPluginCatalog.Listed(dependencies, truncated)
    }
}

/** Minimal strict JSON scanner: strings with escapes, numbers, literals, nesting, trailing text. */
private class DshJsonScanner(private val text: String) {
    private var index = 0

    fun atEnd(): Boolean = index >= text.length
    fun peek(): Char? = text.getOrNull(index)
    fun advance() {
        index += 1
    }

    fun skipWhitespace() {
        while (index < text.length && text[index].isWhitespace()) index += 1
    }

    fun consume(char: Char): Boolean {
        if (text.getOrNull(index) != char) return false
        index += 1
        return true
    }

    /** Reads one JSON string (quoted, escapes decoded); null when malformed or not a string. */
    fun readString(): String? {
        if (text.getOrNull(index) != '"') return null
        index += 1
        val out = StringBuilder()
        while (index < text.length) {
            val char = text[index]
            when {
                char == '"' -> {
                    index += 1
                    return out.toString()
                }
                char == '\\' -> {
                    index += 1
                    val escape = text.getOrNull(index) ?: return null
                    when (escape) {
                        '"', '\\', '/' -> out.append(escape)
                        'b' -> out.append('\b')
                        'f' -> out.append('\u000C')
                        'n' -> out.append('\n')
                        'r' -> out.append('\r')
                        't' -> out.append('\t')
                        'u' -> {
                            if (index + 4 >= text.length) return null
                            val hex = text.substring(index + 1, index + 5)
                            val code = hex.toIntOrNull(16) ?: return null
                            out.append(code.toChar())
                            index += 4
                        }
                        else -> return null
                    }
                    index += 1
                }
                char.code < 0x20 -> return null
                else -> {
                    out.append(char)
                    index += 1
                }
            }
        }
        return null // unterminated
    }

    /** Structurally skips one JSON value; false when the document is malformed. */
    fun skipValue(): Boolean {
        skipWhitespace()
        val char = peek() ?: return false
        return when {
            char == '"' -> readString() != null
            char == '{' -> skipObject()
            char == '[' -> skipArray()
            else -> skipScalar()
        }
    }

    /**
     * Skips one complete JSON value, recursively.
     *
     * package.json carries nested objects and arrays, and a value may even be a string containing
     * `}`; only a real recursive walk gets those right. The previous single-loop version could not
     * tell a `key: value` colon from a separator, so any nested object (devDependencies, scripts,
     * a dependency whose version is an object) aborted the whole document.
     */
    private fun skipObject(): Boolean {
        if (!consume('{')) return false
        skipWhitespace()
        if (peek() == '}') {
            advance()
            return true
        }
        while (true) {
            skipWhitespace()
            if (readString() == null) return false
            skipWhitespace()
            if (!consume(':')) return false
            if (!skipValue()) return false
            skipWhitespace()
            when (peek()) {
                ',' -> advance()
                '}' -> {
                    advance()
                    return true
                }
                else -> return false
            }
        }
    }

    private fun skipArray(): Boolean {
        if (!consume('[')) return false
        skipWhitespace()
        if (peek() == ']') {
            advance()
            return true
        }
        while (true) {
            if (!skipValue()) return false
            skipWhitespace()
            when (peek()) {
                ',' -> advance()
                ']' -> {
                    advance()
                    return true
                }
                else -> return false
            }
        }
    }

    private fun skipScalar(): Boolean {
        val start = index
        while (index < text.length) {
            val char = text[index]
            if (char.isWhitespace() || char == ',' || char == '}' || char == ']') break
            index += 1
        }
        if (index == start) return false
        val token = text.substring(start, index)
        return token == "true" || token == "false" || token == "null" || token.toDoubleOrNull() != null
    }
}

// ---- Filesystem inventory (read-only) --------------------------------------------------------

/** What one inventory scan found: catalog + discovered installation directories (best effort). */
internal data class DshPluginInventory(
    val catalog: DshPluginCatalog,
    val installedDirectories: List<String>
)

/**
 * Reads the official plugin inventory off the main thread.
 *
 * Like [parseInstalledPlugins] this is not a @Composable and gets no Context, so the two failures
 * it can own are [DshPluginUnreadableCause] values rather than text; the console localizes them.
 */
internal fun readPluginInventory(appFilesDir: File): DshPluginInventory {
    val packageFile = File(appFilesDir, DSH_PROFILE_PACKAGE_RELATIVE)
    val catalog = when {
        !packageFile.isFile -> DshPluginCatalog.NotCreatedYet
        packageFile.length() > DSH_PLUGIN_PACKAGE_MAX_BYTES ->
            DshPluginCatalog.Unreadable(DshPluginUnreadableCause.FILE_OVERSIZED)
        else -> runCatching {
            parseInstalledPlugins(packageFile.readText(Charsets.UTF_8))
        }.getOrElse { DshPluginCatalog.Unreadable(DshPluginUnreadableCause.FILE_NOT_READ) }
    }
    return DshPluginInventory(catalog, listInstalledPluginDirectories(appFilesDir))
}

/** Directories actually present under profiles/web/node_modules (handles `@scope/name`). */
internal fun listInstalledPluginDirectories(appFilesDir: File): List<String> {
    val nodeModules = File(appFilesDir, DSH_PROFILE_NODE_MODULES_RELATIVE)
    val entries = runCatching { nodeModules.listFiles()?.toList() }.getOrNull().orEmpty()
    val names = mutableListOf<String>()
        // Order the rows the way the official install list reads: scoped packages first (their
        // owner is the scope), then dot-directories such as `.bin`, then plain names. A raw name
        // sort would put `.bin` above `@scope/name` because '.' < '@'.
        entries.sortedWith(
            compareBy(
                { if (it.name.startsWith("@")) 0 else if (it.name.startsWith(".")) 1 else 2 },
                { it.name }
            )
        ).forEach { entry ->
        if (!entry.isDirectory) return@forEach
        if (entry.name.startsWith("@")) {
            runCatching { entry.listFiles()?.toList() }.getOrNull()
                .orEmpty()
                .sortedBy { it.name }
                .forEach { scoped ->
                    if (scoped.isDirectory) names += entry.name + "/" + scoped.name
                }
        } else {
            names += entry.name
        }
    }
    return names.take(DSH_PLUGIN_MAX_ROWS)
}

@Composable
internal fun DshPluginsSection(
    pluginAdminPort: DshPluginAdminPort?,
    availableIntents: Set<DshConsoleIntent>,
    onIntent: (DshConsoleIntent) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current.applicationContext
    var refreshKey by remember { mutableIntStateOf(0) }
    var inventory by remember { mutableStateOf<DshPluginInventory?>(null) }
    LaunchedEffect(refreshKey) {
        inventory = withContext(Dispatchers.IO) { readPluginInventory(context.filesDir) }
    }
    val openSurface = DshConsoleIntent.OpenOfficialSurface(DshConsoleOfficialSurface.PLUGINS)
    val openEnabled = openSurface in availableIntents
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DshConsoleMetrics.groupHeaderSpacing)
    ) {
        Text(
            // The card below owns its own side inset (DshConsoleGroup applies groupHorizontal), so the heading and the
            // description carry theirs individually. Padding the whole column instead gave the card a second inset.
            modifier = Modifier.padding(horizontal = DshConsoleMetrics.groupHorizontal),
            text = stringResource(R.string.dsh_console_route_plugin_section_title),
            // A block heading, not an accent-coloured link, and at the same rank as every other heading in the console.
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            modifier = Modifier.padding(horizontal = DshConsoleMetrics.groupHorizontal),
            text = stringResource(R.string.dsh_console_route_plugin_section_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        DshConsoleGroup(title = null) {
            Column(
                modifier = Modifier.padding(
                    horizontal = DshConsoleMetrics.inset,
                    vertical = DshConsoleMetrics.rowVertical
                ),
                verticalArrangement = Arrangement.spacedBy(DshConsoleMetrics.groupHeaderSpacing)
            ) {
                when (val current = inventory) {
            null -> DshConsoleRowView(
                DshConsoleRow(
                    label = stringResource(R.string.dsh_console_route_plugin_inventory_label),
                    value = stringResource(R.string.dsh_console_route_plugin_inventory_reading)
                )
            )
            else -> {
                DshPluginsCatalogRows(current)
                DshConsoleRowView(
                    DshConsoleRow(
                        label = stringResource(R.string.dsh_console_route_installed_dirs_label),
                        value = if (current.installedDirectories.isEmpty()) {
                            stringResource(R.string.dsh_console_route_installed_dirs_none)
                        } else {
                            // The row caps the list at eight names; the tail keeps the real total
                            // instead of pretending the directories after the cap do not exist.
                            val shown = current.installedDirectories.take(8).joinToString(
                                stringResource(R.string.dsh_console_route_dir_list_separator)
                            )
                            if (current.installedDirectories.size > 8) {
                                stringResource(
                                    R.string.dsh_console_route_installed_dirs_more,
                                    shown,
                                    current.installedDirectories.size
                                )
                            } else {
                                shown
                            }
                        }
                    )
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            McaButton(
                style = McaButtonStyle.Text,
                onClick = { refreshKey += 1 },
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.dsh_console_route_plugins_reload))
            }
            McaButton(
                style = McaButtonStyle.Outlined,
                enabled = openEnabled,
                onClick = { onIntent(openSurface) },
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.dsh_console_route_plugins_open_official))
            }
        }
        if (pluginAdminPort != null) {
            DshPluginAdminBlock(
                port = pluginAdminPort,
                installedDirectories = inventory?.installedDirectories.orEmpty(),
                onChanged = { refreshKey += 1 }
            )
        }
                Text(
                    text = stringResource(R.string.dsh_console_route_plugins_footer),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/**
 * Localized sentence fragment of one unreadable cause.
 *
 * This is the single place a [DshPluginUnreadableCause] becomes copy. The parser stays
 * language-free, so the row follows the device language instead of the language the parser was
 * written in, and no caller has to match on localized text to learn why the catalog is unreadable.
 */
@Composable
private fun DshPluginUnreadableCause.label(): String = stringResource(
    when (this) {
        DshPluginUnreadableCause.ROOT_NOT_OBJECT ->
            R.string.dsh_console_route_catalog_cause_root_not_object
        DshPluginUnreadableCause.TRAILING_CONTENT ->
            R.string.dsh_console_route_catalog_cause_trailing_content
        DshPluginUnreadableCause.OBJECT_KEY_NOT_QUOTED ->
            R.string.dsh_console_route_catalog_cause_key_not_quoted
        DshPluginUnreadableCause.OBJECT_KEY_MISSING_COLON ->
            R.string.dsh_console_route_catalog_cause_key_missing_colon
        DshPluginUnreadableCause.DEPENDENCIES_NOT_OBJECT ->
            R.string.dsh_console_route_catalog_cause_dependencies_not_object
        DshPluginUnreadableCause.DEPENDENCIES_TRAILING_COMMA ->
            R.string.dsh_console_route_catalog_cause_dependencies_trailing_comma
        DshPluginUnreadableCause.DEPENDENCY_NAME_NOT_QUOTED ->
            R.string.dsh_console_route_catalog_cause_dependency_name_not_quoted
        DshPluginUnreadableCause.DEPENDENCY_MISSING_COLON ->
            R.string.dsh_console_route_catalog_cause_dependency_missing_colon
        DshPluginUnreadableCause.DEPENDENCY_VERSION_NOT_PARSABLE ->
            R.string.dsh_console_route_catalog_cause_dependency_version_not_parsable
        DshPluginUnreadableCause.DEPENDENCIES_MISSING_SEPARATOR ->
            R.string.dsh_console_route_catalog_cause_dependencies_missing_separator
        DshPluginUnreadableCause.DEPENDENCIES_NOT_CLOSED ->
            R.string.dsh_console_route_catalog_cause_dependencies_not_closed
        DshPluginUnreadableCause.OBJECT_VALUE_NOT_PARSABLE ->
            R.string.dsh_console_route_catalog_cause_object_value_not_parsable
        DshPluginUnreadableCause.OBJECT_MISSING_SEPARATOR ->
            R.string.dsh_console_route_catalog_cause_object_missing_separator
        DshPluginUnreadableCause.FILE_NOT_READ ->
            R.string.dsh_console_route_catalog_cause_file_not_read
        DshPluginUnreadableCause.FILE_OVERSIZED ->
            R.string.dsh_console_route_catalog_cause_file_oversized
    }
)

@Composable
private fun DshPluginsCatalogRows(inventory: DshPluginInventory) {
    // Row label and version fallback are plain String arguments of DshConsoleRow, and ifBlank runs
    // in a non-composable lambda, so both are resolved once at the top of this composable.
    val rowLabel = stringResource(R.string.dsh_console_route_plugin_inventory_label)
    val versionUnknown = stringResource(R.string.dsh_console_route_plugin_version_unknown)
    when (val catalog = inventory.catalog) {
        DshPluginCatalog.NotCreatedYet -> DshConsoleRowView(
            DshConsoleRow(
                label = rowLabel,
                value = stringResource(R.string.dsh_console_route_catalog_not_created),
                tone = DshConsoleTone.NEUTRAL
            )
        )
        DshPluginCatalog.MissingDependencies -> DshConsoleRowView(
            DshConsoleRow(
                label = rowLabel,
                value = stringResource(R.string.dsh_console_route_catalog_missing_dependencies),
                tone = DshConsoleTone.NEUTRAL
            )
        )
        DshPluginCatalog.Empty -> DshConsoleRowView(
            DshConsoleRow(
                label = rowLabel,
                value = stringResource(R.string.dsh_console_route_catalog_empty),
                tone = DshConsoleTone.NEUTRAL
            )
        )
        is DshPluginCatalog.Unreadable -> {
            // The parser only reports a cause; the copy of that cause is resolved here, at the
            // Compose edge, so an English device reads an English sentence for the same cause.
            val cause = catalog.cause.label()
            DshConsoleRowView(
                DshConsoleRow(
                    label = rowLabel,
                    value = stringResource(R.string.dsh_console_route_catalog_unreadable, cause),
                    tone = DshConsoleTone.NEGATIVE
                )
            )
        }
        is DshPluginCatalog.Listed -> {
            DshConsoleRowView(
                DshConsoleRow(
                    label = stringResource(R.string.dsh_console_route_declared_plugins_label),
                    value = if (catalog.truncated) {
                        stringResource(
                            R.string.dsh_console_route_declared_plugins_count_truncated,
                            catalog.plugins.size
                        )
                    } else {
                        stringResource(
                            R.string.dsh_console_route_declared_plugins_count,
                            catalog.plugins.size
                        )
                    }
                )
            )
            // A plain for loop keeps the per-row text in composable scope instead of resolving a
            // string inside a non-composable forEach lambda.
            for (plugin in catalog.plugins.take(DSH_PLUGIN_ROWS_VISIBLE)) {
                DshConsoleRowView(
                    DshConsoleRow(
                        label = plugin.name,
                        value = stringResource(
                            R.string.dsh_console_route_plugin_row_managed,
                            plugin.version.ifBlank { versionUnknown }
                        )
                    )
                )
            }
            if (catalog.plugins.size > DSH_PLUGIN_ROWS_VISIBLE) {
                Text(
                    text = stringResource(
                        R.string.dsh_console_route_plugins_rows_visible_note,
                        DSH_PLUGIN_ROWS_VISIBLE
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Rows rendered inline; the parser keeps up to [DSH_PLUGIN_MAX_ROWS]. */
private const val DSH_PLUGIN_ROWS_VISIBLE: Int = 12

/**
 * Install / remove affordances of the plugin block.
 *
 * The writes are performed by the packaged pnpm CLI (see `DshPluginAdmin`); this composable only
 * validates nothing itself 鈥?it shows the owner's typed answer verbatim and refreshes the inventory
 * after a success. A non-null port is the only difference between the read-only and the managed
 * block, so a build without the runtime can never show a dead button.
 */
@Composable
private fun DshPluginAdminBlock(
    port: DshPluginAdminPort,
    installedDirectories: List<String>,
    onChanged: () -> Unit
) {
    // report() is a local non-@Composable function and the submit lambda is a coroutine body, so
    // neither can call stringResource. They read the same resources through the Context instead.
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var version by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var pendingRemove by remember { mutableStateOf<String?>(null) }

    fun report(result: DshPluginAdminResult) {
        message = when (result) {
            is DshPluginAdminResult.Succeeded -> context.getString(
                if (result.operation == DshPluginOperation.INSTALL) {
                    R.string.dsh_console_route_plugin_admin_installed
                } else {
                    R.string.dsh_console_route_plugin_admin_removed
                },
                result.plugin
            )
            is DshPluginAdminResult.Rejected -> context.getString(
                R.string.dsh_console_route_plugin_admin_rejected,
                result.reason
            )
            is DshPluginAdminResult.Failed -> if (result.detail.isBlank()) {
                context.getString(
                    R.string.dsh_console_route_plugin_admin_failed,
                    result.reasonCode
                )
            } else {
                context.getString(
                    R.string.dsh_console_route_plugin_admin_failed_detail,
                    result.reasonCode,
                    result.detail
                )
            }
        }
    }

    fun submit(action: suspend () -> DshPluginAdminResult) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            val result = runCatching { action() }.getOrElse { error ->
                DshPluginAdminResult.Rejected(
                    error.message
                        ?: context.getString(R.string.dsh_console_route_plugin_admin_call_failed)
                )
            }
            report(result)
            busy = false
            if (result is DshPluginAdminResult.Succeeded) {
                name = ""
                version = ""
                onChanged()
            }
        }
    }

    Text(
        text = stringResource(R.string.dsh_console_route_plugin_admin_title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary
    )
    McaTextField(
        value = name,
        onValueChange = { name = it },
        singleLine = true,
        enabled = !busy,
        label = { Text(stringResource(R.string.dsh_console_route_plugin_name_label)) },
        modifier = Modifier.fillMaxWidth()
    )
    McaTextField(
        value = version,
        onValueChange = { version = it },
        singleLine = true,
        enabled = !busy,
        label = { Text(stringResource(R.string.dsh_console_route_plugin_version_label)) },
        modifier = Modifier.fillMaxWidth()
    )
    DshPluginName.rejectReason(name)?.takeIf { name.isNotBlank() }?.let { reason ->
        Text(
            text = reason,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        McaButton(
            style = McaButtonStyle.Primary,
            enabled = !busy && DshPluginName.isAcceptable(name),
            onClick = { submit { port.install(name.trim(), version.trim().ifBlank { null }) } },
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = if (busy) {
                    stringResource(R.string.dsh_console_route_plugin_admin_processing)
                } else {
                    stringResource(R.string.dsh_console_route_plugin_admin_install)
                }
            )
        }
    }
    if (installedDirectories.isNotEmpty()) {
        Text(
            text = stringResource(R.string.dsh_console_route_installed_dirs_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        installedDirectories.take(8).forEach { directory ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = directory,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                McaButton(
                    style = McaButtonStyle.Text,
                    enabled = !busy,
                    onClick = { pendingRemove = directory }
                ) {
                    Text(stringResource(R.string.dsh_console_route_plugin_delete))
                }
            }
        }
    }
    message?.let { text ->
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    pendingRemove?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingRemove = null },
            title = { Text(stringResource(R.string.dsh_console_route_plugin_delete_title)) },
            text = {
                Text(stringResource(R.string.dsh_console_route_plugin_delete_message, target))
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingRemove = null
                    submit { port.remove(target) }
                }) { Text(stringResource(R.string.dsh_console_route_plugin_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemove = null }) {
                    Text(stringResource(R.string.dsh_console_route_cancel))
                }
            }
        )
    }
}

/**
 * Entry row of the native terminal page.
 *
 * A one-row block rather than a new console destination: the page is a peer of the console inside
 * the same DSH tab, and the row is rendered only when the composition root injected a terminal
 * owner, so a build without the runtime owner never shows a dead button.
 */
@Composable
private fun DshTerminalEntry(onOpen: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = stringResource(R.string.dsh_console_route_terminal_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = stringResource(R.string.dsh_console_route_terminal_description),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        McaButton(
            style = McaButtonStyle.Outlined,
            onClick = onOpen,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.dsh_console_route_terminal_open))
        }
    }
}

/**
 * Emergency recovery block.
 *
 * The plan comes from the owner (pure policy + this install's facts); the console only renders it
 * and asks for confirmation when the plan moves the DSH home aside.
 */
@Composable
private fun DshEmergencyRecoveryBlock(port: DshEmergencyRecoveryPort) {
    // The launch bodies and the button onClick are non-@Composable scopes; the failure fallback is
    // resolved here so both paths reuse the same translated sentence.
    val runFailedMessage = stringResource(R.string.dsh_console_route_recovery_run_failed)
    val scope = rememberCoroutineScope()
    var advice by remember { mutableStateOf<DshRecoveryAdvice?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }

    LaunchedEffect(port) { advice = runCatching { port.advice() }.getOrNull() }
    val current = advice

    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = stringResource(R.string.dsh_console_route_recovery_title),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
        )
        when (current) {
            null -> Text(
                text = stringResource(R.string.dsh_console_route_recovery_evaluating),
                style = MaterialTheme.typography.bodySmall
            )
            is DshRecoveryAdvice.Unavailable -> Text(
                text = current.reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            is DshRecoveryAdvice.Actionable -> {
                Text(current.reason, style = MaterialTheme.typography.bodySmall)
                Text(
                    text = stringResource(
                        R.string.dsh_console_route_recovery_plan,
                        current.steps.joinToString(" → ")
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                McaButton(
                    style = McaButtonStyle.Outlined,
                    enabled = !busy,
                    onClick = {
                        if (current.needsConfirmation) {
                            confirm = true
                        } else {
                            busy = true
                            scope.launch {
                                message = runCatching { port.run(false) }
                                    .getOrElse { it.message ?: runFailedMessage }
                                busy = false
                                advice = runCatching { port.advice() }.getOrNull()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (busy) {
                            stringResource(R.string.dsh_console_route_recovery_running)
                        } else {
                            stringResource(R.string.dsh_console_route_recovery_run)
                        }
                    )
                }
            }
        }
        message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.dsh_console_route_recovery_confirm_title)) },
            text = {
                Text(stringResource(R.string.dsh_console_route_recovery_confirm_message))
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    busy = true
                    scope.launch {
                        message = runCatching { port.run(true) }
                            .getOrElse { it.message ?: runFailedMessage }
                        busy = false
                        advice = runCatching { port.advice() }.getOrNull()
                    }
                }) { Text(stringResource(R.string.dsh_console_route_recovery_confirm_run)) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) {
                    Text(stringResource(R.string.dsh_console_route_cancel))
                }
            }
        )
    }
}
