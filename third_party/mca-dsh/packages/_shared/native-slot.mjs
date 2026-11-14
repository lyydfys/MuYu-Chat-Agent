/**
 * Native slot contract for MCA ⇄ DSH.
 *
 * The official kernel has no native-slot concept (measured: 0 hits for `nativeSlot` / `native-slot` across 7204 modules), so the
 * two halves have to agree on a description this file owns. Keeping it dependency-free and pure is deliberate: the Android side
 * and the web side must be able to disagree about rendering without ever disagreeing about what a slot IS.
 *
 * A declaration is intentionally tiny. It names a slot, gives it a human title and an order, and says which surface it belongs
 * to. Everything about appearance belongs to the renderer; everything about behaviour belongs to the callback protocol below.
 */

export const NATIVE_SLOT_VERSION = 1;

export const NATIVE_SLOT_LIMITS = Object.freeze({
  maxSlots: 16,
  maxIdChars: 64,
  maxTitleChars: 64,
  maxPayloadBytes: 8192
});

/** Raised for a declaration or callback that violates the contract, with a stable code for the caller. */
export class NativeSlotError extends Error {
  constructor(code, detail) {
    super(code + (detail ? ": " + detail : ""));
    this.name = "NativeSlotError";
    this.code = code;
  }
}

function fail(code, detail) {
  throw new NativeSlotError(code, detail);
}

const ID_PATTERN = /^[a-z][a-z0-9-]*$/;

/**
 * Validates one slot declaration.
 *
 * `id` is restricted to lower-case kebab so the same string is safe as an Android view tag, a CSS attribute value and a JSON key -
 * a contract that only works in one of those places is a contract that breaks quietly in the others.
 */
export function normaliseNativeSlot(input) {
  if (input === null || typeof input !== "object") fail("SLOT_SHAPE", "not an object");

  const id = typeof input.id === "string" ? input.id.trim() : "";
  if (!ID_PATTERN.test(id)) fail("SLOT_ID", JSON.stringify(id).slice(0, 80));
  if (id.length > NATIVE_SLOT_LIMITS.maxIdChars) fail("SLOT_ID_TOO_LONG", String(id.length));

  const title = typeof input.title === "string" ? input.title.trim() : "";
  if (title.length === 0) fail("SLOT_TITLE", "empty");
  if (title.length > NATIVE_SLOT_LIMITS.maxTitleChars) fail("SLOT_TITLE_TOO_LONG", String(title.length));

  const surface = typeof input.surface === "string" ? input.surface.trim() : "";
  if (surface.length === 0) fail("SLOT_SURFACE", "empty");

  const order = Number.isInteger(input.order) ? input.order : 0;

  return Object.freeze({ v: NATIVE_SLOT_VERSION, id, title, surface, order });
}

/** Validates a whole declaration list, rejecting duplicates instead of silently picking one. */
export function normaliseNativeSlots(input) {
  if (!Array.isArray(input)) fail("SLOTS_SHAPE", "not an array");
  if (input.length > NATIVE_SLOT_LIMITS.maxSlots) fail("SLOTS_TOO_MANY", String(input.length));

  const seen = new Set();
  const slots = [];
  for (const raw of input) {
    const slot = normaliseNativeSlot(raw);
    if (seen.has(slot.id)) fail("SLOT_DUPLICATE", slot.id);
    seen.add(slot.id);
    slots.push(slot);
  }
  // Stable order so two renderers that both sort agree without coordinating.
  slots.sort((a, b) => (a.order - b.order) || a.id.localeCompare(b.id));
  return Object.freeze(slots);
}

/**
 * Serialises the declaration list for transport to the native side.
 *
 * Canonical and minified: the native half parses this, and a byte-stable form lets both sides cache on it.
 */
export function serialiseNativeSlots(slots) {
  const canonical = normaliseNativeSlots(slots);
  return JSON.stringify({
    v: NATIVE_SLOT_VERSION,
    slots: canonical.map((slot) => ({ id: slot.id, title: slot.title, surface: slot.surface, order: slot.order }))
  });
}

/** Parses and re-validates what arrived from the other side. */
export function parseNativeSlots(text) {
  if (typeof text !== "string") fail("SLOTS_SHAPE", "not text");
  if (text.length > NATIVE_SLOT_LIMITS.maxPayloadBytes) fail("SLOTS_TOO_LARGE", String(text.length));
  let raw;
  try {
    raw = JSON.parse(text);
  } catch {
    fail("SLOTS_JSON", "not JSON");
  }
  if (raw === null || typeof raw !== "object") fail("SLOTS_SHAPE", "not an object");
  if (raw.v !== NATIVE_SLOT_VERSION) fail("SLOTS_VERSION", String(raw.v));
  return normaliseNativeSlots(raw.slots);
}

/**
 * Validates a callback from the native side.
 *
 * The only thing a slot may send back is "this slot was activated, here is a small payload". Everything else - layout, styling,
 * arbitrary intents - stays on whichever side owns it, so a malformed or hostile callback can do nothing but be rejected.
 */
export function normaliseNativeCallback(input) {
  if (input === null || typeof input !== "object") fail("CALLBACK_SHAPE", "not an object");

  const id = typeof input.id === "string" ? input.id.trim() : "";
  if (!ID_PATTERN.test(id)) fail("CALLBACK_ID", JSON.stringify(id).slice(0, 80));

  const action = typeof input.action === "string" ? input.action.trim() : "";
  if (action !== "activate") fail("CALLBACK_ACTION", action.slice(0, 32) || "empty");

  let payload = null;
  if (input.payload !== undefined) {
    if (input.payload === null || typeof input.payload !== "object") fail("CALLBACK_PAYLOAD", "not an object");
    const encoded = JSON.stringify(input.payload);
    if (encoded.length > NATIVE_SLOT_LIMITS.maxPayloadBytes) fail("CALLBACK_PAYLOAD_TOO_LARGE", String(encoded.length));
    payload = input.payload;
  }

  return Object.freeze({ v: NATIVE_SLOT_VERSION, id, action, payload });
}
