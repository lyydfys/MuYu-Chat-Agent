/**
 * Behaviour tests for the browser package's transport and result discipline.
 *
 * These prove what parity cannot:
 *
 *   - a tool never throws, so one unavailable capability cannot abort a turn
 *   - the local token is sent, because the server authorises on it and everything is refused without it
 *   - an unreachable server, a non-JSON body and a non-200 status each become a typed failure
 *   - the result is trimmed to the declared schema, since the App's wire vocabulary is far wider than any tool schema
 *   - the privilege predicate reproduces the reference's roster gating
 *
 * The bridge is faked with a real local listener, so the code path - request, header, query building, JSON parse, allow
 * list - is genuinely exercised rather than stubbed.
 *
 * `lib/index.js` is deliberately NOT imported: it requires `@deepseek-ai/dsh-tools`, which exists only inside the DSH
 * runtime payload, and importing it here would make the tests fail for a missing peer dependency instead of a defect.
 * Registration is therefore checked structurally, and its logic under test is exercised through `lib/transport.js`.
 */

import { test } from "node:test";
import assert from "node:assert/strict";
import { createServer } from "node:http";
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

import { call, callOperation, unwrap, pick, hasToken, port, privilegedAvailable, GUIDE_TEXT } from "../lib/transport.js";
import { TOOL_CONTRACT, TRANSPORT, PRIVILEGE } from "../lib/contract-tools.js";

const here = dirname(fileURLToPath(import.meta.url));
const registration = readFileSync(join(here, "..", "lib", "index.js"), "utf8");

function fakeBridge(answer, { status = 200, body = null } = {}) {
  const seen = [];
  const server = createServer((req, res) => {
    let received = "";
    req.on("data", (chunk) => { received += chunk; });
    req.on("end", () => {
      seen.push({
        method: req.method,
        url: req.url,
        token: req.headers["x-dsh-token"],
        contentType: req.headers["content-type"],
        body: received,
      });
      res.writeHead(status, { "content-type": "application/json" });
      res.end(body === null ? JSON.stringify(answer) : body);
    });
  });
  return new Promise((resolve) => {
    server.listen(0, "127.0.0.1", () => resolve({ server, seen, portNumber: server.address().port }));
  });
}

test("a call without a token fails with guidance instead of throwing", async () => {
  delete process.env.APP_LOCAL_TOKEN;
  const reply = await call("/status", undefined);
  assert.equal(reply.ok, false);
  assert.equal(reply.code, "NO_TOKEN");
  assert.equal(reply.error, GUIDE_TEXT);
  assert.equal(hasToken(), false);
});

test("the token is sent as the X-DSH-Token header", async () => {
  process.env.APP_LOCAL_TOKEN = "t";
  const { server, seen, portNumber } = await fakeBridge({ ok: true });
  process.env[TRANSPORT.portEnv] = String(portNumber);
  const reply = await call("/status", { a: "b" });
  server.close();
  assert.equal(reply.ok, true);
  assert.equal(seen[0].token, "t", "the server authorises on this header");
  assert.match(seen[0].url, /^\/status\?a=b/);
});

test("an unreachable server becomes a typed failure", async () => {
  process.env.APP_LOCAL_TOKEN = "t";
  process.env[TRANSPORT.portEnv] = "1";
  const reply = await call("/status", undefined);
  assert.equal(reply.ok, false);
  assert.ok(["UNREACHABLE", "TIMEOUT"].includes(reply.code), `unexpected code ${reply.code}`);
});

test("a non-JSON body becomes BAD_JSON", async () => {
  process.env.APP_LOCAL_TOKEN = "t";
  const { server, portNumber } = await fakeBridge(null, { body: "not json" });
  process.env[TRANSPORT.portEnv] = String(portNumber);
  const reply = await call("/status", undefined);
  server.close();
  assert.equal(reply.code, "BAD_JSON");
});

test("a non-200 status is reported with its code", async () => {
  process.env.APP_LOCAL_TOKEN = "t";
  const { server, portNumber } = await fakeBridge({ ok: false }, { status: 403 });
  process.env[TRANSPORT.portEnv] = String(portNumber);
  const reply = await call("/status", undefined);
  server.close();
  assert.equal(reply.code, "HTTP_403");
});

test("a capability rejection keeps its reason, or falls back to guidance", () => {
  assert.equal(unwrap({ ok: true, body: { ok: false, error: "screen off" } }).error, "screen off");
  assert.equal(unwrap({ ok: true, body: { ok: false } }).error, GUIDE_TEXT);
});

test("pick drops undeclared fields", () => {
  assert.deepEqual(pick({ ok: true, found: true, treeGeneration: 7 }, ["ok", "found"]), { ok: true, found: true });
});

/**
 * Tools whose declared result carries no `ok` envelope, with the evidence.
 *
 * `shizuku_status` reports whether a privilege channel works; its reference returns are `{available, channel, detail}`
 * with both `available: true` and `available: false`, so "no channel works" is an answer rather than an error. Inventing
 * an `ok` field for it would change the contract the model reads.
 */
const STATUS_REPORTS = {
  shizuku_status: "reports channel availability; available:false is a valid answer, not a failure",
};

