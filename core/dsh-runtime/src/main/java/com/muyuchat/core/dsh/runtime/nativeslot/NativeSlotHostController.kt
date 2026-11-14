package com.muyuchat.core.dsh.runtime.nativeslot

/**
 * Host-side state for native slots: what the renderer should show, and what it should send back.
 *
 * Deliberately free of Android types. The interesting behaviour here is not drawing - it is deciding what to render when the published
 * list is late, malformed, or changes, and refusing to emit a callback the web half would reject. All of that is JVM-testable, which is
 * the only way it gets tested at all.
 */
class NativeSlotHostController {

    /** A slot ready to render. [enabled] is false while a previous activation is still in flight. */
    data class Item(val id: String, val title: String, val surface: String, val order: Int, val enabled: Boolean)

    /** What the renderer shows, plus why it is empty when it is. */
    data class Model(val items: List<Item>, val reason: String?)

    private var slots: List<NativeSlotContract.Slot> = emptyList()
    private val inFlight = HashSet<String>()
    private var lastFailure: NativeSlotContract.Failure? = null

    /** True once a valid list has been accepted; a late or broken payload never clears a good list. */
    val hasSlots: Boolean get() = slots.isNotEmpty()

    /** Applies a published payload. Returns the new model so a caller can render from the return value directly. */
    fun applyPublished(text: String?): Model = when (val parsed = NativeSlotContract.parseSlots(text)) {
        is NativeSlotContract.Parsed.Ok -> {
            // An empty list is a valid instruction to show nothing; a rejected one is not, and leaves the previous list in place.
            slots = parsed.value
            lastFailure = null
            model()
        }
        is NativeSlotContract.Parsed.Rejected -> {
            lastFailure = parsed.failure
            model()
        }
    }

    /** Marks a slot busy so a double tap cannot produce two callbacks. */
    fun beginActivation(id: String): Boolean {
        if (slots.none { it.id == id }) return false
        return inFlight.add(id)
    }

    /** Clears the busy marker, whatever the outcome was. */
    fun endActivation(id: String) {
        inFlight.remove(id)
    }

    /**
     * The callback JSON for a slot, or null when it must not be sent.
     *
     * Refusing here rather than at the web half keeps the failure next to its cause: a rejected callback there would only show up as a
     * missing activation with no explanation.
     */
    fun callbackFor(id: String, payloadJson: String? = null): String? =
        when (val built = NativeSlotContract.buildCallback(id, payloadJson)) {
            is NativeSlotContract.Parsed.Ok -> built.value
            is NativeSlotContract.Parsed.Rejected -> {
                lastFailure = built.failure
                null
            }
        }

    fun model(): Model = Model(
        items = slots.map { Item(it.id, it.title, it.surface, it.order, enabled = it.id !in inFlight) },
        reason = when {
            slots.isNotEmpty() -> null
            lastFailure != null -> (lastFailure as NativeSlotContract.Failure).code
            else -> "awaiting-publication"
        }
    )

    /** The last rejection, for diagnostics; null after a good payload. */
    fun lastFailureCode(): String? = lastFailure?.code
}
