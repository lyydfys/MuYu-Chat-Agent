package com.muyuchat.feature.dsh.workspace.ui

import androidx.compose.ui.unit.dp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Geometry and discipline contract of the DSH console rows.
 *
 * This file pays the debt recorded in [DshConsoleMetrics]'s KDoc: the metrics object claims a
 * relationship between its constants and claims that callers do not scatter their own numbers,
 * and until now nothing asserted either claim.
 *
 * Why constants plus source text instead of a Compose render: this is a plain JVM module test.
 * A real pixel assertion would need an instrumented/device environment (HARD_LOCK §9.3 still
 * requires that separately, and it remains NOT_RUN). What CAN be pinned without a renderer is
 * exactly the part that regresses silently: whether the identity `textStart == inset + iconSlot +
 * iconGap` still holds, whether the hue roster still has six members, and whether somebody
 * reintroduced a raw `dp` literal or a hardcoded colour into the row composables.
 *
 * Not tested on purpose: `DshConsoleTone.toValueTone()`. It is `private` because it is an
 * implementation detail at the projection/visual boundary. Widening a production modifier only to
 * reach it would trade a real encapsulation guarantee for a test, so the mapping stays untested
 * here and is left to the console integration review instead.
 */
class DshConsoleRowsTest {

    // ---------------------------------------------------------------- geometry identities

    @Test
    fun textStartIsTheSumOfInsetIconSlotAndGap() {
        assertEquals(
            "textStart must equal inset + iconSlot + iconGap (every row aligns to it)",
            DshConsoleMetrics.inset + DshConsoleMetrics.iconSlot + DshConsoleMetrics.iconGap,
            DshConsoleMetrics.textStart
        )
    }

    @Test
    fun textStartIsSixtyDp() {
        // A deliberate literal: DshConsoleMetrics derives textStart, so this pins the derived
        // value itself. Changing any input must fail this test loudly.
        assertEquals(60.dp, DshConsoleMetrics.textStart)
    }

    @Test
    fun rowSeparatorStartsUnderTheTextColumn() {
        // The console's rows carry no leading icon, so the text column starts at the card's content edge. The
        // divider therefore aligns with [inset]; aligning it to [textStart] would step it 44dp in for no reason,
        // which is what made every section look like it had an accidental indent.
        assertEquals(
            "a divider must start at the text column, which is the card's content edge here",
            DshConsoleMetrics.inset,
            DshConsoleMetrics.rowSeparatorInset
        )
    }

    @Test
    fun groupMarginMatchesTheExistingPageGutter() {
        // The whole "compatible with the console's 16dp gutter" claim in the metrics KDoc rests
        // on this equality; a page stacking groups must not add a second horizontal inset.
        assertEquals(DshConsoleMetrics.pageGutter, DshConsoleMetrics.groupHorizontal)
        assertEquals(16.dp, DshConsoleMetrics.pageGutter)
        assertEquals(16.dp, DshConsoleMetrics.inset)
    }

    @Test
    fun rowHeightsAreFiftyTwoAndSixtyFourWithTheSubtitleVariantTaller() {
        assertEquals(52.dp, DshConsoleMetrics.rowHeight)
        assertEquals(64.dp, DshConsoleMetrics.rowHeightTwoLine)
        assertTrue(
            "the two-line row must be taller than the single-line row",
            DshConsoleMetrics.rowHeightTwoLine > DshConsoleMetrics.rowHeight
        )
    }

    @Test
    fun groupRhythmIsTwentyFourWithEightBetweenHeaderAndRows() {
        assertEquals(24.dp, DshConsoleMetrics.groupSpacing)
        assertEquals(8.dp, DshConsoleMetrics.groupHeaderSpacing)
        assertEquals(24.dp, DshConsoleMetrics.sectionHeaderTop)
        assertTrue(
            "group spacing must exceed the in-group rhythm",
            DshConsoleMetrics.groupSpacing > DshConsoleMetrics.groupHeaderSpacing
        )
    }

