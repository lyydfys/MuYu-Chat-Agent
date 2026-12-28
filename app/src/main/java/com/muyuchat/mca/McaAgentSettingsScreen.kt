package com.muyuchat.mca

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.projection.MediaProjectionManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.muyuchat.core.designsystem.LocalMcaDarkTheme
import com.muyuchat.core.designsystem.LocalMcaSoftGlassTheme
import com.muyuchat.core.designsystem.McaIconButton
import com.muyuchat.core.designsystem.McaIconSize
import com.muyuchat.core.designsystem.McaIcons
import com.muyuchat.core.designsystem.McaShape
import com.muyuchat.core.designsystem.McaSoftGlassPageScope
import com.muyuchat.core.designsystem.McaSoftGlassTier
import com.muyuchat.core.designsystem.mcaSoftGlass
import com.muyuchat.core.designsystem.mcaSoftGlassPageCanvas
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Agent 配置页。
 *
 * ## 为什么这一页必须自己铺背景
 *
 * `SwipeBackPage` 只提供滑入/返回手势的动效，**不画背景**；每个页面各自负责底。
 * Agent 配置此前把内容直接放进容器里，于是聊天页从底下透上来 —— 卡片、选项卡、正文
 * 全部叠在一起，看起来像渲染坏了。这一页的第一件事就是铺一块不透明的底。
 *
 * ## 版面顺序为什么是「页头 → 能力 → 配置」
 *
 * 用户来这一页通常是因为 **Agent 某一项做不到**。所以先回答"现在缺什么"
 * （[AgentCapabilityPanel]），再给出"配置什么"。把配置项放在能力之前，
 * 等于让人先翻一遍工具栏才找到那个没打开的开关。
 */
