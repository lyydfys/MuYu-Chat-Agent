package com.muyuchat.mca.agent.workflow

import com.muyuchat.core.agent.runtime.workflow.WorkflowSchedule
import com.muyuchat.core.agent.runtime.workflow.WorkflowScheduleCalculator
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 定时任务的条件门控（对标 Mika 的「变化量阈值」与「每天最多一次」）。
 *
 * 为什么需要独立文件：值演算本身是纯函数，必须能脱离 Android、WorkManager 与数据库单独测试；
 * 这里刻意不读存储、不看时钟，所有输入（候选时段、上次触发毫秒、上次观测值、当前观测值）
 * 都由调用方传入，因此同一份规则既能在触发链上做准入判断，也能在弹窗里做预览。
 *
 * 为什么不用 cron 表达式表达门控：门控不是"时间点"而是"这次时间点该不该真的执行"，
 * 它必须附加在既有 slot 上，且不能改变 slot 的 at-most-once 认领顺序——先判断门控，
 * 被拦下时不认领时段，下一个 tick 还能再判断一次。
 */
data class WorkflowScheduleGate(
    /**
     * 变化量阈值：|当前观测值 - 上次触发时的观测值| 必须 ≥ 该值才允许触发。
     * null 表示不做阈值判断（只可能启用"每天最多一次"）。
     */
    val deltaThreshold: Double? = null,
    /** 每天最多一次：同一调度时区的同一自然日内最多真正触发一次。 */
    val atMostOncePerDay: Boolean = false
) {
    init {
        // 阈值必须是有限正数：0 会把门控退化成"每次都能过"，负值/NaN/Infinity 无法解释，
        // 与其在触发路径上产生难以定位的异常行为，不如在构造时直接拒绝。
        require(deltaThreshold == null || deltaThreshold.isFinite() && deltaThreshold > 0.0) {
            "schedule gate deltaThreshold must be a finite positive number"
        }
    }

    val enabled: Boolean get() = deltaThreshold != null || atMostOncePerDay
}

/** 不可触发的可解释原因；UI 侧用稳定 code 映射本地化文案，域层不持有任何界面字符串。 */
enum class WorkflowScheduleGateReason(val code: String) {
    /** 没有可用观测值：明确不可触发，绝不按"没变化所以放行"处理。 */
    NO_OBSERVATION("gate_no_observation"),

    /** 观测值不是有限数（NaN/Infinity/投影失败）：同样明确不可触发。 */
    INVALID_OBSERVATION("gate_invalid_observation"),

    /** 有观测值但变化量不足阈值。 */
    BELOW_THRESHOLD("gate_below_threshold"),

    /** 同一自然日内已经触发过一次。 */
    ALREADY_FIRED_TODAY("gate_already_fired_today")
}

/** 门控判定结果。 */
sealed interface WorkflowScheduleGateDecision {
    /**
     * 允许触发。
     * [establishesBaseline] 为真表示此前没有阈值基准（从未触发过），本次触发同时把当前观测值
     * 记为下一次比较的基准；否则下一次比较仍沿用既有基准。
     */
    data class Allow(val establishesBaseline: Boolean = false) : WorkflowScheduleGateDecision

    data class Block(val reason: WorkflowScheduleGateReason) : WorkflowScheduleGateDecision
}

/**
 * 门控的唯一判定入口。
 *
 * 判断顺序（顺序本身是语义，不能随意调换）：
 * 1. 未配置门控 → 放行，保持既有"到点即触发"行为（老计划的兼容路径）；
 * 2. 每天最多一次：与上次真正触发的本地日期相同 → 拦下；
 * 3. 阈值门控：无观测值/观测值非法 → 拦下并给出原因；无历史基准 → 放行并建立基准；
 *    变化量不足 → 拦下。
 *
 * 为什么"没有历史基准就放行"：阈值语义是"与上次触发时相比"，没有上次触发就没有比较对象，
 * 若此时拒绝，计划会永远无法首次触发；作者选择让首次触发建立基准，并在返回值里显式标注，
 * 使调用方可以把基准持久化下来。
 */
object WorkflowScheduleGateEvaluator {

    fun evaluate(
        gate: WorkflowScheduleGate?,
        candidateMillis: Long,
        zone: ZoneId,
        observedValue: Double?,
        lastFiredMillis: Long?,
        lastObservedAtFire: Double?
    ): WorkflowScheduleGateDecision {
        if (gate == null || !gate.enabled) return WorkflowScheduleGateDecision.Allow()

        if (gate.atMostOncePerDay && lastFiredMillis != null) {
            val firedDate = localDate(lastFiredMillis, zone)
            val candidateDate = localDate(candidateMillis, zone)
            if (firedDate == candidateDate) {
                return WorkflowScheduleGateDecision.Block(
                    WorkflowScheduleGateReason.ALREADY_FIRED_TODAY
                )
            }
        }

        val threshold = gate.deltaThreshold ?: return WorkflowScheduleGateDecision.Allow()
        if (observedValue == null) {
            return WorkflowScheduleGateDecision.Block(WorkflowScheduleGateReason.NO_OBSERVATION)
        }
        if (!observedValue.isFinite()) {
            return WorkflowScheduleGateDecision.Block(WorkflowScheduleGateReason.INVALID_OBSERVATION)
        }
        if (lastObservedAtFire == null || !lastObservedAtFire.isFinite()) {
            return WorkflowScheduleGateDecision.Allow(establishesBaseline = true)
        }
        val delta = kotlin.math.abs(observedValue - lastObservedAtFire)
        return if (delta >= threshold) {
            WorkflowScheduleGateDecision.Allow()
        } else {
            WorkflowScheduleGateDecision.Block(WorkflowScheduleGateReason.BELOW_THRESHOLD)
        }
    }

