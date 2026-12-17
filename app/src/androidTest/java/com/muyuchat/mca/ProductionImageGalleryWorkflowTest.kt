package com.muyuchat.mca

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.muyuchat.feature.chat.ChatContentActions
import com.muyuchat.feature.chat.ChatConversationActions
import com.muyuchat.feature.chat.ChatGenerationActions
import com.muyuchat.feature.chat.ChatImageActions
import com.muyuchat.feature.chat.ChatScreen
import com.muyuchat.feature.chat.ChatScreenActions
import com.muyuchat.feature.chat.ChatShellActions
import com.muyuchat.feature.chat.ChatUiState
import com.muyuchat.feature.chat.ImageAssetUiItem
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Verifies the gallery preview, favorite toggle, and return workflow without Espresso
 * (`createComposeRule` calls removed `InputManager.getInstance()` on Android 17).
 */
@RunWith(AndroidJUnit4::class)
class ProductionImageGalleryWorkflowTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation get() = instrumentation.uiAutomation

    @Test
    fun galleryPreviewFavoriteAndReturnRemainBoundToTheSelectedAsset() {
        val context = instrumentation.targetContext
        val runId = UUID.randomUUID().toString()
        val fixtureRoot = File(context.cacheDir, "repair-gallery-$runId").apply { check(mkdir()) }
        val preferences = mutableSetOf<String>()
        val red = createImage(fixtureRoot, "slot-a", Color.RED)
        val green = createImage(fixtureRoot, "slot-b", Color.GREEN)
        var state by mutableStateOf(ChatUiState(images = listOf(red, green)))
        val favoriteEvents = mutableListOf<Pair<String, Boolean>>()
        val app = context.applicationContext as Application
        val resumedHost = AtomicReference<ComponentActivity?>()
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (activity is ComponentActivity) resumedHost.set(activity)
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                resumedHost.compareAndSet(activity as? ComponentActivity, null)
            }
        }
        app.registerActivityLifecycleCallbacks(callbacks)
        try {
            val hostClassName = listOf(
                ComponentActivity::class.java.name,
                MainActivity::class.java.name
            ).first { className ->
                context.packageManager.resolveActivity(
                    Intent().setClassName(context.packageName, className),
                    0
                ) != null
            }
            automation.executeShellCommand(
                "am start -W --activity-clear-task -n ${context.packageName}/$hostClassName"
            ).use { it.close() }
            await("host activity resumed", 30_000L) {
                resumedHost.get()?.let { it.javaClass.name == hostClassName } == true
            }
            val hostActivity = requireNotNull(resumedHost.get())
            instrumentation.runOnMainSync {
                hostActivity.setContent {
                    val host = LocalContext.current
                    val isolated = remember(host) {
                        object : ContextWrapper(host) {
                            override fun getApplicationContext(): Context = this
                            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
                                val testName = "repair-gallery-$runId-$name"
                                preferences += testName
                                return super.getSharedPreferences(testName, mode)
                            }
                        }
                    }
                    CompositionLocalProvider(LocalContext provides isolated) {
                        MaterialTheme {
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
                                        onRegenerate = {},
                                    ),
                                    generation = ChatGenerationActions(
                                        onInputChange = { state = state.copy(input = it) },
                                        onSend = {},
                                        onSendImagePrompt = {},
                                        onStop = {},
                                        onReasoningModeChange = {},
                                        onUploadFile = {},
                                        releaseGenerationImageGrantsIfCoordinatorIdle = { release -> release(); true },
                                    ),
                                    content = ChatContentActions(),
                                    image = ChatImageActions(
                                        onImportImageModel = {},
                                        onSetImageAssetFavorite = { id, favorite ->
                                            favoriteEvents += id to favorite
                                            state = state.copy(images = state.images.map { image ->
                                                if (image.id == id) image.copy(favorite = favorite) else image
                                            })
                                        },
                                    ),
                                    shell = ChatShellActions(
                                        onOpenModels = {},
                                        onOpenRecommendedModels = {},
                                        onOpenSettings = {},
                                        onOpenAgent = {},
                                        onOpenApi = {},
                                        onImportChatModel = {},
                                    ),
                                )
                            )
                        }
                    }
                }
            }

            clickContentDescription(hostActivity, "\u6253\u5f00\u5386\u53f2")
            clickText(hostActivity, "\u56fe\u7247")
            clickTag(hostActivity, "image.asset.${red.id}")
            assertPreviewBitmap(hostActivity, red.id, expectRed = true)
            clickContentDescription(hostActivity, "\u6536\u85cf\u56fe\u7247")
            await("favorite toggle state updated", 5_000L) {
                favoriteEvents == listOf(red.id to true) &&
                    state.images.first { it.id == red.id }.favorite &&
                    !state.images.first { it.id == green.id }.favorite
            }
            clickContentDescription(hostActivity, "\u5173\u95ed\u9884\u89c8")
            awaitTagAbsent(hostActivity, "image.preview.${red.id}")
            clickTag(hostActivity, "image.asset.${green.id}")
            assertPreviewBitmap(hostActivity, green.id, expectRed = false)
            assertFalse(hasTag(hostActivity, "image.preview.${red.id}"))
            clickContentDescription(hostActivity, "\u5173\u95ed\u9884\u89c8")
            await("final preview closed", 5_000L) {
                !hasTag(hostActivity, "image.preview.${green.id}") &&
                    state.images.map(ImageAssetUiItem::id) == listOf(red.id, green.id)
            }
            assertTrue(File(Uri.parse(red.uriString).path!!).isFile)
            assertTrue(File(Uri.parse(green.uriString).path!!).isFile)
        } finally {
            app.unregisterActivityLifecycleCallbacks(callbacks)
            resumedHost.get()?.let { host ->
                runCatching { instrumentation.runOnMainSync { host.finish() } }
            }
            preferences.forEach { context.deleteSharedPreferences(it) }
            fixtureRoot.deleteRecursively()
        }
    }

    private fun activeSemanticsNodes(fallbackActivity: Activity): List<Pair<View, SemanticsNode>> {
        val result = mutableListOf<Pair<View, SemanticsNode>>()
        instrumentation.runOnMainSync {
            val roots = if (Build.VERSION.SDK_INT >= 29) {
                WindowInspector.getGlobalWindowViews().ifEmpty { listOf(fallbackActivity.window.decorView) }
            } else {
                listOf(fallbackActivity.window.decorView)
            }
            fun collectSemantics(ownerView: View, node: SemanticsNode) {
                result.add(ownerView to node)
                node.children.forEach { collectSemantics(ownerView, it) }
            }
            fun visit(view: View) {
                val getter = view.javaClass.methods.firstOrNull {
                    it.name == "getSemanticsOwner" && it.parameterCount == 0
                }
                if (getter != null) {
                    val owner = getter.invoke(view) as? SemanticsOwner
                    if (owner != null) collectSemantics(view, owner.rootSemanticsNode)
                } else if (view is ViewGroup) {
                    for (index in 0 until view.childCount) {
                        visit(view.getChildAt(index))
                    }
                }
            }
            roots.forEach(::visit)
        }
        return result
    }

    private fun hasTag(activity: Activity, tag: String): Boolean =
        activeSemanticsNodes(activity).any { (_, node) ->
            node.config.getOrNull(SemanticsProperties.TestTag) == tag
        }

    private fun awaitTagAbsent(activity: Activity, tag: String) {
        await("tag $tag absent", 10_000L) { !hasTag(activity, tag) }
    }

    private fun clickNode(
        activity: Activity,
        label: String,
        predicate: (SemanticsNode) -> Boolean
    ) {
        var clicked = false
        await("clickable node $label", 15_000L) {
            var matched = false
            instrumentation.runOnMainSync {
                val roots = if (Build.VERSION.SDK_INT >= 29) {
                    WindowInspector.getGlobalWindowViews().ifEmpty { listOf(activity.window.decorView) }
                } else {
                    listOf(activity.window.decorView)
                }
                val found = mutableListOf<SemanticsNode>()
                fun collect(node: SemanticsNode) {
                    if (predicate(node)) found.add(node)
                    node.children.forEach(::collect)
                }
                fun visit(view: View) {
                    val getter = view.javaClass.methods.firstOrNull {
                        it.name == "getSemanticsOwner" && it.parameterCount == 0
                    }
                    if (getter != null) {
                        (getter.invoke(view) as? SemanticsOwner)?.rootSemanticsNode?.let(::collect)
                    } else if (view is ViewGroup) {
                        for (index in 0 until view.childCount) visit(view.getChildAt(index))
                    }
                }
                roots.forEach(::visit)
                val clickable = found.firstOrNull {
                    it.config.getOrNull(SemanticsActions.OnClick)?.action != null
                } ?: found.firstOrNull { node ->
                    generateSequence(node) { it.parent }.any {
                        it.config.getOrNull(SemanticsActions.OnClick)?.action != null
                    }
                }
                val action = clickable?.let { node ->
                    generateSequence(node) { it.parent }.firstNotNullOfOrNull {
                        it.config.getOrNull(SemanticsActions.OnClick)?.action
                    }
                }
                if (action != null) {
                    matched = action.invoke()
                }
            }
            clicked = matched
            matched
        }
        assertTrue("Expected click accepted for $label", clicked)
        SystemClock.sleep(250L)
    }

    private fun clickTag(activity: Activity, tag: String) {
        clickNode(activity, "tag=$tag") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag) == tag
        }
    }

    private fun clickContentDescription(activity: Activity, description: String) {
        clickNode(activity, "desc=$description") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(description) == true
        }
    }

    private fun clickText(activity: Activity, text: String) {
        clickNode(activity, "text=$text") { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
        }
    }

    private fun assertPreviewBitmap(activity: Activity, id: String, expectRed: Boolean) {
        var centerScreenX = -1
        var centerScreenY = -1
        await("preview bitmap $id", 10_000L) {
            val match = activeSemanticsNodes(activity).firstOrNull { (_, node) ->
                node.config.getOrNull(SemanticsProperties.TestTag) == "image.preview.bitmap.$id"
            } ?: return@await false
            val (ownerView, node) = match
            var ready = false
            instrumentation.runOnMainSync {
                val bounds = node.boundsInRoot
                if (bounds.width > 10f && bounds.height > 10f) {
                    val location = IntArray(2)
                    ownerView.getLocationOnScreen(location)
                    centerScreenX = location[0] + ((bounds.left + bounds.right) / 2f).toInt()
                    centerScreenY = location[1] + ((bounds.top + bounds.bottom) / 2f).toInt()
                    ready = true
                }
            }
            ready
        }
        assertTrue(hasTag(activity, "image.preview.$id"))
        SystemClock.sleep(300L)
        val screenshot = requireNotNull(automation.takeScreenshot()) {
            "UiAutomation.takeScreenshot() returned null"
        }
        try {
            assertTrue(
                "Preview center ($centerScreenX, $centerScreenY) out of screenshot ${screenshot.width}x${screenshot.height}",
                centerScreenX in 0 until screenshot.width && centerScreenY in 0 until screenshot.height
            )
            val pixel = screenshot.getPixel(centerScreenX, centerScreenY)
            val alpha = Color.alpha(pixel) / 255f
            val red = Color.red(pixel) / 255f
            val green = Color.green(pixel) / 255f
            assertTrue("Selected fixture bitmap must be visible (alpha=$alpha)", alpha > 0.9f)
            if (expectRed) assertTrue("Expected red pixel, got rgba=($red,$green,${Color.blue(pixel) / 255f})", red > 0.8f && green < 0.2f)
            else assertTrue("Expected green pixel, got rgba=($red,$green,${Color.blue(pixel) / 255f})", green > 0.8f && red < 0.2f)
        } finally {
            screenshot.recycle()
        }
    }

    private fun await(label: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(150L)
        }
        assertTrue("Timed out waiting for $label", condition())
    }

    private fun createImage(root: File, id: String, color: Int): ImageAssetUiItem {
        val file = File(root, "$id.png")
        val bitmap = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
        return ImageAssetUiItem(id, id, Uri.fromFile(file).toString(), "import", "fixture-$id", "", "48x32", 48, 32)
    }
}
