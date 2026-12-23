package com.muyuchat.mca.agent.data

import com.muyuchat.core.engine.ChatImageAttachment
import com.muyuchat.mca.MAX_CHAT_IMAGES_PER_MESSAGE
import java.io.File

internal const val AGENT_LOCAL_IMAGES = "mca.local.images.v1"

/** Host-owned input, outside tool-readable roots. Removed with the task, never serialized into prompts. */
internal class AgentLocalImages(private val root: File) {
    fun save(workspace: String, task: String, images: List<File>) {
        require(images.size in 1..MAX_CHAT_IMAGES_PER_MESSAGE)
        val parent = AgentWorkspacePaths.taskRoot(root, workspace, task, create = true)
        val target = File(parent, AGENT_LOCAL_IMAGES)
        require(!target.exists())
        val staging = java.nio.file.Files.createTempDirectory(parent.toPath(), "images-").toFile()
        try {
            var remaining = MAX_BYTES
            images.forEachIndexed { index, image ->
                require(image.isFile && image.length() in 1..remaining)
                val staged = image.copyTo(File(staging, "$index.jpg"))
                remaining -= staged.length()
                require(remaining >= 0)
            }
            File(staging, "count").writeText(images.size.toString())
            check(staging.renameTo(target)) { "无法保存任务图片" }
        } finally {
            staging.listFiles()?.forEach { it.delete() }
            staging.delete()
        }
    }

    fun read(workspace: String, task: String): List<ChatImageAttachment> {
        val parent = AgentWorkspacePaths.taskRoot(root, workspace, task)
        val dir = File(parent, AGENT_LOCAL_IMAGES)
        require(dir.isDirectory && dir.canonicalFile == dir.absoluteFile)
        val count = File(dir, "count")
        require(count.canonicalFile == count.absoluteFile && count.length() in 1L..2L)
        val size = count.readText().toInt()
        require(size in 1..MAX_CHAT_IMAGES_PER_MESSAGE)
        var remaining = MAX_BYTES
        return List(size) { index ->
            val file = File(dir, "$index.jpg")
            require(file.isFile && file.canonicalFile == file.absoluteFile && file.length() in 1..remaining)
            remaining -= file.length()
            ChatImageAttachment(file.name, file.absolutePath, "image/jpeg", sizeBytes = file.length())
        }
    }

    private companion object {
        const val MAX_BYTES = 40L * 1024 * 1024
    }
}
