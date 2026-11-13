/**
 * MCA capability bridge client for the accessibility tools.
 *
 * This is our own transport. It talks to the App-local capability server over loopback, authenticated with the
 * per-process local token, and it never shells out to app_process/rish - that was the second Android capability path
 * this rewrite exists to retire.
 *
 * Design notes that a reader needs before changing this file:
 *
 *   - Every call is bounded. A tool that hangs is worse than a tool that fails, because the model cannot recover from a
 *     silently stalled turn. Each endpoint declares its own budget because a screenshot and a key tap differ by an order
 *     of magnitude.
 *   - A missing token or a refused connection is reported as a normal tool failure (`ok: false` + a reason the model can
 *     act on), never thrown, so one broken capability cannot abort a whole turn.
 *   - The response is parsed defensively: a non-JSON body becomes a typed failure, because the server is inside the same
 *     APK and a malformed body means something real went wrong.
 */

import { request as httpRequest } from "node:http";

/** Port the App's accessibility capability server listens on. */
export const DEFAULT_PORT = 3181;

/** Per-endpoint time budgets. Screenshot and gesture are the slow ones. */
const TIMEOUTS = {
  "/status": 6000,
  "/touch-status": 6000,
  "/dump": 6000,
  "/tap": 8000,
  "/input": 8000,
  "/scroll": 8000,
  "/screenshot": 15000,
  "/swipe": 12000,
  "/hold": 12000,
  "/touch": 8000,
  "/gesture": 12000,
  "/back": 6000,
  "/home": 6000,
};

/** The guide text the model sees when the service is off; it is an instruction, not an error. */
export const GUIDE_TEXT =
  "无障碍服务未开启或不可用：请在手机系统设置 → 无障碍 →（已下载的服务/服务）→ 开启「MCA 屏幕助手」，然后打开 App 后重试。";

/** Resolved at call time so a test can set the environment without reloading the module. */
export function port() {
  const raw = process.env.APP_A11Y_PORT;
  const parsed = raw ? Number.parseInt(raw, 10) : DEFAULT_PORT;
  return Number.isFinite(parsed) && parsed > 0 ? parsed : DEFAULT_PORT;
}

/** True when the App injected the per-process token; without it every request is refused by design. */
export function hasToken() {
  return typeof process.env.APP_LOCAL_TOKEN === "string" && process.env.APP_LOCAL_TOKEN.length > 0;
}

/**
 * One GET against the capability server.
 *
 * Returns `{ ok: true, body }` on a parsed JSON reply, or `{ ok: false, error, code }`. It never throws: callers turn a
 * failure into a tool result so the model can see and react to it.
 */
export function call(path, params, timeoutMs) {
  return new Promise((resolve) => {
    if (!hasToken()) {
      // Not an error in the request; the App simply has not injected a token, so nothing can be authorised.
      resolve({ ok: false, code: "NO_TOKEN", error: GUIDE_TEXT });
      return;
    }

    const query = params
      ? "?" + Object.entries(params)
          .filter(([, v]) => v !== undefined && v !== null)
          .map(([k, v]) => encodeURIComponent(k) + "=" + encodeURIComponent(v))
          .join("&")
      : "";

    let settled = false;
    const finish = (value) => {
      if (!settled) {
        settled = true;
        resolve(value);
      }
    };

    const req = httpRequest(
      {
        host: "127.0.0.1",
        port: port(),
        path: path + query,
        method: "GET",
        timeout: timeoutMs || TIMEOUTS[path] || 8000,
        headers: { "X-DSH-Token": process.env.APP_LOCAL_TOKEN },
      },
      (res) => {
        let data = "";
        res.setEncoding("utf8");
        res.on("data", (chunk) => {
          data += chunk;
        });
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
      finish({ ok: false, code: "TIMEOUT", error: "无障碍服务响应超时" });
    });
    req.on("error", (err) => {
      finish({
        ok: false,
        code: "UNREACHABLE",
        error: "连不上无障碍服务（" + (err && err.code ? err.code : "unknown") + "）",
      });
    });
    req.end();
  });
}

/**
 * Normalise a server reply into a tool result.
 *
 * The server always answers with `ok`. When it says a capability is unavailable it also sends the guide text, which is
 * what the model needs - so it is promoted to `error` rather than lost.
 */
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

/**
 * Copy only the fields a caller asks for, and only when present.
 *
 * `additionalProperties: false` means an undeclared key makes the whole result invalid, so results are built field by
 * field instead of spread wholesale from the server body.
 */
export function pick(body, fields) {
  const out = {};
  for (const field of fields) {
    if (body[field] !== undefined) {
      out[field] = body[field];
    }
  }
  return out;
}

/** Build the query string params from fractional/absolute coordinate arguments, in the server's expected form. */
export function coords(args, spec) {
  const params = {};
  for (const key of spec) {
    if (args[key] !== undefined) {
      params[key] = String(Number(args[key]));
    }
  }
  return params;
}
