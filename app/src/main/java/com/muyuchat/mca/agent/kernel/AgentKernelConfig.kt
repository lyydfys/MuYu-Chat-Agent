package com.muyuchat.mca.agent.kernel

/**
 * Per-operator runtime mode for the optional native Rust Agent kernel.
 *
 * Defaults to [OFF] everywhere so the existing Kotlin implementation remains authoritative until
 * each operator independently passes parity and Android benchmark gates.
 */
enum class AgentKernelMode {
    OFF,
    SHADOW,
    ON
}

/** Transport mode for crossing JNI into `libmca_agent_kernel.so`. */
enum class AgentKernelTransportMode {
    /** Copies request/response through JVM `ByteArray` via `NativeKernelBridge.compute`. */
    BYTE_ARRAY,
    /** Uses bounded, cleared direct buffers via `NativeKernelBridge.computeBuffer`. */
    DIRECT_BUFFER
}

/** Wire payload encoding version carried inside the 24-byte `MCAK` header. */
enum class AgentKernelWireVersion(val major: Int, val minor: Int) {
    /** Legacy UTF-8 JSON payloads (Agent 2.0 baseline). */
    V1_JSON(1, 0),
    /** Compact little-endian binary payloads with string pool (Agent 2.1). */
    V2_BINARY(2, 0)
}

/**
 * MCAK opcodes, mirroring `native/agent-kernel/crates/wire/src/frame.rs`.
 */
enum class AgentKernelOp(val wireCode: Int) {
    GUI_CANDIDATES(1),
    PAGE_DIFF(2),
    CONTEXT_PLAN(3),
    ROUTE_SUGGEST(4),
    PROTOCOL_SCAN(5),
    RETRIEVAL_RANK(6),
    ACTION_VERIFY(7),
    STATE_REPLAY(8);

    companion object {
        fun fromWireCode(code: Int): AgentKernelOp? = entries.firstOrNull { it.wireCode == code }
    }
}

/**
 * MCAK status codes returned by the native kernel.
 */
enum class AgentKernelStatus(val wireCode: Int) {
    OK(0),
    UNSUPPORTED_VERSION(1),
    UNIMPLEMENTED_OP(2),
    FRAME_ERROR(3),
    LIMIT_EXCEEDED(4),
    UNCERTAIN(5),
    INTERNAL_ERROR(6);

    companion object {
        fun fromWireCode(code: Int): AgentKernelStatus? = entries.firstOrNull { it.wireCode == code }
    }
}

/**
 * Runtime switches for all six Rust kernel domains plus state replay (default OFF).
 *
 * Each domain is enabled or rolled back independently; disabling an operator never alters task
 * identity, authorization, approval state, or durability.
 */
