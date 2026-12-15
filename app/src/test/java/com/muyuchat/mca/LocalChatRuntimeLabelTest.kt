package com.muyuchat.mca

import com.muyuchat.core.engine.GenerationParams
import com.muyuchat.core.engine.RuntimeStats
import com.muyuchat.core.modelstore.ChatModelRuntime
import com.muyuchat.core.modelstore.ModelManifest
import com.muyuchat.core.modelstore.ModelSource
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The chat header must name the transport the model is actually running on.
 *
 * `ChatModelRuntime.GENIEX_LLAMA_CPP.label` carries a static "/ 骁龙 HTP" suffix. Before this
 * projection existed, the header kept showing that suffix after switching to CPU or GPU, so the
 * only way to learn the active transport was logcat.
 */
class LocalChatRuntimeLabelTest {

    private fun loadedStats(): RuntimeStats = RuntimeStats(loaded = true)

    @Test
    fun geniexLoadedOnNpuShowsNpuTransport() {
        assertEquals(
            "GenieX llama.cpp · NPU / HTP",
            localChatRuntimeLabel(
                runtime = ChatModelRuntime.GENIEX_LLAMA_CPP,
                params = GenerationParams(advancedJson = """{"geniex_compute_unit":"npu"}"""),
                stats = loadedStats()
            )
        )
    }

    @Test
    fun geniexLoadedOnGpuShowsGpuTransport() {
        assertEquals(
            "GenieX llama.cpp · GPU",
            localChatRuntimeLabel(
                runtime = ChatModelRuntime.GENIEX_LLAMA_CPP,
                params = GenerationParams(advancedJson = """{"geniex_compute_unit":"gpu"}"""),
                stats = loadedStats()
            )
        )
    }

    @Test
    fun geniexLoadedOnHybridShowsHybridTransport() {
        assertEquals(
            "GenieX llama.cpp · NPU + CPU",
            localChatRuntimeLabel(
                runtime = ChatModelRuntime.GENIEX_LLAMA_CPP,
                params = GenerationParams(advancedJson = """{"geniex_compute_unit":"hybrid"}"""),
                stats = loadedStats()
            )
        )
    }

    /**
     * The live runtime reports `backend = geniex_llama_cpp`, which names the plugin rather than
     * the transport. It must not be read as CPU evidence while the model runs on HTP.
     */
    @Test
    fun geniexPluginBackendNameDoesNotOverrideChosenTransport() {
        assertEquals(
            "GenieX llama.cpp · NPU / HTP",
            localChatRuntimeLabel(
                runtime = ChatModelRuntime.GENIEX_LLAMA_CPP,
                params = GenerationParams(advancedJson = """{"geniex_compute_unit":"npu"}"""),
                stats = RuntimeStats(loaded = true, backend = "geniex_llama_cpp")
            )
        )
    }

    /**
     * An explicit CPU request is served by MCA's embedded llama.cpp delegate, whose device
     * inventory still lists the registered Adreno/OpenCL device even though nothing was offloaded.
     * The header must follow the delegate's `llama.cpp-cpu` readback, not that inventory.
     */
    @Test
    fun geniexCpuRequestServedByEmbeddedLlamaCppShowsCpu() {
        assertEquals(
            "GenieX llama.cpp · CPU",
            localChatRuntimeLabel(
                runtime = ChatModelRuntime.GENIEX_LLAMA_CPP,
                params = GenerationParams(advancedJson = """{"geniex_compute_unit":"cpu"}"""),
                stats = RuntimeStats(
                    loaded = true,
                    backend = "llama.cpp-cpu",
                    backendDevices = "[" +
                        """{"name":"CPU","description":"","type":0},""" +
                        """{"name":"OpenCL0","description":"Adreno (TM) 830","type":1}]""",
                    gpuOffloadSupported = true,
                    gpuOffloadActive = false,
                    gpuOffloadLayers = 0
                )
            )
        )
    }

    /**
     * The model-picker row shows the same line as the header. It used to hardcode
     * `runtime.label` ("GenieX llama.cpp / 骁龙 HTP"), so a CPU or GPU run still advertised HTP.
     */
    @Test
    fun modelPickerRowUsesTheSameTransportLabelAsTheHeader() {
        val model = ModelManifest(
            id = "ling",
            displayName = "Ling-3.0-tiny",
            path = "/models/ling.gguf",
            runtime = ChatModelRuntime.GENIEX_LLAMA_CPP,
            source = ModelSource.LOCAL,
            fileName = "ling.gguf",
            sizeBytes = 1L,
            sha256 = "sha"
        )
        val state = MainUiState(
            models = listOf(model),
            selectedChatBackend = ChatBackend.LOCAL,
            loadedModelId = model.id,
            stats = RuntimeStats(
                loaded = true,
                backend = "llama.cpp-cpu",
                backendDevices = "[" +
                    """{"name":"CPU","description":"","type":0},""" +
                    """{"name":"OpenCL0","description":"Adreno (TM) 830","type":1}]"""
            )
        )

        val choices = buildLocalChatModelChoices(state) { GenerationParams() }

        assertEquals("GenieX llama.cpp · CPU · 已就绪", choices.single().subtitle)
    }

    @Test
    fun unloadedGeniexKeepsCatalogLabel() {
        assertEquals(
            "GenieX llama.cpp / 骁龙 HTP",
            localChatRuntimeLabel(
                runtime = ChatModelRuntime.GENIEX_LLAMA_CPP,
                params = GenerationParams(),
                stats = RuntimeStats(loaded = false)
            )
        )
    }

    @Test
    fun mnnLoadedOnOpenClShowsGpuTransport() {
        assertEquals(
            "MNN 高速引擎 · GPU / OpenCL",
            localChatRuntimeLabel(
                runtime = ChatModelRuntime.MNN,
                params = GenerationParams(advancedJson = """{"backend":"opencl"}"""),
                stats = loadedStats()
            )
        )
    }

    @Test
    fun qairtLabelDoesNotRepeatNpu() {
        assertEquals(
            "GenieX QAIRT NPU",
            localChatRuntimeLabel(
                runtime = ChatModelRuntime.GENIEX_QAIRT,
                params = GenerationParams(advancedJson = """{"backend":"qairt"}"""),
                stats = loadedStats()
            )
        )
    }
}
