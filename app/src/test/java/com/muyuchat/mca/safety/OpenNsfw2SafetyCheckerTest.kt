package com.muyuchat.mca.safety

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OpenNsfw2SafetyCheckerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `disabled filter returns original bytes untouched without running evaluator`() {
        val modelFile = tempFolder.newFile("open_nsfw2.mnn").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val prefs = ImageSafetyFilterPreferences(
            appContext = null,
            prefsOverride = null,
            defaultModelPathOverride = modelFile.absolutePath
        )
        // Default is disabled.
        var evaluated = false
        val checker = OpenNsfw2SafetyChecker(
            preferences = prefs,
            evaluator = { _, _ ->
                evaluated = true
                """{"ok":true,"sfwScore":0.1,"nsfwScore":0.9}"""
            },
            preprocessor = { IntArray(224 * 224) },
            redactor = { bytes, _ -> bytes }
        )
        val inputBytes = "png-raw".toByteArray()
        val outcome = checker.filterIfEnabled(inputBytes)
        assertFalse(evaluated)
        assertFalse(outcome.checked)
        assertFalse(outcome.flagged)
        assertArrayEquals(inputBytes, outcome.bytes)
    }

    @Test
    fun `preprocessArgb224ForOpenNsfw2 subtracts Caffe BGR mean 104 117 123`() {
        val pixelArgb = (0xFF shl 24) or (200 shl 16) or (150 shl 8) or 50
        val pixels = IntArray(224 * 224) { pixelArgb }
        val tensor = OpenNsfw2SafetyChecker.preprocessArgb224ForOpenNsfw2(pixels)
        assertEquals(224 * 224 * 3, tensor.size)
        // B=50 - 104 = -54, G=150 - 117 = +33, R=200 - 123 = +77
        assertEquals(-54.0f, tensor[0], 1e-4f)
        assertEquals(33.0f, tensor[1], 1e-4f)
        assertEquals(77.0f, tensor[2], 1e-4f)
    }

    @Test
    fun `enabled filter applies redactor above threshold and passes safe images through`() {
        val modelFile = tempFolder.newFile("open_nsfw2.mnn").apply { writeBytes(byteArrayOf(7, 8, 9)) }
        val prefs = ImageSafetyFilterPreferences(
            appContext = null,
            prefsOverride = null,
            defaultModelPathOverride = modelFile.absolutePath
        )
        prefs.setEnabled(true)
        prefs.setThreshold(0.75f)
        prefs.setAction(SafetyFilterAction.BLOCK_PLACEHOLDER)

        var lastAction: SafetyFilterAction? = null
        val checkerHigh = OpenNsfw2SafetyChecker(
            preferences = prefs,
            evaluator = { _, input ->
                assertEquals(224 * 224 * 3, input.size)
                JSONObject()
                    .put("ok", true)
                    .put("available", true)
                    .put("sfwScore", 0.12)
                    .put("nsfwScore", 0.88)
                    .toString()
            },
            preprocessor = { IntArray(224 * 224) },
            redactor = { _, action ->
                lastAction = action
                "REDACTED".toByteArray()
            }
        )
        val flaggedOutcome = checkerHigh.filterIfEnabled("ORIGINAL".toByteArray())
        assertTrue(flaggedOutcome.checked)
        assertTrue(flaggedOutcome.flagged)
        assertEquals(SafetyFilterAction.BLOCK_PLACEHOLDER, lastAction)
        assertEquals("REDACTED", flaggedOutcome.bytes.decodeToString())

        val checkerLow = OpenNsfw2SafetyChecker(
            preferences = prefs,
            evaluator = { _, _ ->
                """{"ok":true,"available":true,"sfwScore":0.85,"nsfwScore":0.15}"""
            },
            preprocessor = { IntArray(224 * 224) },
            redactor = { _, _ -> "SHOULD_NOT_RUN".toByteArray() }
        )
        val safeOutcome = checkerLow.filterIfEnabled("SAFE_IMAGE".toByteArray())
        assertTrue(safeOutcome.checked)
        assertFalse(safeOutcome.flagged)
        assertEquals("SAFE_IMAGE", safeOutcome.bytes.decodeToString())
    }

    @Test
    fun `missing model file when enabled degrades gracefully with diagnostic message`() {
        val prefs = ImageSafetyFilterPreferences(
            appContext = null,
            prefsOverride = null,
            defaultModelPathOverride = File(tempFolder.root, "missing_open_nsfw2.mnn").absolutePath
        )
        prefs.setEnabled(true)
        val checker = OpenNsfw2SafetyChecker(
            preferences = prefs,
            evaluator = { _, _ -> fail("Evaluator must not run when model file is missing"); "" },
            preprocessor = { IntArray(224 * 224) },
            redactor = { b, _ -> b }
        )
        val raw = "ORIGINAL".toByteArray()
        val outcome = checker.filterIfEnabled(raw)
        assertFalse(outcome.checked)
        assertFalse(outcome.flagged)
        assertTrue(outcome.diagnosticMessage?.contains("not installed") == true)
        assertArrayEquals(raw, outcome.bytes)
    }
}
