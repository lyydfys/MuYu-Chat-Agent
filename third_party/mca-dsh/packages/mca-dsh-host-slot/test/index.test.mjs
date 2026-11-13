/**
 * Contract tests for the host-side slot protocol.
 *
 * These assert the properties the plan demands - bounded tables, metered invoke, contained degradation, no
 * false success - against real `parseManifest` behaviour rather than against mocks of it.
 */
import assert from 'node:assert/strict';
import test from 'node:test';

import {
  CAPS,
  PROTOCOL,
  composeContributions,
  createLimiter,
  findAction,
  invoke,
  viewOf,
} from '../index.mjs';

/** A package.json wrapper carrying a valid mcaDsh declaration. */
function pkg(manifest) {
  return { name: 'fixture', private: true, mcaDsh: manifest };
}

const VALID = {
  version: 1,
  actions: { 'conversation.composer.bar': [{ id: 'usage', label: '用量' }] },
};

test('the protocol version is declared and stable', () => {
  assert.equal(PROTOCOL, 1);
});

test('a single declared provider composes into a deterministic table', () => {
  const composed = composeContributions({ entries: [{ name: '@mca/usage', packageJson: pkg(VALID) }] });
  assert.equal(composed.protocol, PROTOCOL);
  assert.deepEqual(Object.keys(composed.surfaces), ['conversation.composer.bar']);
  assert.equal(composed.surfaces['conversation.composer.bar'].length, 1);
  assert.equal(composed.surfaces['conversation.composer.bar'][0].id, 'usage');
  assert.equal(composed.surfaces['conversation.composer.bar'][0].provider, '@mca/usage');
  assert.equal(composed.providers[0].accepted, true);
  assert.equal(composed.truncated, false);
});

test('composition is order-independent for the same inputs', () => {
  const a = composeContributions({
    entries: [
      { name: '@mca/a', packageJson: pkg({ version: 1, panels: [{ id: 'b', title: 'B' }, { id: 'a', title: 'A' }] }) },
      { name: '@mca/b', packageJson: pkg({ version: 1, strip: [{ id: 's', text: 'S' }] }) },
    ],
  });
  const b = composeContributions({
    entries: [
      { name: '@mca/b', packageJson: pkg({ version: 1, strip: [{ id: 's', text: 'S' }] }) },
      { name: '@mca/a', packageJson: pkg({ version: 1, panels: [{ id: 'b', title: 'B' }, { id: 'a', title: 'A' }] }) },
    ],
  });
  assert.deepEqual(a.panels.map((p) => p.id), b.panels.map((p) => p.id));
  assert.deepEqual(a.strip.map((s) => s.id), b.strip.map((s) => s.id));
});

test('a refused declaration is reported and excluded, never silently skipped', () => {
  const composed = composeContributions({
    entries: [
      { name: '@mca/good', packageJson: pkg(VALID) },
      { name: '@mca/bad', packageJson: pkg({ version: 99 }) },
    ],
  });
  const bad = composed.providers.find((p) => p.name === '@mca/bad');
  assert.ok(bad, 'the refused provider must still appear');
  assert.equal(bad.accepted, false);
  assert.equal(bad.state, 'unsupported-version');
  assert.ok(composed.issues.some((i) => i.provider === '@mca/bad' && i.code === 'unsupported-version'),
    'the refusal reason must be surfaced, not swallowed');
});

test('an id claimed twice is refused for the later provider and attributed', () => {
  const composed = composeContributions({
    entries: [
      { name: '@mca/first', packageJson: pkg(VALID) },
      { name: '@mca/second', packageJson: pkg(VALID) },
    ],
  });
  const bucket = composed.surfaces['conversation.composer.bar'];
  assert.equal(bucket.length, 1, 'the duplicate must not be added');
  assert.equal(bucket[0].provider, '@mca/first', 'the earlier provider keeps the id');
  assert.ok(composed.issues.some((i) => i.code === 'duplicate-id' && i.severity === 'error'),
    'the collision must be reported as an error, not hidden');
});

test('the table is bounded: exceeding a cap drops entries and reports it', () => {
  // 420 packages all declaring one surface action: CAPS.packages is 400, so at least 20 must be dropped.
  const entries = [];
  for (let i = 0; i < 420; i++) {
    entries.push({
      name: '@mca/p' + i,
      packageJson: pkg({ version: 1, actions: { 'conversation.composer.bar': [{ id: 'a' + i, label: 'x' }] } }),
    });
  }
  const composed = composeContributions({ entries });
  assert.equal(composed.providers.length <= CAPS.packages, true, 'providers must respect the package cap');
  assert.ok(composed.dropped.packages > 0, 'the excess must be counted, not silently absorbed');
  assert.equal(composed.truncated, true, 'truncation must be visible to the page');
});

