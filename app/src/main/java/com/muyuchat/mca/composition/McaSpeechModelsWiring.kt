package com.muyuchat.mca.composition

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.muyuchat.core.modelstore.SpeechAsrTier
import com.muyuchat.core.modelstore.SpeechModelCatalog
import com.muyuchat.core.modelstore.SpeechModelInstallProgress
import com.muyuchat.feature.settings.SettingsSpeechModelsUiState
import com.muyuchat.mca.R
import com.muyuchat.mca.speech.KokoroVoices
import com.muyuchat.mca.speech.OfflineSpeechModelCoordinator
import com.muyuchat.mca.speech.OfflineSpeechSettingsProjection
import com.muyuchat.mca.speech.OfflineSpeechStatus
import com.muyuchat.mca.speech.QnnSpeechRuntime
import com.muyuchat.mca.speech.SPEECH_MODELS_DIR
import com.muyuchat.mca.speech.SpeechLanguage
import com.muyuchat.mca.speech.SpeechLanguagePreference
import com.muyuchat.mca.speech.SpeechLanguageStore
import com.muyuchat.mca.speech.SpeechTierPreference
import com.muyuchat.mca.speech.SpeechTierStore
import com.muyuchat.mca.speech.SpeechVoicePreference
import com.muyuchat.mca.speech.SpeechVoiceStore
import com.muyuchat.mca.speech.recommendedQnnHtpArch
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 设置页「语音模型」卡片的宿主接线。
 *
 * 打包成一个对象而不是三个散参数：调用点是 `McaSettingsTab`，它把 `state`/`viewModel` 原样
 * 传给设置页；新增的三个值都从这里取得，`MainActivity` 因此保持不动（它已贴着 800 行硬锁）。
 *
 * 职责边界：
 * - 状态**只是投影**：[OfflineSpeechModelCoordinator.status] 读磁盘，本层不持有任何“已安装”标记；
 * - 下载在 IO 线程执行，进度回传到这里再投影成卡片的百分比（`busyProgressPercent`）；
 * - 删除按任务约定同步执行（模型目录只有两三个条目，删除是 unlink，不是复制）；
 * - 音色（Kokoro `sid`）的唯一写入口是 [SpeechVoiceStore]；`onSelectVoice` 把界面回报的 id
 *   解析成 int 后落盘并重投影，下一次朗读（含试听）由朗读侧重新读取；
 * - 识别语言的唯一写入口是 [SpeechLanguageStore]；`onSelectLanguage` 落盘后重投影。语言
 *   同时参与“选了哪个模型”的决策，所以按键运行时与这里读的是同一个键
 *   （`McaVoiceInputPort` 每次按下重新读），不做第二份缓存；
 * - 文案全部来自 `:app` 的 `strings_app_speech_models.xml`，需求方不新增设置模块字面量，
 *   `settings-surface.golden.txt` 因此不需要改动。
 */
internal class McaSpeechModelsWiring(
    /** null 表示状态尚未读回（首帧）或读取失败；卡片由非 null 把守，与未接线时一致。 */
    val uiState: SettingsSpeechModelsUiState?,
    val onDownload: (String) -> Unit,
    val onDelete: (String) -> Unit,
    /** 档位切换（id 是 `SpeechAsrTier.wireName`）：写 `speech_asr_tier` 后重新投影状态。 */
    val onSelectTier: (String) -> Unit,
    /** 识别语言切换（id 是 `SpeechLanguage.wireName`）：写 `speech_asr_language` 后重新投影状态。 */
    val onSelectLanguage: (String) -> Unit,
    /** 音色切换（id 是十进制 `sid` 字符串）：写 `speech_tts_voice` 后重新投影状态。 */
    val onSelectVoice: (String) -> Unit,
    /** 试听当前音色；宿主未提供朗读端口时为空实现（投影会隐藏按钮）。 */
    val onPreviewVoice: () -> Unit
)

