package com.muyuchat.feature.video.workspace

import androidx.lifecycle.SavedStateHandle
import com.muyuchat.core.video.contract.VideoDeleteResult
import com.muyuchat.core.video.contract.VideoErrorCode
import com.muyuchat.core.video.contract.VideoImportPort
import com.muyuchat.core.video.contract.VideoImportPreview
import com.muyuchat.core.video.contract.VideoImportSaveResult
import com.muyuchat.core.video.contract.VideoLoraBinding
import com.muyuchat.core.video.contract.VideoLoraEntry
import com.muyuchat.core.video.contract.VideoLoraFamily
import com.muyuchat.core.video.contract.VideoLocalEngine
import com.muyuchat.core.video.contract.VideoCancelResult
import com.muyuchat.core.video.contract.VideoRetryCommand
import com.muyuchat.core.video.contract.VideoMediaAssetId
import com.muyuchat.core.video.contract.VideoMediaProjection
import com.muyuchat.core.video.contract.VideoMediaRunDetails
import com.muyuchat.core.video.contract.VideoNodeTypeId
import com.muyuchat.core.video.contract.VideoNodeValue
import com.muyuchat.core.video.contract.VideoPromptExpandResult
import com.muyuchat.core.video.contract.VideoPromptExpanderPort
import com.muyuchat.core.video.contract.VideoRevisionId
import com.muyuchat.core.video.contract.VideoRevisionResult
import com.muyuchat.core.video.contract.VideoRunId
import com.muyuchat.core.video.contract.VideoRunProjection
import com.muyuchat.core.video.contract.VideoSubmitCommand
import com.muyuchat.core.video.contract.VideoSubmitResult
import com.muyuchat.core.video.contract.VideoWorkflowDocument
import com.muyuchat.core.video.contract.VideoWorkflowPort
import com.muyuchat.feature.video.workspace.lora.VideoCustomLoraStore
import com.muyuchat.core.video.contract.VideoLoraSelectionCodec
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before

