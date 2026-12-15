package com.muyuchat.mca

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.muyuchat.core.download.ImageEngineBundleComponentRole
import com.muyuchat.core.download.ImageEngineTask
import com.muyuchat.core.download.ModelScopeClient
import com.muyuchat.core.download.RemoteModelFile
import com.muyuchat.feature.chat.R as ChatR
import java.io.File
import java.security.MessageDigest
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * End-to-end production frontend verification on physical device through `MainActivity` UI ->
 * `MainViewModel` -> `ImageGenerationOwner` -> `LocalImageWorkerService` -> native engines.
 *
 * Uses UiAutomator (`am start -W`) instead of `createAndroidComposeRule` / Espresso to avoid the
 * Android 16/17 removed `InputManager.getInstance()` crash while driving the unmodified app UI.
 */
@RunWith(AndroidJUnit4::class)
class FrontendImageParityDeviceTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val appContext: Context get() = instrumentation.targetContext
    private val device: UiDevice get() = UiDevice.getInstance(instrumentation)

    private val outputRoot: File
        get() = File(appContext.filesDir, "frontend_parity").apply { mkdirs() }

    private fun s(resId: Int): String = appContext.getString(resId)

    @Test
    fun debugFlux2NodeDiff256() {
        val traceModeFile = File(appContext.filesDir, "mca_trace_mode.txt")
        val traceBinFile = File(appContext.filesDir, "flux2_cpu_trace.bin")
        try {
            val casesToRun = if (traceBinFile.isFile && traceBinFile.length() > 80_000L) {
                traceModeFile.writeText("check", Charsets.UTF_8)
                listOf(
                    Triple("flux2_256_opencl_check", Pair(256, 256), 1) to "ceramic fox teapot on a wooden table"
                )
            } else {
                traceBinFile.delete()
                traceModeFile.writeText("save", Charsets.UTF_8)
                listOf(
                    Triple("flux2_256_cpu_save", Pair(256, 256), 1) to "ceramic fox teapot on a wooden table",
                    Triple("flux2_256_opencl_check", Pair(256, 256), 1) to "ceramic fox teapot on a wooden table"
                )
            }
            runFlux2FrontendCases(
                reportName = "flux2_node_diff_report.json",
                casesToRun = casesToRun,
                beforeCase = { caseId ->
                    if (caseId == "flux2_256_opencl_check") {
                        traceModeFile.writeText("check", Charsets.UTF_8)
                    } else {
                        traceModeFile.writeText("save", Charsets.UTF_8)
                    }
                },
                fixedSeed = 42L
            )
        } finally {
            traceModeFile.delete()
        }
    }

    @Test
    fun frontendFlux2Klein4b() {
        File(appContext.filesDir, "mca_trace_mode.txt").delete()
        runFlux2FrontendCases(
            reportName = "flux2_klein_report.json",
            casesToRun = listOf(
                Triple("flux2_512x512_4s", Pair(512, 512), 4) to "ceramic fox teapot on a wooden table, warm morning light",
                Triple("flux2_1024x1024_4s", Pair(1024, 1024), 4) to "cozy sunlit japanese tea room with wooden table and ceramic cup, photorealistic"
            )
        )
    }

    private fun runFlux2FrontendCases(
        reportName: String,
        casesToRun: List<Pair<Triple<String, Pair<Int, Int>, Int>, String>>,
        beforeCase: (String) -> Unit = {},
        fixedSeed: Long? = null
    ) {
        val sourceDir = File("/data/local/tmp/mca-parity-verify/flux2_klein_4b_q4")
        assertTrue("Missing staged source dir: $sourceDir", sourceDir.isDirectory)

        Log.i("FrontendParity", "frontendFlux2Klein4b: start")
        bringTestAppToForegroundBeforeWork()
        clearAllLocalImageModels()

        val rec = ModelScopeClient().recommendedModels().first { it.id == "flux2_klein_4b_q4" }
        val bundle = requireNotNull(rec.imageEngineBundle) { "Missing bundle spec for flux2_klein_4b_q4" }
        val store = LocalImageModelStore(appContext)
        val bundleDir = store.managedBundleDirFor(bundle.id).apply {
            deleteRecursively()
            mkdirs()
        }

        var registeredRecord: LocalImageModelRecord? = null
        val report = JSONObject().put("modelId", rec.id).put("title", rec.title)
        try {
            val copyStartMs = SystemClock.elapsedRealtime()
            val targets = bundle.components.map { component ->
                val relative = component.relativePath.ifBlank { component.fileName }
                val srcName = relative.substringAfterLast('/')
                val srcFile = File(sourceDir, srcName)
                assertTrue("Missing staged component $srcFile", srcFile.isFile && srcFile.length() > 0L)
                val dstFile = File(bundleDir, relative).apply { parentFile?.mkdirs() }
                srcFile.inputStream().use { input ->
                    dstFile.outputStream().use { output ->
                        input.copyTo(output, bufferSize = 1024 * 1024)
                    }
                }
                Log.i("FrontendParity", "Copied ${dstFile.name} (${dstFile.length()} bytes)")
                val sha256 = if (component.sha256 != null && component.expectedSizeBytes == dstFile.length()) {
                    component.sha256!!
                } else {
                    sha256Hex(dstFile)
                }
                val remote = RemoteModelFile(
                    repoId = component.repoId,
                    revision = component.revision,
                    path = component.fileName,
                    name = dstFile.name,
                    sizeBytes = dstFile.length(),
                    sha256 = sha256,
                    downloadUrl = "file://${dstFile.absolutePath}",
                    provider = component.provider,
                    bundleRole = component.role,
                    relativePath = relative
                )
                remote to dstFile
            }
            val primaryTarget = targets.first { (remote, _) ->
                remote.bundleRole == ImageEngineBundleComponentRole.DIFFUSION
            }
            Log.i("FrontendParity", "Writing manifest & registering bundle")
            writeDownloadedImageBundleManifest(
                displayName = rec.title,
                bundleDir = bundleDir,
                bundle = bundle,
                targets = targets,
                primarySha256 = primaryTarget.first.sha256.orEmpty()
            )
            val record = store.registerDownloadedBundle(
                displayName = rec.title,
                bundleDir = bundleDir,
                primaryFile = primaryTarget.second,
                primaryRemote = primaryTarget.first,
                componentCount = targets.size
            )
            registeredRecord = record
            store.saveSelectedBackend(ImageBackend.LOCAL)
            store.saveSelectedModelId(record.id)
            Log.i("FrontendParity", "Registered ${record.id} runtime=${record.runtime}")
            report.put("stagingMs", SystemClock.elapsedRealtime() - copyStartMs)
            report.put("registeredModelId", record.id)
            report.put("runtime", record.runtime.name)

            launchImageWorkspace(modelTitle = rec.title, tag = "flux2")

            expandMoreParametersIfNeeded()
            takeScreenshot("flux2_params_defaults")
            dumpHierarchy("flux2_params_defaults")

            val cases = JSONArray()
            for ((spec, prompt) in casesToRun) {
                val (caseId, dims, steps) = spec
                beforeCase(caseId)
                cases.put(
                    runFrontendGenerationCase(
                        caseId = caseId,
                        width = dims.first,
                        height = dims.second,
                        steps = steps,
                        prompt = prompt,
                        timeoutMs = if (dims.first >= 1024) 1_200_000L else 480_000L,
                        seed = fixedSeed
                    )
                )
            }
            report.put("cases", cases)
            File(outputRoot, reportName).writeText(report.toString(2), Charsets.UTF_8)
        } finally {
            registeredRecord?.let { runCatching { store.deleteModel(it.id) } }
            bundleDir.deleteRecursively()
        }
    }

    private fun runFrontendGenerationCase(
        caseId: String,
        width: Int?,
        height: Int?,
        steps: Int?,
        prompt: String,
        timeoutMs: Long,
        seed: Long? = null
    ): JSONObject {
        val assetStore = ChatSessionStore(appContext)
        val beforeIds = assetStore.loadImages().mapTo(mutableSetOf()) { it.id }
        runCatching { device.executeShellCommand("logcat -c") }
        Log.i("FrontendParity", "Starting case $caseId ${width}x${height} steps=$steps seed=$seed")

        expandMoreParametersIfNeeded()
        if (width != null) {
            setLabeledField(s(ChatR.string.image_input_generation_panels_width_label), width.toString())
        }
        if (height != null) {
            setLabeledField(s(ChatR.string.image_input_generation_panels_height_label), height.toString())
        }
        if (steps != null) {
            setLabeledField(s(ChatR.string.image_input_generation_panels_steps_label), steps.toString())
        }
        if (seed != null) {
            setLabeledField("Seed", seed.toString())
        }
        dismissKeyboardIfBlockingGenerate()

        setPromptText(prompt)
        dismissKeyboardIfBlockingGenerate()
        takeScreenshot("${caseId}_ready")
        dumpHierarchy("${caseId}_ready")

        // Wait briefly for async token counting / IME close animation to settle so Compose stops rebuilding nodes.
        val settleDeadline = SystemClock.elapsedRealtime() + 3_000L
        while (SystemClock.elapsedRealtime() < settleDeadline) {
            if (!device.hasObject(By.textContains("正在计算 Token"))) break
            Thread.sleep(200L)
        }
        Thread.sleep(400L)

        val generateDesc = s(ChatR.string.image_prompt_bar_screens_generate_image)
        val submitWallClockMs = System.currentTimeMillis()
        val startMs = SystemClock.elapsedRealtime()
        var clicked = false
        var clickError: Throwable? = null
        var lastKnownBounds: android.graphics.Rect? = null
        for (attempt in 0 until 8) {
            val freshBtn = device.wait(Until.findObject(By.desc(generateDesc)), 2_000L)
            if (freshBtn != null) {
                runCatching { freshBtn.visibleBounds }.getOrNull()?.let { lastKnownBounds = it }
                val res = runCatching { freshBtn.click() }
                if (res.isSuccess) {
                    clicked = true
                    break
                }
                clickError = res.exceptionOrNull()
            }
            if (attempt >= 2) {
                val rect = lastKnownBounds ?: runCatching {
                    val xmlOut = java.io.ByteArrayOutputStream()
                    device.dumpWindowHierarchy(xmlOut)
                    val xml = xmlOut.toString(Charsets.UTF_8.name())
                    val escaped = Regex.escape(generateDesc)
                    val m = Regex(
                        """content-desc="$escaped"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]""""
                    ).find(xml)
                    m?.let {
                        android.graphics.Rect(
                            it.groupValues[1].toInt(),
                            it.groupValues[2].toInt(),
                            it.groupValues[3].toInt(),
                            it.groupValues[4].toInt(),
                        )
                    }
                }.getOrNull()
                if (rect != null && rect.width() > 0 && rect.height() > 0) {
                    device.click(rect.centerX(), rect.centerY())
                    clicked = true
                    break
                }
            }
            Thread.sleep(350L)
        }
        if (!clicked) {
            throw IllegalStateException("Failed to click generate button ($generateDesc)", clickError)
        }
        Thread.sleep(1_000L)

        val stopDesc = s(ChatR.string.image_prompt_bar_screens_stop_generation)
        val cancelText = s(ChatR.string.image_generation_result_screens_cancel_generation)
        var capturedProgress = false
        var newAsset: ImageAssetRecord? = null
        var consecutiveFailurePolls = 0

        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val currentAssets = assetStore.loadImages()
            val added = currentAssets.firstOrNull { it.id !in beforeIds }
            if (added != null) {
                newAsset = added
                break
            }
            val elapsed = SystemClock.elapsedRealtime() - startMs
            if (!capturedProgress && elapsed >= 8_000L) {
                capturedProgress = true
                takeScreenshot("${caseId}_progress")
            }
            // Only declare failure on positive terminal indicators ("失败" / idle generate button
            // returned) rather than !hasObject(stop), because HyperOS multi-window focus +
            // Compose dot animations can transiently blank UiDevice.hasObject().
            val explicitFailure =
                device.hasObject(By.text("失败")) ||
                    device.hasObject(By.text("本地推理进程未完成"))
            val workerStillRunning = hasActiveWorkerJournal(submitWallClockMs)
            val returnedToIdle =
                elapsed > 20_000L &&
                    !workerStillRunning &&
                    device.hasObject(By.desc(generateDesc)) &&
                    !device.hasObject(By.text("正在创建图片")) &&
                    !device.hasObject(By.desc(stopDesc)) &&
                    !device.hasObject(By.text(cancelText))
            if ((explicitFailure || returnedToIdle) && elapsed > 5_000L) {
                consecutiveFailurePolls++
                if (consecutiveFailurePolls >= 4) {
                    Thread.sleep(1_200L)
                    val lateAdded = assetStore.loadImages().firstOrNull { it.id !in beforeIds }
                    if (lateAdded != null) {
                        newAsset = lateAdded
                        break
                    }
                    takeScreenshot("${caseId}_failed")
                    dumpHierarchy("${caseId}_failed")
                    val tailLogs = captureFilteredLogcat()
                    File(outputRoot, "${caseId}_logcat.txt").writeText(tailLogs, Charsets.UTF_8)
                    throw AssertionError(
                        "$caseId finished without image asset after ${elapsed}ms. Logcat tail:\n" +
                            tailLogs.takeLast(2500)
                    )
                }
            } else {
                consecutiveFailurePolls = 0
            }
            Thread.sleep(1_500L)
        }

        val wallMs = SystemClock.elapsedRealtime() - startMs
        val asset = requireNotNull(newAsset) {
            takeScreenshot("${caseId}_timeout")
            dumpHierarchy("${caseId}_timeout")
            "Timed out waiting for $caseId after ${timeoutMs}ms"
        }

        // Wait until UI finishes resetting from "停止生成" back to idle ("生成图片")
        val doneDeadline = SystemClock.elapsedRealtime() + 10_000L
        while (SystemClock.elapsedRealtime() < doneDeadline) {
            val stopActive =
                device.hasObject(By.desc(stopDesc)) || device.hasObject(By.text(cancelText))
            if (!stopActive && device.hasObject(By.desc(generateDesc))) break
            Thread.sleep(400L)
        }
        Thread.sleep(800L)
        takeScreenshot("${caseId}_done")
        val pngPath = Uri.parse(asset.uriString).path
        val pngFile = pngPath?.let(::File)
        assertTrue("Generated PNG missing at $pngPath", pngFile != null && pngFile.isFile && pngFile.length() > 0L)
        val copiedPng = File(outputRoot, "$caseId.png")
        pngFile!!.copyTo(copiedPng, overwrite = true)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(copiedPng.absolutePath, bounds)
        val metaJson = runCatching { JSONObject(asset.generationMetadataJson) }.getOrNull()
        val tailLogs = captureFilteredLogcat()
        File(outputRoot, "${caseId}_logcat.txt").writeText(tailLogs, Charsets.UTF_8)
        Log.i("FrontendParity", "Finished case $caseId in ${wallMs}ms (${bounds.outWidth}x${bounds.outHeight})")

        val result = JSONObject()
            .put("caseId", caseId)
            .put("wallMs", wallMs)
            .put("assetId", asset.id)
            .put("assetName", asset.name)
            .put("source", asset.source)
            .put("pngBytes", copiedPng.length())
            .put("decodedWidth", bounds.outWidth)
            .put("decodedHeight", bounds.outHeight)
            .put("recordWidth", asset.width)
            .put("recordHeight", asset.height)
            .put("generationMetadata", metaJson ?: asset.generationMetadataJson)
        File(outputRoot, "${caseId}_meta.json").writeText(result.toString(2), Charsets.UTF_8)
        assertFalse("Decoded image width/height invalid", bounds.outWidth <= 0 || bounds.outHeight <= 0)
        return result
    }

    private fun bringTestAppToForegroundBeforeWork() {
        ensureOnboardingCompleted()
        runCatching {
            device.executeShellCommand("am force-stop com.muyuchat.mca")
            device.executeShellCommand("dumpsys deviceidle whitelist +${appContext.packageName}")
            device.executeShellCommand("cmd appops set ${appContext.packageName} RUN_ANY_IN_BACKGROUND allow")
            device.executeShellCommand(
                "am start -W -n ${appContext.packageName}/${MainActivity::class.java.name}"
            )
            device.waitForIdle(2_000L)
        }
    }

    private fun launchImageWorkspace(modelTitle: String, tag: String) {
        Log.i("FrontendParity", "launchImageWorkspace: $tag / $modelTitle")
        val pkg = appContext.packageName
        device.executeShellCommand("am force-stop com.muyuchat.mca")
        device.executeShellCommand(
            "am start -W --activity-clear-task -n $pkg/${MainActivity::class.java.name}"
        )
        device.waitForIdle(3_000L)

        val historyDesc = s(ChatR.string.chat_status_bar_header_open_history)
        var drawerBtn: UiObject2? = null
        val waitDeadline = SystemClock.elapsedRealtime() + 20_000L
        while (SystemClock.elapsedRealtime() < waitDeadline) {
            val laterBtn = device.findObject(By.text("稍后")) ?: device.findObject(By.text("Later"))
            if (laterBtn != null) {
                Log.i("FrontendParity", "Dismissing update dialog: ${laterBtn.text}")
                laterBtn.click()
                device.waitForIdle(2_000L)
            }
            drawerBtn = device.findObject(By.desc(historyDesc))
            if (drawerBtn != null && laterBtn == null) break
            Thread.sleep(500L)
        }
        val finalDrawerBtn = requireNotNull(drawerBtn) {
            dumpHierarchy("${tag}_launch_error")
            takeScreenshot("${tag}_launch_error")
            "Drawer button ($historyDesc) not found"
        }
        finalDrawerBtn.click()
        Thread.sleep(600L)
        (device.findObject(By.text("稍后")) ?: device.findObject(By.text("Later")))?.let {
            it.click()
            device.waitForIdle(1_500L)
            device.findObject(By.desc(historyDesc))?.click()
        }

        val imagesLabel = s(ChatR.string.chat_history_drawer_screens_feature_images)
        val imagesNav = requireNotNull(device.wait(Until.findObject(By.text(imagesLabel)), 10_000L)) {
            dumpHierarchy("${tag}_drawer_error")
            "Images drawer item ($imagesLabel) not found"
        }
        imagesNav.click()

        val promptPlaceholder = s(ChatR.string.image_workspace_screens_prompt_placeholder)
        val generateDesc = s(ChatR.string.image_prompt_bar_screens_generate_image)
        assertTrue(
            "Image workspace did not open",
            device.wait(Until.hasObject(By.desc(generateDesc)), 15_000L) ||
                device.wait(Until.hasObject(By.text(promptPlaceholder)), 5_000L)
        )
        device.waitForIdle(3_000L)

        // Ensure "本地生图" source is active if currently showing cloud.
        val localSourceLabel = s(ChatR.string.image_engine_template_screens_source_local)
        val cloudSourceLabel = s(ChatR.string.image_engine_template_screens_source_cloud)
        if (device.hasObject(By.text(cloudSourceLabel)) && !device.hasObject(By.text(localSourceLabel))) {
            device.findObject(By.text(cloudSourceLabel))?.click()
            device.waitForIdle(1_500L)
            device.findObject(By.text(localSourceLabel))?.click()
            device.waitForIdle(2_000L)
        }
        // If another local model is currently selected, tap the selector to pick modelTitle.
        if (!device.hasObject(By.textContains(modelTitle.take(10)))) {
            device.findObject(By.textContains("选择"))?.click() ?: Unit
            device.waitForIdle(1_500L)
            device.findObject(By.textContains(modelTitle.take(14)))?.click()
            device.waitForIdle(2_000L)
        }
        val cloudParamSummary = s(ChatR.string.image_input_options_panel_parameter_summary_cloud)
        val capabilitiesDeadline = SystemClock.elapsedRealtime() + 45_000L
        while (SystemClock.elapsedRealtime() < capabilitiesDeadline &&
            device.hasObject(By.text(cloudParamSummary))
        ) {
            Thread.sleep(400L)
        }
        takeScreenshot("${tag}_initial_workspace")
        dumpHierarchy("${tag}_initial_workspace")
    }

    private fun expandMoreParametersIfNeeded() {
        val widthLabel = s(ChatR.string.image_input_generation_panels_width_label)
        val stepsLabel = s(ChatR.string.image_input_generation_panels_steps_label)
        if (device.hasObject(By.text(widthLabel)) || device.hasObject(By.text(stepsLabel))) return
        val moreParamsLabel = s(ChatR.string.image_input_options_panel_more_parameters)
        if (!device.hasObject(By.text(moreParamsLabel))) {
            dismissKeyboardIfBlockingGenerate()
            repeat(3) {
                if (device.hasObject(By.text(moreParamsLabel))) return@repeat
                val backBtn = device.findObject(By.desc("返回图片"))
                if (backBtn != null) {
                    Log.i("FrontendParity", "Clicking back to return to options panel")
                    val backClickable =
                        if (backBtn.isClickable) backBtn
                        else backBtn.parent?.parent?.takeIf { it.isClickable }
                            ?: backBtn.parent?.takeIf { it.isClickable }
                            ?: backBtn
                    runCatching { backClickable.click() }
                    device.wait(Until.findObject(By.text(moreParamsLabel)), 5_000L)
                    Thread.sleep(600L)
                } else {
                    device.wait(Until.findObject(By.text(moreParamsLabel)), 1_000L)
                }
            }
        }
        runCatching { device.findObject(By.desc("关闭提示"))?.click() }
        repeat(3) { attempt ->
            if (device.hasObject(By.text(widthLabel)) || device.hasObject(By.text(stepsLabel))) return
            val target = device.wait(Until.findObject(By.text(moreParamsLabel)), 2_500L)
                ?: findOrScrollText(moreParamsLabel)
            val clickable =
                if (target.isClickable) target
                else target.parent?.takeIf { it.isClickable } ?: target
            when (attempt) {
                0 -> target.click()
                1 -> clickable.click()
                else -> {
                    val b = target.visibleBounds
                    runCatching { device.executeShellCommand("input tap ${b.centerX()} ${b.centerY()}") }
                }
            }
            val appeared =
                device.wait(Until.findObject(By.text(widthLabel)), 3_000L)
                    ?: device.findObject(By.text(stepsLabel))
            if (appeared != null) return
            Log.w("FrontendParity", "More parameters click attempt ${attempt + 1} did not reveal width/steps yet")
            Thread.sleep(500L)
        }
        requireNotNull(device.findObject(By.text(widthLabel)) ?: device.findObject(By.text(stepsLabel))) {
            dumpHierarchy("expand_params_error")
            "Width/steps field ($widthLabel/$stepsLabel) did not appear after clicking $moreParamsLabel"
        }
    }

    private fun setLabeledField(label: String, newValue: String) {
        val labelObj = findOrScrollText(label)
        val labelCenterX = labelObj.visibleBounds.centerX()
        val labelCenterY = labelObj.visibleBounds.centerY()

        val editText = findEnclosingEditText(labelObj)
            ?: device.findObjects(By.clazz("android.widget.EditText"))
                .firstOrNull { candidate ->
                    val r = candidate.visibleBounds
                    labelCenterX in (r.left - 36)..(r.right + 36) &&
                        labelCenterY in (r.top - 48)..(r.bottom + 36)
                }
            ?: device.findObjects(By.clazz("android.widget.EditText"))
                .minByOrNull { candidate ->
                    val r = candidate.visibleBounds
                    abs(r.centerX() - labelCenterX) + abs(r.centerY() - labelCenterY)
                }

        val target = requireNotNull(editText) {
            dumpHierarchy("field_not_found_$label")
            "No EditText matched label '$label'"
        }
        target.click()
        Thread.sleep(150L)
        target.text = newValue
        Thread.sleep(150L)
    }

    private fun findEnclosingEditText(node: UiObject2): UiObject2? {
        var cur: UiObject2? = node
        repeat(4) {
            val current = cur ?: return null
            if (current.className == "android.widget.EditText") return current
            val direct = current.findObjects(By.clazz("android.widget.EditText"))
            if (direct.size == 1) return direct[0]
            cur = current.parent
        }
        return null
    }

    private fun setPromptText(prompt: String) {
        val promptPlaceholder = s(ChatR.string.image_workspace_screens_prompt_placeholder)
        val generateDesc = s(ChatR.string.image_prompt_bar_screens_generate_image)
        fun findPromptEdit(): UiObject2? {
            val genBounds = device.findObject(By.desc(generateDesc))?.visibleBounds
            val edits = device.findObjects(By.clazz("android.widget.EditText"))
            return edits.firstOrNull { candidate ->
                candidate.text == promptPlaceholder ||
                    candidate.hasObject(By.text(promptPlaceholder))
            } ?: if (genBounds != null) {
                edits.minByOrNull { abs(it.visibleBounds.centerY() - genBounds.centerY()) }
            } else {
                edits.maxByOrNull { it.visibleBounds.centerY() }
            }
        }

        val initialTarget = requireNotNull(findPromptEdit()) {
            dumpHierarchy("prompt_not_found")
            "Prompt EditText ($promptPlaceholder) not found"
        }
        runCatching { initialTarget.click() }
        Thread.sleep(250L)

        var lastError: Throwable? = null
        repeat(3) {
            val freshTarget = findPromptEdit()
            if (freshTarget != null) {
                val applied = runCatching {
                    freshTarget.text = prompt
                }
                if (applied.isSuccess) {
                    Thread.sleep(200L)
                    return
                }
                lastError = applied.exceptionOrNull()
            }
            Thread.sleep(250L)
        }
        throw IllegalStateException("Failed to set prompt text cleanly", lastError)
    }

    private fun hasActiveWorkerJournal(sinceMillis: Long): Boolean {
        val journalDir = File(appContext.filesDir, "image_execution_journal")
        val files = journalDir.listFiles { f ->
            f.isFile && f.name.startsWith("image-execution-") && f.name.endsWith(".json")
        }.orEmpty()
        val terminalPhases = setOf("COMPLETED", "FAILED", "CANCELLED", "INTERRUPTED")
        return files.any { file ->
            runCatching {
                val json = JSONObject(file.readText(Charsets.UTF_8))
                val updatedAt = json.optLong("updatedAtMs", json.optLong("createdAtMs", 0L))
                val phase = json.optString("phase", "")
                val workerPid = json.optInt("workerPid", -1)
                val pidAlive = workerPid <= 0 || File("/proc/$workerPid").exists()
                updatedAt >= sinceMillis - 5_000L &&
                    phase.isNotBlank() &&
                    phase !in terminalPhases &&
                    pidAlive
            }.getOrDefault(false)
        }
    }

    private fun dismissKeyboardIfBlockingGenerate() {
        val generateDesc = s(ChatR.string.image_prompt_bar_screens_generate_image)
        Thread.sleep(250L)
        repeat(2) {
            runCatching {
                val h = device.displayHeight
                val btn = device.findObject(By.desc(generateDesc))
                val imeVisible = device.findObjects(By.pkg("com.baidu.input_mi")).isNotEmpty()
                val blocked = imeVisible || btn == null || btn.visibleBounds.bottom < (h * 3) / 4
                if (blocked) {
                    device.pressBack()
                    Thread.sleep(450L)
                } else {
                    return
                }
            }
        }
    }

    private fun findOrScrollText(text: String): UiObject2 {
        device.findObject(By.text(text))?.let { return it }
        val scrollables = device.findObjects(By.scrollable(true))
        for (scrollable in scrollables) {
            repeat(4) {
                scrollable.scroll(Direction.DOWN, 0.65f)
                device.findObject(By.text(text))?.let { return it }
            }
            repeat(6) {
                scrollable.scroll(Direction.UP, 0.65f)
                device.findObject(By.text(text))?.let { return it }
            }
        }
        return requireNotNull(device.wait(Until.findObject(By.text(text)), 8_000L)) {
            dumpHierarchy("text_missing_$text")
            "Could not find UI text '$text'"
        }
    }

    private fun clearAllLocalImageModels() {
        val store = LocalImageModelStore(appContext)
        store.loadModels(discover = false).forEach { model ->
            runCatching { store.deleteModel(model.id) }
        }
        val managedDir = store.managedBundleDirFor("cleanup").parentFile
        managedDir?.listFiles()?.forEach { child ->
            if (child.name.startsWith("bundle-") || child.name.startsWith("single-")) {
                child.deleteRecursively()
            }
        }
    }

    private fun ensureOnboardingCompleted() {
        appContext.getSharedPreferences("mca_onboarding", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("onboarding_completed", true)
            .commit()
    }

    private fun takeScreenshot(name: String) {
        runCatching {
            device.takeScreenshot(File(outputRoot, "screen_$name.png"))
        }
    }

    private fun dumpHierarchy(name: String) {
        runCatching {
            device.dumpWindowHierarchy(File(outputRoot, "hierarchy_$name.xml"))
        }
    }

    private fun captureFilteredLogcat(): String =
        runCatching {
            device.executeShellCommand(
                "logcat -d -t 2500 -s FrontendParity MCA-SD MCA-NODE-DIFF GGML GGML_OPENCL LocalImageService LocalImageWorker McaLocalImage SdNative MnnDiffusion QnnImageBridge AndroidRuntime"
            )
        }.getOrElse { it.stackTraceToString() }

    @Test
    fun frontendSdxlBaseQnn() {
        val candidates = listOf(
            File("/data/local/tmp/mca-parity-verify/sdxl_base_qnn2.28_8gen3.zip"),
            File(appContext.getExternalFilesDir(null), "parity_verify/sdxl_base_qnn2.28_8gen3.zip"),
            File("/sdcard/Download/sdxl_base_qnn2.28_8gen3.zip")
        )
        val zipFile = candidates.firstOrNull { it.isFile && it.canRead() && it.length() > 1_000_000L }
            ?: candidates.last()
        assertTrue("Missing readable staged QNN SDXL zip (checked $candidates)", zipFile.isFile && zipFile.canRead() && zipFile.length() > 1_000_000L)
        bringTestAppToForegroundBeforeWork()
        clearAllLocalImageModels()

        val store = LocalImageModelStore(appContext)
        var importedRecord: LocalImageModelRecord? = null
        val report = JSONObject().put("modelId", "sdxl_base_qnn228").put("sourceZip", zipFile.name)
        try {
            val importStartMs = SystemClock.elapsedRealtime()
            val record = store.importFromSource(
                fileName = zipFile.name,
                openSource = { zipFile.inputStream() },
                source = "local"
            )
            importedRecord = record
            store.saveSelectedBackend(ImageBackend.LOCAL)
            store.saveSelectedModelId(record.id)
            report.put("importMs", SystemClock.elapsedRealtime() - importStartMs)
            report.put("registeredModelId", record.id)
            report.put("runtime", record.runtime.name)

            launchImageWorkspace(modelTitle = record.displayName, tag = "sdxl_qnn")
            expandMoreParametersIfNeeded()
            takeScreenshot("sdxl_qnn_params_defaults")
            dumpHierarchy("sdxl_qnn_params_defaults")

            val cases = JSONArray()
            cases.put(
                runFrontendGenerationCase(
                    caseId = "sdxl_qnn_1024x1024_20s",
                    width = 1024,
                    height = 1024,
                    steps = 20,
                    prompt = "a clean studio photograph of a ceramic fox teapot on a wooden desk, warm morning light",
                    timeoutMs = 360_000L
                )
            )
            cases.put(
                runFrontendGenerationCase(
                    caseId = "sdxl_qnn_768x1024_20s",
                    width = 768,
                    height = 1024,
                    steps = 20,
                    prompt = "a sunlit traditional japanese wooden tea room with paper shoji screens, photorealistic",
                    timeoutMs = 360_000L
                )
            )
            report.put("cases", cases)
            File(outputRoot, "sdxl_base_qnn_report.json").writeText(report.toString(2), Charsets.UTF_8)
        } finally {
            importedRecord?.let { runCatching { store.deleteModel(it.id) } }
            clearAllLocalImageModels()
        }
    }

    @Test
    fun frontendCatalogDownloadAndGenerate() {
        val args = InstrumentationRegistry.getArguments()
        val modelId = args.getString("modelId") ?: "sd15_mnn_512_quality"
        val customWidth = args.getString("width")?.toIntOrNull()
        val customHeight = args.getString("height")?.toIntOrNull()
        val customSteps = args.getString("steps")?.toIntOrNull()
        val prompt = args.getString("prompt")
            ?: "a ceramic fox teapot on a wooden table in warm morning sunlight, high detail, photorealistic"
        val caseId = args.getString("caseId") ?: "${modelId}_default"
        val timeoutMs = args.getString("timeoutMs")?.toLongOrNull() ?: 900_000L

        val rec = ModelScopeClient().recommendedModels().first { it.id == modelId }
        bringTestAppToForegroundBeforeWork()
        val store = LocalImageModelStore(appContext)
        clearAllLocalImageModels()

        val installer = ManagedModelDownloadInstaller(appContext, projectorTargetId = null)
        var installedModelId: String? = null
        val report = JSONObject().put("modelId", rec.id).put("title", rec.title)
        try {
            val installStartMs = SystemClock.elapsedRealtime()
            val installed = runBlocking {
                installer.install(ManagedDownloadRequest.recommended(rec))
            }
            installedModelId = installed.modelId
            val modelRecord = store.loadModels(discover = false).firstOrNull {
                it.id == installed.modelId || it.recommendationId == rec.id
            } ?: error("Installed model not found in store for ${rec.id}: ${installed.message}")
            installedModelId = modelRecord.id
            report.put("installMs", SystemClock.elapsedRealtime() - installStartMs)
            report.put("installStatus", installed.integrityStatus)
            report.put("executionStatus", installed.executionStatus)
            store.saveSelectedBackend(ImageBackend.LOCAL)
            store.saveSelectedModelId(modelRecord.id)

            report.put("registeredModelId", modelRecord.id)
            report.put("runtime", modelRecord.runtime.name)

            launchImageWorkspace(modelTitle = modelRecord.displayName, tag = modelId)
            expandMoreParametersIfNeeded()
            takeScreenshot("${modelId}_params_defaults")
            dumpHierarchy("${modelId}_params_defaults")

            val cases = JSONArray()
            cases.put(
                runFrontendGenerationCase(
                    caseId = caseId,
                    width = customWidth,
                    height = customHeight,
                    steps = customSteps,
                    prompt = prompt,
                    timeoutMs = timeoutMs
                )
            )
            report.put("cases", cases)
            File(outputRoot, "${modelId}_report.json").writeText(report.toString(2), Charsets.UTF_8)
        } finally {
            installedModelId?.let { runCatching { store.deleteModel(it) } }
            clearAllLocalImageModels()
        }
    }

    @Test
    fun frontendSanaEditV2() {
        bringTestAppToForegroundBeforeWork()
        clearAllLocalImageModels()

        val store = LocalImageModelStore(appContext)
        val rec = ModelScopeClient().recommendedModels().first { it.id == "mnn_sana_edit_v2" }
        val report = JSONObject().put("modelId", rec.id).put("title", rec.title)
        var installedModelId: String? = null
        try {
            val installStartMs = SystemClock.elapsedRealtime()
            val installer = ManagedModelDownloadInstaller(appContext, projectorTargetId = null)
            val installed = runBlocking {
                installer.install(
                    ManagedDownloadRequest(
                        recommendationId = rec.id,
                        catalogFingerprint = managedCatalogFingerprint(rec)
                    )
                )
            }
            val registeredId = installed.imageId ?: error("mnn_sana_edit_v2 did not register")
            val registered = store.loadModels().firstOrNull { it.id == registeredId }
                ?: error("mnn_sana_edit_v2 model $registeredId not found in store")
            installedModelId = registered.id
            store.saveSelectedBackend(ImageBackend.LOCAL)
            store.saveSelectedModelId(registered.id)
            report.put("installMs", SystemClock.elapsedRealtime() - installStartMs)
            report.put("registeredModelId", registered.id)
            report.put("runtime", registered.runtime.name)

            launchImageWorkspace(modelTitle = rec.title, tag = rec.id)
            expandMoreParametersIfNeeded()
            takeScreenshot("${rec.id}_params_defaults")
            dumpHierarchy("${rec.id}_params_defaults")

            val sketchAction = s(ChatR.string.image_editor_sketch_open_blank_action)
            val sketchBtn = requireNotNull(device.wait(Until.findObject(By.text(sketchAction)), 5_000L)) {
                dumpHierarchy("${rec.id}_sketch_btn_missing")
                "Sketch button ($sketchAction) not found"
            }
            sketchBtn.click()
            device.waitForIdle(1_500L)

            val canvasDesc = s(ChatR.string.image_editor_sketch_canvas_description)
            val canvas = requireNotNull(device.wait(Until.findObject(By.desc(canvasDesc)), 8_000L)) {
                dumpHierarchy("${rec.id}_sketch_canvas_missing")
                "Sketch canvas ($canvasDesc) not found"
            }
            val b = canvas.visibleBounds
            device.swipe(
                b.left + b.width() / 4,
                b.centerY(),
                b.right - b.width() / 4,
                b.centerY(),
                18
            )
            Thread.sleep(400L)
            device.swipe(
                b.centerX(),
                b.top + b.height() / 4,
                b.centerX(),
                b.bottom - b.height() / 4,
                18
            )
            Thread.sleep(400L)
            takeScreenshot("${rec.id}_sketch_drawn")

            val confirmAction = s(ChatR.string.image_editor_sketch_confirm)
            val confirmBtn = requireNotNull(device.wait(Until.findObject(By.text(confirmAction)), 5_000L)) {
                dumpHierarchy("${rec.id}_sketch_confirm_missing")
                "Sketch confirm button ($confirmAction) not found"
            }
            confirmBtn.click()
            device.waitForIdle(2_000L)

            val cases = JSONArray()
            cases.put(
                runFrontendGenerationCase(
                    caseId = "mnn_sana_edit_v2_default",
                    width = null,
                    height = null,
                    steps = null,
                    prompt = "turn this simple teapot sketch into a clean pastel studio illustration, warm sunlight",
                    timeoutMs = 900_000L
                )
            )
            report.put("cases", cases)
            File(outputRoot, "${rec.id}_report.json").writeText(report.toString(2), Charsets.UTF_8)
        } finally {
            installedModelId?.let { runCatching { store.deleteModel(it) } }
            clearAllLocalImageModels()
        }
    }

    @Test
    fun frontendQwenImage21Mnn() {
        val store = LocalImageModelStore(appContext)
        val rec = ModelScopeClient().recommendedModels().first { it.id == "qwen_image_21_mnn_opencl" }
        val bundle = requireNotNull(rec.imageEngineBundle) { "Missing bundle spec for qwen_image_21_mnn_opencl" }
        val externalFilesRoot = appContext.getExternalFilesDir(null)
        val stageCandidates = listOfNotNull(
            externalFilesRoot?.let { File(it, "qwen_stage") },
            File(store.managedDir, "qwen_stage"),
            File("/data/local/tmp/mca-parity-verify/qwen_image_21_mnn_opencl")
        )
        var sourceDir = stageCandidates.firstOrNull { it.isDirectory }
            ?: error("Missing staged Qwen-Image-2.1 MNN dir (checked $stageCandidates)")

        bringTestAppToForegroundBeforeWork()
        val preservedStage = externalFilesRoot?.let { File(it, "qwen_stage") }
        if (sourceDir == File(store.managedDir, "qwen_stage") && preservedStage != null) {
            preservedStage.deleteRecursively()
            if (sourceDir.renameTo(preservedStage)) {
                sourceDir = preservedStage
            }
        }
        clearAllLocalImageModels()

        val bundleDir = store.managedBundleDirFor(bundle.id).apply {
            deleteRecursively()
            mkdirs()
        }
        var registeredRecord: LocalImageModelRecord? = null
        val report = JSONObject().put("modelId", rec.id).put("title", rec.title)
        try {
            val stageStartMs = SystemClock.elapsedRealtime()
            val manifestShaByPath = runCatching {
                val existingManifest = File(sourceDir, "manifest.json")
                if (!existingManifest.isFile) emptyMap()
                else {
                    val arr = JSONObject(existingManifest.readText()).optJSONArray("components") ?: JSONArray()
                    buildMap {
                        for (i in 0 until arr.length()) {
                            val obj = arr.optJSONObject(i) ?: continue
                            val path = obj.optString("path").trim()
                            val sha = obj.optString("sha256").trim()
                            if (path.isNotBlank() && sha.length == 64) put(path, sha)
                        }
                    }
                }
            }.getOrDefault(emptyMap())

            val targets = bundle.components.mapNotNull { component ->
                val relative = component.relativePath.ifBlank { component.fileName }
                val srcFile = File(sourceDir, relative).takeIf { it.isFile }
                    ?: File(sourceDir, relative.substringAfterLast('/'))
                if (!component.required && (!srcFile.isFile || srcFile.length() <= 0L)) {
                    return@mapNotNull null
                }
                assertTrue("Missing staged component $relative in $sourceDir", srcFile.isFile && srcFile.length() > 0L)
                val dstFile = File(bundleDir, relative).apply { parentFile?.mkdirs() }
                if (!srcFile.renameTo(dstFile)) {
                    srcFile.inputStream().use { input ->
                        dstFile.outputStream().use { output ->
                            input.copyTo(output, bufferSize = 1024 * 1024)
                        }
                    }
                    srcFile.delete()
                }
                val sha256 = manifestShaByPath[relative]
                    ?: if (component.sha256 != null && component.expectedSizeBytes == dstFile.length()) {
                        component.sha256!!
                    } else {
                        sha256Hex(dstFile)
                    }
                val remote = RemoteModelFile(
                    repoId = component.repoId,
                    revision = component.revision,
                    path = component.fileName,
                    name = dstFile.name,
                    sizeBytes = dstFile.length(),
                    sha256 = sha256,
                    downloadUrl = "file://${dstFile.absolutePath}",
                    provider = component.provider,
                    bundleRole = component.role,
                    relativePath = relative
                )
                remote to dstFile
            }
            val primaryTarget = targets.first { (remote, _) ->
                remote.bundleRole == ImageEngineBundleComponentRole.DIFFUSION
            }
            val maxComponentMtime = targets.maxOfOrNull { (_, file) -> file.lastModified() } ?: 0L
            listOf("tokenizer.mtok", ".mca-component-audit.json").forEach { extraName ->
                val srcExtra = File(sourceDir, extraName)
                if (srcExtra.isFile && srcExtra.length() > 0L) {
                    val dstExtra = File(bundleDir, extraName)
                    if (!srcExtra.renameTo(dstExtra)) {
                        srcExtra.copyTo(dstExtra, overwrite = true)
                        srcExtra.delete()
                    }
                    if (extraName == ".mca-component-audit.json") {
                        dstExtra.setLastModified(maxOf(System.currentTimeMillis(), maxComponentMtime + 2_000L))
                    }
                }
            }
            writeDownloadedImageBundleManifest(
                displayName = rec.title,
                bundleDir = bundleDir,
                bundle = bundle,
                targets = targets,
                primarySha256 = primaryTarget.first.sha256.orEmpty()
            )
            val record = store.registerDownloadedBundle(
                displayName = rec.title,
                bundleDir = bundleDir,
                primaryFile = primaryTarget.second,
                primaryRemote = primaryTarget.first,
                componentCount = targets.size
            )
            registeredRecord = record
            store.saveSelectedBackend(ImageBackend.LOCAL)
            store.saveSelectedModelId(record.id)
            report.put("stagingMs", SystemClock.elapsedRealtime() - stageStartMs)
            report.put("registeredModelId", record.id)
            report.put("runtime", record.runtime.name)

            launchImageWorkspace(modelTitle = rec.title, tag = rec.id)
            expandMoreParametersIfNeeded()
            takeScreenshot("${rec.id}_params_defaults")
            dumpHierarchy("${rec.id}_params_defaults")

            val cases = JSONArray()
            cases.put(
                runFrontendGenerationCase(
                    caseId = "${rec.id}_default",
                    width = 512,
                    height = 512,
                    steps = 20,
                    prompt = "a ceramic fox teapot on a wooden table in warm morning sunlight, high detail, photorealistic",
                    timeoutMs = 1_500_000L
                )
            )
            report.put("cases", cases)
            File(outputRoot, "${rec.id}_report.json").writeText(report.toString(2), Charsets.UTF_8)
        } finally {
            registeredRecord?.let { runCatching { store.deleteModel(it.id) } }
            clearAllLocalImageModels()
            sourceDir.deleteRecursively()
        }
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1024 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