@Composable
internal fun AgentSettingsScreen(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier,
    onBack: () -> Unit,
    /** 页面是否可见。为真时重读三项能力状态，避免从菜单再次进入时显示旧快照。 */
    visible: Boolean = true,
    // ColumnScope：调用方要用 weight(1f) 让配置区占满剩余高度。
    workspace: @Composable ColumnScope.() -> Unit
) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val activity = remember(context) { context.findActivity() }

    var screenControlOn by remember { mutableStateOf(McaScreenAccess.isEnabled(context)) }
    var captureOn by remember { mutableStateOf(viewModel.isDshScreenCaptureGranted()) }
    var privilegeOn by remember { mutableStateOf(McaExternalPrivilegeAccess.isAuthorized()) }
    // 授权了不等于通道通了：真机上出现过外部特权服务在、权限在，但 rish 子进程拿不到输出。
    // 这里与工具用同一条探测，避免面板替系统撒谎。
    var privilegeProbed by remember { mutableStateOf(false) }
    // 内置特权通道的状态：既用于「特权通道」那一行的就绪判断，也用于下方引导卡。
    var embeddedState by remember {
        mutableStateOf<com.muyuchat.mca.priv.PrivChannelState>(
            com.muyuchat.mca.priv.PrivChannelState.Probing
        )
    }
    // 实际落盘的启动脚本路径：引导卡用它拼命令，避免印出shell读不到的路径。
    var embeddedScriptPath by remember { mutableStateOf<String?>(null) }
    var capabilitiesExpanded by remember { mutableStateOf(false) }
    var selectedSectionIndex by remember { mutableStateOf(0) }
    var showPrivDialog by remember { mutableStateOf(false) }
    var privDialogChecking by remember { mutableStateOf(false) }
    var privDialogFeedback by remember { mutableStateOf<String?>(null) }
    val coroutineScope = rememberCoroutineScope()
    val externalLaunchIntent = remember(context) {
        runCatching {
            context.packageManager.getLaunchIntentForPackage(EXTERNAL_PRIVILEGE_PACKAGE)
        }.getOrNull()
    }

    suspend fun refreshPrivilegeStates(): Pair<com.muyuchat.mca.priv.PrivChannelState, Boolean> {
        val embedded = withContext(Dispatchers.IO) {
            runCatching { com.muyuchat.mca.priv.McaPrivilegedChannelAccess.state(context) }
                .getOrDefault(com.muyuchat.mca.priv.PrivChannelState.Probing)
        }
        embeddedState = embedded
        embeddedScriptPath = com.muyuchat.mca.priv.McaPrivilegedChannelAccess.startScriptPath(context)
        val externalAuthorized = withContext(Dispatchers.IO) {
            runCatching { viewModel.probeVirtualScreenPrivilege() }.getOrDefault(privilegeOn)
        }
        privilegeProbed = true
        val ready = com.muyuchat.mca.priv.PrivChannelHints.satisfied(embedded, externalAuthorized)
        privilegeOn = ready
        return embedded to ready
    }

    fun triggerPrivilegeRecheck(updateDialogFeedback: Boolean) {
        if (privDialogChecking) return
        privDialogChecking = true
        coroutineScope.launch {
            try {
                val (_, ready) = refreshPrivilegeStates()
                if (updateDialogFeedback) {
                    privDialogFeedback = resources.getString(
                        if (ready) {
                            R.string.agent_privilege_dialog_recheck_ready
                        } else {
                            R.string.agent_privilege_dialog_recheck_still_waiting
                        }
                    )
                }
            } finally {
                privDialogChecking = false
            }
        }
    }

    // 授权是在**系统对话框**里完成的，回来时进程内的状态已经变了；
    // 不重读就会一直停在"未授权"，比不显示更误导。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                screenControlOn = McaScreenAccess.isEnabled(context)
                captureOn = viewModel.isDshScreenCaptureGranted()
                privilegeOn = McaExternalPrivilegeAccess.isAuthorized()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // 可见期间**持续**刷新能力状态。
    //
    // 只写 `LaunchedEffect(visible)` 是不够的：真机上发现本页在跨标签切换时**不会被销毁重建**，
    // 而 `visible` 也一直为真，于是 effect 不再触发，面板停在上一次的旧快照 ——
    // 用户明明去系统设置开了无障碍，回来仍显示「需要开启」。
    //
    // 两个读口（Settings.Secure 与授权标记）都是进程内廉价读，轮询成本可以忽略；
    // 外部特权服务探测要起 binder 调用，所以只在每次可见时做一次。
    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        var probe = true
        while (true) {
            screenControlOn = McaScreenAccess.isEnabled(context)
            captureOn = viewModel.isDshScreenCaptureGranted()

            // 内置通道状态**每轮都刷新**：用户可能刚在电脑上执行完启动命令。
            // 只刷一次的话卡片会永远停在「还差一步」——真机实测踩过这个坑。
            val embedded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { com.muyuchat.mca.priv.McaPrivilegedChannelAccess.state(context) }
                    .getOrDefault(com.muyuchat.mca.priv.PrivChannelState.Probing)
            }
            embeddedState = embedded
            embeddedScriptPath = com.muyuchat.mca.priv.McaPrivilegedChannelAccess.startScriptPath(context)

            // 外部特权服务的探测要起 binder 调用，只在首次可见时做一次；之后读进程内授权标记。
            val externalPrivilegeAuthorized = if (probe) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { viewModel.probeVirtualScreenPrivilege() }.getOrDefault(privilegeOn)
                }.also { privilegeProbed = true; probe = false }
            } else {
                McaExternalPrivilegeAccess.isAuthorized()
            }
            // 两条实现路径任一可用，这一项就算就绪 —— 必须每轮重算，否则通道刚起来时不会翻转。
            privilegeOn = com.muyuchat.mca.priv.PrivChannelHints.satisfied(embedded, externalPrivilegeAuthorized)
            kotlinx.coroutines.delay(CAPABILITY_REFRESH_INTERVAL_MILLIS)
        }
    }

    // 系统对话框的结果必须交回 ViewModel 在 IO 线程处理：`grantScreenCapture` 会让捕获服务
    // 在主线程收到 startForeground 回调并等它，主线程等会死锁（Android 14+ 直接杀掉待启动的捕获）。
    val captureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.onAgentScreenCaptureResult(result.resultCode, result.data)
        captureOn = viewModel.isDshScreenCaptureGranted()
    }
    val captureIntent = remember(context) {
        runCatching {
            context.getSystemService(MediaProjectionManager::class.java)
                ?.createScreenCaptureIntent()
        }.getOrNull()
    }

    McaSoftGlassPageScope {
        val softGlass = LocalMcaSoftGlassTheme.current
        Surface(
            modifier = modifier
                .fillMaxSize()
                .then(if (softGlass) Modifier.mcaSoftGlassPageCanvas() else Modifier),
            color = if (softGlass) Color.Transparent else MaterialTheme.colorScheme.background
        ) {
            Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
                PageHeader(onBack = onBack)
                AgentSettingsTopModeSwitcher(
                    selectedIndex = selectedSectionIndex,
                    capabilitiesAttentionNeeded = !screenControlOn || !privilegeOn,
                    onSelect = { selectedSectionIndex = it }
                )
                if (selectedSectionIndex == 0) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 24.dp)
                    ) {
                        com.muyuchat.feature.settings.AgentApprovalSettingsCard(
                            selected = viewModel.rememberAgentApprovalPreset(),
                            onSelect = viewModel::setAgentApprovalPreset,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                        AgentCapabilityPanel(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            footnote = stringResource(R.string.agent_capability_footnote),
                            expanded = capabilitiesExpanded,
                            onToggleExpanded = { capabilitiesExpanded = !capabilitiesExpanded },
                            rows = listOf(
                                CapabilityState(
                                    icon = McaIcons.Visibility,
                                    title = stringResource(R.string.agent_capability_screen_title),
                                    detail = if (screenControlOn) {
                                        stringResource(R.string.agent_capability_screen_ready)
                                    } else {
                                        stringResource(R.string.agent_capability_screen_missing)
                                    },
                                    ready = screenControlOn,
                                    actionLabel = stringResource(R.string.agent_capability_screen_action),
                                    onAction = { McaScreenAccess.openSettings(context) }
                                ),
                                // 特权通道排在截屏授权之前：它现在是隐藏屏的**唯一**前置条件，
                                // 用户最常缺的就是它。
                                CapabilityState(
                                    icon = McaIcons.Shield,
                                    title = stringResource(R.string.agent_capability_privilege_title),
                                    detail = when {
                                        privilegeOn -> stringResource(R.string.agent_capability_privilege_ready)
                                        // 已授权但探测失败：这才是真机上最常见的状态，说清楚该做什么。
                                        privilegeProbed && McaExternalPrivilegeAccess.isAuthorized() ->
                                            stringResource(R.string.agent_capability_privilege_stalled)
                                        else -> stringResource(R.string.agent_capability_privilege_missing)
                                    },
                                    ready = privilegeOn,
                                    actionLabel = stringResource(R.string.agent_capability_privilege_action),
                                    onAction = {
                                        val host = activity
                                        val externalAlive = McaExternalPrivilegeAccess.isBinderAlive()
                                        val externalAuth = McaExternalPrivilegeAccess.isAuthorized()
                                        when (
                                            PrivChannelActionResolver.resolveTapAction(
                                                embeddedState = embeddedState,
                                                externalBinderAlive = externalAlive,
                                                externalAuthorized = externalAuth
                                            )
                                        ) {
                                            PrivChannelTapAction.REQUEST_EXTERNAL_PERMISSION -> {
                                                if (host == null) {
                                                    privDialogFeedback = null
                                                    showPrivDialog = true
                                                } else {
                                                    val dispatched = McaExternalPrivilegeAccess.requestNow(host) { granted ->
                                                        coroutineScope.launch {
                                                            if (granted) {
                                                                triggerPrivilegeRecheck(updateDialogFeedback = false)
                                                            } else {
                                                                privDialogFeedback = resources.getString(
                                                                    R.string.agent_privilege_dialog_external_denied
                                                                )
                                                                showPrivDialog = true
                                                            }
                                                        }
                                                    }
                                                    if (!dispatched) {
                                                        privDialogFeedback = resources.getString(
                                                            R.string.agent_privilege_dialog_external_request_failed
                                                        )
                                                        showPrivDialog = true
                                                    }
                                                }
                                            }
                                            PrivChannelTapAction.OPEN_SETUP_DIALOG -> {
                                                privDialogFeedback = null
                                                showPrivDialog = true
                                            }
                                        }
                                    }
                                ),
                                // 隐藏屏改由特权通道承载后，截屏授权只剩 `device.screen` 截图在用。
                                // 放进就绪总数会让"缺一项"变成永久错觉，所以标成按需。
                                CapabilityState(
                                    icon = McaIcons.PhotoCamera,
                                    title = stringResource(R.string.agent_capability_capture_title),
                                    detail = if (captureOn) {
                                        stringResource(R.string.agent_capability_capture_ready)
                                    } else {
                                        stringResource(R.string.agent_capability_capture_missing)
                                    },
                                    ready = captureOn,
                                    actionLabel = stringResource(R.string.agent_capability_capture_action),
                                    onAction = { if (captureIntent != null) captureLauncher.launch(captureIntent) },
                                    optional = true
                                )
                            )
                        )
                        AnimatedVisibility(visible = capabilitiesExpanded) {
                            com.muyuchat.mca.PrivChannelGuideCard(
                                state = embeddedState,
                                scriptPath = embeddedScriptPath,
                                packageName = context.packageName,
                                onActivated = { triggerPrivilegeRecheck(updateDialogFeedback = false) },
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                            )
                        }
                        com.muyuchat.mca.overlay.live.AgentLiveCopilotSettingsCard(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }
                } else {
                    workspace()
                }
            }
        }
        if (showPrivDialog) {
            PrivChannelSetupDialog(
                embeddedState = embeddedState,
                scriptPath = embeddedScriptPath,
                packageName = context.packageName,
                privilegeReady = privilegeOn,
                externalBinderAlive = McaExternalPrivilegeAccess.isBinderAlive(),
                externalAuthorized = McaExternalPrivilegeAccess.isAuthorized(),
                externalLaunchIntent = externalLaunchIntent,
                hostActivity = activity,
                initialFeedback = privDialogFeedback,
                checking = privDialogChecking,
                onRecheck = { triggerPrivilegeRecheck(updateDialogFeedback = true) },
                onRequestExternal = {
                    val host = activity ?: return@PrivChannelSetupDialog
                    val dispatched = McaExternalPrivilegeAccess.requestNow(host) { granted ->
                        coroutineScope.launch {
                            if (granted) {
                                triggerPrivilegeRecheck(updateDialogFeedback = true)
                            } else {
                                privDialogFeedback = resources.getString(
                                    R.string.agent_privilege_dialog_external_denied
                                )
                            }
                        }
                    }
                    if (!dispatched) {
                        privDialogFeedback = resources.getString(
                            R.string.agent_privilege_dialog_external_request_failed
                        )
                    }
                },
                onLaunchExternalError = { message -> privDialogFeedback = message },
                onDismiss = {
                    showPrivDialog = false
                    privDialogFeedback = null
                }
            )
        }
    }
}

