package com.muyuchat.core.modelstore

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** 安装过程中可观察的进度：进度本身由调用方渲染，这里只给数字。 */
data class SpeechModelInstallProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val phase: Phase
) {
    enum class Phase { DOWNLOAD, EXTRACT, DONE }
}

/** 安装完成的模型：目录 + 体积 + 实际落盘的文件数。 */
data class SpeechModelInstallResult(
    val modelId: String,
    val directory: File,
    val fileCount: Int,
    val bytes: Long
)

/**
 * 下载 + 解包 + 落盘。
 *
 * **为什么是“临时目录 → 原子替换”。** 下载和解包都可能中途失败（断网、空间不足、归档被替换）。
 * 如果直接往最终目录里解，失败会留下一个“看起来装好了但缺文件”的目录，随后加载阶段报一个与人
 * 无关的错。这里的规则是：所有中间产物都落在同一父目录下的暂存位置，只有**完整性检查通过之后**
 * 才一次性替换最终目录；失败则只清暂存，最终目录保持原状（包括“之前没装”这个状态）。
 *
 * 这条路径不查询设备型号，也不因为芯片不同而拒绝下载：唯一允许的拒绝理由是具体的运行时条件
 * ——HTTP 失败、体积不符、归档越界、必需文件缺失。
 */
