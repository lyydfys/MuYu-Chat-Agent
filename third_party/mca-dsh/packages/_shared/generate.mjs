/**
 * Generic MCA tool-package generator.
 *
 * WHY ONE GENERATOR INSTEAD OF FOUR PACKAGES
 *
 * android, shizuku and vscreen differ only in three measured facts: their tool list, their contract fixtures, and which
 * port environment variable reaches the App. Everything else - the loopback client, the typed failures, the result
 * allow-list, the gating predicate, the two test suites - is identical.
 *
 * Writing those four times would mean four transport files that could drift, four allow-list implementations that could
 * disagree, and four test suites that could each miss a different case. The a11y package already produced and proved one
 * of each; this emits the rest from the same code, so a fix lands everywhere at once.
 *
 * The generated `lib/contract-tools.js` is marked as generated (hard-lock 8). Everything behavioural stays hand-written in
 * `runtime/` and is copied verbatim.
 */

import { readFileSync, writeFileSync, mkdirSync, copyFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { asParameterMap, countRequired, withoutUnsupportedKeywords } from './host-schema.mjs';

const here = dirname(fileURLToPath(import.meta.url));

const FAMILIES = {
  android: {
    specifier: "@mca/dsh-tool-android",
    reference: "@deepseek-ai/dsh-tool-android",
    portEnv: "APP_NOTIFY_PORT",
    portDefault: 3081,
    // The App serves these five today. android_package and android_app need privileged `pm`/`am` execution that the
    // App does not yet provide, so they are deferred rather than registered: a tool that can only fail would violate
    // hard-lock 3.3 (availability must match real capability). Recorded in the fixture, not silently dropped.
    deferred: {
      android_package: "needs a privileged pm command route (install-create/write/commit, uninstall, clear) on the App side",
      android_app: "needs a privileged am/dumpsys command route (start, force-stop, foreground query) on the App side",
    },
  },
  shizuku: {
    specifier: "@mca/dsh-tool-shizuku",
    reference: "@deepseek-ai/dsh-tool-shizuku",
    portEnv: "APP_NOTIFY_PORT",
    portDefault: 3081,
    deferred: {},
  },
  vscreen: {
    specifier: "@mca/dsh-tool-vscreen",
    reference: "@deepseek-ai/dsh-tool-vscreen",
    portEnv: "APP_NOTIFY_PORT",
    portDefault: 3081,
    deferred: {},
  },
  // Browser differs in kind, not degree: one route serves all ten tools through a POST envelope, where the other
  // families use one GET route per tool. `envelope` records that so the shared transport can honour it explicitly.
  browser: {
    specifier: "@mca/dsh-tool-browser",
    reference: "@deepseek-ai/dsh-tool-browser",
    portEnv: "APP_NOTIFY_PORT",
    portDefault: 3081,
    deferred: {},
    envelope: "post",
    operations: true,
  },
};

/** The privilege predicate the reference uses; reproduced so the roster matches on the same device. */
const PRIVILEGE_ORIGIN = 'ROOT_AVAILABLE / SHIZUKU_AVAILABLE';

/** `_shared` lives under `packages/`, so the family packages are its siblings. */
const packagesRoot = dirname(here);

for (const [family, spec] of Object.entries(FAMILIES)) {
  const pkgDir = join(packagesRoot, "mca-dsh-tool-" + family);
  const fixture = JSON.parse(readFileSync(join(pkgDir, "schema-fixture.json"), "utf8"));
  const fam = fixture.families[family];
  const params = JSON.parse(readFileSync(join(pkgDir, "src", "parameters.json"), "utf8"));
  const descriptions = JSON.parse(readFileSync(join(pkgDir, "src", "descriptions.json"), "utf8"));
  const endpoints = JSON.parse(readFileSync(join(pkgDir, "src", "endpoints.json"), "utf8"));
  const gating = fixture.gating || { always: [], requiresPrivilege: [] };
  // A family whose every tool is privileged may omit `always`; keep the split usable either way.
  const requiresPrivilege = gating.requiresPrivilege || [];

  const ids = Object.keys(descriptions).filter((id) => !(id in spec.deferred));

  const body = ids
    .map((id) => {
      const p = params[id] || {};
      const paramLines = Object.entries(p)
        .map(([name, s]) => `      ${JSON.stringify(name)}: ${JSON.stringify({ type: s.type, description: s.description })}`)
        .join(",\n");
      // Parameter objects are replayed as the reference declared them, so a nested `properties`/`required` shape stays a
      // single passthrough parameter rather than being flattened incorrectly.
      const rawParams = fam.tools[id].parameters || {};
      // DSH reads `parameters` as a map of parameter name -> value schema, so a JSON-Schema wrapper at this position is
      // rejected on device with "parameters.type must be a value schema object": the validator treats "type" as a
      // parameter name and expects an object, not the string "object". The wrapper's `properties` IS the map DSH wants.
      //
      // This was invisible to the package tests because they captured defineTool arguments with a local stub and compared
      // them to the same contract - two copies of one assumption. A device run of the real registrar is what exposed it,
      // and `properties` is the shape its validator accepts.
      const declaredParams = asParameterMap(rawParams);
      return `  {
    id: ${JSON.stringify(id)},
    endpoint: ${JSON.stringify(endpoints[id])},
    description: ${JSON.stringify(descriptions[id])},
    parameters: ${JSON.stringify(declaredParams)},
    rawParameterDocs: {
${paramLines}
    },
    // The required keyword is rejected by the host's value schema DSL, so the schema is emitted without it. Fields, types,
    // descriptions and additionalProperties are untouched, so the result contract a caller sees is the same set.
    //
    // Some fixtures store the schema as JSON text and others as an object, so it is parsed when it is a string before the
    // keyword removal - walking a string would silently pass it through unchanged - and then serialised back to text, which
    // is what the runtime parses.
    outputSchema: ${JSON.stringify(JSON.stringify(withoutUnsupportedKeywords(
      typeof fam.tools[id].schema === "string" ? JSON.parse(fam.tools[id].schema) : fam.tools[id].schema
    )))},
    requiresPrivilege: ${requiresPrivilege.includes(id)},
    operationModel: ${JSON.stringify(fam.tools[id].operationModel || "single")},
    operations: ${JSON.stringify(fam.tools[id].operations || [])},
    subOperations: ${JSON.stringify(fam.tools[id].subOperations || [])},
    primaryOperation: ${JSON.stringify(fam.tools[id].primaryOperation || null)},
  },`;
    })
    .join("\n");

  mkdirSync(join(pkgDir, "lib"), { recursive: true });
  writeFileSync(join(pkgDir, "lib", "contract-tools.js"), `// GENERATED FILE - do not edit by hand.
// Sources:  schema-fixture.json (runtime reflection of ${spec.reference})
//           src/parameters.json, src/descriptions.json, src/endpoints.json
// Generator: build.mjs
//
// Tool ids, parameters and output schemas are what the reference package's own apply() passed to defineTool.
// Deferred tools (present in the fixture, absent here): ${Object.keys(spec.deferred).join(", ") || "none"}.

export const TOOL_CONTRACT = [
${body}
];

export const TOOL_IDS = TOOL_CONTRACT.map((t) => t.id);

/** Port the App's capability server listens on, measured from the reference package. */
export const TRANSPORT = {
  portEnv: ${JSON.stringify(spec.portEnv)},
  portDefault: ${spec.portDefault},
  envelope: ${JSON.stringify(spec.envelope || "get")},
};

/** Tool ids the reference declares but MCA does not register yet, each with the concrete reason. */
export const DEFERRED = ${JSON.stringify(spec.deferred, null, 2)};

/** The privilege predicate the reference gates its roster on: ${PRIVILEGE_ORIGIN}. */
export const PRIVILEGE = { env: ["ROOT_AVAILABLE", "SHIZUKU_AVAILABLE"] };
`, "utf8");

  // The runtime is shared verbatim; only the port and the family name vary.
  const runtimeDir = join(here, "runtime");
  copyFileSync(join(runtimeDir, "transport.js"), join(pkgDir, "lib", "transport.js"));
  writeFileSync(join(pkgDir, "lib", "index.js"),
    readFileSync(join(runtimeDir, "index.js"), "utf8")
      .replace("__PLUGIN_NAME__", "mca-tool-" + family)
      .replace("__FAMILY__", family), "utf8");

  writeFileSync(join(pkgDir, "package.json"), JSON.stringify({
    name: spec.specifier,
    version: "1.0.0",
    description: `MCA ${family} tools for the model, served through the App-local capability bridge. Replaces ${spec.reference}.`,
    type: "module",
    main: "lib/index.js",
    exports: { ".": "./lib/index.js" },
    files: ["lib/index.js", "lib/transport.js", "lib/contract-tools.js", "schema-fixture.json", "README.md"],
    license: "Apache-2.0",
    mcaDsh: { version: 1, actions: {} },
    mcaDshToolkit: {
      kind: "tool",
      replaces: spec.reference,
      protocol: "app-local-capability-bridge",
      env: [spec.portEnv, "APP_LOCAL_TOKEN"],
      deferred: Object.keys(spec.deferred),
    },
    peerDependencies: { "@deepseek-ai/dsh-tools": ">=0.1.0-rc.6", "@deepseek-ai/cordis": "^4.0.1" },
    scripts: { build: "node build.mjs", test: "node --test test/contract.test.mjs test/transport.test.mjs" },
  }, null, 2) + "\n", "utf8");

  // Tests are shared; only the expected ids differ, and they come from the fixture at run time.
  mkdirSync(join(pkgDir, "test"), { recursive: true });
  // Every placeholder is resolved here, once. A token that survives into a test becomes an assertion comparing a real
  // value against a literal, which is exactly how `__PORT_ENV__` once slipped through.
  const tokens = {
    __FAMILY__: family,
    __PORT_ENV__: spec.portEnv,
    __PORT_DEFAULT__: String(spec.portDefault),
    __PLUGIN_NAME__: "mca-tool-" + family,
  };
  for (const file of ["contract.test.template.mjs.txt", "transport.test.template.mjs.txt"]) {
    let text = readFileSync(join(runtimeDir, file), "utf8");
    for (const [token, value] of Object.entries(tokens)) {
      text = text.split(token).join(value);
    }
    const leftover = text.match(/__[A-Z_]+__/);
    if (leftover) throw new Error(`${file}: unresolved placeholder ${leftover[0]} for ${family}`);
    // The template suffix keeps a `*.test.mjs` sweep from executing an unsubstituted template as a real suite.
    const target = file.replace(".template.mjs.txt", ".mjs");
    writeFileSync(join(pkgDir, "test", target), text, "utf8");
  }
  copyFileSync(join(runtimeDir, "build.mjs"), join(pkgDir, "build.mjs"));

  console.log(`  ${family}: ${ids.length} tools registered, ${Object.keys(spec.deferred).length} deferred`);
}
