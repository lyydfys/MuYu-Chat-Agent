package com.muyuchat.core.dsh.a11y.policy

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for the G01 additive node fields, privacy redaction, caps, role normalization,
 * and wire serialization.
 */
class A11yG01FieldsTest {

    @Test
    fun legacyConstructorsKeepResourceIdNullAndNeverFakeFromClassName() {
        val legacyDraft = A11yNodeDraft(
            0,
            "Bluetooth",
            "",
            "android.widget.TextView",
            A11yRect(0, 0, 200, 60),
            false,
            false,
            false,
            false,
            false,
            false
        )
        assertNull(legacyDraft.resourceId)
        assertEquals(-1, legacyDraft.parentIndex)
        assertEquals(0, legacyDraft.displayId)
        assertNull(legacyDraft.visible)
        assertNull(legacyDraft.enabled)
        assertNull(legacyDraft.checkable)
        assertNull(legacyDraft.stateDescription)
        assertNull(legacyDraft.role)
        assertTrue(legacyDraft.actions.isEmpty())
        assertNull(legacyDraft.rangeMin)
        assertNull(legacyDraft.rangeMax)
        assertNull(legacyDraft.rangeCurrent)

        val snapshot = A11yTreePolicy.buildSnapshot(2L, "com.android.settings", 5, listOf(legacyDraft), false)
        val node = snapshot.nodes.single()
        assertNull(node.resourceId)
        assertEquals(-1, node.parentIndex)
        assertEquals(0, node.displayId)
        assertNull(node.checkable)

        val wireNode = JSONObject(A11yWire.encode(A11yOutcome.Dump(snapshot)))
            .getJSONArray("nodes")
            .getJSONObject(0)
        assertEquals("android.widget.TextView", wireNode.getString("cls"))
        assertFalse(wireNode.has("resourceId"))
        assertFalse(wireNode.has("parentIndex"))
        assertFalse(wireNode.has("displayId"))
        assertFalse(wireNode.has("visible"))
        assertFalse(wireNode.has("enabled"))
        assertFalse(wireNode.has("checkable"))
        assertFalse(wireNode.has("stateDescription"))
        assertFalse(wireNode.has("role"))
        assertFalse(wireNode.has("actions"))
        assertFalse(wireNode.has("rangeMin"))
        assertFalse(wireNode.has("rangeMax"))
        assertFalse(wireNode.has("rangeCurrent"))

        val legacyNode = A11yNode(
            0, 0, "Label", "", "android.widget.Button", A11yRect(0, 0, 100, 40),
            true, false, false, false, false, false, false, A11yNodeRef(2L, 0)
        )
        assertNull(legacyNode.resourceId)
    }

    @Test
    fun checkableNullFalseAndTrueArePreservedDistinctlyWithCheckedFalse() {
        val snapshot = A11yTreePolicy.buildSnapshot(
            generation = 3L,
            packageName = "com.android.settings",
            windowId = 1,
            drafts = listOf(
                A11yNodeDraft(
                    depth = 0, text = "Unknown", desc = "", cls = "android.widget.TextView",
                    rect = A11yRect(0, 0, 100, 40), clickable = false, input = false,
                    checked = false, selected = false, scrollable = false, password = false,
                    checkable = null
                ),
                A11yNodeDraft(
                    depth = 0, text = "NonToggle", desc = "", cls = "android.widget.Button",
                    rect = A11yRect(0, 50, 100, 40), clickable = true, input = false,
                    checked = false, selected = false, scrollable = false, password = false,
                    checkable = false
                ),
                A11yNodeDraft(
                    depth = 0, text = "Bluetooth", desc = "", cls = "android.widget.Switch",
                    rect = A11yRect(0, 100, 100, 40), clickable = true, input = false,
                    checked = false, selected = false, scrollable = false, password = false,
                    checkable = true
                )
            ),
            walkTruncated = false
        )

        assertNull(snapshot.nodes[0].checkable)
        assertFalse(snapshot.nodes[0].checked)
        assertEquals(false, snapshot.nodes[1].checkable)
        assertFalse(snapshot.nodes[1].checked)
        assertEquals(true, snapshot.nodes[2].checkable)
        assertFalse(snapshot.nodes[2].checked)

        val wireNodes = JSONObject(A11yWire.encode(A11yOutcome.Dump(snapshot))).getJSONArray("nodes")
        assertFalse(wireNodes.getJSONObject(0).has("checkable"))
        assertFalse(wireNodes.getJSONObject(0).getBoolean("checked"))
        assertTrue(wireNodes.getJSONObject(1).has("checkable"))
        assertFalse(wireNodes.getJSONObject(1).getBoolean("checkable"))
        assertTrue(wireNodes.getJSONObject(2).getBoolean("checkable"))
        assertFalse(wireNodes.getJSONObject(2).getBoolean("checked"))
    }

