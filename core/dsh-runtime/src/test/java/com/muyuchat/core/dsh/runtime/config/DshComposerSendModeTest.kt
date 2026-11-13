package com.muyuchat.core.dsh.runtime.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Contract tests for [DshComposerSendModes].
 *
 * Why these exist: the projection is the one place where MCA claims something about official DSH
 * behaviour, so the honest boundary must be pinned by tests rather than prose. The two facts a
 * regression could quietly erase are (a) `busyEnter` has exactly two official values, so no
 * "interrupt" token may ever appear in the projected set, and (b) [DshSendIntent.INTERRUPT] is
 * *not* expressible by the official, so it must project to a null official value plus the managed
 * flag instead of borrowing "steer" or "queue".
 *
 * Scope note (MCA_PROJECT_HARD_LOCK 12.4): this is a JVM test of a pure projection and of the exact
 * `settings.yaml` fragment bytes. It does not start the official Node kernel, so it is evidence
 * about the configuration shape we emit, not proof that the official plugin accepts a given document
 * at runtime. That last step is device verification.
 */
class DshComposerSendModeTest {

    @Test
    fun interjectProjectsToTheOfficialSteerValue() {
        val projection = DshComposerSendModes.project(DshSendIntent.INTERJECT)
        assertOfficialToken(projection.officialValue, "steer")
        assertFalse(
            "steer is directly expressible, so MCA adds no managed behaviour for it",
            projection.requiresManagedInterrupt
        )
        assertTrue("the projection must explain itself", projection.reason.isNotBlank())
    }

    @Test
    fun queueProjectsToTheOfficialQueueValue() {
        val projection = DshComposerSendModes.project(DshSendIntent.QUEUE)
        assertOfficialToken(projection.officialValue, "queue")
        assertFalse(
            "queue is directly expressible, so MCA adds no managed behaviour for it",
            projection.requiresManagedInterrupt
        )
        assertTrue("the projection must explain itself", projection.reason.isNotBlank())
    }

    @Test
    fun interruptHasNoOfficialValueAndRequiresAManagedInterrupt() {
        val projection = DshComposerSendModes.project(DshSendIntent.INTERRUPT)
        assertNull(
            "the official has no interrupt token, so none may be borrowed",
            projection.officialValue
        )
        assertTrue(
            "MCA owes the interrupt action itself until a composer plugin provides it",
            projection.requiresManagedInterrupt
        )
        assertTrue("the capability gap must be explained, not hidden", projection.reason.isNotBlank())
        assertTrue(
            "the reason must name the plugin that still owes the behaviour",
            projection.reason.contains("plugin")
        )
    }

    @Test
    fun officialValueSetIsExactlyQueueAndSteer() {
        assertEquals(
            "the accepted values and their order are the official contract",
            listOf("queue", "steer"),
            DshComposerSendModes.OFFICIAL_BUSY_ENTER_VALUES
        )
        assertEquals(2, DshComposerSendModes.OFFICIAL_BUSY_ENTER_VALUES.size)
    }

    @Test
    fun officialValueSetNeverCarriesAnInterruptToken() {
        assertFalse(
            "an interrupt token would be an MCA invention, not an official value",
            DshComposerSendModes.OFFICIAL_BUSY_ENTER_VALUES.any {
                it.contains("interrupt", ignoreCase = true)
            }
        )
    }

    @Test
    fun defaultOfficialValueIsTheOfficialQueueDefaultAndMcaOwnsNoDefault() {
        assertEquals(
            "the shipped plugin default; MCA writes settings only when it has a real reason to",
            "queue",
            DshComposerSendModes.DEFAULT_OFFICIAL_VALUE
        )
        assertTrue(
            "the default must itself be an accepted value",
            DshComposerSendModes.OFFICIAL_BUSY_ENTER_VALUES.contains(
                DshComposerSendModes.DEFAULT_OFFICIAL_VALUE
            )
        )
        assertEquals(
            "an absent setting resolves to the official default, so MCA authors no default of its own",
            DshComposerSendModes.fromOfficial(null),
            DshComposerSendModes.fromOfficial(DshComposerSendModes.DEFAULT_OFFICIAL_VALUE)
        )
    }

    @Test
    fun unknownSettingsValuesFallBackToQueueInsteadOfGuessingInterject() {
        val unknowns = listOf(null, "", "interrupt", "STEER", "Steer", "steer ", " queue", "steer!")
        for (value in unknowns) {
            assertEquals(
                "unknown value \"$value\" must fall back to the official default, never to interject",
                DshSendIntent.QUEUE,
                DshComposerSendModes.fromOfficial(value)
            )
        }
    }

    @Test
    fun knownSettingsValuesMapToTheirIntent() {
        assertEquals(
            DshSendIntent.INTERJECT,
            DshComposerSendModes.fromOfficial("steer")
        )
        assertEquals(
            DshSendIntent.QUEUE,
            DshComposerSendModes.fromOfficial("queue")
        )
    }

    @Test
    fun everyExpressibleIntentRoundTripsThroughTheOfficialSurface() {
        val expressible = listOf(DshSendIntent.INTERJECT, DshSendIntent.QUEUE)
        for (intent in expressible) {
            val projection = DshComposerSendModes.project(intent)
            assertNotNull("$intent is expressible, so it needs an official token", projection.officialValue)
            assertEquals(
                "the token must map back to the intent it was projected from",
                intent,
                DshComposerSendModes.fromOfficial(projection.officialValue)
            )
        }
    }

