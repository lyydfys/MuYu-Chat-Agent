/**
 * Guard: the declared mobile contract must match the two live assets.
 *
 * The record in `contract.mjs` is only useful if it is checked. This compares it against the actual bytes of
 * `mobile.js` / `mobile.css` on every run:
 *
 *   * every declared toggle must appear in a real `flag('name', default)` call,
 *   * the declared default must equal the default in that call,
 *   * every `flag(...)` call must be declared (so a newly added switch cannot go unrecorded),
 *   * declared CSS custom properties must be both set by the JS and consumed by the CSS,
 *   * the assets must exist and be non-trivial.
 *
 * Skip (not fail) when the assets are absent: this package is publishable without the payload tree, and a
 * missing input is not a defect.
 */
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

import {
  ASSETS,
  CSS_PROPERTIES,
  TOGGLES,
  UNCONSUMED,
  UNREACHABLE,
  generatorMatchesAssets,
  honouredToggles,
} from '../contract.mjs';

const here = dirname(fileURLToPath(import.meta.url));
// test -> mca-dsh-client-mobile, ... -> packages, ... -> mca-dsh, ... -> third_party, ... -> repo root.
// Depth computed, not guessed: five levels up from `packages/mca-dsh-client-mobile/test` is the repo root.
const REPO = resolve(here, '../../../../..');
const ASSET_ROOT = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'assets');
const JS_PATH = join(ASSET_ROOT, ASSETS.js);
const CSS_PATH = join(ASSET_ROOT, ASSETS.css);
const PRESENT = existsSync(JS_PATH) && existsSync(CSS_PATH);

const js = () => readFileSync(JS_PATH, 'utf8');
const css = () => readFileSync(CSS_PATH, 'utf8');

/** Every `flag('name', default)` call in the asset. */
function declaredFlags(text) {
  const out = new Map();
  const re = /flag\(\s*'([^']+)'\s*,\s*(true|false)\s*\)/g;
  let m;
  while ((m = re.exec(text)) !== null) out.set(m[1], m[2] === 'true');
  return out;
}

test('the two assets exist and are non-trivial', { skip: !PRESENT }, () => {
  const jsText = js();
  const cssText = css();
  assert.ok(jsText.length > 10_000, 'mobile.js looks truncated: ' + jsText.length + ' bytes');
  assert.ok(cssText.length > 1_000, 'mobile.css looks truncated: ' + cssText.length + ' bytes');
});

test('every declared toggle appears as a real flag() call with the recorded default', { skip: !PRESENT }, () => {
  const real = declaredFlags(js());
  for (const toggle of TOGGLES) {
    assert.ok(real.has(toggle.name), 'declared toggle has no flag() call in the asset: ' + toggle.name);
    assert.equal(
      real.get(toggle.name),
      toggle.default,
      toggle.name + ' default is ' + real.get(toggle.name) + ' in the asset, contract says ' + toggle.default,
    );
  }
});

test('every flag() call in the asset is declared, so a new switch cannot go unrecorded', { skip: !PRESENT }, () => {
  const real = declaredFlags(js());
  const declared = new Set(TOGGLES.map((t) => t.name));
  const missing = [...real.keys()].filter((name) => !declared.has(name)).sort();
  assert.deepEqual(missing, [], 'asset has flag() calls the contract omits: ' + missing.join(', '));
});

test('declared CSS custom properties are set by the JS and consumed by the CSS', { skip: !PRESENT }, () => {
  const jsText = js();
  const cssText = css();
  for (const property of CSS_PROPERTIES) {
    assert.ok(jsText.includes(property), 'JS does not set ' + property);
    assert.ok(cssText.includes(property), 'CSS does not consume ' + property);
  }
});

test('unconsumed and unreachable key lists stay accurate', { skip: !PRESENT }, () => {
  const jsText = js();
  // Keys the generator sends but the asset never reads must really be absent.
  for (const entry of UNCONSUMED) {
    assert.ok(
      !jsText.includes(entry.name),
      entry.name + ' was declared unconsumed but now appears in the asset - update the contract',
    );
  }
  // Keys honoured by the asset but not sent by the generator must be declared as toggles.
  const declared = new Set(TOGGLES.map((t) => t.name));
  for (const entry of UNREACHABLE) {
    assert.ok(declared.has(entry.name), 'unreachable key must also be a declared toggle: ' + entry.name);
    const toggle = TOGGLES.find((t) => t.name === entry.name);
    assert.equal(toggle.default, entry.default, entry.name + ': default disagrees between the two lists');
  }
});

test('generatorMatchesAssets reports the measured divergence honestly', () => {
  // The generator's BOOLEAN_KEYS / STRING_KEYS / fontSizePx, as DshMobilePluginManifest builds them.
  const generatorKeys = ['keyboard', 'iterator', 'xterm', 'enterRemap', 'appVersion', 'locale', 'fontSizePx'];
  const result = generatorMatchesAssets(generatorKeys);

  assert.equal(result.exact, false, 'the generator does not send every honoured toggle');
  // The rule is "the generator omits exactly the toggles recorded as unreachable"; the count is incidental, and the record
  // grows when a new switch is declared without a generator side. Deriving the set keeps the guard checking the rule while
  // still failing if the generator omits a toggle that is NOT recorded.
  assert.deepEqual(
    result.missing.sort(),
    UNREACHABLE.map((entry) => entry.name).sort(),
    'the generator is expected to omit exactly the toggles recorded in UNREACHABLE',
  );
  assert.deepEqual(
    result.extra.sort(),
    ['appVersion', 'fontSizePx', 'locale'],
    'the generator is expected to send exactly these three unconsumed keys',
  );
});

test('honouredToggles returns the switches that actually do something', () => {
  const honoured = honouredToggles();
  const names = honoured.map((t) => t.name).sort();
  assert.deepEqual(names, ['enterRemap', 'iterator', 'keyboard', 'xterm']);
});

test('the parity mapping covers items 1, 2 and 3 and nothing else', async () => {
  const { PARITY_ITEMS } = await import('../contract.mjs');
  assert.deepEqual(PARITY_ITEMS.map((p) => p.item).sort(), [1, 2, 3]);
});
