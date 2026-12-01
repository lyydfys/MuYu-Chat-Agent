package com.muyuchat.mca.debug

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.muyuchat.core.modelstore.SpeechModelCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.muyuchat.core.modelstore.SpeechAsrTier
import com.muyuchat.feature.settings.SettingsSpeechModelsPreviewCard
import com.muyuchat.mca.speech.OfflineSpeechModelCoordinator
import com.muyuchat.mca.speech.OfflineSpeechSettingsProjection
import com.muyuchat.mca.speech.QnnSpeechRuntime
import com.muyuchat.mca.speech.recommendedQnnHtpArch
import java.io.File

/**
 * 真机验收用：把设置页「语音模型」卡片单独渲染出来。
 *
 * 必须是 [ComponentActivity] + `setContent {}`：`ComposeView.setContentView` 在普通 Activity 里
 * 没有可用的 lifecycle owner，界面不渲染（上一轮就是这样拿到了桌面截图）。
 *
 * 数据走真实链路（[OfflineSpeechModelCoordinator] + [OfflineSpeechSettingsProjection]），
 * 设备上装了什么就显示什么，不造假状态。只存在于 debug 源集。
 */
class SpeechModelsPreviewActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val rootFile = File(filesDir, "speech-models")
        val preferredHtpArch = recommendedQnnHtpArch()
        val qnn = QnnSpeechRuntime.detect(this, preferredHtpArch)
        Log.i(TAG, "qnn ${qnn?.describe() ?: "none"}")
        val status = OfflineSpeechModelCoordinator(rootFile, qnn = qnn, preferredHtpArch = preferredHtpArch)
            .status(SpeechAsrTier.FAST)
        val ui = OfflineSpeechSettingsProjection.project(status, copy, qnn = qnn)

        Log.i(
            TAG,
            "preview rows=${ui.rows.size} active=${ui.activeEngineText} " +
                "installed=${ui.rows.count { it.installed }}"
        )

        setContent {
            // 按钮必须真的落到 coordinator：预览页若只是空实现，就等于没有验证过
            // “下载/删除”这两条用户路径。状态用 Compose state 持有，装完立刻刷新。
            var current by remember { mutableStateOf(ui) }
            var busyId by remember { mutableStateOf<String?>(null) }
            val scope = rememberCoroutineScope()

            fun refresh() {
                current = OfflineSpeechSettingsProjection.project(
                    OfflineSpeechModelCoordinator(rootFile, qnn = qnn, preferredHtpArch = preferredHtpArch)
                        .status(SpeechAsrTier.FAST),
                    copy,
                    busyModelId = busyId,
                    qnn = qnn
                )
            }

            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(top = 48.dp)
                    ) {
                        SettingsSpeechModelsPreviewCard(
                            state = current,
                            onDownload = { id ->
                                val entry = SpeechModelCatalog.entryById(id) ?: return@SettingsSpeechModelsPreviewCard
                                busyId = id
                                refresh()
                                scope.launch(Dispatchers.IO) {
                                    val outcome = runCatching {
                                        OfflineSpeechModelCoordinator(rootFile, qnn = qnn, preferredHtpArch = preferredHtpArch)
                                            .install(entry)
                                    }.fold(onSuccess = { "OK ${it.bytes}" }, onFailure = { "FAIL ${it.message}" })
                                    Log.i(TAG, "install ${entry.id} -> $outcome")
                                    withContext(Dispatchers.Main) {
                                        busyId = null
                                        refresh()
                                    }
                                }
                            },
                            onDelete = { id ->
                                val entry = SpeechModelCatalog.entryById(id) ?: return@SettingsSpeechModelsPreviewCard
                                val removed = OfflineSpeechModelCoordinator(rootFile, qnn = qnn, preferredHtpArch = preferredHtpArch)
                                    .delete(entry)
                                Log.i(TAG, "delete ${entry.id} -> $removed")
                                refresh()
                            }
                        )
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "MCA-SPEECH-PREVIEW"

        /** 与设置页最终文案同措辞；唯一来源见 [DebugSpeechModelCopy]。 */
        val copy = DebugSpeechModelCopy.settingsCard
    }
}
