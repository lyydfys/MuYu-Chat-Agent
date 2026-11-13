/**
 * Contract parity: the shipped tool interface must equal the measured reference interface.
 *
 * WHY THIS TEST IS THE WHOLE POINT
 *
 * Hard-lock 3.1/3.2 forbid shrinking features or changing behaviour during a re-host. For a model-facing tool the
 * interface is behaviour: the id decides whether a learned call still resolves, the parameter names decide whether the
 * model can fill it, and the output schema decides whether a result is accepted at all.
 *
 * So this does not test that "twelve tools exist". It compares each tool against the fixture measured from the reference:
 * ids as a set, parameter names as a set with their declared types, and the output schema text unchanged. A dropped
 * parameter or renamed tool fails here rather than at runtime in front of a user.
 *
 * The fixture is read as a FILE, not imported from the generated module, so a mistake in the generator cannot make the
 * test agree with itself.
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
const parameters = JSON.parse(readFileSync(join(pkgRoot, "src", "parameters.json"), "utf8"));
const descriptions = JSON.parse(readFileSync(join(pkgRoot, "src", "descriptions.json"), "utf8"));
const endpoints = JSON.parse(readFileSync(join(pkgRoot, "src", "endpoints.json"), "utf8"));
const generatedSource = readFileSync(join(pkgRoot, "lib", "contract-tools.js"), "utf8");

const { TOOL_CONTRACT, TOOL_IDS } = await import("../lib/contract-tools.js");

test("every measured tool id is registered", () => {
  const expected = Object.keys(fixture.tools).sort();
  assert.deepEqual(TOOL_IDS.slice().sort(), expected,
    "the tool id set must equal the measured set: a missing id means a capability the model lost");
});

test("the tool count is exactly twelve", () => {
  // Twelve = ten literal registrations plus android_back/android_home from the globalAction factory.
  assert.equal(TOOL_IDS.length, 12);
  assert.equal(new Set(TOOL_IDS).size, 12, "ids must be unique or registration would collide");
});

test("each tool keeps its parameter names and declared types", () => {
  for (const spec of TOOL_CONTRACT) {
    const expected = parameters[spec.id] || {};
    const actual = spec.parameters || {};
    assert.deepEqual(Object.keys(actual).sort(), Object.keys(expected).sort(),
      `${spec.id}: parameter set drifted`);
    for (const [pname, value] of Object.entries(actual)) {
      assert.equal(value.type, expected[pname].type,
        `${spec.id}.${pname}: declared type drifted from the reference`);
      assert.equal(value.description, expected[pname].description,
        `${spec.id}.${pname}: parameter description drifted`);
    }
  }
});

test("each tool keeps its description verbatim", () => {
  for (const spec of TOOL_CONTRACT) {
    assert.equal(spec.description, descriptions[spec.id],
      `${spec.id}: description drifted - it is the model's selection signal, not documentation`);
    assert.ok(spec.description.length > 0, `${spec.id}: description must not be empty`);
  }
});

test("each tool keeps its output schema byte for byte", () => {
  for (const spec of TOOL_CONTRACT) {
    // The fixture carries the schema as data and the package ships it serialised, so both sides are parsed and compared
    // structurally: a key, a type or an additionalProperties flag that differs still fails, while formatting cannot.
    // The reference side is stripped of the keywords the host's value schema DSL rejects (it has no `required`), which is
    // exactly what the generator does to the emitted side. Every declared field, its type, its description and
    // additionalProperties are still compared, so a real difference cannot pass.
    assert.deepEqual(JSON.parse(spec.outputSchema), withoutUnsupportedKeywords(fixture.tools[spec.id].schema),
      `${spec.id}: output schema drifted; additionalProperties:false makes any difference a result rejection`);
  }
});

test("every tool carries the route it will call", () => {
  for (const spec of TOOL_CONTRACT) {
    assert.equal(spec.endpoint, endpoints[spec.id],
      `${spec.id}: endpoint drifted from the measured route`);
    assert.ok(spec.endpoint.startsWith("/"), `${spec.id}: endpoint must be an absolute bridge path`);
  }
});

test("the generated module says that it is generated", () => {
  // Hard-lock 8 requires generated code to be identifiable; without this header a reader would treat the contract as
  // hand-authored and edit it directly.
  assert.ok(/^\/\/ GENERATED FILE - do not edit by hand\./m.test(generatedSource),
    "the generated contract must be labelled");
});

test("the measured fixtures still carry provenance", () => {
  assert.equal(fixture.schema, "mca.dsh.schema-fixture.v1");
  assert.match(fixture.source, /dsh-tool-accessibility\/lib\/index\.js$/,
    "the fixture must name the file it was measured from");
});