    @Test
    fun rangeInfoAndMetadataRoundTripThroughWireAndDropNonFiniteValues() {
        val snapshot = A11yTreePolicy.buildSnapshot(
            generation = 5L,
            packageName = "com.android.systemui",
            windowId = 9,
            drafts = listOf(
                A11yNodeDraft(
                    depth = 1,
                    text = "",
                    desc = "Media volume",
                    cls = "android.widget.SeekBar",
                    rect = A11yRect(10, 20, 400, 60),
                    clickable = false,
                    input = false,
                    checked = false,
                    selected = false,
                    scrollable = false,
                    password = false,
                    resourceId = "com.android.systemui:id/slider",
                    parentIndex = -1,
                    displayId = 2,
                    visible = true,
                    enabled = true,
                    checkable = false,
                    stateDescription = "7 of 15",
                    role = "slider",
                    actions = listOf("set_progress", "focus", "set_progress"),
                    rangeMin = 0f,
                    rangeMax = 15f,
                    rangeCurrent = 7f
                ),
                A11yNodeDraft(
                    depth = 2,
                    text = "Corrupt range",
                    desc = "",
                    cls = "android.widget.SeekBar",
                    rect = A11yRect(10, 100, 400, 60),
                    clickable = false,
                    input = false,
                    checked = false,
                    selected = false,
                    scrollable = false,
                    password = false,
                    rangeMin = Float.NaN,
                    rangeMax = Float.POSITIVE_INFINITY,
                    rangeCurrent = Float.NEGATIVE_INFINITY
                )
            ),
            walkTruncated = false
        )

        val wireNodes = JSONObject(A11yWire.encode(A11yOutcome.Dump(snapshot))).getJSONArray("nodes")
        val slider = wireNodes.getJSONObject(0)
        assertEquals("com.android.systemui:id/slider", slider.getString("resourceId"))
        assertEquals(2, slider.getInt("displayId"))
        assertTrue(slider.getBoolean("visible"))
        assertTrue(slider.getBoolean("enabled"))
        assertFalse(slider.getBoolean("checkable"))
        assertEquals("7 of 15", slider.getString("stateDescription"))
        assertEquals("slider", slider.getString("role"))
        assertEquals(listOf("set_progress", "focus"), slider.getJSONArray("actions").let { arr ->
            (0 until arr.length()).map { arr.getString(it) }
        })
        assertEquals(0.0, slider.getDouble("rangeMin"), 0.0001)
        assertEquals(15.0, slider.getDouble("rangeMax"), 0.0001)
        assertEquals(7.0, slider.getDouble("rangeCurrent"), 0.0001)

        val corrupt = wireNodes.getJSONObject(1)
        assertFalse(corrupt.has("rangeMin"))
        assertFalse(corrupt.has("rangeMax"))
        assertFalse(corrupt.has("rangeCurrent"))
    }

    @Test
    fun passwordFieldsRedactTextDescStateDescriptionAndRangeCurrentButKeepSanitizedResourceId() {
        val longId = "com.example:id/pw_\n" + "x".repeat(200)
        val snapshot = A11yTreePolicy.buildSnapshot(
            generation = 6L,
            packageName = "com.example.auth",
            windowId = 4,
            drafts = listOf(
                A11yNodeDraft(
                    depth = 0,
                    text = "s3cr3t",
                    desc = "PIN box",
                    cls = "android.widget.EditText",
                    rect = A11yRect(0, 0, 300, 80),
                    clickable = true,
                    input = true,
                    checked = false,
                    selected = false,
                    scrollable = false,
                    password = true,
                    resourceId = longId,
                    stateDescription = "4 digits entered",
                    role = "edit",
                    rangeMin = 0f,
                    rangeMax = 10f,
                    rangeCurrent = 4f
                )
            ),
            walkTruncated = false
        )

        val node = snapshot.nodes.single()
        assertEquals("", node.text)
        assertEquals("", node.desc)
        assertNull(node.stateDescription)
        assertNull(node.rangeCurrent)
        assertEquals(0f, node.rangeMin)
        assertEquals(10f, node.rangeMax)
        assertTrue(node.redacted)
        assertEquals(128, node.resourceId?.length)
        assertFalse(node.resourceId.orEmpty().contains('\n'))
        assertEquals(1, snapshot.redactedCount)

        val encoded = A11yWire.encode(A11yOutcome.Dump(snapshot))
        assertFalse(encoded.contains("s3cr3t"))
        assertFalse(encoded.contains("PIN box"))
        assertFalse(encoded.contains("4 digits entered"))
        val wireNode = JSONObject(encoded).getJSONArray("nodes").getJSONObject(0)
        assertFalse(wireNode.has("stateDescription"))
        assertFalse(wireNode.has("rangeCurrent"))
        assertEquals(0.0, wireNode.getDouble("rangeMin"), 0.0001)
        assertEquals(10.0, wireNode.getDouble("rangeMax"), 0.0001)
        assertEquals(128, wireNode.getString("resourceId").length)

        // Defense in depth: even a directly constructed redacted A11yNode omits sensitive fields.
        val directRedacted = A11yNode(
            index = 0, depth = 0, text = "", desc = "", cls = "android.widget.EditText",
            rect = A11yRect(0, 0, 100, 40), clickable = false, input = true, checked = false,
            selected = false, scrollable = false, password = false, redacted = true,
            ref = A11yNodeRef(6L, 0), stateDescription = "leaked-state", rangeCurrent = 9f
        )
        val directWire = A11yWire.encode(
            A11yOutcome.Dump(A11yTreeSnapshot(6L, "com.example", 4, listOf(directRedacted), false, false, 1))
        )
        assertFalse(directWire.contains("leaked-state"))
        assertFalse(JSONObject(directWire).getJSONArray("nodes").getJSONObject(0).has("rangeCurrent"))
    }

