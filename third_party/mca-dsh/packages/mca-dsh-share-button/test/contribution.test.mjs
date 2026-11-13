/**
 * Prove the share button declaration is ACCEPTED by the real v1 schema and lands where the plan wants it.
 *
 * WHY THIS TEST EXISTS
 *
 * `@mca/dsh-share-button` carries no code - it is a declaration plus this test. That is only legitimate if the existing
 * machinery accepts the declaration and places the action on a surface the frontend actually renders. So the test pushes
 * the real manifest through the real `parseManifest` and `composeContributions`, and asserts the whole path.
 *
 * It already caught two genuine mistakes while being written:
 *
 *     1. `mcaDsh.v`                       -> the schema requires `version`
 *     2. `mcaDsh.contributes.…actions`    -> the v1 vocabulary is `mcaDsh.actions`, keyed by surface
 *
 * Both were reported as typed issues rather than silently ignored, which is why the assertions below check `issues`
 * explicitly and not only the outcome.
 */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

import { parseManifest } from '../../mca-dsh-slot/lib/manifest.mjs';
import { PROTOCOL, composeContributions } from '../../mca-dsh-host-slot/index.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const MANIFEST = JSON.parse(readFileSync(join(HERE, '..', 'package.json'), 'utf8'));
const SURFACE = 'conversation.input.dock';

test('the manifest uses the v1 vocabulary the parser expects', () => {
  const parsed = parseManifest(MANIFEST);
  assert.equal(parsed.state, 'ok', 'the manifest must parse as ok');
  assert.ok(parsed.plugin !== null, 'the manifest must produce a plugin declaration');
  assert.deepEqual(parsed.issues, [], 'a valid v1 declaration produces NO issues at all');
  assert.deepEqual(Object.keys(parsed.plugin.actions), [SURFACE]);
});

test('the declared action is well formed', () => {
  const actions = MANIFEST?.mcaDsh?.actions?.[SURFACE];
  assert.ok(Array.isArray(actions) && actions.length === 1, 'exactly one action is declared');
  const action = actions[0];
  assert.equal(action.id, 'mca-share-card');
  assert.equal(action.label, '分享');
  assert.equal(action.labelLong, '分享此对话');
  // The schema's own limits, restated so a longer label fails here instead of on a device.
  assert.ok(action.label.length <= 10, 'label is capped at 10 characters');
  assert.ok(action.labelLong.length <= 12, 'labelLong is capped at 12 characters');
});

test('the composer accepts the declaration rather than refusing it', () => {
  const composed = composeContributions({
    entries: [{ name: MANIFEST.name, packageJson: MANIFEST }]
  });
  assert.equal(composed.protocol, PROTOCOL);

  const provider = composed.providers.find((p) => p.name === MANIFEST.name);
  assert.ok(provider, 'the provider must appear in the composed table');
  assert.equal(provider.accepted, true, 'the declaration must be accepted, not refused');
  assert.deepEqual(composed.issues, [], 'a valid declaration composes with no issues');
});

test('exactly one action lands on the assistant-actions surface', () => {
  const composed = composeContributions({
    entries: [{ name: MANIFEST.name, packageJson: MANIFEST }]
  });
  const surface = composed.surfaces[SURFACE];
  assert.ok(Array.isArray(surface), 'the surface must exist in the table');
  assert.equal(surface.length, 1, 'one share action, no more');

  const action = surface[0];
  assert.equal(action.id, 'mca-share-card');
  assert.equal(action.label, '分享');
  assert.equal(action.labelLong, '分享此对话');
  assert.equal(action.provider, MANIFEST.name, 'the action must be attributed to its declaring package');
});

test('nothing is dropped and nothing is truncated', () => {
  const composed = composeContributions({
    entries: [{ name: MANIFEST.name, packageJson: MANIFEST }]
  });
  assert.equal(composed.truncated, false);
  assert.deepEqual(composed.dropped, {
    packages: 0, actions: 0, strip: 0, panels: 0, unknownSurface: 0
  });
});

test('a composer action creates no strip and no panel', () => {
  const composed = composeContributions({
    entries: [{ name: MANIFEST.name, packageJson: MANIFEST }]
  });
  assert.deepEqual(composed.strip, [], 'an action must not create a strip entry');
  assert.deepEqual(composed.panels, [], 'an action must not create a panel');
  assert.equal(composed.providers.length, 1);
});
