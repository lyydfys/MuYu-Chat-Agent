package com.muyuchat.mca

import org.json.JSONObject

/**
 * SP-UPDATE-COLD: the cold-list policy of the accelerator probe.
 *
 * ## Why a cold list
 *
 * A real device run showed that several catalog lines are simply dead (connection refused, TLS
 * failure, HTTP 403). Measuring all 19 lines on every sweep spent a large part of the 15 s budget
 * on lines that had never answered, so the lines that *could* answer were measured late or not at
 * all. The cold list remembers a line that failed repeatedly and stops spending budget on it.
 *
 * ## State model
 *
 * One persisted record per catalog host: `streak` = consecutive failures, `lastFailAtMillis` =
 * wall-clock time of the last failure. A **success of either channel** resets the line (the record
 * is removed), because "this line works" is what the user cares about; the two channels are still
 * measured and ranked separately.
 *
 * A line is **cold** when `streak >= threshold` (3) and the last failure is younger than the
 * cooldown (6 h). A cold line is skipped by [GitHubAcceleratorProbeMode.QUICK]. Once the cooldown
 * expires the next QUICK sweep puts it back in the hot pool for exactly one trial: if the trial
 * fails, `lastFailAtMillis` is refreshed and the line is cold again; if it succeeds the record is
 * removed. This file is pure logic only -- the prober owns the requests, the preferences and the
 * write-back; the log lines are emitted there so "skip / revive" is never silent.
 *
 * ## Persisted shape
 *
 * `mca_app_updates_v1` -> `accelerator_failure_v1`:
 *
 * ```json
 * {"version":1,"entries":{
 *   "ghproxy.net":{"streak":3,"lastFailAt":1720000000000},
 *   "git.yylx.win":{"streak":1,"lastFailAt":1720000001000}
 * }}
 * ```
 *
 * The codec keeps only catalog hosts, clamps bad numbers and returns an empty record set for
 * anything unreadable, so a corrupt preference can never crash the update flow.
 */

/** Preference key (same `mca_app_updates_v1` file as the rest of the update state). */
internal const val GITHUB_ACCELERATOR_FAILURE_RECORDS_KEY = "accelerator_failure_v1"

/** Consecutive measured failures that move a line to the cold list. */
internal const val GITHUB_ACCELERATOR_COLD_STREAK_THRESHOLD = 3

/** How long a cold line stays out of QUICK sweeps before one trial is allowed again. */
internal const val GITHUB_ACCELERATOR_COLD_COOLDOWN_MS = 6L * 60L * 60L * 1000L

/**
 * Budget of a DEEP sweep. Production's QUICK sweep keeps its 15 s budget; an explicit deep scan is
 * capped separately so reviving cold lines can never occupy the flow indefinitely.
 */
internal const val GITHUB_ACCELERATOR_DEEP_TIMEOUT_MS = 20_000L

private const val GITHUB_ACCELERATOR_FAILURE_RECORDS_VERSION = 1
private const val GITHUB_ACCELERATOR_MAX_STREAK = 1_000

private val GITHUB_ACCELERATOR_BY_HOST: Map<String, GitHubAccelerator> =
    GITHUB_ACCELERATORS.associateBy(GitHubAccelerator::host)

/** Selection mode of one sweep. QUICK is the normal budgeted sweep; DEEP is the explicit scan. */
internal enum class GitHubAcceleratorProbeMode { QUICK, DEEP }

/** One line's consecutive-failure state; zero-streak records are not persisted. */
internal data class GitHubAcceleratorFailureRecord(
    val streak: Int = 0,
    val lastFailAtMillis: Long = 0L
)

/** Immutable snapshot of every line's failure state, keyed by catalog host. */
internal data class GitHubAcceleratorFailureRecords(
    val entries: Map<String, GitHubAcceleratorFailureRecord> = emptyMap()
) {
    /** Failure state of [host], or `null` when the line has no recorded failure. */
    fun of(host: String): GitHubAcceleratorFailureRecord? = entries[host]
}

