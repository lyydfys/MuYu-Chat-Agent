package com.muyuchat.mca.speech

import android.content.Context
import android.os.Build
import com.muyuchat.core.deviceprofile.QnnRuntimeProfileSelector
import java.io.File

/**
 * 随包 sherpa-native 是否真的编入了 QNN 后端。
 *
 * **为什么读二进制而不是读常量。** 这个问题的答案只取决于**打包进 APK 的那个**
 * `libsherpa-onnx-jni.so`：`SHERPA_ONNX_ENABLE_QNN=OFF` 的构建会在
 * `offline-recognizer-impl.cc` 里编入一条拒绝文案（并在运行时 `SHERPA_ONNX_EXIT(-1)`），
 * 而 `ON` 的构建里那条文案不存在、反而会有 qnn 子目录的实现标识。把结论写成常量会在
 * “vendor 被回退成官方 AAR”之后谎报可用，并让按一下麦克风就静默退出进程。
 *
 * 因此这里对真实文件做一次字节扫描：命中实现标识且**未**命中拒绝文案才算编入。
 * 结果按 (路径, 体积, mtime) 缓存，一次按键最多付一次 6 MB 的顺序读。
 */
internal object SherpaQnnNativeProbe {

    /** 只有 `SHERPA_ONNX_ENABLE_QNN=ON` 的构建才有的实现侧标识（源码文件名）。 */
    internal const val QNN_IMPL_MARKER: String = "offline-zipformer-ctc-model-qnn.cc"

    /** `SHERPA_ONNX_ENABLE_QNN=OFF` 分支的编译期拒绝文案（命中即说明没编入）。 */
    internal const val QNN_REJECTION_MARKER: String =
        "Please rebuild sherpa-onnx with -DSHERPA_ONNX_ENABLE_QNN"

    private const val CHUNK_BYTES: Int = 1 shl 20

    private val resultCache = HashMap<String, Boolean>()

    /** 文件不存在 / 为空 / 含拒绝文案 → false。 */
    fun hasQnnBackend(file: File?): Boolean {
        if (file == null || !file.isFile || file.length() <= 0L) return false
        val key = "${file.absolutePath}|${file.length()}|${file.lastModified()}"
        synchronized(resultCache) { resultCache[key]?.let { return it } }
        val found = scan(file)
        synchronized(resultCache) { resultCache[key] = found }
        return found
    }

    private fun scan(file: File): Boolean {
        val impl = QNN_IMPL_MARKER.toByteArray(Charsets.US_ASCII)
        val rejection = QNN_REJECTION_MARKER.toByteArray(Charsets.US_ASCII)
        val overlap = maxOf(impl.size, rejection.size) - 1
        var sawImpl = false
        var sawRejection = false
        var carry = ByteArray(0)
        file.inputStream().use { stream ->
            val chunk = ByteArray(CHUNK_BYTES)
            while (true) {
                val read = stream.read(chunk)
                if (read <= 0) break
                val head = chunk.copyOf(read)
                val window = if (carry.isEmpty()) head else carry + head
                if (!sawImpl) sawImpl = window.containsAscii(impl)
                if (!sawRejection) sawRejection = window.containsAscii(rejection)
                if (sawRejection) return false
                carry = if (window.size > overlap) {
                    window.copyOfRange(window.size - overlap, window.size)
                } else {
                    window
                }
            }
        }
        return sawImpl
    }

    private fun ByteArray.containsAscii(needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > size) return false
        val last = size - needle.size
        for (start in 0..last) {
            var matched = true
            for (offset in needle.indices) {
                if (this[start + offset] != needle[offset]) {
                    matched = false
                    break
                }
            }
            if (matched) return true
        }
        return false
    }
}

/**
 * 本机可用的 QNN/HTP 语音后端（`libQnnHtp.so` + `libQnnSystem.so` 的真实路径）。
 *
 * 只描述“文件在哪、能不能真的交给 native”，**不携带任何机型/芯片判断**：
 * 全部判据都是磁盘上的真实文件 + 真实编入的后端。
 *
 * 选源顺序（先完整者优先）：
 * 1. `<filesDir>/qnn-speech-runtime/`：可选的私有暂存目录（例如把与编译头文件同版本
 *    的官方 QNN 2.40 运行库放进去）；存在完整的一套时优先，避免与图像通道的 QAIRT
 *    运行库混版本；
 * 2. `ApplicationInfo.nativeLibraryDir`：随包已有的 QAIRT 运行库（GenieX 打包的
 *    `libQnnHtp.so` / `libQnnSystem.so`，与 V79/V81 Stub/Skel 同一套）。
 *
 * 两者的 Stub/Skel 都由动态链接器按名字从 native lib 目录解析，因此不要把它们塞进
 * jniLibs（`packaging` 里已有同名 SONAME，会冲突）。
 */
