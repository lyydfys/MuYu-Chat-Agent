package com.muyuchat.mca.agent.tools

import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.mca.agent.security.AgentArgValue
import com.muyuchat.mca.agent.security.AgentArgumentsParse
import com.muyuchat.mca.agent.security.AgentCanonicalJson
import com.muyuchat.mca.agent.security.AgentArgumentNormalization
import com.muyuchat.mca.agent.security.AgentSecurityErrors
import com.muyuchat.mca.agent.security.AgentToolArgumentNormalizer

/**
 * `device.virtual_screen` 的参数归一化。
 *
 * ## 为什么每个动作都要单独校验
 *
 * 工具的 schema 是"一个 action + 全部可选字段"，所以 JSON Schema 只能约束形状，
 * 约束不了"tap 必须同时有 x 和 y"。这里按动作逐项判定，**缺失即拒绝**：
 * 在用户看不见的显示上猜一个坐标去点，是这条链路里最不能接受的失败方式。
 *
 * 归一化后的 JSON 只保留该动作真正用得上的键，模型多给的字段不会进入冻结命令。
 */
class AgentVirtualScreenArgumentNormalizer : AgentToolArgumentNormalizer {

    override fun normalize(
        descriptor: AgentToolDescriptor,
        rawArgumentsJson: String
    ): AgentArgumentNormalization {
        if (descriptor.toolKey != AgentVirtualScreenTool.TOOL_KEY) {
            return AgentArgumentNormalization.Rejected(AgentSecurityErrors.toolNotRegistered())
        }
        val fields = when (val parsed = AgentCanonicalJson.parseArguments(rawArgumentsJson)) {
            is AgentArgumentsParse.Parsed -> parsed.fields
            is AgentArgumentsParse.Rejected ->
                return AgentArgumentNormalization.Rejected(parsed.error)
        }
        val action = (fields["action"] as? AgentArgValue.Text)?.value?.trim()?.lowercase()
            ?.takeIf { it in ACTIONS }
            ?: return reject("device.virtual_screen needs one of: ${ACTIONS.joinToString(", ")}.")

        val normalized = linkedMapOf<String, AgentArgValue>(
            "action" to AgentArgValue.Text(action)
        )
        when (action) {
            AgentVirtualScreenTool.ACTION_STATUS,
            AgentVirtualScreenTool.ACTION_CLOSE -> Unit

            AgentVirtualScreenTool.ACTION_OPEN -> {
                val pkg = text(fields, "pkg", AgentVirtualScreenTool.MAX_PACKAGE_CHARS)
                val width = positiveInt(fields, "width")
                val height = positiveInt(fields, "height")
                val dpi = positiveInt(fields, "dpi")
                val sides = listOf(width, height, dpi)
                if (sides.any { it != null } && sides.any { it == null }) {
                    return reject("open needs width, height and dpi together, or none of them.")
                }
                val orientation = text(fields, "orientation", 16)
                    ?.uppercase()
                    ?.takeIf { it == "PORTRAIT" || it == "LANDSCAPE" }
                    ?: if (fields.containsKey("orientation")) {
                        return reject("orientation must be PORTRAIT or LANDSCAPE.")
                    } else {
                        null
                    }
                pkg?.let { normalized["pkg"] = AgentArgValue.Text(it) }
                width?.let { normalized["width"] = AgentArgValue.Integer(it) }
                height?.let { normalized["height"] = AgentArgValue.Integer(it) }
                dpi?.let { normalized["dpi"] = AgentArgValue.Integer(it) }
                orientation?.let { normalized["orientation"] = AgentArgValue.Text(it) }
            }

            AgentVirtualScreenTool.ACTION_SEE -> {
                val waitMs = int(fields, "waitMs", AgentVirtualScreenTool.MAX_WAIT_MS)
                    ?: if (fields.containsKey("waitMs")) {
                        return reject("waitMs must be an integer within 0..${AgentVirtualScreenTool.MAX_WAIT_MS}.")
                    } else {
                        null
                    }
                waitMs?.let { normalized["waitMs"] = AgentArgValue.Integer(it) }
            }

            AgentVirtualScreenTool.ACTION_TAP -> {
                val x = int(fields, "x", MAX_COORDINATE)
                val y = int(fields, "y", MAX_COORDINATE)
                if (x == null || y == null) return reject("tap needs x and y.")
                normalized["x"] = AgentArgValue.Integer(x)
                normalized["y"] = AgentArgValue.Integer(y)
            }

            AgentVirtualScreenTool.ACTION_SWIPE -> {
                val x = int(fields, "x", MAX_COORDINATE)
                val y = int(fields, "y", MAX_COORDINATE)
                val x2 = int(fields, "x2", MAX_COORDINATE)
                val y2 = int(fields, "y2", MAX_COORDINATE)
                if (x == null || y == null || x2 == null || y2 == null) {
                    return reject("swipe needs x, y, x2 and y2.")
                }
                val duration = int(fields, "durationMs", AgentVirtualScreenTool.MAX_SWIPE_MS.toLong())
                    ?: if (fields.containsKey("durationMs")) {
                        return reject("durationMs must be within 0..${AgentVirtualScreenTool.MAX_SWIPE_MS}.")
                    } else {
                        null
                    }
                normalized["x"] = AgentArgValue.Integer(x)
                normalized["y"] = AgentArgValue.Integer(y)
                normalized["x2"] = AgentArgValue.Integer(x2)
                normalized["y2"] = AgentArgValue.Integer(y2)
                duration?.let { normalized["durationMs"] = AgentArgValue.Integer(it) }
            }

            AgentVirtualScreenTool.ACTION_KEY -> {
                val key = text(fields, "key", 16)?.uppercase()
                    ?.takeIf { it in KEYS }
                    ?: return reject("key must be one of: ${KEYS.joinToString(", ")}.")
                normalized["key"] = AgentArgValue.Text(key)
            }
        }
        return AgentArgumentNormalization.Normalized(
            normalizedArgumentsJson = AgentCanonicalJson.writeObject(normalized),
            logicalPaths = emptyList(),
            expectedOldHash = null
        )
    }

