package com.muyuchat.feature.modelhub

import com.muyuchat.core.download.ModelScopeClient
import com.muyuchat.core.download.ModelScopeRecommendedKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The model-introduction catalog and its card entry: every new and formerly
 * hidden chat card opens a read-only dialog with release facts, native
 * capabilities, the capability wired into that card, and only real
 * third-party leaderboard rows (no invented scores).
 */
class ModelIntroCatalogTest {
    private val recommendations = ModelScopeClient().userFacingRecommendedModels()

    @Test
    fun allChatCardsExceptTheUnresearchedDistillationHaveACuratedIntroduction() {
        val chatIds = recommendations
            .filter { it.kind == ModelScopeRecommendedKind.CHAT }
            .map { it.id }
            .toSet()
        val missing = chatIds.filter { modelIntroFor(it) == null }.toSet()
        // qwen35_35b_a3b_iq2_xxs is a third-party Qwen3.6 distillation we have no primary facts for;
        // it deliberately falls back to the catalog description instead of a fabricated profile.
        assertEquals(setOf("qwen35_35b_a3b_iq2_xxs"), missing)

        val formerHidden = setOf(
            "bitcpm4_cann_1b_tq2", "bitcpm4_cann_3b_tq2", "bitcpm4_cann_8b_tq2",
            "gemma4_e2b_iq4", "gemma4_e4b_iq4", "glm47_flash_tq1",
            "google_gemma4_26b_a4b_iq2_xxs", "minicpm_v46_q4", "qwen35_2b_q4"
        )
        val newModelIds = setOf(
            "qwen35_4b_mnn", "qwen35_9b_mnn", "minicpm5_2b_mnn", "minicpm5_1b_mnn",
            "gemma4_26b_a4b_mnn", "minicpm_v47_1b_mnn",
            "qwen35_4b_q4_0_geniex", "qwen35_9b_q4_0_geniex", "gemma4_26b_a4b_qat_q4_0_geniex",
            "minicpm5_2b_gguf", "minicpm5_1b_gguf", "lfm3_17b_q4_k_m_gguf",
            "nemotron_35_bolt_e2b_q4_k_m_gguf", "nemotron_35_bolt_e4b_q4_k_m_gguf",
            "ling30_tiny_q4_k_m_gguf", "minicpm5_15b_q3_gud_lco",
            "nanbeige43_33b_q3_k_m_gguf", "lfm25_24b_a2b_q4_k_m_gguf",
            "bonsai_25_27b_q2_0", "loyal_6gb",
            "minicpm_v47_1b_gguf", "gemma4_12b_qat_q4_0_gguf",
            "gemma4_26b_a4b_qat_q4_0_gguf", "gemma4_31b_qat_q4_0_gguf",
            "qwen38_27b_ud_iq2_xxs", "inkling_2_mini_iq2_xxs",
            "muse_glimmer_15_30b_iq2_xxs", "minicpm_v47_35b_a3b_iq3_m"
        )
        assertTrue(formerHidden.all { modelIntroFor(it) != null })
        assertTrue(newModelIds.all { modelIntroFor(it) != null })
        assertTrue(chatIds.containsAll(formerHidden + newModelIds))
    }

    @Test
    fun allImageCardsHaveACuratedIntroduction() {
        val imageIds = recommendations
            .filter { it.kind == ModelScopeRecommendedKind.IMAGE }
            .map { it.id }
            .toSet()
        val missing = imageIds.filter { modelIntroFor(it) == null }.toSet()
        assertEquals(emptySet<String>(), missing)
    }

    @Test
    fun catalogOnlyKeysExistingRecommendations() {
        val allIds = ModelScopeClient().recommendedModels().map { it.id }.toSet()
        val stale = MODEL_INTRO_CATALOG.keys - allIds
        assertEquals(emptySet<String>(), stale)
    }