/**
 * The computed hot/cold split of one sweep.
 *
 * [probeLines] is what the sweep actually requests: the hot pool for QUICK, every catalog line for
 * DEEP. [skippedCold] is the complement that QUICK deliberately leaves alone (empty for DEEP),
 * and [revived] lists cold lines whose cooldown expired and are being tried again.
 */
internal data class GitHubAcceleratorPoolSelection(
    val mode: GitHubAcceleratorProbeMode,
    val warm: List<GitHubAccelerator>,
    val cold: List<GitHubAccelerator>,
    val revived: List<GitHubAccelerator>,
    val probeLines: List<GitHubAccelerator>
) {
    /** Every line this sweep asked for, in catalog order. */
    val requestedCount: Int get() = probeLines.size

    /** Lines QUICK skipped because they are cold; DEEP skips nothing. */
    val skippedCold: List<GitHubAccelerator>
        get() = if (mode == GitHubAcceleratorProbeMode.DEEP) emptyList() else cold
}

/**
 * Pure cold/hot test. A line is cold only while it still has `streak >= threshold` **and** its last
 * failure is younger than [cooldownMs]. A future timestamp (clock moved backwards or a corrupt
 * value) is treated as warm instead of quarantining the line forever.
 */
internal fun isGitHubAcceleratorCold(
    record: GitHubAcceleratorFailureRecord?,
    nowMs: Long,
    threshold: Int = GITHUB_ACCELERATOR_COLD_STREAK_THRESHOLD,
    cooldownMs: Long = GITHUB_ACCELERATOR_COLD_COOLDOWN_MS
): Boolean {
    if (record == null || record.lastFailAtMillis <= 0L) return false
    if (record.streak < threshold.coerceAtLeast(1)) return false
    if (record.lastFailAtMillis > nowMs) return false
    return nowMs - record.lastFailAtMillis < cooldownMs.coerceAtLeast(0L)
}

/**
 * True when a cold line's cooldown elapsed: it is hot again for one trial and must be logged as a
 * revival (`复活（冷却到期）`).
 */
private fun isRevived(
    record: GitHubAcceleratorFailureRecord?,
    nowMs: Long,
    threshold: Int,
    cooldownMs: Long
): Boolean {
    if (record == null || record.lastFailAtMillis <= 0L || record.lastFailAtMillis > nowMs) {
        return false
    }
    if (record.streak < threshold.coerceAtLeast(1)) return false
    return nowMs - record.lastFailAtMillis >= cooldownMs.coerceAtLeast(0L)
}

/**
 * Hot pool: catalog lines that are not cold. Cold lines with an expired cooldown are included again
 * (one trial) and also reported through [GitHubAcceleratorPoolSelection.revived].
 */
internal fun warmSet(
    all: List<GitHubAccelerator> = GITHUB_ACCELERATORS,
    failureRecords: GitHubAcceleratorFailureRecords,
    nowMs: Long,
    threshold: Int = GITHUB_ACCELERATOR_COLD_STREAK_THRESHOLD,
    cooldownMs: Long = GITHUB_ACCELERATOR_COLD_COOLDOWN_MS
): List<GitHubAccelerator> = all.filterNot { accelerator ->
    isGitHubAcceleratorCold(failureRecords.of(accelerator.host), nowMs, threshold, cooldownMs)
}

/** Cold pool: catalog lines currently skipped by QUICK sweeps. */
internal fun coldSet(
    all: List<GitHubAccelerator> = GITHUB_ACCELERATORS,
    failureRecords: GitHubAcceleratorFailureRecords,
    nowMs: Long,
    threshold: Int = GITHUB_ACCELERATOR_COLD_STREAK_THRESHOLD,
    cooldownMs: Long = GITHUB_ACCELERATOR_COLD_COOLDOWN_MS
): List<GitHubAccelerator> = all.filter { accelerator ->
    isGitHubAcceleratorCold(failureRecords.of(accelerator.host), nowMs, threshold, cooldownMs)
}

/**
 * Splits the catalog for [mode] from the persisted failure records.
 *
 * QUICK requests only the hot pool. DEEP requests the whole catalog in catalog order, including
 * lines that are cold right now -- an explicit user request must never hide a line.
 */
