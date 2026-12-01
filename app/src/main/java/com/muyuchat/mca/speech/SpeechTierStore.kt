package com.muyuchat.mca.speech

import android.content.Context
import com.muyuchat.core.modelstore.SpeechAsrTier

/**
 * 语音输入档位在偏好里的**唯一读写入口**（键见 [SpeechTierPreference.KEY]）。
 *
 * 编码规则与兜底语义都在 [SpeechTierPreference]：未知值回落默认档，绝不让应用起不来。
 * 这里多补一步“坏值写回规范值”：老版本可能写进枚举名或空白，若只读不修，每次启动都会
 * 重新解析同一份坏数据，而“档位只由本入口写”也就没有实际落点。
 *
 * 放 SharedPreferences 而不是数据类：档位只是口味偏好，跟模型文件无关；模型目录里有没有
 * 文件才是“能不能用离线”的唯一判据（见 `OfflineAsrSelection`）。
 */
internal class SpeechTierStore(context: Context) {

    private val preferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun read(): SpeechAsrTier {
        val raw = preferences.getString(SpeechTierPreference.KEY, null)
        val tier = SpeechTierPreference.fromWire(raw)
        // 缺键是全新安装，不写；写进的坏值（枚举名、空白、未知字符串）就地规范成 wireName。
        if (raw != null && raw != SpeechTierPreference.toWire(tier)) write(tier)
        return tier
    }

    fun write(tier: SpeechAsrTier) {
        preferences.edit()
            .putString(SpeechTierPreference.KEY, SpeechTierPreference.toWire(tier))
            .apply()
    }

    private companion object {
        /** 语音相关偏好的独立文件；改名字会让老用户的档位被静默重置。 */
        const val PREFS_NAME = "mca_speech"
    }
}
