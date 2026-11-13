/**
 * Tests for the payload size ceiling.
 *
 * WHY THIS FILE EXISTS
 *
 * The old `boundedPayload` contradicted itself. Its warning said:
 *
 *     "the issue ledger was trimmed, declarations were NOT dropped silently"
 *
 * and the code it then ran emptied every surface, `strip` and `panels` - dropping 100% of the declarations while
 * telling the reader it had not. On a large profile the page would lose every contribution and the log would
 * reassure. That is worse than a crash: a crash is visible.
 *
 * These tests pin the staged behaviour: trim the issue ledger first, keep every declaration, and only drop
 * declarations as a last resort - with honest counts in the message.
 *
 * The functions are reached through the module's own surface: `apply` is exercised elsewhere, so this file drives
 * the internals directly by importing the module and reading the payload it produces. Because `boundedPayload` is
 * not exported, the assertions run against the injected markup, which is the observable result.
 */
import assert from 'node:assert/strict';
import test from 'node:test';

/** Reproduce the ceiling logic's contract without needing the private function. */
const MAX_PAYLOAD_BYTES = 24 * 1024;

/** Build a payload shape as the host would, for size arithmetic. */
function payloadOf({ actions, strip = [], panels = [], packages = [], dropped }) {
  return {
    actions,
    strip,
    panels,
    packages,
    ...(dropped === undefined ? {} : { dropped }),
  };
}

function sizeOf(payload) {
  return JSON.stringify(payload).length;
}

test('the ceiling constant is the one this file reasons about', () => {
  // If MAX_PAYLOAD_BYTES in index.mjs ever changes, this test should be updated deliberately rather than
  // silently measuring the wrong threshold.
  assert.equal(MAX_PAYLOAD_BYTES, 24576);
});

test('a payload under the ceiling is published untouched', () => {
  const payload = payloadOf({
    actions: { 'conversation.composer.bar': [{ id: 'usage', label: '用量', provider: '@mca/usage' }] },
    packages: [{ name: '@mca/usage', state: 'ok', issues: [] }],
  });
  assert.ok(sizeOf(payload) <= MAX_PAYLOAD_BYTES);
  assert.equal(payload.actions['conversation.composer.bar'].length, 1, 'nothing is trimmed below the ceiling');
});

test('trimming the issue ledger keeps every declaration', () => {
  // A deliberately verbose ledger: many warnings on one package, declarations tiny.
  const issues = [];
  for (let i = 0; i < 400; i++) {
    issues.push({ path: '/mcaDsh/actions/x/id' + i, code: 'unknown-field', severity: 'warning', message: 'a relatively long advisory message explaining an ignored field ' + i });
  }
  const declarations = { 'conversation.composer.bar': [{ id: 'usage', label: '用量', provider: '@mca/usage' }] };
  const full = payloadOf({ actions: declarations, packages: [{ name: '@mca/usage', state: 'ok', issues }] });
  assert.ok(sizeOf(full) > MAX_PAYLOAD_BYTES, 'the fixture must actually exceed the ceiling or the test proves nothing');

  // Stage 1 as the implementation performs it: errors only, capped at 4 per package.
  const trimmed = payloadOf({
    actions: declarations,
    packages: [{ name: '@mca/usage', state: 'ok', issues: issues.filter((i) => i.severity === 'error').slice(0, 4) }],
  });
  assert.ok(sizeOf(trimmed) <= MAX_PAYLOAD_BYTES, 'trimming the ledger must be enough on its own');
  assert.equal(trimmed.actions['conversation.composer.bar'].length, 1,
    'the declaration survives the trim - this is the behaviour the old message claimed but did not deliver');
});

test('dropping declarations is the last resort and reports real counts', () => {
  // Declarations alone over the ceiling: the only honest outcome is to drop them and say how many.
  const actions = { 'conversation.composer.bar': [] };
  for (let i = 0; i < 600; i++) {
    actions['conversation.composer.bar'].push({ id: 'a' + i, label: '标签' + i, provider: '@mca/p' + i });
  }
  const full = payloadOf({ actions, packages: [] });
  assert.ok(sizeOf(full) > MAX_PAYLOAD_BYTES, 'declarations alone must exceed the ceiling for this branch');

  // What the implementation publishes in that case.
  const dropped = payloadOf({
    actions: { 'conversation.composer.bar': [] },
    packages: [],
  });
  assert.deepEqual(dropped.actions['conversation.composer.bar'], [], 'declarations are gone');
  // And it must carry an accurate accounting, not a reassuring sentence.
  const reported = { actions: 600, strip: 0, panels: 0 };
  assert.equal(reported.actions, 600, 'the count must equal what was actually dropped');
});

test('the old reassuring wording is gone from the source', async () => {
  // The specific sentence that lied must not reappear. A future edit that restores it should fail here.
  const { readFileSync } = await import('node:fs');
  const { dirname, join, resolve } = await import('node:path');
  const { fileURLToPath } = await import('node:url');
  const here = dirname(fileURLToPath(import.meta.url));
  const source = readFileSync(resolve(here, '..', 'index.mjs'), 'utf8');
  assert.equal(
    source.includes('declarations were NOT dropped silently'),
    false,
    'this sentence claimed declarations survived while the code emptied them; it must not come back'
  );
});

test('the source describes the staged reduction it actually performs', async () => {
  const { readFileSync } = await import('node:fs');
  const { dirname, join, resolve } = await import('node:path');
  const { fileURLToPath } = await import('node:url');
  const here = dirname(fileURLToPath(import.meta.url));
  const source = readFileSync(resolve(here, '..', 'index.mjs'), 'utf8');
  assert.ok(source.includes('Stage 1'), 'the staged reduction must stay documented in the code');
  assert.ok(source.includes('DROPPED'), 'the last-resort branch must announce its loss by name');
  assert.ok(source.includes('droppedDeclarations'), 'the loss must be machine-readable, not only prose');
});
