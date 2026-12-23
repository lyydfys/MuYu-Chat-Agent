#include "mca/llm/llm_stats_collector.hpp"

#include <iomanip>
#include <sstream>

#include "mca/request/llama_request_parser.hpp"

#if MCA_WITH_LLAMA_CPP
#include "ggml-backend.h"
#endif

namespace mca {
namespace llm {

static void write_phase_traffic(std::ostream &out, const MoeTraffic &traffic, const MoeProcessUsage &usage) {
    if (!traffic.valid) {
        out << "null";
        return;
    }
    out << "{\"hits\":" << traffic.hits
        << ",\"misses\":" << traffic.misses
        << ",\"uploadBytes\":" << traffic.bytes
        << ",\"transferWaitUs\":" << traffic.wait_us
        << ",\"planUs\":" << traffic.plan_us;
    if (usage.valid) {
        out << ",\"process\":{\"minorFaults\":" << usage.minor_faults
            << ",\"majorFaults\":" << usage.major_faults
            << ",\"inputBlocks\":" << usage.input_blocks
            << ",\"userUs\":" << usage.user_us
            << ",\"kernelUs\":" << usage.kernel_us << "}";
    }
    out << "}";
}

// Keep fixed bank totals distinct from live, reclaimable page storage.
static void write_moe_extensions(std::ostream &out, const MoeCacheSnapshot &cache) {
    out << ",\"totalExpertSlots\":" << (cache.slots + cache.page_slots)
        << ",\"totalExpertBytes\":" << (cache.allocated_bytes + cache.page_bytes + cache.victim_bytes)
        << ",\"pageBytes\":" << cache.page_bytes
        << ",\"pageSlots\":" << cache.page_slots
        << ",\"pageLimit\":" << cache.page_limit
        << ",\"pageCount\":" << cache.page_count
        << ",\"pagePeakBytes\":" << cache.page_peak_bytes
        << ",\"pageGrows\":" << cache.page_grows
        << ",\"pageShrinks\":" << cache.page_shrinks
        << ",\"pageFailures\":" << cache.page_failures
        << ",\"pageHits\":" << cache.page_hits
        << ",\"pageFills\":" << cache.page_fills
        << ",\"pageSubmissions\":" << cache.page_submissions
        << ",\"lookaheadIssued\":" << cache.lookahead_issued
        << ",\"lookaheadUsed\":" << cache.lookahead_used
        << ",\"lookaheadBackoffs\":" << cache.lookahead_backoffs
        << ",\"tilePrimed\":" << cache.tile_primed
        << ",\"tileHints\":" << cache.tile_hints
        << ",\"tileHintFailures\":" << cache.tile_hint_failures
        << ",\"tileContinuations\":" << cache.tile_continuations
        << ",\"tileGrouped\":" << cache.tile_grouped
        << ",\"tileReads\":" << cache.tile_reads
        << ",\"activeWorkers\":" << cache.active_workers
        << ",\"workerSignals\":" << cache.worker_signals
        << ",\"passiveGraphs\":" << cache.passive_graphs
        << ",\"pageRebalances\":" << cache.page_rebalances
        << ",\"prefetchQueued\":" << cache.prefetch_queued
        << ",\"prefetchCompleted\":" << cache.prefetch_completed
        << ",\"prefetchHits\":" << cache.prefetch_hits
        << ",\"prefetchStale\":" << cache.prefetch_stale
        << ",\"prefetchFailed\":" << cache.prefetch_failed
        << ",\"prefetchDropped\":" << cache.prefetch_dropped
        << ",\"singlePageSubmissions\":" << cache.alignment[0]
        << ",\"verifyPageSubmissions\":" << cache.alignment[1]
        << ",\"prefillPageSubmissions\":" << cache.alignment[2]
        << ",\"draftConvs\":" << cache.alignment[3]
        << ",\"draftConvResiduals\":" << cache.alignment[4]
        << ",\"verifyGdnHmx\":" << cache.alignment[5]
        << ",\"layerPages\":[";
    for (size_t i = 0; i < cache.layer_pages.size(); ++i) {
        if (i) out << ',';
        out << unsigned(cache.layer_pages[i]);
    }
    out << "],\"verifyReasons\":{"
        << "\"downCandidates\":" << cache.verify_reasons[0]
        << ",\"downPattern\":" << cache.verify_reasons[1]
        << ",\"downKernel\":" << cache.verify_reasons[2]
        << ",\"downLayout\":" << cache.verify_reasons[3]
        << ",\"downType\":" << cache.verify_reasons[4]
        << ",\"downUses\":" << cache.verify_reasons[5]
        << ",\"downAccepted\":" << cache.verify_reasons[6]
        << ",\"groupCandidates\":" << cache.verify_reasons[7]
        << ",\"groupPattern\":" << cache.verify_reasons[8]
        << ",\"groupLayout\":" << cache.verify_reasons[9]
        << ",\"groupAlias\":" << cache.verify_reasons[10]
        << ",\"groupAccepted\":" << cache.verify_reasons[11]
        << "}";
}

std::string format_runtime_config_json(const RuntimeConfig &config) {
    std::ostringstream out;
    out << "{"
        << "\"n_ctx\":" << config.n_ctx << ","
        << "\"n_threads\":" << config.n_threads << ","
        << "\"n_threads_batch\":" << config.n_threads_batch << ","
        << "\"n_batch\":" << config.n_batch << ","
        << "\"n_ubatch\":" << config.n_ubatch << ","
        << "\"n_gpu_layers\":" << config.n_gpu_layers << ","
        << "\"main_gpu\":" << config.main_gpu << ","
        << "\"split_mode\":\"" << mca::request::json_escape(config.split_mode) << "\","
        << "\"n_cpu_moe\":" << config.n_cpu_moe << ","
        << "\"moe_cache_mib\":" << config.moe_cache_mib << ","
        << "\"moe_cache_elastic\":" << (config.moe_cache_elastic ? "true" : "false") << ","
        << "\"cache_type_k\":\"" << mca::request::json_escape(config.cache_type_k) << "\","
        << "\"cache_type_v\":\"" << mca::request::json_escape(config.cache_type_v) << "\","
        << "\"flash_attn\":\"" << mca::request::json_escape(config.flash_attn) << "\","
        << "\"perf\":" << (config.perf ? "true" : "false") << ","
        << "\"n_parallel\":" << config.n_parallel << ","
        << "\"cache_reuse\":" << config.cache_reuse << ","
        << "\"spec_type\":\"" << mca::request::json_escape(config.spec_type) << "\","
        << "\"spec_draft_n_max\":" << config.spec_draft_n_max << ","
        << "\"mmap\":" << (config.mmap ? "true" : "false") << ","
        << "\"mlock\":" << (config.mlock ? "true" : "false")
        << "}";
    return out.str();
}

std::string format_backend_devices_json() {
#if MCA_WITH_LLAMA_CPP
    std::ostringstream out;
    out << "[";
    const size_t count = ggml_backend_dev_count();
    for (size_t i = 0; i < count; i++) {
        if (i > 0) out << ",";
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        out << "{"
            << "\"name\":\"" << mca::request::json_escape(ggml_backend_dev_name(dev) == nullptr ? "" : ggml_backend_dev_name(dev)) << "\","
            << "\"description\":\"" << mca::request::json_escape(ggml_backend_dev_description(dev) == nullptr ? "" : ggml_backend_dev_description(dev)) << "\","
            << "\"type\":" << (int) ggml_backend_dev_type(dev)
            << "}";
    }
    out << "]";
    return out.str();
#else
    return "[]";
#endif
}

std::string format_gpu_execution_evidence_json(const GpuExecutionEvidenceSnapshot &evidence) {
    std::ostringstream out;
    out << "{"
        << "\"source\":\"" << evidence.source << "\","
        << "\"status\":\"" << (evidence.telemetry_available ? "observed_counters" : "unknown") << "\","
        << "\"requestScope\":" << evidence.request_scope << ","
        << "\"kernelSubmissions\":" << (evidence.telemetry_available ? std::to_string(evidence.kernel_submissions) : "null") << ","
        << "\"kernelCompletions\":" << (evidence.telemetry_available ? std::to_string(evidence.kernel_completions) : "null")
        << "}";
    return out.str();
}

std::string format_llm_stats_json(const LlmStatsSnapshot &snapshot) {
    const long long prefill_ms = snapshot.prefill_finished_ms > snapshot.prefill_started_ms
                                  ? snapshot.prefill_finished_ms - snapshot.prefill_started_ms : 0;
    const long long decode_ms = snapshot.decode_finished_ms > snapshot.decode_started_ms
                                ? snapshot.decode_finished_ms - snapshot.decode_started_ms : 0;
    const double tps = decode_ms > 0 ? (double) snapshot.completion_tokens * 1000.0 / (double) decode_ms : 0.0;
    const double prefill_tps = prefill_ms > 0
                               ? (double) snapshot.prefill_computed_tokens * 1000.0 / (double) prefill_ms : 0.0;
    const double effective_prompt_tps = prefill_ms > 0
                               ? (double) snapshot.prompt_tokens * 1000.0 / (double) prefill_ms : 0.0;

    std::string backend_devices_str = snapshot.backend_devices_json;
    if (backend_devices_str.empty()) {
        backend_devices_str = format_backend_devices_json();
    }

    std::ostringstream out;
    out << "{"
        << "\"backend\":\"" << snapshot.backend << "\","
        << "\"loaded\":" << (snapshot.loaded ? "true" : "false") << ","
        << "\"modelPath\":\"" << mca::request::json_escape(snapshot.model_path) << "\","
        << "\"modelFileSizeBytes\":" << snapshot.model_file_size_bytes << ","
        << "\"mmapFallbackAllowed\":" << (snapshot.mmap_fallback_allowed ? "true" : "false") << ","
        << "\"mmapPrefetchEnabled\":" << (snapshot.mmap_prefetch_enabled ? "true" : "false") << ","
        << "\"mmap\":" << (snapshot.effective_config.mmap ? "true" : "false") << ","
        << "\"mlock\":" << (snapshot.effective_config.mlock ? "true" : "false") << ","
        << "\"loadMs\":" << snapshot.load_ms << ","
        << "\"promptTokens\":" << snapshot.prompt_tokens << ","
        << "\"prefillTokens\":" << snapshot.prefill_computed_tokens << ","
        << "\"completionTokens\":" << snapshot.completion_tokens << ","
        << "\"generationSequence\":" << snapshot.generation_sequence << ","
        << "\"generationActive\":"
        << (snapshot.generation_active ? "true" : "false") << ","
        << "\"stopRequested\":"
        << (snapshot.stop_requested ? "true" : "false") << ","
        << "\"generationStopReason\":\""
        << snapshot.generation_stop_reason
        << "\","
        << "\"contextShifts\":" << snapshot.context_shifts << ","
        << "\"prefillMs\":" << prefill_ms << ","
        << "\"prefillTps\":" << prefill_tps << ","
        << "\"effectivePromptTps\":" << effective_prompt_tps << ","
        << "\"decodeMs\":" << decode_ms << ","
        << "\"decodeTps\":" << tps << ","
        << "\"nThreads\":" << snapshot.n_threads << ","
        << "\"nThreadsBatch\":" << snapshot.n_threads_batch << ","
        << "\"nBatch\":" << snapshot.n_batch << ","
        << "\"nUbatch\":" << snapshot.n_ubatch << ","
        << "\"nCtx\":" << snapshot.effective_config.n_ctx << ","
        << "\"maxAllTokens\":" << snapshot.effective_config.n_ctx << ","
        << "\"maxNewTokens\":" << snapshot.max_new_tokens << ","
        << "\"nGpuLayers\":" << snapshot.effective_config.n_gpu_layers << ","
        << "\"gpuOffloadActive\":" << (snapshot.gpu.offload_active ? "true" : "false") << ","
        << "\"gpuOffloadAllocationObserved\":"
        << (snapshot.gpu.allocation_observed ? "true" : "false") << ","
        << "\"gpuOffloadExecutionObserved\":"
        << (snapshot.gpu.execution_observed ? "true" : "false") << ","
        << "\"gpuExecutionEvidence\":{"
        << "\"source\":\"" << snapshot.gpu.execution_evidence.source << "\","
        << "\"status\":\"" << (snapshot.gpu.execution_evidence.telemetry_available ? "observed_counters" : "unknown") << "\","
        << "\"requestScope\":" << snapshot.gpu.execution_evidence.request_scope << ","
        << "\"kernelSubmissions\":" << (snapshot.gpu.execution_evidence.telemetry_available ? std::to_string(snapshot.gpu.execution_evidence.kernel_submissions) : "null") << ","
        << "\"kernelCompletions\":" << (snapshot.gpu.execution_evidence.telemetry_available ? std::to_string(snapshot.gpu.execution_evidence.kernel_completions) : "null") << "},"
        << "\"htpExecutionEvidence\":{\"available\":" << (snapshot.gpu.htp_available ? "true" : "false")
        << ",\"batchesSubmitted\":" << snapshot.gpu.htp_submitted
        << ",\"batchesCompleted\":" << snapshot.gpu.htp_completed << "},"
        << "\"gpuOffloadBytes\":" << snapshot.gpu.offload_bytes << ","
        << "\"gpuOffloadModelBytes\":" << snapshot.gpu.offload_model_bytes << ","
        << "\"gpuOffloadContextBytes\":" << snapshot.gpu.offload_context_bytes << ","
        << "\"gpuOffloadComputeBytes\":" << snapshot.gpu.offload_compute_bytes << ","
        << "\"gpuOffloadLayers\":" << snapshot.gpu.offload_layers << ","
        << "\"gpuOffloadLayersKnown\":"
        << (snapshot.gpu.offload_layers_known ? "true" : "false") << ","
        << "\"gpuAutoFallbackApplied\":"
        << (snapshot.gpu.auto_fallback_applied ? "true" : "false") << ","
        << "\"gpuAutoFallbackReason\":\""
        << mca::request::json_escape(snapshot.gpu.auto_fallback_reason) << "\","
        << "\"mainGpu\":" << snapshot.effective_config.main_gpu << ","
        << "\"splitMode\":\"" << mca::request::json_escape(snapshot.effective_config.split_mode) << "\","
        << "\"nCpuMoe\":" << snapshot.effective_config.n_cpu_moe << ","
        << "\"decodeTiming\":{\"calls\":" << snapshot.decode_timing.calls
        << ",\"activeUs\":" << snapshot.decode_timing.active_us
        << ",\"gapUs\":" << snapshot.decode_timing.gap_us
        << ",\"sampleUs\":" << snapshot.decode_timing.sample_us
        << ",\"targetUs\":" << snapshot.decode_timing.target_us
        << ",\"draftUs\":" << snapshot.decode_timing.draft_us
        << ",\"injectUs\":" << snapshot.decode_timing.inject_us
        << ",\"rollbackUs\":" << snapshot.decode_timing.rollback_us
        << ",\"widthSwitches\":" << snapshot.decode_timing.width_switches
        << ",\"switchExcessUs\":" << snapshot.decode_timing.switch_excess_us
        << ",\"ioAdaptive\":" << (snapshot.decode_timing.io_adaptive ? "true" : "false")
        << ",\"sustain\":" << (snapshot.decode_timing.sustain ? "true" : "false")
        << ",\"thermalGuard\":" << snapshot.decode_timing.thermal_guard
        << ",\"thermalRises\":" << snapshot.decode_timing.thermal_rises
        << ",\"sustainBrakes\":" << snapshot.decode_timing.sustain_brakes
        << ",\"proposedTokens\":" << snapshot.decode_timing.proposal_tokens
        << ",\"trimmedSteps\":" << snapshot.decode_timing.trimmed_steps
        << ",\"trimmedTokens\":" << snapshot.decode_timing.trimmed_tokens
        << ",\"ioObservations\":" << snapshot.decode_timing.io_observations
        << ",\"ioFallbacks\":" << snapshot.decode_timing.io_fallbacks
        << ",\"samplerSeed\":" << snapshot.decode_timing.sampler_seed
        << ",\"prefillTraffic\":";
    const auto &timing = snapshot.decode_timing;
    write_phase_traffic(out, timing.before_decode.since(timing.before_prefill),
                        timing.usage_decode_start.since(timing.usage_prefill_start));
    out << ",\"decodeTraffic\":";
    write_phase_traffic(out, timing.after_decode.since(timing.before_decode),
                        timing.usage_snapshot.since(timing.usage_decode_start));
    out << ",\"thermalStatus\":" << snapshot.decode_timing.thermal
        << ",\"widthSteps\":[";
    for (size_t i = 0; i < 8; ++i) {
        if (i) out << ",";
        out << snapshot.decode_timing.width_steps[i];
    }
    out << "]},"
        << "\"moeCache\":{\"allocatedBytes\":" << snapshot.moe_cache.allocated_bytes
        << ",\"slots\":" << snapshot.moe_cache.slots
        << ",\"layers\":" << snapshot.moe_cache.layers
        << ",\"hits\":" << snapshot.moe_cache.hits
        << ",\"misses\":" << snapshot.moe_cache.misses
        << ",\"uploadBytes\":" << snapshot.moe_cache.upload_bytes
        << ",\"uploadUs\":" << snapshot.moe_cache.upload_us
        << ",\"routerUs\":" << snapshot.moe_cache.router_us
        << ",\"bulkCopies\":" << snapshot.moe_cache.bulk_copies
        << ",\"planHits\":" << snapshot.moe_cache.plan_hits
        << ",\"planBuilds\":" << snapshot.moe_cache.plan_builds
        << ",\"planUs\":" << snapshot.moe_cache.plan_us
        << ",\"tiledLayers\":" << snapshot.moe_cache.tiled_layers
        << ",\"tiledBytes\":" << snapshot.moe_cache.tiled_bytes
        << ",\"tiledFaults\":" << snapshot.moe_cache.tiled_faults
        << ",\"victimBytes\":" << snapshot.moe_cache.victim_bytes
        << ",\"victimHits\":" << snapshot.moe_cache.victim_hits
        << ",\"victimWrites\":" << snapshot.moe_cache.victim_writes
        << ",\"victimResizes\":" << snapshot.moe_cache.victim_resizes
        << ",\"transferWaitUs\":" << snapshot.moe_cache.transfer_wait_us
        << ",\"hotFirst\":" << snapshot.moe_cache.hot_first
        << ",\"assistUs\":" << snapshot.moe_cache.assist_us
        << ",\"stagingSamples\":" << snapshot.moe_cache.staging_samples
        << ",\"stagingPeakBytes\":" << snapshot.moe_cache.staging_peak
        << ",\"stagingLowMiB\":" << snapshot.moe_cache.staging_low_mib
        << ",\"stagingHighMiB\":" << snapshot.moe_cache.staging_high_mib
        << ",\"ready\":{\"eligible\":" << snapshot.moe_cache.ready[0]
        << ",\"promoted\":" << snapshot.moe_cache.ready[1]
        << ",\"collapsed\":" << snapshot.moe_cache.ready[2]
        << ",\"split\":" << snapshot.moe_cache.ready[3]
        << ",\"grouped\":" << snapshot.moe_cache.ready[4]
        << ",\"extra\":" << snapshot.moe_cache.ready[5]
        << ",\"extraSlots\":" << snapshot.moe_cache.ready[6] << "}"
        << ",\"verify\":{\"protocol\":" << snapshot.moe_cache.verify[0]
        << ",\"grouped\":" << snapshot.moe_cache.verify[1]
        << ",\"fusedDown\":" << snapshot.moe_cache.verify[2]
        << ",\"gdn\":" << snapshot.moe_cache.verify[3] << "}";
    write_moe_extensions(out, snapshot.moe_cache);
    out << "},"
        << "\"cacheTypeK\":\"" << mca::request::json_escape(snapshot.effective_config.cache_type_k) << "\","
        << "\"cacheTypeV\":\"" << mca::request::json_escape(snapshot.effective_config.cache_type_v) << "\","
        << "\"flashAttn\":\"" << mca::request::json_escape(snapshot.effective_config.flash_attn) << "\","
        << "\"perf\":" << (snapshot.effective_config.perf ? "true" : "false") << ","
        << "\"nParallel\":" << snapshot.effective_config.n_parallel << ","
        << "\"cacheReuseThreshold\":" << snapshot.effective_config.cache_reuse << ","
        << "\"specType\":\"" << mca::request::json_escape(snapshot.effective_config.spec_type) << "\","
        << "\"specDraftNMax\":" << snapshot.effective_config.spec_draft_n_max << ","
        << "\"temperature\":" << snapshot.sampling.temperature << ","
        << "\"topK\":" << snapshot.sampling.top_k << ","
        << "\"topP\":" << snapshot.sampling.top_p << ","
        << "\"minP\":" << snapshot.sampling.min_p << ","
        << "\"repeatPenalty\":" << snapshot.sampling.repeat_penalty << ","
        << "\"presencePenalty\":" << snapshot.sampling.presence_penalty << ","
        << "\"frequencyPenalty\":" << snapshot.sampling.frequency_penalty << ","
        << "\"repeatLastN\":" << snapshot.sampling.repeat_last_n << ","
        << "\"useJinja\":" << (snapshot.sampling.use_jinja ? "true" : "false") << ","
        << "\"enableThinking\":" << (snapshot.sampling.enable_thinking ? "true" : "false") << ","
        << "\"promptEndsInsideReasoning\":"
        << (snapshot.sampling.prompt_ends_inside_reasoning ? "true" : "false") << ","
        << "\"visionReady\":" << (snapshot.vision_ready ? "true" : "false") << ","
        << "\"mmprojPath\":\"" << mca::request::json_escape(snapshot.mmproj_path) << "\","
        << "\"backendReady\":" << (snapshot.backend_ready ? "true" : "false") << ","
        << "\"backendDeviceCount\":" << snapshot.backend_device_count << ","
        << "\"backendDevices\":" << backend_devices_str << ","
        << "\"backendLoadDiagnostic\":\"" << mca::request::json_escape(snapshot.backend_load_diagnostic) << "\","
        << "\"requestedConfig\":" << format_runtime_config_json(snapshot.requested_config) << ","
        << "\"effectiveConfig\":" << format_runtime_config_json(snapshot.effective_config) << ","
        << "\"backendCapabilities\":{"
        << "\"gpuOffloadSupported\":" << (snapshot.capabilities.gpu_offload_supported ? "true" : "false") << ","
        << "\"gpuDeviceCount\":" << snapshot.capabilities.gpu_device_count << ","
        << "\"gpuOffloadActive\":" << (snapshot.capabilities.gpu_offload_active ? "true" : "false") << ","
        << "\"gpuOffloadAllocationObserved\":"
        << (snapshot.capabilities.gpu_offload_allocation_observed ? "true" : "false") << ","
        << "\"gpuOffloadExecutionObserved\":"
        << (snapshot.capabilities.gpu_offload_execution_observed ? "true" : "false") << ","
        << "\"gpuOffloadBytes\":" << snapshot.capabilities.gpu_offload_bytes << ","
        << "\"gpuOffloadLayers\":" << snapshot.capabilities.gpu_offload_layers << ","
        << "\"gpuOffloadLayersKnown\":"
        << (snapshot.capabilities.gpu_offload_layers_known ? "true" : "false") << ","
        << "\"modelArchitecture\":\"" << mca::request::json_escape(snapshot.capabilities.model_architecture) << "\","
        << "\"modelMtpLayers\":" << snapshot.capabilities.model_mtp_layers << ","
        << "\"dynamicBackendLoading\":" << (snapshot.capabilities.dynamic_backend_loading ? "true" : "false") << ","
        << "\"kvCacheQuantization\":" << (snapshot.capabilities.kv_cache_quantization ? "true" : "false") << ","
        << "\"draftMtpCompiled\":" << (snapshot.capabilities.draft_mtp_compiled ? "true" : "false")
        << "},"
        << "\"cacheReuse\":{"
        << "\"valid\":" << (snapshot.cache_reuse.valid ? "true" : "false") << ","
        << "\"hit\":" << (snapshot.cache_reuse.hit ? "true" : "false") << ","
        << "\"reusedTokens\":" << snapshot.cache_reuse.reused_tokens << ","
        << "\"hits\":" << snapshot.cache_reuse.hits << ","
        << "\"misses\":" << snapshot.cache_reuse.misses << ","
        << "\"reason\":\"" << mca::request::json_escape(snapshot.cache_reuse.reason) << "\","
        << "\"strategy\":\"" << mca::request::json_escape(snapshot.cache_reuse.strategy) << "\","
        << "\"checkpointValid\":" << (snapshot.cache_reuse.checkpoint_valid ? "true" : "false") << ","
        << "\"checkpointTokens\":" << snapshot.cache_reuse.checkpoint_tokens << ","
        << "\"checkpointBytes\":" << snapshot.cache_reuse.checkpoint_bytes << ","
        << "\"turnCheckpoints\":" << snapshot.cache_reuse.turn_checkpoints << ","
        << "\"turnCheckpointBytes\":" << snapshot.cache_reuse.turn_checkpoint_bytes << ","
        << "\"turnCheckpointHits\":" << snapshot.cache_reuse.turn_checkpoint_hits << ","
        << "\"turnCheckpointMisses\":" << snapshot.cache_reuse.turn_checkpoint_misses << ","
        << "\"modelHybrid\":" << (snapshot.cache_reuse.model_hybrid ? "true" : "false") << ","
        << "\"modelRecurrent\":" << (snapshot.cache_reuse.model_recurrent ? "true" : "false")
        << "},"
        << "\"persistentPrefixCache\":{"
        << "\"attempted\":" << (snapshot.persistent_prefix_cache.attempted ? "true" : "false") << ","
        << "\"hit\":" << (snapshot.persistent_prefix_cache.hit ? "true" : "false") << ","
        << "\"saved\":" << (snapshot.persistent_prefix_cache.saved ? "true" : "false") << ","
        << "\"tokens\":" << snapshot.persistent_prefix_cache.tokens << ","
        << "\"reason\":\"" << mca::request::json_escape(snapshot.persistent_prefix_cache.reason) << "\""
        << "},"
        << "\"speculative\":{"
        << "\"requested\":" << (snapshot.speculative.requested ? "true" : "false") << ","
        << "\"contextReady\":" << (snapshot.speculative.context_ready ? "true" : "false") << ","
        << "\"activeForRequest\":" << (snapshot.speculative.active_for_request ? "true" : "false") << ","
        << "\"draftedTokens\":" << snapshot.speculative.drafted_tokens << ","
        << "\"acceptedTokens\":" << snapshot.speculative.accepted_tokens << ","
        << "\"steps\":" << snapshot.speculative.steps << ","
        << "\"acceptanceRate\":" << (snapshot.speculative.drafted_tokens > 0 ? (double) snapshot.speculative.accepted_tokens / (double) snapshot.speculative.drafted_tokens : 0.0) << ","
        << "\"reason\":\"" << mca::request::json_escape(snapshot.speculative.reason) << "\""
        << "},"
        << "\"nativeLibDir\":\"" << mca::request::json_escape(snapshot.native_lib_dir) << "\","
        << "\"loadFailureCode\":\"" << mca::request::json_escape(snapshot.load_failure_code) << "\","
        << "\"lastError\":\"" << mca::request::json_escape(snapshot.last_error) << "\","
        << "\"lastWarning\":\"" << mca::request::json_escape(snapshot.last_warning) << "\""
        << "}";
    return out.str();
}

std::string LlmStatsCollector::format(const LlmStatsSnapshot &snapshot) {
    return format_llm_stats_json(snapshot);
}

std::string LlmStatsCollector::format_runtime_config(const RuntimeConfig &config) {
    return format_runtime_config_json(config);
}

std::string LlmStatsCollector::format_backend_devices() {
    return format_backend_devices_json();
}

std::string LlmStatsCollector::format_gpu_evidence(const GpuExecutionEvidenceSnapshot &evidence) {
    return format_gpu_execution_evidence_json(evidence);
}

GpuStatsSnapshot make_gpu_stats_snapshot(
        const GpuEvidenceState &s,
        size_t gpu_device_count,
        bool auto_fallback_applied,
        const std::string &auto_fallback_reason) {
    GpuStatsSnapshot gpu;
    gpu.offload_supported = s.offload_supported;
    gpu.gpu_device_count = gpu_device_count;
    gpu.offload_active = s.offload_active;
    gpu.allocation_observed = s.allocation_observed;
    gpu.execution_observed = s.execution_observed;
    gpu.offload_bytes = s.offload_bytes;
    gpu.offload_model_bytes = s.offload_model_bytes;
    gpu.offload_context_bytes = s.offload_context_bytes;
    gpu.offload_compute_bytes = s.offload_compute_bytes;
    gpu.offload_layers = s.offload_layers;
    gpu.offload_layers_known = s.layers_known;
    gpu.auto_fallback_applied = auto_fallback_applied;
    gpu.auto_fallback_reason = auto_fallback_reason;
    gpu.execution_evidence.telemetry_available = s.opencl_execution_telemetry_available;
    gpu.execution_evidence.request_scope = s.opencl_execution_scope;
    gpu.execution_evidence.kernel_submissions = s.opencl_kernel_submissions;
    gpu.execution_evidence.kernel_completions = s.opencl_kernel_completions;
    return gpu;
}

SamplingStatsSnapshot make_sampling_stats_snapshot(
        float temp, int top_k, float top_p, float min_p,
        float rep_pen, float pres_pen, float freq_pen, int rep_last_n,
        bool jinja, bool thinking, bool reasoning_end) {
    SamplingStatsSnapshot sampling;
    sampling.temperature = temp;
    sampling.top_k = top_k;
    sampling.top_p = top_p;
    sampling.min_p = min_p;
    sampling.repeat_penalty = rep_pen;
    sampling.presence_penalty = pres_pen;
    sampling.frequency_penalty = freq_pen;
    sampling.repeat_last_n = rep_last_n;
    sampling.use_jinja = jinja;
    sampling.enable_thinking = thinking;
    sampling.prompt_ends_inside_reasoning = reasoning_end;
    return sampling;
}

BackendCapabilitiesSnapshot make_capabilities_snapshot(
        const GpuStatsSnapshot &gpu,
        const std::string &model_architecture,
        int model_mtp_layers) {
    BackendCapabilitiesSnapshot cap;
    cap.gpu_offload_supported = gpu.offload_supported;
    cap.gpu_device_count = gpu.gpu_device_count;
    cap.gpu_offload_active = gpu.offload_active;
    cap.gpu_offload_allocation_observed = gpu.allocation_observed;
    cap.gpu_offload_execution_observed = gpu.execution_observed;
    cap.gpu_offload_bytes = gpu.offload_bytes;
    cap.gpu_offload_layers = gpu.offload_layers;
    cap.gpu_offload_layers_known = gpu.offload_layers_known;
    cap.model_architecture = model_architecture;
    cap.model_mtp_layers = model_mtp_layers;
#if MCA_WITH_LLAMA_CPP
    cap.dynamic_backend_loading = true;
    cap.kv_cache_quantization = true;
    cap.draft_mtp_compiled = true;
#else
    cap.dynamic_backend_loading = false;
    cap.kv_cache_quantization = false;
    cap.draft_mtp_compiled = false;
#endif
    return cap;
}

CacheReuseStatsSnapshot make_cache_reuse_stats_snapshot(
        bool valid, bool hit, int reused_tokens,
        long long hits, long long misses,
        const std::string &reason, const std::string &strategy,
        bool checkpoint_valid, size_t checkpoint_tokens, size_t checkpoint_bytes,
        size_t turn_checkpoints, size_t turn_checkpoint_bytes,
        long long turn_checkpoint_hits, long long turn_checkpoint_misses,
        bool model_hybrid, bool model_recurrent) {
    CacheReuseStatsSnapshot cr;
    cr.valid = valid;
    cr.hit = hit;
    cr.reused_tokens = reused_tokens;
    cr.hits = hits;
    cr.misses = misses;
    cr.reason = reason;
    cr.strategy = strategy;
    cr.checkpoint_valid = checkpoint_valid;
    cr.checkpoint_tokens = checkpoint_tokens;
    cr.checkpoint_bytes = checkpoint_bytes;
    cr.turn_checkpoints = turn_checkpoints;
    cr.turn_checkpoint_bytes = turn_checkpoint_bytes;
    cr.turn_checkpoint_hits = turn_checkpoint_hits;
    cr.turn_checkpoint_misses = turn_checkpoint_misses;
    cr.model_hybrid = model_hybrid;
    cr.model_recurrent = model_recurrent;
    return cr;
}

PersistentPrefixCacheStatsSnapshot make_persistent_prefix_stats_snapshot(
        bool attempted, bool hit, bool saved, int tokens,
        const std::string &reason) {
    PersistentPrefixCacheStatsSnapshot pp;
    pp.attempted = attempted;
    pp.hit = hit;
    pp.saved = saved;
    pp.tokens = tokens;
    pp.reason = reason;
    return pp;
}

SpeculativeStatsSnapshot make_speculative_stats_snapshot(
        bool requested, bool context_ready, bool active_for_request,
        long long drafted_tokens, long long accepted_tokens, long long steps,
        const std::string &reason) {
    SpeculativeStatsSnapshot spec;
    spec.requested = requested;
    spec.context_ready = context_ready;
    spec.active_for_request = active_for_request;
    spec.drafted_tokens = drafted_tokens;
    spec.accepted_tokens = accepted_tokens;
    spec.steps = steps;
    spec.reason = reason;
    return spec;
}

} // namespace llm
} // namespace mca
