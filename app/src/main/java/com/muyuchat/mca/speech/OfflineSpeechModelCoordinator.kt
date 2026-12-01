package com.muyuchat.mca.speech

import com.muyuchat.core.modelstore.SpeechAsrTier
import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelEntry
import com.muyuchat.core.modelstore.SpeechModelInstallProgress
import com.muyuchat.core.modelstore.SpeechModelInstallResult
import com.muyuchat.core.modelstore.SpeechModelInstaller
import com.muyuchat.core.modelstore.SpeechModelStorage
import java.io.File

/** 语音模型的私有目录名，与设置页、语音端口、debug 冒烟共用的唯一拼写。 */
internal const val SPEECH_MODELS_DIR: String = "speech-models"

/**
 * 设置页与语音端口共用的模型管理入口。
 *
 * 只做三件事：读状态、装、删。**不判断机型**，也不持有下载状态——下载进度由调用方在
 * [install] 的回调里渲染；删除是整目录删除，不留下半个模型让加载阶段读出一堆谜语。
 *
 * @param qnn 本机 QNN/HTP 语音后端；null 表示没有可用后端（NPU 条目仍可下载/安装/删除，
 *   但不会被投影成生效引擎）。
 * @param preferredHtpArch 设备期望的 HTP 架构，仅用于把匹配的 NPU 变体排在前面。
 */
class OfflineSpeechModelCoordinator(
    private val root: File,
    private val installer: SpeechModelInstaller = SpeechModelInstaller(),
    private val qnn: QnnSpeechRuntime? = null,
    private val preferredHtpArch: Int? = null
) {

    /**
     * 当前状态投影，供设置页渲染；一个模型都没装时两个引擎都会回落系统。
     *
     * @param language 用户的语言偏好；与按键路径同一份判据（[SpeechLanguage.acceptsScope]），
     *   因此 `en` 时卡片不会把中文专用流式模型/整段模型谎报成“正在使用”。
     */
    fun status(
        tier: SpeechAsrTier,
        language: SpeechLanguage = SpeechLanguage.AUTO
    ): OfflineSpeechStatus =
        OfflineSpeechStatus.from(
            tier = tier,
            installed = { entry -> installer.installedResult(root, entry) },
            // 与朗读运行时同源：只有完整目录 + 已验证 sherpa 配置才算“离线朗读真的可用”。
            ttsUsable = { entry -> OfflineTtsLaunchPlan.planFor(entry, root) != null },
            qnn = qnn,
            preferredHtpArch = preferredHtpArch,
            // 与端口同源：装上流式模型后，设置页“正在使用”要显示它（流式会优先接走按住路径）。
            // 语言同样传进去，否则 en 偏好下界面会声称中文流式模型生效，而按键实际上回落了。
            streamingUsable = { entry ->
                StreamingAsrLaunchPlan.planFor(entry, root, language) != null
            },
            language = language
        )

    fun install(
        entry: SpeechModelEntry,
        onProgress: (SpeechModelInstallProgress) -> Unit = {}
    ): SpeechModelInstallResult = installer.install(root, entry, onProgress)

    /**
     * 删除一个模型。
     *
     * @return true 表示删掉了（目录原先存在），false 表示本来就没装。
     *   删除后不再做任何清理动作：`installedResult` 会立刻变成 null，状态投影随之回落到系统引擎。
     */
    fun delete(entry: SpeechModelEntry): Boolean {
        val dir = SpeechModelStorage.modelDir(root, entry)
        val hadModel = dir.exists()
        if (hadModel) dir.deleteRecursively()
        // 连带清掉下载残片与暂存目录：否则用户“删除”之后磁盘上仍躺着一份 226 MB 的 .part，
        // 既占空间又会让下一次安装误以为可以续传（实际从未实现续传）。
        val key = entry.id.lowercase(java.util.Locale.US)
        File(root, "$key.part").delete()
        File(root, "$key.staging").deleteRecursively()
        return hadModel
    }

    /** 已安装的 ASR 模型；设置页用来告诉用户"还能选哪些"。 */
    fun installedAsr(): List<SpeechModelEntry> =
        SpeechModelCatalog.entries.filter { entry ->
            entry.kind == com.muyuchat.core.modelstore.SpeechModelKind.ASR &&
                installer.installedResult(root, entry) != null
        }
}
