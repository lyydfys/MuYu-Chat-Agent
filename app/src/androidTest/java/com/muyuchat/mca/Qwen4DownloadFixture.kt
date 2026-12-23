package com.muyuchat.mca

import android.content.Context
import android.net.LocalServerSocket
import android.os.Process
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.DataInputStream
import java.io.File

/** Exercise an installed model through its own store entry without replacing its paired draft. */
internal class Qwen4DownloadFixture(
    context: Context,
    folder: String,
    private val originalSha: String,
    private val digest: (File) -> String,
    private val log: (String) -> Unit
) {
    val directory: File
    val candidate: File
    private val primary: File
    private var listener: LocalServerSocket? = null

    init {
        require(folder.matches(Regex("[a-f0-9]{64}")))
        val parent = requireNotNull(context.getExternalFilesDir("models")).canonicalFile
        directory = File(parent, folder)
        check(directory.isDirectory && directory.canonicalFile == directory)
        primary = File(directory, "Qwen4-35B-A3B-HEXQ2K-00001-of-00002.gguf")
        candidate = File(primary.path + ".q4draft")
    }

    fun verifyOriginal() {
        val file = File(directory, "dflash2.gguf")
        check(file.canonicalFile == file && file.length() == 335442144L && digest(file) == originalSha)
    }

    // FUSE does not consistently expose Java record locks to the native worker.
    // Match the file instance to the live, same-UID instrumentation process.
    fun verifyLoaded(bytes: Long) {
        val server = checkNotNull(listener)
        val ready = StructPollfd().apply {
            fd = server.fileDescriptor
            events = OsConstants.POLLIN.toShort()
        }
        check(Os.poll(arrayOf(ready), 1500) == 1 &&
            ready.revents.toInt() and OsConstants.POLLIN != 0) { "Missing native draft acknowledgement" }
        server.accept().use { peer ->
            peer.soTimeout = 1500
            val who = peer.peerCredentials
            check(who.uid == Process.myUid() && who.pid > 0)
            val input = DataInputStream(peer.inputStream)
            check(input.readLong() == bytes && input.readLong() == Os.lstat(candidate.path).st_ino)
            log("DRAFT_ACK bytes=$bytes worker=${who.pid} holder=${Process.myPid()}")
        }
    }

    fun withLockedDraft(asset: File, kind: String, bytes: Long, sha: String, run: () -> Unit) {
        try {
            Qwen4FixtureFile.use(asset, candidate, bytes, sha, digest) { inode ->
                val server = LocalServerSocket("mca.q4lab.draft.${Process.myUid()}.$inode")
                listener = server
                try {
                    log("DRAFT kind=$kind sha=$sha bytes=$bytes file=${candidate.name} holder=${Process.myPid()}")
                    run()
                } finally {
                    listener = null
                    server.close()
                }
            }
        } finally {
            verifyOriginal()
            log("PAIRED_DRAFT_PRESERVED sha=$originalSha")
        }
    }

    // External storage and filesDir can be separate filesystems.
    fun collect(file: File, out: File) {
        check(file.path == primary.path + ".q4lab" || file.path == primary.path + ".q4lab.out")
        check(file.canonicalFile == file && file.isFile && file.length() <= 9L * 1024 * 1024)
        check(!out.exists())
        file.copyTo(out)
        check(out.length() == file.length() && digest(out) == digest(file) && file.delete())
    }
}