    @Test
    fun parentIndexIsPreservedForEmittedAncestorAndSanitizedWhenDangling() {
        val snapshot = A11yTreePolicy.buildSnapshot(
            generation = 8L,
            packageName = "com.example.list",
            windowId = 3,
            drafts = listOf(
                A11yNodeDraft(
                    depth = 0, text = "Row", desc = "", cls = "android.widget.LinearLayout",
                    rect = A11yRect(0, 0, 500, 100), clickable = true, input = false,
                    checked = false, selected = false, scrollable = false, password = false,
                    parentIndex = 0 // self-reference must normalize to -1
                ),
                A11yNodeDraft(
                    depth = 1, text = "Bluetooth", desc = "", cls = "android.widget.TextView",
                    rect = A11yRect(10, 10, 200, 40), clickable = false, input = false,
                    checked = false, selected = false, scrollable = false, password = false,
                    parentIndex = 0
                ),
                A11yNodeDraft(
                    depth = 1, text = "Dangling", desc = "", cls = "android.widget.TextView",
                    rect = A11yRect(10, 60, 200, 40), clickable = false, input = false,
                    checked = false, selected = false, scrollable = false, password = false,
                    parentIndex = 99
                )
            ),
            walkTruncated = false
        )

        assertEquals(-1, snapshot.nodes[0].parentIndex)
        assertEquals(0, snapshot.nodes[1].parentIndex)
        assertEquals(-1, snapshot.nodes[2].parentIndex)

        val wireNodes = JSONObject(A11yWire.encode(A11yOutcome.Dump(snapshot))).getJSONArray("nodes")
        assertFalse(wireNodes.getJSONObject(0).has("parentIndex"))
        assertEquals(0, wireNodes.getJSONObject(1).getInt("parentIndex"))
        assertFalse(wireNodes.getJSONObject(2).has("parentIndex"))
    }

    @Test
    fun capsAndRoleNormalizationStayBoundedAndHonest() {
        val actions = (1..20).map { " ACTION_$it " }
        val snapshot = A11yTreePolicy.buildSnapshot(
            generation = 9L,
            packageName = "com.example",
            windowId = 1,
            drafts = listOf(
                A11yNodeDraft(
                    depth = 0, text = "Node", desc = "", cls = "android.widget.View",
                    rect = A11yRect(0, 0, 100, 40), clickable = false, input = false,
                    checked = false, selected = false, scrollable = false, password = false,
                    resourceId = "   \n\t  ",
                    displayId = -3,
                    stateDescription = "s".repeat(220),
                    role = "R".repeat(50),
                    actions = actions
                )
            ),
            walkTruncated = false
        )
        val node = snapshot.nodes.single()
        assertNull(node.resourceId)
        assertEquals(0, node.displayId)
        assertEquals(160, node.stateDescription?.length)
        assertEquals(32, node.role?.length)
        assertEquals(12, node.actions.size)
        assertEquals("action_1", node.actions.first())
        assertEquals("action_12", node.actions.last())

        assertEquals("switch", A11yTreePolicy.normalizeRole("androidx.appcompat.widget.SwitchCompat"))
        assertEquals("switch", A11yTreePolicy.normalizeRole("android.widget.ToggleButton"))
        assertEquals("checkbox", A11yTreePolicy.normalizeRole("android.widget.CheckBox"))
        assertEquals("radio", A11yTreePolicy.normalizeRole("android.widget.RadioButton"))
        assertEquals("slider", A11yTreePolicy.normalizeRole("android.widget.SeekBar"))
        assertEquals("progress", A11yTreePolicy.normalizeRole("android.widget.ProgressBar"))
        assertEquals("button", A11yTreePolicy.normalizeRole("android.widget.ImageButton"))
        assertEquals("edit", A11yTreePolicy.normalizeRole("android.widget.EditText"))
        assertEquals("edit", A11yTreePolicy.normalizeRole("android.view.View", input = true))
        assertEquals("list", A11yTreePolicy.normalizeRole("androidx.recyclerview.widget.RecyclerView"))
        assertEquals("scroll", A11yTreePolicy.normalizeRole("androidx.core.widget.NestedScrollView"))
        assertEquals("text", A11yTreePolicy.normalizeRole("android.widget.TextView"))
        assertNull(A11yTreePolicy.normalizeRole("android.widget.TableLayout"))
        assertNull(A11yTreePolicy.normalizeRole("android.view.View"))
        assertNull(A11yTreePolicy.normalizeRole(""))
    }
}
