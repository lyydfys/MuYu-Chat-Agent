package com.muyuchat.mca.dsh

import com.muyuchat.mca.GITHUB_ACCELERATORS
import com.muyuchat.mca.checkGitHubRedirect
import com.muyuchat.mca.isTrustedGitHubDownloadUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class DshReleaseRoutesTest {
    @Test fun untrustedRedirectFailsOnlyTheCurrentOkHttpCall() {
        assertThrows(java.io.IOException::class.java) {
            checkGitHubRedirect("https://untrusted.example.org/redirect")
        }
        dshIndexSources(DshComponentTransfer.OFFICIAL).forEach { checkGitHubRedirect("$it/preview.index") }
    }

    @Test fun officialIndexUsesTrustedUpdateCatalogOnly() {
        val sources = dshIndexSources(DshComponentTransfer.OFFICIAL + "/")
        assertEquals(DshComponentTransfer.OFFICIAL, sources.first())
        assertEquals(GITHUB_ACCELERATORS.size + 1, sources.distinct().size)
        assertTrue(sources.all { isTrustedGitHubDownloadUrl("$it/preview.index") })
    }

    @Test fun privateBaseNeverGoesThroughAnAccelerator() {
        val custom = "https://private.example.org/components"
        assertEquals(listOf(custom), dshIndexSources(custom))
    }

    @Test fun failedGroupRetriesAndChoosesNewestVerifiedRevision() = runBlocking {
        val actual = fetchDshIndex<Long>((1..9).map { it.toString() }, { it }) {
            val revision = it.toLong()
            require(revision == 6L || revision == 8L)
            revision
        }
        assertEquals(8L, actual)
    }

    @Test fun cancelledRequestsDoNotFallBack() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                fetchDshIndex<Long>(List(5) { "cancel" } + "fallback", { it }) {
                    if (it == "cancel") throw CancellationException()
                    1L
                }
            }
        }
    }

    @Test fun noVerifiedIndexPreservesOriginFailure() {
        val failure = assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                fetchDshIndex<Long>(listOf("origin", "mirror"), { it }) {
                    throw IllegalArgumentException(it)
                }
            }
        }
        assertEquals("origin", failure.message)
    }
}
