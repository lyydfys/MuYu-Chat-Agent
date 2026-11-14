/**
 * Keeps the bundle's inlined native-slot rules identical to the shared contract.
 *
 * Two copies exist because the bundle ships as one file into the profile, where a relative import of _shared would resolve to nothing -
 * the failure mode that unmounted the accessibility package. The copies are compared by running both against the same cases rather
 * than by diffing text, so a reworded comment does not fail the build but a changed rule does.
 */
import { readFileSync } from "node:fs";
import { test } from "node:test";
import assert from "node:assert/strict";

import * as shared from "../native-slot.mjs";

const BUNDLE = "E:/MAC/core/dsh-runtime/src/main/assets/dsh-seam/mca-client-slot/client.js";

/** Lifts the inline helpers out of the shipped bundle, exactly as they run in the page. */
function inline() {
  const source = readFileSync(BUNDLE, "utf8");
  // The inline helpers close over these module-level declarations, so they travel with them.
  const constants = source
    .split('\n')
    .filter((line) => /^\s*var NATIVE_SLOT_(VERSION|LIMITS|ID)\b/.test(line))
    .join('\n');
  assert.ok(constants.length > 0, 'the inline constants were not found');
  const names = ["nativeSlotFail", "normaliseNativeSlot", "normaliseNativeSlots", "serialiseNativeSlots", "normaliseNativeCallback"];
  const parts = [];
  for (const name of names) {
    const plain = source.indexOf("function " + name + "(");
    assert.ok(plain >= 0, name + " not found in the bundle");
    const start = plain;
    let depth = 0;
    let index = source.indexOf("{", start);
    for (; index < source.length; index += 1) {
      if (source[index] === "{") depth += 1;
      else if (source[index] === "}") {
        depth -= 1;
        if (depth === 0) break;
      }
    }
    parts.push(source.slice(start, index + 1));
  }
  return eval(constants + "\n" + parts.join("\n") + "\n[" + names.join(",") + "]");
}

const [nativeSlotFail, inlineSlot, inlineSlots, inlineSerialise, inlineCallback] = inline();

const good = { id: "share-card", title: "分享卡片", surface: "conversation.input.dock", order: 10 };

test("both copies accept the same declaration", () => {
  assert.deepEqual(inlineSlot(good), shared.normaliseNativeSlot(good));
});

test("both copies serialise identically, including order canonicalisation", () => {
  const list = [good, { id: "alpha", title: "A", surface: "s", order: 1 }];
  assert.equal(inlineSerialise(list), shared.serialiseNativeSlots(list));
  assert.equal(inlineSerialise([...list].reverse()), shared.serialiseNativeSlots(list));
});

test("both copies refuse the same ids", () => {
  for (const id of ["Share", "share card", "share_card", "1share", "", "分享"]) {
    assert.throws(() => inlineSlot({ ...good, id }), undefined, "inline should refuse " + id);
    assert.throws(() => shared.normaliseNativeSlot({ ...good, id }), undefined, "shared should refuse " + id);
  }
});

test("both copies refuse duplicates", () => {
  const list = [good, { ...good, title: "另一个" }];
  assert.throws(() => inlineSlots(list));
  assert.throws(() => shared.normaliseNativeSlots(list));
});

test("both copies accept only an activation callback", () => {
  const ok = { id: "share-card", action: "activate", payload: { turns: 2 } };
  assert.deepEqual(inlineCallback(ok), shared.normaliseNativeCallback(ok));
  assert.throws(() => inlineCallback({ id: "share-card", action: "open" }));
  assert.throws(() => shared.normaliseNativeCallback({ id: "share-card", action: "open" }));
  assert.throws(() => inlineCallback({ id: "share-card", action: "activate", payload: "text" }));
  assert.throws(() => shared.normaliseNativeCallback({ id: "share-card", action: "activate", payload: "text" }));
});