    @Test
    fun glyphsFitInsideTheirSlot() {
        assertTrue(DshConsoleMetrics.iconGlyph < DshConsoleMetrics.iconSlot)
        assertTrue(DshConsoleMetrics.lineGlyph < DshConsoleMetrics.iconSlot)
        assertTrue(DshConsoleMetrics.iconGap > 0.dp)
    }

    @Test
    fun everyMetricIsStrictlyPositive() {
        // An explicit list, so a newly added zero/negative constant has to be added here too.
        val metrics = mapOf(
            "inset" to DshConsoleMetrics.inset,
            "iconSlot" to DshConsoleMetrics.iconSlot,
            "iconGlyph" to DshConsoleMetrics.iconGlyph,
            "lineGlyph" to DshConsoleMetrics.lineGlyph,
            "iconGap" to DshConsoleMetrics.iconGap,
            "textStart" to DshConsoleMetrics.textStart,
            "rowHeight" to DshConsoleMetrics.rowHeight,
            "rowHeightTwoLine" to DshConsoleMetrics.rowHeightTwoLine,
            "rowVertical" to DshConsoleMetrics.rowVertical,
            "pageGutter" to DshConsoleMetrics.pageGutter,
            "groupHorizontal" to DshConsoleMetrics.groupHorizontal,
            "groupSpacing" to DshConsoleMetrics.groupSpacing,
            "groupVertical" to DshConsoleMetrics.groupVertical,
            "groupBorderWidth" to DshConsoleMetrics.groupBorderWidth,
            "sectionHeaderTop" to DshConsoleMetrics.sectionHeaderTop,
            "groupHeaderSpacing" to DshConsoleMetrics.groupHeaderSpacing,
            "rowSeparatorInset" to DshConsoleMetrics.rowSeparatorInset,
            "separatorWidth" to DshConsoleMetrics.separatorWidth,
            "chipHorizontal" to DshConsoleMetrics.chipHorizontal,
            "chipVertical" to DshConsoleMetrics.chipVertical
        )
        metrics.forEach { (name, value) ->
            assertTrue("$name must be positive but was $value", value.value > 0f)
        }
    }

    // ---------------------------------------------------------------- enum rosters

    @Test
    fun groupHueRosterHasExactlyTheSixDocumentedMembers() {
        // Six groups, one hue each. The cardinality matters because the console rotates hues by
        // section index; dropping a member would silently change every existing group's colour.
        assertEquals(6, DshConsoleGroupHue.entries.size)
        assertEquals(
            setOf("AI", "ABILITIES", "APPEARANCE", "GENERAL", "HOSTS", "HELP"),
            DshConsoleGroupHue.entries.map { it.name }.toSet()
        )
    }

    @Test
    fun valueToneRosterHasExactlyTheFiveDocumentedMembers() {
        assertEquals(5, DshConsoleValueTone.entries.size)
        assertEquals(
            setOf("NEUTRAL", "GOOD", "WARN", "BAD", "INFO"),
            DshConsoleValueTone.entries.map { it.name }.toSet()
        )
    }

    // ---------------------------------------------------------------- source discipline

    @Test
    fun rowsCarryNoHardcodedColourAndNoRawGeometry() {
        val source = readSource("feature/dsh-workspace/src/main/java/com/muyuchat/feature/dsh/" +
            "workspace/ui/DshConsoleRows.kt") ?: return
        assertFalse(
            "a hardcoded colour bypasses McaTheme; use MaterialTheme.colorScheme",
            source.contains("Color(0x")
        )
        assertFalse(
            "geometry must come from DshConsoleMetrics, not raw dp literals",
            Regex("""\d+\.dp\b""").containsMatchIn(source)
        )
        assertFalse(
            "typography must come from MaterialTheme.typography, not raw sp literals",
            Regex("""\d+\.sp\b""").containsMatchIn(source)
        )
        assertTrue(
            "the rows must read colours from the theme",
            source.contains("MaterialTheme.colorScheme")
        )
        assertTrue(
            "the rows must read geometry from the metrics contract",
            source.contains("DshConsoleMetrics")
        )
    }

