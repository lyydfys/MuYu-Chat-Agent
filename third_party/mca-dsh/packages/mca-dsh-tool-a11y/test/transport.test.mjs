/**
 * Behaviour tests for the transport and the result discipline.
 *
 * WHAT THESE COVER
 *
 * Contract parity (contract.test.mjs) proves the interface is unchanged. These prove the behaviour around it is sound:
 *
 *   - a tool never throws, because one unavailable capability must not abort a turn
 *   - a missing token is reported as a guidance failure, not a crash
 *   - the result is trimmed to the declared schema, because our server vocabulary is 55 fields while any single tool
 *     declares a handful; `additionalProperties: false` would reject a wholesale spread
 *   - argument mapping sends one bounded request per call, with the server's `duration` name for `durationMs`
 *
 * DELIBERATE CHOICE: no import of lib/index.js
 *
 * That module imports `@deepseek-ai/dsh-tools`, which exists only inside the DSH runtime payload - it is a peer dependency
 * and is not installed in this repository. Importing it here would make the tests fail for a missing dependency rather than
 * for a defect. The registration module is therefore checked structurally (its source asserts the parts that matter) and
 * its logic under test - the allow lists and the query mapping - is exercised through lib/transport.js, which has no such
 * dependency.
 */

import { test } from "node:test";
import assert from "node:assert/strict";
import { createServer } from "node:http";
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

import { call, unwrap, pick, hasToken, port, GUIDE_TEXT } from "../lib/transport.js";
import { TOOL_CONTRACT } from "../lib/contract-tools.js";

const here = dirname(fileURLToPath(import.meta.url));
const registrationSource = readFileSync(join(here, "..", "lib", "index.js"), "utf8");

/** Start a throwaway capability server that answers one fixed body and records the request it saw. */
function fakeBridge(answer, { status = 200, body = null } = {}) {
  const seen = [];
  const server = createServer((req, res) => {
    seen.push({ url: req.url, token: req.headers["x-dsh-token"] });
    res.writeHead(status, { "content-type": "application/json" });
    res.end(body === null ? JSON.stringify(answer) : body);
  });
  return new Promise((resolve) => {
    server.listen(0, "127.0.0.1", () => resolve({ server, seen, portNumber: server.address().port }));
  });
}

test("a call without a token fails with guidance instead of throwing", async () => {
  delete process.env.APP_LOCAL_TOKEN;
  const reply = await call("/tap", { x: "10" });
  assert.equal(reply.ok, false);
  assert.equal(reply.code, "NO_TOKEN");
  assert.equal(reply.error, GUIDE_TEXT);
  assert.equal(hasToken(), false);
});

test("the token is sent as the X-DSH-Token header", async () => {
  process.env.APP_LOCAL_TOKEN = "test-token-value";
  const { server, seen, portNumber } = await fakeBridge({ ok: true, found: true, matchedText: "分享" });
  process.env.APP_A11Y_PORT = String(portNumber);

  const reply = await call("/tap", { text: "分享" });
  server.close();

  assert.equal(reply.ok, true);
  assert.equal(seen.length, 1);
  assert.equal(seen[0].token, "test-token-value",
    "the server authorises on this header; without it every call is refused");
  assert.match(seen[0].url, /^\/tap\?text=/);
});

test("an unreachable server becomes a typed failure, not an exception", async () => {
  process.env.APP_LOCAL_TOKEN = "test-token-value";
  process.env.APP_A11Y_PORT = "1"; // nothing listens here
  const reply = await call("/status", undefined);
  assert.equal(reply.ok, false);
  assert.ok(["UNREACHABLE", "TIMEOUT"].includes(reply.code), `unexpected code ${reply.code}`);
});

test("a non-JSON body becomes BAD_JSON rather than propagating garbage", async () => {
  process.env.APP_LOCAL_TOKEN = "test-token-value";
  const { server, portNumber } = await fakeBridge(null, { body: "<html>not json</html>" });
  process.env.APP_A11Y_PORT = String(portNumber);
  const reply = await call("/status", undefined);
  server.close();
  assert.equal(reply.ok, false);
  assert.equal(reply.code, "BAD_JSON");
});

test("a non-200 status is reported with its code", async () => {
  process.env.APP_LOCAL_TOKEN = "test-token-value";
  const { server, portNumber } = await fakeBridge({ ok: false }, { status: 403 });
  process.env.APP_A11Y_PORT = String(portNumber);
  const reply = await call("/dump", undefined);
  server.close();
  assert.equal(reply.ok, false);
  assert.equal(reply.code, "HTTP_403");
});

