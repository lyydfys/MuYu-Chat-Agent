package com.muyuchat.feature.agent.workspace.ui

import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.mcaGlassCardBorder
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaButton
import com.muyuchat.core.designsystem.McaButtonStyle
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassPageScope
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.mcaSoftGlassPageCanvas
import com.muyuchat.core.designsystem.mcaTopScrollEdgeFade

/**
 * Shared shell for the Agent settings lists (MCP / 技能 / 工具包 / 记忆空间 / 工作流).
 *
 * One quiet LazyColumn, the existing top-bar grid, 48dp targets and McaTheme roles only. The
 * caller supplies every list item so loading/empty/error handling stays visible in each screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AgentSettingsScaffold(
    title: String,
    listTestTag: String,
    backDescription: String,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    refreshEnabled: Boolean,
    modifier: Modifier = Modifier,
    embeddedInSettingsHost: Boolean = false,
    content: LazyListScope.() -> Unit
) {
    val listState = rememberLazyListState()
    val canScrollBackward by remember(listState) {
        derivedStateOf { listState.canScrollBackward }
    }
    McaSoftGlassPageScope {
        Box(
            modifier = modifier
                .fillMaxSize()
                .mcaSoftGlassPageCanvas()
        ) {
            Scaffold(
                modifier = Modifier.fillMaxSize(),
                containerColor = Color.Transparent,
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                topBar = {
                    if (!embeddedInSettingsHost) {
                        TopAppBar(
                            title = { Text(title, style = MaterialTheme.typography.titleMedium) },
                            expandedHeight = 52.dp,
                            windowInsets = WindowInsets(0, 0, 0, 0),
                            navigationIcon = {
                                McaIconButton(
                                    contentDescription = backDescription,
                                    onClick = onBack
                                ) {
                                    Icon(McaIcons.Back, contentDescription = null)
                                }
                            },
                            actions = {
                                McaButton(
                                    style = McaButtonStyle.Text,
                                    shape = ButtonDefaults.textShape,
                                    onClick = onRefresh,
                                    enabled = refreshEnabled,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Text("刷新")
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = Color.Transparent,
                                titleContentColor = MaterialTheme.colorScheme.onSurface
                            )
                        )
                    }
                }
            ) { innerPadding ->
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .mcaTopScrollEdgeFade(scrolled = canScrollBackward, fadeHeight = 16.dp)
                        .testTag(listTestTag),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    content()
                }
            }
        }
    }
}

/** Unified card container for every Agent settings item and overview entry. */
@Composable
internal fun AgentSettingsCard(
    modifier: Modifier = Modifier,
    highlighted: Boolean = false,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val softGlass = LocalMcaSoftGlassTheme.current
    val isDark = LocalMcaDarkTheme.current
    val cardShape = if (softGlass) McaShape.Card else RoundedCornerShape(16.dp)
    val containerColor = when {
        highlighted && softGlass -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (isDark) 0.34f else 0.48f)
        highlighted -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
        softGlass -> MaterialTheme.colorScheme.surface.copy(alpha = if (isDark) 0.78f else 0.84f)
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)
    }
    val border = when {
        highlighted -> BorderStroke(if (softGlass) 0.75.dp else 1.dp, MaterialTheme.colorScheme.primary.copy(alpha = if (softGlass) 0.42f else 0.55f))
        softGlass -> mcaGlassCardBorder()
        else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .mcaSoftGlass(cardShape, McaSoftGlassTier.Regular, sampleBackdrop = false),
        shape = cardShape,
        color = containerColor,
        border = border
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            content = content
        )
    }
}

@Composable
internal fun AgentSettingsEmptyState(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null
) {
    AgentSettingsCard(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 20.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (icon != null) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
internal fun AgentSettingsNote(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier.padding(top = 4.dp, bottom = 8.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