internal fun selectGitHubAcceleratorPool(
    all: List<GitHubAccelerator> = GITHUB_ACCELERATORS,
    failureRecords: GitHubAcceleratorFailureRecords,
    nowMs: Long,
    mode: GitHubAcceleratorProbeMode = GitHubAcceleratorProbeMode.QUICK,
    threshold: Int = GITHUB_ACCELERATOR_COLD_STREAK_THRESHOLD,
    cooldownMs: Long = GITHUB_ACCELERATOR_COLD_COOLDOWN_MS
): GitHubAcceleratorPoolSelection {
    val warm = ArrayList<GitHubAccelerator>(all.size)
    val cold = ArrayList<GitHubAccelerator>(all.size)
    val revived = ArrayList<GitHubAccelerator>()
    all.forEach { accelerator ->
        val record = failureRecords.of(accelerator.host)
        val isCold = isGitHubAcceleratorCold(record, nowMs, threshold, cooldownMs)
        if (isCold) {
            cold += accelerator
        } else {
            warm += accelerator
            if (isRevived(record, nowMs, threshold, cooldownMs)) revived += accelerator
        }
    }
    val probeLines = when (mode) {
        GitHubAcceleratorProbeMode.QUICK -> warm.toList()
        GitHubAcceleratorProbeMode.DEEP -> all
    }
    return GitHubAcceleratorPoolSelection(
        mode = mode,
        warm = warm,
        cold = cold,
        revived = revived,
        probeLines = probeLines
    )
}

/** Records one more consecutive failure for [host]; the streak is capped to keep the JSON sane. */
internal fun recordGitHubAcceleratorFailure(
    records: GitHubAcceleratorFailureRecords,
    host: String,
    nowMs: Long
): GitHubAcceleratorFailureRecords {
    val previous = records.of(host)
    val streak = ((previous?.streak ?: 0) + 1).coerceAtMost(GITHUB_ACCELERATOR_MAX_STREAK)
    return records.copy(
        entries = records.entries + (
            host to GitHubAcceleratorFailureRecord(
                streak = streak,
                lastFailAtMillis = nowMs.coerceAtLeast(0L)
            )
            )
    )
}

/** Clears [host] after a success: a line that works is never cold, whatever its old streak. */
internal fun recordGitHubAcceleratorSuccess(
    records: GitHubAcceleratorFailureRecords,
    host: String
): GitHubAcceleratorFailureRecords =
    if (records.entries.containsKey(host)) {
        records.copy(entries = records.entries - host)
    } else {
        records
    }

/** Serializes the whole failure map into one preference value; deterministic for tests. */
internal fun encodeGitHubAcceleratorFailureRecords(
    records: GitHubAcceleratorFailureRecords
): String {
    val entries = JSONObject()
    records.entries.forEach { (host, record) ->
        if (!GITHUB_ACCELERATOR_BY_HOST.containsKey(host)) return@forEach
        if (record.streak <= 0 || record.lastFailAtMillis <= 0L) return@forEach
        entries.put(
            host,
            JSONObject()
                .put("streak", record.streak)
                .put("lastFailAt", record.lastFailAtMillis)
        )
    }
    return JSONObject()
        .put("version", GITHUB_ACCELERATOR_FAILURE_RECORDS_VERSION)
        .put("entries", entries)
        .toString()
}

/**
 * Reads the stored map back. Unreadable JSON, a foreign version, unknown hosts and non-positive
 * values are dropped instead of thrown: losing the cold list must only cost a re-measure, never a
 * failed update check.
 */