class QnnSpeechRuntime private constructor(
    private val backendLib: File,
    private val systemLib: File,
    private val nativeJniLib: File,
    /** 供日志阅读的选源说明；不参与任何判定。 */
    val source: String
) {

    /** backend/system 运行库真的在盘上，且随包 native 真的编入了 QNN 后端。 */
    val isUsable: Boolean by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        backendLib.isFile && backendLib.length() > 0L &&
            systemLib.isFile && systemLib.length() > 0L &&
            SherpaQnnNativeProbe.hasQnnBackend(nativeJniLib)
    }

    val backendLibPath: String get() = backendLib.absolutePath

    val systemLibPath: String get() = systemLib.absolutePath

    /** 给探针/日志用的一行描述（不参与判定）。 */
    fun describe(): String = buildString {
        append("source=").append(source)
        append(" backend=").append(backendLibPath)
        append(" system=").append(systemLibPath)
        append(" nativeQnn=").append(SherpaQnnNativeProbe.hasQnnBackend(nativeJniLib))
        append(" usable=").append(isUsable)
    }

    companion object {
        /** 私有暂存目录名（相对 `filesDir`）。 */
        const val STAGED_DIR_NAME: String = "qnn-speech-runtime"

        private const val JNI_LIB: String = "libsherpa-onnx-jni.so"
        private const val BACKEND_LIB: String = "libQnnHtp.so"
        private const val SYSTEM_LIB: String = "libQnnSystem.so"

        /**
         * 生产入口：native lib 目录来自 `ApplicationInfo`；私有暂存目录可选。
         *
         * 只做**文件存在性**判断（廉价），真正的字节扫描延迟到 [isUsable] 第一次被读，
         * 这样没装 NPU 模型的用户不会为它付任何 IO。
         */
        fun detect(context: Context, preferredHtpArch: Int? = null): QnnSpeechRuntime? {
            val appInfo = context.applicationInfo
            val nativeDir = appInfo.nativeLibraryDir?.takeIf { it.isNotBlank() }?.let(::File)
            return detect(
                nativeLibraryDir = nativeDir,
                stagedDir = File(context.filesDir, STAGED_DIR_NAME),
                preferredHtpArch = preferredHtpArch
            )
        }

        /** 可单测入口：两处都是普通 [File]，不依赖 Android 运行时。 */
        fun detect(
            nativeLibraryDir: File?,
            stagedDir: File?,
            preferredHtpArch: Int? = null
        ): QnnSpeechRuntime? {
            val jni = nativeLibraryDir?.let { File(it, JNI_LIB) }
            if (jni == null || !jni.isFile) return null

            val candidates = buildList {
                if (stagedDir != null) add(stagedDir to "filesDir/$STAGED_DIR_NAME")
                if (nativeLibraryDir != null) add(nativeLibraryDir to "nativeLibraryDir")
            }
            val source = candidates.firstOrNull { (dir, _) ->
                resolveBackendLib(dir, preferredHtpArch) != null &&
                    File(dir, SYSTEM_LIB).let { it.isFile && it.length() > 0L }
            } ?: return null
            val backend = resolveBackendLib(source.first, preferredHtpArch) ?: return null

            return QnnSpeechRuntime(
                backendLib = backend,
                systemLib = File(source.first, SYSTEM_LIB),
                nativeJniLib = jni,
                source = source.second
            )
        }

        /**
         * backend 库的挑选顺序（全部是磁盘上的真实文件）：
         * 1. 与推荐 HTP 架构一致的**版本化 transport** `libQnnHtpV<arch>.so`（QAIRT 2.5x 的
         *    V79/V81 transport 与随包的 Skel/Stub 同一套，真机日志里的 DSP 加载路径由它决定）；
         * 2. 其它已存在的版本化 transport（架构未知时的兜底，仍然是文件事实）；
         * 3. 通用 `libQnnHtp.so`。
         *
         * 这仍然不是机型判断：调用方只是给一个**推荐**架构，文件不存在就按存在的那份继续。
         */
        private fun resolveBackendLib(dir: File, preferredHtpArch: Int?): File? {
            val versioned = dir.listFiles()
                .orEmpty()
                .filter { it.isFile && it.length() > 0L && VERSIONED_HTP.matches(it.name) }
            val preferred = preferredHtpArch?.let { arch ->
                versioned.firstOrNull { it.name == "libQnnHtpV${arch}.so" }
            }
            preferred?.let { return it }
            versioned.minByOrNull { it.name }?.let { return it }
            return File(dir, BACKEND_LIB).takeIf { it.isFile && it.length() > 0L }
        }

        private val VERSIONED_HTP: Regex = Regex("""^libQnnHtpV(\d+)\.so$""")
    }
}

/**
 * 设备期望的 HTP 架构（79 / 81 …），**仅用于把已安装变体排到前面**。
 *
 * `Build.SOC_MODEL` 在 Android 12+ 才有值；未知/不可用一律返回 null，调用方必须把它当作
 * “没有推荐”，仍然让 native 的真实加载结果决定成败。
 */
internal fun recommendedQnnHtpArch(): Int? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    // Build.SOC_MODEL 是字符串（例如 "SM8750P"/"SM8850"）；32 位整数形态由映射函数自行归一化。
    val socModel = Build.SOC_MODEL.trim()
    if (socModel.isEmpty()) return null
    return QnnRuntimeProfileSelector.htpArchVersionForChipsetCode(socModel)
}
