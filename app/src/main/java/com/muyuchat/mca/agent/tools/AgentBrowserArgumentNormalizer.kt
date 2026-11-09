package com.muyuchat.mca.agent.tools

import com.muyuchat.core.agent.contract.AgentToolDescriptor
import com.muyuchat.mca.agent.security.AgentArgValue
import com.muyuchat.mca.agent.security.AgentArgumentNormalization
import com.muyuchat.mca.agent.security.AgentArgumentsParse
import com.muyuchat.mca.agent.security.AgentCanonicalJson
import com.muyuchat.mca.agent.security.AgentSecurityErrors
import com.muyuchat.mca.agent.security.AgentToolArgumentNormalizer

/**
 * Freeze-time normalizer for the `browser` tool.
 *
 * The browser tool is the first built-in whose arguments must stay a flat object while the browser
 * module's parser expects `{op, args:{…}}`. This normalizer is the boundary: it validates the flat
 * model-facing shape (exactly one `action`, only that action's own fields, only scalar values) and
 * emits the canonical flat document [AgentBrowserTool] later wraps into the protocol envelope.
 *
 * It deliberately does not re-implement the browser's own rules (URL policy, ref shape, tab ids):
 * those live in `DshBrowserCallParser` and run at execution time against the canonical bytes. What
 * is enforced here is the part freeze requires — that the bytes are canonical and scopeable.
 */
class AgentBrowserArgumentNormalizer : AgentToolArgumentNormalizer {

    override fun normalize(
        descriptor: AgentToolDescriptor,
        rawArgumentsJson: String
    ): AgentArgumentNormalization {
        if (descriptor.toolKey != AGENT_BROWSER_TOOL_KEY) {
            return AgentArgumentNormalization.Rejected(AgentSecurityErrors.toolNotRegistered())
        }
        val fields = when (val parsed = AgentCanonicalJson.parseArguments(rawArgumentsJson)) {
            is AgentArgumentsParse.Parsed -> parsed.fields
            is AgentArgumentsParse.Rejected -> return AgentArgumentNormalization.Rejected(parsed.error)
        }
        val action = (fields[ACTION] as? AgentArgValue.Text)?.value?.trim()?.lowercase()
            ?.takeIf { it in ACTIONS }
            ?: return reject("browser needs one of: ${ACTIONS.joinToString(", ")}.")
        val allowed = ALLOWED_FIELDS.getValue(action)
        val unknown = fields.keys - allowed
        if (unknown.isNotEmpty()) {
            return reject("browser $action does not accept ${unknown.joinToString(", ")}.")
        }
        val normalized = linkedMapOf<String, AgentArgValue>(ACTION to AgentArgValue.Text(action))
        fields.forEach { (key, value) ->
            if (key == ACTION) return@forEach
            if (value is AgentArgValue.ListValue) {
                return reject("browser $key must be a single value, not a list.")
            }
            normalized[key] = value
        }
        return AgentArgumentNormalization.Normalized(
            normalizedArgumentsJson = AgentCanonicalJson.writeObject(normalized),
            logicalPaths = emptyList(),
            expectedOldHash = null
        )
    }

    private fun reject(message: String): AgentArgumentNormalization =
        AgentArgumentNormalization.Rejected(AgentSecurityErrors.invalidArguments(message))

    private companion object {
        const val ACTION = "action"

        val ACTIONS: Set<String> = setOf(
            "open", "snapshot", "find", "click", "type", "read", "scroll", "nav",
            "tabs_list", "tabs_new", "tabs_switch", "tabs_close"
        )

        /** Mirror of the schema, per action, so an irrelevant field is refused before freeze. */
        val ALLOWED_FIELDS: Map<String, Set<String>> = mapOf(
            "open" to setOf(ACTION, "url", "newTab", "timeoutMillis"),
            "snapshot" to setOf(ACTION, "since", "includeText", "timeoutMillis"),
            "find" to setOf(ACTION, "query", "role", "limit", "timeoutMillis"),
            "click" to setOf(ACTION, "ref", "tabId", "timeoutMillis"),
            "type" to setOf(ACTION, "ref", "text", "replace", "tabId", "timeoutMillis"),
            "read" to setOf(ACTION, "ref", "tabId", "timeoutMillis"),
            "scroll" to setOf(ACTION, "direction", "amount", "timeoutMillis"),
            "nav" to setOf(ACTION, "navOp", "timeoutMillis"),
            "tabs_list" to setOf(ACTION, "timeoutMillis"),
            "tabs_new" to setOf(ACTION, "url", "front", "tabId", "timeoutMillis"),
            "tabs_switch" to setOf(ACTION, "tabId", "timeoutMillis"),
            "tabs_close" to setOf(ACTION, "tabId", "timeoutMillis")
        )
    }
}
