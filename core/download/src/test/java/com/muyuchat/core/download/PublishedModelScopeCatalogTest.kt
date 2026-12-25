package com.muyuchat.core.download

import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class PublishedModelScopeCatalogTest {
    @Test fun everyPublishedRecommendationResolvesWithoutContactingExternalRepositories() {
        val client = ModelScopeClient(OkHttpClient.Builder().addInterceptor {
            error("Unexpected remote lookup: ${it.request().url.host}")
        }.build())
        val models = client.userFacingRecommendedModels().associateBy { it.id }
        val ids = PublishedModelScopeCatalog.modelIds
        assertTrue("Previously published recommendations should remain available", ids.size >= 73)
        assertTrue(ids.containsAll(listOf("qwen4_35b_a3b_hexq2k_dflash2", "qwen4_35b_a3b_ud_iq1_s")))
        for (id in ids) {
            val model = models.getValue(id)
            val files = client.listRecommendedFiles(model)
            assertTrue(id, files.isNotEmpty())
            assertTrue(id, client.recommendedFile(model) in files)
            assertEquals(id, files.size, files.map { it.relativePath }.distinct().size)
            for (file in files) {
                assertTrue(id, file.downloadUrl.startsWith("https://modelscope.cn/models/lyydfys/"))
                assertTrue(id, (file.sizeBytes ?: 0) > 0)
                assertNotNull(id, normalizedRemoteSha256OrNull(file.sha256))
            }
        }
    }
}
