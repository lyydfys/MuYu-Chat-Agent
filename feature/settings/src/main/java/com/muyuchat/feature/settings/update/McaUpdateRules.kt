package com.muyuchat.feature.settings.update

import org.json.JSONObject

/**
 * The update manifest MCA is willing to act on, and the decision made from it.
 *
 * ## Why the parsing is this strict
 *
 * An "in-app update" ends with the system installer running an APK, so every field here is a chance to install something unintended. The rules
 * are deliberately one-sided: anything unexpected is a refusal with a reason, never a best-effort guess. A URL must be https (an update fetched
 * over plain http can be replaced in transit), and the digest must be a full SHA-256, because a truncated or absent digest verifies nothing.
 *
 * ## What this does not do
 *
 * No network, no file system, no notification. This is the contract only: fetch, download and install are separate, and none of them may proceed
 * on a [Decision.Rejected].
 */
data class McaUpdateManifest(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long?
)

/** What the app should do with [manifest] given the version it is running. */
sealed interface McaUpdateDecision {

    /** Nothing to do: the manifest describes the running build or an older one. */
    data object UpToDate : McaUpdateDecision

    /** A newer build is described and every field passed validation. */
    data class Available(val manifest: McaUpdateManifest) : McaUpdateDecision

    /** The manifest cannot be trusted; [reason] is shown to whoever is debugging, not acted on. */
    data class Refused(val reason: String) : McaUpdateDecision
}

object McaUpdateRules {

    private val SHA256 = Regex("^[0-9a-f]{64}$")

    /**
     * Parses [json] into a manifest, or explains why it cannot.
     *
     * `versionCode` must be positive: a zero or negative value would compare as "older than anything", turning a corrupt manifest into a
     * permanent silent no-op that looks like "no update available".
     */
    fun parse(json: String?): Either<McaUpdateManifest> {
        val text = json?.trim()
        if (text.isNullOrEmpty()) return Either.Failed("manifest is empty")
        val object1 = runCatching { JSONObject(text) }.getOrElse { return Either.Failed("manifest is not JSON") }
        val versionCode = object1.optLong("versionCode", -1)
        if (versionCode <= 0) return Either.Failed("versionCode must be positive")
        val versionName = object1.optString("versionName").trim()
        if (versionName.isEmpty()) return Either.Failed("versionName is missing")
        val apkUrl = object1.optString("apkUrl").trim()
        if (!apkUrl.startsWith("https://")) return Either.Failed("apkUrl must be https")
        val sha256 = object1.optString("sha256").trim().lowercase()
        if (!SHA256.matches(sha256)) return Either.Failed("sha256 must be 64 hex characters")
        val size = object1.optLong("sizeBytes", -1)
        return Either.Parsed(
            McaUpdateManifest(
                versionCode = versionCode,
                versionName = versionName,
                apkUrl = apkUrl,
                sha256 = sha256,
                sizeBytes = if (size > 0) size else null
            )
        )
    }

    /** Decides whether [parsed] is worth installing on top of [currentVersionCode]. */
    fun decide(currentVersionCode: Long, parsed: Either<McaUpdateManifest>): McaUpdateDecision {
        return when (parsed) {
            is Either.Failed -> McaUpdateDecision.Refused(parsed.reason)
            is Either.Parsed -> {
                val manifest = parsed.manifest
                if (manifest.versionCode <= currentVersionCode) {
                    McaUpdateDecision.UpToDate
                } else {
                    McaUpdateDecision.Available(manifest)
                }
            }
        }
    }

    /** Convenience for callers that only hold the raw text. */
    fun decide(currentVersionCode: Long, json: String?): McaUpdateDecision =
        decide(currentVersionCode, parse(json))

    /** True when [bytes] hashes to the manifest's digest. Kept here so the check has one implementation. */
    fun digestMatches(expectedSha256: String, actualSha256: String): Boolean =
        SHA256.matches(expectedSha256.lowercase()) && expectedSha256.equals(actualSha256, ignoreCase = true)
}

/** A two-outcome parse, so a refusal carries its reason instead of null-ing out. */
sealed interface Either<out T> {
    data class Parsed<T>(val manifest: T) : Either<T>
    data class Failed(val reason: String) : Either<Nothing>
}
