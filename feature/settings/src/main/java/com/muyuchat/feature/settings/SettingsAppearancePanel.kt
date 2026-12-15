package com.muyuchat.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.mcaSoftGlassCanvas
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade
import com.muyuchat.core.designsystem.appearance.McaAppIconVariant
import com.muyuchat.core.designsystem.appearance.McaAppearanceSection
import com.muyuchat.core.designsystem.appearance.McaAppearanceThemeChoice
import com.muyuchat.core.designsystem.appearance.McaChatBackgroundScope
import com.muyuchat.core.designsystem.appearance.McaChatBackgroundSettingsPage
import com.muyuchat.core.designsystem.appearance.McaChatBackgroundState
import com.muyuchat.core.designsystem.appearance.McaWallpaperThumbnail
import com.muyuchat.feature.settings.R

/**
 * User-visible state of one image slot (global wallpaper, launch image).
 *
 * A separate type rather than loose parameters so a caller cannot pair the preview of one image with
 * the "set" flag of another. Every field is already-decoded data: this module never touches the file
 * system or a picker Uri.
 */
data class SettingsAppearanceImageUiState(
    /** Decoded preview, already bounded by the app's store; null when nothing is set. */
    val preview: ImageBitmap? = null,
    /** True once an image is stored, which enables the clear action. */
    val hasImage: Boolean = false,
    /** Set while a pick/import/decode is in flight, so the row cannot start a second one. */
    val busy: Boolean = false,
    /** Chinese, user-facing failure text from the last attempt; cleared by the caller. */
    val message: String? = null
)

/**
 * User-visible state of the launcher-icon picker.
 *
 * [available] is false on a build whose manifest ships no aliases, so the row degrades to an honest
 * explanation instead of offering a switch that would do nothing.
 */
data class SettingsAppearanceIconUiState(
    val selected: McaAppIconVariant = McaAppIconVariant.Default,
    val available: Boolean = true,
    val busy: Boolean = false,
    val message: String? = null
)

/**
 * User-visible chat-background state, as the appearance panel needs it (A2).
 *
 * Bundled rather than passed as six loose parameters so a caller cannot pair the effective canvas
 * with another scope's override. Every value is already-decoded data: the panel and the embedded
 * page own no persistence, no file IO and no picker — the `:app` caller keeps the only store and
 * the only writer.
 *
 *  - [effective] is what the conversation canvas currently renders (the resolved value).
 *  - [global] / [assistant] / [session] are the three stored levels; null assistant/session means
 *    "inherit" and is what the page's reset action restores.
 */
data class SettingsChatBackgroundUiState(
    val effective: McaChatBackgroundState = McaChatBackgroundState(),
    val global: McaChatBackgroundState = McaChatBackgroundState(),
    val assistant: McaChatBackgroundState? = null,
    val session: McaChatBackgroundState? = null,
    val hasActiveSession: Boolean = false,
    val importing: Boolean = false
)

/**
 * Full appearance panel: colour mode, chat background, launcher icon and the onboarding replay card.
 *
 * Stateless on purpose, exactly like [McaAppearanceSection]: the app composes it with its own owners and
 * this composable performs no persistence, no file IO, no `PackageManager` call and no picker launch.
 * That keeps the whole panel renderable in a preview or a screenshot test without an Activity, a
 * preference store or a SAF grant. Its only local state is which sub-page is showing (A2's chat
 * background page), i.e. ordinary navigation state, not a second copy of any preference.
 *
 * ## What each row really does (the `:app` caller owns every effect)
 *  - **colour mode**: `selected` + `onSelect`.
 *  - **wallpaper**: [wallpaper] + [onPickWallpaper] / [onClearWallpaper].
 *  - **launch image**: [launchImage] + [onPickLaunchImage] / [onClearLaunchImage]. This is the first
 *    frame *after* the OS splash, not the system splash itself; the KDoc on the app's
 *    `AppearanceLaunchImages` states the same limit, and the row's body text says so in Chinese.
 *  - **app icon**: [icon] + [onSelectIcon]. The switch toggles `<activity-alias>` components, so the
 *    row warns that the home-screen icon may take a few seconds to refresh.
 *  - **chat background** (A2): [chatBackground] + [onChooseChatBackground] / [onChatBackgroundChange].
 *    The card opens the shared `core:designsystem` page inside this section, so scopes, scrim, blur
 *    and scale have exactly one implementation in the app.
 *
 * @param modifier applied to the panel's own scroll container.
 */
