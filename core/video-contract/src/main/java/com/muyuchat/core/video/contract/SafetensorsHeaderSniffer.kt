package com.muyuchat.core.video.contract

import java.io.InputStream

/**
 * Zero-weight-load `.safetensors` header inspector.
 *
 * Reads only the 8-byte little-endian header length prefix and the bounded JSON header (capped at
 * [MAX_HEADER_BYTES]) so large multi-hundred-MB LoRAs can be validated and fingerprinted in O(ms)
 * without allocating tensor buffers.
 */
data class SafetensorsHeaderInfo(
    val headerLengthBytes: Long,
    val tensorCount: Int,
    val hasLoraAB: Boolean,
    val hasAdalnProj: Boolean,
    val suggestedFamily: VideoLoraFamily,
    val metadataTriggerWords: String = "",
)

sealed class SafetensorsSniffResult {
    data class Valid(val info: SafetensorsHeaderInfo) : SafetensorsSniffResult()

    data class Invalid(val reason: String) : SafetensorsSniffResult()
}

object SafetensorsHeaderSniffer {
    const val MAX_HEADER_BYTES: Long = 8L * 1024L * 1024L

    fun sniff(input: InputStream, fileLengthBytes: Long = -1L): SafetensorsSniffResult {
        val prefix = ByteArray(8)
        if (!readFully(input, prefix)) {
            return SafetensorsSniffResult.Invalid("文件过短，缺少 8 字节 safetensors 头长度")
        }
        val headerLen = readLeU64(prefix)
        if (headerLen <= 2L || headerLen > MAX_HEADER_BYTES) {
            return SafetensorsSniffResult.Invalid("safetensors 头长度异常：$headerLen 字节")
        }
        if (fileLengthBytes >= 0L && fileLengthBytes < 8L + headerLen) {
            return SafetensorsSniffResult.Invalid("文件已截断：声明头长度 $headerLen 超过文件大小 $fileLengthBytes")
        }
        val headerBytes = ByteArray(headerLen.toInt())
        if (!readFully(input, headerBytes)) {
            return SafetensorsSniffResult.Invalid("读取 safetensors JSON 头时文件提前结束")
        }
        return parseHeaderJson(String(headerBytes, Charsets.UTF_8), headerLen)
    }

    internal fun parseHeaderJson(json: String, headerLengthBytes: Long): SafetensorsSniffResult {
        val trimmed = json.trim()
        if (!trimmed.startsWith('{') || !trimmed.endsWith('}')) {
            return SafetensorsSniffResult.Invalid("safetensors 头不是有效 JSON 对象")
        }
        var tensorCount = 0
        var hasLoraAB = false
        var hasAdaln = false
        var wanHits = 0
        var h3Hits = 0
        var triggerWords = ""

        var depth = 0
        var i = 0
        val n = trimmed.length
        while (i < n) {
            when (trimmed[i]) {
                '{' -> {
                    depth += 1
                    i += 1
                }
                '}' -> {
                    depth -= 1
                    if (depth < 0) return SafetensorsSniffResult.Invalid("safetensors 头 JSON 花括号不匹配")
                    i += 1
                }
                '"' -> {
                    val keyResult = readJsonString(trimmed, i) ?: return SafetensorsSniffResult.Invalid("safetensors 头包含非法字符串")
                    val key = keyResult.first
                    var next = skipWhitespace(trimmed, keyResult.second)
                    if (depth == 1 && next < n && trimmed[next] == ':') {
                        next = skipWhitespace(trimmed, next + 1)
                        if (key == "__metadata__") {
                            if (next < n && trimmed[next] == '{') {
                                val metaEnd = findMatchingBrace(trimmed, next)
                                if (metaEnd < 0) return SafetensorsSniffResult.Invalid("__metadata__ 对象未闭合")
                                triggerWords = extractTriggerHint(trimmed.substring(next, metaEnd + 1))
                                i = metaEnd + 1
                                continue
                            }
                        } else {
                            tensorCount += 1
                            val lower = key.lowercase()
                            if (lower.contains("lora_a") || lower.contains("lora_b") ||
                                lower.contains("lora_down") || lower.contains("lora_up")
                            ) {
                                hasLoraAB = true
                            }
                            if (lower.contains("adaln_proj") || lower.contains("adaln")) {
                                hasAdaln = true
                            }
                            if (lower.contains("minimax") || lower.contains("h3_") ||
                                lower.contains("audio_proj") || lower.contains("adaln_proj") ||
                                lower.contains("video_audio") || lower.contains("double_blocks") ||
                                lower.contains("single_blocks")
                            ) {
                                h3Hits += 1
                            }
                            if (lower.contains("self_attn") || lower.contains("cross_attn") ||
                                lower.contains("diffusion_model.blocks.") || lower.contains("ffn.")
                            ) {
                                wanHits += 1
                            }
                        }
                    }
                    i = keyResult.second
                }
                else -> i += 1
            }
        }
        if (depth != 0) {
            return SafetensorsSniffResult.Invalid("safetensors 头 JSON 未正常闭合")
        }
        if (tensorCount == 0) {
            return SafetensorsSniffResult.Invalid("safetensors 头中没有包含任何权重张量")
        }
        val family = when {
            h3Hits > 0 && h3Hits >= wanHits -> VideoLoraFamily.MINIMAX_H3
            wanHits > 0 -> VideoLoraFamily.WAN22
            else -> VideoLoraFamily.UNKNOWN
        }
        return SafetensorsSniffResult.Valid(
            SafetensorsHeaderInfo(
                headerLengthBytes = headerLengthBytes,
                tensorCount = tensorCount,
                hasLoraAB = hasLoraAB,
                hasAdalnProj = hasAdaln,
                suggestedFamily = family,
                metadataTriggerWords = triggerWords,
            ),
        )
    }