test("each schema declares ok, or is a recorded status report", () => {
  // Schemas are JSON text, so a key may be quoted. A schema either declares `ok` as a boolean or is one of the measured
  // status reports - and a status report must declare `available`, which is what the model reads instead.
  for (const spec of TOOL_CONTRACT) {
    const okPattern = /["']?ok["']?\s*:\s*\{\s*["']?type["']?\s*:\s*["']boolean["']/;
    if (okPattern.test(spec.outputSchema)) continue;
    const reason = STATUS_REPORTS[spec.id];
    assert.ok(reason,
      `${spec.id}: no ok envelope and no recorded reason - either declare ok or record why this tool is a status report`);
    assert.match(spec.outputSchema, /["']?available["']?\s*:\s*\{\s*["']?type["']?\s*:\s*["']boolean["']/,
      `${spec.id}: a recorded status report must still declare \`available\` (${reason})`);
  }
});

test("the privilege predicate reproduces the reference gate", () => {
  delete process.env.ROOT_AVAILABLE;
  delete process.env.SHIZUKU_AVAILABLE;
  assert.equal(privilegedAvailable(), false, "a device without privilege must see the shorter roster");
  process.env.ROOT_AVAILABLE = "1";
  assert.equal(privilegedAvailable(), true);
  delete process.env.ROOT_AVAILABLE;
  process.env.SHIZUKU_AVAILABLE = "1";
  assert.equal(privilegedAvailable(), true);
  delete process.env.SHIZUKU_AVAILABLE;
});

test("the privilege env list matches the reference", () => {
  assert.deepEqual(PRIVILEGE.env, ["ROOT_AVAILABLE", "SHIZUKU_AVAILABLE"]);
});

test("registration iterates the generated contract and gates privileged tools", () => {
  assert.match(registration, /for \(const spec of TOOL_CONTRACT\)/);
  assert.match(registration, /ctx\.tools\.register\(/);
  assert.match(registration, /export const inject = \["tools"\]/);
  assert.match(registration, /if \(spec\.requiresPrivilege && !privileged\)/,
    "privileged tools must be gated on the device capability, as the reference does");
  const code = registration.replace(/\/\*[\s\S]*?\*\//g, "").replace(/(^|\s)\/\/[^\n]*/g, "$1");
  assert.doesNotMatch(code, /app_process|rish|child_process|execFile|spawn\(/,
    "this package must have one transport; shell calls are the debt it retires");
});

test("the port comes from the environment the reference reads", () => {
  delete process.env[TRANSPORT.portEnv];
  assert.equal(port(), TRANSPORT.portDefault);
});

test("the transport envelope matches the family's measured protocol", () => {
  // Query families: one GET route per tool. Browser: one POST route for ten tools. A shared client must not blur them.
  assert.ok(TRANSPORT.envelope === "get" || TRANSPORT.envelope === "post",
    `unexpected envelope ${TRANSPORT.envelope}`);
});

test("the query families still speak GET", async () => {
  process.env.APP_LOCAL_TOKEN = "t";
  const { server, seen, portNumber } = await fakeBridge({ ok: true });
  process.env[TRANSPORT.portEnv] = String(portNumber);
  await call("/status", { probe: "1" });
  server.close();
  if (TRANSPORT.envelope === "get") {
    assert.equal(seen[0].method, "GET",
      "a query family must not have been moved onto the POST envelope");
    assert.equal(seen[0].body, "", "a GET family sends no body");
  } else {
    assert.equal(seen[0].method, "GET", "the plain GET helper must remain available to every family");
  }
});

test("the POST envelope carries an operation and a JSON body", async () => {
  if (TRANSPORT.envelope !== "post") return;
  process.env.APP_LOCAL_TOKEN = "t";
  const { server, seen, portNumber } = await fakeBridge({ ok: true });
  process.env[TRANSPORT.portEnv] = String(portNumber);
  await callOperation("/browser", "caps", {});
  server.close();
  assert.equal(seen[0].method, "POST");
  assert.equal(seen[0].contentType, "application/json");
  const parsed = JSON.parse(seen[0].body);
  assert.equal(parsed.op, "caps", "the operation must be the wire value, not the tool id");
});

test("every browser tool names an operation the App implements", () => {
  if (TRANSPORT.envelope !== "post") return;
  const KNOWN = new Set(["caps", "open", "tabs.list", "tabs.new", "tabs.switch", "tabs.close",
                         "snapshot", "find", "click", "type", "read", "nav", "scroll"]);
  // `nav` is one wire value whose sub-operation travels as an argument; those belong to the App's nav enum, not to the
  // operation list. Checking them against the wire set would fail on a correct client.
  const NAV_SUBS = new Set(["back", "forward", "reload", "close", "down", "up", "top", "bottom"]);
  for (const spec of TOOL_CONTRACT) {
    assert.equal(spec.endpoint, "/browser", `${spec.id}: browser tools share one route`);
    if (spec.operationModel === "subOp") {
      assert.ok(KNOWN.has(spec.primaryOperation),
        `${spec.id}: wire operation ${spec.primaryOperation} does not exist in DshBrowserCall`);
      for (const sub of spec.subOperations) {
        assert.ok(NAV_SUBS.has(sub), `${spec.id}: sub-operation ${sub} is not in DshBrowserNavOp`);
      }
      continue;
    }
    for (const op of spec.operations) {
      assert.ok(KNOWN.has(op), `${spec.id}: operation ${op} does not exist in the App's DshBrowserCall enum`);
    }
  }
});
