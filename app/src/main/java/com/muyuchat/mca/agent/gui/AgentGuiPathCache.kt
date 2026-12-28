package com.muyuchat.mca.agent.gui

import com.muyuchat.core.dsh.a11y.policy.A11yNode
import com.muyuchat.mca.agent.tools.AgentScreenTargetResolver
import com.muyuchat.mca.agent.tools.ScreenTarget
import com.muyuchat.mca.agent.tools.TargetResolutionResult
import java.util.Locale

/** Composite lookup key for safe local GUI action-path reuse. */
data class CachedGuiPathKey(
    val appPackage: String,
    val appVersionCode: Long,
    val goalIntentKey: String,
    val pageSignature: String
)

/**
 * Non-sensitive cached navigation edge.
 *
 * Never stores passwords, OTPs, chat bodies, account secrets, auth grants, coordinates, or
 * committed external writes.
 */
data class CachedGuiPathEntry(
    val appPackage: String,
    val appVersionCode: Long,
    val goalIntentKey: String,
    val pageSignature: String,
    val controlSemanticDesc: String,
    val actionKind: String,
    val nextPageSignature: String,
    val verifiedCount: Int,
    val lastVerifiedAtMillis: Long = 0L
) {
    val key: CachedGuiPathKey
        get() = CachedGuiPathKey(appPackage, appVersionCode, goalIntentKey, pageSignature)
}

/** Optional pluggable persistence boundary for [AgentGuiPathCache]. */
interface AgentGuiPathCacheStorage {
    fun load(): List<CachedGuiPathEntry>
    fun save(entries: List<CachedGuiPathEntry>)
}

/**
 * Safe, bounded LRU cache of verified non-sensitive GUI navigation edges.
 *
 * Every reuse re-checks package, version code, page structure signature, control semantics (must
 * resolve uniquely to a non-password, non-redacted node), and current permission state. Version
 * upgrades, layout drift, or revocation automatically invalidate affected entries.
 */
class AgentGuiPathCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val storage: AgentGuiPathCacheStorage? = null
) {
    private val lock = Any()
    private val entries = object : LinkedHashMap<CachedGuiPathKey, CachedGuiPathEntry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CachedGuiPathKey, CachedGuiPathEntry>?): Boolean =
            size > maxEntries
    }

    init {
        require(maxEntries >= 4) { "maxEntries must be at least 4" }
        storage?.load()?.forEach { candidate ->
            if (isSafeEntryShape(candidate)) {
                entries[candidate.key] = candidate
            }
        }
    }

    /** Records a verified edge if and only if it passes all safety and privacy invariants. */
    fun put(
        appPackage: String,
        appVersionCode: Long,
        goalIntentKey: String,
        pageSignature: String,
        controlSemanticDesc: String,
        actionKind: String,
        nextPageSignature: String,
        targetNode: A11yNode?,
        isSideEffecting: Boolean,
        permissionGranted: Boolean,
        hasSensitiveContent: Boolean = false,
        nowMillis: Long = 0L
    ): Boolean {
        if (isSideEffecting || !permissionGranted || hasSensitiveContent) return false
        if (targetNode != null && (targetNode.password || targetNode.redacted)) return false
        val normalizedAction = actionKind.trim().lowercase(Locale.ROOT)
        if (normalizedAction !in CACHEABLE_ACTION_KINDS) return false

        val cleanDesc = controlSemanticDesc.trim()
        val cleanIntent = goalIntentKey.trim()
        val cleanPkg = appPackage.trim()
        val cleanFrom = pageSignature.trim()
        val cleanTo = nextPageSignature.trim()
        if (cleanPkg.isEmpty() || cleanIntent.isEmpty() || cleanFrom.isEmpty() ||
            cleanTo.isEmpty() || cleanDesc.isEmpty()
        ) {
            return false
        }
        if (containsSensitiveHint(cleanDesc) || containsSensitiveHint(cleanIntent)) return false

        val key = CachedGuiPathKey(cleanPkg, appVersionCode, cleanIntent, cleanFrom)
        val updated = synchronized(lock) {
            val existing = entries[key]
            val nextCount = if (existing != null &&
                existing.controlSemanticDesc == cleanDesc &&
                existing.nextPageSignature == cleanTo
            ) {
                existing.verifiedCount + 1
            } else {
                1
            }
            CachedGuiPathEntry(
                appPackage = cleanPkg,
                appVersionCode = appVersionCode,
                goalIntentKey = cleanIntent,
                pageSignature = cleanFrom,
                controlSemanticDesc = cleanDesc,
                actionKind = normalizedAction,
                nextPageSignature = cleanTo,
                verifiedCount = nextCount,
                lastVerifiedAtMillis = nowMillis
            ).also {
                entries[key] = it
                persistLocked()
            }
        }
        return updated.verifiedCount >= 1
    }

    /**
     * Looks up a reusable path after re-verifying package, version, page structure, control
     * semantics, and permission. Automatically drops stale version entries and drifted controls.
     */
    fun lookup(
        appPackage: String,
        appVersionCode: Long,
        goalIntentKey: String,
        pageSignature: String,
        currentNodes: List<A11yNode>,
        permissionGranted: Boolean
    ): CachedGuiPathEntry? {
        if (!permissionGranted) return null
        val cleanPkg = appPackage.trim()
        val cleanIntent = goalIntentKey.trim()
        val cleanSig = pageSignature.trim()
        if (cleanPkg.isEmpty() || cleanIntent.isEmpty() || cleanSig.isEmpty()) return null

        val candidate = synchronized(lock) {
            // Auto-invalidate any cached entries for this package/intent from an older/different app version.
            val staleVersionKeys = entries.keys.filter {
                it.appPackage == cleanPkg &&
                    it.goalIntentKey == cleanIntent &&
                    it.appVersionCode != appVersionCode
            }
            if (staleVersionKeys.isNotEmpty()) {
                staleVersionKeys.forEach(entries::remove)
                persistLocked()
            }
            entries[CachedGuiPathKey(cleanPkg, appVersionCode, cleanIntent, cleanSig)]
        } ?: return null

        // Re-verify control semantics against the live tree before returning.
        val resolution = AgentScreenTargetResolver.disambiguate(
            ScreenTarget(
                byText = listOf(candidate.controlSemanticDesc),
                byDescription = listOf(candidate.controlSemanticDesc)
            ),
            currentNodes
        )
        return when (resolution) {
            is TargetResolutionResult.Unique -> {
                val node = resolution.candidate.node
                if (node.password || node.redacted) {
                    invalidateKey(candidate.key)
                    null
                } else {
                    candidate
                }
            }
            else -> {
                // Layout drift or ambiguity invalidates the cached path immediately.
                invalidateKey(candidate.key)
                null
            }
        }
    }

    fun invalidatePackage(appPackage: String) {
        val clean = appPackage.trim()
        if (clean.isEmpty()) return
        synchronized(lock) {
            val changed = entries.keys.removeAll { it.appPackage == clean }
            if (changed) persistLocked()
        }
    }

    fun invalidateOnLayoutDrift(appPackage: String, goalIntentKey: String, pageSignature: String) {
        synchronized(lock) {
            val changed = entries.keys.removeAll {
                it.appPackage == appPackage.trim() &&
                    it.goalIntentKey == goalIntentKey.trim() &&
                    it.pageSignature == pageSignature.trim()
            }
            if (changed) persistLocked()
        }
    }

    fun invalidateAll() {
        synchronized(lock) {
            if (entries.isNotEmpty()) {
                entries.clear()
                persistLocked()
            }
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }

    private fun invalidateKey(key: CachedGuiPathKey) {
        synchronized(lock) {
            if (entries.remove(key) != null) persistLocked()
        }
    }

    private fun persistLocked() {
        storage?.save(entries.values.toList())
    }

    private fun isSafeEntryShape(entry: CachedGuiPathEntry): Boolean =
        entry.appPackage.isNotBlank() &&
            entry.goalIntentKey.isNotBlank() &&
            entry.pageSignature.isNotBlank() &&
            entry.controlSemanticDesc.isNotBlank() &&
            entry.nextPageSignature.isNotBlank() &&
            entry.actionKind.trim().lowercase(Locale.ROOT) in CACHEABLE_ACTION_KINDS &&
            entry.verifiedCount >= 1 &&
            !containsSensitiveHint(entry.controlSemanticDesc) &&
            !containsSensitiveHint(entry.goalIntentKey)

    private fun containsSensitiveHint(value: String): Boolean {
        val lower = value.lowercase(Locale.ROOT)
        return SENSITIVE_KEYWORDS.any { lower.contains(it) }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 128

        private val CACHEABLE_ACTION_KINDS = setOf("tap", "launch", "scroll", "back")

        private val SENSITIVE_KEYWORDS = listOf(
            "password", "passwd", "otp", "pin", "cvv", "secret", "token", "bearer",
            "apikey", "api_key", "bank", "card", "payment", "transfer", "credit",
            "密码", "口令", "验证码", "银行卡", "支付", "付款", "转账", "聊天记录", "私信", "授权"
        )
    }
}
