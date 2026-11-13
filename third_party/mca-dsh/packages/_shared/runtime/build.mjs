/**
 * Per-package build: rewrite the shared test placeholders with this family's measured facts.
 *
 * The shared runtime and tests live once under `_shared/runtime`. `_shared/generate.mjs` copies them into each package and
 * substitutes `__PLUGIN_NAME__`, `__FAMILY__`, `__PORT_ENV__` and `__PORT_DEFAULT__` in the tests. This file performs the
 * substitution for one package and is kept short on purpose: it must not become a second source of truth.
 *
 * `lib/contract-tools.js` is emitted by `_shared/generate.mjs`, not here, because it needs the fixture, the parameter maps
 * and the endpoint table together.
 */

import { readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const fixture = JSON.parse(readFileSync(join(here, "schema-fixture.json"), "utf8"));

const family = Object.keys(fixture.families)[0];
const contract = readFileSync(join(here, "lib", "contract-tools.js"), "utf8");
const portEnv = /portEnv:\s*("([^"]+)")/.exec(contract);
const portDefault = /portDefault:\s*(\d+)/.exec(contract);
const pluginName = /export const name = "([^"]+)"/.exec(readFileSync(join(here, "lib", "index.js"), "utf8"));

const substitutions = {
  __FAMILY__: family,
  __PORT_ENV__: portEnv ? portEnv[2] : "",
  __PORT_DEFAULT__: portDefault ? portDefault[1] : "",
  __PLUGIN_NAME__: pluginName ? pluginName[1] : "",
};

for (const file of ["test/contract.test.mjs", "test/transport.test.mjs"]) {
  let text = readFileSync(join(here, file), "utf8");
  for (const [token, value] of Object.entries(substitutions)) {
    text = text.split(token).join(value);
  }
  writeFileSync(join(here, file), text, "utf8");
}

console.log(`  ${family}: tests bound (port ${substitutions.__PORT_ENV__}=${substitutions.__PORT_DEFAULT__})`);
