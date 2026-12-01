package com.muyuchat.core.modelstore

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers the QAIRT/Genie *import* side, which had no manual entry before: a Genie package is a
 * directory of context shards plus configs, and both the ZIP picker and the folder picker must
 * route it away from the MNN preflight.
 */
class QairtImportSupportTest {

    @Test
    fun `a genie layout needs its config and at least one context shard`() {
        assertTrue(
            isQairtBundleLayout(
                listOf("genie_config.json", "tokenizer.json", "part_1_of_3.bin")
            )
        )
        // A ZIP or SAF tree may keep the package inside a folder.
        assertTrue(
            isQairtBundleLayout(
                listOf(
                    "llama1b/llama_v3_2_1b_instruct_part_1_of_3.bin",
                    "llama1b/genie_config.json",
                    "llama1b/tokenizer.json"
                )
            )
        )
        assertFalse(isQairtBundleLayout(listOf("genie_config.json", "tokenizer.json")))
        assertFalse(isQairtBundleLayout(listOf("llm.mnn", "llm.mnn.weight", "llm_config.json")))
        assertFalse(isQairtBundleLayout(emptyList()))
    }

    @Test
    fun `zip entry names are read without extracting the archive`() {
        val zip = File.createTempFile("qairt-names", ".zip")
        try {
            ZipOutputStream(zip.outputStream()).use { out ->
                listOf("bundle/genie_config.json", "bundle/tokenizer.json", "bundle/model.bin")
                    .forEach { name ->
                        out.putNextEntry(ZipEntry(name))
                        out.write(byteArrayOf(1, 2, 3))
                        out.closeEntry()
                    }
            }
            val names = zip.inputStream().use { zipEntryNames(it) }
            assertEquals(3, names.size)
            assertTrue(isQairtBundleLayout(names))

            val detected = zip.inputStream().use { input ->
                val header = input.readPrefixForTest()
                if (classifyModelImport(zip.name, header) == ModelImportKind.MNN_ZIP) {
                    zip.inputStream().use { stream ->
                        if (isQairtBundleLayout(zipEntryNames(stream))) {
                            ModelImportKind.QAIRT_ZIP
                        } else {
                            ModelImportKind.MNN_ZIP
                        }
                    }
                } else {
                    ModelImportKind.MNN_ZIP
                }
            }
            assertEquals(ModelImportKind.QAIRT_ZIP, detected)
        } finally {
            zip.delete()
        }
    }

    @Test
    fun `extracting a genie zip yields a loadable bundle root`() {
        val zip = File.createTempFile("qairt-extract", ".zip")
        val target = File.createTempFile("qairt-target", ".dir").let { probe ->
            probe.delete()
            probe
        }
        try {
            ZipOutputStream(zip.outputStream()).use { out ->
                val genieConfig = """
                    {"dialog":{"version":1,
                     "context":{"version":1,"size":4096},
                     "sampler":{"version":1,"temp":0.8,"top-k":40,"top-p":0.95},
                     "tokenizer":{"version":1,"path":"tokenizer.json"},
                     "engine":{"version":1,"n-threads":3,
                      "backend":{"version":1,"type":"QnnHtp",
                       "QnnHtp":{"version":1,"kv-dim":64},
                       "extensions":"htp_backend_ext_config.json"},
                      "model":{"version":1,"type":"binary",
                       "binary":{"version":1,"ctx-bins":["llama_part_1_of_3.bin"]}}}}}
                """.trimIndent()
                val entries = linkedMapOf(
                    "bundle/genie_config.json" to genieConfig.toByteArray(),
                    "bundle/htp_backend_ext_config.json" to
                        """{"devices":[{"soc_model":69}]}""".toByteArray(),
                    "bundle/tokenizer.json" to """{"model":{"type":"BPE"}}""".toByteArray(),
                    "bundle/llama_part_1_of_3.bin" to byteArrayOf(7, 8, 9, 10)
                )
                entries.forEach { (name, bytes) ->
                    out.putNextEntry(ZipEntry(name))
                    out.write(bytes)
                    out.closeEntry()
                }
            }
            val root = zip.inputStream().use { input ->
                QairtZipImportSupport.extract(input, target)
            }
            assertEquals("bundle", root.name)
            assertTrue(File(root, "genie_config.json").isFile)
            // A Genie repack without metadata.json stays importable: the importer derives the
            // inventory from the shards that are present instead of demanding the AI Hub file.
            val metadata = ensureQairtMetadata(root)
            assertTrue(metadata.isFile)
            val metadataJson = org.json.JSONObject(metadata.readText())
            assertEquals(root.name, metadataJson.optString("model_id"))
            // GenieX's spec loader requires model_files to be an object keyed by shard name; an
            // array fails natively with -100201, which is exactly the device-side failure this
            // derivation replaced.
            val modelFiles = requireNotNull(metadataJson.optJSONObject("model_files"))
            assertTrue(modelFiles.has("llama_part_1_of_3.bin"))
            val readiness = QairtBundleReadinessAnalyzer.analyze(root)
            assertTrue(readiness.diagnosticSummary(), readiness.canLoad)
        } finally {
            zip.delete()
            target.deleteRecursively()
        }
    }

    @Test
    fun `a traversal entry is rejected instead of escaping the bundle`() {
        val zip = File.createTempFile("qairt-escape", ".zip")
        val target = File.createTempFile("qairt-escape-target", ".dir").let { probe ->
            probe.delete()
            probe
        }
        try {
            ZipOutputStream(zip.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("../escaped.txt"))
                out.write(byteArrayOf(1))
                out.closeEntry()
            }
            runCatching {
                zip.inputStream().use { input -> QairtZipImportSupport.extract(input, target) }
            }.onSuccess { throw AssertionError("traversal entry must be rejected") }
        } finally {
            zip.delete()
            target.deleteRecursively()
        }
    }
}

/** Reads the first bytes of a stream exactly like the production classifier does. */
private fun java.io.InputStream.readPrefixForTest(): ByteArray {
    val buffer = ByteArray(4)
    val read = read(buffer)
    return if (read <= 0) ByteArray(0) else buffer.copyOf(read)
}
