package com.muyuchat.core.modelstore

import java.io.File
import org.junit.Test

/** Temporary host-side probe for the renamed YAML conversion. */
class TempQairtYamlProbe2 {
    @Test
    fun convert() {
        val root = File("E:/model/qnn-official/llama1b-genie-w4a16-8elite-optai")
        val json = requireNotNull(QairtYamlMetadata.toMetadataJson(root))
        val out = File("E:/MAC/build/device-proof/llama1b-metadata-v5.json")
        out.writeText(json.toString(2) + "\n", Charsets.UTF_8)
        println("PROBE wrote ${out.length()} bytes")
        json.getJSONObject("model_files").keys().forEach { shard ->
            val files = json.getJSONObject("model_files").getJSONObject(shard)
            println("PROBE $shard in=${files.optJSONObject("inputs")?.keys()?.asSequence()?.toList()?.take(6)} out=${files.optJSONObject("outputs")?.keys()?.asSequence()?.toList()?.take(6)}")
        }
    }
}
