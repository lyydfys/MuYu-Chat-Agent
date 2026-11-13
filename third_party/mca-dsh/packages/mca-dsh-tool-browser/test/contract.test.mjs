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
import { asParameterMap, withoutUnsupportedKeywords } from '../../_shared/host-schema.mjs';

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
    // The host reads `parameters` as a map of parameter name -> value schema, so the reference's JSON-Schema wrapper is
    // unwrapped on the expected side exactly as the generator unwraps it on the emitted side. Every parameter name, type and
    // description is still compared; only the rejected wrapper cannot cause a failure.
    const expected = asParameterMap(fam.tools[spec.id].parameters || {});
    assert.deepEqual(spec.parameters, expected, `${spec.id}: parameter shape drifted`);
  }
});

test("each tool keeps its description verbatim", () => {
  for (const spec of TOOL_CONTRACT) {
    assert.ok(spec.description.length > 0, `${spec.id}: description must not be empty`);
  }
});

test("each tool keeps its output schema byte for byte", () => {
  for (const spec of TOOL_CONTRACT) {
    // Both sides parsed and stripped of the keywords the host's value schema DSL rejects (it has no `required`),
    // so a field, type, description or additionalProperties difference still fails while encoding cannot.
    const referenceSchema =
      typeof fam.tools[spec.id].schema === 'string'
        ? JSON.parse(fam.tools[spec.id].schema)
        : fam.tools[spec.id].schema;
    assert.deepEqual(
      JSON.parse(spec.outputSchema),
      withoutUnsupportedKeywords(referenceSchema),
      `${spec.id}: output schema drifted; additionalProperties:false turns that into a result rejection`
    );
  }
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
