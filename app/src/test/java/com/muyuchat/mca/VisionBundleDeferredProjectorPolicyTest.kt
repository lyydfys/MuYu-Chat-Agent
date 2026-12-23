package com.muyuchat.mca

import com.muyuchat.core.modelstore.ChatModelRuntime
import com.muyuchat.core.download.ModelScopeClient
import com.muyuchat.core.download.ModelScopeRecommendedModel
import com.muyuchat.core.download.RecommendedChatRuntime
import com.muyuchat.core.download.RemoteModelFile
import com.muyuchat.core.download.VisionModelBundleComponentRole
import com.muyuchat.core.download.VisionModelBundleRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Option B for `downloadProjectorByDefault=false`: the card's primary download
 * only fetches the main model; the projector remains in the repository file
 * list for the explicit download-and-bind action. This pure policy test covers
 * the selection used by ManagedModelDownloadInstaller for all eight cards.
 */
class VisionBundleDeferredProjectorPolicyTest {
    private val models = ModelScopeClient().recommendedModels()
    private val deferredIds = setOf(
        "bonsai_25_27b_q2_0",
        "google_gemma4_26b_a4b_iq2_xxs",
        "gemma4_26b_a4b_qat_q4_0_gguf",
        "gemma4_31b_qat_q4_0_gguf",
        "qwen38_27b_ud_iq2_xxs",
        "inkling_2_mini_iq2_xxs",
        "muse_glimmer_15_30b_iq2_xxs",
        "minicpm_v47_35b_a3b_iq3_m"
    )

    @Test
    fun exactlyTheEightDeferredBundlesHoldAProjectorOutOfDefaultDownload() {
        val deferred = models.filter { it.visionModelBundle?.downloadProjectorByDefault == false }

        assertEquals(deferredIds, deferred.map { it.id }.toSet())
        deferred.forEach { model ->
            val bundle = requireNotNull(model.visionModelBundle)
            assertEquals(VisionModelBundleRuntime.GGUF_MMPROJ, bundle.runtime)
            assertEquals(RecommendedChatRuntime.GGUF, model.chatRuntime)
            assertTrue("${model.id} must expose a projector in its file list", bundle.components.any {
                it.role == VisionModelBundleComponentRole.PROJECTOR
            })
        }
    }

    @Test
    fun deferredBundleDefaultPlanOmitsProjectorButKeepsMainModelAndOtherComponents() {
        val model = model("gemma4_26b_a4b_qat_q4_0_gguf")
        val bundle = requireNotNull(model.visionModelBundle)
        val files = remoteFiles(bundle.components.map { it.role to it.fileName })
        val extra = RemoteModelFile(
            repoId = model.repoId,
            revision = model.revision,
            path = "extra-preprocessor.json",
            name = "extra-preprocessor.json",
            downloadUrl = "https://example.invalid/extra-preprocessor.json",
            provider = model.provider,
            visionBundleRole = VisionModelBundleComponentRole.PREPROCESSOR,
            relativePath = "extra-preprocessor.json"
        )

        val plan = visionBundleDefaultDownloadComponents(bundle, files + extra)

        assertFalse(plan.any { it.visionBundleRole == VisionModelBundleComponentRole.PROJECTOR })
        assertTrue(plan.any { it.visionBundleRole == VisionModelBundleComponentRole.MAIN_MODEL })
        assertTrue(plan.contains(extra))
        // The file list still exposes the projector for the explicit action.
        assertTrue(files.any { it.visionBundleRole == VisionModelBundleComponentRole.PROJECTOR })
    }

    @Test
    fun optInBundleStillDownloadsTheCompleteBundleByDefault() {
        val model = model("gemma4_12b_qat_q4_0_gguf")
        val bundle = requireNotNull(model.visionModelBundle)
        val roles = bundle.components.map { it.role }

        assertTrue(bundle.downloadProjectorByDefault)
        assertTrue(roles.contains(VisionModelBundleComponentRole.MAIN_MODEL))
        assertTrue(roles.contains(VisionModelBundleComponentRole.PROJECTOR))
        val files = remoteFiles(bundle.components.map { it.role to it.fileName })
        assertEquals(files, visionBundleDefaultDownloadComponents(bundle, files))
    }

    @Test
    fun genieXVisionBundlesKeepGenieXRuntimeWhilePlainGgufUsesLlamaCpp() {
        listOf(
            "qwen35_2b_q4_0_geniex",
            "qwen35_4b_q4_0_geniex",
            "qwen35_9b_q4_0_geniex",
            "gemma4_e2b_qat_q4_0_geniex",
            "gemma4_e4b_qat_q4_0_geniex",
            "gemma4_26b_a4b_qat_q4_0_geniex",
            "ministral_3_3b_q4_0_geniex"
        ).forEach { id ->
            val model = model(id)
            assertEquals(VisionModelBundleRuntime.GGUF_MMPROJ, model.visionModelBundle?.runtime)
            assertTrue("$id must download its projector by default", model.visionModelBundle?.downloadProjectorByDefault == true)
            assertEquals(ChatModelRuntime.GENIEX_LLAMA_CPP, visionBundleRegistrationRuntime(model))
        }
        listOf(
            "gemma4_e2b_qat_q4_0_gguf",
            "gemma4_e4b_qat_q4_0_gguf",
            "qwen35_08b_abliterated_gguf",
            "gemma4_e2b_uncensored_gguf",
            "nemotron_35_bolt_e4b_q4_k_m_gguf"
        ).forEach { id ->
            assertEquals(ChatModelRuntime.LLAMA_CPP, visionBundleRegistrationRuntime(model(id)))
        }
    }

    private fun model(id: String): ModelScopeRecommendedModel =
        models.single { it.id == id }

    private fun remoteFiles(entries: List<Pair<VisionModelBundleComponentRole, String>>): List<RemoteModelFile> =
        entries.map { (role, name) ->
            RemoteModelFile(
                repoId = "example.test/vision",
                revision = "0123456789abcdef0123456789abcdef01234567",
                path = name,
                name = name,
                downloadUrl = "https://example.invalid/$name",
                provider = models.first { it.visionModelBundle != null }.provider,
                visionBundleRole = role,
                relativePath = name
            )
        }
}
