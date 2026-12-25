package com.muyuchat.core.download

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InstalledGgufBundleTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun requiresBothShardsDraftAndBoundProjectionWithMatchingAudit() {
        val base = QWEN4_HEXQ2K_DFLASH2
        val model = base.copy(
            ggufShards = base.ggufShards.map { it.copy(expectedSizeBytes = 1L) },
            dflash2Draft = base.dflash2Draft!!.copy(expectedSizeBytes = 1L),
            ggufShardProjector = base.ggufShardProjector!!.copy(expectedSizeBytes = 1L)
        )
        val parts = model.ggufShards.map { it.fileName to it.sha256!! } + listOf(
            DFlash2DraftSpec.FILE_NAME to model.dflash2Draft!!.sha256,
            model.ggufShardProjector!!.fileName to model.ggufShardProjector.sha256!!
        )
        val files = parts.map { (name, _) -> folder.newFile(name).apply { writeText("x") } }
        val projector = files.last().absolutePath
        val audits = parts.map { (name, hash) ->
            ModelBundleComponentAudit(name, 1, hash, sourceMetadataStatus = ImageEngineIntegrityMetadataStatus.UNKNOWN)
        }
        assertNull(model.installedGgufBytes(files.first(), projector))
        writeAuditManifest(folder.root, audits)
        assertEquals(4L, model.installedGgufBytes(files.first(), projector))
        assertNull(model.installedGgufBytes(files.first(), null))
        for (file in files) {
            assertTrue(file.delete())
            assertNull(model.installedGgufBytes(files.first(), projector))
            file.writeText("x")
        }
        writeAuditManifest(folder.root, audits.map { it.copy(observedSha256 = "0".repeat(64)) })
        assertNull(model.installedGgufBytes(files.first(), projector))
    }
}
