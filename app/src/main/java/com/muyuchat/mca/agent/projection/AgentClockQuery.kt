package com.muyuchat.mca.agent.projection

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Entire, unambiguous clock questions only. Never consume a compound instruction or reminder. */
internal object AgentClockQuery {
    private val question = Regex("""(?:请问)?(?:现在|当前|本地)?(?:几点(?:钟)?了?|时间是?多少)(?:[？?，,。]?(?:距离|离|距)明天(?:零点|凌晨)?还(?:有|剩)多久)?[？?。]?""")
    private val formatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)

    fun matches(text: String): Boolean = text.length <= 60 && question.matches(text.filterNot(Char::isWhitespace))

    fun answer(text: String, now: Instant, zone: ZoneId): String? {
        if (!matches(text)) return null
        val local = now.atZone(zone).withNano(0)
        val current = "现在是设备当地时间 " + formatter.format(local) + "（" + zone.id + "）。"
        if ("明天" !in text.filterNot(Char::isWhitespace)) return current
        val midnight = local.toLocalDate().plusDays(1).atStartOfDay(zone)
        val seconds = Duration.between(local, midnight).seconds
        return current + "距离明天零点还有 " + (seconds / 3600) + " 小时 " +
            (seconds / 60 % 60) + " 分 " + (seconds % 60) + " 秒。"
    }
}
