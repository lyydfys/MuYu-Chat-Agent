package com.muyuchat.mca.agent.kernel

import android.content.Context
import android.content.SharedPreferences
import java.util.EnumMap

/**
 * Zero-PII telemetry record for a single native kernel invocation or explicit parity check.
 *
 * Strictly forbids user text, prompts, file contents, URLs, or accessibility node text.
 */
data class AgentKernelTelemetryRecord(
    val op: AgentKernelOp,
    val mode: AgentKernelMode,
    val wireVersion: AgentKernelWireVersion?,
    val transportMode: AgentKernelTransportMode?,
    val inputSize: Int,
    val adopted: Boolean,
    val computeMicros: Long,
    val jniMicros: Long,
    val totalMicros: Long,
    val fallbackReason: String?,
    val parityMatch: Boolean?,
    val timestampMillis: Long
)

/**
 * Bounded, thread-safe ring buffer recording zero-PII kernel telemetry.
 *
 * Records are written only on real native invocations or explicit parity checks — never on default
 * `OFF` short-circuits — so idle overhead is zero.
 */
internal class AgentKernelTelemetry(
    val capacity: Int = DEFAULT_CAPACITY
) {
    init {
        require(capacity >= 1) { "capacity must be >= 1" }
    }

    private val lock = Any()
    private val ring = arrayOfNulls<AgentKernelTelemetryRecord>(capacity)
    private var head: Int = 0
    private var count: Int = 0

    fun record(entry: AgentKernelTelemetryRecord) {
        val safe = entry.copy(
            inputSize = entry.inputSize.coerceAtLeast(0),
            computeMicros = entry.computeMicros.coerceAtLeast(0L),
            jniMicros = entry.jniMicros.coerceAtLeast(0L),
            totalMicros = entry.totalMicros.coerceAtLeast(0L),
            fallbackReason = sanitizeReason(entry.fallbackReason)
        )
        synchronized(lock) {
            ring[head] = safe
            head = (head + 1) % capacity
            if (count < capacity) count++
        }
    }

    /** Returns a copy of retained records in chronological order (oldest first). */
    fun snapshot(): List<AgentKernelTelemetryRecord> = synchronized(lock) {
        if (count == 0) return emptyList()
        val out = ArrayList<AgentKernelTelemetryRecord>(count)
        val start = if (count == capacity) head else 0
        for (i in 0 until count) {
            val item = ring[(start + i) % capacity]
            if (item != null) out += item
        }
        out
    }

    fun snapshotFor(op: AgentKernelOp): List<AgentKernelTelemetryRecord> =
        snapshot().filter { it.op == op }

    fun size(): Int = synchronized(lock) { count }

    fun clear() = synchronized(lock) {
        for (i in ring.indices) ring[i] = null
        head = 0
        count = 0
    }

    companion object {
        const val DEFAULT_CAPACITY: Int = 512
        const val MAX_REASON_LEN: Int = 64

        val shared: AgentKernelTelemetry by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            AgentKernelTelemetry(DEFAULT_CAPACITY)
        }

        /**
         * Restricts diagnostic reasons to compact ASCII code tokens so arbitrary text, paths,
         * URLs, or prompts can never enter telemetry even if mistakenly passed.
         */
        fun sanitizeReason(raw: String?): String? {
            if (raw.isNullOrEmpty()) return null
            val limit = minOf(raw.length, MAX_REASON_LEN)
            val sb = StringBuilder(limit)
            for (i in 0 until limit) {
                val ch = raw[i]
                val ok = (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') ||
                    ch == '_' || ch == '-' || ch == ':' || ch == '.'
                sb.append(if (ok) ch else '_')
            }
            return sb.toString()
        }
    }
}

/** Minimal key-value seam so [AgentKernelDiagnosticsStore] stays pure and JVM-testable. */
internal interface AgentKernelModeStorage {
    fun readString(key: String): String?
    fun writeString(key: String, value: String)
    fun remove(key: String)
}

/** [SharedPreferences] adapter for [AgentKernelModeStorage]. Holds no Activity or Context ref. */
internal class SharedPreferencesKernelModeStorage(
    private val preferences: SharedPreferences
) : AgentKernelModeStorage {
    override fun readString(key: String): String? = preferences.getString(key, null)

    override fun writeString(key: String, value: String) {
        preferences.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        preferences.edit().remove(key).apply()
    }
}

