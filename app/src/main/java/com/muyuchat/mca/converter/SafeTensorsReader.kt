package com.muyuchat.mca.converter

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONArray
import org.json.JSONObject

internal enum class SafeTensorDType(val wireName: String, val byteSize: Int) {
    F32("F32", 4),
    F16("F16", 2),
    BF16("BF16", 2),
    I8("I8", 1),
    U8("U8", 1),
    I32("I32", 4),
    I64("I64", 8);

    companion object {
        fun fromWireName(raw: String): SafeTensorDType =
            entries.firstOrNull { it.wireName.equals(raw.trim(), ignoreCase = true) }
                ?: error("Unsupported SafeTensors dtype: $raw")
    }
}

internal data class SafeTensorEntry(
    val name: String,
    val dtype: SafeTensorDType,
    val shape: List<Long>,
    val dataOffsetStart: Long,
    val dataOffsetEnd: Long
) {
    val elementCount: Long
        get() = if (shape.isEmpty()) 1L else shape.fold(1L) { acc, dim ->
            require(dim >= 0L) { "Negative tensor dimension in $name: $dim" }
            Math.multiplyExact(acc, dim)
        }
}

internal data class SafeTensorsIndex(
    val fileLength: Long,
    val dataBaseOffset: Long,
    val metadata: Map<String, String>,
    val tensors: Map<String, SafeTensorEntry>
)

internal class SafeTensorData(
    val dtype: SafeTensorDType,
    val shape: List<Long>,
    val values: FloatArray
)

/**
 * Clean-room SafeTensors binary format parser and serializer.
 */
internal object SafeTensorsReader {

    private const val MAX_HEADER_BYTES = 128L * 1024L * 1024L

    fun readIndex(file: File): SafeTensorsIndex {
        require(file.isFile && file.canRead()) { "SafeTensors file is unreadable: ${file.absolutePath}" }
        val fileLen = file.length()
        require(fileLen >= 10L) { "SafeTensors file is truncated: ${file.name}" }

        RandomAccessFile(file, "r").use { raf ->
            val lenBytes = ByteArray(8)
            raf.readFully(lenBytes)
            val headerLen = ByteBuffer.wrap(lenBytes).order(ByteOrder.LITTLE_ENDIAN).long
            require(headerLen in 2L..MAX_HEADER_BYTES) {
                "Invalid SafeTensors header size $headerLen in ${file.name}"
            }
            val dataBase = Math.addExact(8L, headerLen)
            require(dataBase <= fileLen) {
                "SafeTensors header length $headerLen exceeds file size $fileLen"
            }
            val headerBytes = ByteArray(headerLen.toInt())
            raf.readFully(headerBytes)
            val jsonText = headerBytes.toString(Charsets.UTF_8)
            val root = runCatching { JSONObject(jsonText) }
                .getOrElse { error("Invalid SafeTensors JSON header in ${file.name}: ${it.message}") }

            val metadata = linkedMapOf<String, String>()
            val tensors = linkedMapOf<String, SafeTensorEntry>()

            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key == "__metadata__") {
                    val metaObj = root.optJSONObject(key)
                    if (metaObj != null) {
                        val mKeys = metaObj.keys()
                        while (mKeys.hasNext()) {
                            val mk = mKeys.next()
                            metadata[mk] = metaObj.optString(mk)
                        }
                    }
                    continue
                }
                val entryObj = root.optJSONObject(key)
                    ?: error("SafeTensors tensor entry '$key' must be a JSON object")
                val dtype = SafeTensorDType.fromWireName(entryObj.getString("dtype"))
                val shapeArr = entryObj.getJSONArray("shape")
                val shape = List(shapeArr.length()) { idx -> shapeArr.getLong(idx) }
                val offsetsArr = entryObj.getJSONArray("data_offsets")
                require(offsetsArr.length() == 2) {
                    "SafeTensors tensor '$key' data_offsets must have length 2"
                }
                val start = offsetsArr.getLong(0)
                val end = offsetsArr.getLong(1)
                require(start >= 0L && end >= start && Math.addExact(dataBase, end) <= fileLen) {
                    "SafeTensors tensor '$key' offsets [$start, $end] out of file bounds ($fileLen)"
                }
                val entry = SafeTensorEntry(
                    name = key,
                    dtype = dtype,
                    shape = shape,
                    dataOffsetStart = start,
                    dataOffsetEnd = end
                )
                val expectedBytes = Math.multiplyExact(entry.elementCount, dtype.byteSize.toLong())
                require((end - start) == expectedBytes) {
                    "SafeTensors tensor '$key' byte size ${end - start} != expected $expectedBytes"
                }
                tensors[key] = entry
            }