    @Test
    fun settingsEntryRendersTheUiConversationSettingsFragment() {
        // Byte-for-byte what `dshhome/settings.yaml` carries: namespace key, then a plain scalar
        // indented by exactly two spaces. No quotes, because the template has none.
        assertEquals(
            "settings.yaml shape: the namespace key plus one two-space-indented field line",
            "ui-conversation:\n  busyEnter: steer\n",
            DshComposerSendModes.settingsEntry("steer")
        )
        val fragment = DshComposerSendModes.settingsEntry("queue")
        assertTrue(
            "the namespace key must be the settings namespace",
            fragment.contains(DshComposerSendModes.SETTINGS_NAMESPACE + ":")
        )
        assertTrue("the field line must carry the requested token", fragment.contains("busyEnter: queue"))
        assertFalse(
            "busyEnter is a user setting, so no patch row may be emitted for it",
            fragment.contains("- id:")
        )
        assertFalse(
            "a config block belongs to the overlay document, not to the settings document",
            fragment.contains("config:")
        )
    }

    @Test
    fun settingsEntryIsByteIdenticalToTheOfficialSettingsTemplate() {
        // The payload's `dshhome/settings.yaml` carries exactly these two lines under its
        // `ui-conversation:` key. Pinned as a literal rather than rebuilt from constants, because the
        // claim under test is byte identity with the shipped document, including the two-space indent.
        val templateFragment = "ui-conversation:\n  busyEnter: steer\n"
        assertEquals(
            "the rendered fragment must match the official template byte-for-byte",
            templateFragment,
            DshComposerSendModes.settingsEntry("steer")
        )
        // Stated separately so a future edit that "prettifies" the indent fails on the indent alone.
        assertEquals(
            "the field line is indented by exactly two spaces, like the template",
            "  busyEnter: steer",
            templateFragment.lines()[1]
        )
        assertFalse(
            "a quoted scalar would parse equal but no longer be byte-identical",
            templateFragment.contains('\'')
        )
    }

    @Test
    fun settingsEntryRejectsAnythingOutsideTheOfficialValueSet() {
        val rejected = listOf<String?>(
            null,
            "",
            "interrupt",
            "interrupt-and-send",
            "STEER",
            "queue "
        )
        for (value in rejected) assertRejects(value)
        for (value in DshComposerSendModes.OFFICIAL_BUSY_ENTER_VALUES) {
            assertTrue(
                "every official value must render",
                DshComposerSendModes.settingsEntry(value).isNotBlank()
            )
        }
    }

    @Test
    fun settingsEntryFragmentCarriesNoOverlayStructureAndStaysAscii() {
        val fragment = DshComposerSendModes.settingsEntry("queue")
        val lines = fragment.lines().filter { it.isNotEmpty() }
        assertEquals("exactly the namespace line and the field line", 2, lines.size)
        assertEquals(DshComposerSendModes.SETTINGS_NAMESPACE + ":", lines[0])
        assertEquals("  " + DshComposerSendModes.SETTINGS_FIELD + ": queue", lines[1])
        assertFalse("a tab would change the YAML structure", fragment.contains('\t'))
        // A plain scalar: quoting would parse equal but differ in bytes from the official template.
        assertFalse("the token must not be quoted", fragment.contains('\''))
        for (char in fragment) {
            assertTrue(
                "only printable ASCII and line feeds may reach the settings document: ${char.code}",
                char.code == 0x0A || char.code in 0x20..0x7E
            )
        }
    }

    /**
     * A projected token must be an officially accepted value, never just a plausible-looking string.
     *
     * `any { it == value }` is used instead of `contains` because [value] is nullable by contract.
     */
    private fun assertOfficialToken(value: String?, expected: String) {
        assertEquals("the official token", expected, value)
        assertTrue(
            "only an officially accepted value may be projected",
            DshComposerSendModes.OFFICIAL_BUSY_ENTER_VALUES.any { it == value }
        )
    }

    /**
     * Asserts a fail-closed rejection: a non-official value must never become settings bytes, and the
     * failure must name the field it protects so the caller can tell which setting was refused.
     */
    private fun assertRejects(value: String?) {
        try {
            DshComposerSendModes.settingsEntry(value)
            fail("settingsEntry must reject \"$value\" instead of writing a non-official value")
        } catch (expected: IllegalArgumentException) {
            assertTrue(
                "the rejection must name the setting it protects: ${expected.message}",
                expected.message?.contains(DshComposerSendModes.SETTINGS_FIELD) == true
            )
        }
    }
    @Test
    fun theSettingsFragmentIsDocumentedAsLegacyNotAsALiveWritePath() {
        // Measured 2026-11-11: @deepseek-ai/dsh-settings renames settings.yaml to
        // settings.yaml.imported on first boot and thereafter writes through the composition
        // form, so a settings.yaml written later reaches nothing. The device home holds only the
        // .imported file. Keep that fact next to the API so nobody wires settingsEntry() up as a
        // live write and believes it took effect.
        val source = java.io.File(
            "src/main/java/com/muyuchat/core/dsh/runtime/config/DshComposerSendMode.kt"
        )
        org.junit.Assume.assumeTrue("source not found", source.isFile)
        val text = source.readText(Charsets.UTF_8)
        org.junit.Assert.assertTrue(
            "the KDoc must say the durable write is not a settings.yaml file",
            text.contains("the durable write is NOT a `settings.yaml` file")
        )
        org.junit.Assert.assertTrue(
            "the KDoc must record that settingsEntry is a fixture, not a live write path",
            text.contains("not a live write path")
        )
        org.junit.Assert.assertTrue(
            "the KDoc must record that the official UI already ships the two-state control",
            text.contains("官方 UI 已经") || text.contains("the official UI already ships")
        )
        org.junit.Assert.assertTrue(
            "the accepted value set must still be exactly queue/steer",
            DshComposerSendModes.OFFICIAL_BUSY_ENTER_VALUES == listOf("queue", "steer")
        )
    }

}
