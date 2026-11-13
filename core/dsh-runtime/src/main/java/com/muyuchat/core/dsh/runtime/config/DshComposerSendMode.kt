package com.muyuchat.core.dsh.runtime.config

/**
 * What the user asked the composer to do with a message typed while an agent turn is running.
 *
 * These three states are MCA product vocabulary, not official DSH vocabulary. [INTERJECT] steers
 * the running turn with the new message; [QUEUE] lets the message wait for the next turn;
 * [INTERRUPT] stops the running turn and then sends the message. An enum is used instead of a
 * free-form string because every call site is a delivery decision: a typo'd string would silently
 * degrade into "queue" at the official boundary, while a wrong "steer" would change semantics.
 */
enum class DshSendIntent {
    INTERJECT,
    QUEUE,
    INTERRUPT
}

/**
 * One intent projected onto the only delivery surface the official DSH actually has.
 *
 * [officialValue] is one of [DshComposerSendModes.OFFICIAL_BUSY_ENTER_VALUES], or `null` when the
 * official surface cannot express the intent at all. [requiresManagedInterrupt] marks the intents a
 * future composer plugin must implement itself. The two facts are kept apart on purpose: a caller
 * that reads only a string would turn an unsupported intent into a silent default, which is exactly
 * the fake capability this file exists to prevent.
 *
 * [reason] is ASCII diagnostic prose (logs and maintenance tooling), never a user-facing string.
 */
data class DshBusyEnterProjection(
    val officialValue: String?,
    val requiresManagedInterrupt: Boolean,
    val reason: String
)

/**
 * Projects [DshSendIntent] onto the official DSH `ui-conversation` -> `busyEnter` user setting.
 *
 * Measured on the pinned payload (2026-11-11: `dshhome/settings.yaml` and
 * `@deepseek-ai/dsh-client-ui-conversation/lib/index.js`):
 *
 * - `busyEnter` is a **user-settings field** of namespace `ui-conversation`, declared `.volatile()`
 *   in the plugin schema; the accepted values are exactly `["queue", "steer"]` and the shipped
 *   default is `"queue"`;
 * - the official UI already ships the whole two-state control, so MCA does not need to build one.
 *   `dsh-client-ui-conversation/lib/client.js` carries the shipped copy verbatim:
 *   `settings.enter.title` = "繁忙时的发送行为", `settings.enter.queue` = "排队发送",
 *   `settings.enter.steer` = "插话发送", and the composer's send label follows the mode
 *   (`input.send.queue` / `input.send.steer`);
 * - **the durable write is NOT a `settings.yaml` file.** Measured 2026-11-11 in
 *   `@deepseek-ai/dsh-settings/lib/index.js`: `importLegacyDocument()` renames the legacy
 *   `settings.yaml` to `settings.yaml.imported` on first boot and then applies each section through
 *   `update()`, and the live path is `ComposerSubmissionPolicy.setBusyEnter` ->
 *   `host.set(BUSY_ENTER_FIELD, behavior)` on the composition form. On device the home directory
 *   holds only `settings.yaml.imported`, so writing `settings.yaml` afterwards reaches nothing.
 *   [settingsEntry] is therefore a *fixture* of the legacy document shape, not a live write path;
 * - it is **not** a `cordis.patch.yml` row either: `DshOverlayComposer` / `DshGatewayConfigSeeder`
 *   contain no `busyEnter` occurrence;
 * - the official has **no third value** that interrupts a running turn: `interrupt` and `abort`
 *   appear in the shipped client, but there is no stop-then-send label or API anywhere.
 *   "Interrupt and send" is a dsh-Go product interaction, so it must not be invented as an
 *   official token.
 *
 * Hence the role of this file: map intent onto a setting MCA does not author, and report the part
 * the official cannot do instead of faking it.
 */
object DshComposerSendModes {

    /** Settings namespace owned by the official conversation plugin. */
    const val SETTINGS_NAMESPACE: String = "ui-conversation"

    /** Field carrying the delivery mode for plain Enter while an agent turn is running. */
    const val SETTINGS_FIELD: String = "busyEnter"

    /**
     * The complete accepted-value set, in official order.
     *
     * Pinned exactly so a future "interrupt" token cannot be slipped in quietly: adding one would
     * be an MCA invention the official plugin rejects at the settings boundary.
     */
    val OFFICIAL_BUSY_ENTER_VALUES: List<String> = listOf("queue", "steer")

    /** The official default. MCA neither owns nor overrides it. */
    const val DEFAULT_OFFICIAL_VALUE: String = "queue"

