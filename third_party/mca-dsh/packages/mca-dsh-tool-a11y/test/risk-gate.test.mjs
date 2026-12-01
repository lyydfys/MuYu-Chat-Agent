/**
 * Guards the risk gate in the accessibility package at source level.
 *
 * A runtime test would need `@deepseek-ai/dsh-tools`, which only exists inside the installed npm closure or the payload, so an
 * import-based test would be skipped in exactly the environment the tests run in. The declarations that make the gate safe are
 * textual and unambiguous, so they are asserted directly.
 *
 * What must hold, and why:
 *
 *  1. the flag defaults to OFF - `policy.requireApprovalForHighImpact === true` - so shipping this changes nothing today;
 *  2. the gate fails CLOSED when no approver exists - the approval-unavailable branch must be present;
 *  3. the gate only asks for high-impact operations - otherwise every tap would prompt.
 */
import { readFileSync } from "node:fs";
import { test } from "node:test";
import assert from "node:assert/strict";

const SOURCE = readFileSync(
  "E:/MAC/third_party/mca-dsh/packages/mca-dsh-tool-a11y/lib/index.js", "utf8");

test("the gate is inert unless the host opts in", () => {
  assert.match(SOURCE, /policy\.requireApprovalForHighImpact === true/,
    "the flag must default to off by identity comparison, not truthiness");
  assert.match(SOURCE, /if \(requireApproval\) \{/, "the gate must be skipped when the flag is absent");
});

test("an enabled gate with no approver stops the call", () => {
  assert.match(SOURCE, /approval-unavailable/,
    "the unavailable branch must exist: a gate that fails open is a no-op exactly when it is needed");
  assert.match(SOURCE, /const available = approver !== null/, "availability must be measured, not assumed");
  assert.match(SOURCE, /if \(!service\) return null/, "a missing service must produce no approver");
  assert.match(SOURCE, /outcome === "allowed-once"/, "only allowed-once is a grant; every other outcome is not consent");
});

test("only high-impact operations are gated", () => {
  assert.match(SOURCE, /level === RiskLevel\.HighImpact/, "the gate must be conditional on the level");
});

test("the gate asks before the transport call", () => {
  const gateIndex = SOURCE.indexOf("Risk gate: HighImpact");
  const transportIndex = SOURCE.indexOf("return run(spec.id, args)");
  assert.ok(gateIndex > 0, "the gate must be present");
  assert.ok(transportIndex > 0, "the transport call must be present");
  assert.ok(gateIndex < transportIndex, "the gate must run before the request leaves for the app");
});