    /** 一个计划的自然日按它自己的时区切分；区间型计划没有时区，退回调用方提供的时区。 */
    fun zoneOf(schedule: WorkflowSchedule, fallback: ZoneId): ZoneId = when (schedule) {
        is WorkflowSchedule.Daily -> schedule.zone
        is WorkflowSchedule.Weekly -> schedule.zone
        is WorkflowSchedule.Interval -> fallback
    }

    fun localDate(millis: Long, zone: ZoneId): LocalDate =
        Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
}

/**
 * 阈值文本解析。弹窗里它是一个可选输入框：留空表示不启用阈值门控，而不是"阈值 0"。
 *
 * 为什么在域层解析：宿主是唯一权威校验点（契约注释已声明"宿主会再校验一次"），
 * UI 的内联提示只是提前反馈；两条路径用同一套数字语义，避免"界面允许但保存被拒"的错位。
 */
sealed interface WorkflowScheduleGateThresholdParse {
    /** 留空：用户没有启用变化量门控。 */
    data object Disabled : WorkflowScheduleGateThresholdParse

    data class Accepted(val threshold: Double) : WorkflowScheduleGateThresholdParse

    /** 畸形输入（非数字、0、负数、NaN、Infinity）。 */
    data class Invalid(val code: String) : WorkflowScheduleGateThresholdParse
}

object WorkflowScheduleGateParser {
    const val CODE_THRESHOLD_INVALID = "WF_SCHEDULE_GATE_THRESHOLD_INVALID"

    fun parseThreshold(text: String?): WorkflowScheduleGateThresholdParse {
        val trimmed = text?.trim().orEmpty()
        if (trimmed.isEmpty()) return WorkflowScheduleGateThresholdParse.Disabled
        val value = trimmed.toDoubleOrNull()
            ?: return WorkflowScheduleGateThresholdParse.Invalid(CODE_THRESHOLD_INVALID)
        if (!value.isFinite() || value <= 0.0) {
            return WorkflowScheduleGateThresholdParse.Invalid(CODE_THRESHOLD_INVALID)
        }
        return WorkflowScheduleGateThresholdParse.Accepted(value)
    }
}

/**
 * 「下次三次触发时间」纯预览。
 *
 * 与计算器（core/agent-runtime，本任务只读复用）的关系：这里不重新实现调度算术，
 * 只在它的严格递增序列上迭代三次，避免出现第二套 DST/跨天语义。
 *
 * 每天最多一次的门控会让"每 60 分钟"这类计划里同一天的后续时段根本不会执行，
 * 因此预览必须按门控折叠：取每个自然日的第一次候选后跳到该日结束后继续找。
 * 阈值门控无法预览（未来观测值未知），预览只承诺"计划到期的时间点"，不承诺一定执行，
 * 这一限制在弹窗文案里明说。
 */
object WorkflowScheduleOccurrencePreview {
    const val COUNT = 3

    /** 防御性上限：即使门控折叠，也不允许预览循环无界增长。 */
    private const val MAX_STEPS = COUNT * 8

    fun nextThree(
        schedule: WorkflowSchedule,
        afterMillis: Long,
        zone: ZoneId,
        gate: WorkflowScheduleGate? = null,
        lastFiredMillis: Long? = null
    ): List<Long> {
        val out = ArrayList<Long>(COUNT)
        var cursor = afterMillis
        repeat(MAX_STEPS) {
            if (out.size >= COUNT) return out
            val next = WorkflowScheduleCalculator.nextOccurrence(schedule, cursor) ?: return out
            val oncePerDay = gate?.atMostOncePerDay == true
            if (oncePerDay && lastFiredMillis != null &&
                WorkflowScheduleGateEvaluator.localDate(lastFiredMillis, zone) ==
                WorkflowScheduleGateEvaluator.localDate(next, zone)
            ) {
                // 该日已经触发过：整天跳过去，而不是逐个时段空转。
                cursor = skipToNextDay(next, zone)
                return@repeat
            }
            out += next
            // 每天最多一次：候选被采纳后，同一天不再有第二个可执行时段。
            cursor = if (oncePerDay) skipToNextDay(next, zone) else next
        }
        return out
    }

    /**
     * 跳到下一个自然日之前的那一刻（毫秒）。
     *
     * 为什么是"午夜前 1 毫秒"而不是"次日 0 点"：计算器的语义是"严格晚于给定时刻"，
     * 若直接把游标放在次日 0 点，次日的第一个时段（例如整点桶正好是 00:00）会被跳过，
     * 预览与实际执行都会平白推迟一天里的第一个时段。
     */
    private fun skipToNextDay(millis: Long, zone: ZoneId): Long =
        WorkflowScheduleGateEvaluator.localDate(millis, zone)
            .plusDays(1)
            .atStartOfDay(zone)
            .toInstant()
            .toEpochMilli() - 1L
}
