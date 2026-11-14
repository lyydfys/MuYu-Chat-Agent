package com.muyuchat.feature.settings.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every rule here exists to keep the system installer from being handed something unintended, so the tests lean on the refusals: a bad manifest
 * must be refused with a reason, never downgraded into "no update available" (which would look like success forever).
 */
class McaUpdateRulesTest {

    private val goodJson = """
        {"versionCode": 120, "versionName": "1.2.0", "apkUrl": "https://example.com/mca.apk",
         "sha256": "${"a".repeat(64)}", "sizeBytes": 1048576}
    """.trimIndent()

    @Test
    fun `a well formed manifest parses`() {
        val parsed = McaUpdateRules.parse(goodJson)
        assertTrue(parsed is Either.Parsed)
        val manifest = (parsed as Either.Parsed).manifest
        assertEquals(120L, manifest.versionCode)
        assertEquals("1.2.0", manifest.versionName)
        assertEquals(1048576L, manifest.sizeBytes)
    }

    @Test
    fun `a newer build is offered and an equal or older one is not`() {
        val decision = McaUpdateRules.decide(currentVersionCode = 100, json = goodJson)
        assertTrue(decision is McaUpdateDecision.Available)

        assertTrue(McaUpdateRules.decide(120, goodJson) is McaUpdateDecision.UpToDate)
        assertTrue(McaUpdateRules.decide(130, goodJson) is McaUpdateDecision.UpToDate)
    }

    @Test
    fun `plain http is refused because the archive could be replaced in transit`() {
        val insecure = goodJson.replace("https://", "http://")
        val decision = McaUpdateRules.decide(100, insecure)
        assertTrue(decision is McaUpdateDecision.Refused)
        assertEquals("apkUrl must be https", (decision as McaUpdateDecision.Refused).reason)
    }

    @Test
    fun `a short or missing digest is refused`() {
        for (digest in listOf("", "abc123", "a".repeat(63), "a".repeat(65), "z".repeat(64))) {
            val json = """{"versionCode":120,"versionName":"1.2.0","apkUrl":"https://e.com/a.apk","sha256":"$digest"}"""
            val decision = McaUpdateRules.decide(100, json)
            assertTrue("digest <$digest> must be refused", decision is McaUpdateDecision.Refused)
        }
    }

    @Test
    fun `a non positive versionCode is refused rather than treated as older`() {
        for (code in listOf(0, -5)) {
            val json = """{"versionCode":$code,"versionName":"1.2.0","apkUrl":"https://e.com/a.apk","sha256":"${"a".repeat(64)}"}"""
            val decision = McaUpdateRules.decide(100, json)
            assertTrue(decision is McaUpdateDecision.Refused)
        }
    }

    @Test
    fun `garbage is refused with a reason`() {
        for (value in listOf(null, "", "not json", "[]", "{}")) {
            val decision = McaUpdateRules.decide(100, value)
            assertTrue("<$value> must be refused", decision is McaUpdateDecision.Refused)
        }
    }

    @Test
    fun `an optional size that is not positive is dropped rather than trusted`() {
        val json = """{"versionCode":120,"versionName":"1.2.0","apkUrl":"https://e.com/a.apk","sha256":"${"a".repeat(64)}","sizeBytes":-3}"""
        val parsed = McaUpdateRules.parse(json) as Either.Parsed
        assertEquals(null, parsed.manifest.sizeBytes)
    }

    @Test
    fun `digest comparison is exact and case insensitive`() {
        val digest = "A".repeat(64)
        assertTrue(McaUpdateRules.digestMatches(digest, "a".repeat(64)))
        assertTrue(!McaUpdateRules.digestMatches(digest, "b".repeat(64)))
        assertTrue(!McaUpdateRules.digestMatches("short", "short"))
    }
}
