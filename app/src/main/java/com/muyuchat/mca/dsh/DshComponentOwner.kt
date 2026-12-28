package com.muyuchat.mca.dsh

import android.app.Application
import android.net.Uri
import com.muyuchat.core.dsh.runtime.payload.DshComponent
import com.muyuchat.core.dsh.runtime.payload.DshComponentStore
import com.muyuchat.mca.GitHubAcceleratorProber
import com.muyuchat.mca.SharedPreferencesGitHubAcceleratorProbeCache
import com.muyuchat.mca.updateNetworkCost
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class DshComponentState(
    val loaded: Boolean = false,
    val usable: Boolean = false,
    val installed: String? = null,
    val previous: String? = null,
    val cached: Boolean = false,
    val closure: Boolean = false,
    val busy: Boolean = false,
    val downloading: Boolean = false,
    val progress: Int? = null,
    val message: String = "",
    val channel: String = "preview"
)

/** Serializes user operations across navigation and rotations. The runtime gate owns stop/start. */
internal class DshComponentOwner(
    private val app: Application,
    private val store: DshComponentStore,
    private val scope: CoroutineScope,
    private val hasClosure: () -> Boolean,
    private val backupBeforeSwitch: () -> Unit,
    private val change: suspend (() -> Unit) -> Unit
) {
    private val transfer = DshComponentTransfer(
        store,
        DshReleaseRoutes(
            GitHubAcceleratorProber(
                client = dshProbeClient(),
                cache = SharedPreferencesGitHubAcceleratorProbeCache(
                    app.getSharedPreferences("dsh_download_routes", android.content.Context.MODE_PRIVATE)
                ),
                networkCost = { updateNetworkCost(app) }
            )
        )
    )
    private val mutable = MutableStateFlow(DshComponentState())
    val state = mutable.asStateFlow()
    private var job: Job? = null
    private val changed = java.util.concurrent.atomic.AtomicBoolean()

    fun consumeRestart(): Boolean = changed.getAndSet(false)

    fun load() {
        if (!state.value.loaded) run("正在检查组件") { "" }
    }

    private fun refresh(message: String) {
        val item = store.current()
        val installed = store.installedManifest()
        val closure = hasClosure()
        mutable.value = DshComponentState(
            loaded = true,
            usable = installed != null || closure || store.hasBundledArchive(),
            installed = installed?.payloadVersion,
            previous = store.previous()?.manifest?.payloadVersion,
            cached = item != null,
            closure = closure,
            message = message,
            channel = item?.channel ?: state.value.channel
        )
    }

    @Synchronized
    private fun run(label: String, action: suspend () -> String) {
        if (job?.isCompleted == false) return
        mutable.update { it.copy(busy = true, message = label, progress = null) }
        job = scope.launch(Dispatchers.IO) {
            val result = try {
                action()
            } catch (cancelled: CancellationException) {
                "已暂停，重新下载同一版本可续传"
            } catch (error: Exception) {
                when (error) {
                    is IllegalArgumentException, is IllegalStateException ->
                        error.message?.takeIf { it.any { ch -> ch in '一'..'龥' } } ?: "组件格式错误或不兼容"
                    is java.io.IOException -> "读取中断，请检查网络、文件或剩余空间后重试"
                    else -> "组件验证失败，请使用官方签名包"
                }
            }
            runCatching { refresh(result) }.onFailure {
                mutable.value = DshComponentState(loaded = true, message = "无法读取组件状态，请重新检查安装文件")
            }
        }
    }

    fun check(base: String, channel: String) = run("正在检查更新") {
        val item = transfer.check(base, channel)
        val version = item.manifest.payloadVersion
        if (item.manifest.archiveSha256 == store.installedManifest()?.archiveSha256) "已是当前版本 · $version"
        else "可安装 $version · ${item.bytes / 1048576} MiB"
    }

    fun pause() {
        if (state.value.downloading) job?.cancel()
    }

    private fun percent(value: Int) {
        mutable.update { it.copy(progress = value, message = if (value == 100) "正在验证组件" else it.message) }
    }

    private suspend fun install(item: DshComponent, incoming: File? = null): String {
        currentCoroutineContext().ensureActive()
        mutable.update { it.copy(downloading = false, progress = null, message = "正在停止 DSH 并安装，请稍候") }
        change {
            changed.set(true)
            if (store.needsMigrationBackup(item)) {
                mutable.update { it.copy(message = "正在备份 DSH 配置和会话") }
                backupBeforeSwitch()
                mutable.update { it.copy(message = "备份已完成，正在安装组件") }
            }
            store.install(item, incoming)
        }
        return if (hasClosure()) "组件已就绪。已有独立运行版本，请在 DSH 控制台试跑并切换。"
        else "组件已安装，可进入 DSH"
    }

    fun download(base: String, channel: String) = run("正在获取签名清单") {
        mutable.update { it.copy(downloading = true) }
        val item = transfer.check(base, channel)
        val file = transfer.download(base, item, ::percent) { label ->
            mutable.update { it.copy(progress = null, message = label) }
        }
        install(item, file)
    }

    fun importPackage(uri: Uri) = run("正在导入组件") {
        try {
            val pair = requireNotNull(app.contentResolver.openInputStream(uri)).use {
                transfer.importPackage(it, ::percent)
            }
            install(pair.first, pair.second)
        } finally {
            store.importing().delete()
        }
    }

    fun repair() = run("正在校验本地组件") { install(requireNotNull(store.current())) }
    fun rollback() = run("正在校验上一版本") { install(requireNotNull(store.previous())) }

    fun uninstall() = run("正在移除组件") {
        check(!hasClosure()) { "请先在控制台退出已激活的独立版本" }
        change {
            changed.set(true)
            transfer.clearParts()
            store.uninstall()
        }
        "组件已移除，账号、会话和工作区已保留"
    }
}