test('viewOf rejects an unknown surface instead of inventing one', () => {
  const composed = composeContributions({ entries: [] });
  const v = viewOf(composed, { surface: 'not.a.real.surface' });
  assert.equal(v.status, 'unknown-surface');
  assert.equal(v.surface, 'not.a.real.surface');
});

test('viewOf returns the whole table when no surface is named', () => {
  const composed = composeContributions({ entries: [{ name: '@mca/usage', packageJson: pkg(VALID) }] });
  const v = viewOf(composed, {});
  assert.equal(v.status, 'ok');
  assert.deepEqual(v.surfaces, ['conversation.composer.bar']);
  assert.equal(v.truncated, false);
});

test('the limiter allows a burst then throttles with a retry hint', () => {
  let clock = 0;
  const limiter = createLimiter({ windowMs: 3000, max: 3, now: () => clock });
  for (let i = 0; i < 3; i++) {
    clock += 10;
    assert.equal(limiter.take('@mca/a').allowed, true, 'call ' + i + ' must be allowed');
  }
  const throttled = limiter.take('@mca/a');
  assert.equal(throttled.allowed, false);
  assert.ok(throttled.retryAfterMs > 0 && throttled.retryAfterMs <= 3000,
    'the retry hint must point inside the window, got ' + throttled.retryAfterMs);
});

test('the limiter meters each provider separately', () => {
  let clock = 0;
  const limiter = createLimiter({ windowMs: 3000, max: 1, now: () => clock });
  clock += 1;
  assert.equal(limiter.take('@mca/a').allowed, true);
  assert.equal(limiter.take('@mca/a').allowed, false, 'a is now exhausted for this window');
  assert.equal(limiter.take('@mca/b').allowed, true, 'b must not be starved by a');
});

test('invoke reports unknown-action rather than pretending to run something', async () => {
  const composed = composeContributions({ entries: [{ name: '@mca/usage', packageJson: pkg(VALID) }] });
  const limiter = createLimiter({ now: () => 0 });
  const r = await invoke({ composed, limiter, resolve: async () => 'x' }, 'not-a-real-action', {});
  assert.equal(r.status, 'unknown-action');
});

test('invoke reports not-implemented when no resolver is supplied', async () => {
  const composed = composeContributions({ entries: [{ name: '@mca/usage', packageJson: pkg(VALID) }] });
  const r = await invoke({ composed, limiter: createLimiter({ now: () => 0 }) }, 'usage', {});
  assert.equal(r.status, 'not-implemented');
});

test('a successful invoke returns the resolved value with its provider', async () => {
  const composed = composeContributions({ entries: [{ name: '@mca/usage', packageJson: pkg(VALID) }] });
  const r = await invoke(
    { composed, limiter: createLimiter({ now: () => 0 }), resolve: async (action) => ({ echo: action.id }) },
    'usage',
    { q: 1 },
  );
  assert.equal(r.status, 'ok');
  assert.equal(r.provider, '@mca/usage');
  assert.deepEqual(r.value, { echo: 'usage' });
});

test('a failing provider degrades that call only, and says so', async () => {
  const composed = composeContributions({ entries: [{ name: '@mca/usage', packageJson: pkg(VALID) }] });
  const r = await invoke(
    { composed, limiter: createLimiter({ now: () => 0 }), resolve: async () => { throw new Error('boom'); } },
    'usage',
    {},
  );
  assert.equal(r.status, 'degraded');
  assert.equal(r.provider, '@mca/usage');
  assert.match(r.message, /boom/);
});

test('invoke is throttled when the limiter says so, and does not call the resolver', async () => {
  const composed = composeContributions({ entries: [{ name: '@mca/usage', packageJson: pkg(VALID) }] });
  let calls = 0;
  const limiter = createLimiter({ windowMs: 3000, max: 1, now: () => 0 });
  const r1 = await invoke(
    { composed, limiter, resolve: async () => { calls += 1; return 'ok'; } },
    'usage', {},
  );
  const r2 = await invoke(
    { composed, limiter, resolve: async () => { calls += 1; return 'ok'; } },
    'usage', {},
  );
  assert.equal(r1.status, 'ok');
  assert.equal(r2.status, 'throttled');
  assert.equal(calls, 1, 'a throttled call must not reach the resolver');
});

test('findAction locates an action across surfaces', () => {
  const composed = composeContributions({
    entries: [
      { name: '@mca/a', packageJson: pkg({ version: 1, panels: [{ id: 'p', title: 'P' }] }) },
      { name: '@mca/b', packageJson: pkg(VALID) },
    ],
  });
  const hit = findAction(composed, 'usage');
  assert.equal(hit?.surface, 'conversation.composer.bar');
  assert.equal(findAction(composed, 'nope'), undefined);
});