internal fun decodeGitHubAcceleratorFailureRecords(raw: String?): GitHubAcceleratorFailureRecords {
    if (raw.isNullOrBlank()) return GitHubAcceleratorFailureRecords()
    return runCatching {
        val root = JSONObject(raw)
        val version = root.optInt("version", GITHUB_ACCELERATOR_FAILURE_RECORDS_VERSION)
        if (version != GITHUB_ACCELERATOR_FAILURE_RECORDS_VERSION) {
            return GitHubAcceleratorFailureRecords()
        }
        val entries = root.optJSONObject("entries") ?: return GitHubAcceleratorFailureRecords()
        val decoded = LinkedHashMap<String, GitHubAcceleratorFailureRecord>()
        val hosts = entries.keys()
        while (hosts.hasNext()) {
            val host = hosts.next()
            if (!GITHUB_ACCELERATOR_BY_HOST.containsKey(host)) continue
            val entry = entries.optJSONObject(host) ?: continue
            val streak = entry.optInt("streak", 0).coerceIn(0, GITHUB_ACCELERATOR_MAX_STREAK)
            val lastFailAt = entry.optLong("lastFailAt", 0L).coerceAtLeast(0L)
            if (streak <= 0 || lastFailAt <= 0L) continue
            decoded[host] = GitHubAcceleratorFailureRecord(streak, lastFailAt)
        }
        GitHubAcceleratorFailureRecords(decoded)
    }.getOrElse { GitHubAcceleratorFailureRecords() }
}

/**
 * Emits the cold-list explanation of one sweep: one line per revived line, one per skipped cold
 * line, then the plan sizes. Kept next to the policy so "跳过（冷）" and "复活（冷却到期）" cannot
 * drift from the decision that produced them; the prober owns only the log sink.
 */
internal fun logGitHubAcceleratorPoolSelection(
    plan: GitHubAcceleratorPoolSelection,
    failureRecords: GitHubAcceleratorFailureRecords,
    nowMs: Long,
    log: (String) -> Unit
) {
    plan.revived.forEach { accelerator ->
        val record = failureRecords.of(accelerator.host)
        log(
            "MCA-ACCEL-COLD label=${accelerator.host} action=revive 复活（冷却到期） " +
                "streak=${record?.streak ?: 0} ageMs=${coldAgeMillis(record, nowMs)}"
        )
    }
    plan.skippedCold.forEach { accelerator ->
        val record = failureRecords.of(accelerator.host)
        log(
            "MCA-ACCEL-COLD label=${accelerator.host} action=skip 跳过（冷） " +
                "streak=${record?.streak ?: 0} ageMs=${coldAgeMillis(record, nowMs)}"
        )
    }
    log(
        "MCA-ACCEL-PLAN mode=${plan.mode.name} " +
            "lines=${plan.probeLines.size}/${GITHUB_ACCELERATORS.size} " +
            "cold=${plan.cold.size} revived=${plan.revived.size}"
    )
}

/**
 * Applies one sweep's measured outcomes to the failure map (a pure reduce, the caller owns the
 * single read-modify-write). `overall_timeout` entries were never measured and must not count as
 * failures; every other failure advances its line and every success clears it.
 */
internal fun applyGitHubAcceleratorProbeOutcomes(
    records: GitHubAcceleratorFailureRecords,
    channelName: String,
    results: List<GitHubAcceleratorProbeResult>,
    nowMs: Long,
    threshold: Int,
    cooldownMs: Long,
    log: (String) -> Unit
): GitHubAcceleratorFailureRecords {
    var updated = records
    results.forEach { result ->
        if (result.failure == GitHubAcceleratorFailure.OVERALL_TIMEOUT) return@forEach
        val host = result.label
        if (result.ok) {
            val previous = updated.of(host) ?: return@forEach
            updated = recordGitHubAcceleratorSuccess(updated, host)
            log(
                "MCA-ACCEL-OK channel=$channelName label=$host source=probe " +
                    "action=clear_streak 成功清零 previousStreak=${previous.streak}"
            )
        } else {
            updated = recordGitHubAcceleratorFailure(updated, host, nowMs)
            val record = updated.of(host)
            val cold = isGitHubAcceleratorCold(record, nowMs, threshold, cooldownMs)
            log(
                "MCA-ACCEL-FAIL channel=$channelName label=$host source=probe " +
                    "streak=${record?.streak ?: 0} cold=$cold reason=${result.failure ?: "-"}"
            )
            if (cold) {
                log(
                    "MCA-ACCEL-COLD label=$host action=cold 连续失败达阈值 " +
                        "streak=${record?.streak ?: 0}"
                )
            }
        }
    }
    return updated
}

private fun coldAgeMillis(record: GitHubAcceleratorFailureRecord?, now: Long): Long =
    record?.lastFailAtMillis?.takeIf { it in 1..now }?.let { now - it } ?: 0L