    @Test
    fun introductionsCarryReleaseFactsAndNativeCapabilities() {
        val datePattern = Regex("""\d{4}-\d{2}-\d{2}""")
        val boardDates = mapOf(
            "Artificial Analysis" to MODEL_INTRO_AA_DATE,
            "LMArena Text" to MODEL_INTRO_LMARENA_TEXT_DATE,
            "LMArena Vision" to MODEL_INTRO_LMARENA_VISION_DATE,
            "LiveBench 2.0" to MODEL_INTRO_LIVEBENCH_DATE,
            "Artificial Analysis Image" to MODEL_INTRO_IMAGE_DATE,
            "Artificial Analysis Image Edit" to MODEL_INTRO_IMAGE_DATE,
            "GenEval" to MODEL_INTRO_IMAGE_DATE,
            "DPG-Bench" to MODEL_INTRO_IMAGE_DATE,
            "LongText-Bench" to MODEL_INTRO_IMAGE_DATE,
            "HPSv3" to MODEL_INTRO_IMAGE_DATE
        )
        val boardUrls = mapOf(
            "Artificial Analysis" to MODEL_INTRO_AA_URL,
            "LMArena Text" to MODEL_INTRO_LMARENA_TEXT_URL,
            "LMArena Vision" to MODEL_INTRO_LMARENA_VISION_URL,
            "LiveBench 2.0" to MODEL_INTRO_LIVEBENCH_URL,
            "Artificial Analysis Image" to MODEL_INTRO_AA_IMAGE_T2I_URL,
            "Artificial Analysis Image Edit" to MODEL_INTRO_AA_IMAGE_EDIT_URL,
            "GenEval" to MODEL_INTRO_GENEVAL_URL,
            "DPG-Bench" to MODEL_INTRO_DPGBENCH_URL,
            "LongText-Bench" to MODEL_INTRO_LONGTEXT_URL,
            "HPSv3" to MODEL_INTRO_HPSV3_URL
        )
        MODEL_INTRO_CATALOG.forEach { (id, intro) ->
            assertTrue("$id release date", datePattern.matches(intro.releaseDate) || intro.releaseDate.startsWith("未核实"))
            listOf(intro.publisher, intro.license, intro.parameters, intro.contextLength, intro.summary).forEach { value ->
                assertTrue("$id blank release fact", value.isNotBlank())
            }
            assertTrue("$id capabilities", intro.capabilities.isNotEmpty())
            assertTrue("$id blank capability", intro.capabilities.none { it.isBlank() })
            intro.benchmarks.forEach { benchmark ->
                val expectedDate = boardDates[benchmark.board]
                assertNotNull("$id unknown board ${benchmark.board}", expectedDate)
                assertEquals("$id snapshot date", expectedDate, benchmark.snapshotDate)
                assertEquals("$id source url", boardUrls[benchmark.board], benchmark.sourceUrl)
                assertTrue("$id score", benchmark.metric.isNotBlank() && benchmark.score.isNotBlank())
            }
            intro.variantNote?.let { note -> assertTrue("$id blank variant note", note.isNotBlank()) }
        }
        assertNull(modelIntroFor("not_a_real_model_id"))
    }

