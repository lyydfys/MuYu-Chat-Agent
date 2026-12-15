package com.muyuchat.mca.video.workflow.importer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WorkflowApiJsonTest {

    @Test
    fun `parses numbers without floating point loss`() {
        val root = WorkflowApiJson.parse("""{"cfg":6.0005,"width":480.0,"seed":9223372036854775807}""")
            as WorkflowApiJsonValue.ObjectValue
        val cfg = root["cfg"] as WorkflowApiJsonValue.NumberValue
        assertEquals(60005L, cfg.unscaled)
        assertEquals(4, cfg.scale)
        val width = root["width"] as WorkflowApiJsonValue.NumberValue
        assertEquals(480L, width.unscaled)
        assertEquals(0, width.scale)
        val seed = root["seed"] as WorkflowApiJsonValue.NumberValue
        assertEquals(Long.MAX_VALUE, seed.unscaled)
    }

    @Test
    fun `rejects duplicate object keys`() {
        expect(WorkflowApiJsonErrorReason.DUPLICATE_KEY) {
            WorkflowApiJson.parse("""{"a":1,"a":2}""")
        }
    }

    @Test
    fun `rejects nesting beyond depth limit`() {
        val json = "[".repeat(WorkflowApiJson.MAX_DEPTH + 1) + "]".repeat(WorkflowApiJson.MAX_DEPTH + 1)
        expect(WorkflowApiJsonErrorReason.DEPTH_LIMIT) { WorkflowApiJson.parse(json) }
    }

    @Test
    fun `rejects trailing content`() {
        expect(WorkflowApiJsonErrorReason.TRAILING_CONTENT) { WorkflowApiJson.parse("{}[]") }
    }

    @Test
    fun `rejects unterminated objects`() {
        expect(WorkflowApiJsonErrorReason.SYNTAX) { WorkflowApiJson.parse("""{"a":1""") }
    }

    @Test
    fun `rejects numeric overflow`() {
        expect(WorkflowApiJsonErrorReason.NUMBER_OUT_OF_RANGE) {
            WorkflowApiJson.parse("9223372036854775808")
        }
        expect(WorkflowApiJsonErrorReason.NUMBER_OUT_OF_RANGE) {
            WorkflowApiJson.parse("1e999")
        }
    }

    @Test
    fun `rejects leading zeros and non-finite literals`() {
        expect(WorkflowApiJsonErrorReason.SYNTAX) { WorkflowApiJson.parse("01") }
        expect(WorkflowApiJsonErrorReason.SYNTAX) { WorkflowApiJson.parse("NaN") }
        expect(WorkflowApiJsonErrorReason.SYNTAX) { WorkflowApiJson.parse("Infinity") }
    }

    @Test
    fun `rejects strings over 64 KiB`() {
        val json = "\"" + "a".repeat(WorkflowApiJson.MAX_STRING_BYTES + 1) + "\""
        expect(WorkflowApiJsonErrorReason.STRING_LIMIT) { WorkflowApiJson.parse(json) }
    }

    @Test
    fun `rejects input over 4 MiB`() {
        val json = "\"" + "a".repeat(WorkflowApiJson.MAX_INPUT_BYTES + 1) + "\""
        expect(WorkflowApiJsonErrorReason.INPUT_TOO_LARGE) { WorkflowApiJson.parse(json) }
    }

    @Test
    fun `decodes escapes and keeps unicode`() {
        val value = WorkflowApiJson.parse("\"a\\n\\u4e2d\\\\b\"") as WorkflowApiJsonValue.StringValue
        assertEquals("a\n中\\b", value.value)
    }

    @Test
    fun `rejects unknown escapes`() {
        expect(WorkflowApiJsonErrorReason.SYNTAX) { WorkflowApiJson.parse("\"\\q\"") }
    }

    private fun expect(reason: WorkflowApiJsonErrorReason, block: () -> Unit) {
        try {
            block()
            fail("expected WorkflowApiJsonException($reason)")
        } catch (error: WorkflowApiJsonException) {
            assertEquals(reason, error.reason)
            assertTrue("path must be anchored", error.path.isNotBlank())
        }
    }
}
