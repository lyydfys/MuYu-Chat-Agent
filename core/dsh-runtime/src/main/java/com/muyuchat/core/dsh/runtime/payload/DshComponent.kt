package com.muyuchat.core.dsh.runtime.payload

import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import org.json.JSONObject

/** A signed, size-bounded header is also the entire update index. The archive follows it verbatim. */
class DshComponent private constructor(
    val id: String,
    val channel: String,
    val revision: Long,
    val manifestJson: String,
    val manifest: DshPayloadManifest,
    val headerBytes: Int
) {
    val bytes: Long get() = headerBytes + manifest.archiveSize

    fun verify(file: File) {
        require(file.length() == bytes) { "组件长度不正确，请重新下载" }
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val header = ByteArray(headerBytes)
            DataInputStream(input).readFully(header)
            require(digest(header) == id) { "组件与更新清单不匹配" }
            val buffer = ByteArray(131072)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
            }
        }
        require(hex(hash.digest()) == manifest.archiveSha256) { "组件校验失败，请重新下载" }
    }

    companion object {
        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
        private fun digest(bytes: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

        fun read(input: InputStream, publicKey: ByteArray, host: DshPayloadManifest): DshComponent {
            val stream = DataInputStream(input)
            val size = stream.readInt()
            require(size in 1..65536) { "组件头无效" }
            val meta = ByteArray(size).also { stream.readFully(it) }
            val signature = ByteArray(384).also { stream.readFully(it) }
            val verifier = Signature.getInstance("SHA256withRSA")
            verifier.initVerify(KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(publicKey)))
            verifier.update(meta)
            require(verifier.verify(signature)) { "组件签名无效" }
            val obj = JSONObject(String(meta, Charsets.UTF_8))
            require(obj.getString("format") == "MCA-DSH-1" && obj.getInt("hostApi") == 1) { "请先升级 MCA" }
            val channel = obj.getString("channel")
            val revision = obj.getLong("revision")
            require(channel in setOf("stable", "preview") && revision > 0)
            val json = obj.getJSONObject("manifest").toString()
            val manifest = DshPayloadManifest.parse(json)
            require(manifest.archiveSize in 1..1073741824L && manifest.archiveAsset == host.archiveAsset)
            require(manifest.nodeSha256 == host.nodeSha256 && manifest.nodeLibraryName == host.nodeLibraryName &&
                manifest.nodeSize == host.nodeSize && manifest.kernelEntry == host.kernelEntry &&
                manifest.runtimeLibraryDir == host.runtimeLibraryDir) { "运行底座不兼容，请先升级 MCA" }
            val header = ByteBuffer.allocate(4 + size + signature.size).putInt(size).put(meta).put(signature).array()
            return DshComponent(digest(header), channel, revision, json, manifest, header.size)
        }
    }
}