data class AgentKernelConfig(
    val guiCandidates: AgentKernelMode = AgentKernelMode.OFF,
    val pageDiffAndVerify: AgentKernelMode = AgentKernelMode.OFF,
    val contextPlan: AgentKernelMode = AgentKernelMode.OFF,
    val routeSuggest: AgentKernelMode = AgentKernelMode.OFF,
    val protocolScan: AgentKernelMode = AgentKernelMode.OFF,
    val retrievalRank: AgentKernelMode = AgentKernelMode.OFF,
    val stateReplay: AgentKernelMode = AgentKernelMode.OFF,
    /** Wire format sent to native code. V2 binary avoids JSON serialization/parsing overhead. */
    val wireVersion: AgentKernelWireVersion = AgentKernelWireVersion.V2_BINARY,
    /** JNI buffer transport. Direct buffers avoid per-call Java array pinning/copying where supported. */
    val transportMode: AgentKernelTransportMode = AgentKernelTransportMode.DIRECT_BUFFER,
    /** Minimum GUI node count before JNI call cost is considered worthwhile. */
    val minGuiNodesForNative: Int = 128,
    /** Minimum context UTF-8 bytes before JNI call cost is considered worthwhile. */
    val minContextBytesForNative: Int = 4_096,
    /** Minimum protocol scan UTF-8 bytes before JNI call cost is considered worthwhile. */
    val minProtocolBytesForNative: Int = 1_024,
    /** Minimum retrieval candidates before JNI call cost is considered worthwhile. */
    val minRetrievalCandidatesForNative: Int = 64,
    /** Consecutive failures before an operator is circuit-broken to Kotlin for this process. */
    val circuitBreakerThreshold: Int = 3,
    /** Independent mode for Op 2 (`PAGE_DIFF`); defaults to [pageDiffAndVerify] for compatibility. */
    val pageDiff: AgentKernelMode = pageDiffAndVerify,
    /** Independent mode for Op 7 (`ACTION_VERIFY`); defaults to [pageDiffAndVerify] for compatibility. */
    val actionVerify: AgentKernelMode = pageDiffAndVerify,
    /**
     * Independent minimum combined (`before + after`) node count for Op 2 (`PAGE_DIFF`).
     * Derived from [minGuiNodesForNative] via `minOf(..., 64)` so callers passing
     * `minGuiNodesForNative = 0` continue gating at 0.
     */
    val minPageDiffNodesForNative: Int = minOf(minGuiNodesForNative, 64),
    /**
     * Independent minimum combined (`before + after`) node count for Op 7 (`ACTION_VERIFY`).
     * Derived from [minGuiNodesForNative] via `minOf(..., 64)` so callers passing
     * `minGuiNodesForNative = 0` continue gating at 0.
     */
    val minActionVerifyNodesForNative: Int = minOf(minGuiNodesForNative, 64)
) {
    fun modeFor(op: AgentKernelOp): AgentKernelMode = when (op) {
        AgentKernelOp.GUI_CANDIDATES -> guiCandidates
        AgentKernelOp.PAGE_DIFF -> pageDiff
        AgentKernelOp.ACTION_VERIFY -> actionVerify
        AgentKernelOp.CONTEXT_PLAN -> contextPlan
        AgentKernelOp.ROUTE_SUGGEST -> routeSuggest
        AgentKernelOp.PROTOCOL_SCAN -> protocolScan
        AgentKernelOp.RETRIEVAL_RANK -> retrievalRank
        // State replay is strictly shadow-only and can never be authoritative ON.
        AgentKernelOp.STATE_REPLAY -> capMode(op, stateReplay)
    }

    companion object {
        /** Default production configuration: every operator strictly `OFF`. */
        val ALL_OFF: AgentKernelConfig = AgentKernelConfig()

        /**
         * Diagnostic preset enabling `SHADOW` comparison for all 7 production operators plus
         * `STATE_REPLAY`. Kotlin remains authoritative for every return value.
         */
        val ALL_SHADOW: AgentKernelConfig = AgentKernelConfig(
            guiCandidates = AgentKernelMode.SHADOW,
            pageDiffAndVerify = AgentKernelMode.SHADOW,
            contextPlan = AgentKernelMode.SHADOW,
            routeSuggest = AgentKernelMode.SHADOW,
            protocolScan = AgentKernelMode.SHADOW,
            retrievalRank = AgentKernelMode.SHADOW,
            stateReplay = AgentKernelMode.SHADOW,
            pageDiff = AgentKernelMode.SHADOW,
            actionVerify = AgentKernelMode.SHADOW
        )

        /**
         * Benchmark candidate enabling only the four operators with strong measured ARM64 wins
         * (`GUI_CANDIDATES`, `PAGE_DIFF`, `ACTION_VERIFY`, `RETRIEVAL_RANK`). Not enabled by default;
         * remains opt-in until real-device A–F gates pass.
         */
        val FAST_FOUR_CANDIDATE: AgentKernelConfig = AgentKernelConfig(
            guiCandidates = AgentKernelMode.ON,
            pageDiffAndVerify = AgentKernelMode.ON,
            contextPlan = AgentKernelMode.OFF,
            routeSuggest = AgentKernelMode.OFF,
            protocolScan = AgentKernelMode.OFF,
            retrievalRank = AgentKernelMode.ON,
            stateReplay = AgentKernelMode.OFF,
            pageDiff = AgentKernelMode.ON,
            actionVerify = AgentKernelMode.ON
        )

        /**
         * Opt-in benchmark candidate mirroring [FAST_FOUR_CANDIDATE] with conservative pure
         * input-size thresholds derived from the v2.4 ARM64 device crossover measurements
         * (zero device-model or chipset gating):
         * - `GUI_CANDIDATES`: >= 128 nodes (v2.4: 32 nodes ~break-even; 128 nodes >2x faster)
         * - `PAGE_DIFF` / `ACTION_VERIFY`: >= 256 combined `before + after` nodes (>=128/page
         *   symmetric; v2.4: 250/page = 500 total ~2.6–3.0x faster)
         * - `RETRIEVAL_RANK`: >= 32 candidates (v2.4: 10 ~break-even; 100 ~2.6–2.9x faster)
         * - `PROTOCOL_SCAN`: OFF (threshold 16 KiB; v2.4: Kotlin faster at 1 KiB and 8 KiB)
         * - `CONTEXT_PLAN`: OFF (threshold 64 KiB; v2.4: Kotlin faster at 1/8/64 KiB)
         */
        val ADAPTIVE_CANDIDATE: AgentKernelConfig = FAST_FOUR_CANDIDATE.copy(
            minGuiNodesForNative = 128,
            minPageDiffNodesForNative = 256,
            minActionVerifyNodesForNative = 256,
            minRetrievalCandidatesForNative = 32,
            minProtocolBytesForNative = 16_384,
            minContextBytesForNative = 65_536
        )

        /**
         * Returns an [ALL_OFF]-based configuration with only [op] set to `ON` (for Group D
         * single-operator benchmarking). `STATE_REPLAY` remains capped to `SHADOW`.
         */
        fun singleOpOn(op: AgentKernelOp): AgentKernelConfig {
            val mode = capMode(op, AgentKernelMode.ON)
            return when (op) {
                AgentKernelOp.GUI_CANDIDATES -> ALL_OFF.copy(guiCandidates = mode)
                AgentKernelOp.PAGE_DIFF -> ALL_OFF.copy(
                    pageDiffAndVerify = AgentKernelMode.OFF,
                    pageDiff = mode,
                    actionVerify = AgentKernelMode.OFF
                )
                AgentKernelOp.ACTION_VERIFY -> ALL_OFF.copy(
                    pageDiffAndVerify = AgentKernelMode.OFF,
                    pageDiff = AgentKernelMode.OFF,
                    actionVerify = mode
                )
                AgentKernelOp.CONTEXT_PLAN -> ALL_OFF.copy(contextPlan = mode)
                AgentKernelOp.ROUTE_SUGGEST -> ALL_OFF.copy(routeSuggest = mode)
                AgentKernelOp.PROTOCOL_SCAN -> ALL_OFF.copy(protocolScan = mode)
                AgentKernelOp.RETRIEVAL_RANK -> ALL_OFF.copy(retrievalRank = mode)
                AgentKernelOp.STATE_REPLAY -> ALL_OFF.copy(stateReplay = mode)
            }
        }

        /** Caps shadow-only operators (`STATE_REPLAY`) so they never run as authoritative `ON`. */
        fun capMode(op: AgentKernelOp, mode: AgentKernelMode): AgentKernelMode =
            if (op == AgentKernelOp.STATE_REPLAY && mode == AgentKernelMode.ON) {
                AgentKernelMode.SHADOW
            } else {
                mode
            }
    }
}
