package com.muyuchat.mca.agent.projection

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Deterministic L0 local clock and date query matcher/answerer.
 *
 * Uses an explicit anchored allowlist instead of broad keyword matching so foreign timezones,
 * compound instructions, reminders, attachments, and references to files or chat history are
 * never swallowed by the device-clock shortcut. The exact same grammar is mirrored in Rust
 * `router::suggest` (`native/agent-kernel/crates/kernel/src/router/mod.rs`).
 */
internal object AgentClockQuery {

    const val MAX_QUERY_CODE_POINTS: Int = 80

    enum class ClockQueryKind {
        TIME,
        DATE,
        COUNTDOWN_TO_MIDNIGHT
    }

    enum class ClockLanguage {
        ZH,
        EN
    }

    data class ParsedClockQuery(
        val kinds: Set<ClockQueryKind>,
        val language: ClockLanguage
    )

    private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT)
    private val dateFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT)

    private val ZH_POLITE_PREFIXES = listOf(
        "请问一下", "请问", "麻烦问一下", "麻烦问下", "问一下", "问下",
        "能告诉我", "可以告诉我", "告诉我"
    )

    private val EN_POLITE_PREFIXES = listOf(
        "could you tell me ", "can you tell me ", "please tell me ",
        "tell me ", "please "
    )

    private val ZH_TIME_CLAUSES = setOf(
        "现在几点", "现在几点了", "现在几点钟", "现在几点钟了",
        "当前几点", "当前几点了", "当前几点钟", "当前几点钟了",
        "本地几点", "本地几点了", "本地现在几点", "本地现在几点了",
        "现在什么时间", "现在是什么时间", "现在时间", "现在时间是多少", "现在时间多少",
        "当前时间", "当前时间是多少", "当前时间多少",
        "本地时间", "本地时间是多少", "本地时间多少",
        "本地现在时间", "本地现在时间是多少",
        "现在几时", "现在几时了",
        "几点了", "几点钟了"
    )

    private val ZH_DATE_CLAUSES = setOf(
        "今天几号", "今天几号了", "今天是几号",
        "今天几月几号", "今天是几月几号", "今天几月几日", "今天是几月几日",
        "今天星期几", "今天是星期几", "今天周几", "今天是周几",
        "今天礼拜几", "今天是礼拜几",
        "今天日期", "今天日期是多少", "今天是什么日期",
        "今天的日期", "今天的日期是多少",
        "本地日期", "本地日期是多少",
        "当前日期", "当前日期是多少",
        "今天是哪一天", "今天几号星期几", "今天几月几号星期几"
    )

    private val ZH_COUNTDOWN_PREFIXES = listOf("距离", "离", "距")
    private val ZH_COUNTDOWN_TARGETS = listOf(
        "本地明天零点", "明天零点", "明天凌晨", "明日零点",
        "下一个零点", "下个零点", "本地零点", "明天", "零点"
    )
    private val ZH_COUNTDOWN_SUFFIXES = listOf(
        "还有多长时间", "还剩多长时间", "还有多久", "还剩多久", "有多久"
    )

    private val ZH_COUNTDOWN_CLAUSES: Set<String> = buildSet {
        for (p in ZH_COUNTDOWN_PREFIXES) {
            for (t in ZH_COUNTDOWN_TARGETS) {
                for (s in ZH_COUNTDOWN_SUFFIXES) {
                    add(p + t + s)
                }
            }
        }
    }

    private val EN_TIME_CLAUSES = setOf(
        "what time is it",
        "what time is it now",
        "what time is it right now",
        "what's the time",
        "whats the time",
        "what is the time",
        "what's the current time",
        "whats the current time",
        "what is the current time",
        "what's the local time",
        "whats the local time",
        "what is the local time",
        "what's the time now",
        "whats the time now",
        "what is the time now",
        "what's the device time",
        "whats the device time",
        "what is the device time",
        "current time",
        "local time",
        "time now",
        "device time"
    )

    private val EN_DATE_CLAUSES = setOf(
        "what date is it",
        "what date is it today",
        "what is the date",
        "what's the date",
        "whats the date",
        "what is today's date",
        "what's today's date",
        "what is todays date",
        "whats todays date",
        "today's date",
        "todays date",
        "current date",
        "local date",
        "what day is it",
        "what day is it today",
        "what day of the week is it",
        "what is the day today"
    )

    private val EN_COUNTDOWN_CLAUSES = setOf(
        "how long until midnight",
        "how long until local midnight",
        "how long until tomorrow",
        "how long till midnight",
        "how long till tomorrow",
        "time until midnight",
        "time until local midnight",
        "time until tomorrow",
        "time left until midnight",
        "time left until tomorrow",
        "how much time until midnight",
        "how much time until tomorrow"
    )

    private val CLAUSE_SEPARATORS = charArrayOf(
        '?', '\uFF1F', ',', '\uFF0C', '.', '\u3002', '!', '\uFF01', ';', '\uFF1B'
    )

    fun matches(text: String): Boolean = parse(text) != null

    fun parse(text: String): ParsedClockQuery? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.codePointCount(0, trimmed.length) > MAX_QUERY_CODE_POINTS) return null
        if (trimmed.any { it.code < 0x20 && it != '\t' && it != '\n' && it != '\r' }) return null

        val rawClauses = trimmed.split(*CLAUSE_SEPARATORS)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (rawClauses.isEmpty() || rawClauses.size > 2) return null

        val zhParsed = parseChinese(rawClauses)
        if (zhParsed != null) return zhParsed
        return parseEnglish(rawClauses)
    }

    fun answer(text: String, now: Instant, zone: ZoneId): String? {
        val parsed = parse(text) ?: return null
        val local = now.atZone(zone).withNano(0)
        val timeText = timeFormatter.format(local)
        val dateText = dateFormatter.format(local)
        val hasTime = ClockQueryKind.TIME in parsed.kinds
        val hasDate = ClockQueryKind.DATE in parsed.kinds
        val hasCountdown = ClockQueryKind.COUNTDOWN_TO_MIDNIGHT in parsed.kinds

        val countdownSeconds = if (hasCountdown) {
            val nextMidnight = local.toLocalDate().plusDays(1).atStartOfDay(zone)
            Duration.between(local, nextMidnight).seconds.coerceAtLeast(0L)
        } else {
            0L
        }
        val hours = countdownSeconds / 3600L
        val minutes = (countdownSeconds / 60L) % 60L
        val seconds = countdownSeconds % 60L

        return when (parsed.language) {
            ClockLanguage.ZH -> buildString {
                if (hasTime || hasCountdown) {
                    append("现在是设备当地时间 ").append(timeText)
                        .append("（").append(zone.id).append("）。")
                }
                if (hasDate) {
                    append("今天是 ").append(dateText)
                        .append("（").append(weekdayZh(local.dayOfWeek)).append("）")
                    if (!hasTime && !hasCountdown) {
                        append("（").append(zone.id).append("）")
                    }
                    append("。")
                }
                if (hasCountdown) {
                    append("距离明天零点还有 ")
                        .append(hours).append(" 小时 ")
                        .append(minutes).append(" 分 ")
                        .append(seconds).append(" 秒。")
                }
            }

            ClockLanguage.EN -> buildString {
                if (hasTime || hasCountdown) {
                    append("Current local device time is ").append(timeText)
                        .append(" (").append(zone.id).append(").")
                }
                if (hasDate) {
                    if (isNotEmpty()) append(' ')
                    append("Today's local date is ").append(dateText)
                        .append(" (").append(weekdayEn(local.dayOfWeek)).append(")")
                    if (!hasTime && !hasCountdown) {
                        append(" (").append(zone.id).append(")")
                    }
                    append('.')
                }
                if (hasCountdown) {
                    append(" Time until local midnight: ")
                        .append(hours).append(" hours ")
                        .append(minutes).append(" minutes ")
                        .append(seconds).append(" seconds.")
                }
            }
        }
    }

    private fun parseChinese(rawClauses: List<String>): ParsedClockQuery? {
        val kinds = LinkedHashSet<ClockQueryKind>()
        for ((index, clause) in rawClauses.withIndex()) {
            val compact = clause.filterNot(Char::isWhitespace)
            val stripped = if (index == 0) stripZhPrefix(compact) else compact
            if (stripped.isEmpty()) return null

            val directKind = classifyZhClause(stripped)
            if (directKind != null) {
                if (!kinds.add(directKind)) return null
                continue
            }
            // Allow single unpunctuated "TIME + COUNTDOWN" (e.g. "现在几点距离明天零点还有多久").
            if (rawClauses.size == 1) {
                val combined = splitZhTimeAndCountdown(stripped) ?: return null
                kinds.addAll(combined)
            } else {
                return null
            }
        }
        return if (kinds.isEmpty()) null else ParsedClockQuery(kinds, ClockLanguage.ZH)
    }

    private fun splitZhTimeAndCountdown(compact: String): List<ClockQueryKind>? {
        for (countdown in ZH_COUNTDOWN_CLAUSES) {
            if (compact.endsWith(countdown) && compact.length > countdown.length) {
                val prefix = compact.removeSuffix(countdown)
                if (prefix in ZH_TIME_CLAUSES) {
                    return listOf(ClockQueryKind.TIME, ClockQueryKind.COUNTDOWN_TO_MIDNIGHT)
                }
            }
        }
        return null
    }

    private fun classifyZhClause(compact: String): ClockQueryKind? = when (compact) {
        in ZH_TIME_CLAUSES -> ClockQueryKind.TIME
        in ZH_DATE_CLAUSES -> ClockQueryKind.DATE
        in ZH_COUNTDOWN_CLAUSES -> ClockQueryKind.COUNTDOWN_TO_MIDNIGHT
        else -> null
    }

    private fun stripZhPrefix(compact: String): String {
        for (prefix in ZH_POLITE_PREFIXES) {
            if (compact.startsWith(prefix)) {
                return compact.removePrefix(prefix)
            }
        }
        return compact
    }

    private fun parseEnglish(rawClauses: List<String>): ParsedClockQuery? {
        if (rawClauses.size == 1) {
            val normalized = normalizeEnglishClause(rawClauses[0])
            val andParts = normalized.split(" and ")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (andParts.size == 2) {
                return parseEnglishClauses(andParts)
            }
        }
        return parseEnglishClauses(rawClauses)
    }

    private fun parseEnglishClauses(rawClauses: List<String>): ParsedClockQuery? {
        val kinds = LinkedHashSet<ClockQueryKind>()
        for ((index, clause) in rawClauses.withIndex()) {
            val normalized = normalizeEnglishClause(clause)
            val stripped = if (index == 0) stripEnPrefix(normalized) else normalized
            if (stripped.isEmpty()) return null
            val kind = when (stripped) {
                in EN_TIME_CLAUSES -> ClockQueryKind.TIME
                in EN_DATE_CLAUSES -> ClockQueryKind.DATE
                in EN_COUNTDOWN_CLAUSES -> ClockQueryKind.COUNTDOWN_TO_MIDNIGHT
                else -> return null
            }
            if (!kinds.add(kind)) return null
        }
        return if (kinds.isEmpty()) null else ParsedClockQuery(kinds, ClockLanguage.EN)
    }

    private fun normalizeEnglishClause(raw: String): String {
        val builder = StringBuilder(raw.length)
        var pendingSpace = false
        for (ch in raw.trim().lowercase(Locale.ROOT)) {
            val mapped = when (ch) {
                '\u2019', '\u2018' -> '\''
                else -> ch
            }
            if (mapped.isWhitespace()) {
                pendingSpace = builder.isNotEmpty()
            } else {
                if (pendingSpace) builder.append(' ')
                pendingSpace = false
                builder.append(mapped)
            }
        }
        return builder.toString()
    }

    private fun stripEnPrefix(normalized: String): String {
        for (prefix in EN_POLITE_PREFIXES) {
            if (normalized.startsWith(prefix)) {
                return normalized.removePrefix(prefix).trimStart()
            }
        }
        return normalized
    }

    private fun weekdayZh(dayOfWeek: DayOfWeek): String = when (dayOfWeek) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
    }

    private fun weekdayEn(dayOfWeek: DayOfWeek): String = when (dayOfWeek) {
        DayOfWeek.MONDAY -> "Monday"
        DayOfWeek.TUESDAY -> "Tuesday"
        DayOfWeek.WEDNESDAY -> "Wednesday"
        DayOfWeek.THURSDAY -> "Thursday"
        DayOfWeek.FRIDAY -> "Friday"
        DayOfWeek.SATURDAY -> "Saturday"
        DayOfWeek.SUNDAY -> "Sunday"
    }
}
