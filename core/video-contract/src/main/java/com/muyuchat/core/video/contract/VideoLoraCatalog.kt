package com.muyuchat.core.video.contract

/**
 * Pure platform-free metadata contract for built-in and user-imported LoRA weights.
 *
 * Universal device admission: [VideoLoraFamily] is advisory metadata inferred from header keys
 * only; it never hides or blocks loading on any device or chipset.
 */
enum class VideoLoraFamily(val id: String) {
    WAN22("wan22"),
    MINIMAX_H3("minimax_h3"),
    UNKNOWN("unknown"),
    ;

    companion object {
        fun fromId(raw: String?): VideoLoraFamily =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: UNKNOWN
    }
}

data class VideoLoraEntry(
    val id: String,
    val displayName: String,
    val family: VideoLoraFamily,
    val filePath: String,
    val sha256: String,
    val sizeBytes: Long,
    val triggerWords: String = "",
    val defaultWeight: Double = 0.75,
    val tensorCount: Int = 0,
    val hasAdalnProj: Boolean = false,
    val isBuiltIn: Boolean = false,
)

data class VideoLoraSelection(
    val id: String,
    val weight: Double = 0.75,
    val enabled: Boolean = true,
) {
    val clampedWeight: Double
        get() = if (weight.isFinite()) weight.coerceIn(0.0, MAX_UI_WEIGHT) else 0.75

    companion object {
        const val MAX_UI_WEIGHT = 1.5
    }
}

/**
 * Compact, dependency-free persistence codec for ordered custom LoRA selections stored in
 * preferences (`id|weight|enabled` separated by `~`, escaping `%`, `|`, `~`).
 */
object VideoLoraSelectionCodec {
    private const val RECORD_SEP = '~'
    private const val FIELD_SEP = '|'

    fun encode(selections: List<VideoLoraSelection>): String =
        selections.joinToString(RECORD_SEP.toString()) { sel ->
            listOf(
                escape(sel.id),
                sel.clampedWeight.toString(),
                if (sel.enabled) "1" else "0",
            ).joinToString(FIELD_SEP.toString())
        }

    fun decode(encoded: String?): List<VideoLoraSelection> {
        if (encoded.isNullOrBlank()) return emptyList()
        return encoded.split(RECORD_SEP).mapNotNull { record ->
            val parts = record.split(FIELD_SEP)
            if (parts.size < 3) return@mapNotNull null
            val id = unescape(parts[0]).takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val weight = parts[1].toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.75
            val enabled = parts[2] == "1"
            VideoLoraSelection(id = id, weight = weight.coerceIn(0.0, VideoLoraSelection.MAX_UI_WEIGHT), enabled = enabled)
        }
    }

    private fun escape(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '%' -> append("%25")
                '|' -> append("%7C")
                '~' -> append("%7E")
                else -> append(ch)
            }
        }
    }

    private fun unescape(raw: String): String = buildString(raw.length) {
        var i = 0
        while (i < raw.length) {
            if (raw[i] == '%' && i + 2 < raw.length) {
                val code = raw.substring(i + 1, i + 3)
                when (code.uppercase()) {
                    "25" -> append('%')
                    "7C" -> append('|')
                    "7E" -> append('~')
                    else -> append('%').append(code)
                }
                i += 3
            } else {
                append(raw[i])
                i += 1
            }
        }
    }
}
