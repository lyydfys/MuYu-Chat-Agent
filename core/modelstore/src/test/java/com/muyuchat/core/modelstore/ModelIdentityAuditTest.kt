package com.muyuchat.core.modelstore

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelIdentityAuditTest {
    @Test fun reuseOnlyCompletedUnchangedStartupHashes() {
        val file = File.createTempFile("audit", ".gguf")
        try {
            file.writeText("a")
            val model = ModelManifest("id", "a", file.path, source = ModelSource.LOCAL,
                fileName = file.name, sizeBytes = 1, sha256 = "a".repeat(64))
            var calls = 0
            fun audit(startup: Boolean) = ModelIdentityAudit.serialized {
                ModelIdentityAudit.inspect(model, ModelIdentityAudit.snapshot(listOf(model)), startup) {
                    calls++
                    it
                }
            }
            audit(true)
            audit(true)
            assertEquals(1, calls)
            audit(false)
            assertEquals(2, calls)
            file.writeText("ab")
            audit(true)
            assertEquals(3, calls)
        } finally {
            file.delete()
        }
    }
}
