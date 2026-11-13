/**
 * Guard: the served page really carries our injected layer, and the official frontend is intact in it.
 *
 * This asserts against a CAPTURED ARTEFACT (the HTML the device actually served), not against prose or against the
 * transform simulation. That distinction matters: the transform test predicts 34,615 B while the device served 73,196 B,
 * because the real page also carries the official plugin preload chain. A guard on the captured file keeps both facts
 * straight and stops anyone "simplifying" the claim back to the transform number.
 */
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const here = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(here, '../../../../..');
const SERVED = join(REPO, 'artifacts', 'dsh-verify', '20261112-device-newbuild', 'served-index.html');
const HAVE = existsSync(SERVED);

const read = () => readFileSync(SERVED, 'utf8');

test('our injected style and script are in the served page', { skip: !HAVE }, () => {
  const s = read();
  assert.ok(s.includes('<style data-mca-mobile="1">'),
    'the injected CSS tag must be present with our marker attribute');
  assert.ok(s.includes('<script data-mca-mobile="1">'),
    'the injected JS tag must be present with our marker attribute');
});

test('the marker appears exactly three times, split head/body', { skip: !HAVE }, () => {
  const s = read();
  const count = (s.match(/data-mca-mobile/g) || []).length;
  assert.equal(count, 3, 'one in head (style), two in body (script + marker)');
  const headEnd = s.toLowerCase().indexOf('</head>');
  assert.ok(headEnd > 0, 'the served page must still have a closing head');
  const headCount = (s.slice(0, headEnd).match(/data-mca-mobile/g) || []).length;
  const bodyCount = (s.slice(headEnd).match(/data-mca-mobile/g) || []).length;
  assert.equal(headCount, 1, 'the style lands in head');
  assert.equal(bodyCount, 2, 'the script lands in body');
});

test('the mobile layer\'s own shape-check markers survive into the page', { skip: !HAVE }, () => {
  const s = read();
  // DshMobilePluginManifest shape-checks the source for these two tokens before injecting it.
  assert.ok(s.includes('__mcaMobile'), 'the installer shape-check marker must be in the served page');
  assert.ok(s.includes('visualViewport'), 'the installer shape-check marker must be in the served page');
});

test('the official frontend is intact in the very same page', { skip: !HAVE }, () => {
  const s = read();
  for (const needle of ['<div id="root"></div>', 'index-BgUyXZcc.js', 'vendor-BUMdD3V7.js', 'DeepSeek Harness']) {
    assert.ok(s.includes(needle), 'official frontend element missing from the served page: ' + needle);
  }
});

test('the served page is LARGER than the transform simulation, for a recorded reason', { skip: !HAVE }, () => {
  const s = read();
  // The transform test only modelled our own row (1,046 -> 34,615). The real page additionally carries the official
  // dsh-client-modules preload chain. Asserting the direction keeps the explanation honest in both places.
  assert.ok(s.length > 34615,
    'the served page must exceed the transform-only size, because it also carries the official plugin preloads');
  assert.ok(s.includes('plugins/??'), 'the official plugin preload chain is the reason for the larger size');
});

test('the dist/index.html viewport patch is live in the served page', { skip: !HAVE }, () => {
  const s = read();
  assert.ok(s.includes('maximum-scale=1.0'), 'the zoom lock must be served');
  assert.ok(s.includes('user-scalable=no'), 'the zoom lock must be served');
});
