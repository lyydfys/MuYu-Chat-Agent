package com.muyuchat.mca.debug

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Base64
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.muyuchat.api.local.ImageGenerationApiContract
import com.muyuchat.api.local.LocalApiRuntime
import com.muyuchat.api.local.McaLoopbackServer
import com.muyuchat.api.local.imagePromptExecutionSha256
import com.muyuchat.core.designsystem.McaTheme
import com.muyuchat.core.nativebridge.NativeMnnDiffusionBridge
import com.muyuchat.core.nativebridge.NativeQnnBridge
import com.muyuchat.core.sdnative.NativeStableDiffusionBridge
import com.muyuchat.feature.chat.ChatContentActions
import com.muyuchat.feature.chat.ChatConversationActions
import com.muyuchat.feature.chat.ChatGenerationActions
import com.muyuchat.feature.chat.ChatImageActions
import com.muyuchat.feature.chat.ChatModelChoice
import com.muyuchat.feature.chat.ChatScreen
import com.muyuchat.feature.chat.ChatScreenActions
import com.muyuchat.feature.chat.ChatShellActions
import com.muyuchat.feature.chat.ChatUiState
import com.muyuchat.feature.chat.ImageGenerationUiTaskMode
import com.muyuchat.feature.settings.LocalApiToolScreen
import com.muyuchat.feature.settings.SettingsUiState
import com.muyuchat.mca.CloudApiConfig
import com.muyuchat.mca.CloudImageApiFormat
import com.muyuchat.mca.CloudImageProvider
import com.muyuchat.mca.CloudImageRequest
import com.muyuchat.mca.ImageInpaintCropStitch
import com.muyuchat.mca.LocalImageGenerationOptions
import com.muyuchat.mca.LocalImageModelFamily
import com.muyuchat.mca.LocalImageModelRecord
import com.muyuchat.mca.LocalImagePreparedInput
import com.muyuchat.mca.LocalImagePreparedUpscaler
import com.muyuchat.mca.LocalImageProvider
import com.muyuchat.mca.LocalImageQnnAspectPadAdapter
import com.muyuchat.mca.LocalImageRuntime
import com.muyuchat.mca.LocalImageVerificationStatus
import com.muyuchat.mca.listCloudImageModels
import com.muyuchat.mca.qnnImageVerificationStampFor
import com.muyuchat.mca.qnnRuntimeDirectoryResolutionFor
import com.muyuchat.mca.readCommunityBundleConfigDefaults
import com.muyuchat.mca.scanCommunityQnnPatchInventory
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URL
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/**
 * Debug-only isolated on-device verification host (`android:process=":parity_probe"`).
 *
 * Exercises all Local Dream parity capabilities on physical ARM64/NPU hardware without touching
 * real user SharedPreferences, real API keys, or existing chat models. Never packaged into release.
 */
class LocalDreamParityProbeActivity : ComponentActivity() {

    private val runId = UUID.randomUUID().toString()
    private val isolatedPrefNames = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private var preExistingOwnedInputFiles: Set<String> = emptySet()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val ownedInputDir = File(filesDir, "generation_image_inputs")
        preExistingOwnedInputFiles = ownedInputDir.listFiles()?.map { it.name }?.toSet().orEmpty()

        val uiMode = intent?.getStringExtra("ui_mode").orEmpty().trim().ifBlank { "sketch" }
        val shouldRunSuites = intent?.getBooleanExtra("run_suites", uiMode == "sketch") ?: (uiMode == "sketch")

