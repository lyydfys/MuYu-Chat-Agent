package com.muyuchat.mca

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootstrapLoadIsolationContractTest {
    @Test
    fun bootstrapWorkerAllowsNullRollbackAndNeverUsesTheTuningPlanner() {
        val source = sourceFile("TuningProbeWorkerService.kt")
        val route = source.substring(
            source.indexOf("TuningProbeWorkerProtocol.ProbeKind.BOOTSTRAP_LOAD -> {")
                .also { assertTrue(it >= 0) },
            source.indexOf("profileStore.updateJournalStage(")
                .also { assertTrue(it >= 0) }
        )

        assertTrue(route.contains("rollbackTargetProfileId?.let"))
        assertFalse(route.contains("rollbackTargetProfileId ?:"))
        assertFalse(route.contains("TuningCandidateCanaryPlanner"))
        assertFalse(route.contains("CandidateIsolationPolicy"))
    }

    @Test
    fun bootstrapWorkerIsGenericToOrdinaryRuntimesAndFailsClosedOnLowMemory() {
        val source = sourceFile("TuningProbeWorkerService.kt")
        val bootstrap = source.substring(
            source.indexOf("if (request.probeKind == TuningProbeWorkerProtocol.ProbeKind.BOOTSTRAP_LOAD)")
                .also { assertTrue(it >= 0) },
            source.indexOf("val (candidate, plan) = requireNotNull(tuningProbe)")
                .also { assertTrue(it >= 0) }
        )

        assertTrue(bootstrap.contains("ChatModelRuntime.MNN"))
        assertTrue(bootstrap.contains("ChatModelRuntime.LLAMA_CPP"))
        assertTrue(bootstrap.contains("BootstrapLoadCanaryPolicy.matches"))
        assertTrue(bootstrap.contains("bootstrap.sequenceAfter <= bootstrap.sequenceBefore"))
        assertTrue(bootstrap.contains("\"low_memory\""))
        assertTrue(bootstrap.indexOf("\"low_memory\"") < bootstrap.indexOf("passed = violations.isEmpty()"))
        listOf("chipset", "deviceProfile", "certified", "allowlist", "whitelist").forEach { gate ->
            assertFalse(bootstrap.contains(gate, ignoreCase = true))
        }
    }

    @Test
    fun mainRunsNewBootstrapProofBeforeFormalLoadAndNeverRunsTheCanaryInProcess() {
        // R3-S24 + v4-①: the load chain lives wherever its marker lives; located by content,
        // no path literals. Same assertions.
        val source = SourceTextFixtures.sourceOf("class MainViewModel @JvmOverloads internal constructor(")
        val loadModel = SourceTextFixtures.sourceOf("internal suspend fun CoroutineScope.runLoadModelBody(")
            .substringAfter("internal suspend fun CoroutineScope.runLoadModelBody(")
        val worker = loadModel.indexOf(
            "probeKind = TuningProbeWorkerProtocol.ProbeKind.BOOTSTRAP_LOAD"
        )
        val workerGate = loadModel.indexOf("workerResult.passed &&")
        val attempt = loadModel.indexOf("suspend fun attempt(profile: ModelExecutionProfile) = engine.loadModel(")
        val formalLoad = loadModel.indexOf("var nativeLoad = attempt(bootstrapProfile)")

        assertTrue(worker >= 0)
        assertTrue(workerGate > worker)
        assertTrue(attempt > workerGate)
        assertTrue(formalLoad > attempt)
        assertTrue(loadModel.substring(attempt, formalLoad).contains("executionProfile = profile"))
        assertTrue(loadModel.contains("if (needsBootstrapCommit && ordinaryBootstrapRuntime)"))
        assertTrue(loadModel.contains("activeProfile.resolvedLoadSignature =="))
        assertTrue(loadModel.contains("activeProfile.committedExecutionSignature =="))
        assertTrue(loadModel.contains("PersistedProfileVerificationLevel.SAFE.name"))
        assertTrue(loadModel.contains("rejectStagedBootstrap(error, \"BOOTSTRAP_LOAD\")"))
        assertFalse(source.contains("runBootstrapCorrectnessCanary"))
    }

    @Test
    fun workerAndFormalLoadShareExactProfileMaterialization() {
        val worker = sourceFile("TuningProbeWorkerService.kt")
        // R3-S24 + v4-①: 聚合包文本（更强于原来的双文件拼接；断言原文不变）。
        val main = SourceTextFixtures.packageSources()

        assertTrue(worker.contains("model.loadParamsForExecutionProfile(candidateProfile)"))
        assertTrue(main.contains("model.loadParamsForExecutionProfile(bootstrapProfile)"))
        assertTrue(worker.contains("profile.matchesExactParameterSignatures(snapshot)"))
        val load = SourceTextFixtures.sourceOf("internal suspend fun CoroutineScope.runLoadModelBody(")
        val bootstrap = load.indexOf("var attemptedProfile = bootstrapProfile")
        val initialAttempt = load.indexOf("var nativeLoad = attempt(bootstrapProfile)")
        val retry = load.indexOf("nativeLoad = attempt(attemptedProfile)")
        val checkId = load.indexOf("require(formalProfile.profileId == attemptedProfile.profileId)")
        val signatures = load.indexOf("require(attemptedProfile.matchesExactParameterSignatures(formalSignatures))")
        assertTrue(bootstrap >= 0 && initialAttempt > bootstrap && retry > initialAttempt)
        assertTrue(load.substring(initialAttempt, retry).contains("stagedBootstrapTransactionId == null"))
        assertTrue(checkId > retry && signatures > checkId)
        assertTrue(load.indexOf("runtimeProfileStore.commitCandidate(", signatures) > signatures)
    }

    @Test
    fun clientExactResponseMatchingIncludesProbeKind() {
        val client = sourceFile("TuningProbeWorkerClient.kt")

        assertTrue(client.contains("result.probeKind == request.probeKind"))
    }

    private fun sourceFile(name: String): String {
        var current = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        repeat(8) {
            sequenceOf(
                File(current, "app/src/main/java/com/muyuchat/mca/$name"),
                File(current, "src/main/java/com/muyuchat/mca/$name")
            ).firstOrNull(File::isFile)?.let { return it.readText(Charsets.UTF_8) }
            current = current.parentFile ?: return@repeat
        }
        error("Unable to locate $name from ${System.getProperty("user.dir")}")
    }
}
