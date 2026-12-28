package com.muyuchat.core.agent.runtime.protocol

import com.muyuchat.core.agent.runtime.AgentDecodeResult
import com.muyuchat.core.agent.runtime.AgentJsonParseResult
import com.muyuchat.core.agent.runtime.AgentJsonValue
import com.muyuchat.core.agent.runtime.StrictJsonCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic tests for `protocolPreScanner` short-circuiting and non-acceptance invariants. */
class PromptedV1PreScannerTest {

    private class CountingCodec : StrictJsonCodec {
        private val delegate = StrictAgentJsonCodec()
        var parseCalls: Int = 0

        override fun parse(text: String): AgentJsonParseResult {
            parseCalls += 1
            return delegate.parse(text)
        }

        override fun write(value: AgentJsonValue): String = delegate.write(value)
    }

    @Test
    fun preScannerShortCircuitsHardSyntaxErrorsBeforeDecodeOnce() {
        for (code in listOf("CONCATENATED_JSON", "DUPLICATE_KEY")) {
            val codec = CountingCodec()
            var seenEnded = false
            val decoder = PromptedV1Decoder(
                availableToolKeys = { setOf("workspace.read_text") },
                codec = codec,
                protocolPreScanner = { _, ended ->
                    seenEnded = ended
                    ProtocolPreScanDecision(ProtocolPreScanAction.REJECT_INVALID, code)
                }
            )
            val result = decoder.decode("""{"protocol":"mca.agent.v1","kind":"final","text":"a"}{"x":1}""")
            assertTrue(result is AgentDecodeResult.Rejected)
            assertEquals(code, (result as AgentDecodeResult.Rejected).errorCode)
            assertTrue(seenEnded)
            assertEquals("decodeOnce must be skipped for hard pre-scan failure $code", 0, codec.parseCalls)
        }
    }

    @Test
    fun preScannerCanNeverAcceptInvalidJson() {
        val codec = CountingCodec()
        val decoder = PromptedV1Decoder(
            availableToolKeys = { setOf("workspace.read_text") },
            codec = codec,
            protocolPreScanner = { _, _ ->
                ProtocolPreScanDecision(ProtocolPreScanAction.PROCEED, errorCode = null)
            }
        )
        val invalid = decoder.decode("not json at all")
        assertTrue(invalid is AgentDecodeResult.Rejected)
        assertEquals(1, codec.parseCalls)

        val unknownCodeDecoder = PromptedV1Decoder(
            availableToolKeys = { setOf("workspace.read_text") },
            codec = codec,
            protocolPreScanner = { _, _ ->
                ProtocolPreScanDecision(ProtocolPreScanAction.REJECT_INVALID, "CUSTOM_SOFT_HINT")
            }
        )
        val soft = unknownCodeDecoder.decode("""{"protocol":"mca.agent.v1","kind":"final","text":"valid"}""")
        assertTrue(soft is AgentDecodeResult.Accepted)
        assertEquals(2, codec.parseCalls)

        val throwingDecoder = PromptedV1Decoder(
            availableToolKeys = { setOf("workspace.read_text") },
            codec = codec,
            protocolPreScanner = { _, _ -> throw IllegalStateException("scanner error") }
        )
        val fallback = throwingDecoder.decode("still invalid")
        assertTrue(fallback is AgentDecodeResult.Rejected)
        assertEquals(3, codec.parseCalls)
    }
}
