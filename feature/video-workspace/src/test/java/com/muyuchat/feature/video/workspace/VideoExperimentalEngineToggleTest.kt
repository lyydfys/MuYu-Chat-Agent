package com.muyuchat.feature.video.workspace

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The external-engine switch (proposal: engine selection for E2E acceptance).
 *
 * The switch defaults to ON with the built-in MCA engine kept as the opt-out fallback, persists
 * through its injected preference store, and is only ever read when a submit freezes its engine —
 * history and retries keep their recorded snapshot.
 *
 * The page-level assertions are resource based: the screen copy lives in the `values` XML files since
 * the i18n refactor, so the test resolves the expected Chinese text to the resource names that carry
 * it and requires the screen to render one of them through `stringResource`. A copy that is only
 * hard-coded, only declared but never rendered, or rendered from an unrelated resource still fails.
 */
class VideoExperimentalEngineToggleTest {

    @Test
    fun `the switch defaults to on when nothing was ever persisted`() {
        val viewModel = source("VideoWorkspaceViewModel.kt")
        assertTrue(
            "an absent preference must select the external engine",
            viewModel.contains("enginePreference?.isExternalEngineEnabled() ?: true"),
        )
        assertTrue(
            "the switch state must exist as a read-only projection",
            viewModel.contains("val externalEngineEnabled: StateFlow<Boolean>"),
        )
    }

    @Test
    fun `the engine is only written into submits made after the switch was enabled`() {
        val viewModel = source("VideoWorkspaceViewModel.kt")
        assertTrue(
            "submit must freeze the selection of the moment, not a global flag",
            viewModel.contains("val engine = selectedEngine()"),
        )
        assertTrue(
            "enabled means the external backend",
            viewModel.contains("VideoLocalEngine.SDCPP_EXTERNAL"),
        )
        assertTrue(
            "disabled means the built-in engine",
            viewModel.contains("VideoLocalEngine.DEFAULT"),
        )
        assertTrue(
            "turning the switch persists it through the injected preference port",
            viewModel.contains("enginePreference?.setExternalEngineEnabled(enabled)"),
        )
    }

    @Test
    fun `the product Turbo LoRA is frozen only for external-engine submits`() {
        val viewModel = source("VideoWorkspaceViewModel.kt")
        assertTrue(
            "a local submit carries the LoRA binding resolved at submit time",
            viewModel.contains("val loraSpecs = turboLoraSpecs(engine)"),
        )
        assertTrue(
            "the built-in engine must never receive a LoRA binding",
            viewModel.contains("if (engine != VideoLocalEngine.SDCPP_EXTERNAL) return emptyList()"),
        )
        assertTrue(
            "a missing asset falls back to no binding instead of inventing a recipe",
            viewModel.contains("takeIf { it.isNotBlank() } ?: return emptyList()"),
        )
    }

    @Test
    fun `the full-VAE switch defaults off for fast TAEHV decoding and persists through the same preference port`() {
        val viewModel = source("VideoWorkspaceViewModel.kt")
        assertTrue(
            "an absent preference must default to fast TAEHV decoding (full VAE off)",
            viewModel.contains("enginePreference?.isFullVaeEnabled() ?: false"),
        )
        assertTrue(
            "the full-VAE state must exist as a read-only projection",
            viewModel.contains("val fullVaeDecode: StateFlow<Boolean>"),
        )
        assertTrue(
            "turning the switch persists it through the injected preference port",
            viewModel.contains("enginePreference?.setFullVaeEnabled(enabled)"),
        )
    }

    @Test
    fun `the workspace opens in simplified creation mode by default`() {
        val viewModel = source("VideoWorkspaceViewModel.kt")
        assertTrue(
            "the video workspace must open in SIMPLIFIED mode by default",
            viewModel.contains("MutableStateFlow(ViewMode.SIMPLIFIED)"),
        )
    }

    @Test
    fun `the page renders an accessible full-VAE switch row`() {
        val screen = source("ui/VideoWorkspaceScreen.kt")
        assertTrue(
            "the row must be addressable for UI tests",
            screen.contains("testTag(\"video.full_vae_toggle\")"),
        )
        assertTrue(
            "the switch must be addressable for UI tests",
            screen.contains("testTag(\"video.full_vae_switch\")"),
        )
    }

