package com.muyuchat.core.modelstore

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TempQairtYamlProbe2 {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun convert() {
        val root = System.getenv("MCA_QAIRT_PROBE_ROOT")?.let { File(it) } ?: temp.newFolder("model").apply {
            File(this, "metadata.yaml").writeText(
                """
                components:
                  ar1_cl4096_1_of_1:
                    inputs:
                      renamed_input:
                        dtype: int32
                    outputs:
                      renamed_output:
                        dtype: uint16
                """.trimIndent()
            )
        }
        val json = requireNotNull(QairtYamlMetadata.toMetadataJson(root))
        val out = temp.newFile("metadata.json")
        out.writeText(json.toString(2) + "\n", Charsets.UTF_8)
        val shards = JSONObject(out.readText()).getJSONObject("model_files")
        assertTrue(shards.length() > 0)
        shards.keys().forEach { shard ->
            val files = shards.getJSONObject(shard)
            for (direction in listOf("inputs", "outputs")) {
                val expected = json.getJSONObject("model_files").getJSONObject(shard).getJSONObject(direction)
                assertTrue(expected.length() > 0)
                assertEquals(expected.keys().asSequence().toSet(), files.getJSONObject(direction).keys().asSequence().toSet())
            }
        }
    }
}
