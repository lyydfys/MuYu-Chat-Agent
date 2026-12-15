package com.muyuchat.core.modelstore

import java.io.File
import java.util.Locale

/**
 * 多分片 GGUF 的整组权重占用。
 *
 * 模型清单只登记被导入的那个分片（例如 `-00001-of-00002.gguf`）的大小。按这个数字判断
 * “能不能常驻内存”会把 20 GiB 级模型当成 9 GiB：真机 9.6 GiB 可用内存仍会判为可常驻，
 * 于是占满大核而变慢。内存判断必须用整组分片的总字节数。
 */
object ModelShardSet {
    private val splitName = Regex("""^(.*)-(\d{5})-of-(\d{5})(\.gguf)$""", RegexOption.IGNORE_CASE)

    /**
     * 返回 [file] 所属分片组的总字节数；不是多分片命名、分片缺失或首个分片不可读时退回自身大小。
     * [sizeOf] 供测试注入尺寸，生产使用真实文件长度。
     */
    fun totalBytes(
        file: File,
        sizeOf: (File) -> Long = { if (it.isFile) it.length() else MISSING }
    ): Long {
        val own = sizeOf(file)
        if (own <= 0L) return 0L
        val match = splitName.find(file.name) ?: return own
        val directory = file.parentFile ?: return own
        val total = match.groupValues[3].toIntOrNull() ?: return own
        val prefix = match.groupValues[1]
        val suffix = match.groupValues[4]
        var sum = 0L
        for (index in 1..total) {
            val shard = File(directory, String.format(Locale.ROOT, "%s-%05d-of-%05d%s", prefix, index, total, suffix))
            val shardBytes = sizeOf(shard)
            if (shardBytes <= 0L) return own
            sum += shardBytes
        }
        return sum
    }

    /**
     * 返回 [file] 所属分片组的全部成员（按分片序号升序）；非多分片命名时仅含自身。
     * 缺失的分片仍会列出，调用方据此判断整组是否齐全。
     */
    fun shardFiles(file: File): List<File> {
        val match = splitName.find(file.name) ?: return listOf(file)
        val directory = file.parentFile ?: return listOf(file)
        val total = match.groupValues[3].toIntOrNull() ?: return listOf(file)
        val prefix = match.groupValues[1]
        val suffix = match.groupValues[4]
        return (1..total).map { index ->
            File(directory, String.format(Locale.ROOT, "%s-%05d-of-%05d%s", prefix, index, total, suffix))
        }
    }

    /** 整组分片是否齐全且可读；非多分片命名时等价于自身可读。 */
    fun isCompleteSet(file: File): Boolean =
        shardFiles(file).all { it.isFile && it.canRead() && it.length() > 0L }

    private const val MISSING = -1L
}