    @Test
    fun flagshipScoresComeFromTheCitedLeaderboardSnapshots() {
        fun ModelIntro.benchmarksOf(board: String, metric: String) =
            benchmarks.filter { it.board == board && it.metric == metric }

        val qwen4 = requireNotNull(modelIntroFor("qwen4_35b_a3b_ud_iq1_s"))
        assertEquals("23.9", qwen4.benchmarksOf("Artificial Analysis", "Intelligence Index").single().score)
        assertTrue(qwen4.benchmarksOf("LiveBench 2.0", "Coding 编程").single().score == "53.1")
        assertEquals("2026-12-03", qwen4.releaseDate)

        val muse = requireNotNull(modelIntroFor("muse_glimmer_15_30b_iq2_xxs"))
        assertEquals("31.0", muse.benchmarksOf("Artificial Analysis", "Intelligence Index").single().score)
        assertTrue(muse.benchmarksOf("LMArena Text", "Overall 总榜").single().score.contains("第 180/431 名"))
        assertEquals("2026-12-10", muse.releaseDate)

        val inkling = requireNotNull(modelIntroFor("inkling_2_mini_iq2_xxs"))
        assertEquals("19.0", inkling.benchmarksOf("Artificial Analysis", "Intelligence Index").single().score)
        assertTrue(inkling.benchmarksOf("LiveBench 2.0", "Reasoning 推理").single().score == "78.9")
        assertTrue(inkling.benchmarksOf("LMArena Text", "Overall 总榜").single().score.contains("第 224/431 名"))
        assertTrue(inkling.benchmarksOf("LMArena Vision", "Overall 总榜").single().score.contains("第 106/170 名"))

        val qwen38 = requireNotNull(modelIntroFor("qwen38_27b_ud_iq2_xxs"))
        assertTrue(qwen38.benchmarks.none { it.board == "Artificial Analysis" })
        assertTrue(qwen38.benchmarksOf("LMArena Text", "Overall 总榜").single().score.contains("第 89/431 名"))
        assertTrue(qwen38.benchmarksOf("LMArena Vision", "Overall 总榜").single().score.contains("第 42/170 名"))

        val gemma31 = requireNotNull(modelIntroFor("gemma4_31b_qat_q4_0_gguf"))
        assertEquals("85.7%", gemma31.benchmarksOf("Artificial Analysis", "GPQA Diamond").single().score)
        assertTrue(gemma31.benchmarksOf("LMArena Vision", "Overall 总榜").single().score.contains("第 37/170 名"))
        val gemma26 = requireNotNull(modelIntroFor("gemma4_26b_a4b_qat_q4_0_gguf"))
        assertEquals("79.2%", gemma26.benchmarksOf("Artificial Analysis", "GPQA Diamond").single().score)
        val gemma12 = requireNotNull(modelIntroFor("gemma4_12b_qat_q4_0_gguf"))
        assertEquals("75.3%", gemma12.benchmarksOf("Artificial Analysis", "GPQA Diamond").single().score)
        assertEquals("2026-05-23", gemma12.releaseDate)

        val qwen9 = requireNotNull(modelIntroFor("qwen35_9b_mnn"))
        assertEquals("80.6%", qwen9.benchmarksOf("Artificial Analysis", "GPQA Diamond").single().score)
        val m5 = requireNotNull(modelIntroFor("minicpm5_2b_gguf"))
        assertEquals("70.2%", m5.benchmarksOf("Artificial Analysis", "GPQA Diamond").single().score)
        val lfm3 = requireNotNull(modelIntroFor("lfm3_17b_q4_k_m_gguf"))
        assertEquals("91.6%", lfm3.benchmarksOf("Artificial Analysis", "Omniscience 非幻觉率").single().score)

        val ernie = requireNotNull(modelIntroFor("ernie_image_q3"))
        assertEquals("0.8856", ernie.benchmarksOf("GenEval", "GenEval 总分").single().score)
        assertEquals("0.9733 Avg", ernie.benchmarksOf("LongText-Bench", "LongText-Bench").single().score)

        val hidream = requireNotNull(modelIntroFor("hidream_o1_image_q4"))
        assertEquals("979.02", hidream.benchmarksOf("Artificial Analysis Image", "文生图 Elo").single().score)
        assertEquals("0.90", hidream.benchmarksOf("GenEval", "GenEval 总分").single().score)
        assertEquals("89.83", hidream.benchmarksOf("DPG-Bench", "DPG-Bench 总分").single().score)
        assertEquals("10.37", hidream.benchmarksOf("HPSv3", "HPSv3 美学分").single().score)
    }

    @Test
    fun newCardsWithoutLeaderboardRowsStayEmptyInsteadOfInventingScores() {
        val noVerifiedRows = listOf(
            "minicpm_v47_1b_mnn", "minicpm_v47_1b_gguf", "minicpm_v47_35b_a3b_iq3_m",
            "bonsai_25_27b_q2_0", "loyal_6gb", "nemotron_35_bolt_e2b_q4_k_m_gguf",
            "bitcpm4_cann_1b_tq2", "bitcpm4_cann_3b_tq2", "bitcpm4_cann_8b_tq2"
        )
        noVerifiedRows.forEach { id ->
            val intro = requireNotNull(modelIntroFor(id)) { id }
            assertTrue("$id must not invent benchmark rows", intro.benchmarks.isEmpty())
        }
        assertTrue(requireNotNull(modelIntroFor("minicpm_v47_1b_gguf")).benchmarks.isEmpty())
        assertFalse(requireNotNull(modelIntroFor("qwen4_35b_a3b_ud_iq1_s")).benchmarks.isEmpty())
    }

