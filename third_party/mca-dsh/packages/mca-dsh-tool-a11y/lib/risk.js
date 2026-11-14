/**
 * Device-operation risk grading, shared by every MCA tool family.
 *
 * The host side needs the same judgement the app already makes (DeviceOperationRisk.kt), because the approval question has to be
 * asked from the host where the approval service lives - not from the app process, which has no access to it.
 *
 * The invariant is the same and is the reason this file exists at all: grading decides how many confirmation steps an operation
 * takes, NEVER whether it is allowed. A sensitive package is HighImpact, not refused.
 */

export const RiskLevel = Object.freeze({
  ReadOnly: "ReadOnly",
  SideEffect: "SideEffect",
  HighImpact: "HighImpact"
});

/** Tools that only observe. Anything not listed grades as at least SideEffect. */
const READ_ONLY_TOOLS = new Set([
  "android_a11y_status",
  "android_screen",
  "android_dump",
  "android_screenshot",
  "android_usage",
  "android_touch_status",
  "android_vscreen_status"
]);

/** Packages whose contents are settings, payment or system administration. */
const SENSITIVE_PACKAGE_MARKERS = [
  "settings",
  "security",
  "permission",
  "packageinstaller",
  "payment",
  "wallet",
  "bank",
  "pay"
];

/** Text that, when typed, changes state the user cannot see afterwards. */
const DESTRUCTIVE_INPUT_MARKERS = [
  "删除", "卸载", "清空", "格式化", "支付", "转账", "付款", "授权",
  "delete", "uninstall", "erase", "format", "pay", "transfer"
];

/**
 * Grades a device operation.
 *
 * @param {string} toolId model-facing tool id, e.g. `android_tap`
 * @param {{packageName?: string, text?: string}} [context]
 * @returns {string} one of RiskLevel
 */
export function gradeDeviceOperation(toolId, context = {}) {
  const id = typeof toolId === "string" ? toolId : "";
  if (READ_ONLY_TOOLS.has(id)) return RiskLevel.ReadOnly;

  const target = typeof context.packageName === "string" ? context.packageName.trim().toLowerCase() : "";
  if (target.length > 0 && SENSITIVE_PACKAGE_MARKERS.some((marker) => target.includes(marker))) {
    return RiskLevel.HighImpact;
  }

  const typed = typeof context.text === "string" ? context.text.trim().toLowerCase() : "";
  if (typed.length > 0 && DESTRUCTIVE_INPUT_MARKERS.some((marker) => typed.includes(marker))) {
    return RiskLevel.HighImpact;
  }

  return RiskLevel.SideEffect;
}

/** True when the operation must be confirmed before it runs. Never a denial. */
export function requiresApproval(level) {
  return level === RiskLevel.HighImpact;
}

/**
 * Decides what a tool should do about an approval requirement.
 *
 * Kept as a pure function so the policy is testable without a host: the caller supplies whether it could even ask, and what the
 * answer was. The rule that matters is the second branch - an approval that COULD NOT BE ASKED must not silently become consent,
 * because that is how a safety gate turns into a no-op the day the approval service is missing.
 *
 * @param {{level: string, approvalAvailable?: boolean, approved?: boolean, required?: boolean}} input
 * @returns {{proceed: boolean, reason: string}}
 */
export function gateDecision(input) {
  const level = input?.level;
  const required = input?.required === true && level === RiskLevel.HighImpact;

  if (!required) return { proceed: true, reason: "no-approval-needed" };
  if (input.approvalAvailable !== true) return { proceed: false, reason: "approval-unavailable" };
  if (input.approved === true) return { proceed: true, reason: "approved" };
  return { proceed: false, reason: "not-approved" };
}

