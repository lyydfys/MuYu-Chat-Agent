package com.muyuchat.feature.settings

import com.muyuchat.core.designsystem.*
import com.muyuchat.core.designsystem.McaTextField

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp

// User-visible text of this screen lives in res/values/strings_sett_settings_search_screen.xml (zh,
// the default set) and res/values-en/strings_sett_settings_search_screen.xml (en); resource names are
// prefixed `settings_search_screen_`. The ASCII constants below are protocol data (the public self
// check endpoint and its fixed query), not labels, so they stay untranslated on purpose.
private const val WEB_SEARCH_PUBLIC_CHECK_ENDPOINT = "https://hn.algolia.com/api/v1/search"
private const val WEB_SEARCH_PUBLIC_CHECK_QUERY = "Android AI"

@Composable
fun SearchSettingsScreen(
    state: WebSearchSettingsUiState,
    onSave: (WebSearchSettingsDraft) -> Unit,
    onPreflight: (WebSearchSettingsDraft) -> Unit,
    onTest: (String, WebSearchSettingsDraft) -> Unit,
    onTestTurn: (String, WebSearchSettingsDraft, Boolean) -> Unit,
    onClearDiagnostics: () -> Unit,
    onOpenWebPage: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    /**
     * Row-level reveal channel. Defaulted so previews and any caller that does not open this page from
     * a search hit keep compiling and behave exactly as before.
     */
    reveal: SettingsRevealState? = null,
    /** False when hosted inside [SettingsDetailScreen], which already renders the section header. */
    showStandaloneTitle: Boolean = true
) {
    val pageTitle = stringResource(R.string.settings_search_screen_title)
    val listState = rememberLazyListState()
    RevealScrollEffect(
        state = listState,
        reveal = reveal,
        layout = SettingsRevealLayouts.search(hasStandaloneTitle = showStandaloneTitle)
    )
    val context = LocalContext.current
    // Sample queries are shown in the test field and used as self-check payloads. Resolve them in
    // composition: `stringResource` cannot run inside `rememberSaveable { }` or the button `onClick`
    // lambdas below, so they are hoisted here and referenced by value.
    val defaultTestQuery = stringResource(R.string.settings_search_screen_default_test_query)
    val researchCheckQuery = stringResource(R.string.settings_search_screen_research_check_query)
    var enabled by rememberSaveable(state.enabled) { mutableStateOf(state.enabled) }
    var provider by rememberSaveable(state.provider) { mutableStateOf(state.provider) }
    var endpoint by rememberSaveable(state.endpoint) { mutableStateOf(state.endpoint) }
    var apiKey by rememberSaveable(state.apiKey) { mutableStateOf(state.apiKey) }
    var maxResultsText by rememberSaveable(state.maxResults) { mutableStateOf(state.maxResults.toString()) }
    var fetchPageContent by rememberSaveable(state.fetchPageContent) { mutableStateOf(state.fetchPageContent) }
    var triggerMode by rememberSaveable(state.triggerMode) { mutableStateOf(state.triggerMode) }
    var researchMode by rememberSaveable(state.researchMode) { mutableStateOf(state.researchMode) }
    var testQuery by rememberSaveable { mutableStateOf(defaultTestQuery) }
    var advancedExpanded by rememberSaveable { mutableStateOf(false) }
    var backupExpanded by rememberSaveable { mutableStateOf(false) }
    var testExpanded by rememberSaveable { mutableStateOf(false) }
    var diagnosticsExpanded by rememberSaveable { mutableStateOf(false) }
    var helpExpanded by rememberSaveable { mutableStateOf(false) }
    val backup0 = state.backupProviders.getOrNull(0)
    val backup1 = state.backupProviders.getOrNull(1)
    val backup2 = state.backupProviders.getOrNull(2)
    var backup0Enabled by rememberSaveable(backup0?.enabled) { mutableStateOf(backup0?.enabled ?: false) }
    var backup0Provider by rememberSaveable(backup0?.provider) { mutableStateOf(backup0?.provider ?: "SEARXNG") }
    var backup0Endpoint by rememberSaveable(backup0?.endpoint) { mutableStateOf(backup0?.endpoint.orEmpty()) }
    var backup0ApiKey by rememberSaveable(backup0?.apiKey) { mutableStateOf(backup0?.apiKey.orEmpty()) }
    var backup1Enabled by rememberSaveable(backup1?.enabled) { mutableStateOf(backup1?.enabled ?: false) }
    var backup1Provider by rememberSaveable(backup1?.provider) { mutableStateOf(backup1?.provider ?: "SEARXNG") }
    var backup1Endpoint by rememberSaveable(backup1?.endpoint) { mutableStateOf(backup1?.endpoint.orEmpty()) }
    var backup1ApiKey by rememberSaveable(backup1?.apiKey) { mutableStateOf(backup1?.apiKey.orEmpty()) }
    var backup2Enabled by rememberSaveable(backup2?.enabled) { mutableStateOf(backup2?.enabled ?: false) }
    var backup2Provider by rememberSaveable(backup2?.provider) { mutableStateOf(backup2?.provider ?: "SEARXNG") }
    var backup2Endpoint by rememberSaveable(backup2?.endpoint) { mutableStateOf(backup2?.endpoint.orEmpty()) }
    var backup2ApiKey by rememberSaveable(backup2?.apiKey) { mutableStateOf(backup2?.apiKey.orEmpty()) }
    val providerItems = listOf(
        "SEARXNG" to "SearxNG",
        "BRAVE" to "Brave",
        "TAVILY" to "Tavily",
        "JINA" to "Jina",
        "CUSTOM_JSON" to stringResource(R.string.settings_search_screen_provider_custom)
    )
    val providerLabel = providerItems.firstOrNull { it.first == provider }?.second ?: state.providerLabel
    val isPublicCheckDraft = isPublicWebSearchCheckSource(provider, endpoint)
    val providerSetupGuidance = webSearchProviderSetupGuidance(
        provider = provider,
        endpoint = endpoint,
        apiKey = apiKey,
        publicCheck = isPublicCheckDraft
    )
    val endpointPlaceholder = when (provider) {
        "SEARXNG" -> "https://your-searxng.example"
        "BRAVE" -> "https://api.search.brave.com/res/v1/web/search"
        "TAVILY" -> "https://api.tavily.com/search"
        "JINA" -> "https://s.jina.ai"
        else -> "https://your-search-api.example/search"
    }
    val needsApiKey = provider == "BRAVE" || provider == "TAVILY" || provider == "JINA"
    val triggerModes = listOf(
        Triple(
            "SMART",
            stringResource(R.string.settings_search_screen_trigger_smart_label),
            stringResource(R.string.settings_search_screen_trigger_smart_description)
        ),
        Triple(
            "MANUAL",
            stringResource(R.string.settings_search_screen_trigger_manual_label),
            stringResource(R.string.settings_search_screen_trigger_manual_description)
        ),
        Triple(
            "ALWAYS",
            stringResource(R.string.settings_search_screen_trigger_always_label),
            stringResource(R.string.settings_search_screen_trigger_always_description)
        )
    )
    val researchModes = listOf(
        Triple(
            "AUTO",
            stringResource(R.string.settings_search_screen_research_auto_label),
            stringResource(R.string.settings_search_screen_research_auto_description)
        ),
        Triple(
            "OFF",
            stringResource(R.string.settings_search_screen_research_off_label),
            stringResource(R.string.settings_search_screen_research_off_description)
        ),
        Triple(
            "DEEP",
            stringResource(R.string.settings_search_screen_research_deep_label),
            stringResource(R.string.settings_search_screen_research_deep_description)
        )
    )
    fun currentDraft(): WebSearchSettingsDraft =
        WebSearchSettingsDraft(
            enabled = enabled,
            provider = provider,
            endpoint = endpoint,
            apiKey = apiKey,
            maxResults = maxResultsText.toIntOrNull()?.coerceIn(1, 8) ?: 5,
            fetchPageContent = fetchPageContent,
            triggerMode = triggerMode,
            researchMode = researchMode,
            backupProviders = listOf(
                WebSearchBackupProviderDraft(backup0Enabled, backup0Provider, backup0Endpoint, backup0ApiKey),
                WebSearchBackupProviderDraft(backup1Enabled, backup1Provider, backup1Endpoint, backup1ApiKey),
                WebSearchBackupProviderDraft(backup2Enabled, backup2Provider, backup2Endpoint, backup2ApiKey)
            )
        )
    fun publicCheckDraft(deepResearch: Boolean): WebSearchSettingsDraft =
        WebSearchSettingsDraft(
            enabled = true,
            provider = "CUSTOM_JSON",
            endpoint = WEB_SEARCH_PUBLIC_CHECK_ENDPOINT,
            apiKey = "",
            maxResults = if (deepResearch) 5 else 3,
            fetchPageContent = false,
            triggerMode = "SMART",
            researchMode = if (deepResearch) "DEEP" else "AUTO",
            backupProviders = emptyList()
        )
    fun applyPublicCheckDraft(query: String, deepResearch: Boolean) {
        enabled = true
        provider = "CUSTOM_JSON"
        endpoint = WEB_SEARCH_PUBLIC_CHECK_ENDPOINT
        apiKey = ""
        maxResultsText = if (deepResearch) "5" else "3"
        fetchPageContent = false
        triggerMode = "SMART"
        researchMode = if (deepResearch) "DEEP" else "AUTO"
        testQuery = query
    }
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxSize()
            .mcaSoftGlassCanvas()
            .mcaTopScrollEdgeFade(scrolled = listState.canScrollBackward, fadeHeight = 16.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showStandaloneTitle) {
            item {
                Text(
                    pageTitle,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }
        item {
            InfoCard(
                title = stringResource(R.string.settings_search_screen_work_mode_title),
                primary = when {
                    state.realSearchConfigured -> stringResource(
                        R.string.settings_search_screen_work_mode_primary_real_search,
                        state.realSearchProviderLabel.ifBlank { state.providerLabel }
                    )
                    state.isPublicWebSearchCheckSource() -> stringResource(R.string.settings_search_screen_work_mode_primary_public_check)
                    state.configured -> stringResource(
                        R.string.settings_search_screen_work_mode_primary_configured,
                        state.providerLabel
                    )
                    state.enabled -> stringResource(R.string.settings_search_screen_work_mode_primary_enabled)
                    else -> stringResource(R.string.settings_search_screen_work_mode_primary_needs_setup)
                },
                secondary = stringResource(
                    R.string.settings_search_screen_trigger_research_summary,
                    state.triggerModeLabel,
                    state.researchModeLabel
                ),
                icon = McaIcons.Search,
                tone = if (state.realSearchConfigured || state.configured) RuntimeTone.ONLINE else RuntimeTone.ACCENT,
                modifier = Modifier.settingsRevealSpot("search.work_mode", reveal)
            )
        }
        item {
            ExpandableSettingsCard(
                title = stringResource(R.string.settings_search_screen_help_title),
                summary = stringResource(R.string.settings_search_screen_help_summary),
                expanded = helpExpanded,
                onExpandedChange = { helpExpanded = it },
                icon = McaIcons.HelpOutline,
                modifier = Modifier.settingsRevealSpot("search.usage_help", reveal)
            ) {
                if (state.isPublicWebSearchCheckSource()) {
                    HelpTextBlock(
                        title = stringResource(R.string.settings_search_screen_help_coverage_title),
                        primary = stringResource(R.string.settings_search_screen_help_coverage_primary),
                        secondary = stringResource(R.string.settings_search_screen_help_coverage_secondary)
                    )
                }
                HelpTextBlock(
                    title = stringResource(R.string.settings_search_screen_help_verify_title),
                    primary = stringResource(R.string.settings_search_screen_help_verify_primary),
                    secondary = stringResource(R.string.settings_search_screen_help_verify_secondary)
                )
                HelpTextBlock(
                    title = stringResource(R.string.settings_search_screen_help_sources_title),
                    primary = stringResource(R.string.settings_search_screen_help_sources_primary),
                    secondary = stringResource(R.string.settings_search_screen_help_sources_secondary)
                )
                HelpTextBlock(
                    title = providerSetupGuidance.title,
                    primary = providerSetupGuidance.primary,
                    secondary = providerSetupGuidance.secondary
                )
                HelpTextBlock(
                    title = stringResource(R.string.settings_search_screen_help_security_title),
                    primary = stringResource(R.string.settings_search_screen_help_security_primary),
                    secondary = stringResource(R.string.settings_search_screen_help_security_secondary)
                )
            }
        }
        item {
            RuntimeSurfaceCard(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalSpacing = 12.dp
            ) {
                // The switch belongs to the title row: centring it against a two-line
                // title+description column made it sit on top of the description text.
                Column(
                    modifier = Modifier.settingsRevealSpot("search.enable", reveal),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        RuntimeIconPlate(
                            icon = McaIcons.Tune,
                            tone = if (enabled) RuntimeTone.ONLINE else RuntimeTone.ACCENT
                        )
                        Text(
                            stringResource(R.string.settings_search_screen_enable_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        McaSwitch(
                            checked = enabled,
                            onCheckedChange = { enabled = it },
                            contentDescription = stringResource(R.string.settings_search_screen_enable_title)
                        )
                    }
                    Text(
                        stringResource(R.string.settings_search_screen_enable_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    providerItems.forEach { item ->
                        McaChip(
                            selected = provider == item.first,
                            onClick = { provider = item.first },
                            label = { Text(item.second) }
                        )
                    }
                }
                // The two rows below only exist while 高级设置 is open, so a reveal that targets
                // either of them opens it first and never closes it again.
                RevealExpandsGroup(
                    reveal = reveal,
                    group = SettingsRevealGroups.SEARCH_ADVANCED,
                    expanded = advancedExpanded,
                    onExpandedChange = { advancedExpanded = it }
                )
                ExpandableSettingsInlineSection(
                    title = stringResource(R.string.settings_search_screen_advanced_title),
                    summary = stringResource(
                        R.string.settings_search_screen_trigger_research_summary,
                        triggerModes.firstOrNull { it.first == triggerMode }?.second.orEmpty(),
                        researchModes.firstOrNull { it.first == researchMode }?.second.orEmpty()
                    ),
                    expanded = advancedExpanded,
                    onExpandedChange = { advancedExpanded = it },
                    modifier = Modifier.settingsRevealSpot("search.advanced", reveal)
                ) {
                    Column(
                        modifier = Modifier.settingsRevealSpot("search.trigger_mode", reveal),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(stringResource(R.string.settings_search_screen_trigger_mode_title), fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            triggerModes.forEach { item ->
                                McaChip(
                                    selected = triggerMode == item.first,
                                    onClick = { triggerMode = item.first },
                                    label = { Text(item.second) }
                                )
                            }
                        }
                        Text(
                            triggerModes.firstOrNull { it.first == triggerMode }?.third.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Column(
                        modifier = Modifier.settingsRevealSpot("search.research_mode", reveal),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(stringResource(R.string.settings_search_screen_research_mode_title), fontWeight = FontWeight.SemiBold)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            researchModes.forEach { item ->
                                McaChip(
                                    selected = researchMode == item.first,
                                    onClick = { researchMode = item.first },
                                    label = { Text(item.second) }
                                )
                            }
                        }
                        Text(
                            researchModes.firstOrNull { it.first == researchMode }?.third.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                McaTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    label = {
                        Text(
                            if (provider == "SEARXNG") {
                                stringResource(R.string.settings_search_screen_endpoint_label_searxng)
                            } else {
                                stringResource(R.string.settings_search_screen_endpoint_label_generic)
                            }
                        )
                    },
                    placeholder = { Text(endpointPlaceholder) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .settingsRevealSpot("search.endpoint", reveal)
                )
                McaTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = {
                        Text(
                            if (needsApiKey) {
                                stringResource(R.string.settings_search_screen_api_key_label_required)
                            } else {
                                stringResource(R.string.settings_search_screen_api_key_label_optional)
                            }
                        )
                    },
                    placeholder = {
                        Text(
                            if (needsApiKey) {
                                stringResource(R.string.settings_search_screen_api_key_placeholder_required)
                            } else {
                                stringResource(R.string.settings_search_screen_api_key_placeholder_optional)
                            }
                        )
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .settingsRevealSpot("search.api_key", reveal)
                )
                if (provider == "JINA") {
                    Text(
                        stringResource(R.string.settings_search_screen_jina_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (isPublicCheckDraft) {
                    Text(
                        stringResource(R.string.settings_search_screen_public_check_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                ExpandableSettingsInlineSection(
                    title = stringResource(R.string.settings_search_screen_backup_title),
                    summary = stringResource(
                        R.string.settings_search_screen_backup_summary,
                        listOf(backup0Enabled, backup1Enabled, backup2Enabled).count { it }
                    ),
                    expanded = backupExpanded,
                    onExpandedChange = { backupExpanded = it },
                    modifier = Modifier.settingsRevealSpot("search.backup_providers", reveal)
                ) {
                    Text(
                        stringResource(R.string.settings_search_screen_backup_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    BackupProviderEditor(
                        title = stringResource(R.string.settings_search_screen_backup_1_title),
                        enabled = backup0Enabled,
                        provider = backup0Provider,
                        endpoint = backup0Endpoint,
                        apiKey = backup0ApiKey,
                        providerItems = providerItems,
                        onEnabledChange = { backup0Enabled = it },
                        onProviderChange = { backup0Provider = it },
                        onEndpointChange = { backup0Endpoint = it },
                        onApiKeyChange = { backup0ApiKey = it }
                    )
                    BackupProviderEditor(
                        title = stringResource(R.string.settings_search_screen_backup_2_title),
                        enabled = backup1Enabled,
                        provider = backup1Provider,
                        endpoint = backup1Endpoint,
                        apiKey = backup1ApiKey,
                        providerItems = providerItems,
                        onEnabledChange = { backup1Enabled = it },
                        onProviderChange = { backup1Provider = it },
                        onEndpointChange = { backup1Endpoint = it },
                        onApiKeyChange = { backup1ApiKey = it }
                    )
                    BackupProviderEditor(
                        title = stringResource(R.string.settings_search_screen_backup_3_title),
                        enabled = backup2Enabled,
                        provider = backup2Provider,
                        endpoint = backup2Endpoint,
                        apiKey = backup2ApiKey,
                        providerItems = providerItems,
                        onEnabledChange = { backup2Enabled = it },
                        onProviderChange = { backup2Provider = it },
                        onEndpointChange = { backup2Endpoint = it },
                        onApiKeyChange = { backup2ApiKey = it }
                    )
                }
                McaTextField(
                    value = maxResultsText,
                    onValueChange = { maxResultsText = it.filter { ch -> ch.isDigit() }.take(1).ifBlank { "" } },
                    label = { Text(stringResource(R.string.settings_search_screen_max_results_label)) },
                    placeholder = { Text("1-8") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .settingsRevealSpot("search.max_results", reveal)
                )
                Column(
                    modifier = Modifier.settingsRevealSpot("search.fetch_page", reveal),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            stringResource(R.string.settings_search_screen_fetch_page_title),
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(12.dp))
                        McaSwitch(
                            checked = fetchPageContent,
                            onCheckedChange = { fetchPageContent = it },
                            contentDescription = stringResource(R.string.settings_search_screen_fetch_page_title)
                        )
                    }
                    Text(
                        stringResource(R.string.settings_search_screen_fetch_page_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    McaButton(
                        style = McaButtonStyle.Primary,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            onSave(currentDraft())
                        }
                    ) {
                        Icon(McaIcons.Save, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_search_screen_save))
                    }
                }
            }
        }
        item {
            RuntimeSurfaceCard(
                modifier = Modifier.settingsRevealSpot("search.testing", reveal),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalSpacing = 10.dp
            ) {
                RuntimeCardHeader(
                    icon = McaIcons.Science,
                    title = stringResource(R.string.settings_search_screen_test_title)
                )
                Text(
                    stringResource(R.string.settings_search_screen_test_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                WebSearchTestStatusPanel(
                    statusMessage = state.statusMessage,
                    latestDiagnostic = state.diagnostics.firstOrNull(),
                    configured = state.configured,
                    busy = state.operationBusy
                )
                McaTextField(
                    value = testQuery,
                    onValueChange = { testQuery = it },
                    label = { Text(stringResource(R.string.settings_search_screen_test_query_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                McaButton(
                    style = McaButtonStyle.Primary,
                    onClick = { onPreflight(currentDraft()) },
                    enabled = !state.operationBusy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.settings_search_screen_preflight))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    McaButton(
                        style = McaButtonStyle.Outlined,
                        onClick = { onTest(testQuery, currentDraft()) },
                        enabled = !state.operationBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.settings_search_screen_test_current_draft))
                    }
                    McaButton(
                        style = McaButtonStyle.Outlined,
                        onClick = { onTestTurn(testQuery, currentDraft(), false) },
                        enabled = !state.operationBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.settings_search_screen_closed_loop_check))
                    }
                }
                ExpandableSettingsInlineSection(
                    title = stringResource(R.string.settings_search_screen_more_tests_title),
                    summary = stringResource(R.string.settings_search_screen_more_tests_summary),
                    expanded = testExpanded,
                    onExpandedChange = { testExpanded = it }
                ) {
                    McaButton(
                        style = McaButtonStyle.Outlined,
                        onClick = {
                            testQuery = researchCheckQuery
                            onTestTurn(researchCheckQuery, currentDraft().copy(researchMode = "DEEP"), false)
                        },
                        enabled = !state.operationBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.settings_search_screen_research_loop_check))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        McaButton(
                            style = McaButtonStyle.Outlined,
                            onClick = {
                                applyPublicCheckDraft(WEB_SEARCH_PUBLIC_CHECK_QUERY, deepResearch = false)
                                onTestTurn(WEB_SEARCH_PUBLIC_CHECK_QUERY, publicCheckDraft(deepResearch = false), true)
                            },
                            enabled = !state.operationBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.settings_search_screen_protocol_check))
                        }
                        McaButton(
                            style = McaButtonStyle.Outlined,
                            onClick = {
                                applyPublicCheckDraft(researchCheckQuery, deepResearch = true)
                                onTestTurn(researchCheckQuery, publicCheckDraft(deepResearch = true), true)
                            },
                            enabled = !state.operationBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(stringResource(R.string.settings_search_screen_research_protocol_check))
                        }
                    }
                    McaButton(
                        style = McaButtonStyle.Text,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            applyPublicCheckDraft(WEB_SEARCH_PUBLIC_CHECK_QUERY, deepResearch = false)
                        }
                    ) {
                        Text(stringResource(R.string.settings_search_screen_fill_public_check))
                    }
                    Text(
                        stringResource(R.string.settings_search_screen_public_check_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    McaButton(
                        style = McaButtonStyle.Text,
                        onClick = onClearDiagnostics,
                        enabled = state.diagnostics.isNotEmpty() && !state.operationBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.settings_search_screen_clear_records))
                    }
                }
            }
        }
        item {
            ExpandableSettingsCard(
                title = stringResource(R.string.settings_search_screen_recent_title),
                summary = if (state.diagnostics.isEmpty()) {
                    stringResource(R.string.settings_search_screen_no_records)
                } else {
                    stringResource(R.string.settings_search_screen_recent_count, state.diagnostics.size)
                },
                expanded = diagnosticsExpanded,
                onExpandedChange = { diagnosticsExpanded = it },
                icon = McaIcons.History,
                modifier = Modifier.settingsRevealSpot("search.recent", reveal)
            ) {
                if (state.diagnostics.isEmpty()) {
                    HelpTextBlock(
                        title = stringResource(R.string.settings_search_screen_no_records),
                        primary = stringResource(R.string.settings_search_screen_recent_empty_primary),
                        secondary = stringResource(R.string.settings_search_screen_recent_empty_secondary)
                    )
                } else {
                    state.diagnostics.take(8).forEach { diagnostic ->
                        WebSearchDiagnosticCard(diagnostic, onOpenWebPage)
                    }
                }
            }
        }
    }
}

private fun WebSearchSettingsUiState.isPublicWebSearchCheckSource(): Boolean =
    isPublicWebSearchCheckSource(provider, endpoint)

private fun isPublicWebSearchCheckSource(provider: String, endpoint: String): Boolean =
    provider == "CUSTOM_JSON" && endpoint.trim().trimEnd('/') == WEB_SEARCH_PUBLIC_CHECK_ENDPOINT