    @Test
    fun recommendationCardsExposeTheIntroductionDialog() {
        val detail = source("feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/RecommendedModelCard.kt")
        val compact = source("feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/RecommendedModelCompactCard.kt")
        val dialog = source("feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/ModelIntroDialog.kt")
        val factsSection = source("feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/ModelIntroHeaderAndFacts.kt")
        val benchmarkSection = source("feature/modelhub/src/main/java/com/muyuchat/feature/modelhub/ModelIntroBenchmarkSection.kt")
        val mainActivity = source("app/src/main/java/com/muyuchat/mca/MainActivity.kt")

        listOf(detail, compact).forEach { card ->
            assertTrue(card.contains("var introVisible by rememberSaveable(model.id) { mutableStateOf(false) }"))
            assertTrue(card.contains("RecommendedModelIntroButton(onClick = { introVisible = true })"))
            assertTrue(card.contains("RecommendedModelIntroSheetHost("))
            assertTrue(card.contains("onDismiss = { introVisible = false }"))
        }
        // In-app browser routing: card detail sheet dispatches via onOpenInAppUrl -> MainActivity internalBrowserUrl.
        assertTrue(detail.contains("onOpenInAppUrl: (String) -> Unit = onOpenExternalPage"))
        assertTrue(detail.contains("onOpenInAppUrl = onOpenInAppUrl"))
        assertTrue(compact.contains("onOpenInAppUrl = host.onOpenInAppPage"))
        assertTrue(dialog.contains("onOpenUrl = onOpenInAppUrl"))
        assertTrue(mainActivity.contains("onOpenInAppPage = { url -> internalBrowserUrl = url }"))

        // Shared entry button: labeled, with the info glyph, localized through one resource.
        assertTrue(detail.contains("val introLabel = stringResource(R.string.model_intro_open)"))
        assertTrue(detail.contains("McaIcons.Info"))
        assertTrue(detail.contains("Text(introLabel)"))

        // Detail sheet uses ModalBottomSheet with Bento facts, capability line, benchmarks, and in-app links.
        assertTrue(dialog.contains("ModalBottomSheet("))
        assertTrue(dialog.contains("ModelIntroBenchmarkDashboard("))
        assertTrue(factsSection.contains("recommendationCapabilityLine(model)"))
        assertTrue(dialog.contains("model.modelPageUrl"))
        assertTrue(benchmarkSection.contains("benchmark.sourceUrl"))
        assertTrue(dialog.contains("intro == null"))
        assertTrue(factsSection.contains("model.description"))
        assertTrue(benchmarkSection.contains("benchmarksEmpty"))
        assertTrue(benchmarkSection.contains("snapshotFootnote"))

        assertTrue(resourceText("model_intro_open") == "模型介绍")
        assertTrue(resourceNames("values").containsAll(INTRO_RESOURCE_NAMES))
        assertEquals(
            introDialogStringNames("values"),
            introDialogStringNames("values-en")
        )
    }