    @Test
    fun `the page renders an accessible switch row and says which engine is active`() {
        val screen = source("ui/VideoWorkspaceScreen.kt")
        assertTrue(
            "the row must be addressable for UI tests",
            screen.contains("testTag(\"video.external_engine_toggle\")"),
        )
        assertTrue(
            "the row must expose switch semantics",
            screen.contains("role = Role.Switch"),
        )

        // "the enabled copy names the external backend": the name may be carried by any resource
        // (the on hint, the description or the default notice), but the row must render one of them.
        val enabledCandidates = resourcesWithCopy("sdcpp_external")
        assertTrue(
            "a string resource must carry the external-backend name",
            enabledCandidates.isNotEmpty(),
        )
        val renderedEnabled = renderedResources(screen, enabledCandidates)
        assertTrue(
            "the enabled copy must name the external backend through a string resource, " +
                "rendered=${renderedEnabled.map { it.name }}, candidates=${enabledCandidates.map { it.name }}",
            renderedEnabled.isNotEmpty(),
        )

        // "the off copy states the built-in fallback".
        val offCandidates = resourcesWithCopy("使用内置 MCA 引擎")
        assertTrue(
            "a string resource must carry the built-in fallback copy",
            offCandidates.isNotEmpty(),
        )
        val renderedOff = renderedResources(screen, offCandidates)
        assertTrue(
            "the off copy must state the built-in fallback through a string resource, " +
                "rendered=${renderedOff.map { it.name }}, candidates=${offCandidates.map { it.name }}",
            renderedOff.isNotEmpty(),
        )

        assertTrue(
            "the promoted engine must not be labelled experimental any more",
            !screen.contains("实验性视频后端"),
        )
        // The copy moved into the resource table, so the same claim has to be re-checked there:
        // none of the engine-card strings may call the promoted engine experimental.
        val engineCardCopy = stringResources().filter {
            it.name.startsWith("video_workspace_screen_engine_") ||
                it.name.startsWith("video_workspace_screen_external_engine_")
        }
        assertTrue(
            "the engine card copy must live in string resources, got ${engineCardCopy.map { it.name }}",
            engineCardCopy.isNotEmpty(),
        )
        val experimental = engineCardCopy.filter { it.text.contains("实验性") }
        assertTrue(
            "the engine card copy must not call the promoted engine experimental, " +
                "got=${experimental.map { it.name }}",
            experimental.isEmpty(),
        )
    }

    /** A `<string>` entry of the module's default (Simplified Chinese) resource set. */
    private data class StringResource(val name: String, val text: String)

    /**
     * Every `<string>` entry of the `src/main/res/values` XML files.
     *
     * This is the source of truth for the visible page copy after the i18n refactor; the Kotlin
     * sources only carry the `R.string.*` references now.
     */
    private fun stringResources(): List<StringResource> {
        val valuesDir = listOf(
            File("src/main/res/values"),
            File("feature/video-workspace/src/main/res/values"),
        ).firstOrNull { it.isDirectory }
        checkNotNull(valuesDir) { "resource directory not found: src/main/res/values" }
        val files = checkNotNull(
            valuesDir.listFiles { file -> file.isFile && file.name.endsWith(".xml") },
        ) { "cannot list ${valuesDir.path}" }.sortedBy { it.name }
        check(files.isNotEmpty()) { "no *.xml under ${valuesDir.path}" }

        val comments = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
        val entries = Regex("<string\\s+name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
        return files.flatMap { file ->
            entries.findAll(file.readText().replace(comments, ""))
                .map { match -> StringResource(match.groupValues[1], decodeAndroidString(match.groupValues[2])) }
                .toList()
        }
    }

    private fun decodeAndroidString(raw: String): String {
        Regex("\\A<!\\[CDATA\\[(.*)]]>\\z", RegexOption.DOT_MATCHES_ALL)
            .matchEntire(raw)
            ?.let { return it.groupValues[1] }
        return raw
            .replace("\\'", "'")
            .replace("\\\"", "\"")
            .replace("\\n", "\n")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
    }

    /** Every resource whose Chinese copy contains [copy]; the page may render any one of them. */
    private fun resourcesWithCopy(copy: String): List<StringResource> =
        stringResources().filter { it.text.contains(copy) }

    /** The subset of [candidates] that [source] actually renders through `stringResource`. */
    private fun renderedResources(source: String, candidates: List<StringResource>): List<StringResource> {
        val byName = candidates.associateBy { it.name }
        return Regex("stringResource\\(\\s*R\\.string\\.([A-Za-z0-9_]+)")
            .findAll(source)
            .mapNotNull { byName[it.groupValues[1]] }
            .distinctBy { it.name }
            .toList()
    }

    private fun source(relative: String): String {
        val candidates = listOf(
            File("src/main/java/com/muyuchat/feature/video/workspace/$relative"),
            File("feature/video-workspace/src/main/java/com/muyuchat/feature/video/workspace/$relative"),
        )
        val file = candidates.firstOrNull { it.isFile }
        checkNotNull(file) { "source file not found: $relative" }
        return file.readText()
    }
}
