package com.muyuchat.mca.video.codec

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * JVM tests for the pure parts of the encoder: PPM framing and limited-range BT.601 YUV420
 * conversion. Device codec/container behavior is NOT covered here (instrumentation, V1-04/V1-06).
 */
class VideoMp4EncoderTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private val encoder = VideoMp4Encoder()

    @Test
    fun `reads a valid P6 frame and rejects trailing bytes`() {
        val dir = temporary.newFolder("frames")
        val pixels = byteArrayOf(
            1, 2, 3, 4, 5, 6,
            7, 8, 9, 10, 11, 12,
        )
        File(dir, "ok.ppm").writeBytes(ppm(2, 2, pixels))
        val target = ByteArray(pixels.size)
        assertArrayEquals(pixels, encoder.readPpm(dir, "ok.ppm", target, 2, 2))

        File(dir, "trailing.ppm").writeBytes(ppm(2, 2, pixels) + byteArrayOf(0))
        assertNull(encoder.readPpm(dir, "trailing.ppm", ByteArray(pixels.size), 2, 2))
    }

    @Test
    fun `rejects dimension mismatch and non-P6 magic`() {
        val dir = temporary.newFolder("bad")
        File(dir, "wrong.ppm").writeBytes(ppm(3, 1, ByteArray(9)))
        assertNull(encoder.readPpm(dir, "wrong.ppm", ByteArray(12), 2, 2))

        File(dir, "p5.ppm").writeBytes("P5\n1 1\n255\n\u0000".toByteArray(Charsets.ISO_8859_1))
        assertNull(encoder.readPpm(dir, "p5.ppm", ByteArray(3), 1, 1))
    }

    @Test
    fun `converts pure black and white to limited range YUV`() {
        val black = YuvFrameBuffer(2, 2)
        black.fillFromRgb(ByteArray(2 * 2 * 3) { 0 })
        assertEquals(16, black.y[0].toInt() and 0xff)
        assertEquals(128, black.u[0].toInt() and 0xff)
        assertEquals(128, black.v[0].toInt() and 0xff)

        val white = YuvFrameBuffer(2, 2)
        white.fillFromRgb(ByteArray(2 * 2 * 3) { 0xff.toByte() })
        assertEquals(235, white.y[0].toInt() and 0xff)
        assertEquals(128, white.u[0].toInt() and 0xff)
        assertEquals(128, white.v[0].toInt() and 0xff)
    }

    @Test
    fun `chroma planes average each two by two block`() {
        // Two 2x2 blocks: left red, right blue. Each chroma sample must keep its block's hue.
        val width = 4
        val height = 2
        val rgb = ByteArray(width * height * 3)
        for (row in 0 until height) {
            for (col in 0 until width) {
                val base = (row * width + col) * 3
                if (col < 2) {
                    rgb[base] = 0xff.toByte()
                } else {
                    rgb[base + 2] = 0xff.toByte()
                }
            }
        }
        val yuv = YuvFrameBuffer(width, height)
        yuv.fillFromRgb(rgb)
        assertEquals(2, yuv.u.size)
        assertTrue("red block must push V above neutral", (yuv.v[0].toInt() and 0xff) > 128)
        assertTrue("red block must not push U above neutral", (yuv.u[0].toInt() and 0xff) < 128)
        assertTrue("blue block must push U above neutral", (yuv.u[1].toInt() and 0xff) > 128)
        assertTrue("blue block must not push V above neutral", (yuv.v[1].toInt() and 0xff) < 128)
    }

    @Test
    fun `input size is the exact I420 frame size`() {
        val yuv = YuvFrameBuffer(6, 4)
        assertEquals(6 * 4 + 3 * 2 * 2, yuv.inputSize)
    }

    @Test
    fun `optimized rgb to i420 matches reference math for even and odd dimensions`() {
        for ((w, h) in listOf(4 to 4, 6 to 4, 5 to 3, 7 to 5)) {
            val rgb = ByteArray(w * h * 3) { idx -> ((idx * 37 + w * 13 + h * 7) and 0xff).toByte() }
            val actual = YuvFrameBuffer(w, h)
            actual.fillFromRgb(rgb)

            val refY = ByteArray(w * h)
            val cw = (w + 1) / 2
            val ch = (h + 1) / 2
            val refU = ByteArray(cw * ch)
            val refV = ByteArray(cw * ch)
            var yi = 0
            for (r in 0 until h) {
                for (c in 0 until w) {
                    val b = (r * w + c) * 3
                    val rr = rgb[b].toInt() and 0xff
                    val gg = rgb[b + 1].toInt() and 0xff
                    val bb = rgb[b + 2].toInt() and 0xff
                    refY[yi++] = (((66 * rr + 129 * gg + 25 * bb + 128) shr 8) + 16).coerceIn(0, 255).toByte()
                }
            }
            var ci = 0
            for (r in 0 until h step 2) {
                for (c in 0 until w step 2) {
                    var rr = 0; var gg = 0; var bb = 0; var s = 0
                    for (dy in 0 until 2) {
                        for (dx in 0 until 2) {
                            val yr = r + dy; val xc = c + dx
                            if (yr >= h || xc >= w) continue
                            val b = (yr * w + xc) * 3
                            rr += rgb[b].toInt() and 0xff
                            gg += rgb[b + 1].toInt() and 0xff
                            bb += rgb[b + 2].toInt() and 0xff
                            s++
                        }
                    }
                    rr /= s; gg /= s; bb /= s
                    refU[ci] = (((-38 * rr - 74 * gg + 112 * bb + 128) shr 8) + 128).coerceIn(0, 255).toByte()
                    refV[ci] = (((112 * rr - 94 * gg - 18 * bb + 128) shr 8) + 128).coerceIn(0, 255).toByte()
                    ci++
                }
            }
            assertArrayEquals("Y mismatch for ${w}x$h", refY, actual.y)
            assertArrayEquals("U mismatch for ${w}x$h", refU, actual.u)
            assertArrayEquals("V mismatch for ${w}x$h", refV, actual.v)
        }
    }

    private fun ppm(width: Int, height: Int, pixels: ByteArray): ByteArray {
        val header = "P6\n$width $height\n255\n".toByteArray(Charsets.ISO_8859_1)
        return header + pixels
    }
}
