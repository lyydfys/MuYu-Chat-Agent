/**
 * Mirrors the Kotlin grading so the host and the app cannot disagree about what needs confirmation.
 *
 * A disagreement would be worse than no grading at all: the app would consider an operation routine while the host asked the user
 * about it, or the reverse. These cases are written from the Kotlin test's own expectations for that reason.
 */
import { test } from "node:test";
import assert from "node:assert/strict";

import { RiskLevel, gradeDeviceOperation, requiresApproval } from "../risk.mjs";

test("observation tools are read only", () => {
  for (const tool of ["android_a11y_status", "android_screen", "android_dump", "android_screenshot", "android_usage"]) {
    assert.equal(gradeDeviceOperation(tool), RiskLevel.ReadOnly, tool);
  }
});

test("acting tools are side effects by default", () => {
  for (const tool of ["android_tap", "android_type", "android_swipe", "android_scroll", "android_back"]) {
    assert.equal(gradeDeviceOperation(tool), RiskLevel.SideEffect, tool);
  }
});

test("settings and payment surfaces are high impact", () => {
  assert.equal(gradeDeviceOperation("android_tap", { packageName: "com.android.settings" }), RiskLevel.HighImpact);
  assert.equal(gradeDeviceOperation("android_tap", { packageName: "com.example.wallet" }), RiskLevel.HighImpact);
});

test("destructive typing is high impact on a harmless package", () => {
  assert.equal(
    gradeDeviceOperation("android_type", { packageName: "com.example.notes", text: "删除全部笔记" }),
    RiskLevel.HighImpact
  );
  assert.equal(gradeDeviceOperation("android_type", { text: "confirm transfer" }), RiskLevel.HighImpact);
});

test("ordinary typing stays a side effect", () => {
  assert.equal(
    gradeDeviceOperation("android_type", { packageName: "com.example.notes", text: "hello world" }),
    RiskLevel.SideEffect
  );
});

test("grading never yields a refusal", () => {
  const levels = Object.values(RiskLevel);
  for (const pkg of ["com.android.settings", "com.example.wallet", "com.example.notes"]) {
    const level = gradeDeviceOperation("android_tap", { packageName: pkg });
    assert.ok(levels.includes(level), "grading must always produce a level for " + pkg);
  }
  assert.equal(requiresApproval(RiskLevel.ReadOnly), false);
  assert.equal(requiresApproval(RiskLevel.SideEffect), false);
  assert.equal(requiresApproval(RiskLevel.HighImpact), true);
});