/**
 * Developer-diagnostic per-operator switch store for the optional Rust Agent Kernel V2.
 *
 * Defaults strictly to [AgentKernelConfig.ALL_OFF] (`OFF` for every operator). Supports independent
 * overrides for all 7 production operators (`GUI_CANDIDATES`, `PAGE_DIFF`, `ACTION_VERIFY`,
 * `CONTEXT_PLAN`, `ROUTE_SUGGEST`, `PROTOCOL_SCAN`, `RETRIEVAL_RANK`) plus `STATE_REPLAY` strictly
 * capped at `OFF`/`SHADOW`. Never retains an `Activity` or `Context`, never uses Room, and never
 * calls `runBlocking`.
 */
internal class AgentKernelDiagnosticsStore(
    private val storage: AgentKernelModeStorage? = null,
    private val keyPrefix: String = DEFAULT_KEY_PREFIX,
    private val baseConfig: AgentKernelConfig = AgentKernelConfig.ALL_OFF,
    private val onConfigChanged: ((AgentKernelConfig) -> Unit)? = null
) {
    private val lock = Any()
    private val overrides = EnumMap<AgentKernelOp, AgentKernelMode>(AgentKernelOp::class.java)

    @Volatile
    private var snapshotConfig: AgentKernelConfig = buildConfigLocked()

    init {
        if (storage != null) {
            load()
        }
    }

    /** Re-reads persisted per-operator overrides from storage (defaulting missing/invalid to OFF). */
    fun load(): AgentKernelConfig {
        val next = synchronized(lock) {
            overrides.clear()
            if (storage != null) {
                for (op in AgentKernelOp.entries) {
                    val raw = storage.readString(keyFor(op)) ?: continue
                    val parsed = parseMode(raw) ?: continue
                    val capped = AgentKernelConfig.capMode(op, parsed)
                    if (capped != AgentKernelMode.OFF) {
                        overrides[op] = capped
                    }
                }
            }
            buildConfigLocked().also { snapshotConfig = it }
        }
        onConfigChanged?.invoke(next)
        return next
    }

    fun currentConfig(): AgentKernelConfig = snapshotConfig

    fun modeFor(op: AgentKernelOp): AgentKernelMode = snapshotConfig.modeFor(op)

    val isAllOff: Boolean
        get() {
            val cfg = snapshotConfig
            return AgentKernelOp.entries.all { cfg.modeFor(it) == AgentKernelMode.OFF }
        }

    /** Returns an immutable snapshot of the effective mode for every operator. */
    fun modeSummary(): Map<AgentKernelOp, AgentKernelMode> {
        val cfg = snapshotConfig
        val out = LinkedHashMap<AgentKernelOp, AgentKernelMode>(AgentKernelOp.entries.size)
        for (op in AgentKernelOp.entries) {
            out[op] = cfg.modeFor(op)
        }
        return out
    }

    /**
     * Sets an independent mode override for [op].
     *
     * `STATE_REPLAY` is strictly capped at `OFF`/`SHADOW`; passing `ON` persists and applies
     * `SHADOW` instead so replay can never silently become authoritative.
     */
    fun setMode(op: AgentKernelOp, mode: AgentKernelMode): AgentKernelConfig {
        val capped = AgentKernelConfig.capMode(op, mode)
        val next = synchronized(lock) {
            if (capped == AgentKernelMode.OFF) {
                overrides.remove(op)
                storage?.remove(keyFor(op))
            } else {
                overrides[op] = capped
                storage?.writeString(keyFor(op), capped.name)
            }
            buildConfigLocked().also { snapshotConfig = it }
        }
        onConfigChanged?.invoke(next)
        return next
    }

    /** Clears all persisted overrides and restores [AgentKernelConfig.ALL_OFF]. */
    fun resetAll(): AgentKernelConfig {
        val next = synchronized(lock) {
            overrides.clear()
            if (storage != null) {
                for (op in AgentKernelOp.entries) {
                    storage.remove(keyFor(op))
                }
            }
            buildConfigLocked().also { snapshotConfig = it }
        }
        onConfigChanged?.invoke(next)
        return next
    }

    /** Applies the current diagnostic configuration to [runtime] without resetting breakers. */
    fun applyTo(runtime: AgentKernelRuntime = AgentKernelRuntime.shared): AgentKernelConfig {
        val cfg = snapshotConfig
        runtime.config = cfg
        return cfg
    }

    private fun keyFor(op: AgentKernelOp): String = keyPrefix + op.name.lowercase()

    private fun buildConfigLocked(): AgentKernelConfig {
        fun effective(op: AgentKernelOp): AgentKernelMode =
            AgentKernelConfig.capMode(op, overrides[op] ?: AgentKernelMode.OFF)

        val pageDiffMode = effective(AgentKernelOp.PAGE_DIFF)
        val actionVerifyMode = effective(AgentKernelOp.ACTION_VERIFY)
        val legacyCombined = if (pageDiffMode == actionVerifyMode) pageDiffMode else AgentKernelMode.OFF

        return baseConfig.copy(
            guiCandidates = effective(AgentKernelOp.GUI_CANDIDATES),
            pageDiffAndVerify = legacyCombined,
            contextPlan = effective(AgentKernelOp.CONTEXT_PLAN),
            routeSuggest = effective(AgentKernelOp.ROUTE_SUGGEST),
            protocolScan = effective(AgentKernelOp.PROTOCOL_SCAN),
            retrievalRank = effective(AgentKernelOp.RETRIEVAL_RANK),
            stateReplay = effective(AgentKernelOp.STATE_REPLAY),
            pageDiff = pageDiffMode,
            actionVerify = actionVerifyMode
        )
    }

    private fun parseMode(raw: String): AgentKernelMode? = when (raw.trim().uppercase()) {
        "OFF" -> AgentKernelMode.OFF
        "SHADOW" -> AgentKernelMode.SHADOW
        "ON" -> AgentKernelMode.ON
        else -> null
    }

    companion object {
        const val PREFS_NAME: String = "mca_agent_kernel_diagnostics"
        const val DEFAULT_KEY_PREFIX: String = "op_mode_"

        /** Creates a store backed by [preferences] without holding any Context reference. */
        fun fromPreferences(
            preferences: SharedPreferences,
            onConfigChanged: ((AgentKernelConfig) -> Unit)? = null
        ): AgentKernelDiagnosticsStore = AgentKernelDiagnosticsStore(
            storage = SharedPreferencesKernelModeStorage(preferences),
            onConfigChanged = onConfigChanged
        )

        /**
         * Creates a store backed by application-scoped SharedPreferences.
         * Never retains [context] or any Activity reference.
         */
        fun fromContext(
            context: Context,
            onConfigChanged: ((AgentKernelConfig) -> Unit)? = null
        ): AgentKernelDiagnosticsStore {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return fromPreferences(prefs, onConfigChanged)
        }
    }
}