    /**
     * The honest projection of [intent].
     *
     * [DshSendIntent.INTERRUPT] yields `officialValue = null` with `requiresManagedInterrupt = true`
     * because no official `busyEnter` value interrupts a running turn. Projecting it onto `"steer"`
     * or `"queue"` would claim a behaviour the official does not have; the flag is the
     * machine-checkable statement that a composer plugin still owes that behaviour.
     */
    fun project(intent: DshSendIntent): DshBusyEnterProjection = when (intent) {
        DshSendIntent.INTERJECT -> DshBusyEnterProjection(
            officialValue = "steer",
            requiresManagedInterrupt = false,
            reason = "official busyEnter=steer expresses this"
        )

        DshSendIntent.QUEUE -> DshBusyEnterProjection(
            officialValue = "queue",
            requiresManagedInterrupt = false,
            reason = "official busyEnter=queue expresses this"
        )

        DshSendIntent.INTERRUPT -> DshBusyEnterProjection(
            officialValue = null,
            requiresManagedInterrupt = true,
            reason = "no official busyEnter value interrupts a running turn; a composer plugin must add it"
        )
    }

    /**
     * The intent an official settings value stands for.
     *
     * Absent (`null`), empty and unrecognised values all map to [DshSendIntent.QUEUE] because that
     * is the official default and because guessing is asymmetric: a wrongly guessed "queue" merely
     * queues a message for the next turn, while a wrongly guessed [DshSendIntent.INTERJECT] would
     * steer a running turn with text the user meant as its own turn. Matching is exact and
     * case-sensitive, so `"STEER"` is *not* `steer`, and an unknown value is never promoted to
     * interject.
     */
    fun fromOfficial(value: String?): DshSendIntent = when (value) {
        "steer" -> DshSendIntent.INTERJECT
        // Everything else, including the official "queue" and every unknown token, is the queue
        // default: an unrecognised value must not be upgraded to a stronger behaviour.
        else -> DshSendIntent.QUEUE
    }

    /**
     * The `ui-conversation` fragment of the **user settings document** (`settings.yaml`) for [value].
     *
     * Why a settings fragment and not an overlay row: `busyEnter` is a volatile user-settings field,
     * so the documented way to set it is a namespace entry in `settings.yaml`, which is exactly the
     * shape the shipped template uses. A `cordis.patch.yml` row (`- id: ui-conversation` plus a
     * `config:` block) is a different document layer and would not reach this field.
     *
     * Rendering is fail-closed: [value] must be one of [OFFICIAL_BUSY_ENTER_VALUES], otherwise this
     * throws [IllegalArgumentException] instead of writing a configuration the official plugin does
     * not accept, or substituting the default behind the caller's back. `null` is rejected like any
     * other non-official value, so an unrepresentable intent ([DshSendIntent.INTERRUPT]) cannot be
     * persisted as if it were expressible.
     *
     * The token is emitted as a bare (plain, unquoted) scalar, mirroring the official template
     * byte-for-byte: `dshhome/settings.yaml` in the pinned payload writes
     *
     * ```yaml
     * ui-conversation:
     *   busyEnter: steer
     * ```
     *
     * so a quoted `'steer'` would parse to the same value while differing in bytes, and any consumer
     * that byte-compares (or a future writer that diffs against the template) would read it as drift.
     * One value keeps exactly one representation here.
     *
     * The unquoted form is safe only because of the guard above it: [value] must come from the closed
     * [OFFICIAL_BUSY_ENTER_VALUES] set, whose members are plain ASCII lowercase words with no YAML
     * indicator, leading/trailing space or newline. A tab, a non-ASCII byte or any other token is
     * refused before it can reach the line, so no caller can inject document structure through it.
     */
    fun settingsEntry(value: String?): String {
        // Explicit null check instead of a smart cast: the rejected token is echoed verbatim into the
        // message, so a caller debugging "interrupt" sees exactly what was refused.
        if (value == null || value !in OFFICIAL_BUSY_ENTER_VALUES) {
            throw IllegalArgumentException(
                "not an official $SETTINGS_NAMESPACE setting: $SETTINGS_FIELD=$value"
            )
        }
        // Fail-closed on any byte that could add YAML structure. The closed value set already rules
        // this out, so the guard exists to keep the invariant true if the set ever changes.
        for (char in value) {
            require(char.code == 0x20 || char.code in 0x21..0x7E) {
                "non-ASCII-printable character in $SETTINGS_NAMESPACE setting: ${char.code}"
            }
        }
        // Bare scalar, and the two-space indent, both exactly as the official template renders
        // them; the closed value set above is what makes the unquoted form safe.
        return buildString {
            appendLine("$SETTINGS_NAMESPACE:")
            appendLine("  $SETTINGS_FIELD: $value")
        }
    }
}
