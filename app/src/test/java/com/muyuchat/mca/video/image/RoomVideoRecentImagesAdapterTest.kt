package com.muyuchat.mca.video.image

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RoomVideoRecentImagesAdapterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `listRecent filters unreadable, blank, and uploaded rows and sorts newest first`() = runBlocking {
        val olderFile = tempFolder.newFile("older.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val newerFile = tempFolder.newFile("newer.png").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val deletedPath = tempFolder.root.resolve("missing.png").absolutePath
        val uploadedFile = tempFolder.newFile("upload.png").apply { writeBytes(byteArrayOf(7, 8)) }

        val rows = listOf(
            VideoRecentImageRow(
                id = "img-old",
                uriString = olderFile.toURI().toString(),
                source = "generated:stable-diffusion.cpp",
                prompt = "sunlit mountain lake",
                createdAtMs = 1_000L,
                width = 512,
                height = 512,
            ),
            VideoRecentImageRow(
                id = "img-missing",
                uriString = "file://$deletedPath",
                source = "generated:QNN HTP",
                prompt = "should be skipped",
                createdAtMs = 5_000L,
            ),
            VideoRecentImageRow(
                id = "img-blank",
                uriString = "   ",
                source = "generated:QNN HTP",
                prompt = "blank path",
                createdAtMs = 6_000L,
            ),
            VideoRecentImageRow(
                id = "img-uploaded",
                uriString = uploadedFile.toURI().toString(),
                source = "uploaded",
                prompt = "user photo",
                createdAtMs = 7_000L,
            ),
            VideoRecentImageRow(
                id = "img-new",
                uriString = newerFile.toURI().toString(),
                source = "generated:QNN HTP",
                prompt = "fallback prompt",
                createdAtMs = 3_000L,
                width = 768,
                height = 512,
            ),
            VideoRecentImageRow(
                id = "img-content",
                uriString = "content://com.muyuchat.mca.provider/images/42",
                source = "upscaled:RealESRGAN",
                prompt = "upscaled portrait",
                createdAtMs = 2_000L,
                width = 1024,
                height = 1024,
            ),
        )

        val adapter = RoomVideoRecentImagesAdapter(
            readRows = { rows },
            isReadable = { ref ->
                ref == olderFile.path ||
                    ref == newerFile.path ||
                    ref == "content://com.muyuchat.mca.provider/images/42"
            },
        )

        val result = adapter.listRecent(limit = 10)
        assertEquals(listOf("img-new", "img-content", "img-old"), result.map { it.id })
        assertEquals(newerFile.path, result[0].imageReference)
        assertEquals("fallback prompt", result[0].prompt)
        assertEquals("content://com.muyuchat.mca.provider/images/42", result[1].imageReference)
        assertEquals(olderFile.path, result[2].imageReference)
        assertEquals(512, result[2].width)
    }

    @Test
    fun `listRecent respects limit and tie-breaks equal timestamps by id descending`() = runBlocking {
        val rows = listOf(
            VideoRecentImageRow(id = "a", uriString = "/tmp/a.png", source = "generated:sdcpp", prompt = "p1", createdAtMs = 100L),
            VideoRecentImageRow(id = "c", uriString = "/tmp/c.png", source = "generated:sdcpp", prompt = "p3", createdAtMs = 100L),
            VideoRecentImageRow(id = "b", uriString = "/tmp/b.png", source = "generated:sdcpp", prompt = "p2", createdAtMs = 100L),
        )
        val adapter = RoomVideoRecentImagesAdapter(readRows = { rows }, isReadable = { true })

        val topTwo = adapter.listRecent(limit = 2)
        assertEquals(listOf("c", "b"), topTwo.map { it.id })
        assertEquals(emptyList<String>(), adapter.listRecent(limit = 0).map { it.id })
    }

    @Test
    fun `VideoI2vHandoffStore stages once, normalizes file URI, and clears atomically on consume`() {
        val file = tempFolder.newFile("frame.png")
        val store = VideoI2vHandoffStore(clockMs = { 12345L })

        assertFalse(store.stage("   ", "ignored"))
        assertNull(store.pending.value)

        assertTrue(store.stage(file.toURI().toString(), "  cinematic sunset  "))
        val peeked = store.pending.value
        assertNotNull(peeked)
        assertEquals(file.path, peeked!!.imageReference)
        assertEquals("cinematic sunset", peeked.prompt)
        assertEquals(12345L, peeked.createdAtMs)

        val consumed = store.consume()
        assertEquals(peeked, consumed)
        assertNull(store.pending.value)
        assertNull(store.consume())
    }
}