/**
 * Zero-PII structured diagnostics formatter exposing per-operator adoption counters, average stage
 * timings, and circuit-breaker state for debug/benchmark reporting.
 */
internal object AgentKernelDiagnostics {

    data class OperatorDiagnosticSummary(
        val op: AgentKernelOp,
        val mode: AgentKernelMode,
        val totalCalls: Long,
        val kotlinOnly: Long,
        val rustOnAdopted: Long,
        val rustShadowMatch: Long,
        val rustShadowDiff: Long,
        val rustFallback: Long,
        val avgEncodeUs: Long,
        val avgComputeUs: Long,
        val avgDecodeUs: Long,
        val tripped: Boolean
    )

    data class KernelDiagnosticsSnapshot(
        val loaded: Boolean,
        val lastApiVersion: Int?,
        val activePermitsInUse: Int,
        val trippedOperators: List<AgentKernelOp>,
        val operators: List<OperatorDiagnosticSummary>
    )

    /**
     * Captures a zero-PII diagnostic snapshot combining [runtime] breaker state with [stats].
     *
     * Average stage timings divide total recorded micros by Rust attempts
     * (`rustOnAdopted + rustShadowMatch + rustShadowDiff + rustFallback`), returning `0` when no
     * Rust attempt has been recorded.
     */
    fun snapshot(
        runtime: AgentKernelRuntime = AgentKernelRuntime.shared,
        stats: Map<AgentKernelOp, AgentKernelOperators.KernelOperatorStats> = AgentKernelOperators.statsSnapshot()
    ): KernelDiagnosticsSnapshot {
        val rtDiag = runtime.diagnostics()
        val trippedSorted = rtDiag.trippedOperators.sortedBy { it.wireCode }
        val trippedSet = rtDiag.trippedOperators
        val operators = ArrayList<OperatorDiagnosticSummary>(AgentKernelOp.entries.size)
        for (op in AgentKernelOp.entries) {
            val s = stats[op]
            val totalCalls = s?.totalCalls ?: 0L
            val kotlinOnly = s?.kotlinOnly ?: 0L
            val rustOnAdopted = s?.rustOnAdopted ?: 0L
            val rustShadowMatch = s?.rustShadowMatch ?: 0L
            val rustShadowDiff = s?.rustShadowDiff ?: 0L
            val rustFallback = s?.rustFallback ?: 0L
            val rustAttempts = rustOnAdopted + rustShadowMatch + rustShadowDiff + rustFallback
            val avgEncodeUs = if (rustAttempts > 0L) (s?.totalEncodeMicros ?: 0L) / rustAttempts else 0L
            val avgComputeUs = if (rustAttempts > 0L) (s?.totalComputeMicros ?: 0L) / rustAttempts else 0L
            val avgDecodeUs = if (rustAttempts > 0L) (s?.totalDecodeMicros ?: 0L) / rustAttempts else 0L
            operators += OperatorDiagnosticSummary(
                op = op,
                mode = runtime.modeFor(op),
                totalCalls = totalCalls,
                kotlinOnly = kotlinOnly,
                rustOnAdopted = rustOnAdopted,
                rustShadowMatch = rustShadowMatch,
                rustShadowDiff = rustShadowDiff,
                rustFallback = rustFallback,
                avgEncodeUs = avgEncodeUs,
                avgComputeUs = avgComputeUs,
                avgDecodeUs = avgDecodeUs,
                tripped = op in trippedSet
            )
        }
        return KernelDiagnosticsSnapshot(
            loaded = rtDiag.loaded,
            lastApiVersion = rtDiag.lastApiVersion,
            activePermitsInUse = rtDiag.activePermitsInUse,
            trippedOperators = trippedSorted,
            operators = operators
        )
    }

