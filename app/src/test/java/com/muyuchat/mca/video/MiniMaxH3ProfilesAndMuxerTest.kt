package com.muyuchat.mca.video

import com.muyuchat.core.video.contract.VideoLoraBinding
import com.muyuchat.core.video.contract.VideoLocalBackend
import com.muyuchat.core.video.contract.VideoLocalEngine
import com.muyuchat.core.video.contract.VideoNodeTypeId
import com.muyuchat.core.video.contract.VideoNodeValue
import com.muyuchat.core.video.contract.VideoResolvedParams
import com.muyuchat.core.video.contract.isMiniMaxH3AlignedFrameCount
import com.muyuchat.core.video.contract.isWanAlignedFrameCount
import com.muyuchat.core.video.contract.resolveMiniMaxH3AlignedFrameCount
import com.muyuchat.feature.video.workspace.VideoWorkflowTemplates
import com.muyuchat.mca.video.codec.VideoAudioMuxer
import com.muyuchat.mca.video.model.HYPERFLOW_8STEP_SIGMAS
import com.muyuchat.mca.video.model.MiniMaxH3ComponentRole
import com.muyuchat.mca.video.model.MiniMaxH3Profiles
import com.muyuchat.mca.video.model.MiniMaxH3Recipe
import com.muyuchat.mca.video.model.MiniMaxH3Resolution
import com.muyuchat.mca.video.model.Wan22Ti2v5bProfiles
import com.muyuchat.mca.video.worker.MiniMaxH3WorkerSupport
import com.muyuchat.mca.video.workflow.VideoWorkflowCompiler
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MiniMaxH3ProfilesAndMuxerTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `pinned components have valid sha256 sizes and urls`() {
        assertEquals(8, MiniMaxH3Profiles.COMPONENTS.size)
        val hexRegex = Regex("^[0-9a-f]{64}$")
        MiniMaxH3Profiles.COMPONENTS.forEach { comp ->
            assertTrue("bad sha256 for ${comp.role}", hexRegex.matches(comp.sha256))
            assertTrue("bad size for ${comp.role}", comp.sizeBytes > 0L)
            assertTrue("bad url for ${comp.role}", comp.downloadUrl.startsWith("https://"))
        }
        assertTrue(MiniMaxH3Profiles.totalBytes() > 24L * 1024L * 1024L * 1024L)
        assertTrue(MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.DIT).required)
        assertTrue(MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.TEXT_ENCODER).required)
        assertTrue(MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.VIDEO_VAE).required)
        assertTrue(MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.LORA_TURBO_4STEP_R64).required)
        assertFalse(MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.AUDIO_VAE).required)
        assertFalse(MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.LORA_HYPERFLOW_8STEP).required)
        assertFalse(MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.LORA_TURBO_4STEP_V13).required)
        assertFalse(MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.LORA_TURBO_8STEP_V12).required)
    }

    @Test
    fun `hyperflow sigmas recipes flow shift and resolutions match spec`() {
        assertEquals(9, HYPERFLOW_8STEP_SIGMAS.size)
        assertEquals(1.0f, HYPERFLOW_8STEP_SIGMAS.first(), 0.0f)
        assertEquals(0.0f, HYPERFLOW_8STEP_SIGMAS.last(), 0.0f)
        for (i in 0 until HYPERFLOW_8STEP_SIGMAS.lastIndex) {
            assertTrue(HYPERFLOW_8STEP_SIGMAS[i] > HYPERFLOW_8STEP_SIGMAS[i + 1])
        }
        MiniMaxH3Resolution.entries.forEach { res ->
            assertTrue(res.width > 0 && res.width % 32 == 0)
            assertTrue(res.height > 0 && res.height % 32 == 0)
        }
        assertEquals(MiniMaxH3Recipe.TURBO_4STEP_R64, MiniMaxH3Recipe.fromId(null))
        assertEquals(MiniMaxH3Recipe.TURBO_4STEP_V13, MiniMaxH3Recipe.fromId("turbo_4step_v13"))
        assertEquals(MiniMaxH3Recipe.TURBO_8STEP_V12, MiniMaxH3Recipe.fromId("turbo_8step_v12"))
        assertEquals(MiniMaxH3Recipe.HYPERFLOW_8STEP, MiniMaxH3Recipe.fromId("hyperflow_8step"))
        assertEquals(12.0, MiniMaxH3Recipe.TURBO_4STEP_V13.flowShift, 0.0)
        assertEquals(12.0, MiniMaxH3Recipe.TURBO_8STEP_V12.flowShift, 0.0)
        assertEquals(12.0, MiniMaxH3Recipe.TURBO_4STEP_R64.flowShift, 0.0)
        assertEquals(0.0, MiniMaxH3Recipe.HYPERFLOW_8STEP.flowShift, 0.0)
        assertEquals(12.0, MiniMaxH3Recipe.TURBO_4STEP_V13.recommendedFlowShift(320, 192), 0.0)
        assertEquals(12.0, MiniMaxH3Recipe.TURBO_4STEP_V13.recommendedFlowShift(640, 352), 0.0)
        assertEquals(6.0, MiniMaxH3Recipe.TURBO_4STEP_V13.recommendedFlowShift(1280, 720), 0.0)
        assertEquals(0.0, MiniMaxH3Recipe.HYPERFLOW_8STEP.recommendedFlowShift(1280, 720), 0.0)
        assertEquals(8, MiniMaxH3Recipe.TURBO_8STEP_V12.steps)
        assertEquals(4, MiniMaxH3Recipe.TURBO_4STEP_V13.steps)
    }

    @Test
    fun `resolveVideoVaeFile defaults to stock 36l unless lightvae explicitly requested`() {
        val root = temp.newFolder("h3")
        val stock = File(root, MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.VIDEO_VAE).relativePath).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(8))
        }
        assertEquals(stock.path, MiniMaxH3Profiles.resolveVideoVaeFile(root, "auto").path)
        val light = File(root, MiniMaxH3Profiles.LIGHT_VAE_RELATIVE_PATH).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(8))
        }
        assertEquals(stock.path, MiniMaxH3Profiles.resolveVideoVaeFile(root, "auto").path)
        assertEquals(stock.path, MiniMaxH3Profiles.resolveVideoVaeFile(root, "stock_36l").path)
        assertEquals(light.path, MiniMaxH3Profiles.resolveVideoVaeFile(root, "lightvae_12l").path)
    }

    @Test
    fun `frame alignment stays isolated between wan22 and minimax h3`() {
        assertTrue(isMiniMaxH3AlignedFrameCount(5L))
        assertTrue(isMiniMaxH3AlignedFrameCount(22L))
        assertTrue(isMiniMaxH3AlignedFrameCount(39L))
        assertFalse(isMiniMaxH3AlignedFrameCount(21L))
        assertFalse(isMiniMaxH3AlignedFrameCount(23L))
        assertEquals(5L, resolveMiniMaxH3AlignedFrameCount(21L))
        assertEquals(22L, resolveMiniMaxH3AlignedFrameCount(22L))
        assertEquals(22L, resolveMiniMaxH3AlignedFrameCount(38L))
        assertTrue(isWanAlignedFrameCount(21L))
        assertFalse(isWanAlignedFrameCount(22L))
    }

    @Test
    fun `resolved params and compiler accept 22 frames only for minimax h3`() {
        val base = VideoResolvedParams(
            width = 480L,
            height = 288L,
            frames = 22L,
            fps = 24L,
            steps = 4L,
            sampler = "euler",
            guidance = VideoNodeValue.DecimalValue(10L, 1),
            flowShift = VideoNodeValue.DecimalValue(0L, 1),
            seed = 42L,
            promptSha256 = "a".repeat(64),
            negativePromptSha256 = null,
            imageRef = null,
            engine = VideoLocalEngine.MINIMAX_H3,
            externalBackend = VideoLocalBackend.CPU,
            loraSpecs = listOf(VideoLoraBinding("/tmp/r64.safetensors", 1.0)),
        )
        assertEquals(22L, base.frames)

        val rejected = runCatching {
            base.copy(engine = VideoLocalEngine.SDCPP_EXTERNAL)
        }
        assertTrue(rejected.isFailure)

        val doc = VideoWorkflowTemplates.textToVideoTemplate(prompt = "a puppy in meadow").let { template ->
            template.copy(
                nodes = template.nodes.map { node ->
                    when (node.typeId) {
                        VideoNodeTypeId.WAN_CONDITIONING.typeId -> node.copy(
                            params = node.params +
                                ("width" to VideoNodeValue.LongValue(480L)) +
                                ("height" to VideoNodeValue.LongValue(288L)) +
                                ("frames" to VideoNodeValue.LongValue(22L)),
                        )
                        VideoNodeTypeId.WAN_SAMPLER.typeId -> node.copy(
                            params = node.params +
                                ("steps" to VideoNodeValue.LongValue(8L)) +
                                ("guidance" to VideoNodeValue.DecimalValue(10L, 1)) +
                                ("flow_shift" to VideoNodeValue.DecimalValue(0L, 1)) +
                                ("sampler" to VideoNodeValue.TextValue("euler")),
                        )
                        VideoNodeTypeId.ENCODE_MP4.typeId -> node.copy(
                            params = node.params + ("fps" to VideoNodeValue.LongValue(24L)),
                        )
                        else -> node
                    }
                },
            )
        }
        val compiledH3 = VideoWorkflowCompiler.compile(
            document = doc,
            manifest = Wan22Ti2v5bProfiles.Q4_0_Q4_K_M,
            seedPolicy = VideoWorkflowCompiler.SeedPolicy.Fixed(7L),
            engine = VideoLocalEngine.MINIMAX_H3,
            externalBackend = VideoLocalBackend.CPU,
            loraSpecs = listOf(VideoLoraBinding("/tmp/hyperflow.safetensors", 1.0)),
        )
        assertTrue(compiledH3 is VideoWorkflowCompiler.Result.Compiled)

        val rejectedWan = VideoWorkflowCompiler.compile(
            document = doc,
            manifest = Wan22Ti2v5bProfiles.Q4_0_Q4_K_M,
            seedPolicy = VideoWorkflowCompiler.SeedPolicy.Fixed(7L),
            engine = VideoLocalEngine.SDCPP_EXTERNAL,
            externalBackend = VideoLocalBackend.HTP,
        )
        assertTrue(rejectedWan is VideoWorkflowCompiler.Result.Rejected)
    }

    @Test
    fun `worker payload attaches custom sigmas only for hyperflow`() {
        val hfName = MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.LORA_HYPERFLOW_8STEP)
            .relativePath.substringAfterLast('/')
        assertEquals(
            HYPERFLOW_8STEP_SIGMAS,
            MiniMaxH3WorkerSupport.sigmasForLoras(listOf("/models/loras/$hfName"), null),
        )
        assertTrue(
            MiniMaxH3WorkerSupport.sigmasForLoras(listOf("/models/loras/turbo_r64.safetensors"), "turbo_4step_r64").isEmpty(),
        )
        val payload = MiniMaxH3WorkerSupport.buildPayload(
            runDir = "/runs/1",
            stagingRoot = "/runs",
            modelRoot = File("/models"),
            ditPath = "/models/dit.gguf",
            textEncoderPath = "/models/te.gguf",
            vaePath = "/models/vae.safetensors",
            audioVaePath = "/models/audio.safetensors",
            prompt = "meadow",
            negativePrompt = "",
            width = 480,
            height = 288,
            frames = 22,
            fps = 24,
            steps = 8,
            seed = 42L,
            guidance = 1.0,
            sampler = "euler",
            threads = 6,
            loras = listOf("/models/loras/$hfName" to 1.0),
            customSigmas = HYPERFLOW_8STEP_SIGMAS,
        )
        assertEquals("minimax_h3", payload.getString("engine"))
        assertEquals("cpu", payload.getString("backend"))
        assertEquals("disk", payload.getString("paramsBackend"))
        assertEquals(9, payload.getJSONArray("customSigmas").length())

        val turboPayload = MiniMaxH3WorkerSupport.buildPayload(
            runDir = "/runs/2",
            stagingRoot = "/runs",
            modelRoot = File("/models"),
            ditPath = "/models/dit.gguf",
            textEncoderPath = "/models/te.gguf",
            vaePath = "/models/lightvae.safetensors",
            audioVaePath = "",
            prompt = "meadow",
            negativePrompt = "",
            width = 320,
            height = 192,
            frames = 5,
            fps = 24,
            steps = 4,
            seed = 42L,
            guidance = 1.0,
            flowShift = 6.0,
            sampler = "euler",
            threads = 6,
            loras = listOf("/models/loras/v13.safetensors" to 1.0),
            customSigmas = emptyList(),
        )
        assertEquals(6.0, turboPayload.getDouble("flowShift"), 0.001)
        assertFalse(turboPayload.has("initImagePath"))
        assertFalse(turboPayload.has("endImagePath"))

        val i2vaPayload = MiniMaxH3WorkerSupport.buildPayload(
            runDir = "/runs/3",
            stagingRoot = "/runs",
            modelRoot = File("/models"),
            ditPath = "/models/dit.gguf",
            textEncoderPath = "/models/te.gguf",
            vaePath = "/models/vae.safetensors",
            audioVaePath = "/models/audio.safetensors",
            prompt = "graceful dance",
            negativePrompt = "",
            width = 384,
            height = 640,
            frames = 22,
            fps = 24,
            steps = 6,
            seed = 42L,
            guidance = 1.0,
            flowShift = 12.0,
            sampler = "euler",
            threads = 6,
            loras = emptyList(),
            customSigmas = emptyList(),
            initImagePath = "/runs/3/input.image",
            endImagePath = "/runs/3/end.image",
        )
        assertEquals("/runs/3/input.image", i2vaPayload.getString("initImagePath"))
        assertEquals("/runs/3/end.image", i2vaPayload.getString("endImagePath"))
    }

    @Test
    fun `pcm16 wav parser validates synthetic stereo 32khz wav`() {
        val pcmSamples = 320 * 2
        val dataSize = pcmSamples * 2
        val out = ByteArrayOutputStream()
        fun putAscii(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun putLe32(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun putLe16(v: Int) = out.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()).array())
        putAscii("RIFF"); putLe32(36 + dataSize); putAscii("WAVE")
        putAscii("fmt "); putLe32(16); putLe16(1); putLe16(2); putLe32(32000); putLe32(32000 * 4); putLe16(4); putLe16(16)
        putAscii("data"); putLe32(dataSize)
        out.write(ByteArray(dataSize))

        val wav = temp.newFile("sample.wav").apply { writeBytes(out.toByteArray()) }
        val parsed = VideoAudioMuxer.parsePcm16Wav(wav)
        assertNotNull(parsed)
        assertEquals(32000, parsed!!.sampleRate)
        assertEquals(2, parsed.channels)
        assertEquals(44L, parsed.dataOffset)
        assertEquals(dataSize.toLong(), parsed.dataSize)

        val bad = temp.newFile("bad.wav").apply { writeBytes(ByteArray(12)) }
        assertNull(VideoAudioMuxer.parsePcm16Wav(bad))
    }

    @Test
    fun `style loras resolve exact file sizes and weights for multi lora stacking`() {
        val ids = com.muyuchat.core.video.contract.MiniMaxH3StyleLoraIds
        assertEquals(listOf(ids.DANCE_CHOREO, ids.REALISM_PEOPLE, ids.TIKTOK_V2), ids.ORDERED)
        assertEquals(0.75, ids.DEFAULT_WEIGHTS[ids.DANCE_CHOREO]!!, 0.0)
        assertEquals(0.65, ids.DEFAULT_WEIGHTS[ids.REALISM_PEOPLE]!!, 0.0)
        assertEquals(0.55, ids.DEFAULT_WEIGHTS[ids.TIKTOK_V2]!!, 0.0)
        val hexRegex = Regex("^[0-9a-f]{64}$")
        com.muyuchat.mca.video.model.MiniMaxH3StyleLora.entries.forEach { spec ->
            assertTrue("bad sha for ${spec.id}", hexRegex.matches(spec.sha256))
            assertTrue("bad size for ${spec.id}", spec.sizeBytes > 0L)
            assertTrue("bad weight for ${spec.id}", spec.defaultWeight in 0.1..2.0)
        }
        val root = temp.newFolder("h3-style")
        assertNull(MiniMaxH3Profiles.resolveStyleLoraFile(root, ids.REALISM_PEOPLE))
        val target = File(root, com.muyuchat.mca.video.model.MiniMaxH3StyleLora.REALISM_PEOPLE.relativePath)
        target.parentFile?.mkdirs()
        target.writeBytes(ByteArray(16))
        // Wrong size must not pass resolution.
        assertNull(MiniMaxH3Profiles.resolveStyleLoraFile(root, ids.REALISM_PEOPLE))
        assertEquals(
            192,
            MiniMaxH3Resolution.PORTRAIT_192X320.width,
        )
        assertEquals(
            320,
            MiniMaxH3Resolution.PORTRAIT_192X320.height,
        )
        assertEquals(
            12.0,
            MiniMaxH3Recipe.TURBO_4STEP_R64.recommendedFlowShift(192, 320),
            0.0,
        )
    }

    @Test
    fun `dit selector and esrgan upscaler enforce exact sizes with graceful fallback`() {
        val root = temp.newFolder("h3-dit-upscale")
        val q2 = File(root, MiniMaxH3Profiles.component(MiniMaxH3ComponentRole.DIT).relativePath).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(16))
        }
        // Without Q4_K or Flash 14B on disk, selector falls back cleanly to Q2_K_XL (never blocks).
        assertEquals(q2.path, MiniMaxH3Profiles.resolveDitFile(root, "q2_k_xl").path)
        assertEquals(q2.path, MiniMaxH3Profiles.resolveDitFile(root, "q4_k").path)
        assertEquals(q2.path, MiniMaxH3Profiles.resolveDitFile(root, "flash_14b").path)

        val badFlash = File(root, MiniMaxH3Profiles.DIT_FLASH14B_Q4KM_RELATIVE_PATH).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(32))
        }
        assertTrue(MiniMaxH3Profiles.isFlash14bDit(badFlash))
        assertEquals(q2.path, MiniMaxH3Profiles.resolveDitFile(root, "flash_14b").path)
        val badFlashQ6 = File(root, MiniMaxH3Profiles.DIT_FLASH14B_Q6K_RELATIVE_PATH).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(32))
        }
        assertTrue(MiniMaxH3Profiles.isFlash14bQ6kDit(badFlashQ6))
        assertTrue(MiniMaxH3Profiles.isFlash14bDit(badFlashQ6))
        assertEquals(q2.path, MiniMaxH3Profiles.resolveDitFile(root, "flash_14b_q6k").path)

        assertNull(MiniMaxH3Profiles.resolveUpscalerFile(root, 4))
        assertNull(MiniMaxH3Profiles.resolveUpscalerFile(root, 2))
        val badUp = File(root, MiniMaxH3Profiles.UPSCALER_ESRGAN_X4_RELATIVE_PATH).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(16))
        }
        assertNull(MiniMaxH3Profiles.resolveUpscalerFile(root, 4))
        assertTrue(badUp.isFile)
        val badUpX2 = File(root, MiniMaxH3Profiles.UPSCALER_ESRGAN_X2PLUS_RELATIVE_PATH).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(16))
        }
        assertNull(MiniMaxH3Profiles.resolveUpscalerFile(root, 2))
        assertTrue(badUpX2.isFile)
        assertNull(MiniMaxH3Profiles.resolveFaceRestoreFiles(root))

        val payloadOff = MiniMaxH3WorkerSupport.buildPayload(
            runDir = "/runs/3",
            stagingRoot = "/runs",
            modelRoot = root,
            ditPath = q2.path,
            textEncoderPath = "/te.gguf",
            vaePath = "/vae.safetensors",
            audioVaePath = "",
            prompt = "portrait",
            negativePrompt = "",
            width = 288,
            height = 480,
            frames = 5,
            fps = 24,
            steps = 6,
            seed = 7L,
            guidance = 1.0,
            flowShift = 12.0,
            sampler = "euler",
            threads = 6,
            loras = emptyList(),
            customSigmas = emptyList(),
        )
        assertFalse(payloadOff.has("upscaleModelPath"))
        val payload2x = MiniMaxH3WorkerSupport.buildPayload(
            runDir = "/runs/4",
            stagingRoot = "/runs",
            modelRoot = root,
            ditPath = badFlash.path,
            textEncoderPath = "/te.gguf",
            vaePath = "/vae.safetensors",
            audioVaePath = "",
            prompt = "portrait",
            negativePrompt = "",
            width = 288,
            height = 480,
            frames = 5,
            fps = 24,
            steps = 6,
            seed = 7L,
            guidance = 1.0,
            flowShift = 12.0,
            sampler = "euler",
            threads = 6,
            loras = emptyList(),
            customSigmas = emptyList(),
            upscaleModelPath = badUp.path,
            upscaleFactor = 2,
        )
        assertEquals(badUp.path, payload2x.getString("upscaleModelPath"))
        assertEquals(2, payload2x.getInt("upscaleFactor"))
        assertEquals("htp", payload2x.getString("upscaleBackend"))
        assertEquals(256, payload2x.getInt("upscaleTileSize"))

        val payloadX2Plus = MiniMaxH3WorkerSupport.buildPayload(
            runDir = "/runs/5",
            stagingRoot = "/runs",
            modelRoot = root,
            ditPath = badFlash.path,
            textEncoderPath = "/te.gguf",
            vaePath = "/vae.safetensors",
            audioVaePath = "",
            prompt = "portrait",
            negativePrompt = "",
            width = 288,
            height = 480,
            frames = 5,
            fps = 24,
            steps = 6,
            seed = 7L,
            guidance = 1.0,
            flowShift = 12.0,
            sampler = "euler",
            threads = 6,
            loras = emptyList(),
            customSigmas = emptyList(),
            upscaleModelPath = badUpX2.path,
            upscaleFactor = 2,
        )
        assertEquals(512, payloadX2Plus.getInt("upscaleTileSize"))
    }

    @Test
    fun `publisher upscale metadata accepts verified 2x and 4x and rejects mismatches`() {
        val runDir = kotlin.io.path.createTempDirectory("mmh3_pub_up_").toFile()
        try {
            val meta = File(runDir, com.muyuchat.mca.video.media.VideoMediaPublisher.NATIVE_EFFECTIVE_META_NAME)
            // Missing file stays strict
            assertNull(com.muyuchat.mca.video.media.VideoMediaPublisher.readUpscaleMeta(runDir, 288, 480))
            // Valid 2x
            meta.writeText("""{"upscaled":true,"upscaleFactor":2,"width":576,"height":960}""")
            val twoX = com.muyuchat.mca.video.media.VideoMediaPublisher.readUpscaleMeta(runDir, 288, 480)
            assertNotNull(twoX)
            assertEquals(576, twoX!!.width)
            assertEquals(960, twoX.height)
            assertEquals(2, twoX.factor)
            // Valid 4x
            meta.writeText("""{"upscaled":true,"upscaleFactor":4,"width":1152,"height":1920}""")
            val fourX = com.muyuchat.mca.video.media.VideoMediaPublisher.readUpscaleMeta(runDir, 288, 480)
            assertNotNull(fourX)
            assertEquals(1152, fourX!!.width)
            assertEquals(1920, fourX.height)
            // upscaled=false rejected
            meta.writeText("""{"upscaled":false,"upscaleFactor":2,"width":576,"height":960}""")
            assertNull(com.muyuchat.mca.video.media.VideoMediaPublisher.readUpscaleMeta(runDir, 288, 480))
            // Factor outside {2, 4} rejected
            meta.writeText("""{"upscaled":true,"upscaleFactor":3,"width":864,"height":1440}""")
            assertNull(com.muyuchat.mca.video.media.VideoMediaPublisher.readUpscaleMeta(runDir, 288, 480))
            // Tampered dimension rejected
            meta.writeText("""{"upscaled":true,"upscaleFactor":2,"width":576,"height":900}""")
            assertNull(com.muyuchat.mca.video.media.VideoMediaPublisher.readUpscaleMeta(runDir, 288, 480))
        } finally {
            runDir.deleteRecursively()
        }
    }

    @Test
    fun `flash 14b schedule defaults to 6 steps and overrides cleanly to baked-anchored 8 steps`() {
        val def = MiniMaxH3Profiles.flash14bSchedule("turbo_4step_r64", 288, 480)
        assertEquals(6, def.first)
        assertTrue(def.second.isEmpty())

        val lowRes = MiniMaxH3Profiles.flash14bSchedule("hyperflow_8step", 288, 480)
        assertEquals(8, lowRes.first)
        assertEquals(9, lowRes.second.size)
        assertEquals(1.0f, lowRes.second.first(), 1e-6f)
        assertEquals(0.0f, lowRes.second.last(), 1e-6f)
        assertTrue(lowRes.second.zipWithNext().all { (a, b) -> a > b })
        // Preserves baked Flash 14B 6-step low-noise anchors (0.6748, 0.3852, 0.1591).
        assertEquals(0.6747557f, lowRes.second[4], 1e-5f)
        assertEquals(0.3852237f, lowRes.second[6], 1e-5f)
        assertEquals(0.1590553f, lowRes.second[7], 1e-5f)

        val highRes = MiniMaxH3Profiles.flash14bSchedule("turbo_8step_v12", 1024, 576)
        assertEquals(8, highRes.first)
        assertEquals(9, highRes.second.size)
        assertEquals(0.5091557f, highRes.second[4], 1e-5f)
        assertEquals(0.0863988f, highRes.second[7], 1e-5f)
        assertTrue(highRes.second.zipWithNext().all { (a, b) -> a > b })
    }
}
