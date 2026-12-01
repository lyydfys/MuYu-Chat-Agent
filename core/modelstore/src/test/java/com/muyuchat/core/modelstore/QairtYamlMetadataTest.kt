package com.muyuchat.core.modelstore

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Genie repack without `metadata.json` must stay importable when it ships the vendor tensor
 * specification as `metadata.yaml`.
 *
 * The mapping proven on the validation device: `model_files` entries are keyed by the QNN
 * graph/component names from the export (`ar128_cl4096_1_of_2`, `ar1_cl4096_2_of_2`). Keying them
 * by the shipped `.bin` file names makes GenieX report "no recognisable shard entries" and the
 * native `Llm create` fails, even though the tensor specs are valid.
 */
class QairtYamlMetadataTest {

    private val yaml = """
        components:
          ar128_cl4096_1_of_2:
            inputs:
              input_ids:
                shape:
                - 1
                - 128
                dtype: int32
            outputs:
              /model/model/embed_tokens/Gather_output_0:
                shape:
                - 1
                - 128
                - 2048
                dtype: uint16
                quantization_parameters:
                  scale: 1.0281958113984894e-05
                  offset: -30393
          ar1_cl4096_2_of_2:
            inputs:
              /model/model/embed_tokens/Gather_output_0:
                shape:
                - 1
                - 1
                - 2048
                dtype: uint16
                quantization_parameters:
                  scale: 1.0281958113984894e-05
                  offset: -30393
            outputs:
              logits:
                shape:
                - 1
                - 1
                - 128256
                dtype: uint16
        runtime: genie
        precision: w4a16
    """.trimIndent()

    private fun bundle(): File {
        val root = File.createTempFile("qairt-yaml", ".dir").let { probe ->
            probe.delete()
            probe
        }
        root.mkdirs()
        File(root, "genie_config.json").writeText("""{"dialog":{"version":1}}""")
        File(root, "metadata.yaml").writeText(yaml)
        File(root, "tokenizer.json").writeText("""{"model":{"type":"BPE"}}""")
        File(root, "llama_part_1_of_2.bin").writeBytes(byteArrayOf(1, 2, 3))
        File(root, "llama_part_2_of_2.bin").writeBytes(byteArrayOf(4, 5, 6))
        return root
    }

    @Test
    fun `yaml components become graph-keyed model_files entries`() {
        val root = bundle()
        try {
            val metadata = requireNotNull(QairtYamlMetadata.toMetadataJson(root))
            val modelFiles = requireNotNull(metadata.optJSONObject("model_files"))
            val keys = modelFiles.keys().asSequence().toSet()
            assertEquals(setOf("ar128_cl4096_1_of_2", "ar1_cl4096_2_of_2"), keys)
            val prompt = modelFiles.getJSONObject("ar128_cl4096_1_of_2")
            assertTrue(requireNotNull(prompt.optJSONObject("inputs")).has("input_ids"))
            assertEquals(
                128,
                prompt.getJSONObject("inputs").getJSONObject("input_ids")
                    .getJSONArray("shape").getInt(1)
            )
            val decode = modelFiles.getJSONObject("ar1_cl4096_2_of_2")
            assertEquals(
                1,
                decode.getJSONObject("inputs")
                    .getJSONObject("/model/model/embed_tokens/Gather_output_0")
                    .getJSONArray("shape").getInt(1)
            )
            // Vendor quantization values are carried across verbatim, not recomputed.
            val quant = decode.getJSONObject("inputs")
                .getJSONObject("/model/model/embed_tokens/Gather_output_0")
                .getJSONObject("quantization_parameters")
            assertEquals(-30393L, quant.getLong("offset"))
            assertEquals(1.0281958113984894e-05, quant.getDouble("scale"), 1e-20)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `metadata carries the fields geniex reads around the entries`() {
        val root = bundle()
        try {
            val metadata = requireNotNull(QairtYamlMetadata.toMetadataJson(root))
            assertEquals("geniex_qairt", metadata.getString("runtime"))
            assertEquals("w4a16", metadata.getString("precision"))
            assertEquals(
                4096,
                metadata.getJSONObject("genie").getJSONArray("context_lengths").getInt(0)
            )
            assertEquals("mca-import-metadata-yaml", metadata.getString("derived_by"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `ensureQairtMetadata writes the yaml derived document`() {
        val root = bundle()
        try {
            val written = ensureQairtMetadata(root)
            assertTrue(written.isFile)
            val json = JSONObject(written.readText())
            assertEquals("mca-import-metadata-yaml", json.optString("derived_by"))
            assertNotNull(json.optJSONObject("model_files"))
            assertTrue(json.getJSONObject("model_files").has("ar128_cl4096_1_of_2"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a package without yaml keeps the inventory fallback`() {
        val root = File.createTempFile("qairt-no-yaml", ".dir").let { probe ->
            probe.delete()
            probe
        }
        root.mkdirs()
        try {
            File(root, "genie_config.json").writeText("""{"dialog":{"version":1}}""")
            File(root, "model_part_1_of_1.bin").writeBytes(byteArrayOf(9))
            val written = ensureQairtMetadata(root)
            assertTrue(written.isFile)
            assertEquals("mca-import", JSONObject(written.readText()).optString("derived_by"))
            assertTrue(JSONObject(written.readText()).getJSONObject("model_files").has("model_part_1_of_1.bin"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `unsupported yaml shapes return null instead of a half parsed document`() {
        assertEquals(null, QairtYamlMetadata.parseYaml("components: &anchor\n  value: 1\n"))
        assertEquals(null, QairtYamlMetadata.parseYaml("key: [a, b]\n"))
    }
}