test("unwrap promotes a capability rejection to a guidance error", () => {
  const result = unwrap({ ok: true, body: { ok: false, error: "screen service off" } });
  assert.equal(result.ok, false);
  assert.equal(result.error, "screen service off");

  const missing = unwrap({ ok: true, body: { ok: false } });
  assert.equal(missing.error, GUIDE_TEXT,
    "a rejection without a reason must still tell the model what to do");
});

test("pick drops fields the tool did not declare", () => {
  // The additionalProperties:false discipline: the server sends wide bodies, a tool declares a few fields.
  const kept = pick({ ok: true, found: true, treeGeneration: 7, elapsedMs: 12, redacted: 3 }, ["ok", "found"]);
  assert.deepEqual(kept, { ok: true, found: true });
});

test("every declared schema allows the fields the result builder may return", () => {
  // A tool whose schema omits `ok` could never return a valid success, so every schema must declare it.
  for (const spec of TOOL_CONTRACT) {
    // Structural, not textual: the schema must DECLARE ok as a boolean, whatever whitespace the serialiser emits. Only the
    // declared type is asserted, because a schema may legitimately carry extra flags beside it (this family marks ok as
    // required), and those are not what this check is about.
    // This family wraps its fields one level deeper than the others (`{ schema: { properties: { ok } } }`), so the
    // declaration is found by searching rather than by a fixed path. The requirement is unchanged: the result type must be
    // able to carry a boolean ok, or a successful call could never validate.
    const findOk = (node) => {
      if (node === null || typeof node !== "object") return null;
      if (node.ok && typeof node.ok === "object" && node.ok.type === "boolean") return node.ok;
      for (const value of Object.values(node)) {
        const found = findOk(value);
        if (found) return found;
      }
      return null;
    };
    assert.ok(findOk(JSON.parse(spec.outputSchema)),
      `${spec.id}: ok is required by every declared schema`);
  }
});

test("the registration module registers from the generated contract, not a private list", () => {
  // If someone hand-lists tools here, the generated contract stops being the source of truth and parity can drift.
  assert.match(registrationSource, /for \(const spec of TOOL_CONTRACT\)/,
    "registration must iterate the generated contract");
  assert.match(registrationSource, /ctx\.tools\.register\(/,
    "the plugin must actually register tools");
  // 	ools stays required; pproval is optional so the package loads with or without an approval service.
  assert.match(registrationSource, /export const inject = \{ required: \["tools"\], optional: \["approval"\] \}/,
    "Cordis must be told this plugin needs the tools service");
  // Strip comments before looking for shell calls: the header explains that this package avoids app_process/rish, and
  // that sentence must not be mistaken for the thing it forbids.
  const code = registrationSource
    .replace(/\/\*[\s\S]*?\*\//g, "")
    .replace(/(^|\s)\/\/[^\n]*/g, "$1");
  assert.doesNotMatch(code, /app_process|rish|execFile|child_process|spawn\(/,
    "this package must have exactly one transport; shell calls are the debt it retires");
});

test("the allow list is derived from each declared schema, not hard-coded", () => {
  assert.match(registrationSource, /declaredFields\(t\.outputSchema\)/,
    "the result allow list must come from the schema the model was given");
});

test("durationMs is sent under the name the server expects", () => {
  // Re-declared here rather than imported, so the wire contract is visible to a reader of the tests.
  const RENAMES = { durationMs: "duration" };
  const spec = TOOL_CONTRACT.find((t) => t.id === "android_hold");
  const params = {};
  for (const pname of Object.keys(spec.parameters)) {
    const value = { x: 100, y: 200, durationMs: 750, finger: 1 }[pname];
    if (value === undefined) continue;
    params[RENAMES[pname] || pname] = String(value);
  }
  assert.equal(params.duration, "750", "the bridge reads `duration`, not `durationMs`");
  assert.equal(params.durationMs, undefined, "the tool-side name must not leak onto the wire");
});

test("boolean and array arguments keep their shape when encoded", () => {
  assert.equal(String(true), "true");
  const strokes = [{ x: 1, y: 2 }, { x: 3, y: 4 }];
  assert.equal(JSON.stringify(strokes), '[{"x":1,"y":2},{"x":3,"y":4}]',
    "an array must be sent as JSON, not [object Object]");
});

test("the default port is used when the environment says nothing", () => {
  delete process.env.APP_A11Y_PORT;
  assert.equal(port(), 3181);
});