    /** Formats [snapshot] as compact zero-PII JSON using [AgentKernelJson]. */
    fun toJson(
        runtime: AgentKernelRuntime = AgentKernelRuntime.shared,
        stats: Map<AgentKernelOp, AgentKernelOperators.KernelOperatorStats> = AgentKernelOperators.statsSnapshot()
    ): String = formatJson(snapshot(runtime, stats))

    fun formatJson(snap: KernelDiagnosticsSnapshot): String = buildString {
        append('{')
        append("\"loaded\":").append(snap.loaded).append(',')
        append("\"lastApiVersion\":").append(snap.lastApiVersion?.toString() ?: "null").append(',')
        append("\"activePermitsInUse\":").append(snap.activePermitsInUse).append(',')
        append("\"trippedOperators\":")
            .append(AgentKernelJson.stringArray(snap.trippedOperators.map { it.name }))
            .append(',')
        append("\"operators\":[")
        snap.operators.forEachIndexed { i, entry ->
            if (i > 0) append(',')
            append('{')
            append("\"op\":").append(AgentKernelJson.quote(entry.op.name)).append(',')
            append("\"mode\":").append(AgentKernelJson.quote(entry.mode.name)).append(',')
            append("\"totalCalls\":").append(entry.totalCalls).append(',')
            append("\"kotlinOnly\":").append(entry.kotlinOnly).append(',')
            append("\"rustOnAdopted\":").append(entry.rustOnAdopted).append(',')
            append("\"rustShadowMatch\":").append(entry.rustShadowMatch).append(',')
            append("\"rustShadowDiff\":").append(entry.rustShadowDiff).append(',')
            append("\"rustFallback\":").append(entry.rustFallback).append(',')
            append("\"avgEncodeUs\":").append(entry.avgEncodeUs).append(',')
            append("\"avgComputeUs\":").append(entry.avgComputeUs).append(',')
            append("\"avgDecodeUs\":").append(entry.avgDecodeUs).append(',')
            append("\"tripped\":").append(entry.tripped)
            append('}')
        }
        append("]}")
    }

    /** Formats [snapshot] as a readable zero-PII multi-line summary. */
    fun toSummaryText(
        runtime: AgentKernelRuntime = AgentKernelRuntime.shared,
        stats: Map<AgentKernelOp, AgentKernelOperators.KernelOperatorStats> = AgentKernelOperators.statsSnapshot()
    ): String = formatSummaryText(snapshot(runtime, stats))

    fun formatSummaryText(snap: KernelDiagnosticsSnapshot): String = buildString {
        append("AgentKernel loaded=").append(snap.loaded)
            .append(" apiVersion=").append(snap.lastApiVersion?.toString() ?: "null")
            .append(" activePermits=").append(snap.activePermitsInUse)
            .append(" trippedOperators=[")
            .append(snap.trippedOperators.joinToString(",") { it.name })
            .append("]\n")
        for (entry in snap.operators) {
            append(entry.op.name)
                .append(" mode=").append(entry.mode.name)
                .append(" totalCalls=").append(entry.totalCalls)
                .append(" kotlinOnly=").append(entry.kotlinOnly)
                .append(" rustOnAdopted=").append(entry.rustOnAdopted)
                .append(" rustShadowMatch=").append(entry.rustShadowMatch)
                .append(" rustShadowDiff=").append(entry.rustShadowDiff)
                .append(" rustFallback=").append(entry.rustFallback)
                .append(" avgEncodeUs=").append(entry.avgEncodeUs)
                .append(" avgComputeUs=").append(entry.avgComputeUs)
                .append(" avgDecodeUs=").append(entry.avgDecodeUs)
                .append(" tripped=").append(entry.tripped)
                .append('\n')
        }
    }
}
