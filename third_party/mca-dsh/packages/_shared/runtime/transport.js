/**
 * Envelope-aware bridge client.
 *
 * ONE CLIENT, TWO PROTOCOLS, EXPLICITLY
 *
 * Five families need the same guarantees - bounded calls, typed failures, never throw, token header - but they reach the
 * App through two different shapes:
 *
 *     get   GET  /<route>?<query>          a11y, android, shizuku, vscreen - one route per tool
 *     post  POST /browser {op, args}       browser - one route for ten tools
 *
 * A single client is right because the failure semantics and the result discipline must be identical everywhere; the
 * envelope is a branch, not a fork. Anything other than a two-way branch would let the families drift apart.
 *
 * Everything below is the same as before for `get` callers, so the four query families are untouched.
 */

import { request as httpRequest } from "node:http";

import { TRANSPORT } from "./contract-tools.js";

/** Per-operation time budgets. Values for browser come from the App's own DshBrowserCall enum. */
const TIMEOUTS = {
  "/status": 6000,
  "/touch-status": 6000,
  "/dump": 6000,
  "/screenshot": 15000,
  "/vscreen/see": 15000,
  "/vscreen/create": 15000,
  "/shell": 20000,
  "/tap": 8000,
  "/input": 8000,
  "/scroll": 8000,
  "/swipe": 12000,
  "/hold": 12000,
  "/touch": 8000,
  "/gesture": 12000,
};

/** Timeouts keyed by browser operation, measured from the App's enum. */
export const OP_TIMEOUTS = {
  caps: 8000,
  open: 40000,
  "tabs.list": 15000,
  "tabs.new": 20000,
  "tabs.switch": 20000,
  "tabs.close": 20000,
  snapshot: 20000,
  find: 20000,
  click: 20000,
  type: 20000,
  read: 20000,
  nav: 25000,
  scroll: 10000,
};

export const GUIDE_TEXT =
  "无障碍或特权服务未开启：请在手机系统设置中开启「MCA 屏幕助手」/ 授予 root 或 Shizuku 特权，然后打开 App 后重试。";

export function port() {
  const raw = process.env[TRANSPORT.portEnv];
  const parsed = raw ? Number.parseInt(raw, 10) : TRANSPORT.portDefault;
  return Number.isFinite(parsed) && parsed > 0 ? parsed : TRANSPORT.portDefault;
}

export function hasToken() {
  return typeof process.env.APP_LOCAL_TOKEN === "string" && process.env.APP_LOCAL_TOKEN.length > 0;
}

/** Shared request plumbing: both envelopes differ only in method, path and body. */
function send({ method, path, body, timeoutMs }) {
  return new Promise((resolve) => {
    if (!hasToken()) {
      resolve({ ok: false, code: "NO_TOKEN", error: GUIDE_TEXT });
      return;
    }

    const payload = body === undefined ? null : Buffer.from(JSON.stringify(body), "utf8");
    let settled = false;
    const finish = (value) => {
      if (!settled) {
        settled = true;
        resolve(value);
      }
    };

    const headers = { "X-DSH-Token": process.env.APP_LOCAL_TOKEN };
    if (payload) {
      headers["content-type"] = "application/json";
      headers["content-length"] = String(payload.length);
    }

    const req = httpRequest(
      { host: "127.0.0.1", port: port(), path, method, timeout: timeoutMs, headers },
      (res) => {
        let data = "";
        res.setEncoding("utf8");
        res.on("data", (chunk) => { data += chunk; });
        res.on("end", () => {
          if (res.statusCode && res.statusCode !== 200) {
            finish({ ok: false, code: "HTTP_" + res.statusCode, error: `服务返回 HTTP ${res.statusCode}` });
            return;
          }
          try {
            finish({ ok: true, body: JSON.parse(data) });
          } catch {
            finish({ ok: false, code: "BAD_JSON", error: "服务返回了无法解析的内容" });
          }
        });
      }
    );

    req.on("timeout", () => {
      req.destroy();
      finish({ ok: false, code: "TIMEOUT", error: "服务响应超时" });
    });
    req.on("error", (err) => {
      finish({ ok: false, code: "UNREACHABLE", error: "连不上服务（" + (err && err.code ? err.code : "unknown") + "）" });
    });
    if (payload) req.write(payload);
    req.end();
  });
}

/**
 * GET against the capability server, for the query-transport families.
 *
 * Returns `{ ok: true, body }` or `{ ok: false, error, code }`. Never throws.
 */
export function call(path, params, timeoutMs) {
  const query = params
    ? "?" + Object.entries(params)
        .filter(([, v]) => v !== undefined && v !== null)
        .map(([k, v]) => encodeURIComponent(k) + "=" + encodeURIComponent(v))
        .join("&")
    : "";
  return send({ method: "GET", path: path + query, timeoutMs: timeoutMs || TIMEOUTS[path] || 8000 });
}

/**
 * POST one operation envelope to `/browser`.
 *
 * The App's adapter expects `{op, ...args}` and answers with its own result object. `op` is the wire operation measured from
 * `DshBrowserCall`, not the tool id, because those differ: `browser_tabs` is one tool over four operations.
 */
export function callOperation(path, op, args, timeoutMs) {
  return send({
    method: "POST",
    path,
    body: { op, ...args },
    timeoutMs: timeoutMs || OP_TIMEOUTS[op] || 20000,
  });
}

/** Normalise a server reply into a tool result. */
export function unwrap(reply) {
  if (!reply.ok) {
    return { ok: false, error: reply.error };
  }
  const body = reply.body || {};
  if (body.ok !== true) {
    return { ok: false, error: body.error || GUIDE_TEXT };
  }
  return { ok: true, body };
}

/** Copy only declared fields that are present. */
export function pick(body, fields) {
  const out = {};
  for (const field of fields) {
    if (body[field] !== undefined) out[field] = body[field];
  }
  return out;
}

export function privilegedAvailable() {
  return process.env.ROOT_AVAILABLE === "1" || process.env.SHIZUKU_AVAILABLE === "1";
}
