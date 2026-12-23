package com.muyuchat.mca

import android.os.Process
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileDescriptor

/** Instrumentation only. Hold the descriptor until the worker no longer needs the file. */
internal object Qwen4FixtureFile {
    private fun copy(asset: File, file: FileDescriptor, bytes: Long) {
        val buffer = ByteArray(1024 * 1024)
        var total = 0L
        asset.inputStream().use { input ->
            while (true) {
                val length = input.read(buffer)
                if (length < 0) break
                check(length > 0 && total + length <= bytes)
                var offset = 0
                while (offset < length) {
                    val written = Os.write(file, buffer, offset, length - offset)
                    check(written > 0)
                    offset += written
                }
                total += length
            }
        }
        check(total == bytes)
    }

    fun use(
        asset: File,
        target: File,
        bytes: Long,
        sha: String,
        digest: (File) -> String,
        allowExisting: Boolean = false,
        run: (inode: Long) -> Unit
    ) {
        check(!java.nio.file.Files.isSymbolicLink(target.toPath()))
        val borrowed = allowExisting && target.exists()
        if (!borrowed) {
            check(asset.isFile && asset.length() == bytes)
            check(asset.canonicalFile == File(requireNotNull(asset.parentFile).canonicalFile, asset.name))
        }
        val access = if (borrowed) OsConstants.O_RDONLY else
            OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_WRONLY
        val fd = Os.open(target.path, access or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW, 384)
        try {
            val original = Os.fstat(fd)
            fun checkIdentity() {
                val current = Os.lstat(target.path)
                check(current.st_dev == original.st_dev && current.st_ino == original.st_ino &&
                    current.st_uid == Process.myUid() && current.st_nlink == 1L &&
                    OsConstants.S_ISREG(current.st_mode))
            }
            fun verify() {
                checkIdentity()
                check(Os.fstat(fd).st_size == bytes && digest(target) == sha)
                checkIdentity()
            }
            checkIdentity()
            var complete = false
            try {
                if (!borrowed) copy(asset, fd, bytes)
                verify()
                complete = true
                run(original.st_ino)
            } finally {
                if (complete) verify() else checkIdentity()
                // A package already in place, even if invalid, is never ours to remove.
                if (!borrowed) check(target.delete())
            }
        } finally {
            Os.close(fd)
        }
    }
}



