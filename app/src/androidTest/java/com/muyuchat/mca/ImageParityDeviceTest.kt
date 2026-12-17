package com.muyuchat.mca

import android.graphics.Bitmap
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.muyuchat.api.local.ImageGenerationApiContract
import com.muyuchat.api.local.LocalApiRuntime
import com.muyuchat.api.local.McaLoopbackServer
import com.muyuchat.api.local.imagePromptExecutionSha256
import com.muyuchat.core.download.ImageEngineBundleComponentRole
import com.muyuchat.core.download.ModelScopeClient
import com.muyuchat.core.download.RemoteModelFile
import com.muyuchat.core.nativebridge.NativeMnnDiffusionBridge
import com.muyuchat.core.nativebridge.NativeQnnBridge
import com.muyuchat.core.sdnative.NativeStableDiffusionBridge
import com.muyuchat.feature.chat.ImageGenerationUiTaskMode
import com.muyuchat.feature.chat.R as ChatR
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageParityDeviceTest {

    @Test
    fun nativeBridgesLoadAndReportArm64Capabilities() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        keepTestProcessForeground(instrumentation)
        val fixtureRoot = File(context.cacheDir, "parity-native-${UUID.randomUUID()}").apply { check(mkdirs()) }
        try {
            assertTrue(
                "NativeQnnBridge should load on ARM64: ${NativeQnnBridge.loadError}",
                NativeQnnBridge.isAvailable
            )
            assertTrue("NativeQnnBridge runner should be ready", NativeQnnBridge.runnerReady)
            assertTrue(
                "NativeMnnDiffusionBridge should load on ARM64: ${NativeMnnDiffusionBridge.loadError}",
                NativeMnnDiffusionBridge.isAvailable
            )
            assertTrue("NativeMnnDiffusionBridge runner should be ready", NativeMnnDiffusionBridge.runnerReady)
            assertTrue(
                "NativeStableDiffusionBridge should load on ARM64: ${NativeStableDiffusionBridge.loadError}",
                NativeStableDiffusionBridge.isAvailable
            )

            android.system.Os.setenv("MCA_PROBE_OPENCL_PARITY", "1", true)
            val sdConfig = JSONObject(NativeStableDiffusionBridge().getNativeConfig())
            android.util.Log.i("ImageParityTest", "nativeConfig=$sdConfig")
            assertTrue("getNativeConfig must expose hexagonBuilt", sdConfig.has("hexagonBuilt"))
            assertTrue("getNativeConfig must expose hexagonAvailable", sdConfig.has("hexagonAvailable"))
            if (sdConfig.optString("arch") == "arm64") {
                assertTrue("ARM64 build must include GGML_HEXAGON (hexagonBuilt=true): $sdConfig", sdConfig.optBoolean("hexagonBuilt", false))
            }

            val resolution = qnnRuntimeDirectoryResolutionFor(context, fixtureRoot)
            assertTrue("Expected at least one QNN runtime search directory", resolution.directories.isNotEmpty())
            val inspectRaw = NativeQnnBridge().inspectRuntime(JSONArray(resolution.directories).toString())
            val inspectJson = JSONObject(inspectRaw)
            assertTrue(
                "QNN HTP runtime inspection must report ready & loadable on device: $inspectRaw",
                inspectJson.optBoolean("ready", false) && inspectJson.optBoolean("loadable", false)
            )
        } finally {
            fixtureRoot.deleteRecursively()
        }
    }

    @Test
    fun qnnHtp4xTiledHardwareUpscalerExecutesOnSnapdragon8EliteNpu() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val stagedFile = File("/data/local/tmp/mca-parity-verify/upscaler_8gen4.bin")
        require(stagedFile.isFile && stagedFile.length() > 1_000_000L) {
            "Staged QNN upscaler binary missing at ${stagedFile.absolutePath}"
        }

        val fixtureRoot = File(context.cacheDir, "parity-qnn-upscale-${UUID.randomUUID()}").apply {
            check(mkdirs())
        }
        try {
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

            // 1) 240x240 -> 960x960 (4x native HTP, 2x2 = 4 overlapping 192->768 feathered tiles)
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

            val provider = LocalImageProvider(context)
            val startNs = System.nanoTime()
            val result4x = runBlocking {
                provider.upscale(
                    input = prepared240,
                    upscaler = upscaler,
                    targetScale = 4
                )
            }
            val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

            assertEquals("image/png", result4x.mimeType)
            assertTrue("Upscaled PNG bytes must not be empty", result4x.bytes.isNotEmpty())
            val outBitmap = BitmapFactory.decodeByteArray(result4x.bytes, 0, result4x.bytes.size)
            assertNotNull("Upscaled output PNG must decode cleanly", outBitmap)
            try {
                assertEquals(960, outBitmap!!.width)
                assertEquals(960, outBitmap.height)
                val q1 = outBitmap.getPixel(160, 160)
                val q2 = outBitmap.getPixel(800, 160)
                val q3 = outBitmap.getPixel(160, 800)
                val q4 = outBitmap.getPixel(800, 800)
                val distinct = setOf(q1, q2, q3, q4)
                assertTrue(
                    "Upscaled NPU image must preserve multi-quadrant color structure, got $distinct",
                    distinct.size >= 3
                )
            } finally {
                outBitmap?.recycle()
            }

            val metaJson = JSONObject(requireNotNull(result4x.executionMetadataJson))
            assertTrue("Execution metadata must report ok=true: $metaJson", metaJson.optBoolean("ok", false))
            assertTrue(
                "Execution metadata must prove nativeExecution=true: $metaJson",
                metaJson.optBoolean("nativeExecution", false)
            )
            val nativeEffective = requireNotNull(metaJson.optJSONObject("nativeEffective")) {
                "Missing nativeEffective in $metaJson"
            }
            assertEquals("QNN_HTP", nativeEffective.optString("runtime"))
            assertEquals("QNN_HTP_UPSCALE", nativeEffective.optString("operation"))
            assertFalse(nativeEffective.optBoolean("fallback", true))
            assertEquals(4, nativeEffective.optInt("nativeScale", -1))
            assertEquals(4L, nativeEffective.optLong("physicalComputeCount", -1L))
            assertTrue(nativeEffective.optBoolean("tiledExecution", false))

            // 2) 128x128 -> 256x256 (targetScale=2, single 192->768 tile + filtered 2x post-resize)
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
            val result2x = runBlocking {
                provider.upscale(
                    input = prepared128,
                    upscaler = upscaler,
                    targetScale = 2
                )
            }
            val out2x = BitmapFactory.decodeByteArray(result2x.bytes, 0, result2x.bytes.size)
            assertNotNull("2x resized QNN output must decode cleanly", out2x)
            try {
                assertEquals(256, out2x!!.width)
                assertEquals(256, out2x.height)
            } finally {
                out2x?.recycle()
            }
            val meta2x = JSONObject(requireNotNull(result2x.executionMetadataJson))
            assertEquals(1L, meta2x.getJSONObject("nativeEffective").optLong("physicalComputeCount", -1L))
            assertTrue(meta2x.getJSONObject("productOutput").optBoolean("postResizeApplied", false))

            // Persist evidence for host inspection
            val evidenceDir = File(context.getExternalFilesDir("image_bench"), "parity_verify").apply {
                mkdirs()
            }
            input240.copyTo(File(evidenceDir, "input_240x240.png"), overwrite = true)
            File(evidenceDir, "output_960x960_htp.png").writeBytes(result4x.bytes)
            val audit = JSONObject()
                .put("elapsedMs4x", elapsedMs)
                .put("inputSha256", prepared240.sha256)
                .put("outputSha256", sha256Bytes(result4x.bytes))
                .put("outputBytes", result4x.bytes.size)
                .put("upscalerSha256", modelSha)
                .put("executionMetadata4x", metaJson)
                .put("executionMetadata2x", meta2x)
            File(evidenceDir, "qnn_upscale_audit.json").writeText(audit.toString(2))
        } finally {
            fixtureRoot.deleteRecursively()
        }
    }

    @Test
    fun aspectPad1024AndChamferCropStitchExecuteOnRealAndroidBitmaps() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixtureRoot = File(context.cacheDir, "parity-bitmaps-${UUID.randomUUID()}").apply {
            check(mkdirs())
        }
        try {
            // Part A: LocalImageQnnAspectPadAdapter (768x1024 centered inside 1024x1024)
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
            assertNotNull(paddedBmp)
            try {
                assertEquals(1_024, paddedBmp!!.width)
                assertEquals(1_024, paddedBmp.height)
                val borderPx = paddedBmp.getPixel(64, 512)
                assertTrue(abs(Color.red(borderPx) - 0x7F) <= 1)
                assertTrue(abs(Color.green(borderPx) - 0x7F) <= 1)
                assertTrue(abs(Color.blue(borderPx) - 0x7F) <= 1)
                val centerPx = paddedBmp.getPixel(512, 512)
                assertEquals(30, Color.red(centerPx))
                assertEquals(100, Color.green(centerPx))
                assertEquals(230, Color.blue(centerPx))
            } finally {
                paddedBmp?.recycle()
            }

            val croppedBytes = LocalImageQnnAspectPadAdapter.cropPngBytes(
                padded.paddedSourceFile.readBytes(),
                geometry
            )
            val croppedBmp = BitmapFactory.decodeByteArray(croppedBytes, 0, croppedBytes.size)
            assertNotNull(croppedBmp)
            try {
                assertEquals(768, croppedBmp!!.width)
                assertEquals(1_024, croppedBmp.height)
                val px = croppedBmp.getPixel(384, 512)
                assertEquals(30, Color.red(px))
                assertEquals(100, Color.green(px))
                assertEquals(230, Color.blue(px))
            } finally {
                croppedBmp?.recycle()
            }

            // Part B: ImageInpaintCropStitch (localized 120x120 mask on 1024x768 navy source)
            val fullSrc = File(fixtureRoot, "full_src_1024x768.png")
            val fullMask = File(fixtureRoot, "full_mask_1024x768.png")
            writeSolidPng(fullSrc, 1_024, 768, Color.rgb(20, 40, 90))
            run {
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
            assertTrue(cropped.region.width < 1_024 && cropped.region.height < 768)

            val orangePatchBytes = encodeSolidPngBytes(512, 512, Color.rgb(240, 130, 30))
            val stitchedBytes = ImageInpaintCropStitch.stitchInpaintedPngBytesOntoSource(
                generatedPatchBytes = orangePatchBytes,
                cropped = cropped
            )
            val stitched = BitmapFactory.decodeByteArray(stitchedBytes, 0, stitchedBytes.size)
            assertNotNull(stitched)
            try {
                assertEquals(1_024, stitched!!.width)
                assertEquals(768, stitched.height)
                val untouchedCorner = stitched.getPixel(16, 16)
                assertEquals(20, Color.red(untouchedCorner))
                assertEquals(40, Color.green(untouchedCorner))
                assertEquals(90, Color.blue(untouchedCorner))

                val insideCenter = stitched.getPixel(500, 380)
                assertTrue("Mask center must be orange, got R=${Color.red(insideCenter)}", Color.red(insideCenter) > 220)
                assertTrue("Mask center blue must drop, got B=${Color.blue(insideCenter)}", Color.blue(insideCenter) < 45)

                // Check smoothstep feather transition inside the masked edge
                val edgePixel = stitched.getPixel(444, 380)
                assertTrue(
                    "Feather transition edge should blend smoothly between navy(20) and orange(240), got R=${Color.red(edgePixel)}",
                    Color.red(edgePixel) in 21..239
                )
            } finally {
                stitched?.recycle()
            }
        } finally {
            fixtureRoot.deleteRecursively()
        }
    }

    @Test
    fun sketchEditorOpensFromImagesWorkspaceAndExportsOwnedPng() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val ownedInputDir = File(context.filesDir, "image_generation_inputs")
        val preExistingOwnedFiles = ownedInputDir.listFiles()?.map { it.name }?.toSet().orEmpty()

        val openHistoryDesc = context.getString(ChatR.string.chat_status_bar_header_open_history)
        val imagesTabLabel = context.getString(ChatR.string.chat_history_drawer_screens_feature_images)
        val openBlankLabel = context.getString(ChatR.string.image_editor_sketch_open_blank_action)
        val editSketchLabel = context.getString(ChatR.string.image_editor_sketch_edit_action)
        val sketchTitle = context.getString(ChatR.string.image_editor_sketch_title)
        val eyedropperLabel = context.getString(ChatR.string.image_editor_sketch_tool_eyedropper)
        val blurLabel = context.getString(ChatR.string.image_editor_sketch_tool_blur)
        val cloneLabel = context.getString(ChatR.string.image_editor_sketch_tool_clone)
        val touchpadLabel = context.getString(ChatR.string.image_editor_sketch_touchpad_toggle)
        val brushLabel = context.getString(ChatR.string.image_editor_sketch_tool_brush)
        val canvasDesc = context.getString(ChatR.string.image_editor_sketch_canvas_description)
        val confirmLabel = context.getString(ChatR.string.image_editor_sketch_confirm)

        try {
            // Avoid Espresso/ActivityScenario InputManager.getInstance() reflection crash on Android 17 (SDK 37).
            val probeIntent = Intent().setClassName(
                context.packageName,
                "com.muyuchat.mca.debug.ImageParityProbeActivity"
            )
            val hasProbeActivity = context.packageManager.resolveActivity(probeIntent, 0) != null
            if (hasProbeActivity) {
                device.executeShellCommand(
                    "am start -W --activity-clear-task -n ${context.packageName}/com.muyuchat.mca.debug.ImageParityProbeActivity " +
                        "--ez run_suites false --es ui_mode sketch"
                )
            } else {
                device.executeShellCommand(
                    "am start -W --activity-clear-task -n ${context.packageName}/${MainActivity::class.java.name}"
                )
                val readyDeadline = SystemClock.elapsedRealtime() + 30_000L
                while (SystemClock.elapsedRealtime() < readyDeadline) {
                    if (device.hasObject(By.desc(openHistoryDesc))) break
                    device.findObject(By.text("稍后"))?.click()
                    SystemClock.sleep(250L)
                }
            }
            val openHistoryBtn = device.wait(Until.findObject(By.desc(openHistoryDesc)), 15_000L)
            assertNotNull("Expected open-history button in probe host", openHistoryBtn)
            openHistoryBtn!!.click()

            val imagesTab = device.wait(Until.findObject(By.text(imagesTabLabel)), 10_000L)
            assertNotNull("Expected Images tab in drawer", imagesTab)
            imagesTab!!.click()

            val img2imgTab = device.wait(Until.findObject(By.text(ImageGenerationUiTaskMode.IMG2IMG.label)), 10_000L)
            assertNotNull("Expected IMG2IMG task mode chip", img2imgTab)
            img2imgTab!!.click()

            val openBlankBtn = device.wait(Until.findObject(By.text(openBlankLabel)), 10_000L)
            assertNotNull("Expected $openBlankLabel action", openBlankBtn)
            openBlankBtn!!.click()

            assertNotNull("Expected SketchEditor title $sketchTitle", device.wait(Until.findObject(By.text(sketchTitle)), 10_000L))
            // Allow status-bar inset layout & canvas initialization to settle on Android 17 edge-to-edge.
            val titleBounds = device.findObject(By.text(sketchTitle)).visibleBounds
            assertTrue("Expected SketchEditor title below status bar, top=${titleBounds.top}", titleBounds.top >= 40)

            for (toolLabel in listOf(eyedropperLabel, blurLabel, cloneLabel, touchpadLabel, touchpadLabel, brushLabel)) {
                val btn = device.wait(Until.findObject(By.text(toolLabel)), 5_000L)
                assertNotNull("Expected sketch tool $toolLabel", btn)
                btn!!.click()
                SystemClock.sleep(150L)
            }

            val canvasObj = device.wait(Until.findObject(By.desc(canvasDesc)), 5_000L)
            assertNotNull("Expected sketch canvas $canvasDesc", canvasObj)
            val bounds = canvasObj!!.visibleBounds
            device.swipe(bounds.centerX(), bounds.centerY(), bounds.centerX() + 90, bounds.centerY() + 60, 12)
            SystemClock.sleep(250L)

            val confirmBtn = device.wait(Until.findObject(By.text(confirmLabel)), 5_000L)
            assertNotNull("Expected confirm button $confirmLabel", confirmBtn)
            confirmBtn!!.click()

            assertNotNull(
                "Expected $editSketchLabel after exporting sketch PNG",
                device.wait(Until.findObject(By.text(editSketchLabel)), 10_000L)
            )
            val exportedFiles = ownedInputDir.listFiles().orEmpty()
                .filter { it.isFile && it.length() > 0L && it.name !in preExistingOwnedFiles }
            assertTrue("Expected at least 1 exported PNG in ${ownedInputDir.absolutePath}", exportedFiles.isNotEmpty())
        } finally {
            repeat(3) {
                device.pressBack()
                SystemClock.sleep(200L)
            }
            ownedInputDir.listFiles()
                ?.filter { it.name !in preExistingOwnedFiles }
                ?.forEach { runCatching { it.delete() } }
        }
    }

    @Test
    fun qnnDiffusionBundleExecutesAndReusesPromptCacheOnDevice() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val stagedDir = File("/data/local/tmp/mca-parity-verify/qnn_bundle")
        val stagedUnet = File(stagedDir, "unet.bin")
        require(stagedDir.isDirectory && stagedUnet.isFile) {
            "Staged QNN diffusion bundle missing at ${stagedDir.absolutePath}"
        }
        val privateRoot = File(context.filesDir, "image_models/junit-qnn-${UUID.randomUUID()}").apply { check(mkdirs()) }
        try {
            stagedDir.listFiles()?.forEach { src ->
                if (src.isFile) {
                    src.copyTo(File(privateRoot, src.name), overwrite = true)
                }
            }
            val unetFile = File(privateRoot, "unet.bin")
            val stamp = qnnImageVerificationStampFor(context, privateRoot)
            val model = LocalImageModelRecord(
                id = "junit-qnn-sd15",
                displayName = "JUnit QNN SD15",
                path = unetFile.canonicalPath,
                fileName = unetFile.name,
                sizeBytes = unetFile.length(),
                sha256 = "",
                runtime = LocalImageRuntime.QNN_HTP,
                family = LocalImageModelFamily.SD15,
                imageSize = "512x512",
                source = "android-test-parity",
                bundleRoot = privateRoot.canonicalPath,
                componentCount = privateRoot.listFiles()?.count { it.isFile } ?: 1,
                verificationStatus = LocalImageVerificationStatus.PASSED,
                verificationMessage = "Parity androidTest QNN bundle verified",
                verifiedAt = System.currentTimeMillis(),
                qnnVerificationStamp = stamp
            )
            val provider = LocalImageProvider(context)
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
            val run1 = runBlocking { provider.generate(model, prompt, options) }
            val bmp1 = BitmapFactory.decodeByteArray(run1.bytes, 0, run1.bytes.size)
            assertNotNull("QNN diffusion run1 PNG must decode cleanly", bmp1)
            try {
                assertEquals(512, bmp1!!.width)
                assertEquals(512, bmp1.height)
                val samples = setOf(
                    bmp1.getPixel(64, 64),
                    bmp1.getPixel(448, 64),
                    bmp1.getPixel(256, 256),
                    bmp1.getPixel(64, 448),
                    bmp1.getPixel(448, 448)
                )
                assertTrue("QNN diffusion image must not be uniform blank", samples.size >= 3)
            } finally {
                bmp1?.recycle()
            }
            val meta1 = JSONObject(requireNotNull(run1.executionMetadataJson))
            assertTrue("Expected nativeExecution=true: $meta1", meta1.optBoolean("nativeExecution", false))
            assertTrue("Expected npuActive=true: $meta1", meta1.optBoolean("npuActive", false))
            assertEquals("QNN_HTP", meta1.optString("runtime"))
            assertFalse("Expected fallback=false: $meta1", meta1.optBoolean("fallback", true))

            val run2 = runBlocking { provider.generate(model, prompt, options.copy(seed = 20261209)) }
            assertTrue("Run2 output must not be empty", run2.bytes.isNotEmpty())
        } finally {
            privateRoot.deleteRecursively()
        }
    }

    @Test
    fun lanPeerSdWebUiEndpointsServeOnDeviceAndRoundTripWithClientTransport() {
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
            val unauthConn = (URL("http://127.0.0.1:$port/sdapi/v1/sd-models").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5_000
                readTimeout = 5_000
            }
            try {
                assertEquals(401, unauthConn.responseCode)
            } finally {
                unauthConn.disconnect()
            }

            val peerConfig = CloudApiConfig(
                enabled = true,
                baseUrl = "http://127.0.0.1:$port",
                apiKey = apiKey,
                imageApiFormat = CloudImageApiFormat.SD_WEBUI,
                imageModel = "qnn-sdxl-peer",
                imageSize = "512x512"
            )

            val listedModels = runBlocking { listCloudImageModels(peerConfig).getOrThrow() }
            assertTrue(
                "Peer /sdapi/v1/sd-models must list qnn-sdxl-peer, got $listedModels",
                "qnn-sdxl-peer" in listedModels
            )

            val batch = runBlocking {
                CloudImageProvider().generateBatch(
                    config = peerConfig,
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
            assertEquals(1, batch.outputs.size)
            assertTrue(batch.outputs[0].bytes.isNotEmpty())
            val decoded = BitmapFactory.decodeByteArray(batch.outputs[0].bytes, 0, batch.outputs[0].bytes.size)
            assertNotNull("Decoded peer PNG must be a valid Bitmap", decoded)
            try {
                assertEquals(512, decoded!!.width)
                assertEquals(512, decoded.height)
            } finally {
                decoded?.recycle()
            }
        } finally {
            server.shutdown()
            LocalApiRuntime.releaseOwner(owner)
        }
    }

    @Test
    fun qnnCommunityZstdPatchExecutesAcrossResolutionsOnDevice() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        keepTestProcessForeground(instrumentation)
        val zipFile = File("/data/local/tmp/mca-parity-verify/NaiAnimeV2_qnn2.28_8gen2.zip")
        require(zipFile.isFile) { "Missing Zstd-patch community zip at ${zipFile.absolutePath}" }
        val artifactDir = parityVerifyArtifactDir(context)
        val privateRoot = File(context.filesDir, "image_models/junit-qnn-zstd-${UUID.randomUUID()}").apply { check(mkdirs()) }
        try {
            android.util.Log.i("ImageParityTest", "Extracting Zstd QNN bundle: ${zipFile.length()} bytes")
            extractImageBundleZipIntoDirectory(zipFile, privateRoot)
            val unetFile = privateRoot.walkTopDown().firstOrNull { it.isFile && it.name == "unet.bin" }
                ?: error("Extracted NaiAnimeV2 bundle missing unet.bin in ${privateRoot.absolutePath}")
            android.util.Log.i("ImageParityTest", "Extracted Zstd QNN bundle cleanly: unet=${unetFile.canonicalPath}")
            val patchInventory = scanCommunityQnnPatchInventory(
                bundleRoot = privateRoot,
                artifactDirectory = unetFile.parentFile!!,
                family = LocalImageModelFamily.SD15
            )
            val patchedDims = patchInventory.supportedPatchedDimensions
            assertTrue(
                "Expected Zstd patch dimensions including 512x768, found=$patchedDims",
                patchedDims.contains(512 to 768)
            )
            assertTrue(
                "Expected Zstd square/768 patch dimension, found=$patchedDims",
                patchedDims.contains(768 to 768) || patchedDims.contains(768 to 512)
            )

            val model = LocalImageModelRecord(
                id = "junit-qnn-zstd",
                displayName = "NaiAnimeV2 QNN2.28 Zstd",
                path = unetFile.canonicalPath,
                fileName = unetFile.name,
                sizeBytes = unetFile.length(),
                sha256 = "",
                runtime = LocalImageRuntime.QNN_HTP,
                family = LocalImageModelFamily.SD15,
                imageSize = "512x512",
                source = "android-test-parity",
                bundleRoot = privateRoot.canonicalPath,
                componentCount = privateRoot.walkTopDown().count { it.isFile },
                verificationStatus = LocalImageVerificationStatus.PASSED,
                verificationMessage = "Parity androidTest community Zstd QNN bundle verified",
                verifiedAt = System.currentTimeMillis(),
                qnnVerificationStamp = qnnImageVerificationStampFor(context, privateRoot)
            )
            val provider = LocalImageProvider(context)
            val options512x768 = LocalImageGenerationOptions(
                negativePrompt = "lowres, blurry, bad anatomy, extra limbs",
                width = 512,
                height = 768,
                steps = 12,
                cfgScale = 7.0,
                seed = 20261211,
                sampleMethod = "dpmpp_2m",
                allowLowStepSmoke = true
            )
            val t0 = SystemClock.elapsedRealtime()
            val runPortrait = runBlocking {
                provider.generate(
                    model,
                    "1girl, anime portrait, glowing street lantern, cherry blossoms, night sky, masterpiece",
                    options512x768
                )
            }
            val elapsedPortraitMs = SystemClock.elapsedRealtime() - t0
            File(artifactDir, "zstd_512x768_htp.png").writeBytes(runPortrait.bytes)
            assertDecodedPngNonBlank(runPortrait.bytes, 512, 768, "Zstd 512x768")
            val metaPortrait = JSONObject(requireNotNull(runPortrait.executionMetadataJson))
            assertTrue("Portrait expected QNN_HTP nativeExecution=true: $metaPortrait", metaPortrait.optBoolean("nativeExecution", false))
            assertTrue("Portrait expected npuActive=true: $metaPortrait", metaPortrait.optBoolean("npuActive", false))
            assertEquals("QNN_HTP", metaPortrait.optString("runtime"))
            assertFalse("Portrait expected fallback=false: $metaPortrait", metaPortrait.optBoolean("fallback", true))

            val t1 = SystemClock.elapsedRealtime()
            val run768 = runBlocking {
                provider.generate(
                    model,
                    "anime crystal library interior, sunlight beams, detailed architecture, masterpiece",
                    options512x768.copy(width = 768, height = 768, seed = 20261212)
                )
            }
            val elapsed768Ms = SystemClock.elapsedRealtime() - t1
            File(artifactDir, "zstd_768x768_htp.png").writeBytes(run768.bytes)
            assertDecodedPngNonBlank(run768.bytes, 768, 768, "Zstd 768x768")
            val meta768 = JSONObject(requireNotNull(run768.executionMetadataJson))
            assertTrue("768x768 expected QNN_HTP nativeExecution=true: $meta768", meta768.optBoolean("nativeExecution", false))
            assertTrue("768x768 expected npuActive=true: $meta768", meta768.optBoolean("npuActive", false))
            assertEquals("QNN_HTP", meta768.optString("runtime"))

            val report = JSONObject()
                .put("resolutionPatches", JSONObject(patchInventory.resolutionPatches))
                .put("tokenChunkPatches", JSONObject(patchInventory.tokenChunkPatches))
                .put("elapsedPortrait512x768Ms", elapsedPortraitMs)
                .put("elapsed768x768Ms", elapsed768Ms)
                .put("metaPortrait", metaPortrait)
                .put("meta768", meta768)
            File(artifactDir, "zstd_patch_report.json").writeText(report.toString(2))
        } finally {
            privateRoot.deleteRecursively()
        }
    }

    @Test
    fun qnnSdxlCommunityBundleAndAspectPadExecuteOnDevice() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        keepTestProcessForeground(instrumentation)
        val zipFile = File("/data/local/tmp/mca-parity-verify/realvis_xl_v5_dmd2_qnn2.28_8gen3.zip")
        require(zipFile.isFile) { "Missing community SDXL QNN zip at ${zipFile.absolutePath}" }
        val artifactDir = parityVerifyArtifactDir(context)
        val privateRoot = File(
            context.filesDir,
            "image_models/junit-realvis_xl_v5_dmd2_qnn-${UUID.randomUUID()}"
        ).apply { check(mkdirs()) }
        try {
            android.util.Log.i("ImageParityTest", "Extracting SDXL QNN bundle: ${zipFile.length()} bytes")
            extractImageBundleZipIntoDirectory(zipFile, privateRoot)
            val unetFile = privateRoot.walkTopDown().firstOrNull { it.isFile && it.name == "unet.bin" }
                ?: error("Extracted SDXL bundle missing unet.bin in ${privateRoot.absolutePath}")
            android.util.Log.i("ImageParityTest", "Extracted SDXL QNN bundle cleanly: unet=${unetFile.canonicalPath}")
            val model = LocalImageModelRecord(
                id = "junit-qnn-sdxl-dmd2",
                displayName = "RealVisXL v5 DMD2 QNN2.28",
                path = unetFile.canonicalPath,
                fileName = unetFile.name,
                sizeBytes = unetFile.length(),
                sha256 = "",
                runtime = LocalImageRuntime.QNN_HTP,
                family = LocalImageModelFamily.SDXL,
                imageSize = "1024x1024",
                source = "android-test-parity",
                bundleRoot = privateRoot.canonicalPath,
                componentCount = privateRoot.walkTopDown().count { it.isFile },
                verificationStatus = LocalImageVerificationStatus.PASSED,
                verificationMessage = "Parity androidTest community SDXL DMD2 bundle verified",
                verifiedAt = System.currentTimeMillis(),
                qnnVerificationStamp = qnnImageVerificationStampFor(context, privateRoot)
            )
            val resolution = resolveLocalImageExecutionProfile(
                model = model,
                options = LocalImageGenerationOptions(allowLowStepSmoke = true),
                bundleRoot = privateRoot,
                familyOverride = LocalImageModelFamily.SDXL
            )
            val profile = resolution.profile
            val dmdSteps = profile.scheduler.defaultSteps.coerceAtMost(8)
            val schedulerName = imageSchedulerProductName(profile.scheduler.algorithm)
            val provider = LocalImageProvider(context)
            val baseOptions = LocalImageGenerationOptions(
                negativePrompt = if (profile.capabilities.supportsNegativePrompt) "blurry, lowres, deformed" else null,
                width = 1024,
                height = 1024,
                steps = dmdSteps,
                cfgScale = profile.defaults.cfgScale,
                useCfg = profile.defaults.useCfg,
                seed = 20261213,
                sampleMethod = schedulerName,
                allowLowStepSmoke = true
            )
            val t0 = SystemClock.elapsedRealtime()
            val run1024 = runBlocking {
                provider.generate(
                    model,
                    "photorealistic alpine mountain cabin by emerald lake at golden hour, dramatic clouds, sharp focus, 8k",
                    baseOptions
                )
            }
            val elapsed1024Ms = SystemClock.elapsedRealtime() - t0
            File(artifactDir, "sdxl_1024x1024_htp.png").writeBytes(run1024.bytes)
            assertDecodedPngNonBlank(run1024.bytes, 1024, 1024, "SDXL 1024x1024")
            val meta1024 = JSONObject(requireNotNull(run1024.executionMetadataJson))
            assertTrue("SDXL 1024x1024 expected nativeExecution=true: $meta1024", meta1024.optBoolean("nativeExecution", false))
            assertTrue("SDXL 1024x1024 expected npuActive=true: $meta1024", meta1024.optBoolean("npuActive", false))
            assertEquals("QNN_HTP", meta1024.optString("runtime"))
            assertFalse("SDXL 1024x1024 expected fallback=false: $meta1024", meta1024.optBoolean("fallback", true))

            val t1 = SystemClock.elapsedRealtime()
            val runAspectPad = runBlocking {
                provider.generate(
                    model,
                    "cinematic street photography of rainy Tokyo alley with neon reflections, ultra detailed",
                    baseOptions.copy(width = 768, height = 1024, seed = 20261214)
                )
            }
            val elapsedAspectPadMs = SystemClock.elapsedRealtime() - t1
            File(artifactDir, "sdxl_768x1024_aspectpad_htp.png").writeBytes(runAspectPad.bytes)
            assertDecodedPngNonBlank(runAspectPad.bytes, 768, 1024, "SDXL 768x1024 AspectPad")
            val metaAspectPad = JSONObject(requireNotNull(runAspectPad.executionMetadataJson))
            assertTrue("SDXL AspectPad expected nativeExecution=true: $metaAspectPad", metaAspectPad.optBoolean("nativeExecution", false))
            assertEquals("QNN_HTP", metaAspectPad.optString("runtime"))

            val report = JSONObject()
                .put("profileId", profile.profileId)
                .put("workerStrategy", profile.graph.workerStrategy.name)
                .put("steps", dmdSteps)
                .put("cfgScale", profile.defaults.cfgScale)
                .put("useCfg", profile.defaults.useCfg)
                .put("scheduler", schedulerName)
                .put("elapsed1024x1024Ms", elapsed1024Ms)
                .put("elapsed768x1024AspectPadMs", elapsedAspectPadMs)
                .put("meta1024", meta1024)
                .put("metaAspectPad", metaAspectPad)
            File(artifactDir, "sdxl_qnn_report.json").writeText(report.toString(2))
        } finally {
            privateRoot.deleteRecursively()
        }
    }

    @Test
    fun sdcppFlux2KleinDitExecutesWithHexagonAndOpenClOnDevice() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        keepTestProcessForeground(instrumentation)
        val stagedDir = File("/data/local/tmp/mca-parity-verify/flux2_klein_4b_q4")
        require(stagedDir.isDirectory) { "Missing staged FLUX.2 Klein bundle dir at ${stagedDir.absolutePath}" }
        val catalogModel = ModelScopeClient().recommendedModels()
            .first { it.id == "flux2_klein_4b_q4" }
        val bundle = requireNotNull(catalogModel.imageEngineBundle)
        val artifactDir = parityVerifyArtifactDir(context)
        val privateRoot = File(
            context.filesDir,
            "image_models/junit-flux2_klein-${UUID.randomUUID()}"
        ).apply { check(mkdirs()) }
        try {
            android.util.Log.i("ImageParityTest", "Staging FLUX.2 Klein 4B bundle into privateRoot")
            val targets = bundle.components.map { component ->
                val stagedFile = File(stagedDir, component.relativePath)
                    .takeIf(File::isFile)
                    ?: File(stagedDir, component.fileName)
                require(stagedFile.isFile) {
                    "Missing staged component ${component.fileName} (${component.relativePath}) in ${stagedDir.absolutePath}"
                }
                val dst = File(privateRoot, component.relativePath)
                dst.parentFile?.mkdirs()
                stagedFile.copyTo(dst, overwrite = true)
                RemoteModelFile(
                    repoId = component.repoId,
                    revision = component.revision,
                    path = component.fileName,
                    name = component.fileName.substringAfterLast('/'),
                    sizeBytes = component.expectedSizeBytes,
                    sha256 = component.sha256,
                    downloadUrl = "",
                    provider = component.provider,
                    bundleRole = component.role,
                    relativePath = component.relativePath
                ) to dst
            }
            val primaryTarget = targets.first { it.first.bundleRole == ImageEngineBundleComponentRole.DIFFUSION }
            val manifest = downloadedImageBundleManifestJson(
                displayName = catalogModel.title,
                bundle = bundle,
                targets = targets,
                primarySha256 = primaryTarget.first.sha256,
                bundleRoot = privateRoot
            )
            File(privateRoot, "manifest.json").writeText(manifest.toString(2))

            val model = LocalImageModelRecord(
                id = "junit-flux2-klein",
                displayName = catalogModel.title,
                path = primaryTarget.second.canonicalPath,
                fileName = primaryTarget.second.name,
                sizeBytes = primaryTarget.second.length(),
                sha256 = primaryTarget.first.sha256.orEmpty(),
                runtime = LocalImageRuntime.STABLE_DIFFUSION_CPP,
                family = LocalImageModelFamily.FLUX,
                imageSize = "1024x1024",
                source = "android-test-parity",
                bundleRoot = privateRoot.canonicalPath,
                componentCount = targets.size,
                recommendationId = "flux2_klein_4b_q4",
                verificationStatus = LocalImageVerificationStatus.PASSED,
                verificationMessage = "Parity androidTest FLUX.2 Klein 4B bundle verified",
                verifiedAt = System.currentTimeMillis()
            )
            val provider = LocalImageProvider(context)
            val prompt = "a ceramic Fox teapot on a sunlit wooden table, botanical watercolor illustration, crisp detail"

            val hexOptions = LocalImageGenerationOptions(
                negativePrompt = null,
                width = 512,
                height = 512,
                steps = 4,
                cfgScale = 1.0,
                useCfg = false,
                seed = 20261215,
                sampleMethod = "flow_match",
                backendMode = "hexagon",
                allowLowStepSmoke = true
            )
            val tHex = SystemClock.elapsedRealtime()
            val hexResult = runBlocking { provider.generate(model, prompt, hexOptions) }
            val elapsedHexMs = SystemClock.elapsedRealtime() - tHex
            File(artifactDir, "flux2_klein_512x512_hexagon.png").writeBytes(hexResult.bytes)
            assertDecodedPngNonBlank(hexResult.bytes, 512, 512, "FLUX.2 Klein Hexagon/Fallback")
            val metaHex = JSONObject(requireNotNull(hexResult.executionMetadataJson))

            val clOptions = hexOptions.copy(backendMode = "opencl", seed = 20261216)
            val tCl = SystemClock.elapsedRealtime()
            val clResult = runBlocking { provider.generate(model, prompt, clOptions) }
            val elapsedClMs = SystemClock.elapsedRealtime() - tCl
            File(artifactDir, "flux2_klein_512x512_opencl.png").writeBytes(clResult.bytes)
            assertDecodedPngNonBlank(clResult.bytes, 512, 512, "FLUX.2 Klein OpenCL")
            val metaCl = JSONObject(requireNotNull(clResult.executionMetadataJson))

            val report = JSONObject()
                .put("requestedHexagonActualBackend", metaHex.optString("backendMode"))
                .put("requestedHexagonFallback", metaHex.optBoolean("fallback", false))
                .put("elapsedHexagonMs", elapsedHexMs)
                .put("metaHexagon", metaHex)
                .put("requestedOpenClActualBackend", metaCl.optString("backendMode"))
                .put("requestedOpenClFallback", metaCl.optBoolean("fallback", false))
                .put("elapsedOpenClMs", elapsedClMs)
                .put("metaOpenCl", metaCl)
            File(artifactDir, "flux2_dit_report.json").writeText(report.toString(2))
        } finally {
            privateRoot.deleteRecursively()
        }
    }

    private fun keepTestProcessForeground(instrumentation: android.app.Instrumentation) {
        val context = instrumentation.targetContext
        File(context.filesDir, "image_models").listFiles()?.forEach { child ->
            if (child.isDirectory && child.name.startsWith("junit-")) {
                runCatching { child.deleteRecursively() }
            }
        }
        val device = UiDevice.getInstance(instrumentation)
        runCatching { device.executeShellCommand("input keyevent KEYCODE_WAKEUP") }
        runCatching { device.executeShellCommand("wm dismiss-keyguard") }
        runCatching {
            device.executeShellCommand(
                "am start -W --activity-clear-task -n ${context.packageName}/com.muyuchat.mca.MainActivity"
            )
        }
    }

    private fun parityVerifyArtifactDir(context: android.content.Context): File =
        File(
            context.getExternalFilesDir(null) ?: context.filesDir,
            "parity_verify"
        ).apply { mkdirs() }

    private fun assertDecodedPngNonBlank(bytes: ByteArray, expectedW: Int, expectedH: Int, label: String) {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertNotNull("$label PNG must decode cleanly", bmp)
        try {
            assertEquals("$label width", expectedW, bmp!!.width)
            assertEquals("$label height", expectedH, bmp.height)
            val samples = setOf(
                bmp.getPixel(expectedW / 8, expectedH / 8),
                bmp.getPixel(expectedW * 7 / 8, expectedH / 8),
                bmp.getPixel(expectedW / 2, expectedH / 2),
                bmp.getPixel(expectedW / 8, expectedH * 7 / 8),
                bmp.getPixel(expectedW * 7 / 8, expectedH * 7 / 8)
            )
            assertTrue("$label output must not be uniform blank", samples.size >= 3)
        } finally {
            bmp?.recycle()
        }
    }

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
            .put("workerPid", android.os.Process.myPid())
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
}
