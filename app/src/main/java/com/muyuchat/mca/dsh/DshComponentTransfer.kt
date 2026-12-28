package com.muyuchat.mca.dsh

import com.muyuchat.core.dsh.runtime.payload.DshComponent
import com.muyuchat.core.dsh.runtime.payload.DshComponentStore
import com.muyuchat.mca.isTrustedGitHubDownloadUrl
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class DshComponentTransfer(
    private val store: DshComponentStore,
    private val routes: DshReleaseRoutes
) {
    private fun open(base: String, name: String, offset: Long = 0): HttpsURLConnection {
        var url = URL(base.trim().trimEnd('/') + "/" + name)
        val official = isTrustedGitHubDownloadUrl(url.toString())
        repeat(6) {
            if (official) require(isTrustedGitHubDownloadUrl(url.toString())) { "下载重定向地址不受信任" }
            require(url.protocol == "https" && url.userInfo == null && url.host.isNotBlank()) { "仅支持 HTTPS 下载源" }
            val connection = url.openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15000
                connection.readTimeout = 30000
                connection.setRequestProperty("Accept-Encoding", "identity")
                if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
                when (val status = connection.responseCode) {
                    200, 206 -> return connection
                    301, 302, 303, 307, 308 -> url = URL(url, requireNotNull(connection.getHeaderField("Location")))
                    404 -> error("此渠道尚未发布组件，请切换渠道或从本地导入")
                    else -> error("下载服务返回 HTTP $status")
                }
            } catch (error: Exception) {
                connection.disconnect()
                throw error
            }
            connection.disconnect()
        }
        error("重定向次数过多")
    }

    suspend fun check(base: String, channel: String): DshComponent {
        require(channel == "preview" || channel == "stable")
        val current = store.current()
        fun decode(stream: InputStream): DshComponent {
            val input = stream.buffered()
            val item = store.read(input)
            require(input.read() == -1 && item.channel == channel) { "更新渠道不匹配" }
            if (current != null && current.channel == channel) {
                require(item.revision > current.revision || item.id == current.id) { "更新清单过旧" }
            }
            return item
        }
        val sources = dshIndexSources(base)
        if (sources.first() == OFFICIAL) {
            return fetchDshIndex(sources, DshComponent::revision) {
                routes.readIndex("$it/$channel.index", ::decode)
            }
        }
        val connection = open(base, "$channel.index")
        return try {
            connection.inputStream.use(::decode)
        } finally {
            connection.disconnect()
        }
    }

    fun clearParts() = routes.discardOtherVersions(store.partial())

    suspend fun download(
        base: String,
        item: DshComponent,
        progress: (Int) -> Unit,
        status: (String) -> Unit
    ): File {
        val file = store.partial()
        routes.discardOtherVersions(file, item.id)
        if (base.trim().trimEnd('/') != OFFICIAL) {
            status("正在使用自定义下载源")
            return stream(base, item, progress)
        }
        status("正在测试组件下载线路")
        val lines = routes.ranked("$OFFICIAL/${item.id}.mcadsh")
        val range = lines.filter { it.supportsRange }
        if (range.isNotEmpty()) {
            status("正在多线路分片下载 · ${range.size} 条可用线路")
            try {
                routes.parallel(range, item.id, item.bytes, file, progress)
                item.verify(file)
                return file
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                // Never append a new stream to a complete but invalid assembly.
                if (file.length() >= item.bytes) file.delete()
            }
        }
        // Keep the direct origin last and always re-verify a completed fallback.
        val fallback = lines.filter { it.accelerator != null }.take(2) + lines.last()
        for (line in fallback.distinctBy { it.url }) {
            currentCoroutineContext().ensureActive()
            status(if (line.accelerator == null) "正在从 GitHub 直连下载" else "正在下载 · ${line.label}")
            try {
                val result = stream(line.url.substringBeforeLast('/'), item, progress)
                clearParts()
                return result
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (line.accelerator == null) throw failure
            }
        }
        error("暂无可用下载线路，请稍后重试")
    }

    private suspend fun stream(base: String, item: DshComponent, progress: (Int) -> Unit): File {
        val file = store.partial()
        val offset = runCatching {
            require(file.length() in item.headerBytes.toLong()..item.bytes)
            require(file.inputStream().use(store::read).id == item.id)
            file.length()
        }.getOrDefault(0L)
        if (offset < item.bytes) {
            val connection = open(base, item.id + ".mcadsh", offset)
            try {
                val start = if (connection.responseCode == 206) {
                    require(connection.getHeaderField("Content-Range") ==
                        "bytes $offset-${item.bytes - 1}/${item.bytes}") { "续传范围不符" }
                    offset
                } else 0L
                connection.inputStream.buffered().use { write(it, file, item, start, progress) }
            } finally {
                connection.disconnect()
            }
        }
        try {
            item.verify(file)
        } catch (error: Exception) {
            file.delete()
            throw error
        }
        return file
    }

    suspend fun importPackage(input: InputStream, progress: (Int) -> Unit): Pair<DshComponent, File> {
        val source = input.buffered(131072)
        source.mark(131072)
        val item = store.read(source)
        source.reset()
        val file = store.importing()
        write(source, file, item, 0, progress)
        item.verify(file)
        return item to file
    }

    private suspend fun write(
        input: InputStream, file: File, item: DshComponent, offset: Long, progress: (Int) -> Unit
    ) {
        var done = offset
        var last = -1
        FileOutputStream(file, offset != 0L).use { output ->
            val block = ByteArray(131072)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(block)
                if (count < 0) break
                done += count
                require(done <= item.bytes) { "组件超出声明的大小" }
                output.write(block, 0, count)
                val percent = (done * 100 / item.bytes).toInt()
                if (percent != last) {
                    progress(percent)
                    last = percent
                }
            }
            output.fd.sync()
        }
        check(done == item.bytes) { "组件不完整，请重试" }
    }

    companion object {
        const val OFFICIAL = "https://github.com/lyydfys/MuYu-Chat-Agent/releases/download/dsh-runtime"
    }
}
