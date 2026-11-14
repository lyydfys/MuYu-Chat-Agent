package com.muyuchat.core.dsh.runtime.nativeslot

import org.json.JSONArray
import org.json.JSONObject

/**
 * Native-slot contract, Android half.
 *
 * The official kernel has no native-slot concept, so both sides implement the rules in `_shared/native-slot.mjs`. These functions are
 * the Kotlin mirror: the same id grammar, the same bounds, the same refusal of duplicates, and a canonical serialisation. The web bundle
 * carries its own inlined copy for the same reason this one exists - neither side can import the other - so a parity test in the JS tree
 * and this suite keep the rules honest.
 *
 * Refusals are typed rather than boolean: a slot that cannot be rendered should say why, because "the slot did not appear" is the least
 * debuggable failure there is.
 */
object NativeSlotContract {

    const val VERSION = 1
    const val MAX_SLOTS = 16
    const val MAX_ID_CHARS = 64
    const val MAX_TITLE_CHARS = 64
    const val MAX_PAYLOAD_BYTES = 8192

    /** Lower-case kebab only: the same string must be safe as an Android view tag, a CSS attribute value and a JSON key. */
    private val ID_PATTERN = Regex("^[a-z][a-z0-9-]*$")

    data class Slot(val id: String, val title: String, val surface: String, val order: Int)

    /** One callback from the native side: the only action that exists is `activate`. */
    data class Callback(val id: String, val payload: String?)

    sealed class Failure(val code: String, val detail: String) {
        class Shape(detail: String) : Failure("SHAPE", detail)
        class BadId(detail: String) : Failure("ID", detail)
        class BadTitle(detail: String) : Failure("TITLE", detail)
        class BadSurface(detail: String) : Failure("SURFACE", detail)
        class Duplicate(id: String) : Failure("DUPLICATE", id)
        class TooMany(count: Int) : Failure("TOO_MANY", count.toString())
        class Version(value: String) : Failure("VERSION", value)
        class BadAction(value: String) : Failure("ACTION", value)
        class Payload(detail: String) : Failure("PAYLOAD", detail)
    }

    sealed class Parsed<out T> {
        data class Ok<T>(val value: T) : Parsed<T>()
        data class Rejected(val failure: Failure) : Parsed<Nothing>()
    }

    fun normaliseSlot(id: String?, title: String?, surface: String?, order: Int?): Parsed<Slot> {
        val cleanId = id?.trim().orEmpty()
        if (!ID_PATTERN.matches(cleanId) || cleanId.length > MAX_ID_CHARS) {
            return Parsed.Rejected(Failure.BadId(cleanId.take(80)))
        }
        val cleanTitle = title?.trim().orEmpty()
        if (cleanTitle.isEmpty()) return Parsed.Rejected(Failure.BadTitle("empty"))
        if (cleanTitle.length > MAX_TITLE_CHARS) {
            return Parsed.Rejected(Failure.BadTitle(cleanTitle.length.toString()))
        }
        val cleanSurface = surface?.trim().orEmpty()
        if (cleanSurface.isEmpty()) return Parsed.Rejected(Failure.BadSurface("empty"))
        return Parsed.Ok(Slot(cleanId, cleanTitle, cleanSurface, order ?: 0))
    }

    /**
     * Parses the serialised form published by the web half (`{"v":1,"slots":[…]}`).
     *
     * Order is normalised the same way the web side normalises it, so both renderers show the same sequence without coordinating.
     */
    fun parseSlots(text: String?): Parsed<List<Slot>> {
        if (text == null) return Parsed.Rejected(Failure.Shape("null"))
        if (text.length > MAX_PAYLOAD_BYTES * MAX_SLOTS) {
            return Parsed.Rejected(Failure.Shape("too large: " + text.length))
        }
        val root = runCatching { JSONObject(text) }.getOrNull()
            ?: return Parsed.Rejected(Failure.Shape("not JSON"))
        val version = root.optInt("v", -1)
        if (version != VERSION) return Parsed.Rejected(Failure.Version(version.toString()))
        val array = root.optJSONArray("slots") ?: return Parsed.Rejected(Failure.Shape("no slots"))
        if (array.length() > MAX_SLOTS) return Parsed.Rejected(Failure.TooMany(array.length()))

        val seen = HashSet<String>()
        val slots = ArrayList<Slot>(array.length())
        for (index in 0 until array.length()) {
            val entry = array.optJSONObject(index) ?: return Parsed.Rejected(Failure.Shape("slot $index"))
            val parsed = normaliseSlot(
                entry.optString("id", null),
                entry.optString("title", null),
                entry.optString("surface", null),
                if (entry.has("order")) entry.optInt("order") else null
            )
            when (parsed) {
                is Parsed.Rejected -> return parsed
                is Parsed.Ok -> {
                    if (!seen.add(parsed.value.id)) return Parsed.Rejected(Failure.Duplicate(parsed.value.id))
                    slots += parsed.value
                }
            }
        }
        slots.sortWith(compareBy({ it.order }, { it.id }))
        return Parsed.Ok(slots)
    }

    /** Serialises the list back in canonical form, for caching on the native side or echoing to the page. */
    fun serialiseSlots(slots: List<Slot>): String {
        val canonical = slots.sortedWith(compareBy({ it.order }, { it.id }))
        val array = JSONArray()
        canonical.forEach { slot ->
            array.put(
                JSONObject()
                    .put("id", slot.id)
                    .put("title", slot.title)
                    .put("surface", slot.surface)
                    .put("order", slot.order)
            )
        }
        return JSONObject().put("v", VERSION).put("slots", array).toString()
    }

    /** Builds the callback the web half will validate; anything other than `activate` is not representable. */
    fun buildCallback(id: String, payloadJson: String? = null): Parsed<String> {
        val cleanId = id.trim()
        if (!ID_PATTERN.matches(cleanId)) return Parsed.Rejected(Failure.BadId(cleanId.take(80)))
        if (payloadJson != null) {
            if (payloadJson.length > MAX_PAYLOAD_BYTES) {
                return Parsed.Rejected(Failure.Payload("too large: " + payloadJson.length))
            }
            runCatching { JSONObject(payloadJson) }.getOrNull()
                ?: return Parsed.Rejected(Failure.Payload("not an object"))
        }
        val callback = JSONObject()
            .put("v", VERSION)
            .put("id", cleanId)
            .put("action", "activate")
        if (payloadJson != null) callback.put("payload", JSONObject(payloadJson))
        return Parsed.Ok(callback.toString())
    }

    /** Parses a callback coming from the native side, for the case where the native host is the source rather than the sink. */
    fun parseCallback(text: String?): Parsed<Callback> {
        if (text == null) return Parsed.Rejected(Failure.Shape("null"))
        if (text.length > MAX_PAYLOAD_BYTES) return Parsed.Rejected(Failure.Payload("too large: " + text.length))
        val root = runCatching { JSONObject(text) }.getOrNull()
            ?: return Parsed.Rejected(Failure.Shape("not JSON"))
        val id = root.optString("id", "").trim()
        if (!ID_PATTERN.matches(id)) return Parsed.Rejected(Failure.BadId(id.take(80)))
        val action = root.optString("action", "").trim()
        if (action != "activate") return Parsed.Rejected(Failure.BadAction(action.take(32)))
        val payload = if (root.has("payload")) root.optJSONObject("payload")?.toString() else null
        if (root.has("payload") && payload == null) {
            return Parsed.Rejected(Failure.Payload("not an object"))
        }
        return Parsed.Ok(Callback(id, payload))
    }
}