@Composable
internal fun SettingsAppearancePanel(
    selected: McaAppearanceThemeChoice,
    onSelect: (McaAppearanceThemeChoice) -> Unit,
    icon: SettingsAppearanceIconUiState,
    onSelectIcon: (McaAppIconVariant) -> Unit,
    onReplayOnboarding: () -> Unit,
    /**
     * A2: chat-background state and intents for the card below. Defaulted so previews and any caller
     * that has not wired the background yet still render the panel exactly as before.
     */
    chatBackground: SettingsChatBackgroundUiState = SettingsChatBackgroundUiState(),
    onChooseChatBackground: (McaChatBackgroundScope) -> Unit = {},
    onChatBackgroundChange: (McaChatBackgroundScope, McaChatBackgroundState?) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    /**
     * Row-level reveal channel. Defaulted so previews, golden tests and any caller that does not
     * arrive from a search hit render this panel exactly as before.
     */
    reveal: SettingsRevealState? = null,
    /**
     * 聊天背景页是否展开。**由宿主持有**（`SettingsDetailScreen` 的调用方）：页面展开时要同时隐藏
     * 设置详情页的标题栏，否则会出现「设置中心 / 外观」与「聊天背景」两层标题，而且详情页的返回箭头
     * 会跳过外观面板直接退出分区。状态因此必须活在两者共同的父级，而不是本面板里。
     */
    chatBackgroundPageOpen: Boolean = false,
    onChatBackgroundPageOpenChange: (Boolean) -> Unit = {}
) {
    // A2: the chat background page is embedded in this section instead of being a child of the app
    // menu. Opening it replaces the panel body (the section header above stays), and the page's own
    // back action (返回外观) comes back here; system back does the same, so the two agree.
    if (chatBackgroundPageOpen) {
        BackHandler(enabled = true) { onChatBackgroundPageOpenChange(false) }
        McaChatBackgroundSettingsPage(
            modifier = modifier,
            effectiveState = chatBackground.effective,
            globalState = chatBackground.global,
            assistantState = chatBackground.assistant,
            sessionState = chatBackground.session,
            hasActiveSession = chatBackground.hasActiveSession,
            importing = chatBackground.importing,
            onDismiss = { onChatBackgroundPageOpenChange(false) },
            onChooseImage = onChooseChatBackground,
            onChange = onChatBackgroundChange,
            onReset = { scope -> onChatBackgroundChange(scope, null) }
        )
        return
    }
    val listState = rememberLazyListState()
    RevealScrollEffect(state = listState, reveal = reveal, layout = SettingsRevealLayouts.appearance)
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlassCanvas()
            .mcaTopScrollEdgeFade(scrolled = listState.canScrollBackward, fadeHeight = 16.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            McaAppearanceSection(
                selected = selected,
                onSelect = onSelect,
                // The four colour modes are real rows inside this one item, so each gets its
                // own marker; the row ids are the index's own `appearance.theme.<wireName>`. Each
                // branch spells a literal `settingsRevealSpot("<spotId>"` call because the reveal
                // contract test proves wiring by looking for that literal in this file: a computed
                // id would work at runtime and leave the contract unprovable.
                rowModifier = { choice ->
                    when (choice) {
                        McaAppearanceThemeChoice.SYSTEM ->
                            Modifier.settingsRevealSpot("appearance.theme.system", reveal)

                        McaAppearanceThemeChoice.LIGHT ->
                            Modifier.settingsRevealSpot("appearance.theme.light", reveal)

                        McaAppearanceThemeChoice.DARK ->
                            Modifier.settingsRevealSpot("appearance.theme.dark", reveal)

                        McaAppearanceThemeChoice.SOFT_GLASS ->
                            Modifier.settingsRevealSpot("appearance.theme.soft_glass", reveal)
                    }
                }
            )
        }
        item {
            // 聊天正文字号与正文颜色。卡片自己从 CompositionLocal 取值与写端口：这两项是全局偏好，
            // 不是本页面持有的状态，透传参数只会让中间层做无意义的搬运。
            SettingsChatTextAppearanceCard()
        }
        item {
            SettingsAccentPresetCard()
        }
        item {
            // 聊天背景（A2）：此前它是应用菜单里的一个子页，现在属于「外观」。卡片本身只负责
            // 说明与入口，真正的设置在共享设计系统的 McaChatBackgroundSettingsPage 里 —— 全应用
            // 只有这一套实现，不再有第二套入口。数据与写入都在 :app，本模块不持有持久化。
            ChatBackgroundCard(
                state = chatBackground,
                onOpen = { onChatBackgroundPageOpenChange(true) }
            )
        }
        item {
            IconCard(
                icon = icon,
                onSelect = onSelectIcon
            )
        }
        item {
            // `item {}` content is a @Composable scope, so the resources resolve right here.
            InfoCard(
                title = stringResource(R.string.settings_appearance_panel_onboarding_title),
                body = stringResource(R.string.settings_appearance_panel_onboarding_body),
                action = stringResource(R.string.settings_appearance_panel_onboarding_action),
                onAction = onReplayOnboarding
            )
        }
    }
}

