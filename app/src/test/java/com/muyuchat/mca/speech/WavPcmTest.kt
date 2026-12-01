package com.muyuchat.mca.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 16-bit PCM WAV 的读写。
 *
 * ## 为什么值得单独测
 *
 * 上传前的一段 PCM 必须被封装成**服务端认得的** WAV：头字段错一个字节，网关会返回 400，
 * 用户看到的是“云端识别失败”，而真正的原因在本地。反过来，朗读响应必须被**如实解析**后才能
 * 交给 `AudioTrack`：把 24 kHz 的音频按 44.1 kHz 播出来就是快进，没人能从这个现象反推出是
 * 采样率读错了。这两条都只有 JVM 可测，因为验收设备不在 adb 上。
 */
class WavPcmTest {

    @Test
    fun `封装出的 WAV 头字段与 PCM 长度`() {
        val pcm = ByteArray(8) { index -> (index + 1).toByte() }
        val wav = WavPcm.encode(pcm, sampleRate = 16_000, channels = 1)

        assertEquals("头固定 44 字节 + PCM", WavPcm.HEADER_BYTES + pcm.size, wav.size)
        assertEquals("RIFF", wav.ascii(0, 4))
        assertEquals("WAVE", wav.ascii(8, 4))
        assertEquals("fmt ", wav.ascii(12, 4))
        assertEquals("data", wav.ascii(36, 4))
        // RIFF chunkSize = 文件长度 - 8；data chunkSize = PCM 字节数。
        assertEquals(wav.size - 8, wav.intLe(4))
        assertEquals(pcm.size, wav.intLe(40))
        // fmt：PCM(1) / 单声道 / 16000Hz / 16bit / blockAlign=2 / byteRate=32000。
        assertEquals(1, wav.shortLe(20))
        assertEquals(1, wav.shortLe(22))
        assertEquals(16_000, wav.intLe(24))
        assertEquals(32_000, wav.intLe(28))
        assertEquals(2, wav.shortLe(32))
        assertEquals(16, wav.shortLe(34))
        // PCM 数据紧跟在头后面，逐字节一致。
        assertTrue(pcm.contentEquals(wav.copyOfRange(WavPcm.HEADER_BYTES, wav.size)))
    }

    @Test
    fun `解析自己封装的 WAV 得到真实播放参数`() {
        val pcm = ByteArray(480) { index -> (index % 256).toByte() }
        val wav = WavPcm.encode(pcm, sampleRate = 24_000, channels = 1)
        val info = WavPcm.infoOf(wav)

        assertEquals(24_000, info?.sampleRate)
        assertEquals(1, info?.channelCount)
        assertEquals(WavPcm.HEADER_BYTES, info?.dataOffset)
        assertEquals(pcm.size, info?.dataLength)
    }

    @Test
    fun `立体声 WAV 的声道数如实解析`() {
        val wav = WavPcm.encode(ByteArray(32), sampleRate = 44_100, channels = 2)
        assertEquals(2, WavPcm.infoOf(wav)?.channelCount)
        assertEquals(44_100, WavPcm.infoOf(wav)?.sampleRate)
    }

    @Test
    fun `data 之前插入其它块时仍能正确定位 PCM`() {
        // 真实网关可能插入 LIST/fact 块；硬编码“data 在偏移 36”会把这类响应判成 0 采样率。
        val pcm = ByteArray(16) { it.toByte() }
        val wav = WavPcm.encode(pcm, sampleRate = 16_000, channels = 1)
        val listChunk = byteArrayOf(
            'L'.code.toByte(), 'I'.code.toByte(), 'S'.code.toByte(), 'T'.code.toByte(),
            4, 0, 0, 0,
            1, 1, 1, 1
        )
        val patched = ByteArray(wav.size + listChunk.size)
        // 12 字节 RIFF 头之后插入 LIST，再把 fmt/data 往后挪。
        wav.copyInto(patched, 0, 0, 12)
        listChunk.copyInto(patched, 12)
        wav.copyInto(patched, 12 + listChunk.size, 12, wav.size)
        patched.intLePut(4, patched.size - 8)

        val info = WavPcm.infoOf(patched)
        assertEquals(16_000, info?.sampleRate)
        assertEquals(pcm.size, info?.dataLength)
        assertEquals(12 + listChunk.size + (WavPcm.HEADER_BYTES - 12), info?.dataOffset)
    }

    @Test
    fun `非 16-bit PCM 一律判为不可播放`() {
        // 24-bit wav：bitsPerSample=24 → 不支持，必须回落而不是猜位深。
        val wav = WavPcm.encode(ByteArray(64), sampleRate = 24_000, channels = 1)
            .also { it.shortLePut(34, 24) }
        assertNull(WavPcm.infoOf(wav))

        // 浮点 wav（format=3）同样不支持。
        val floatWav = WavPcm.encode(ByteArray(64), sampleRate = 24_000, channels = 1)
            .also { it.shortLePut(20, 3) }
        assertNull(WavPcm.infoOf(floatWav))
    }

    @Test
    fun `非 WAV 字节一律返回 null `() {
        listOf(
            ByteArray(0),
            ByteArray(10),
            byteArrayOf(0x49, 0x44, 0x33, 0x04), // mp3 的 ID3 头
            ByteArray(WavPcm.HEADER_BYTES + 8) // 全零：没有 RIFF 标记
        ).forEach { bytes ->
            assertNull("${bytes.size} 字节的非 wav 输入必须返回 null", WavPcm.infoOf(bytes))
        }
    }

    @Test
    fun `只有头没有 PCM 不算可播放`() {
        assertNull(WavPcm.infoOf(WavPcm.encode(ByteArray(0))))
    }

    @Test
    fun `采样率超出可播放范围时返回 null`() {
        val wav = WavPcm.encode(ByteArray(8), sampleRate = 4_000, channels = 1)
        assertNull(WavPcm.infoOf(wav))
    }

    private fun ByteArray.ascii(offset: Int, length: Int): String =
        String(this, offset, length, Charsets.US_ASCII)

    private fun ByteArray.intLe(offset: Int): Int =
        (this[offset].toInt() and 0xFF) or
            ((this[offset + 1].toInt() and 0xFF) shl 8) or
            ((this[offset + 2].toInt() and 0xFF) shl 16) or
            ((this[offset + 3].toInt() and 0xFF) shl 24)

    private fun ByteArray.shortLe(offset: Int): Int =
        (this[offset].toInt() and 0xFF) or ((this[offset + 1].toInt() and 0xFF) shl 8)

    private fun ByteArray.intLePut(offset: Int, value: Int) {
        this[offset] = (value and 0xFF).toByte()
        this[offset + 1] = ((value shr 8) and 0xFF).toByte()
        this[offset + 2] = ((value shr 16) and 0xFF).toByte()
        this[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun ByteArray.shortLePut(offset: Int, value: Int) {
        this[offset] = (value and 0xFF).toByte()
        this[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }
}