/**
 * Unit tests closing Slices 1, 3, and 4:
 * - ComfyUI missing LoRA arbitrary local binding & explicit skip persisted to metadata & selections
 * - Flash 14B -> Q4_K (31B) one-tap switch persistence
 * - Custom LoRA store URL validation & `.part` cleanup on failed stream import
 * - Simplified mode prompt expansion success & honest unavailable fallback
 * - `continueFromLastFrame` restoring seed & `restoreFromMedia` restoring full recipe/LoRA stack
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VideoWorkspaceSlicesClosureTest {

    @Before fun installMainDispatcher() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun restoreMainDispatcher() = Dispatchers.resetMain()

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun importedLoraArbitraryBindAndSkip_persistsToDocumentMetadataAndSelections() = runBlocking {
        val baseDoc = VideoWorkflowTemplates.textToVideoTemplate()
        val fakeImport = object : VideoImportPort {
            override suspend fun previewWorkflowApi(
                json: String,
                fileName: String?,
            ): VideoImportPreview = VideoImportPreview.Ready(
                document = baseDoc,
                runnable = true,
                diagnostics = emptyList(),
            )

            override suspend fun saveWorkflowApiRevision(
                json: String,
                fileName: String?,
            ): VideoImportSaveResult = VideoImportSaveResult.Saved(
                revisionId = VideoRevisionId("rev-imported-1"),
                document = baseDoc,
                runnable = true,
                diagnostics = emptyList(),
            )
        }
        val prefs = InMemoryEnginePreference()
        val vm = VideoWorkspaceViewModel(
            savedState = SavedStateHandle(),
            port = null,
            importPort = fakeImport,
            remotePort = null,
            enginePreference = prefs,
        )

        vm.previewWorkflowApiNow("{\"1\":{}}", "workflow_api.json")
        assertTrue(vm.importState.value is ImportUiState.Preview)

        val arbitraryLocalLora = VideoLoraEntry(
            id = "custom_cinematic_v2",
            displayName = "Cinematic Local V2",
            filePath = "/storage/loras/cinematic_v2.safetensors",
            sizeBytes = 123_456L,
            family = VideoLoraFamily.WAN22,
            sha256 = "a".repeat(64),
            defaultWeight = 0.8,
        )

        vm.bindImportedLora("missing_remote_style.safetensors", arbitraryLocalLora, 0.9)
        vm.skipImportedLora("optional_detail.safetensors")

        val preview = vm.importState.value as ImportUiState.Preview
        assertEquals(2, preview.loraDecisions.size)
        assertTrue(preview.loraDecisions["missing_remote_style.safetensors"] is ImportLoraDecision.Bound)
        assertEquals(ImportLoraDecision.Skipped, preview.loraDecisions["optional_detail.safetensors"])

        var savedCallbackCount = 0
        vm.saveImportedRevisionNow { savedCallbackCount++ }

        assertEquals(1, savedCallbackCount)
        assertTrue(vm.importState.value is ImportUiState.Saved)
        val doc = vm.document()
        assertEquals(
            "missing_remote_style.safetensors=custom_cinematic_v2@0.90",
            doc.metadata["comfy.lora_bindings"],
        )
        assertEquals(
            "missing_remote_style.safetensors=/storage/loras/cinematic_v2.safetensors",
            doc.metadata["comfy.lora_binding_paths"],
        )
        assertEquals("optional_detail.safetensors", doc.metadata["comfy.lora_skipped"])

        val persistedSelections = VideoLoraSelectionCodec.decode(prefs.customLoraSelections())
        val boundSelection = persistedSelections.firstOrNull { it.id == "custom_cinematic_v2" }
        assertNotNull(boundSelection)
        assertTrue(boundSelection!!.enabled)
        assertEquals(0.9, boundSelection.weight, 1e-4)
    }

    @Test
    fun switchFromFlash14bToQ4k31b_updatesStateAndPersistsPreference() {
        val prefs = InMemoryEnginePreference(initialDitMode = "flash_14b_q6k")
        val vm = VideoWorkspaceViewModel(
            savedState = SavedStateHandle(),
            port = null,
            importPort = null,
            remotePort = null,
            enginePreference = prefs,
        )

        assertEquals("flash_14b_q6k", vm.miniMaxH3DitMode.value)
        vm.setMiniMaxH3DitMode("q4_k")
        assertEquals("q4_k", vm.miniMaxH3DitMode.value)
        assertEquals("q4_k", prefs.miniMaxH3DitMode())
    }

    @Test
    fun customLoraStore_rejectsInvalidUrlAndLeavesNoPartFilesOnStreamError() {
        val dir = tempFolder.newFolder("custom_loras")
        val store = VideoCustomLoraStore(dir)

        val invalidScheme = store.importFromUrl("not-a-valid-url", "bad.safetensors")
        assertTrue(invalidScheme is VideoCustomLoraStore.ImportResult.Rejected)
        assertEquals(0, dir.listFiles().orEmpty().count { it.name.endsWith(".part") })

        val failingStream = object : InputStream() {
            private var emitted = false
            override fun read(): Int {
                if (!emitted) {
                    emitted = true
                    return 0x42
                }
                throw IOException("simulated truncated stream")
            }
        }
        val streamResult = store.importFromStream("broken.safetensors", { failingStream })
        assertTrue(streamResult is VideoCustomLoraStore.ImportResult.Rejected)
        assertEquals(0, dir.listFiles().orEmpty().count { it.name.endsWith(".part") })
        assertEquals(0, dir.listFiles().orEmpty().count { it.name.endsWith(".safetensors") })
    }

    @Test
    fun expandCurrentPrompt_updatesDraftOnSuccessAndPreservesDraftWhenUnavailable() = runBlocking {
        val unwiredVm = VideoWorkspaceViewModel(
            savedState = SavedStateHandle(),
            port = null,
            importPort = null,
            remotePort = null,
            promptExpander = null,
        )
        unwiredVm.updatePrompt("雨夜霓虹街景")
        val unavailableResult = unwiredVm.expandCurrentPromptNow()
        assertTrue(unavailableResult is VideoPromptExpandResult.Unavailable)
        assertEquals("雨夜霓虹街景", currentPromptOf(unwiredVm))
        assertFalse(unwiredVm.promptExpanding.value)

        val expander = VideoPromptExpanderPort { raw ->
            VideoPromptExpandResult.Expanded(
                prompt = "$raw，电影感低角度缓慢推进，湿润沥青路面反射赛博蓝粉霓虹，细雨薄雾与景深光斑",
                providerLabel = "Local Qwen",
            )
        }
        val wiredVm = VideoWorkspaceViewModel(
            savedState = SavedStateHandle(),
            port = null,
            importPort = null,
            remotePort = null,
            promptExpander = expander,
        )
        wiredVm.updatePrompt("雨夜霓虹街景")
        val expandedResult = wiredVm.expandCurrentPromptNow()
        assertTrue(expandedResult is VideoPromptExpandResult.Expanded)
        val expanded = expandedResult as VideoPromptExpandResult.Expanded
        assertEquals("Local Qwen", expanded.providerLabel)
        assertEquals(expanded.prompt, currentPromptOf(wiredVm))
        assertFalse(wiredVm.promptExpanding.value)
    }

    @Test
    fun continueFromLastFrame_restoresSeedPromptAndSwitchesToI2v() {
        val runId = VideoRunId("run-seed-42")
        val fakePort = FakeRunDetailsPort(
            detailsByRun = mapOf(
                runId to VideoMediaRunDetails(
                    prompt = "海边落日帆船慢镜头",
                    negativePrompt = "blurry",
                    width = 480L,
                    height = 832L,
                    frames = 17L,
                    fps = 16L,
                    steps = 4L,
                    sampler = "lcm",
                    seed = 987654321L,
                    engine = VideoLocalEngine.DEFAULT,
                ),
            ),
        )
        val vm = VideoWorkspaceViewModel(
            savedState = SavedStateHandle(),
            port = fakePort,
            importPort = null,
            remotePort = null,
        )
        vm.updatePrompt("")

        val media = VideoMediaProjection(
            mediaId = VideoMediaAssetId("media-1"),
            runId = runId,
            mimeType = "video/mp4",
            reference = "content://mca/video/media_1",
            sizeBytes = 1024L,
            width = 480L,
            height = 832L,
            durationUs = 2_000_000L,
            fps = 16L,
            frameCount = 17L,
            codec = "h264",
            createdAtMs = 1_700_000_000_000L,
        )

        vm.continueFromLastFrame(media, "/tmp/last_frame.jpg")

        assertEquals(VideoWorkspaceViewModel.TemplateMode.IMAGE_TO_VIDEO, vm.mode.value)
        assertEquals("/tmp/last_frame.jpg", vm.inputImageUri.value)
        assertEquals("海边落日帆船慢镜头", currentPromptOf(vm))
        val condNode = vm.document().nodes.first { it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId }
        assertEquals(987654321L, (condNode.params["seed"] as VideoNodeValue.LongValue).value)
    }

    @Test
    fun restoreFromMedia_restoresFamilyDitModeResolutionFramesSeedAndLoraStack() {
        val runId = VideoRunId("run-h3-full")
        val fakePort = FakeRunDetailsPort(
            detailsByRun = mapOf(
                runId to VideoMediaRunDetails(
                    prompt = "古风庭院落樱微风",
                    negativePrompt = "low quality",
                    width = 384L,
                    height = 576L,
                    frames = 22L,
                    fps = 16L,
                    steps = 6L,
                    sampler = "euler",
                    seed = 135792468L,
                    engine = VideoLocalEngine.MINIMAX_H3,
                    ditMode = "q4_k",
                    loraSpecs = listOf(
                        VideoLoraBinding(path = "/storage/loras/h3_ink.safetensors", weight = 0.75),
                    ),
                ),
            ),
        )
        val prefs = InMemoryEnginePreference()
        val vm = VideoWorkspaceViewModel(
            savedState = SavedStateHandle(),
            port = fakePort,
            importPort = null,
            remotePort = null,
            enginePreference = prefs,
        )
        val h3Lora = VideoLoraEntry(
            id = "h3_ink_custom",
            displayName = "H3 Ink",
            filePath = "/storage/loras/h3_ink.safetensors",
            sizeBytes = 64_000L,
            family = VideoLoraFamily.MINIMAX_H3,
            sha256 = "a".repeat(64),
            defaultWeight = 0.8,
        )
        vm.updateLoraCatalog(listOf(h3Lora))

        val media = VideoMediaProjection(
            mediaId = VideoMediaAssetId("media-h3"),
            runId = runId,
            mimeType = "video/mp4",
            reference = "content://mca/video/media_h3",
            sizeBytes = 2048L,
            width = 384L,
            height = 576L,
            durationUs = 3_000_000L,
            fps = 16L,
            frameCount = 22L,
            codec = "h264",
            createdAtMs = 1_700_000_000_000L,
        )

        val restored = vm.restoreFromMedia(media)
        assertTrue(restored)
        assertEquals("minimax_h3", vm.videoModelFamily.value)
        assertEquals("q4_k", vm.miniMaxH3DitMode.value)
        assertEquals(384, vm.miniMaxH3Width.value)
        assertEquals(576, vm.miniMaxH3Height.value)
        assertEquals(22, vm.miniMaxH3Frames.value)
        assertEquals("古风庭院落樱微风", currentPromptOf(vm))
        val condNode = vm.document().nodes.first { it.typeId == VideoNodeTypeId.WAN_CONDITIONING.typeId }
        assertEquals(135792468L, (condNode.params["seed"] as VideoNodeValue.LongValue).value)
        val activeLora = vm.customLoraSelections.value.firstOrNull { it.id == "h3_ink_custom" }
        assertNotNull(activeLora)
        assertTrue(activeLora!!.enabled)
        assertEquals(0.75, activeLora.weight, 1e-4)
    }

    private fun currentPromptOf(vm: VideoWorkspaceViewModel): String {
        val textNode = vm.document().nodes.first { it.typeId == VideoNodeTypeId.INPUT_TEXT.typeId }
        return (textNode.params["prompt"] as? VideoNodeValue.TextValue)?.text.orEmpty()
    }

    private class InMemoryEnginePreference(
        initialDitMode: String = "q4_k",
    ) : VideoExperimentalEnginePreference {
        private var externalEnabled: Boolean = true
        private var modelFamily: String = "wan22"
        private var ditMode: String = initialDitMode
        private var customLoras: String = ""
        private var styleLoras: Set<String> = emptySet()

        override fun isExternalEngineEnabled(): Boolean = externalEnabled
        override fun setExternalEngineEnabled(enabled: Boolean) {
            externalEnabled = enabled
        }

        override fun videoModelFamily(): String = modelFamily
        override fun setVideoModelFamily(family: String) {
            modelFamily = family
        }

        override fun miniMaxH3DitMode(): String = ditMode
        override fun setMiniMaxH3DitMode(mode: String) {
            ditMode = mode
        }

        override fun customLoraSelections(): String = customLoras
        override fun setCustomLoraSelections(encoded: String) {
            customLoras = encoded
        }

        override fun miniMaxH3StyleLoras(): Set<String> = styleLoras
        override fun setMiniMaxH3StyleLoras(ids: Set<String>) {
            styleLoras = ids
        }
    }

    private class FakeRunDetailsPort(
        private val detailsByRun: Map<VideoRunId, VideoMediaRunDetails>,
    ) : VideoWorkflowPort {
        override fun observeRuns(): Flow<List<VideoRunProjection>> = emptyFlow()
        override fun observeMedia(): Flow<List<VideoMediaProjection>> = emptyFlow()
        override suspend fun saveRevision(document: VideoWorkflowDocument): VideoRevisionResult =
            VideoRevisionResult.Saved(VideoRevisionId("rev-1"))

        override suspend fun submit(command: VideoSubmitCommand): VideoSubmitResult =
            VideoSubmitResult.Rejected(VideoErrorCode.BACKEND_UNAVAILABLE, "test")

        override fun observeRun(runId: VideoRunId): Flow<VideoRunProjection?> = emptyFlow()
        override suspend fun requestCancel(runId: VideoRunId): VideoCancelResult = error("unexpected cancel")
        override suspend fun retry(runId: VideoRunId, command: VideoRetryCommand): VideoSubmitResult =
            VideoSubmitResult.Rejected(VideoErrorCode.BACKEND_UNAVAILABLE, "test")

        override suspend fun deleteMedia(mediaId: VideoMediaAssetId): VideoDeleteResult =
            VideoDeleteResult.Deleted(mediaId)

        override fun runDetailsFor(runId: VideoRunId): VideoMediaRunDetails? = detailsByRun[runId]
    }
}
