package com.muyuchat.mca.agent.kernel

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure Kotlin codec for the MCAK v1 (JSON) and v2 (compact binary) frame envelope.
 *
 * Header layout (24 bytes, little-endian):
 * - `[0..4)`: ASCII `MCAK`
 * - `[4..6)`: major version (`u16`, 1 = JSON legacy, 2 = compact binary)
 * - `[6..8)`: minor version (`u16`, 0)
 * - `[8..10)`: opcode (`u16`)
 * - `[10..12)`: request flags (0) or response status (`u16`)
 * - `[12..16)`: payload byte length (`u32`, <= 2 MiB)
 * - `[16..24)`: call sequence number (`u64`, echoed verbatim)
 */
object AgentKernelFrameCodec {
    val MAGIC: ByteArray = byteArrayOf(
        'M'.code.toByte(),
        'C'.code.toByte(),
        'A'.code.toByte(),
        'K'.code.toByte()
    )
    const val PROTOCOL_MAJOR_V1: Int = 1
    const val PROTOCOL_MAJOR_V2: Int = 2
    /** Backward-compatible alias pointing to v1 JSON header constant. */
    const val PROTOCOL_MAJOR: Int = PROTOCOL_MAJOR_V1
    const val PROTOCOL_MINOR: Int = 0
    const val HEADER_LEN: Int = 24
    const val MAX_PAYLOAD_BYTES: Int = 2 * 1024 * 1024
    const val MAX_FRAME_BYTES: Int = HEADER_LEN + MAX_PAYLOAD_BYTES
    const val MAX_GUI_NODES: Int = 4_096
    const val MAX_JSON_DEPTH: Int = 32
    const val MAX_CANDIDATES: Int = 64
    const val MAX_RETRIEVAL_CANDIDATES: Int = 16_384

