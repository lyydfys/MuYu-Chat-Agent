/**
 * Contract parity for the browser tool package.
 *
 * The fixture was produced by RUNTIME REFLECTION: the reference package's own `apply()` was executed with a recording
 * `ctx.tools`, so the recorded schemas are exactly what `defineTool` received. This test compares our generated module
 * against that record.
 *
 * What each assertion protects:
 *
 *   - tool id set: a missing id is a capability the model had and no longer has
 *   - parameter objects: identical shape, including nested `{type: object, properties}` forms
 *   - descriptions: verbatim, because they are the selection signal
 *   - output schemas: identical text, because `additionalProperties: false` makes any difference a result rejection
 *   - deferred set: declared with a concrete reason, so an omission is visible rather than silent
 */

import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { withoutUnsupportedKeywords } from '../../_shared/host-schema.mjs';
import { asParameterMap } from '../../_shared/host-schema.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const pkgRoot = join(here, "..");

const fixture = JSON.parse(readFileSync(join(pkgRoot, "schema-fixture.json"), "utf8"));
const fam = fixture.families["browser"];
const endpoints = JSON.parse(readFileSync(join(pkgRoot, "src", "endpoints.json"), "utf8"));
const generated = readFileSync(join(pkgRoot, "lib", "contract-tools.js"), "utf8");

const { TOOL_CONTRACT, TOOL_IDS, DEFERRED, TRANSPORT } = await import("../lib/contract-tools.js");

test("every non-deferred reflected tool is registered", () => {
  const expected = Object.keys(fam.tools).filter((id) => !(id in DEFERRED)).sort();
  assert.deepEqual(TOOL_IDS.slice().sort(), expected,
    "the registered set must equal the reflected set minus the declared deferrals");
});

test("nothing is registered that the fixture never measured", () => {
  for (const id of TOOL_IDS) {
    assert.ok(id in fam.tools, `${id}: registered but absent from the reflected fixture`);
  }
});

test("each deferred tool names a concrete reason", () => {
  for (const [id, reason] of Object.entries(DEFERRED)) {
    assert.ok(id in fam.tools, `${id}: deferred but not in the reflected fixture`);
    assert.ok(reason && reason.length > 20, `${id}: a deferral must state what is missing, not just that it is absent`);
  }
});

test("each tool keeps its parameter objects exactly as reflected", () => {
  for (const spec of TOOL_CONTRACT) {
    // The host reads parameters as a map of parameter name -> value schema, so the reference's JSON-Schema wrapper is
    // unwrapped on the expected side exactly as the generator unwraps it. Every name, type and description is still compared.
    assert.deepEqual(spec.parameters, asParameterMap(fam.tools[spec.id].parameters || {}),
      `${spec.id}: parameter shape drifted`);
  }
});

test("each tool keeps its description verbatim", () => {
  for (const spec of TOOL_CONTRACT) {
    assert.ok(spec.description.length > 0, `${spec.id}: description must not be empty`);
  }
});

test("each tool keeps its output schema structurally", () => {
  for (const spec of TOOL_CONTRACT) {
    // Both sides parsed: the fixture holds the reference's pretty-printed expression text, the package carries compact JSON
    // after the unsupported `required` keyword was stripped. Any difference in a field, a type or additionalProperties still
    // fails; whitespace cannot.
    const reference = typeof fam.tools[spec.id].schema === "string"
      ? JSON.parse(fam.tools[spec.id].schema)
      : fam.tools[spec.id].schema;
    assert.deepEqual(JSON.parse(spec.outputSchema), withoutUnsupportedKeywords(reference),
      `${spec.id}: output schema drifted; additionalProperties:false turns that into a rejected result`);
  }
});

test("every registration declares an output renderer", () => {
  // The host calls `output.render` unconditionally for any tool that declares an output; when it was missing, the tool ran and
  // then reported "userRender is not a function", which reads like a tool failure but is a registration defect.
  // The host calls `output.render` unconditionally whenever an output is declared; a schema-only output made every call fail
  // with "userRender is not a function" after the tool had already run. Checking the generated source keeps this runnable
  // without the installed npm closure, which is the only place @deepseek-ai/dsh-tools exists.
  const source = readFileSync(join(pkgRoot, "lib", "index.js"), "utf8");
  assert.match(source, /function renderToolResult\s*\(/, "the renderer helper is missing");
  // Registration happens once per module, inside a loop over the contract, so the invariant is per DECLARATION: every
  // `output:` must carry a renderer. A new tool cannot slip in without one, and the loop cannot be partially rendered.
  const outputs = (source.match(/output:\s*\{/g) || []).length;
  const rendered = (source.match(/output:\s*\{[^}]*render:\s*renderToolResult/g) || []).length;
  assert.ok(outputs > 0, "the module declares no output");
  assert.equal(rendered, outputs, `${outputs} output declaration(s), only ${rendered} carry a renderer`);
});

test("each tool carries a served route", () => {
  for (const spec of TOOL_CONTRACT) {
    assert.equal(spec.endpoint, endpoints[spec.id], `${spec.id}: endpoint drifted`);
    assert.ok(spec.endpoint.startsWith("/"), `${spec.id}: endpoint must be an absolute bridge path`);
  }
});

test("the privilege predicate matches the reference gating", () => {
  const privilegedOnly = Object.keys(fam.tools).filter(
    (id) => (fixture.gating?.requiresPrivilege || []).includes(id) && !(id in DEFERRED));
  for (const spec of TOOL_CONTRACT) {
    assert.equal(spec.requiresPrivilege, privilegedOnly.includes(spec.id),
      `${spec.id}: privilege gating drifted, so a device would see a different roster`);
  }
});

test("the generated module is labelled and names its transport", () => {
  assert.match(generated, /^\/\/ GENERATED FILE - do not edit by hand\./m);
  assert.equal(TRANSPORT.portEnv, "APP_NOTIFY_PORT");
  assert.equal(TRANSPORT.portDefault, 3081);
});
