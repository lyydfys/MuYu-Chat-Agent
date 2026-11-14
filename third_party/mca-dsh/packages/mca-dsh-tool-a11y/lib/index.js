/**
 * @mca/dsh-tool-a11y - the twelve accessibility tools, served through MCA's own capability bridge.
 *
 * WHAT THIS REPLACES
 *
 * The reference package reached Android two ways: the accessibility tools over its own loopback HTTP port, and the rest
 * through `app_process`/`rish` shell calls. MCA already runs a typed capability server with a per-process token, so this
 * package has exactly one transport and no shell. That is the point of the rewrite: one Android capability path, ours.
 *
 * WHAT MUST NOT CHANGE
 *
 * The model-facing contract is fixed by `lib/contract-tools.js`, generated from measured fixtures. Tool ids, parameter
 * names and descriptions, and output schemas are identical to what the model already learned. This file adds behaviour
 * only: how each tool turns arguments into one bounded request, and how the reply is trimmed to fields the declared
 * schema allows.
 *
 * RESULT DISCIPLINE
 *
 * `output.schema` is `additionalProperties: false`, so every result is built field by field from an explicit allow list.
 * Spreading the server body wholesale would make results invalid as soon as our server emitted one extra diagnostic
 * field - which it does: the wire vocabulary is 55 fields, far wider than any single tool declares.
 */

import { defineTool } from "@deepseek-ai/dsh-tools";

import { TOOL_CONTRACT } from "./contract-tools.js";
import { call, unwrap, pick, coords, GUIDE_TEXT, hasToken } from "./transport.js";
import { RiskLevel, gateDecision, gradeDeviceOperation } from "./risk.js";

export const name = "mca-tool-a11y";

/**
 * Cordis needs `tools` to register a tool at all. There is deliberately no `webServer` or `http` injection: every route
 * this package talks to lives in the App, not in the Node host.
 */
// Cordis here accepts only the ARRAY form; the { required, optional } object silently prevented the plugin from mounting
// (device evidence: tools dropped from 12 to 5). The approval service is therefore acquired with the runtime API
// ctx.inject([...], scope => ...) instead of a static declaration.
export const inject = ["tools"];

/** Absolute pixel coordinates, forwarded as numbers. */
const ABS = ["x", "y"];
/** Fractional coordinates, forwarded as numbers; preferred by the description because they survive screenshot scaling. */
const FRAC = ["fx", "fy"];

/**
 * Fields each tool may return, derived from the contract's own schema text.
 *
 * Reading them out of the generated schema instead of listing them twice means the allow list cannot disagree with the
 * declaration the model was given.
 */