    @Test
    fun benchmarkMetersAndSiblingVariantsParseRealCatalogData() {
        val qwen4 = requireNotNull(modelIntroFor("qwen4_35b_a3b_ud_iq1_s"))
        val chatMeters = buildModelIntroBenchmarkMeters(qwen4.benchmarks)
        val idxMeter = chatMeters.single { it.meaning == ModelIntroMetricMeaning.INTELLIGENCE_INDEX }
        assertEquals(ModelIntroMetricScale.INDEX_SCORE, idxMeter.scale)
        assertNotNull(idxMeter.progress)

        val qwen38 = requireNotNull(modelIntroFor("qwen38_27b_ud_iq2_xxs"))
        val arenaMeters = buildModelIntroBenchmarkMeters(qwen38.benchmarks)
        val textArena = arenaMeters.single { it.meaning == ModelIntroMetricMeaning.ARENA_TEXT_OVERALL }
        assertEquals(89, textArena.rank)
        assertEquals(431, textArena.total)
        assertTrue(textArena.isHeroCandidate)
        assertTrue((textArena.progress ?: 0f) > 0.7f)

        val ernie = requireNotNull(modelIntroFor("ernie_image_q3"))
        val imgMeters = buildModelIntroBenchmarkMeters(ernie.benchmarks)
        val genEval = imgMeters.single { it.meaning == ModelIntroMetricMeaning.GENEVAL }
        assertEquals(ModelIntroMetricScale.UNIT_ONE, genEval.scale)
        assertEquals(0.8856f, requireNotNull(genEval.progress), 1e-4f)

        val anythingQnn = recommendations.single { it.id == "anythingv5_qnn228" }
        val anythingSiblings = findSiblingVariantModels(anythingQnn, recommendations).map { it.model.id }.toSet()
        assertEquals(setOf("anythingv5_qnn228", "anythingv5_mnn"), anythingSiblings)

        val zTurboFp8 = recommendations.single { it.id == "z_image_turbo_fp8" }
        val zSiblings = findSiblingVariantModels(zTurboFp8, recommendations).map { it.model.id }.toSet()
        assertEquals(setOf("z_image_turbo_q4", "z_image_turbo_fp8"), zSiblings)
        val recipe = requireNotNull(extractModelIntroImageRecipe(zTurboFp8))
        assertEquals(1024, recipe.width)
        assertEquals(8, recipe.steps)
        assertFalse(recipe.useCfg)
    }