@Composable
private fun PageHeader(onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        McaIconButton(
            contentDescription = stringResource(R.string.agent_config_back),
            onClick = onBack,
            glyphSize = McaIconSize.L,
            tint = MaterialTheme.colorScheme.onSurface
        ) {
            Icon(
                imageVector = McaIcons.Back,
                contentDescription = null
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.agent_config_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(R.string.agent_config_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AgentSettingsTopModeSwitcher(
    selectedIndex: Int,
    capabilitiesAttentionNeeded: Boolean,
    onSelect: (Int) -> Unit
) {
    val tabs = listOf("基础与权限", "扩展与自动化")
    val softGlass = LocalMcaSoftGlassTheme.current
    val isDark = LocalMcaDarkTheme.current
    val trackShape = if (softGlass) McaShape.Capsule else RoundedCornerShape(14.dp)
    val tabShape = if (softGlass) McaShape.Capsule else RoundedCornerShape(10.dp)
    val trackBorder = if (softGlass) {
        BorderStroke(
            0.75.dp,
            if (isDark) MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.30f)
            else Color.White.copy(alpha = 0.84f)
        )
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .mcaSoftGlass(trackShape, McaSoftGlassTier.Regular, sampleBackdrop = false),
        shape = trackShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (softGlass) (if (isDark) 0.42f else 0.50f) else 0.5f),
        border = trackBorder
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            tabs.forEachIndexed { index, label ->
                val selected = selectedIndex == index
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(tabShape)
                        .selectable(selected = selected, role = Role.Tab) { onSelect(index) }
                        .then(
                            if (selected && softGlass) {
                                Modifier.mcaSoftGlass(tabShape, McaSoftGlassTier.Pill, sampleBackdrop = false)
                            } else {
                                Modifier
                            }
                        ),
                    shape = tabShape,
                    color = when {
                        selected && softGlass -> if (isDark) {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        } else {
                            MaterialTheme.colorScheme.surfaceBright.copy(alpha = 0.94f)
                        }
                        selected -> MaterialTheme.colorScheme.surface
                        else -> Color.Transparent
                    },
                    border = if (selected && softGlass) {
                        BorderStroke(
                            0.75.dp,
                            if (isDark) MaterialTheme.colorScheme.primary.copy(alpha = 0.32f)
                            else MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                        )
                    } else {
                        null
                    }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = when {
                                selected && softGlass -> MaterialTheme.colorScheme.primary
                                selected -> MaterialTheme.colorScheme.onSurface
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        if (index == 0 && capabilitiesAttentionNeeded) {
                            Spacer(Modifier.size(6.dp))
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.error)
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 能力面板在可见期间的刷新间隔。只读进程内状态，成本可忽略。 */
private const val CAPABILITY_REFRESH_INTERVAL_MILLIS = 1_500L
private const val EXTERNAL_PRIVILEGE_PACKAGE = "moe.shizuku.privileged.api"

/** 从 Compose 的 Context 找到宿主 Activity（系统授权对话框需要它）。 */
private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}