/**
 * 每次进入设置页重新读一遍档位与磁盘状态；`speechModels != null` 只决定卡片出不出，
 * 装/删之后通过 [revision] 触发重读，界面不保留第二份“已安装”判断。
 *
 * 下载任务的 owner 是应用外壳（`McaApp`）的组合作用域：`McaSettingsTab` 在 shell 里无条件调用，
 * 所以切到别的 tab **不会**取消下载；只有 Activity 重建或进程退出会取消。中断的 `.part`
 * 会保留，下次点下载按已下载字节续传——因此不为此新增无生命周期的进程级 scope。
 */
@Composable
internal fun rememberMcaSpeechModelsWiring(
    /**
     * 试听当前音色的动作（生产由 `McaSettingsTab` 用 `LocalChatSpeech` 传入，复用聊天朗读的
     * 同一个 `ChatTtsSpeaker`、音频焦点与打断逻辑）。null = 该宿主没有朗读端口，投影会把
     * 试听按钮设为不可见，而不是画一个点了没反应的按钮。
     */
    previewVoice: (() -> Unit)? = null
): McaSpeechModelsWiring {
    val context = LocalContext.current.applicationContext
    // QNN/HTP 后端只在这里解析一次：只做文件存在性判断（真正的字节扫描延迟到第一次用到），
    // 因此没装 NPU 模型的用户不付任何额外 IO。preferredHtpArch 只是排序推荐，不是放行条件。
    val preferredHtpArch = remember(context) { recommendedQnnHtpArch() }
    val qnn = remember(context, preferredHtpArch) { QnnSpeechRuntime.detect(context, preferredHtpArch) }
    val coordinator = remember(context, qnn) {
        OfflineSpeechModelCoordinator(
            root = File(context.filesDir, SPEECH_MODELS_DIR),
            qnn = qnn,
            preferredHtpArch = preferredHtpArch
        )
    }
    val tierStore = remember(context) { SpeechTierStore(context) }
    // 识别语言偏好：与档位/音色共用 mca_speech.xml；写入口只在这里（语音端口只读）。
    val languageStore = remember(context) { SpeechLanguageStore(context) }
    // 音色偏好：与档位共用 mca_speech.xml；写入口只在这里（朗读侧只读）。
    val voiceStore = remember(context) { SpeechVoiceStore(context) }
    val scope = rememberCoroutineScope()
    val copy = speechModelsCopy()
    val tierLabels = speechTierLabels()
    val voiceLabels = speechVoiceLabels()
    val languageLabels = speechLanguageLabels()

    var status by remember { mutableStateOf<OfflineSpeechStatus?>(null) }
    var busyModelId by remember { mutableStateOf<String?>(null) }
    var busyProgressPercent by remember { mutableStateOf<Int?>(null) }
    var revision by remember { mutableStateOf(0) }
    // null = 尚未读回偏好。首次读盘与状态扫描一起放进下面的 IO effect：合成（重组热路径）里不做
    // SharedPreferences 读盘，也不把“偏好还没读回来”伪装成默认值写回状态。
    var tier by remember { mutableStateOf<SpeechAsrTier?>(null) }
    var voice by remember { mutableStateOf<Int?>(null) }
    var language by remember { mutableStateOf<SpeechLanguage?>(null) }

    LaunchedEffect(coordinator, tier, voice, language, revision) {
        val resolvedTier = tier
        val resolvedVoice = voice
        val resolvedLanguage = language
        if (resolvedTier == null || resolvedVoice == null || resolvedLanguage == null) {
            val loaded = withContext(Dispatchers.IO) {
                Triple(tierStore.read(), voiceStore.read(), languageStore.read())
            }
            if (tier == null) tier = loaded.first
            if (voice == null) voice = loaded.second
            if (language == null) language = loaded.third
            return@LaunchedEffect
        }
        // 磁盘读取放 IO：模型目录可能在 /data 上，主线程不做文件系统遍历。
        // 语言参与模型选择（en 会排除中文专用模型），因此与档位一起重新投影。
        status = withContext(Dispatchers.IO) { coordinator.status(resolvedTier, resolvedLanguage) }
    }

    val uiState = status?.let { current ->
        OfflineSpeechSettingsProjection.project(
            status = current,
            copy = copy,
            busyModelId = busyModelId,
            busyProgressPercent = busyProgressPercent,
            tierLabels = tierLabels,
            qnn = qnn,
            voiceLabels = voiceLabels,
            selectedVoiceId = voice ?: KokoroVoices.DEFAULT_SPEAKER_ID,
            voicePreviewEnabled = previewVoice != null,
            // 语言文案同样全部来自 :app 资源；设置模块只画 chip。
            languageLabels = languageLabels
        )
    }

    val onDownload: (String) -> Unit = { id ->
        val entry = SpeechModelCatalog.entryById(id)
        if (entry != null && busyModelId == null) {
            busyModelId = id
            busyProgressPercent = null
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        var reported = -1
                        coordinator.install(entry) { progress ->
                            val percent = progress.downloadPercentOrNull()
                            if (percent != null && percent >= reported + PROGRESS_STEP) {
                                reported = percent
                                busyProgressPercent = percent
                            }
                        }
                    }
                    Log.i(TAG, "install ${entry.id} -> OK")
                } catch (cancelled: CancellationException) {
                    // 离开设置页取消下载：残片保留，交给下一次续传；不得当作失败吞掉取消。
                    Log.i(TAG, "install ${entry.id} -> cancelled")
                    throw cancelled
                } catch (error: Exception) {
                    // SpeechModelInstaller 已把网络/解包阶段写进 message，这里只补上模型身份。
                    Log.e(
                        TAG,
                        "install ${entry.id} -> FAIL ${error.javaClass.simpleName}: ${error.message}"
                    )
                } finally {
                    busyModelId = null
                    busyProgressPercent = null
                    revision++
                }
            }
        }
    }

    val onDelete: (String) -> Unit = { id ->
        val entry = SpeechModelCatalog.entryById(id)
        if (entry != null && busyModelId == null) {
            // 同步执行：整目录 + `.part`/`.staging` 一起删，删完立刻重读状态。
            val removed = coordinator.delete(entry)
            Log.i(TAG, "delete ${entry.id} -> $removed")
            revision++
        }
    }

    // 档位是口味偏好：先写持久化（唯一写入口 SpeechTierStore），再让上面的 effect 依新档位重投影。
    // 未知 id 由 SpeechTierPreference 的兜底语义处理（回落默认档），这里不额外判断。
    val onSelectTier: (String) -> Unit = { id ->
        val next = SpeechTierPreference.fromWire(id)
        if (next != tier) {
            tierStore.write(next)
            tier = next
            Log.i(TAG, "tier -> ${next.wireName}")
        }
    }

    // 语言偏好：未知 id（含大小写异常/枚举名）由 SpeechLanguagePreference 回落 auto，
    // 写入唯一入口后重投影；语音端口下一次按键读同一个键，因此不需要重建运行时。
    val onSelectLanguage: (String) -> Unit = { id ->
        val next = SpeechLanguagePreference.fromWire(id)
        if (next != language) {
            languageStore.write(next)
            language = next
            Log.i(TAG, "language -> ${next.wireName}")
        }
    }

    // 音色同样是口味偏好：未知/越界 id 由 SpeechVoicePreference 回落默认（zf_001，绝不含糊成 0）。
    // 写盘后更新 state；朗读侧在下一次 speak 时重新读同一个键，因此不需要重建朗读实例/模型。
    val onSelectVoice: (String) -> Unit = { id ->
        val next = SpeechVoicePreference.fromWire(id)
        if (next != voice) {
            voiceStore.write(next)
            voice = next
            Log.i(TAG, "voice -> sid=$next name=${KokoroVoices.name(next)}")
        }
    }
    val onPreviewVoice: () -> Unit = previewVoice ?: {}

    return McaSpeechModelsWiring(
        uiState = uiState,
        onDownload = onDownload,
        onDelete = onDelete,
        onSelectTier = onSelectTier,
        onSelectLanguage = onSelectLanguage,
        onSelectVoice = onSelectVoice,
        onPreviewVoice = onPreviewVoice
    )
}

