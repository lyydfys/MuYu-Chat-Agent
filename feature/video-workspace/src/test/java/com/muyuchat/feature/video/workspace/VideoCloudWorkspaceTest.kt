package com.muyuchat.feature.video.workspace

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import com.muyuchat.core.video.contract.CloudVideoConfig
import com.muyuchat.core.video.contract.CloudVideoExecutionResult
import com.muyuchat.core.video.contract.CloudVideoModelCapabilities
import com.muyuchat.core.video.contract.CloudVideoModelOption
import com.muyuchat.core.video.contract.CloudVideoPort
import com.muyuchat.core.video.contract.CloudVideoProbeResult
import com.muyuchat.core.video.contract.CloudVideoProgress
import com.muyuchat.core.video.contract.CloudVideoProtocol
import com.muyuchat.core.video.contract.CloudVideoRequest
import com.muyuchat.core.video.contract.CloudVideoStage
import com.muyuchat.core.video.contract.VideoDagPlanResult
import com.muyuchat.core.video.contract.VideoExecutionTarget
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VideoCloudWorkspaceTest {

    private val dispatcher = StandardTestDispatcher()

    private var workspaceJob: Job? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        try {
            // Finish any real IO continuations before removing the test Main dispatcher.
            runTest(dispatcher) { workspaceJob?.cancelAndJoin() }
        } finally {
            Dispatchers.resetMain()
        }
    }

    private class FakeCloudVideoPort : CloudVideoPort {
        var saved: CloudVideoConfig = CloudVideoConfig()
        var submissions = 0
        val records = mutableListOf<String>()
        override suspend fun pendingJobs(config: CloudVideoConfig) = records.toList()
        override suspend fun forgetJob(config: CloudVideoConfig, providerJobId: String) = records.remove(providerJobId)
        var hold = false
        var callback: ((CloudVideoProgress) -> Unit)? = null
        var resumed: String? = null
        var lastRequest: CloudVideoRequest? = null

        override fun loadSavedConfig(): CloudVideoConfig = saved
        override fun saveConfig(config: CloudVideoConfig) { saved = config }
        override fun detectProtocol(baseUrl: String): CloudVideoProtocol = when {
            baseUrl.contains("googleapis") -> CloudVideoProtocol.GEMINI_VEO
            baseUrl.contains("dashscope") -> CloudVideoProtocol.DASHSCOPE_WANX
            else -> CloudVideoProtocol.OPENAI_COMPATIBLE
        }

        override fun defaultCapabilities(
            protocol: CloudVideoProtocol,
            modelId: String,
        ): CloudVideoModelCapabilities = CloudVideoModelCapabilities(
            aspectRatios = listOf("16:9", "9:16"),
            resolutions = listOf("720p", "1080p"),
            durationsSec = listOf(4, 8),
            supportsAudio = protocol == CloudVideoProtocol.GEMINI_VEO,
        )

        override suspend fun listModels(config: CloudVideoConfig): Result<List<CloudVideoModelOption>> =
            Result.success(listOf(CloudVideoModelOption(id = "veo-3.0-generate-preview")))

        override suspend fun probe(config: CloudVideoConfig): CloudVideoProbeResult =
            CloudVideoProbeResult(reachable = true, detectedProtocol = config.protocol, message = "OK", latencyMs = 42L)

        override suspend fun submitAndAwait(
            config: CloudVideoConfig,
            request: CloudVideoRequest,
            onProgress: (CloudVideoProgress) -> Unit,
        ): CloudVideoExecutionResult {
            submissions++
            callback = onProgress
            lastRequest = request
            onProgress(CloudVideoProgress(CloudVideoStage.GENERATING, 0.5f, providerJobId = "job-1"))
            if (hold) kotlinx.coroutines.awaitCancellation()
            onProgress(CloudVideoProgress(CloudVideoStage.SUCCEEDED, 1f, providerJobId = "job-1"))
            return CloudVideoExecutionResult.Succeeded(
                localVideoPath = "/tmp/cloud_out.mp4",
                providerJobId = "job-1",
                width = 1920,
                height = 1080,
                durationMs = 8000L,
            )
        }

        override suspend fun resumeJob(
            config: CloudVideoConfig,
            providerJobId: String,
            onProgress: (CloudVideoProgress) -> Unit,
        ): CloudVideoExecutionResult {
            resumed = providerJobId
            return CloudVideoExecutionResult.Canceled(providerJobId)
        }

        override fun cancel(providerJobId: String?) = Unit
    }

    @Test
    fun defaultsToLocalAndSupportsExplicitCloudGenerationAndDagOverrides() = runTest(dispatcher) {
        val fakeCloud = FakeCloudVideoPort()
        val vm = VideoWorkspaceViewModel(
            savedState = SavedStateHandle(),
            port = null,
            importPort = null,
            remotePort = null,
            cloudVideoPort = fakeCloud,
        ).also { workspaceJob = it.viewModelScope.coroutineContext.job }

        // Default engine is always LOCAL (never silent cloud)
        assertEquals(VideoWorkspaceViewModel.ExecutionEngineMode.LOCAL, vm.executionEngineMode.value)

        // Switch to Cloud & auto-detect Gemini Veo
        vm.setExecutionEngineMode(VideoWorkspaceViewModel.ExecutionEngineMode.CLOUD)
        vm.cloudSettings.updateCloudConfig(
            vm.cloudSettings.cloudConfig.value.copy(
                baseUrl = "https://generativelanguage.googleapis.com/v1beta",
                apiKey = "test-key",
                modelId = "veo-3.0-generate-preview",
            ),
            autoDetectProtocol = true,
        )
        assertEquals(CloudVideoProtocol.GEMINI_VEO, vm.cloudSettings.cloudConfig.value.protocol)
        assertTrue(vm.cloudSettings.cloudCapabilities.value.supportsAudio)

        vm.updatePrompt("Cinematic drone shot over misty mountains")
        vm.cloudSettings.setCloudGenerateAudio(true)
        vm.submitCloudVideo()
        advanceUntilIdle()

        val result = vm.cloudLastResult.value
        assertTrue(result is CloudVideoExecutionResult.Succeeded)
        assertEquals("/tmp/cloud_out.mp4", (result as CloudVideoExecutionResult.Succeeded).localVideoPath)
        assertEquals(true, fakeCloud.lastRequest?.generateAudio)

        // Hybrid DAG node execution target override reflected in currentDagPlan()
        val firstNodeId = vm.document().nodes.first().nodeId
        vm.setNodeExecutionTarget(firstNodeId, VideoExecutionTarget.CLOUD_API)
        val plan = vm.currentDagPlan() as VideoDagPlanResult.Planned
        val updatedSpec = plan.plan.waves.flatten().first { it.id == firstNodeId }
        assertEquals(VideoExecutionTarget.CLOUD_API, updatedSpec.target)
    }

    @Test fun switchingOriginClearsSecretsAndOverridesStayOutsideWorkflow() = runTest(dispatcher) {
        val fake = FakeCloudVideoPort()
        val vm = VideoWorkspaceViewModel(savedState = SavedStateHandle(), port = null,
            importPort = null, remotePort = null, cloudVideoPort = fake)
            .also { workspaceJob = it.viewModelScope.coroutineContext.job }
        vm.cloudSettings.updateCloudConfig(vm.cloudSettings.cloudConfig.value.copy(apiKey = "test", extraHeaders = mapOf("X" to "private")))
        vm.cloudSettings.updateCloudConfig(vm.cloudSettings.cloudConfig.value.copy(baseUrl = "https://example.org"))
        assertEquals("", vm.cloudSettings.cloudConfig.value.apiKey)
        assertTrue(vm.cloudSettings.cloudConfig.value.extraHeaders.isEmpty())
        val before = vm.document()
        val sampler = before.nodes.single { it.typeId.endsWith(".wan_sampler") }
        vm.setNodeExecutionTarget(sampler.nodeId, VideoExecutionTarget.CLOUD_API)
        assertEquals(AdvancedVideoRoute.CLOUD, vm.advancedRoute(vm.nodeTargetOverrides.value))
        assertEquals(before, vm.document())
        vm.setNodeExecutionTarget(before.nodes.first { it.typeId.endsWith(".wan_decode") }.nodeId,
            VideoExecutionTarget.LOCAL_NATIVE)
        assertEquals(AdvancedVideoRoute.UNSUPPORTED, vm.advancedRoute(vm.nodeTargetOverrides.value))
        advanceUntilIdle()
    }

    @Test fun duplicateAndLateProgressCannotOverwriteNextRun() = runTest(dispatcher) {
        val fake = FakeCloudVideoPort().apply { hold = true }
        val owner = CloudVideoRunOwner(this, SavedStateHandle(), fake)
        val config = CloudVideoConfig(apiKey = "test")
        repeat(2) { owner.start(config, CloudVideoRequest("prompt")) {} }
        advanceUntilIdle()
        assertEquals(1, fake.submissions)
        val stale = checkNotNull(fake.callback)
        owner.cancel()
        fake.hold = false
        owner.start(config, CloudVideoRequest("next")) {}
        advanceUntilIdle()
        stale(CloudVideoProgress(CloudVideoStage.FAILED))
        advanceUntilIdle()
        assertEquals(CloudVideoStage.SUCCEEDED, owner.progress.value.stage)
        assertEquals(2, fake.submissions)
    }

    @Test fun stopThenRecoverNeverResubmits() = runTest(dispatcher) {
        val handle = SavedStateHandle()
        val fake = FakeCloudVideoPort().apply { hold = true }
        val config = CloudVideoConfig(apiKey = "test")
        val owner = CloudVideoRunOwner(this, handle, fake)
        owner.start(config, CloudVideoRequest("test")) {}
        advanceUntilIdle()
        owner.cancel()
        val restored = CloudVideoRunOwner(this, handle, fake)
        restored.restore(config)
        advanceUntilIdle()
        assertEquals(null, fake.resumed)
        restored.refresh(config)
        advanceUntilIdle()
        assertEquals(listOf("job-1"), restored.history.value)
        restored.resume(config.copy(modelId = "different"), "job-1")
        advanceUntilIdle()
        assertEquals(null, fake.resumed)
        restored.resume(config, "job-1")
        advanceUntilIdle()
        assertEquals("job-1", fake.resumed)
        assertEquals(1, fake.submissions)
    }

    @Test fun freshScreenForgetsOnlySelectedRecord() = runTest(dispatcher) {
        val fake = FakeCloudVideoPort().apply { records.addAll(listOf("a", "b")) }
        val config = CloudVideoConfig(apiKey = "test")
        val owner = CloudVideoRunOwner(this, SavedStateHandle(), fake)
        owner.refresh(config)
        advanceUntilIdle()
        owner.forget(config, "a")
        advanceUntilIdle()
        assertEquals(listOf("b"), owner.history.value)
        assertEquals(listOf("b"), fake.records)
        assertEquals(0, fake.submissions)
    }

    @Test fun disconnectedAndMisdirectedEdgesCannotAuthorizeUpload() {
        val graph = VideoWorkflowTemplates.imageToVideoTemplate(prompt = "private")
        val override = mapOf("n_sampler" to VideoExecutionTarget.CLOUD_API)
        assertEquals(null, cloudTopology(graph, emptyMap()))
        assertEquals(null, cloudTopology(graph.copy(edges = graph.edges.dropLast(1)), override))
        assertEquals(null, cloudTopology(graph.copy(edges = graph.edges.map { it.copy(toPort = "unknown") }), override))
        val plan = checkNotNull(cloudTopology(graph, override))
        assertEquals(graph.nodes.map { it.nodeId }, plan.map { it.id })
        assertTrue(plan.all { it.params.isEmpty() })
    }

    @Test fun advancedSubmissionRequiresConsentAndCarriesTopology() = runTest(dispatcher) {
        val fake = FakeCloudVideoPort()
        val vm = VideoWorkspaceViewModel(savedState = SavedStateHandle(), port = null,
            importPort = null, remotePort = null, cloudVideoPort = fake)
            .also { workspaceJob = it.viewModelScope.coroutineContext.job }
        vm.updatePrompt("test")
        vm.submitCloudVideo(advanced = true)
        advanceUntilIdle()
        assertEquals(0, fake.submissions)
        vm.setNodeExecutionTarget("n_sampler", VideoExecutionTarget.CLOUD_API)
        vm.submitCloudVideo(advanced = true)
        advanceUntilIdle()
        assertEquals(1, fake.submissions)
        assertEquals(vm.document().nodes.size, fake.lastRequest?.workflow?.size)
    }

    @Test fun restoreOnlyPollsOriginalEndpointWithoutResubmitting() = runTest(dispatcher) {
        val fake = FakeCloudVideoPort().apply { hold = true }
        val handle = SavedStateHandle()
        val owner = CloudVideoRunOwner(this, handle, fake)
        val config = CloudVideoConfig(apiKey = "test")
        owner.start(config, CloudVideoRequest("test")) {}
        advanceUntilIdle()
        val restored = CloudVideoRunOwner(this, handle, fake)
        restored.restore(config.copy(baseUrl = "https://other.example"))
        advanceUntilIdle()
        assertEquals(null, fake.resumed)
        restored.restore(config)
        advanceUntilIdle()
        assertEquals("job-1", fake.resumed)
        assertEquals(1, fake.submissions)
        owner.cancel()
    }
}