        setContent {
            McaTheme {
                if (uiMode == "peer_card") {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        LocalApiToolScreen(
                            state = SettingsUiState(
                                apiEnabled = true,
                                restEnabled = true,
                                apiKey = "mca-probe-preview-only",
                                localApiAddress = "http://127.0.0.1:11435/v1",
                                openApiAddress = "http://${detectWlanIpv4() ?: "192.168.3.135"}:11435/v1"
                            ),
                            onApiToggle = {},
                            onRestToggle = {},
                            onBack = { finish() }
                        )
                    }
                } else {
                    val host = LocalContext.current
                    val isolated = remember(host) {
                        object : ContextWrapper(host) {
                            override fun getApplicationContext(): Context = this
                            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                                val testName = "parity-probe-$runId-$name"
                                isolatedPrefNames += testName
                                return super.getSharedPreferences(testName, mode)
                            }
                        }
                    }
                    val testModel = remember {
                        ChatModelChoice(
                            id = "probe-sdxl-qnn",
                            displayName = "Probe SDXL QNN",
                            supportedImageTaskModes = setOf(
                                ImageGenerationUiTaskMode.TEXT_TO_IMAGE,
                                ImageGenerationUiTaskMode.IMG2IMG,
                                ImageGenerationUiTaskMode.INPAINT,
                                ImageGenerationUiTaskMode.EDIT
                            ),
                            imageDefaultWidth = 512,
                            imageDefaultHeight = 512,
                            imageMinWidth = 512,
                            imageMaxWidth = 1_024,
                            imageMinHeight = 512,
                            imageMaxHeight = 1_024
                        )
                    }
                    var state by remember {
                        mutableStateOf(
                            ChatUiState(
                                imageModels = listOf(testModel),
                                selectedImageModelId = testModel.id,
                                selectedImageModelName = testModel.displayName
                            )
                        )
                    }
                    CompositionLocalProvider(LocalContext provides isolated) {
                        ChatScreen(
                            state = state,
                            actions = ChatScreenActions(
                                conversation = ChatConversationActions(
                                    onClearHistory = {},
                                    onDeleteConversation = {},
                                    onDeleteMessage = {},
                                    onExportConversation = {},
                                    onRenameConversation = { _, _ -> },
                                    onSelectConversation = {},
                                    onTogglePinConversation = {},
                                    onCreateConversationForAssistant = {},
                                    onRegenerate = {}
                                ),
                                generation = ChatGenerationActions(
                                    onInputChange = { state = state.copy(input = it) },
                                    onSend = {},
                                    onSendImagePrompt = {},
                                    onStop = {},
                                    onReasoningModeChange = {},
                                    onUploadFile = {},
                                    releaseGenerationImageGrantsIfCoordinatorIdle = { release -> release(); true }
                                ),
                                content = ChatContentActions(),
                                image = ChatImageActions(onImportImageModel = {}),
                                shell = ChatShellActions(
                                    onOpenModels = {},
                                    onOpenRecommendedModels = {},
                                    onOpenSettings = {},
                                    onOpenAgent = {},
                                    onOpenApi = {},
                                    onImportChatModel = {}
                                )
                            )
                        )
                    }
                }
            }
        }

        if (shouldRunSuites) {
            Thread({ runAllBackendSuites() }, "mca-parity-probe").start()
        }
    }

    override fun onDestroy() {
        isolatedPrefNames.forEach { name ->
            runCatching { deleteSharedPreferences(name) }
        }
        val ownedInputDir = File(filesDir, "generation_image_inputs")
        ownedInputDir.listFiles()
            ?.filter { it.name !in preExistingOwnedInputFiles }
            ?.forEach { runCatching { it.delete() } }
        super.onDestroy()
    }

    private fun runAllBackendSuites() {
        val evidenceDir = File(getExternalFilesDir("image_bench"), "parity_verify").apply { mkdirs() }
        val reportFile = File(evidenceDir, "parity_probe_report.json")
        val fixtureRoot = File(cacheDir, "parity-probe-$runId").apply { mkdirs() }
        val suites = JSONObject()
        val startedAtMs = System.currentTimeMillis()
        var allPassed = true

        fun runSuite(name: String, block: () -> JSONObject) {
            val t0 = System.nanoTime()
            val entry = try {
                block().put("status", "PASS")
            } catch (t: Throwable) {
                allPassed = false
                Log.e(TAG, "Suite $name FAILED", t)
                JSONObject()
                    .put("status", "FAIL")
                    .put("errorType", t::class.java.name)
                    .put("error", t.message.orEmpty())
                    .put("stack", Log.getStackTraceString(t).take(4_000))
            }
            entry.put("elapsedMs", (System.nanoTime() - t0) / 1_000_000L)
            suites.put(name, entry)
        }

        try {
            runSuite("arm64_native_bridges") { verifyArm64NativeBridges(fixtureRoot) }
            runSuite("qnn_htp_4x_tiled_upscaler") { verifyQnnHtpTiledUpscaler(fixtureRoot, evidenceDir) }
            runSuite("aspect_pad_and_chamfer_stitch") { verifyAspectPadAndChamferStitch(fixtureRoot) }
            runSuite("lan_peer_sd_webui_roundtrip") { verifyLanPeerSdWebUiRoundTrip() }
            runSuite("qnn_diffusion_bundle_e2e") { verifyQnnDiffusionBundleE2E(evidenceDir) }
        } finally {
            fixtureRoot.deleteRecursively()
        }

        val report = JSONObject()
            .put("completed", true)
            .put("status", if (allPassed) "PASS" else "FAIL")
            .put("pid", Process.myPid())
            .put("deviceModel", Build.MODEL)
            .put("socModel", if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.HARDWARE)
            .put("sdkInt", Build.VERSION.SDK_INT)
            .put("totalElapsedMs", System.currentTimeMillis() - startedAtMs)
            .put("suites", suites)

        val tmp = File(evidenceDir, "parity_probe_report.json.tmp")
        tmp.writeText(report.toString(2))
        check(tmp.renameTo(reportFile)) { "Failed to publish parity_probe_report.json" }
        Log.i(TAG, "PARITY_PROBE_DONE status=${report.optString("status")} elapsedMs=${report.optLong("totalElapsedMs")}")
    }

    private fun verifyArm64NativeBridges(fixtureRoot: File): JSONObject {
        check(NativeQnnBridge.isAvailable) { "NativeQnnBridge unavailable: ${NativeQnnBridge.loadError}" }
        check(NativeQnnBridge.runnerReady) { "NativeQnnBridge runnerReady=false" }
        check(NativeMnnDiffusionBridge.isAvailable) { "NativeMnnDiffusionBridge unavailable: ${NativeMnnDiffusionBridge.loadError}" }
        check(NativeMnnDiffusionBridge.runnerReady) { "NativeMnnDiffusionBridge runnerReady=false" }
        check(NativeStableDiffusionBridge.isAvailable) { "NativeStableDiffusionBridge unavailable: ${NativeStableDiffusionBridge.loadError}" }

        val sdConfig = JSONObject(NativeStableDiffusionBridge().getNativeConfig())
        check(sdConfig.has("hexagonBuilt") && sdConfig.has("hexagonAvailable")) {
            "sdConfig missing hexagon fields: $sdConfig"
        }
        if (sdConfig.optString("arch") == "arm64") {
            check(sdConfig.optBoolean("hexagonBuilt", false)) {
                "ARM64 build expected hexagonBuilt=true, got: $sdConfig"
            }
        }
        val resolution = qnnRuntimeDirectoryResolutionFor(applicationContext, fixtureRoot)
        check(resolution.directories.isNotEmpty()) { "No QNN runtime directories resolved" }
        val inspectRaw = NativeQnnBridge().inspectRuntime(JSONArray(resolution.directories).toString())
        val inspectJson = JSONObject(inspectRaw)
        check(inspectJson.optBoolean("ready", false) && inspectJson.optBoolean("loadable", false)) {
            "QNN HTP runtime inspection failed: $inspectRaw"
        }
        return JSONObject()
            .put("qnnAvailable", true)
            .put("mnnAvailable", true)
            .put("sdAvailable", true)
            .put("hexagonBuilt", sdConfig.optBoolean("hexagonBuilt"))
            .put("hexagonAvailable", sdConfig.optBoolean("hexagonAvailable"))
            .put("hexagonProbeNote", sdConfig.optString("hexagonProbeNote"))
            .put("sdConfig", sdConfig)
            .put("qnnRuntimeInspect", inspectJson)
    }

    private fun verifyQnnHtpTiledUpscaler(fixtureRoot: File, evidenceDir: File): JSONObject {
        val stagedFile = File("/data/local/tmp/mca-parity-verify/upscaler_8gen4.bin")
        check(stagedFile.isFile && stagedFile.length() > 1_000_000L) {
            "Staged QNN upscaler binary missing at ${stagedFile.absolutePath}"
        }
        val modelCopy = File(fixtureRoot, "realesrgan_x4plus_anime_6b_8gen4.bin")
        stagedFile.copyTo(modelCopy, overwrite = true)
        val modelSha = sha256File(modelCopy)
        val upscaler = LocalImagePreparedUpscaler(
            id = UUID.randomUUID().toString(),
            name = "RealESRGAN Anime 6B QNN 8Elite",
            path = modelCopy.canonicalPath,
            sha256 = modelSha,
            sizeBytes = modelCopy.length()
        )

        val input240 = File(fixtureRoot, "input_240x240.png")
        writeStructuredTestPng(input240, 240, 240)
        val prepared240 = LocalImagePreparedInput(
            path = input240.canonicalPath,
            mimeType = "image/png",
            sha256 = sha256File(input240),
            sizeBytes = input240.length(),
            width = 240,
            height = 240
        )

        val provider = LocalImageProvider(applicationContext)
        val t0 = System.nanoTime()
        val result4x = runBlocking {
            provider.upscale(input = prepared240, upscaler = upscaler, targetScale = 4)
        }
        val elapsed4xMs = (System.nanoTime() - t0) / 1_000_000L

        check(result4x.mimeType == "image/png" && result4x.bytes.isNotEmpty()) { "Empty 4x upscale result" }
        val outBmp = BitmapFactory.decodeByteArray(result4x.bytes, 0, result4x.bytes.size)
            ?: error("Unable to decode 4x upscaled PNG")
        val distinctQuadrants = try {
            check(outBmp.width == 960 && outBmp.height == 960) {
                "Expected 960x960 output, got ${outBmp.width}x${outBmp.height}"
            }
            setOf(
                outBmp.getPixel(160, 160),
                outBmp.getPixel(800, 160),
                outBmp.getPixel(160, 800),
                outBmp.getPixel(800, 800)
            ).size
        } finally {
            outBmp.recycle()
        }
        check(distinctQuadrants >= 3) { "Upscaled image lacks expected color structure: distinct=$distinctQuadrants" }

        val meta4x = JSONObject(requireNotNull(result4x.executionMetadataJson))
        val ne4x = meta4x.getJSONObject("nativeEffective")
        check(meta4x.optBoolean("ok", false)) { "4x ok=false: $meta4x" }
        check(meta4x.optBoolean("nativeExecution", false)) { "4x nativeExecution=false" }
        check(ne4x.optString("runtime") == "QNN_HTP") { "Unexpected runtime: ${ne4x.optString("runtime")}" }
        check(ne4x.optString("operation") == "QNN_HTP_UPSCALE") { "Unexpected op: ${ne4x.optString("operation")}" }
        check(!ne4x.optBoolean("fallback", true)) { "Unexpected fallback=true" }
        check(ne4x.optInt("nativeScale", -1) == 4) { "Unexpected nativeScale=${ne4x.optInt("nativeScale")}" }
        check(ne4x.optLong("physicalComputeCount", -1L) == 4L) {
            "Expected 4 tiles for 240x240, got ${ne4x.optLong("physicalComputeCount", -1L)} in $ne4x"
        }
        check(ne4x.optBoolean("tiledExecution", false)) { "Expected tiledExecution=true for 240x240" }

        // Run B: 128x128 -> 256x256 (targetScale=2, 1 tile + filtered post-resize)
        val input128 = File(fixtureRoot, "input_128x128.png")
        writeStructuredTestPng(input128, 128, 128)
        val prepared128 = LocalImagePreparedInput(
            path = input128.canonicalPath,
            mimeType = "image/png",
            sha256 = sha256File(input128),
            sizeBytes = input128.length(),
            width = 128,
            height = 128
        )
        val t2 = System.nanoTime()
        val result2x = runBlocking {
            provider.upscale(input = prepared128, upscaler = upscaler, targetScale = 2)
        }
        val elapsed2xMs = (System.nanoTime() - t2) / 1_000_000L
        val out2x = BitmapFactory.decodeByteArray(result2x.bytes, 0, result2x.bytes.size)
            ?: error("Unable to decode 2x upscaled PNG")
        try {
            check(out2x.width == 256 && out2x.height == 256) {
                "Expected 256x256 output, got ${out2x.width}x${out2x.height}"
            }
        } finally {
            out2x.recycle()
        }
        val meta2x = JSONObject(requireNotNull(result2x.executionMetadataJson))
        check(meta2x.getJSONObject("nativeEffective").optLong("physicalComputeCount", -1L) == 1L) {
            "Expected 1 tile for 128x128, got ${meta2x.getJSONObject("nativeEffective").optLong("physicalComputeCount", -1L)}"
        }
        check(meta2x.getJSONObject("productOutput").optBoolean("postResizeApplied", false)) {
            "Expected postResizeApplied=true for 2x target"
        }

        input240.copyTo(File(evidenceDir, "input_240x240.png"), overwrite = true)
        File(evidenceDir, "output_960x960_htp.png").writeBytes(result4x.bytes)

        return JSONObject()
            .put("upscalerSha256", modelSha)
            .put("upscalerSizeBytes", modelCopy.length())
            .put("elapsed4xMs", elapsed4xMs)
            .put("elapsed2xMs", elapsed2xMs)
            .put("output4xBytes", result4x.bytes.size)
            .put("output4xSha256", sha256Bytes(result4x.bytes))
            .put("distinctQuadrants", distinctQuadrants)
            .put("executionMetadata4x", meta4x)
            .put("executionMetadata2x", meta2x)
    }

    private fun verifyAspectPadAndChamferStitch(fixtureRoot: File): JSONObject {
        val geometry = requireNotNull(
            LocalImageQnnAspectPadAdapter.computeGeometryOrNull(1_024, 768, 1_024)
        )
        val blueSrc = File(fixtureRoot, "blue_768x1024.png")
        writeSolidPng(blueSrc, 768, 1_024, Color.rgb(30, 100, 230))
        val padded = LocalImageQnnAspectPadAdapter.preparePaddedInpaintFiles(
            outputDir = fixtureRoot,
            requestToken = "padtest",
            geometry = geometry,
            existingSourceFile = blueSrc
        )
        val paddedBmp = BitmapFactory.decodeFile(padded.paddedSourceFile.absolutePath)
            ?: error("Unable to decode padded bitmap")
        try {
            check(paddedBmp.width == 1_024 && paddedBmp.height == 1_024)
            val borderPx = paddedBmp.getPixel(64, 512)
            check(abs(Color.red(borderPx) - 0x7F) <= 1 && abs(Color.green(borderPx) - 0x7F) <= 1 && abs(Color.blue(borderPx) - 0x7F) <= 1)
            val centerPx = paddedBmp.getPixel(512, 512)
            check(Color.red(centerPx) == 30 && Color.green(centerPx) == 100 && Color.blue(centerPx) == 230)
        } finally {
            paddedBmp.recycle()
        }

        val croppedBytes = LocalImageQnnAspectPadAdapter.cropPngBytes(padded.paddedSourceFile.readBytes(), geometry)
        val croppedBmp = BitmapFactory.decodeByteArray(croppedBytes, 0, croppedBytes.size)
            ?: error("Unable to decode auto-cropped bitmap")
        try {
            check(croppedBmp.width == 768 && croppedBmp.height == 1_024)
            val px = croppedBmp.getPixel(384, 512)
            check(Color.red(px) == 30 && Color.green(px) == 100 && Color.blue(px) == 230)
        } finally {
            croppedBmp.recycle()
        }

        val fullSrc = File(fixtureRoot, "full_src_1024x768.png")
        val fullMask = File(fixtureRoot, "full_mask_1024x768.png")
        writeSolidPng(fullSrc, 1_024, 768, Color.rgb(20, 40, 90))
        val maskBmp = Bitmap.createBitmap(1_024, 768, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(maskBmp)
            c.drawColor(Color.BLACK)
            val p = Paint().apply { color = Color.WHITE }
            c.drawRect(440f, 320f, 560f, 440f, p)
            FileOutputStream(fullMask).use { maskBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            maskBmp.recycle()
        }

        val cropped = requireNotNull(
            ImageInpaintCropStitch.prepareCroppedInpaintFiles(
                outputDir = fixtureRoot,
                requestToken = "stitchtest",
                fullSourceFile = fullSrc,
                fullMaskFile = fullMask,
                targetWidth = 512,
                targetHeight = 512
            )
        )
        check(cropped.region.width < 1_024 && cropped.region.height < 768)

        val orangePatchBytes = encodeSolidPngBytes(512, 512, Color.rgb(240, 130, 30))
        val stitchedBytes = ImageInpaintCropStitch.stitchInpaintedPngBytesOntoSource(orangePatchBytes, cropped)
        val stitched = BitmapFactory.decodeByteArray(stitchedBytes, 0, stitchedBytes.size)
            ?: error("Unable to decode stitched bitmap")
        val edgeRed: Int
        try {
            check(stitched.width == 1_024 && stitched.height == 768)
            val corner = stitched.getPixel(16, 16)
            check(Color.red(corner) == 20 && Color.green(corner) == 40 && Color.blue(corner) == 90)
            val center = stitched.getPixel(500, 380)
            check(Color.red(center) > 220 && Color.blue(center) < 45)
            edgeRed = Color.red(stitched.getPixel(444, 380))
            check(edgeRed in 21..239) { "Expected smoothstep feathered transition R in 21..239, got $edgeRed" }
        } finally {
            stitched.recycle()
        }
        return JSONObject()
            .put("aspectPadRestored", "768x1024")
            .put("cropRegion", "${cropped.region.width}x${cropped.region.height}")
            .put("chamferFeatherEdgeRed", edgeRed)
    }

    private fun verifyLanPeerSdWebUiRoundTrip(): JSONObject {
        val owner = Any()
        val samplePngBytes = encodeSolidPngBytes(512, 512, Color.rgb(64, 180, 220))
        val samplePngB64 = Base64.encodeToString(samplePngBytes, Base64.NO_WRAP)
        val samplePngSha = sha256Bytes(samplePngBytes)

        LocalApiRuntime.claimOwner(owner) {}
        LocalApiRuntime.modelsJsonProvider = {
            JSONObject()
                .put(
                    "data",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("id", "qwen3-local-chat")
                                .put("displayName", "Qwen3 Chat")
                                .put("type", "chat")
                        )
                        .put(
                            JSONObject()
                                .put("id", "qnn-sdxl-peer")
                                .put("internal_id", "qnn-sdxl-peer")
                                .put("displayName", "Illustrious XL Peer")
                                .put("type", "image_generation")
                                .put("sha256", "b".repeat(64))
                        )
                )
                .toString()
        }
        LocalApiRuntime.imageGenerationProvider = { requestId, body ->
            buildValidImageProviderResponse(
                requestId = requestId,
                requestBody = body,
                modelId = "qnn-sdxl-peer",
                pngB64 = samplePngB64,
                pngSizeBytes = samplePngBytes.size,
                pngSha256 = samplePngSha
            )
        }
        LocalApiRuntime.publishBindings()

        val port = ServerSocket(0).use { it.localPort }
        val apiKey = "device-peer-verify-key"
        val server = McaLoopbackServer(port = port, bindHost = "0.0.0.0", apiKey = apiKey)
        server.start()
        try {
            val unauthCode = httpGetCode("http://127.0.0.1:$port/sdapi/v1/sd-models", null)
            check(unauthCode == 401) { "Expected 401 unauthenticated, got $unauthCode" }

            val samplersCode = httpGetCode("http://127.0.0.1:$port/sdapi/v1/samplers", apiKey)
            check(samplersCode == 200) { "Expected 200 /sdapi/v1/samplers, got $samplersCode" }

            val optionsCode = httpGetCode("http://127.0.0.1:$port/sdapi/v1/options", apiKey)
            check(optionsCode == 200) { "Expected 200 /sdapi/v1/options, got $optionsCode" }

            val loopbackConfig = CloudApiConfig(
                enabled = true,
                baseUrl = "http://127.0.0.1:$port",
                apiKey = apiKey,
                imageApiFormat = CloudImageApiFormat.SD_WEBUI,
                imageModel = "qnn-sdxl-peer",
                imageSize = "512x512"
            )
            val listed = runBlocking { listCloudImageModels(loopbackConfig).getOrThrow() }
            check("qnn-sdxl-peer" in listed) { "Expected qnn-sdxl-peer in $listed" }

            val batch = runBlocking {
                CloudImageProvider().generateBatch(
                    config = loopbackConfig,
                    imageRequest = CloudImageRequest(
                        positivePrompt = "lantern on misty lake",
                        negativePrompt = "lowres",
                        count = 1,
                        size = "512x512",
                        steps = 20,
                        cfgScale = 7.0,
                        seed = 20261207L,
                        sampler = "euler_a"
                    )
                )
            }
            check(batch.outputs.size == 1 && batch.outputs[0].bytes.isNotEmpty())
            val decoded = BitmapFactory.decodeByteArray(batch.outputs[0].bytes, 0, batch.outputs[0].bytes.size)
                ?: error("Decoded peer PNG invalid")
            try {
                check(decoded.width == 512 && decoded.height == 512)
            } finally {
                decoded.recycle()
            }

            // Also verify over active Wi-Fi LAN IPv4 interface when available
            val wlanIp = detectWlanIpv4()
            var lanVerified = false
            if (wlanIp != null) {
                val lanConfig = loopbackConfig.copy(baseUrl = "http://$wlanIp:$port")
                val lanListed = runBlocking { listCloudImageModels(lanConfig).getOrThrow() }
                check("qnn-sdxl-peer" in lanListed) { "LAN IP listing failed on $wlanIp" }
                lanVerified = true
            }

            return JSONObject()
                .put("port", port)
                .put("unauthenticatedCode", unauthCode)
                .put("samplersCode", samplersCode)
                .put("optionsCode", optionsCode)
                .put("listedModels", JSONArray(listed))
                .put("loopbackRoundTripBytes", batch.outputs[0].bytes.size)
                .put("wlanIp", wlanIp ?: "")
                .put("lanSocketVerified", lanVerified)
        } finally {
            server.shutdown()
            LocalApiRuntime.releaseOwner(owner)
        }
    }

    private fun verifyQnnDiffusionBundleE2E(evidenceDir: File): JSONObject {
        val stagedDir = File("/data/local/tmp/mca-parity-verify/qnn_bundle")
        val stagedUnet = File(stagedDir, "unet.bin")
        if (!stagedDir.isDirectory || !stagedUnet.isFile) {
            return JSONObject()
                .put("executed", false)
                .put("skippedReason", "no_staged_qnn_bundle")
        }
        val privateRoot = File(filesDir, "image_models/parity-probe-$runId").apply { mkdirs() }
        try {
            stagedDir.listFiles()?.forEach { src ->
                if (src.isFile) {
                    src.copyTo(File(privateRoot, src.name), overwrite = true)
                }
            }
            val unetFile = File(privateRoot, "unet.bin")
            check(unetFile.isFile && unetFile.length() > 1_000_000L) {
                "Copied unet.bin missing or truncated in ${privateRoot.absolutePath}"
            }
            val defaults = readCommunityBundleConfigDefaults(privateRoot, privateRoot)
            val patches = scanCommunityQnnPatchInventory(privateRoot, privateRoot, LocalImageModelFamily.SD15)
            val stamp = qnnImageVerificationStampFor(applicationContext, privateRoot)
            val model = LocalImageModelRecord(
                id = "probe-qnn-sd15-$runId",
                displayName = "Probe QNN SD15",
                path = unetFile.canonicalPath,
                fileName = unetFile.name,
                sizeBytes = unetFile.length(),
                sha256 = "",
                runtime = LocalImageRuntime.QNN_HTP,
                family = LocalImageModelFamily.SD15,
                imageSize = "512x512",
                source = "debug-parity-probe",
                bundleRoot = privateRoot.canonicalPath,
                componentCount = privateRoot.listFiles()?.count { it.isFile } ?: 1,
                verificationStatus = LocalImageVerificationStatus.PASSED,
                verificationMessage = "Parity probe QNN bundle verified",
                verifiedAt = System.currentTimeMillis(),
                qnnVerificationStamp = stamp
            )
            val provider = LocalImageProvider(applicationContext)
            val prompt = "1girl, anime portrait, glowing lantern, starry night, masterpiece, best quality"
            val options = LocalImageGenerationOptions(
                negativePrompt = "lowres, blurry, bad anatomy",
                width = 512,
                height = 512,
                steps = 12,
                cfgScale = 7.0,
                seed = 20261208,
                sampleMethod = "euler_a",
                allowLowStepSmoke = true
            )

            val t1 = System.nanoTime()
            val run1 = runBlocking { provider.generate(model, prompt, options) }
            val run1Ms = (System.nanoTime() - t1) / 1_000_000L

            val bmp1 = BitmapFactory.decodeByteArray(run1.bytes, 0, run1.bytes.size)
                ?: error("Failed to decode QNN diffusion run1 PNG")
            val distinctSamples = try {
                check(bmp1.width == 512 && bmp1.height == 512) {
                    "Expected 512x512 QNN diffusion output, got ${bmp1.width}x${bmp1.height}"
                }
                setOf(
                    bmp1.getPixel(64, 64),
                    bmp1.getPixel(448, 64),
                    bmp1.getPixel(256, 256),
                    bmp1.getPixel(64, 448),
                    bmp1.getPixel(448, 448)
                ).size
            } finally {
                bmp1.recycle()
            }
            check(distinctSamples >= 3) { "QNN diffusion output appears blank (distinct=$distinctSamples)" }

            // Run 2 with identical prompt exercises PromptCache hit on the physical device
            val t2 = System.nanoTime()
            val run2 = runBlocking { provider.generate(model, prompt, options.copy(seed = 20261209)) }
            val run2Ms = (System.nanoTime() - t2) / 1_000_000L

            File(evidenceDir, "qnn_diffusion_512x512.png").writeBytes(run1.bytes)
            File(evidenceDir, "qnn_diffusion_run2_512x512.png").writeBytes(run2.bytes)

            return JSONObject()
                .put("executed", true)
                .put("run1Ms", run1Ms)
                .put("run2Ms", run2Ms)
                .put("output1Bytes", run1.bytes.size)
                .put("output1Sha256", sha256Bytes(run1.bytes))
                .put("output2Sha256", sha256Bytes(run2.bytes))
                .put("distinctSamples", distinctSamples)
                .put("hasCommunityConfigJson", defaults != null)
                .put("maxSupportedTokens", patches.maxSupportedTokens)
                .put("resolutionPatches", patches.resolutionPatches.size)
                .put("executionMetadata1", run1.executionMetadataJson?.let(::JSONObject) ?: JSONObject())
                .put("executionMetadata2", run2.executionMetadataJson?.let(::JSONObject) ?: JSONObject())
        } finally {
            privateRoot.deleteRecursively()
        }
    }

    private fun httpGetCode(url: String, bearerKey: String?): Int {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5_000
            readTimeout = 5_000
            if (bearerKey != null) {
                setRequestProperty("Authorization", "Bearer $bearerKey")
            }
        }
        return try {
            conn.responseCode
        } finally {
            conn.disconnect()
        }
    }

    private fun detectWlanIpv4(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
        for (iface in Collections.list(interfaces)) {
            if (!iface.isUp || iface.isLoopback) continue
            for (addr in Collections.list(iface.inetAddresses)) {
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    val ip = addr.hostAddress ?: continue
                    if (iface.name.startsWith("wlan", ignoreCase = true) || ip.startsWith("192.168.") || ip.startsWith("10.")) {
                        return ip
                    }
                }
            }
        }
        null
    }.getOrNull()

    private fun writeStructuredTestPng(target: File, width: Int, height: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val gradPaint = Paint().apply {
                shader = LinearGradient(
                    0f,
                    0f,
                    width.toFloat(),
                    height.toFloat(),
                    intArrayOf(Color.rgb(220, 40, 60), Color.rgb(30, 190, 90), Color.rgb(40, 80, 230)),
                    floatArrayOf(0f, 0.5f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), gradPaint)
            val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
            shapePaint.color = Color.rgb(250, 220, 40)
            canvas.drawCircle(width * 0.25f, height * 0.25f, width * 0.14f, shapePaint)
            shapePaint.color = Color.rgb(20, 230, 240)
            canvas.drawRect(width * 0.62f, height * 0.12f, width * 0.88f, height * 0.38f, shapePaint)
            shapePaint.color = Color.rgb(245, 70, 200)
            canvas.drawCircle(width * 0.75f, height * 0.75f, width * 0.15f, shapePaint)
            shapePaint.color = Color.WHITE
            shapePaint.strokeWidth = 4f
            canvas.drawLine(0f, 0f, width.toFloat(), height.toFloat(), shapePaint)
            FileOutputStream(target).use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun writeSolidPng(target: File, width: Int, height: Int, color: Int) {
        target.writeBytes(encodeSolidPngBytes(width, height, color))
    }

    private fun encodeSolidPngBytes(width: Int, height: Int, color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            val out = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
            out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun sha256File(file: File): String = sha256Bytes(file.readBytes())

    private fun sha256Bytes(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { b -> "%02x".format(b.toInt() and 0xff) }

    private fun buildValidImageProviderResponse(
        requestId: String,
        requestBody: String,
        modelId: String,
        pngB64: String,
        pngSizeBytes: Int,
        pngSha256: String
    ): String {
        val req = ImageGenerationApiContract.parseRequest(requestBody)
        val promptSha256 = imagePromptExecutionSha256(req.prompt, req.negativePrompt.orEmpty())
        val data = JSONArray().put(
            JSONObject()
                .put("index", 0)
                .put("b64_json", pngB64)
                .put("mime_type", "image/png")
                .put("width", 512)
                .put("height", 512)
                .put("seed", 20261207)
        )
        val nativeEffective = JSONObject()
            .put("profileId", "profile.image.v1")
            .put("profileRevision", 3)
            .put("modelFingerprint", "sha256:peer-verify")
            .put("runtime", "QNN_HTP")
            .put("taskMode", req.taskMode.wireName)
            .put("scheduler", req.sampler ?: "euler_a")
            .put("predictionType", "epsilon")
            .put("steps", req.steps ?: 20)
            .put("timetableCount", req.steps ?: 20)
            .put("unetExecutionCount", (req.steps ?: 20) * 2)
            .put("cfgScale", req.cfgScale ?: 7.0)
            .put("useCfg", true)
            .put("unconditionalBranch", true)
            .put("tokenizerBackend", "TOKENIZERS_CPP")
            .put("tokenCount", 154)
            .put("promptWeightingSupported", false)
            .put("promptWeightingApplied", false)
            .put("positiveWeightedTokenCount", 0)
            .put("negativeWeightedTokenCount", 0)
            .put("promptWeightFingerprint", "9b353b1ac542678089ce3d12ee96ddd6ba3b0252ec0675cdf0540e6aa6b1860e")
            .put("nativePromptExecutionSha256", promptSha256)
            .put("nativePromptBindingStage", "conditioning_consumed")
            .put("embeddingDiskDataType", "GRAPH_INTERNAL")
            .put("vaeScalingLocation", "GRAPH_INTERNAL")
            .put("vaeScalingFactor", 0.18215)
            .put("width", 512)
            .put("height", 512)
            .put("seed", 20261207)
            .put("batchCount", 1)
            .put("graphName", "model")
            .put("fallback", false)
        val execution = JSONObject(nativeEffective.toString())
            .put("nativeEffective", nativeEffective)
            .put("backend", "qnn_htp")
            .put("nativeGenerationSequence", 88L)
            .put("workerPid", Process.myPid())
            .put("nativeExecution", true)
            .put("npuActive", true)
            .put("qnnGraphExecution", true)
            .put("outputBytes", pngSizeBytes.toLong())
            .put("imageProfileBindingFingerprint", "a".repeat(64))
            .put("promptLanguageBindingFingerprint", "c".repeat(64))
            .put("textEncoderLanguageCapability", "ENGLISH_DOMINANT")
            .put("promptExecutionSha256", promptSha256)
            .put("nativePromptExecutionSha256", promptSha256)
            .put("nativePromptBindingStage", "conditioning_consumed")
            .put(
                "responseOutputEvidence",
                JSONArray().put(
                    JSONObject()
                        .put("index", 0)
                        .put("mimeType", "image/png")
                        .put("sizeBytes", pngSizeBytes)
                        .put("sha256", pngSha256)
                )
            )
        val promptProcessing = JSONObject()
            .put("version", 4)
            .put("originalPrompt", req.prompt)
            .put("effectivePrompt", req.prompt)
            .put("originalNegativePrompt", req.negativePrompt ?: JSONObject.NULL)
            .put("effectiveNegativePrompt", req.negativePrompt.orEmpty())
            .put("negativePromptSource", if (req.negativePrompt == null) "EMPTY" else "USER")
            .put("method", "DIRECT")
            .put("imageProfileBindingFingerprint", "a".repeat(64))
            .put("promptLanguageBindingFingerprint", "c".repeat(64))
        return JSONObject()
            .put("created", 1730000000L)
            .put("request_id", requestId)
            .put("model", req.model ?: modelId)
            .put("prompt_processing", promptProcessing)
            .put("execution", execution)
            .put("data", data)
            .toString()
    }

    companion object {
        private const val TAG = "MCA-ParityProbe"
    }
}
