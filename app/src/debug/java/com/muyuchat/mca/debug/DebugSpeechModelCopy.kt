package com.muyuchat.mca.debug

import com.muyuchat.mca.speech.OfflineSpeechSettingsProjection

/**
 * Debug 探针共用的设置卡片文案。
 *
 * 真机取证时探针打出的投影文本必须和正式设置页说的是同一句话；以前每个探针各抄一份，
 * 改一处忘一处就会让“日志里显示已安装”与“界面上显示未安装”同时成立。这里做唯一来源。
 *
 * 只存在于 `app/src/debug`：正式设置页的文案仍在 `:app` 的资源里由生产宿主解析后传入，
 * 这个对象不进入发布包。
 */
internal object DebugSpeechModelCopy {

    /** 与 `SettingsSpeechModelsCard` 的生产文案逐字同措辞。 */
    val settingsCard: OfflineSpeechSettingsProjection.Copy = OfflineSpeechSettingsProjection.Copy(
        systemEngine = "正在使用系统语音",
        offlineAsrPrefix = "离线输入",
        offlineTtsPrefix = "离线朗读",
        offlineBothPrefix = "离线输入 / 朗读",
        installedPrefix = "已安装",
        tierFallbackWarning = "所选档位未安装，当前使用",
        npuUnavailableNote = "该 NPU 模型当前无法启用：本机缺少可用的 QNN/HTP 运行库，" +
            "或安装包内的 sherpa-onnx 未编入 QNN 后端，语音输入将回落系统引擎。",
        unknownSize = "体积未知",
        cardTitle = "语音模型",
        emptyHint = "尚未安装任何离线模型，正在使用系统语音。",
        downloadLabel = "下载",
        deleteLabel = "删除",
        busyLabel = "下载中"
    )
}