    private fun introDialogStringNames(valuesDir: String): Set<String> {
        val file = File(projectRoot(), "feature/modelhub/src/main/res/$valuesDir/strings_modelh_model_intro_dialog.xml")
        val pattern = Regex("""<string\s+name="([A-Za-z0-9_]+)"""")
        return pattern.findAll(file.readText(Charsets.UTF_8)).map { it.groupValues[1] }.toSet()
    }

    private fun resourceText(name: String): String? {
        val pattern = Regex("""<string\s+name="$name"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
        val files = File(projectRoot(), "feature/modelhub/src/main/res/values")
            .listFiles { file -> file.isFile && file.name.endsWith(".xml") }.orEmpty()
        return files.firstNotNullOfOrNull { file ->
            pattern.find(file.readText(Charsets.UTF_8))?.groupValues?.get(1)
        }
    }

    @Test
    fun textOnlyCardsDoNotPromiseUnwiredVisionInTheirIntroductions() {
        val qwen4Ids = listOf("qwen4_35b_a3b_ud_iq1_s", "qwen4_35b_a3b_hexq2k_dflash2")
        qwen4Ids.forEach { id ->
            val intro = requireNotNull(modelIntroFor(id))
            assertTrue("$id intro must list its vision capability", intro.capabilities.any {
                it.contains("原生图片理解")
            })
            assertTrue("$id summary must disclose the visual projector", intro.summary.contains("视觉投影器"))
            assertTrue("$id note must disclose the projector and pending proof", intro.variantNote.orEmpty().contains("mmproj"))
            assertTrue("$id note must keep the unverified boundary", intro.variantNote.orEmpty().contains("尚未真机验收") ||
                intro.variantNote.orEmpty().contains("待真机"))
        }

        val textOnlyIds = listOf(
            "qwen35_08b_uncensored_mnn",
            "qwen35_4b_uncensored_mnn",
            "qwen35_9b_uncensored_mnn",
            "gemma4_e2b_iq4",
            "gemma4_e4b_iq4",
            "gemma4_e2b_litertlm_cpu",
            "gemma4_e2b_litertlm_gpu",
            "gemma4_e2b_litertlm_npu",
            "gemma4_e4b_litertlm_cpu",
            "gemma4_e4b_litertlm_gpu",
            "gemma4_e4b_litertlm_npu",
            "gemma4_12b_litertlm_cpu",
            "gemma4_12b_litertlm_gpu",
            "gemma4_12b_litertlm_npu",
            "gemma4_26b_a4b_litertlm_gpu",
            "gemma4_31b_litertlm_gpu"
        )
        textOnlyIds.forEach { id ->
            val intro = requireNotNull(modelIntroFor(id)) { id }
            assertFalse("$id intro still lists a native vision capability", intro.capabilities.any {
                it.contains("原生图片理解")
            })
            assertTrue("$id intro needs an explicit text-only note", intro.variantNote.orEmpty().contains("文本"))
        }

        // Cards that do ship a visual tower keep the upstream capability line.
        listOf(
            "qwen35_2b_q4", "qwen35_4b_mnn", "qwen35_9b_mnn", "gemma4_12b_qat_q4_0_gguf",
            "qwen35_08b_abliterated_gguf", "qwen35_4b_abliterated_gguf", "qwen35_9b_abliterated_gguf",
            "gemma4_e2b_qat_q4_0_gguf", "gemma4_e4b_qat_q4_0_gguf",
            "qwen35_2b_q4_0_geniex", "qwen35_4b_q4_0_geniex", "qwen35_9b_q4_0_geniex",
            "gemma4_e2b_qat_q4_0_geniex", "gemma4_e4b_qat_q4_0_geniex", "gemma4_26b_a4b_qat_q4_0_geniex",
            "gemma4_e2b_uncensored_gguf", "gemma4_e4b_uncensored_gguf"
        ).forEach { id ->
            val intro = requireNotNull(modelIntroFor(id))
            assertTrue("$id should retain its vision capability", intro.capabilities.any {
                it.contains("原生图片理解")
            })
        }
        // Ministral and Nemotron use explicit pending-proof wording rather
        // than the upstream "原生图片理解" phrase, but must still disclose the
        // wired projector and the unverified device boundary.
        listOf("ministral_3_3b_q4_0_geniex", "nemotron_35_bolt_e4b_q4_k_m_gguf").forEach { id ->
            val intro = requireNotNull(modelIntroFor(id))
            assertTrue("$id should advertise its wired projector capability", intro.capabilities.any {
                it.contains("mmproj") && it.contains("待真机")
            })
            assertTrue("$id note should mention mmproj", intro.variantNote.orEmpty().contains("mmproj"))
        }
    }

    private fun resourceNames(valuesDir: String = "values"): Set<String> {
        val pattern = Regex("""<string\s+name="([A-Za-z0-9_]+)"""")
        val files = File(projectRoot(), "feature/modelhub/src/main/res/$valuesDir")
            .listFiles { file -> file.isFile && file.name.endsWith(".xml") }.orEmpty()
        return files.flatMap { file ->
            pattern.findAll(file.readText(Charsets.UTF_8)).map { it.groupValues[1] }.toList()
        }.toSet()
    }

    private fun source(relativePath: String): String =
        File(projectRoot(), relativePath).readText(Charsets.UTF_8)

    private fun projectRoot(): File {
        var directory: File? = File(requireNotNull(System.getProperty("user.dir"))).absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("project root not found")
    }

    private companion object {
        val INTRO_RESOURCE_NAMES = setOf(
            "model_intro_open",
            "model_intro_dialog_title",
            "model_intro_dialog_release_date",
            "model_intro_dialog_publisher",
            "model_intro_dialog_license",
            "model_intro_dialog_parameters",
            "model_intro_dialog_context_length",
            "model_intro_dialog_section_overview",
            "model_intro_dialog_section_capabilities",
            "model_intro_dialog_section_card_capability",
            "model_intro_dialog_section_benchmarks",
            "model_intro_dialog_missing",
            "model_intro_dialog_benchmarks_empty",
            "model_intro_dialog_benchmark_source",
            "model_intro_dialog_snapshot_footnote",
            "model_intro_dialog_open_model_page",
            "model_intro_dialog_close"
        )
    }
}