@Composable
private fun ChatBackgroundCard(
    state: SettingsChatBackgroundUiState,
    onOpen: () -> Unit
) {
    CardColumn {
        RuntimeCardHeader(
            icon = McaIcons.PhotoLibrary,
            title = stringResource(R.string.settings_appearance_panel_chat_background_title)
        )
        Text(
            stringResource(R.string.settings_appearance_panel_chat_background_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // Current stored level, stated honestly: the card never claims a picture is showing when the
        // global scope still resolves to the default theme.
        Text(
            if (state.global.imageUri.isNullOrBlank()) {
                stringResource(R.string.settings_appearance_panel_chat_background_global_default)
            } else {
                stringResource(R.string.settings_appearance_panel_chat_background_global_custom)
            },
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (state.assistant != null || state.session != null) {
            Text(
                stringResource(R.string.settings_appearance_panel_chat_background_overrides),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        McaButton(
            style = McaButtonStyle.Primary,
            enabled = !state.importing,
            onClick = onOpen
        ) {
            Text(stringResource(R.string.settings_appearance_panel_chat_background_action))
        }
        if (state.importing) {
            Text(
                stringResource(R.string.settings_appearance_panel_chat_background_importing),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ImageSlotCard(
    title: String,
    body: String,
    pickLabel: String,
    state: SettingsAppearanceImageUiState,
    onPick: () -> Unit,
    onClear: () -> Unit
) {
    CardColumn {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        McaWallpaperThumbnail(
            wallpaper = state.preview,
            modifier = Modifier
                .fillMaxWidth()
                .height(132.dp)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            McaButton(
                style = McaButtonStyle.Primary,
                enabled = !state.busy,
                onClick = onPick
            ) {
                Text(pickLabel)
            }
            Spacer(Modifier.width(8.dp))
            McaButton(
                style = McaButtonStyle.Outlined,
                enabled = state.hasImage && !state.busy,
                onClick = onClear
            ) {
                Text(stringResource(R.string.settings_appearance_panel_clear))
            }
        }
        if (state.busy) {
            Text(
                stringResource(R.string.settings_appearance_panel_processing_image),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        state.message?.takeIf { it.isNotBlank() }?.let { message ->
            Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun IconCard(
    icon: SettingsAppearanceIconUiState,
    onSelect: (McaAppIconVariant) -> Unit
) {
    CardColumn {
        RuntimeCardHeader(
            icon = McaIcons.AutoAwesome,
            title = stringResource(R.string.settings_appearance_panel_icon_title)
        )
        if (!icon.available) {
            Text(
                stringResource(R.string.settings_appearance_panel_icon_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return@CardColumn
        }
        Text(
            stringResource(R.string.settings_appearance_panel_icon_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        McaAppIconVariant.entries.forEach { variant ->
            McaButton(
                style = if (variant == icon.selected) McaButtonStyle.Tonal else McaButtonStyle.Outlined,
                enabled = !icon.busy && variant != icon.selected,
                onClick = { onSelect(variant) }
            ) {
                Text(
                    if (variant == icon.selected) {
                        stringResource(
                            R.string.settings_appearance_panel_icon_variant_current,
                            variant.label
                        )
                    } else {
                        variant.label
                    }
                )
            }
        }
        if (icon.busy) {
            Text(
                stringResource(R.string.settings_appearance_panel_icon_switching),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        icon.message?.takeIf { it.isNotBlank() }?.let { message ->
            Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun InfoCard(
    title: String,
    body: String,
    action: String? = null,
    onAction: (() -> Unit)? = null
) {
    CardColumn {
        RuntimeCardHeader(icon = McaIcons.Replay, title = title)
        Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (action != null && onAction != null) {
            McaButton(style = McaButtonStyle.Outlined, onClick = onAction) {
                Text(action)
            }
        }
    }
}

/** Shares the unified `McaShape.Card` + hairline + soft-glass card craft of [RuntimeSurfaceCard]. */
@Composable
private fun CardColumn(content: @Composable () -> Unit) {
    RuntimeSurfaceCard(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalSpacing = 10.dp
    ) {
        content()
    }
}