/**
 * 卡片文案。`Copy` 是数据类而不是散字符串：漏一句是编译错误，不是界面上一行空白。
 * 这些句子都走 `R.string`，英文界面不会回退成中文。
 */
@Composable
private fun speechModelsCopy(): OfflineSpeechSettingsProjection.Copy =
    OfflineSpeechSettingsProjection.Copy(
        systemEngine = stringResource(R.string.speech_models_system_engine),
        offlineAsrPrefix = stringResource(R.string.speech_models_offline_asr_prefix),
        offlineTtsPrefix = stringResource(R.string.speech_models_offline_tts_prefix),
        offlineBothPrefix = stringResource(R.string.speech_models_offline_both_prefix),
        installedPrefix = stringResource(R.string.speech_models_installed_prefix),
        tierFallbackWarning = stringResource(R.string.speech_models_tier_fallback_warning),
        npuUnavailableNote = stringResource(R.string.speech_models_npu_unavailable_note),
        unknownSize = stringResource(R.string.speech_models_unknown_size),
        cardTitle = stringResource(R.string.speech_models_card_title),
        emptyHint = stringResource(R.string.speech_models_empty_hint),
        downloadLabel = stringResource(R.string.speech_models_download),
        deleteLabel = stringResource(R.string.speech_models_delete),
        busyLabel = stringResource(R.string.speech_models_busy)
    )

