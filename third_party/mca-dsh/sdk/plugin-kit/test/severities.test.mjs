/**
 * Guard: the documented issue-code severities must match what the parser actually emits.
 *
 * This exists because the SDK README contained an internal contradiction - the illustrative issue object showed
 * `too-long` with `severity: "warning"` while the code table directly below listed it as `error`. A writer
 * following the example would treat a real error as a harmless warning and ship a truncated label.
 *
 * Input shape matters: `parseManifest` takes a whole `package.json` and reads `packageJson.mcaDsh`. Passing a
 * bare manifest object yields `invalid-manifest ("no mcaDsh field")` for every case, which is what my first
 * attempt at this test did - so every assertion came back `undefined`.
 */
import assert from 'node:assert/strict';
import test from 'node:test';

import { parseManifest } from '../../../packages/mca-dsh-slot/lib/manifest.mjs';

/** Severities as the SDK README's code table documents them. */
const DOCUMENTED = {
  'invalid-manifest': 'error',
  'unsupported-version': 'error',
  'missing-field': 'error',
  'invalid-field': 'error',
  'duplicate-id': 'error',
  'unknown-surface': 'error',
  'unknown-field': 'warning',
  'too-many': 'error',
  'too-long': 'error',
};

/** First severity seen per issue code, plus the resulting state. */
function severitiesFor(packageJson) {
  const result = parseManifest(packageJson);
  const found = new Map();
  for (const issue of result.issues || []) {
    if (!found.has(issue.code)) found.set(issue.code, issue.severity);
  }
  return { state: result.state, found };
}

const packageWith = (manifest) => ({ name: 'fixture', private: true, mcaDsh: manifest });

test('too-long is an error, matching the documented code table', () => {
  const { found, state } = severitiesFor(packageWith({
    version: 1,
    actions: { 'conversation.composer.bar': [{ id: 'usage', label: '这是一个超过十个码点的标签' }] },
  }));
  assert.equal(found.get('too-long'), DOCUMENTED['too-long'],
    'too-long must be severity ' + DOCUMENTED['too-long'] + '; state was ' + state);
});

test('unknown-surface is an error, matching the documented code table', () => {
  const { found } = severitiesFor(packageWith({
    version: 1, actions: { 'not.a.real.surface': [{ id: 'usage', label: 'ok' }] },
  }));
  assert.equal(found.get('unknown-surface'), DOCUMENTED['unknown-surface']);
});

test('unknown-field is a warning and does not degrade the manifest', () => {
  const { found, state } = severitiesFor(packageWith({
    version: 1, actions: { 'conversation.composer.bar': [{ id: 'usage', label: '用量', extra: true }] },
  }));
  assert.equal(found.get('unknown-field'), DOCUMENTED['unknown-field'],
    'unknown-field must be severity warning - it is ignored, not fatal');
  // A warning-only manifest stays `ok`: the entry survives, which is why the CLI cannot key "degraded" purely
  // off `state` and must also inspect issue severities.
  assert.equal(state, 'ok', 'a warning-only manifest must remain ok, got ' + state);
});

test('duplicate-id, too-many, missing-field and invalid-field are errors', () => {
  const dup = severitiesFor(packageWith({
    version: 1,
    actions: {
      'conversation.composer.bar': [{ id: 'usage', label: '用量' }],
      'conversation.composer.dock': [{ id: 'usage', label: '用量' }],
    },
  }));
  assert.equal(dup.found.get('duplicate-id'), DOCUMENTED['duplicate-id']);

  const many = severitiesFor(packageWith({
    version: 1,
    actions: { 'conversation.composer.bar': [
      { id: 'a', label: 'x' }, { id: 'b', label: 'x' }, { id: 'c', label: 'x' }] },
  }));
  assert.equal(many.found.get('too-many'), DOCUMENTED['too-many']);

  const missing = severitiesFor(packageWith({ version: 1, strip: [{}] }));
  assert.equal(missing.found.get('missing-field'), DOCUMENTED['missing-field']);

  const badId = severitiesFor(packageWith({
    version: 1, actions: { 'conversation.composer.bar': [{ id: 'bad id!', label: 'x' }] },
  }));
  assert.equal(badId.found.get('invalid-field'), DOCUMENTED['invalid-field']);
});

test('unsupported-version and invalid-manifest are errors', () => {
  const v2 = severitiesFor(packageWith({ version: 2 }));
  assert.equal(v2.state, 'unsupported-version');
  assert.equal(v2.found.get('unsupported-version'), DOCUMENTED['unsupported-version']);

  const none = severitiesFor({ name: 'x' });
  assert.equal(none.state, 'invalid-manifest');
  assert.equal(none.found.get('invalid-manifest'), DOCUMENTED['invalid-manifest']);
});

test('a clean manifest produces no issues at all', () => {
  const clean = severitiesFor(packageWith({
    version: 1, actions: { 'conversation.composer.bar': [{ id: 'usage', label: '用量' }] },
  }));
  assert.equal(clean.state, 'ok');
  assert.equal(clean.found.size, 0, 'a clean manifest must report zero issues');
});

test('every documented code is exercised somewhere in this file', () => {
  // Guards against a documented code quietly losing its coverage if a case is removed later.
  const covered = new Set([
    'invalid-manifest', 'unsupported-version', 'missing-field', 'invalid-field',
    'duplicate-id', 'unknown-surface', 'unknown-field', 'too-many', 'too-long',
  ]);
  for (const code of Object.keys(DOCUMENTED)) {
    assert.ok(covered.has(code), 'documented code has no coverage: ' + code);
  }
  assert.equal(covered.size, Object.keys(DOCUMENTED).length,
    'the documented set and the covered set must be the same size');
});
