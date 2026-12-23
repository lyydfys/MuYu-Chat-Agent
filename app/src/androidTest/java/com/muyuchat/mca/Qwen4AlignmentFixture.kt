package com.muyuchat.mca

import org.json.JSONObject
import java.io.File

/** Two frozen GGUF headers over identical Q4_0 tensors. This fixture is instrumentation-only. */
internal object Qwen4AlignmentFixture {
    const val SUSTAIN = "draft-dflash2-radix-q40-sustain"
    const val FIXED = "draft-dflash2-radix-q40-fixed"
    private const val PROTOCOL = 0x48563504L

    data class Asset(val name: String, val size: Long, val sha: String) {
        fun verify(bytes: Long, digest: String) {
            require(bytes == size && digest == sha) { "Unexpected Q4_0 draft for $name" }
        }
    }

    val drafts = mapOf(
        SUSTAIN to Asset(
            "mca-radix-sustain-q4_0.gguf", 233598336L,
            "f737c07fcb6f978aef55e8bea96f90ccbf3eb4025cc8819b011ca7b3e2b79142"
        ),
        FIXED to Asset(
            "mca-radix-fixed-q4_0.gguf", 233598272L,
            "0cb119f4e6f2a143a7c1763fb485827d9858db6b091d815aac7a316038f893f5"
        )
    )

    val indexes = mapOf(
        "indexed" to Asset(
            "tiles-q40-indexed.bin", 330973184L,
            "3fa89b78bec9247e138ba2afc5da43b976854b71814ddd013b4eb93a8e85da49"
        ),
        "full" to Asset(
            "tiles-q40-full.bin", 10570317824L,
            "484409f4395f5d642135c448131bf67c765832f828e21111e5d886c5d39ea0dd"
        )
    )

    fun withIndex(index: Asset, source: File, destination: File, digest: (File) -> String, run: () -> Unit) {
        Qwen4FixtureFile.use(File(source, index.name), destination, index.size, index.sha, digest,
            allowExisting = true) { run() }
    }

    fun verifyDraft(kind: String, native: JSONObject) {
        val timing = native.getJSONObject("decodeTiming")
        val spec = native.getJSONObject("speculative")
        check(timing.getLong("samplerSeed") == 42L)
        check(timing.getBoolean("sustain") == (kind == SUSTAIN))
        check(timing.getBoolean("ioAdaptive") == (kind == SUSTAIN))
        val widths = timing.getJSONArray("widthSteps")
        check(widths.length() == 8 && spec.getBoolean("contextReady") && spec.getLong("acceptedTokens") > 0)
        val steps = spec.getLong("steps")
        val drafted = spec.getLong("draftedTokens")
        val observed = (0..7).sumOf { widths.getLong(it).also { count -> check(count >= 0) } }
        check(steps > 0 && observed in steps..(steps + 1))
        check((0..7).sumOf { widths.getLong(it) * it } == drafted)
        check(drafted + timing.getLong("trimmedTokens") == timing.getLong("proposedTokens"))
        if (kind == SUSTAIN) {
            check(timing.getLong("ioObservations") > 0 && timing.getLong("ioFallbacks") >= 0)
        } else {
            check(timing.getLong("ioObservations") == 0L && timing.getLong("ioFallbacks") == 0L)
        }
    }

    // A requested path that was never used cannot pass alignment, even
    // if HTML renders successfully through a compatible fallback.
    fun verifyExecution(native: JSONObject, indexed: Boolean, budget: Int) {
        val cache = native.getJSONObject("moeCache")
        val verification = cache.getJSONObject("verify")
        check(verification.getLong("protocol") == PROTOCOL)
        for (field in listOf("fusedDown", "grouped", "gdn")) {
            check(verification.getLong(field) > 0) { "Unexercised $field, see verifyReasons" }
        }
        val convs = cache.getLong("draftConvs")
        check(convs > 0 && cache.getLong("draftConvResiduals") in 0L..convs)
        check(cache.getLong("verifyGdnHmx") >= 0)
        val single = cache.getLong("singlePageSubmissions")
        val verify = cache.getLong("verifyPageSubmissions")
        val prefill = cache.getLong("prefillPageSubmissions")
        check(single >= 0 && verify >= 0 && prefill >= 0)
        check(single + verify + prefill == cache.getLong("pageSubmissions"))
        val pages = cache.getJSONArray("layerPages")
        check(pages.length() == 40)
        val count = (0 until pages.length()).fold(0) { total, i ->
            total + pages.getInt(i).also { check(it in 0..3) }
        }
        check(cache.getInt("pageCount") == count && cache.getInt("pageSlots") == 44 * count)
        check(cache.getInt("totalExpertSlots") == cache.getInt("slots") + 44 * count)
        check(cache.getLong("workerSignals") > 0)
        check(cache.getLong("pageGrows") - cache.getLong("pageShrinks") == count.toLong())
        check(cache.getLong("pageBytes") == count * 44L * 1024 * 1024)
        if (budget > 4096) {
            check(verify > 0 && prefill > 0)
            check(cache.getLong("pageSubmissions") > 0 && cache.getLong("pageHits") > 0)
            check(cache.getLong("pageFills") > 0 && cache.getLong("passiveGraphs") > 0)
            check(cache.getLong("pagePeakBytes") >= cache.getLong("pageBytes"))
        } else {
            check(!indexed && count == 0 && cache.getLong("pageSubmissions") == 0L)
            check(cache.getLong("passiveGraphs") == 0L)
        }
        if (indexed) {
            check(cache.getInt("tiledLayers") == 40 && cache.getLong("tiledFaults") == 0L)
            check(cache.getLong("tilePrimed") > 0 && cache.getLong("tileGrouped") > 0)
            check(cache.getLong("tileReads") >= cache.getLong("tileGrouped"))
        }
    }
}