    private fun extractTriggerHint(metaJson: String): String {
        val candidates = listOf("ss_trigger_words", "trigger_words", "modelspec.trigger_phrase")
        for (field in candidates) {
            val idx = metaJson.indexOf("\"$field\"")
            if (idx < 0) continue
            val colon = metaJson.indexOf(':', idx + field.length + 2)
            if (colon < 0) continue
            val start = skipWhitespace(metaJson, colon + 1)
            if (start < metaJson.length && metaJson[start] == '"') {
                val parsed = readJsonString(metaJson, start)?.first?.trim().orEmpty()
                if (parsed.isNotEmpty()) return parsed.take(240)
            }
        }
        return ""
    }

    private fun readLeU64(bytes: ByteArray): Long {
        var out = 0L
        for (idx in 0 until 8) {
            out = out or ((bytes[idx].toLong() and 0xFFL) shl (idx * 8))
        }
        return out
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read <= 0) return false
            offset += read
        }
        return true
    }

    private fun skipWhitespace(s: String, start: Int): Int {
        var i = start
        while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\r' || s[i] == '\n')) i += 1
        return i
    }

    private fun findMatchingBrace(s: String, start: Int): Int {
        var depth = 0
        var i = start
        while (i < s.length) {
            when (s[i]) {
                '"' -> {
                    val res = readJsonString(s, i) ?: return -1
                    i = res.second
                }
                '{' -> {
                    depth += 1
                    i += 1
                }
                '}' -> {
                    depth -= 1
                    if (depth == 0) return i
                    i += 1
                }
                else -> i += 1
            }
        }
        return -1
    }

    private fun readJsonString(s: String, quoteStart: Int): Pair<String, Int>? {
        val sb = StringBuilder()
        var i = quoteStart + 1
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\') {
                if (i + 1 >= s.length) return null
                when (val esc = s[i + 1]) {
                    '"', '\\', '/' -> { sb.append(esc); i += 2 }
                    'b' -> { sb.append('\b'); i += 2 }
                    'f' -> { sb.append('\u000C'); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'u' -> {
                        if (i + 5 >= s.length) return null
                        val hex = s.substring(i + 2, i + 6).toIntOrNull(16) ?: return null
                        sb.append(hex.toChar())
                        i += 6
                    }
                    else -> return null
                }
            } else if (ch == '"') {
                return sb.toString() to (i + 1)
            } else {
                sb.append(ch)
                i += 1
            }
        }
        return null
    }
}
