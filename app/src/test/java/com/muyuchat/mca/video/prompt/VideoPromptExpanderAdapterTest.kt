package com.muyuchat.mca.video.prompt

import com.muyuchat.core.engine.GenerateEvent
import com.muyuchat.core.engine.RuntimeStats
import com.muyuchat.core.video.contract.VideoPromptExpandResult
import com.muyuchat.mca.CloudApiConfig
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoPromptExpanderAdapterTest {

    @Test
    fun `uses loaded local chat model and strips think blocks and quotes`() = runBlocking {
        val adapter = VideoPromptExpanderAdapter(
            isLocalModelLoaded = { true },
            streamLocal = { _, _ ->
                flowOf(
                    GenerateEvent.Chunk("<think>internal reasoning</think>\"Golden hour ", RuntimeStats(loaded = true)),
                    GenerateEvent.Chunk("coastal cliff, slow dolly in.\"", RuntimeStats(loaded = true)),
                    GenerateEvent.Done(RuntimeStats(loaded = true)),
                )
            },
            resolveCloudConfig = { null },
            streamCloud = { _, _ -> error("cloud should not be called when local model is loaded") },
        )

        val result = adapter.expand("海边日落")
        assertTrue(result is VideoPromptExpandResult.Expanded)
        val expanded = result as VideoPromptExpandResult.Expanded
        assertEquals("local", expanded.providerLabel)
        assertEquals("Golden hour coastal cliff, slow dolly in.", expanded.prompt)
    }

    @Test
    fun `falls back to configured cloud chat model when local model is not loaded`() = runBlocking {
        val cloudCfg = CloudApiConfig(
            enabled = true,
            baseUrl = "https://api.example.com/v1",
            apiKey = "sk-test",
            chatModel = "gpt-4o-mini",
        )
        val adapter = VideoPromptExpanderAdapter(
            isLocalModelLoaded = { false },
            streamLocal = { _, _ -> error("local should not be called when unloaded") },
            resolveCloudConfig = { cloudCfg },
            streamCloud = { _, _ ->
                flowOf(
                    GenerateEvent.Chunk("Rainy neon alley at night, steady tracking shot.", RuntimeStats(loaded = true)),
                    GenerateEvent.Done(RuntimeStats(loaded = true)),
                )
            },
        )

        val result = adapter.expand("雨夜霓虹小巷")
        assertTrue(result is VideoPromptExpandResult.Expanded)
        val expanded = result as VideoPromptExpandResult.Expanded
        assertEquals("Rainy neon alley at night, steady tracking shot.", expanded.prompt)
    }

    @Test
    fun `returns Unavailable honestly when neither local nor cloud chat model is available`() = runBlocking {
        val adapter = VideoPromptExpanderAdapter(
            isLocalModelLoaded = { false },
            streamLocal = { _, _ -> error("unexpected local call") },
            resolveCloudConfig = { null },
            streamCloud = { _, _ -> error("unexpected cloud call") },
        )

        val result = adapter.expand("小猫追蝴蝶")
        assertTrue(result is VideoPromptExpandResult.Unavailable)
        assertEquals(
            VideoPromptExpanderAdapter.UNAVAILABLE_REASON,
            (result as VideoPromptExpandResult.Unavailable).reason,
        )
    }

    @Test
    fun `returns Failed on blank input or stream error`() = runBlocking {
        val adapter = VideoPromptExpanderAdapter(
            isLocalModelLoaded = { true },
            streamLocal = { _, _ -> flowOf(GenerateEvent.Error("backend timeout", RuntimeStats(loaded = true))) },
            resolveCloudConfig = { null },
            streamCloud = { _, _ -> flowOf() },
        )

        val blankRes = adapter.expand("   ")
        assertTrue(blankRes is VideoPromptExpandResult.Failed)

        val errorRes = adapter.expand("雪山日出")
        assertTrue(errorRes is VideoPromptExpandResult.Failed)
        assertEquals("backend timeout", (errorRes as VideoPromptExpandResult.Failed).reason)
    }
}