/**
 * 档位控件的标签。仍然是 `:app` 的资源：设置模块只画 chip，不加中文字面量。
 */
@Composable
private fun speechTierLabels(): OfflineSpeechSettingsProjection.TierLabels =
    OfflineSpeechSettingsProjection.TierLabels(
        fast = stringResource(R.string.speech_models_tier_fast),
        accurate = stringResource(R.string.speech_models_tier_accurate)
    )

/**
 * 音色选择区文案。与档位标签同一条规则：`:app` 解析资源，设置模块只画控件。
 *
 * `currentFormat` 的 `%1$s %2$s` 是「分组名 + 官方音色名」，由投影层格式化；中英文各自成句，
 * 不在这里拼中文。
 */
@Composable
private fun speechVoiceLabels(): OfflineSpeechSettingsProjection.VoiceLabels =
    OfflineSpeechSettingsProjection.VoiceLabels(
        title = stringResource(R.string.speech_models_voice_title),
        currentFormat = stringResource(R.string.speech_models_voice_current),
        preview = stringResource(R.string.speech_models_voice_preview),
        chineseFemale = stringResource(R.string.speech_models_voice_group_chinese_female),
        chineseMale = stringResource(R.string.speech_models_voice_group_chinese_male),
        englishFemale = stringResource(R.string.speech_models_voice_group_english_female),
        englishMale = stringResource(R.string.speech_models_voice_group_english_male),
        other = stringResource(R.string.speech_models_voice_group_other)
    )

/**
 * 识别语言选择区文案。与档位/音色标签同一条规则：`:app` 解析资源，设置模块只画 chip。
 *
 * `currentFormat` 的 `%1$s` 由投影层格式化（语言标签 / 跟随系统 / 自动判定说明），
 * 中英文各自成句，不在设置模块拼中文。
 */
@Composable
private fun speechLanguageLabels(): OfflineSpeechSettingsProjection.LanguageLabels =
    OfflineSpeechSettingsProjection.LanguageLabels(
        title = stringResource(R.string.speech_models_language_title),
        auto = stringResource(R.string.speech_models_language_auto),
        chinese = stringResource(R.string.speech_models_language_chinese),
        english = stringResource(R.string.speech_models_language_english),
        japanese = stringResource(R.string.speech_models_language_japanese),
        korean = stringResource(R.string.speech_models_language_korean),
        cantonese = stringResource(R.string.speech_models_language_cantonese),
        currentFormat = stringResource(R.string.speech_models_language_current),
        followSystem = stringResource(R.string.speech_models_language_follow_system),
        autoDetected = stringResource(R.string.speech_models_language_auto_detected)
    )

/**
 * 下载阶段的百分比。解包/收尾阶段没有公开进度，返回 null 让卡片继续显示“下载中”，
 * 不把“解包中”谎报成 100%。
 */
private fun SpeechModelInstallProgress.downloadPercentOrNull(): Int? =
    if (phase == SpeechModelInstallProgress.Phase.DOWNLOAD && totalBytes > 0L) {
        ((downloadedBytes * 100.0) / totalBytes.toDouble()).toInt().coerceIn(0, 100)
    } else {
        null
    }

private const val TAG = "MCA-SpeechModels"
private const val PROGRESS_STEP = 5
