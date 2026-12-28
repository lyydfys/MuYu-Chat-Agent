package com.muyuchat.mca.dsh

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun DshComponentGate(
    owner: DshComponentOwner,
    modifier: Modifier,
    exit: () -> Unit,
    workspace: @Composable (() -> Unit) -> Unit
) {
    val state by owner.state.collectAsState()
    var manage by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(owner) { owner.load() }
    if (!state.loaded) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    if (state.usable && !manage && !state.busy) {
        workspace { manage = true }
        return
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            manage = true
            owner.importPackage(uri)
        }
    }
    var channel by rememberSaveable { mutableStateOf(state.channel) }
    var mirror by rememberSaveable { mutableStateOf("") }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    val base = mirror.takeIf { advanced && it.isNotBlank() } ?: DshComponentTransfer.OFFICIAL
    val back = { if (manage && state.usable && !state.busy) manage = false else exit() }
    BackHandler(onBack = back)
    Surface(modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            TextButton(onClick = exit) { Text("返回 MCA") }
            Text("DeepSeek Harness", style = MaterialTheme.typography.headlineMedium)
            Text("运行组件", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(state.installed ?: if (state.closure) "正在使用独立运行版本" else "尚未安装组件",
                        style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (state.closure) "组件安装后，请在控制台试跑并切换版本。"
                        else if (state.usable) "更换组件会停止当前 DSH，请先保存任务。会话和工作区将保留。"
                        else "仅首次使用需要安装。当前包约 210 MiB，建议预留 1.5 GiB 空间。安装后可离线启动。",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (state.message.isNotBlank()) Text(state.message)
                    if (state.busy) {
                        val value = state.progress
                        if (value != null) {
                            LinearProgressIndicator(progress = { value / 100f }, modifier = Modifier.fillMaxWidth())
                            Text("$value%")
                        } else LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (state.downloading) TextButton(onClick = owner::pause) { Text("暂停下载") }
                    }
                }
            }
            if (state.usable && !state.busy) {
                Button(onClick = { manage = false }, modifier = Modifier.fillMaxWidth()) { Text("进入 DSH") }
            }
            if (!state.busy) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilterChip(channel == "stable", { channel = "stable" }, { Text("稳定版") })
                    FilterChip(channel == "preview", { channel = "preview" }, { Text("预览版") })
                    TextButton(onClick = { manage = true; owner.check(base, channel) }) { Text("检查更新") }
                }
                if (advanced) OutlinedTextField(
                    value = mirror, onValueChange = { mirror = it }, singleLine = true,
                    label = { Text("HTTPS 镜像目录，留空使用 GitHub") }, modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { manage = true; owner.download(base, channel) },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (state.usable) "下载并更新" else "下载并安装") }
                OutlinedButton(
                    onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()
                ) { Text("从本地导入 .mcadsh") }
                TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "使用官方源" else "设置备用下载源") }
                if (state.cached) OutlinedButton(onClick = owner::repair) { Text("校验并修复组件") }
                state.previous?.let { version ->
                    OutlinedButton(onClick = owner::rollback) { Text("回退到 $version") }
                }
                if ((state.installed != null || state.cached) && !state.closure) {
                    TextButton(onClick = { confirm = true }) { Text("卸载组件", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("卸载 DSH 运行组件？") },
        text = { Text("将停止 DSH，删除组件及回退包。账号、会话、工作区和模型均保留。") },
        confirmButton = { TextButton(onClick = { confirm = false; owner.uninstall() }) { Text("确认卸载") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } }
    )
}
