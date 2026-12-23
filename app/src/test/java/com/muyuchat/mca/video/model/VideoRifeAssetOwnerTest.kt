package com.muyuchat.mca.video.model

import com.muyuchat.core.download.DownloadStatus
import com.muyuchat.core.download.DownloadTaskSnapshot
import com.muyuchat.core.video.contract.VideoRifeAssetPhase
import com.muyuchat.mca.video.codec.VideoFrameInterpolationMath
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoRifeAssetOwnerTest {

    @Test
    fun `remoteFile uses preferred mirror host and pinned revision and sha256`() {
        val root = Files.createTempDirectory("mca-rife-test").toFile()
        try {
            val owner = VideoRifeAssetOwner(
                modelRoot = root,
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            )
            val remote = owner.remoteFile()
            assertEquals("square-zero-labs/rife-onnx", remote.repoId)
            assertEquals("3e37ca8a1cece12c13111d66533f11d569d231a7", remote.revision)
            assertEquals("rife422lite_fp16.onnx", remote.path)
            assertEquals(VideoFrameInterpolationMath.MODEL_EXPECTED_BYTES, remote.sizeBytes)
            assertEquals(VideoFrameInterpolationMath.MODEL_SHA256, remote.sha256)
            assertTrue(remote.downloadUrl.startsWith("https://hf-mirror.com/"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `refresh reports missing and bad download checksum fails and deletes corrupt target`() = runBlocking {
        val root = Files.createTempDirectory("mca-rife-bad").toFile()
        try {
            val owner = VideoRifeAssetOwner(
                modelRoot = root,
                scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                downloader = VideoModelAssetDownloader { remote, _, final, onProgress ->
                    final.parentFile?.mkdirs()
                    final.writeBytes(ByteArray(16) { 0x42 })
                    val snap = DownloadTaskSnapshot(
                        repoId = remote.repoId,
                        revision = remote.revision,
                        fileName = remote.name,
                        url = remote.downloadUrl,
                        expectedLength = remote.sizeBytes ?: 16L,
                        downloadedBytes = 16L,
                        tempFile = final,
                        finalFile = final,
                        status = DownloadStatus.DONE,
                    )
                    onProgress(snap)
                    snap
                },
                ioDispatcher = Dispatchers.Unconfined,
            )
            owner.refresh()
            assertEquals(VideoRifeAssetPhase.MISSING, owner.observe().first().phase)
            owner.download()
            val after = owner.observe().first()
            assertEquals(VideoRifeAssetPhase.FAILED, after.phase)
            assertFalse(VideoFrameInterpolationMath.modelFileUnder(root).exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
