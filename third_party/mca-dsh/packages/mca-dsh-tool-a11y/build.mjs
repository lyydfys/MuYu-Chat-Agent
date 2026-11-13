/**
 * Generate `lib/contract-tools.js` from the measured fixtures.
 *
 * WHY THIS IS GENERATED RATHER THAN HAND-WRITTEN
 *
 * The model-facing contract - twelve tool ids, their parameter maps and output schemas - was measured from the reference
 * implementation, and hard-lock 3.1/3.2 require it to stay identical. Retyping twelve schemas would introduce the one error
 * this rewrite cannot afford: a silently changed parameter or a dropped result field.
 *
 * Only the measured interface is generated. Our transport, argument mapping and result filtering stay hand-written in
 * `src/`; a test asserts the emitted file still matches the fixtures, so this cannot drift unnoticed.
 */

import { readFileSync, writeFileSync, mkdirSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { asParameterMap, countRequired, withoutUnsupportedKeywords } from '../_shared/host-schema.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const fixture = JSON.parse(readFileSync(join(here, "schema-fixture.json"), "utf8"));

const parameters = JSON.parse(readFileSync(join(here, "src", "parameters.json"), "utf8"));
const descriptions = JSON.parse(readFileSync(join(here, "src", "descriptions.json"), "utf8"));
const endpoints = JSON.parse(readFileSync(join(here, "src", "endpoints.json"), "utf8"));

const outDir = join(here, "lib");
mkdirSync(outDir, { recursive: true });

const toolIds = Object.keys(descriptions);

// The fixture carries each output schema as real JSON now, migrated once from the reference with runtime reflection - the
// same technique that produced the tool baseline. Earlier it held JavaScript expression text (unquoted keys, comments,
// shared literals, helper calls); resolving that text into data was guesswork, one construct at a time, and it also let
// JavaScript syntax reach a shipped package through JSON.parse. The build therefore requires data and refuses anything else.
function normaliseSchema(raw, toolId) {
  if (raw === null || typeof raw !== 'object') {
    throw new Error('schema for ' + toolId + ' is not an object; the fixture must carry JSON data');
  }
  return raw;
}

const body = toolIds
  .map((id) => {
    const params = parameters[id] || {};
    const schema = normaliseSchema(fixture.tools[id].schema, id);
    const endpoint = endpoints[id];

    const paramLines = Object.entries(params)
      .map(([name, spec]) => `      ${JSON.stringify(name)}: ${JSON.stringify({ type: spec.type, description: spec.description })}`)
      .join(",\n");

    return `  {
    id: ${JSON.stringify(id)},
    endpoint: ${JSON.stringify(endpoint)},
    strategy: ${JSON.stringify(fixture.tools[id].strategy)},
    description: ${JSON.stringify(descriptions[id])},
    parameters: {
${paramLines}
    },
    // The schema is data in the fixture, but the runtime hands outputSchema to JSON.parse, so the package carries it as JSON
    // text. Serialising twice is what makes it a string in the emitted module: once to produce the JSON, once to quote it.
    // One level would embed an object literal, and JSON.parse would then receive "[object Object]".
    // Serialised twice so the emitted module carries JSON TEXT (the runtime parses it), and stripped of the required keyword,
    // which the host's value schema DSL rejects. Every declared field, its type and description stay.
    outputSchema: ${JSON.stringify(JSON.stringify(withoutUnsupportedKeywords(schema)))},
  },`;
  })
  .join("\n");

const text = `// GENERATED FILE - do not edit by hand.
// Sources:  schema-fixture.json        output schemas, verbatim from the reference
//           src/parameters.json        parameter maps and their model-facing descriptions
//           src/descriptions.json      tool descriptions, verbatim (the model's selection signal)
//           src/endpoints.json         tool id -> capability-bridge route
// Generator: build.mjs
//
// The model-facing contract lives here so test/contract.test.mjs can prove it identical to the measured fixtures.
// Changing this file by hand defeats that proof; change the fixtures and regenerate.

export const TOOL_CONTRACT = [
${body}
];

/** Tool ids in contract order. */
export const TOOL_IDS = TOOL_CONTRACT.map((t) => t.id);
`;

writeFileSync(join(outDir, "contract-tools.js"), text, "utf8");

// The hand-written runtime is copied verbatim so the shipped tree is self-contained (lib/ + package.json only).
const runtimeSources = ["transport.mjs"];
for (const file of runtimeSources) {
  const from = join(here, "src", file);
  const to = join(outDir, file.replace(/\.mjs$/, ".js"));
  writeFileSync(to, readFileSync(from, "utf8"), "utf8");
  console.log(`  copied src/${file} -> lib/${file.replace(/\.mjs$/, ".js")}`);
}

console.log(`  generated lib/contract-tools.js: ${toolIds.length} tools`);
console.log(`  missing endpoint mappings: ${toolIds.filter((id) => !endpoints[id]).join(", ") || "none"}`);