    @Test
    fun consoleScreenBindsTheSharedRowsAndTheMetricsContract() {
        val source = readSource("feature/dsh-workspace/src/main/java/com/muyuchat/feature/dsh/" +
            "workspace/ui/DshConsoleScreen.kt") ?: return
        listOf(
            "DshConsoleGroup",
            "DshConsoleTile",
            "DshConsoleRowSeparator",
            "DshConsoleMetrics.pageGutter",
            "DshConsoleMetrics.groupSpacing",
            "DshConsoleMetrics.sectionHeaderTop"
        ).forEach { symbol ->
            assertTrue("the console must use $symbol", source.contains(symbol))
        }
    }

    @Test
    fun consoleScreenNoLongerCarriesTheOldScatteredPadding() {
        val source = readSource("feature/dsh-workspace/src/main/java/com/muyuchat/feature/dsh/" +
            "workspace/ui/DshConsoleScreen.kt") ?: return
        // These were the pre-integration literals. Their return would mean the page gutter and the
        // group rhythm drift apart again, which is the exact defect this contract prevents.
        assertFalse(
            "the old 20dp section gap must not come back",
            source.contains("Arrangement.spacedBy(20")
        )
        assertFalse(
            "the old vertical 12dp page padding must not come back",
            source.contains("vertical = 12.dp")
        )
    }

    @Test
    fun aLongValueCannotSqueezeTheTitleColumn() {
        val source = readSource("feature/dsh-workspace/src/main/java/com/muyuchat/feature/dsh/" +
            "workspace/ui/DshConsoleRows.kt") ?: return
        // Measured defect (device 2026-11-11): an unbounded value Text took its intrinsic width and
        // left the title column ~1 character wide, so "Android 系统" rendered vertically as
        // "A n d r o". The bound plus a single line is the fix, and both must stay.
        assertTrue(
            "the value must be width-bounded so it cannot win the whole row",
            source.contains("VALUE_WIDTH_WEIGHT")
        )
        assertTrue(
            "the value must be a weighted, non-filling child",
            Regex("""Modifier\.weight\(VALUE_WIDTH_WEIGHT, fill = false\)""")
                .containsMatchIn(source)
        )
        assertTrue(
            "the value must stay on one line",
            source.contains("maxLines = 1")
        )
        assertTrue(
            "a truncated value must ellipsise, not clip",
            source.contains("TextOverflow.Ellipsis")
        )
        val weight = Regex("""private const val VALUE_WIDTH_WEIGHT = ([0-9.]+)f""")
            .find(source)?.groupValues?.get(1)?.toFloatOrNull()
        assertTrue("VALUE_WIDTH_WEIGHT must be declared", weight != null)
        assertTrue(
            "a value weight above 0.6 would let a value dominate a short title",
            weight!! > 0f && weight <= 0.6f
        )
    }

    @Test
    fun metricsFileKeepsColourOutOfTheGeometryContract() {
        val source = readSource("feature/dsh-workspace/src/main/java/com/muyuchat/feature/dsh/" +
            "workspace/ui/DshConsoleMetrics.kt") ?: return
        // The metrics KDoc promises this file is geometry only; colour must not creep in.
        assertFalse("geometry only: no colour literal", source.contains("Color(0x"))
        assertFalse("geometry only: no Color import", Regex("""import [^\n]*Color""").containsMatchIn(source))
    }

    /**
     * Reads a repository-relative source file, or marks the calling test skipped.
     *
     * A missing file must never read as a pass: the whole point of these assertions is to notice
     * when the layout of the module changes underneath them.
     */
    private fun readSource(relativePath: String): String? {
        val root = sequenceOf(
            File(System.getProperty("user.dir")),
            File(System.getProperty("user.dir")).parentFile,
            File(System.getProperty("user.dir")).parentFile?.parentFile
        ).filterNotNull().firstOrNull { candidate ->
            File(candidate, relativePath).isFile
        }
        val file = root?.let { File(it, relativePath) }
        assumeTrue(
            "source not found relative to the working directory: $relativePath",
            file != null && file.isFile
        )
        return file?.readText(Charsets.UTF_8)
    }
}