    data class DecodedResponse(
        val major: Int,
        val minor: Int,
        val opCodeRaw: Int,
        val status: AgentKernelStatus,
        val seq: Long,
        val payloadBytes: ByteArray
    ) {
        val payloadUtf8: String
            get() = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(payloadBytes)).toString()

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is DecodedResponse) return false
            return major == other.major &&
                minor == other.minor &&
                opCodeRaw == other.opCodeRaw &&
                status == other.status &&
                seq == other.seq &&
                payloadBytes.contentEquals(other.payloadBytes)
        }

        override fun hashCode(): Int {
            var result = major
            result = 31 * result + minor
            result = 31 * result + opCodeRaw
            result = 31 * result + status.hashCode()
            result = 31 * result + seq.hashCode()
            result = 31 * result + payloadBytes.contentHashCode()
            return result
        }
    }

    sealed interface DecodeOutcome {
        data class Ok(val response: DecodedResponse) : DecodeOutcome
        data class Invalid(val reason: String) : DecodeOutcome
    }

    /** Encodes a legacy v1 UTF-8 JSON request frame. */
    fun encodeRequest(op: AgentKernelOp, seq: Long, payloadUtf8: String): ByteArray? =
        encodeRequestBytes(
            major = PROTOCOL_MAJOR_V1,
            minor = PROTOCOL_MINOR,
            op = op,
            seq = seq,
            payload = payloadUtf8.toByteArray(Charsets.UTF_8)
        )

    /** Encodes a v1 or v2 request frame from raw payload bytes. */
    fun encodeRequestBytes(
        major: Int,
        minor: Int = PROTOCOL_MINOR,
        op: AgentKernelOp,
        seq: Long,
        payload: ByteArray
    ): ByteArray? {
        if (payload.size > MAX_PAYLOAD_BYTES) return null
        val buf = ByteBuffer.allocate(HEADER_LEN + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        writeHeader(buf, major, minor, op.wireCode, 0, payload.size, seq)
        buf.put(payload)
        return buf.array()
    }

    /** Writes a 24-byte MCAK header at the current position of [buf]. */
    fun writeHeader(
        buf: ByteBuffer,
        major: Int,
        minor: Int,
        opCodeRaw: Int,
        flagsOrStatus: Int,
        payloadLen: Int,
        seq: Long
    ) {
        buf.order(ByteOrder.LITTLE_ENDIAN)
        buf.put(MAGIC)
        buf.putShort(major.toShort())
        buf.putShort(minor.toShort())
        buf.putShort(opCodeRaw.toShort())
        buf.putShort(flagsOrStatus.toShort())
        buf.putInt(payloadLen)
        buf.putLong(seq)
    }

    /** Decodes a response frame from a JVM [ByteArray]. */
    fun decodeResponse(
        frame: ByteArray,
        expectedOp: AgentKernelOp,
        expectedSeq: Long,
        expectedMajor: Int = PROTOCOL_MAJOR_V1
    ): DecodeOutcome = decodeResponseBuffer(
        buffer = ByteBuffer.wrap(frame),
        length = frame.size,
        expectedOp = expectedOp,
        expectedSeq = expectedSeq,
        expectedMajor = expectedMajor
    )

    /**
     * Decodes a response frame from the first [length] bytes of [buffer] (0-based), verifying
     * magic, version, echoed sequence, opcode, status code, exact payload bounds, and (for v1 OK
     * frames) strict UTF-8 validity.
     */
    fun decodeResponseBuffer(
        buffer: ByteBuffer,
        length: Int,
        expectedOp: AgentKernelOp,
        expectedSeq: Long,
        expectedMajor: Int
    ): DecodeOutcome {
        if (length < HEADER_LEN || length > buffer.capacity()) {
            return DecodeOutcome.Invalid("frame shorter than 24 bytes or exceeds buffer capacity")
        }
        val slice = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        if (slice.get(0) != MAGIC[0] || slice.get(1) != MAGIC[1] ||
            slice.get(2) != MAGIC[2] || slice.get(3) != MAGIC[3]
        ) {
            return DecodeOutcome.Invalid("invalid MCAK magic")
        }
        val major = slice.getShort(4).toInt() and 0xFFFF
        val minor = slice.getShort(6).toInt() and 0xFFFF
        val opRaw = slice.getShort(8).toInt() and 0xFFFF
        val statusRaw = slice.getShort(10).toInt() and 0xFFFF
        val payloadLenUnsigned = slice.getInt(12).toLong() and 0xFFFF_FFFFL
        val seq = slice.getLong(16)

        if (major != expectedMajor || minor > PROTOCOL_MINOR) {
            return DecodeOutcome.Invalid("unsupported response version $major.$minor (expected $expectedMajor.$PROTOCOL_MINOR)")
        }
        if (seq != expectedSeq) {
            return DecodeOutcome.Invalid("sequence mismatch: expected $expectedSeq got $seq")
        }
        if (payloadLenUnsigned > MAX_PAYLOAD_BYTES.toLong()) {
            return DecodeOutcome.Invalid("response payload exceeds 2 MiB")
        }
        val totalExpected = HEADER_LEN.toLong() + payloadLenUnsigned
        if (length.toLong() != totalExpected) {
            return DecodeOutcome.Invalid("response length mismatch: expected $totalExpected got $length")
        }
        val status = AgentKernelStatus.fromWireCode(statusRaw)
            ?: return DecodeOutcome.Invalid("unknown status code $statusRaw")
        if (status == AgentKernelStatus.OK && opRaw != expectedOp.wireCode) {
            return DecodeOutcome.Invalid("opcode mismatch: expected ${expectedOp.wireCode} got $opRaw")
        }
        val payloadLen = payloadLenUnsigned.toInt()
        val payloadBytes = ByteArray(payloadLen)
        slice.position(HEADER_LEN)
        slice.get(payloadBytes, 0, payloadLen)
        if (major == PROTOCOL_MAJOR_V1 || status != AgentKernelStatus.OK) {
            try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(payloadBytes))
            } catch (_: CharacterCodingException) {
                return DecodeOutcome.Invalid("response payload is not valid UTF-8")
            }
        }
        return DecodeOutcome.Ok(
            DecodedResponse(
                major = major,
                minor = minor,
                opCodeRaw = opRaw,
                status = status,
                seq = seq,
                payloadBytes = payloadBytes
            )
        )
    }
}