class SpeechModelInstaller(
    private val extractor: SpeechArchiveExtractor = SpeechArchiveExtractor(),
    private val client: OkHttpClient = defaultClient(),
    private val requiredFiles: (SpeechModelEntry) -> List<String> = SpeechModelStorage::requiredFilesFor,
    /**
     * **仅调试探针使用**：把下载地址指向宿主机上的本地 HTTP 服务（`adb reverse`）。
     *
     * 生产宿主永远不传（保持清单里的官方地址）；传 null 时行为与原来逐字节一致。
     * 只改“从哪拉取”，不改体积校验、解包、原子替换和续传语义。
     */
    private val downloadUrlOverride: String? = null,
    /**
     * **仅调试探针使用**：目标目录已经完整时也重新下载。
     *
     * 真机上要证明“下载 → 中断 → 续传 → 安装”这条链路，必须先有一次真实下载；生产宿主
     * 不传（已安装直接返回），因此用户点击“下载”的行为不变。
     */
    private val forceRedownload: Boolean = false
) {

    /**
     * 安装 [entry] 到 [root] 下。已安装则直接返回，不重复下载。
     *
     * @throws IOException 具体的失败原因（网络 / 体积 / 归档 / 缺文件），调用方直接展示。
     */
    fun install(
        root: File,
        entry: SpeechModelEntry,
        onProgress: (SpeechModelInstallProgress) -> Unit = {}
    ): SpeechModelInstallResult {
        val required = requiredFiles(entry)
        val finalDir = SpeechModelStorage.modelDir(root, entry)
        if (!forceRedownload && SpeechModelStorage.isInstalled(root, entry, required)) {
            return describe(entry, finalDir)
        }

        val stagingRoot = File(root, "${entry.id.lowercase(Locale.US)}.staging")
        val partial = File(root, "${entry.id.lowercase(Locale.US)}.part")
        stagingRoot.deleteRecursively()
        // 注意：**不要**在这里删 `.part`。残片是续传的唯一依据；上次被强杀/断网留下的
        // 字节数就是下一次 `Range: bytes=N-` 的起点。体积不符、服务端不支持 Range、416
        // 这些真正不能续的情况由 download() 自己清理。
        if (!root.isDirectory && !root.mkdirs()) throw IOException("cannot create $root")

        var downloadCompleted = false
        try {
            download(entry, partial, onProgress)
            downloadCompleted = true
            onProgress(SpeechModelInstallProgress(partial.length(), entry.sizeBytes, SpeechModelInstallProgress.Phase.EXTRACT))
            installFromArchive(partial, root, entry, stagingRoot, finalDir)
            partial.delete()
            onProgress(SpeechModelInstallProgress(0L, entry.sizeBytes, SpeechModelInstallProgress.Phase.DONE))
            return describe(entry, finalDir)
        } catch (error: Throwable) {
            // 失败只清暂存：最终目录要么是安装前的样子，要么不存在，绝不半新半旧。
            stagingRoot.deleteRecursively()
            // 下载段失败保留 `.part`，下次能续传；下载已完成却解包失败说明归档不可用，
            // 留着完整残片只会让重试继续读同一个坏包，必须删掉。
            if (downloadCompleted) partial.delete()
            val reason = classifyDownloadFailure(error)
            throw IOException("$reason: ${error.message}", error)
        }
    }

    /**
     * 从已下载的归档文件安装到 [finalDir]，中间落在 [stagingRoot]。
     *
     * 抽成独立入口是为了可测：网络那一段无法在单测里跑，但“解包 → 完整性检查 → 原子替换”
     * 这段逻辑才是真正会在坏包上出错的地方，必须能离线覆盖。
     */
    internal fun installFromArchive(
        archive: File,
        root: File,
        entry: SpeechModelEntry,
        stagingRoot: File = File(root, "${entry.id.lowercase(Locale.US)}.staging"),
        finalDir: File = SpeechModelStorage.modelDir(root, entry)
    ): SpeechModelInstallResult {
        val required = requiredFiles(entry)
        stagingRoot.deleteRecursively()
        stagingRoot.mkdirs()
        archive.inputStream().use { stream -> extractor.extractTarBz2(stream, stagingRoot) }

        val missing = required.filterNot { File(stagingRoot, it).let { f -> f.isFile && f.length() > 0 } }
        if (missing.isNotEmpty()) {
            stagingRoot.deleteRecursively()
            throw IOException("解包后缺少必需文件: ${missing.joinToString()}")
        }

        // 原子替换：旧目录整体让位给新目录，避免新旧文件混在一起。
        if (finalDir.exists()) finalDir.deleteRecursively()
        if (!stagingRoot.renameTo(finalDir)) {
            stagingRoot.copyRecursively(finalDir, overwrite = true)
            stagingRoot.deleteRecursively()
        }
        return describe(entry, finalDir)
    }

    /** 已安装模型的体积与文件数；未安装时返回 null，供设置页显示状态。 */
    fun installedResult(root: File, entry: SpeechModelEntry): SpeechModelInstallResult? {
        val dir = SpeechModelStorage.modelDir(root, entry)
        if (!SpeechModelStorage.isInstalled(root, entry, requiredFiles(entry))) return null
        return describe(entry, dir)
    }

    private fun describe(entry: SpeechModelEntry, dir: File): SpeechModelInstallResult {
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        return SpeechModelInstallResult(
            modelId = entry.id,
            directory = dir,
            fileCount = files.size,
            bytes = files.sumOf { it.length() }
        )
    }

    /**
     * 从已有的 `.part` 继续下载，而不是每次失败都从头开始。
     *
     * **体积口径。** 下载校验只能用 [SpeechModelEntry.archiveBytes]（归档字节数）；
     * [SpeechModelEntry.sizeBytes] 是解包后占用（例如 SenseVoice 228 MB），拿它校验下载
     * 必然在“体积不符”处失败。archiveBytes 未知时回落到服务端 `Content-Length`；两者都
     * 没有就跳过校验，而不是拿错的口径误判失败。
     *
     * 续传规则：
     * - 已下载字节数在 `(0, 已知归档总量)` 之间 → 发 `Range: bytes=N-`，服务端回 206 就追加；
     * - 服务端忽略 Range 回 200 → 从头写（不能追加，否则文件会重复内容）；
     * - 服务端回 416（范围不可满足）→ 从头写；
     * - `.part` 已经等于或超过已知归档总量 → 判定为脏文件，从头写。
     */
    private fun download(
        entry: SpeechModelEntry,
        partial: File,
        onProgress: (SpeechModelInstallProgress) -> Unit
    ) {
        val knownArchiveBytes = entry.archiveBytes.takeIf { it > 0L }
        val offset = resumeOffsetOf(partial, knownArchiveBytes ?: SpeechModelEntry.SIZE_UNKNOWN)
        // 调试探针可把地址指到宿主机本地服务；生产为 null，仍用清单里的官方地址。
        val url = downloadUrlOverride ?: entry.downloadUrl
        val builder = Request.Builder().url(url)
        if (offset > 0) builder.header("Range", "bytes=$offset-")
        client.newCall(builder.build()).execute().use { response: Response ->
            if (response.code == 416) {
                partial.delete()
                throw IOException("续传范围无效，请重试（已清理残片）: $url")
            }
            if (!response.isSuccessful) {
                throw IOException("下载失败 HTTP ${response.code}: $url")
            }
            val body = response.body ?: throw IOException("下载响应为空: $url")
            val appending = offset > 0 && response.code == 206
            val alreadyHave = if (appending) offset else 0L
            if (!appending && offset > 0) partial.delete()
            // 206 的 Content-Length 只是**本次剩余**字节；200 才是完整长度。所以只有把续传
            // 前缀加回去（见 expectedDownloadBytes）才得到归档总量。
            val declaredLength = body.contentLength()
            val expectedTotal = expectedDownloadBytes(knownArchiveBytes, declaredLength, alreadyHave)
            body.byteStream().use { input ->
                // 关键：206 续传必须**追加**写入。File.outputStream() 默认截断，会把已下载的
                // 前缀丢掉——磁盘上看着“续传了”，实际文件只有后半段，解包必然失败。
                java.io.FileOutputStream(partial, appending).use { output ->
                    copyWithProgress(input, output, expectedTotal ?: 0L, onProgress, alreadyHave)
                }
            }
            verifyDownloadedBytes(partial, expectedTotal)
        }
    }

    /**
     * 下载完成后应有的字节总数；`null` = 无法判定（跳过校验，而不是误判失败）。
     *
     * 优先级：清单 [SpeechModelEntry.archiveBytes]（最可信、离线可查）→ 服务端
     * `Content-Length`（续传时加回 [alreadyHave]，否则只算到“后半段”的长度）
     * → 未知。三者都没有时不能退回去拿解包体积来比。
     */
    internal fun expectedDownloadBytes(
        archiveBytes: Long?,
        declaredLength: Long,
        alreadyHave: Long
    ): Long? = when {
        archiveBytes != null && archiveBytes > 0L -> archiveBytes
        declaredLength > 0L -> declaredLength + alreadyHave
        else -> null
    }

    /**
     * 两个方向都拒绝，而且只在能算出总量时才判定：
     *
     * - 少于已知总量 = 截断（连接提前结束、服务端给的是残缺文件）→ 保留 `.part`，下次续传；
     * - 多于已知总量 = 脏残片（别的版本留下的、或重复追加）→ 明确失败，不当作成功。
     */
    private fun verifyDownloadedBytes(partial: File, expectedTotal: Long?) {
        if (expectedTotal == null || expectedTotal <= 0L) return
        val actual = partial.length()
        if (actual == expectedTotal) return
        if (actual < expectedTotal) {
            throw IOException("下载不完整: 预期 $expectedTotal 实际 $actual（残片已保留，下次可续传）")
        }
        throw IOException("体积不符: 预期 $expectedTotal 实际 $actual（残留字节多于已知总量）")
    }

    private fun copyWithProgress(
        input: InputStream,
        output: java.io.OutputStream,
        total: Long,
        onProgress: (SpeechModelInstallProgress) -> Unit,
        alreadyHave: Long = 0L
    ) {
        val buffer = ByteArray(256 * 1024)
        var downloaded = alreadyHave
        var lastReported = 0L
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
            downloaded += read
            // 每 1 MiB 报一次，避免高频回调把主线程压满。
            if (downloaded - lastReported >= 1024L * 1024L) {
                lastReported = downloaded
                onProgress(SpeechModelInstallProgress(downloaded, total, SpeechModelInstallProgress.Phase.DOWNLOAD))
            }
        }
        onProgress(SpeechModelInstallProgress(downloaded, total, SpeechModelInstallProgress.Phase.DOWNLOAD))
    }



    /**
     * 把下载失败分成「哪一段断了」。
     *
     * 真机上只写“timeout”毫无信息量：用户分不清是没网、DNS 挂了、服务器不理人，还是读到一半断流。
     * 这里按异常类型映射到阶段标签，让错误信息本身可排查；未知异常保留原始类型名，不做猜测。
     */
    internal fun classifyDownloadFailure(error: Throwable): String = when (error) {
        is java.net.UnknownHostException -> "DNS 解析失败"
        is java.net.ConnectException -> "连接服务器失败"
        is java.net.SocketTimeoutException -> "连接或读取超时"
        is java.io.InterruptedIOException -> "读取中断"
        is javax.net.ssl.SSLException -> "TLS 握手失败"
        is IOException -> "下载中断"
        else -> "未预期错误 ${error.javaClass.simpleName}"
    }
    /** 续传起点：.part 存在且小于预期体积时，从它的末尾继续。 */
    internal fun resumeOffsetOf(partial: File, expectedBytes: Long): Long {
        if (!partial.isFile) return 0L
        val length = partial.length()
        if (length <= 0L) return 0L
        if (expectedBytes > 0L && length >= expectedBytes) return 0L
        return length
    }
    private companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            // 大模型 + 慢网络：读超时给到 5 分钟，连接与整体调用不设短超时。
            .connectTimeout(30, TimeUnit.SECONDS)
            // 弱网实测出现过 0.22 KB/s：60 秒读超时会把「慢」误判成「断」。5 分钟覆盖抖动，仍能挡住死连接。
            .readTimeout(300, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()
    }
}
