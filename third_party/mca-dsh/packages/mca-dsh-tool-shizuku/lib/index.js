/**
 * Shared registration for the MCA tool packages: mca-tool-shizuku.
 *
 * The reference packages reached Android two ways: some tools over a loopback port, others through
 * `app_process`/`rish`/`su`. This package has exactly one path - the App's typed capability routes, guarded by the
 * per-process local token - and no shell.
 *
 * The model-facing contract is fixed by `lib/contract-tools.js`, generated from a runtime reflection of the reference
 * package's own `defineTool` calls. Descriptions are verbatim because they are the model's selection signal. This file
 * adds behaviour only, and it branches on `TRANSPORT.envelope` rather than forking per family: the query families use
 * one GET route per tool, browser uses one POST route for ten tools.
 */

import { defineTool } from "@deepseek-ai/dsh-tools";

import { TOOL_CONTRACT, PRIVILEGE, TRANSPORT } from "./contract-tools.js";
import { call, callOperation, unwrap, pick, GUIDE_TEXT, privilegedAvailable } from "./transport.js";

export const name = "__PLUGIN_NAME__";

/** Cordis needs `tools` to register a tool at all; no host HTTP service is used by this package. */
export const inject = ["tools"];

/** Fields a tool may return, read out of the schema the model was given so the two cannot disagree. */
function declaredFields(schema) {
  const out = new Set();
  for (const match of schema.matchAll(/* JSON first: the schema is emitted as JSON text, so property names and the value keyword carry quotes. Quotes are
   optional on both so the same scan still reads the older expression-shaped fixture. */
  /"?([A-Za-z_]\w*)"?\s*:\s*\{\s*"?(?:type|required)"?\s*:/g)) {
    if (match[1] !== "type" && match[1] !== "required") out.add(match[1]);
  }
  return [...out];
}

const ALLOW = Object.fromEntries(TOOL_CONTRACT.map((t) => [t.id, declaredFields(t.outputSchema)]));

/**
 * Query arguments for the GET families.
 *
 * A nested object parameter (`android_gesture`'s strokes, and the two deferred package tools) is forwarded as JSON under
 * the same name rather than flattened into invented keys. `durationMs` becomes `duration`, which is the name the bridge
 * reads.
 */
function queryFor(spec, args) {
  const params = {};
  for (const pname of Object.keys(spec.parameters || {})) {
    const value = args[pname];
    if (value === undefined || value === null) continue;
    if (typeof value === "boolean") params[pname] = value ? "true" : "false";
    else if (typeof value === "object") params[pname] = JSON.stringify(value);
    else params[pname] = String(value);
  }
  if (params.durationMs !== undefined) {
    params.duration = params.durationMs;
    delete params.durationMs;
  }
  return params;
}

/**
 * Pick the wire operation for a tool.
 *
 * `browser_tabs` is one tool over four operations, so the operation is taken from the caller's own argument when it names
 * one; otherwise the tool's primary operation is used. An unrecognised value is reported rather than forwarded, because a
 * guess would be executed on the device.
 */
function operationFor(spec, args) {
  const model = spec.operationModel || "single";

  // `single`: the wire value is fixed; every argument passes through untouched.
  if (model === "single") {
    return { op: spec.primaryOperation || (spec.operations || [])[0], args: { ...args } };
  }

  // `subOp`: the wire value is fixed and a sub-operation travels as an argument, which the App's own enum defines.
  if (model === "subOp") {
    const sub = args.op ?? args.operation ?? args.action;
    if (sub === undefined || sub === null) {
      return { error: `${spec.id} 需要指定子操作：${(spec.subOperations || []).join(" / ")}` };
    }
    if (!(spec.subOperations || []).includes(String(sub))) {
      return { error: `${spec.id} 不支持的子操作 ${sub}；可用：${(spec.subOperations || []).join(" / ")}` };
    }
    return { op: spec.primaryOperation, args: { ...args } };
  }

  // `expands`: the caller's choice selects one of several distinct wire values (`tabs.list`, `tabs.new`, ...).
  const declared = spec.operations || [];
  if (declared.length <= 1) return { op: spec.primaryOperation, args: { ...args } };

  const candidate = args.op ?? args.operation ?? args.action ?? null;
  const stripped = { ...args };
  delete stripped.op;
  delete stripped.operation;
  delete stripped.action;

  if (candidate === null) {
    return { error: `${spec.id} 需要指定操作：${declared.join(" / ")}` };
  }
  // Accept either the full wire value (`tabs.list`) or its short form (`list`), since the tool description names both.
  if (declared.includes(String(candidate))) {
    return { op: String(candidate), args: stripped };
  }
  const short = declared.find((d) => d.split(".").pop() === String(candidate));
  if (short) return { op: short, args: stripped };
  return { error: `${spec.id} 不支持的操作 ${candidate}；可用：${declared.join(" / ")}` };
}

/** Reject a call that cannot succeed before a request is sent, naming what is missing. */
function rejectEarly(spec, args) {
  const needs = (keys) => keys.some((k) => args[k] !== undefined && args[k] !== null);

  if (spec.id === "android_swipe" || spec.id === "android_hold") {
    const hasX = needs(["x", "fx", "x1", "fx1"]);
    const hasY = needs(["y", "fy", "y1", "fy1"]);
    if (!hasX || !hasY) return { ok: false, error: `${spec.id} 需要 x/y 或 fx/fy（两条轴都要）` };
  }
  if (spec.id === "android_tap" && !needs(["text", "desc", "x", "y", "fx", "fy"])) {
    return { ok: false, error: "android_tap 需要至少一个参数：text / desc / x / y / fx / fy" };
  }
  if (spec.id === "android_gesture" && !needs(["strokes"])) {
    return { ok: false, error: "android_gesture 需要 strokes" };
  }
  return null;
}

async function run(spec, args) {
  let reply;
  if (TRANSPORT.envelope === "post") {
    const chosen = operationFor(spec, args);
    if (chosen.error) return { ok: false, error: chosen.error };
    reply = await callOperation(spec.endpoint, chosen.op, chosen.args);
  } else {
    reply = await call(spec.endpoint, queryFor(spec, args));
  }

  const result = unwrap(reply);
  if (!result.ok) return { ok: false, error: result.error };
  return { ok: true, ...pick(result.body, ALLOW[spec.id]) };
}

/**
 * Renders a tool result for the model.
 *
 * Required: the host calls `output.render` for every declared output and fails the call with "userRender is not a function"
 * when it is absent, even though the tool itself ran. The text stays factual - the tool's own error on failure, otherwise a
 * success line with the returned fields - so the model can answer questions about the result instead of seeing only "ok".
 */
function renderToolResult(_args, value) {
  if (value === null || value === undefined) return [{ type: "text", text: "工具未返回结果。" }];
  if (typeof value !== "object") return [{ type: "text", text: String(value) }];
  if (value.ok === false) {
    return [{ type: "text", text: "执行失败：" + (value.error || value.code || "未知错误") }];
  }
  // `ok` stays in the detail even though the line above already says the call succeeded: it is a declared field, and a model
  // asked for its value must be able to quote it rather than infer it from prose.
  const detail = JSON.stringify(value).slice(0, 4000);
  return [{ type: "text", text: "操作成功。" + (detail === "{}" ? "" : "\n" + detail) }];
}

export function apply(ctx) {
  // The reference gates a privileged subset on root/Shizuku. Reproducing that predicate keeps the roster identical on a
  // device without privilege instead of offering tools that would fail on their first call.
  const privileged = privilegedAvailable();
  for (const spec of TOOL_CONTRACT) {
    if (spec.requiresPrivilege && !privileged) continue;
    ctx.tools.register(
      defineTool({
        name: spec.id,
        description: spec.description,
        parameters: spec.parameters,
        output: { schema: JSON.parse(spec.outputSchema), render: renderToolResult },
        async execute(args) {
          return rejectEarly(spec, args) || run(spec, args);
        },
      })
    );
  }
}

/** Exposed for tests. */
export const _internals = { ALLOW, queryFor, operationFor, declaredFields, GUIDE_TEXT, privilegedAvailable, PRIVILEGE };