function declaredFields(schemaText) {
  const out = new Set();
  for (const m of schemaText.matchAll(/* JSON first: the schema is emitted as JSON text, so property names and the value keyword carry quotes. Quotes are
   optional on both so the same scan still reads the older expression-shaped fixture. */
  /"?([A-Za-z_]\w*)"?\s*:\s*\{\s*"?(?:type|required)"?\s*:/g)) {
    if (m[1] !== "type" && m[1] !== "required") out.add(m[1]);
  }
  return [...out];
}

const ALLOW = Object.fromEntries(
  TOOL_CONTRACT.map((t) => [t.id, declaredFields(t.outputSchema)])
);

/**
 * Inverse of the contract's parameter map: what the capability server expects in its query string.
 *
 * The server takes lowercase scalar names; two of our parameter names differ (`durationMs` -> `duration`, `paste` ->
 * `paste`). Anything not listed is forwarded under its own name, so a new parameter cannot silently vanish.
 */
const RENAMES = {
  durationMs: "duration",
};

function queryFor(toolId, args) {
  const spec = TOOL_CONTRACT.find((t) => t.id === toolId);
  const params = {};
  for (const pname of Object.keys(spec.parameters)) {
    const value = args[pname];
    if (value === undefined || value === null) continue;
    const key = RENAMES[pname] || pname;
    if (typeof value === "boolean") {
      params[key] = value ? "true" : "false";
    } else if (typeof value === "object") {
      params[key] = JSON.stringify(value);
    } else {
      params[key] = String(value);
    }
  }
  return params;
}

/**
 * One tool body.
 *
 * A tool never throws: a refused capability becomes `{ ok: false, error }`, which the model can read and act on. Turning a
 * bridge failure into an exception would abort the whole turn over a capability the user may not have enabled yet.
 */
async function run(toolId, args) {
  const spec = TOOL_CONTRACT.find((t) => t.id === toolId);
  const reply = await call(spec.endpoint, queryFor(toolId, args));
  const result = unwrap(reply);
  if (!result.ok) {
    return { ok: false, error: result.error };
  }
  const kept = pick(result.body, ALLOW[toolId]);
  return { ok: true, ...kept };
}

/**
 * Tools whose arguments must be validated before a request is sent, so the model gets a specific correction instead of a
 * server-side rejection.
 */
function requireAnyOf(toolId, args, groups) {
  for (const group of groups) {
    if (group.every((key) => args[key] === undefined || args[key] === null)) {
      return {
        ok: false,
        error: `${toolId} 需要至少一个参数：${group.join(" / ")}`,
      };
    }
  }
  return null;
}

/**
 * Renders a tool result for the model.
 *
 * Required by the host whenever an output is declared: it calls `output.render` unconditionally and reports "userRender is
 * not a function" when it is missing, even though the tool ran. The text stays factual - the tool's own error on failure,
 * otherwise a success line with the returned fields - so the model can answer questions about the result.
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

export function apply(ctx, config) {
  const policy = config && typeof config === "object" ? config : {};
  const requireApproval = policy.requireApprovalForHighImpact === true;
  const injected = typeof policy.approveHighImpact === "function" ? policy.approveHighImpact : null;
  // Official seam: ApprovalService.request resolves to a closed outcome where "allowed-once" is the only grant. Anything else -
  // cancelled, unavailable, or a value outside the vocabulary - is not consent, which is why the comparison is exact.
  // Reading an unregistered service off a cordis context THROWS; doing it unguarded took the whole plugin down with it,
  // which is how twelve tools vanished from the roster. Lookup is now defensive and never fatal.
  let service = null;
  // Acquired through the runtime injection API the official packages use, not by reading ctx.approval (which throws when the
  // service is unregistered) and not by a static declaration (the object form silently prevented this plugin from mounting).
  // Resolution may happen after apply() returns, so service is read again each time an approver is built.
  try {
    if (ctx && typeof ctx.inject === "function") {
      ctx.inject(["approval"], (scope) => {
        const candidate = scope ? scope.approval : null;
        if (candidate && typeof candidate.request === "function") service = candidate;
        return () => { service = null; };
      });
    }
  } catch (error) {
    // Optional by contract: the gate reports approval-unavailable and refuses high-impact calls.
    service = null;
  }

  /**
   * Builds the approver for one call. Returns null when nothing can answer, which the gate reports as approval-unavailable.
   */
  const approverFor = (spec, args, exec) => {
    if (injected) return () => injected({ toolId: spec.id, level: RiskLevel.HighImpact, args });
    if (!service) return null;
    if (!exec || !exec.agent) return null;
    return async () => {
      const outcome = await service.request({
        agent: exec.agent,
        toolName: spec.id,
        reason: `${spec.id} 的目标是高影响界面（${describeTarget(args)}）`,
        signal: exec.signal
      });
      return outcome === "allowed-once";
    };
  };

  /** Names what made the call high impact, for the question the user is asked. */
  const describeTarget = (args) => {
    const pkg = args && typeof args.package === "string" ? args.package : "";
    const text = args && typeof args.text === "string" ? args.text.slice(0, 40) : "";
    if (pkg) return pkg;
    if (text) return "输入：" + text;
    return "未指明目标";
  };

  for (const spec of TOOL_CONTRACT) {
    ctx.tools.register(
      defineTool({
        name: spec.id,
        description: spec.description,
        parameters: spec.parameters,
        output: { schema: JSON.parse(spec.outputSchema), render: renderToolResult },
        async execute(args, exec) {
          // Risk gate: HighImpact operations may require confirmation. Inert unless the host enables it, and never a silent yes -
          // if the feature is on but no approver is available, the call stops instead of proceeding.
          if (requireApproval) {
            const level = gradeDeviceOperation(spec.id, {
              packageName: args && typeof args.package === "string" ? args.package : undefined,
              text: args && typeof args.text === "string" ? args.text : undefined
            });
            let approved = false;
            const approver = approverFor(spec, args, exec);
            const available = approver !== null;
            if (available) {
              try {
                approved = (await approver()) === true;
              } catch {
                // A throwing approver is not an approval.
                approved = false;
              }
            }
            if (level === RiskLevel.HighImpact) {
              const decision = gateDecision({ level, required: true, approvalAvailable: available, approved });
              if (!decision.proceed) {
                return {
                  ok: false,
                  error: decision.reason === "approval-unavailable"
                    ? `${spec.id} 需要确认，但当前没有可用的审批通道`
                    : `${spec.id} 的高影响操作未获批准`
                };
              }
            }
          }

          // Two tools take position input; asking for one axis without the other is the common mistake, and catching it
          // here names the missing axis instead of failing inside the service.
          if (spec.id === "android_hold" || spec.id === "android_swipe") {
            const needsX = (args.x !== undefined || args.fx !== undefined);
            const needsY = (args.y !== undefined || args.fy !== undefined);
            if (!needsX || !needsY) {
              return { ok: false, error: `${spec.id} 需要 x/y 或 fx/fy（两条轴都要）` };
            }
          }
          if (spec.id === "android_tap") {
            const any = requireAnyOf(spec.id, args, [["text", "desc", "x", "y", "fx", "fy"]]);
            if (any) return any;
          }
          return run(spec.id, args);
        },
      })
    );
  }
}

/** Exposed for tests: the allow lists actually in force, keyed by tool id. */
export const _internals = { ALLOW, queryFor, declaredFields, GUIDE_TEXT, hasToken };
