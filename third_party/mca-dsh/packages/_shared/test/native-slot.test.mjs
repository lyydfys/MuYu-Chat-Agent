/**
 * Guards the native slot contract both halves will implement.
 *
 * The cases that matter are the refusals: a slot id that is unsafe outside JSON, a duplicate that would silently pick one renderer's
 * favourite, a callback that tries to carry something other than an activation. If those are not rejected here, they surface later
 * as a native crash or as a slot that simply never appears.
 */
import { test } from "node:test";
import assert from "node:assert/strict";

import {
  NATIVE_SLOT_VERSION,
  NativeSlotError,
  normaliseNativeCallback,
  normaliseNativeSlot,
  normaliseNativeSlots,
  parseNativeSlots,
  serialiseNativeSlots
} from "../native-slot.mjs";

const good = { id: "share-card", title: "分享卡片", surface: "conversation.input.dock", order: 10 };

test("a well-formed declaration is normalised and frozen", () => {
  const slot = normaliseNativeSlot(good);
  assert.equal(slot.v, NATIVE_SLOT_VERSION);
  assert.equal(slot.id, "share-card");
  assert.equal(slot.title, "分享卡片");
  assert.equal(slot.order, 10);
  assert.ok(Object.isFrozen(slot));
});

test("ids that are unsafe in Android, CSS or JSON are refused", () => {
  for (const id of ["Share", "share card", "share_card", "1share", "", "share;drop", "分享"]) {
    assert.throws(() => normaliseNativeSlot({ ...good, id }), NativeSlotError, "id should be refused: " + id);
  }
});

test("a missing title or surface is refused rather than defaulted", () => {
  assert.throws(() => normaliseNativeSlot({ ...good, title: "  " }), NativeSlotError);
  assert.throws(() => normaliseNativeSlot({ ...good, surface: "" }), NativeSlotError);
});

test("duplicate ids are refused", () => {
  assert.throws(() => normaliseNativeSlots([good, { ...good, title: "另一个" }]), NativeSlotError);
});

test("the serialised form is stable regardless of input order", () => {
  const a = serialiseNativeSlots([good, { id: "alpha", title: "A", surface: "s", order: 1 }]);
  const b = serialiseNativeSlots([{ id: "alpha", title: "A", surface: "s", order: 1 }, good]);
  assert.equal(a, b, "ordering must not change the bytes the native side caches on");
});

test("a round trip through the transport form preserves the declarations", () => {
  const slots = normaliseNativeSlots([good]);
  const parsed = parseNativeSlots(serialiseNativeSlots(slots));
  assert.deepEqual(parsed.map((s) => s.id), ["share-card"]);
});

test("a version mismatch or junk payload is refused", () => {
  assert.throws(() => parseNativeSlots("not json"), NativeSlotError);
  assert.throws(() => parseNativeSlots(JSON.stringify({ v: 999, slots: [] })), NativeSlotError);
  assert.throws(() => parseNativeSlots(JSON.stringify({ v: NATIVE_SLOT_VERSION })), NativeSlotError);
});

test("only an activation callback is accepted", () => {
  const callback = normaliseNativeCallback({ id: "share-card", action: "activate", payload: { turns: 2 } });
  assert.equal(callback.action, "activate");
  assert.deepEqual(callback.payload, { turns: 2 });

  assert.throws(() => normaliseNativeCallback({ id: "share-card", action: "open-intent" }), NativeSlotError);
  assert.throws(() => normaliseNativeCallback({ id: "bad id", action: "activate" }), NativeSlotError);
  assert.throws(() => normaliseNativeCallback({ id: "share-card", action: "activate", payload: "text" }), NativeSlotError);
});
