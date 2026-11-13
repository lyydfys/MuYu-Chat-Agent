/**
 * MCA mobile adaptation layer - the declared contract.
 *
 * This package does **not** inject anything. The layer is injected by
 * `DshAndroidRuntimeAssembly.installMobileSeam()`, which reads two assets and hands them to
 * `DshMobilePluginManifest.indexMjs()`. This module exists so the contract those two assets honour is written
 * down in one place, machine-checkably, instead of living only in a 27 KB JS header and a Kotlin generator.
 *
 * Why that matters: the generator publishes a `window.__mcaMobile` config object built from its own key list,
 * while the JS reads a different key list. Measured on 2026-11-12 the two disagreed - the generator sends 7 keys,
 * the JS honours 4 of them, and it honours 2 the generator never sends. Nobody would notice from reading either
 * side alone, because a missing key simply falls back to its documented default.
 *
 * Consumers:
 *   - `test/contract.test.mjs` compares this record against the real assets and fails on drift,
 *   - the App side can read `honouredOnes` to know which switches actually do something.
 */

/** Asset paths, relative to `core/dsh-runtime/src/main/assets`. */
export const ASSETS = Object.freeze({
  js: 'dsh-seam/mca-mobile/mobile.js',
  css: 'dsh-seam/mca-mobile/mobile.css',
});

/**
 * The toggles the injected JS actually reads, via `flag(name, fallback)`.
 *
 * `default` is the documented fallback used when the key is absent or is not a boolean. Measured from the
 * `var OPTIONS = { ... }` table in the live asset, not from the generator's key list.
 */
export const TOGGLES = Object.freeze([
  { name: 'keyboard', default: true, feature: 'soft-keyboard viewport correction' },
  { name: 'iterator', default: true, feature: 'Iterator.prototype.join polyfill' },
  { name: 'xterm', default: true, feature: 'terminal focus handling' },
  { name: 'enterRemap', default: true, feature: 'bare Enter remap for soft keyboards' },
  { name: 'focusGuard', default: true, feature: 'focus containment' },
  { name: 'allowProgrammaticFocus', default: false, feature: 'permit script-driven focus' },
  // Zeroes the frame's third grid track only when the rightbar is shown on a narrow viewport. Expressed as a
  // script+style seam so no official package is modified (DSH_PARITY sections 159-165).
  { name: 'rightbarTrack', default: true, feature: 'rightbar track zeroing on narrow viewports' },
]);

/**
 * Keys the App generator sends that the JS does **not** read.
 *
 * Kept as a record of a known divergence rather than deleted, because the fix is on one side or the other and a
 * silent removal would erase the evidence that the sides disagree.
 */
export const UNCONSUMED = Object.freeze([
  { name: 'appVersion', note: 'sent by the generator; no read site in the asset' },
  { name: 'locale', note: 'sent by the generator; no read site in the asset' },
  { name: 'fontSizePx', note: 'sent by the generator; no read site in the asset' },
]);

/**
 * Keys the JS honours that the App generator does **not** send.
 *
 * These are not broken - each falls back to its documented default - but the App cannot currently change them.
 */
export const UNREACHABLE = Object.freeze([
  { name: 'focusGuard', default: true },
  { name: 'allowProgrammaticFocus', default: false },
  { name: 'rightbarTrack', default: true },
]);

/** CSS custom properties the JS publishes for the stylesheet to consume. */
export const CSS_PROPERTIES = Object.freeze(['--mca-kb-height', '--mca-page-cap', '--mca-rb-tracks']);

/** Which parity items this layer is responsible for. */
export const PARITY_ITEMS = Object.freeze([
  { item: 1, description: 'soft-keyboard adaptation', by: 'keyboard toggle + --mca-kb-height' },
  { item: 2, description: 'Enter / Ctrl+Enter send', by: 'enterRemap toggle' },
  { item: 3, description: 'Iterator.prototype.join polyfill', by: 'iterator toggle' },
]);

/** Names of the toggles that have an effect today, for callers that only need the working set. */
export function honouredToggles() {
  return TOGGLES.filter((toggle) => !UNREACHABLE.some((u) => u.name === toggle.name));
}

/** True when the App's generator key list is a strict superset of what the assets honour. */
export function generatorMatchesAssets(generatorKeys) {
  const honoured = new Set(TOGGLES.map((t) => t.name));
  const sent = new Set(generatorKeys);
  const missing = [...honoured].filter((k) => !sent.has(k));
  const extra = [...sent].filter((k) => !honoured.has(k));
  return { exact: missing.length === 0 && extra.length === 0, missing, extra };
}