            return SafeTensorsIndex(
                fileLength = fileLen,
                dataBaseOffset = dataBase,
                metadata = metadata,
                tensors = tensors
            )
        }
    }

    fun readTensorAsFloatArray(file: File, index: SafeTensorsIndex, tensorName: String): FloatArray {
        val entry = index.tensors[tensorName]
            ?: error("Tensor '$tensorName' not found in ${file.name}")
        val count = entry.elementCount
        require(count <= Int.MAX_VALUE.toLong()) { "Tensor '$tensorName' exceeds JVM array size" }
        val byteLen = (entry.dataOffsetEnd - entry.dataOffsetStart).toInt()
        val raw = ByteArray(byteLen)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(index.dataBaseOffset + entry.dataOffsetStart)
            raf.readFully(raw)
        }
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val out = FloatArray(count.toInt())
        when (entry.dtype) {
            SafeTensorDType.F32 -> {
                for (i in out.indices) out[i] = buf.float
            }
            SafeTensorDType.F16 -> {
                for (i in out.indices) out[i] = halfToFloat(buf.short)
            }
            SafeTensorDType.BF16 -> {
                for (i in out.indices) {
                    val bits = (buf.short.toInt() and 0xFFFF) shl 16
                    out[i] = Float.fromBits(bits)
                }
            }
            SafeTensorDType.I8 -> {
                for (i in out.indices) out[i] = buf.get().toFloat()
            }
            SafeTensorDType.U8 -> {
                for (i in out.indices) out[i] = (buf.get().toInt() and 0xFF).toFloat()
            }
            SafeTensorDType.I32 -> {
                for (i in out.indices) out[i] = buf.int.toFloat()
            }
            SafeTensorDType.I64 -> {
                for (i in out.indices) out[i] = buf.long.toFloat()
            }
        }
        return out
    }

    fun writeTensors(
        outputFile: File,
        tensors: Map<String, SafeTensorData>,
        metadata: Map<String, String> = emptyMap()
    ) {
        val orderedEntries = tensors.entries.toList()
        val header = JSONObject()
        if (metadata.isNotEmpty()) {
            val metaJson = JSONObject()
            metadata.forEach { (k, v) -> metaJson.put(k, v) }
            header.put("__metadata__", metaJson)
        }
        var cursor = 0L
        orderedEntries.forEach { (name, data) ->
            val elemCount = if (data.shape.isEmpty()) 1L else data.shape.fold(1L) { a, b -> a * b }
            require(elemCount == data.values.size.toLong()) {
                "Tensor '$name' element count $elemCount != float array size ${data.values.size}"
            }
            val byteSize = Math.multiplyExact(elemCount, data.dtype.byteSize.toLong())
            val end = cursor + byteSize
            header.put(
                name,
                JSONObject()
                    .put("dtype", data.dtype.wireName)
                    .put("shape", JSONArray(data.shape))
                    .put("data_offsets", JSONArray().put(cursor).put(end))
            )
            cursor = end
        }
        val headerBytes = header.toString().toByteArray(Charsets.UTF_8)
        val lenHeader = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putLong(headerBytes.size.toLong())
            .array()

        outputFile.parentFile?.mkdirs()
        BufferedOutputStream(FileOutputStream(outputFile), 256 * 1024).use { out ->
            out.write(lenHeader)
            out.write(headerBytes)
            orderedEntries.forEach { (_, data) ->
                val encoded = encodeTensorBytes(data)
                out.write(encoded)
            }
            out.flush()
        }
    }

    private fun encodeTensorBytes(data: SafeTensorData): ByteArray {
        val buf = ByteBuffer.allocate(data.values.size * data.dtype.byteSize)
            .order(ByteOrder.LITTLE_ENDIAN)
        when (data.dtype) {
            SafeTensorDType.F32 -> data.values.forEach { buf.putFloat(it) }
            SafeTensorDType.F16 -> data.values.forEach { buf.putShort(floatToHalf(it)) }
            SafeTensorDType.BF16 -> data.values.forEach {
                val bits = it.toRawBits()
                buf.putShort(((bits ushr 16) and 0xFFFF).toShort())
            }
            SafeTensorDType.I8 -> data.values.forEach { buf.put(it.toInt().coerceIn(-128, 127).toByte()) }
            SafeTensorDType.U8 -> data.values.forEach { buf.put(it.toInt().coerceIn(0, 255).toByte()) }
            SafeTensorDType.I32 -> data.values.forEach { buf.putInt(it.toInt()) }
            SafeTensorDType.I64 -> data.values.forEach { buf.putLong(it.toLong()) }
        }
        return buf.array()
    }

    internal fun halfToFloat(half: Short): Float {
        val h = half.toInt() and 0xFFFF
        val sign = (h and 0x8000) shl 16
        val exp = (h ushr 10) and 0x1F
        val mant = h and 0x03FF
        val bits = when (exp) {
            0 -> {
                if (mant == 0) {
                    sign
                } else {
                    var e = 0x70
                    var m = mant
                    while ((m and 0x0400) == 0) {
                        m = m shl 1
                        e -= 1
                    }
                    m = m and 0x03FF
                    sign or ((e + 1) shl 23) or (m shl 13)
                }
            }
            31 -> sign or 0x7F800000 or (mant shl 13)
            else -> sign or ((exp + 0x70) shl 23) or (mant shl 13)
        }
        return Float.fromBits(bits)
    }

    internal fun floatToHalf(value: Float): Short {
        val bits = value.toRawBits()
        val sign = (bits ushr 16) and 0x8000
        val exp = (bits ushr 23) and 0xFF
        val mant = bits and 0x007FFFFF
        if (exp == 0xFF) {
            val nanBit = if (mant != 0) (mant ushr 13).coerceAtLeast(1) else 0
            return (sign or 0x7C00 or nanBit).toShort()
        }
        val unbiased = exp - 127
        if (unbiased > 15) return (sign or 0x7C00).toShort()
        if (unbiased < -24) return sign.toShort()
        if (unbiased < -14) {
            val shift = -14 - unbiased + 13
            val m = (mant or 0x00800000) ushr shift
            return (sign or m).toShort()
        }
        val hExp = (unbiased + 15) shl 10
        val hMant = mant ushr 13
        return (sign or hExp or hMant).toShort()
    }
}