    private fun reject(message: String): AgentArgumentNormalization =
        AgentArgumentNormalization.Rejected(AgentSecurityErrors.invalidArguments(message))

    private fun text(
        fields: Map<String, AgentArgValue>,
        name: String,
        maxChars: Int
    ): String? = (fields[name] as? AgentArgValue.Text)?.value
        ?.trim()
        ?.takeIf { it.isNotEmpty() && it.length <= maxChars }

    /** 严格整数：给了但不是合法范围内的整数时返回 null（调用方再区分"缺省"与"非法"）。 */
    private fun int(
        fields: Map<String, AgentArgValue>,
        name: String,
        max: Long
    ): Long? = (fields[name] as? AgentArgValue.Integer)?.value?.takeIf { it in 0..max }

    private fun positiveInt(fields: Map<String, AgentArgValue>, name: String): Long? =
        (fields[name] as? AgentArgValue.Integer)?.value?.takeIf { it in 1..MAX_COORDINATE }

    private companion object {
        val ACTIONS = setOf(
            AgentVirtualScreenTool.ACTION_STATUS,
            AgentVirtualScreenTool.ACTION_OPEN,
            AgentVirtualScreenTool.ACTION_SEE,
            AgentVirtualScreenTool.ACTION_TAP,
            AgentVirtualScreenTool.ACTION_SWIPE,
            AgentVirtualScreenTool.ACTION_KEY,
            AgentVirtualScreenTool.ACTION_CLOSE
        )
        val KEYS = setOf("BACK", "HOME", "APP_SWITCH", "ENTER")
        const val MAX_COORDINATE: Long = 100_000
    }
}
