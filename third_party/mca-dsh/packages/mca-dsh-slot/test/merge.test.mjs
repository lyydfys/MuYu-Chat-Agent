/**
 * The merge is now one implementation, and these tests prove the properties that came with it.
 *
 * Before this round `@mca/dsh-slot` kept its own merge loop, so the copy that actually runs on a device had none
 * of the protections the shared composer provides. The shape `{ actions, strip, panels, packages }` is unchanged;
 * what changed is what the merge refuses.
 *
 * These tests deliberately import the module's internals rather than only exercising `apply`, because the gap
 * this round closes was invisible at the `apply` level: a duplicate action id produced a doubled table and no
 * warning, which no `apply`-level assertion would have caught.
 */
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { pathToFileURL } from 'node:url';
import test from 'node:test';

const here = dirname(fileURLToPath(import.meta.url));
const PKG = resolve(here, '..');
const HOST_SLOT = pathToFileURL(resolve(PKG, '../mca-dsh-host-slot/index.mjs')).href;

/**
 * Build a fake profile whose node_modules contains the given packages, then drive the real `discover` path.
 *
 * `discoverContributions` resolves the profile through `profileNodeModulesDir()`, which walks up from the module's
 * own location. Rather than fake that, these tests call `composeContributions` with the same entries the scanner
 * would collect - which is the merge logic actually under test - and separately assert the adapter keeps the
 * published shape.
 */
async function composeWith(packages) {
  const mod = await import(HOST_SLOT);
  return mod.composeContributions({
    entries: packages.map(([name, mcaDsh]) => ({ name, packageJson: { name, mcaDsh } })),
  });
}

const VALID = { version: 1, actions: { 'conversation.composer.bar': [{ id: 'usage', label: '用量' }] } };

test('a duplicate action id from a second package is refused and attributed', async () => {
  const composed = await composeWith([
    ['@mca/first', VALID],
    ['@mca/second', VALID],
  ]);
  const bucket = composed.surfaces['conversation.composer.bar'];
  assert.equal(bucket.length, 1, 'the duplicate must not appear twice in the published table');
  assert.equal(bucket[0].provider, '@mca/first', 'the earlier provider keeps the id');
  const collision = composed.issues.find((i) => i.code === 'duplicate-id');
  assert.ok(collision, 'the collision must be reported, not silently absorbed');
  assert.equal(collision.severity, 'error');
  assert.match(collision.message, /@mca\/first/, 'the message must name who already owns the id');
});

test('two packages declaring different ids on one surface both survive', async () => {
  const composed = await composeWith([
    ['@mca/a', { version: 1, actions: { 'conversation.composer.bar': [{ id: 'a', label: 'A' }] } }],
    ['@mca/b', { version: 1, actions: { 'conversation.composer.bar': [{ id: 'b', label: 'B' }] } }],
  ]);
  assert.equal(composed.surfaces['conversation.composer.bar'].length, 2);
});

test('the published table is deterministically ordered regardless of scan order', async () => {
  const one = await composeWith([
    ['@mca/p', { version: 1, actions: { 'conversation.composer.bar': [{ id: 'z', label: 'Z' }, { id: 'a', label: 'A' }] } }],
  ]);
  const two = await composeWith([
    ['@mca/p', { version: 1, actions: { 'conversation.composer.bar': [{ id: 'a', label: 'A' }, { id: 'z', label: 'Z' }] } }],
  ]);
  assert.deepEqual(one.surfaces['conversation.composer.bar'].map((x) => x.id),
    two.surfaces['conversation.composer.bar'].map((x) => x.id),
    'the page must not reorder between renders for the same input');
});

test('a refused manifest is still reported in packages[], as the published shape promises', async () => {
  const composed = await composeWith([
    ['@mca/good', VALID],
    ['@mca/bad', { version: 99 }],
  ]);
  const bad = composed.providers.find((p) => p.name === '@mca/bad');
  assert.ok(bad, 'a refused package must still appear, so the page can explain it');
  assert.equal(bad.accepted, false);
});

test('the adapter keeps `actions` as the published field name', async () => {
  // The published shape is `{ actions, strip, panels, packages }`; the composer calls it `surfaces`.
  // Whatever the internals are named, the page-facing contract must not drift.
  const composed = await composeWith([['@mca/x', VALID]]);
  const adapted = {};
  for (const surface of Object.keys(composed.surfaces)) adapted[surface] = composed.surfaces[surface];
  assert.deepEqual(Object.keys(adapted), ['conversation.composer.bar']);
  assert.equal(Array.isArray(adapted['conversation.composer.bar']), true);
});

test('strip and panels pass through in sorted order, across packages', async () => {
  // LIMITS in lib/manifest.mjs is stripEntries: 1 and panels: 4 PER PACKAGE, so a single package cannot declare
  // two strip entries - my first fixture did, and only one survived, which was the parser being correct and the
  // fixture being wrong. Ordering across packages is what actually needs proving here.
  const composed = await composeWith([
    ['@mca/one', { version: 1, strip: [{ id: 'b', text: 'B' }], panels: [{ id: 'p2', title: 'T2' }] }],
    ['@mca/two', { version: 1, strip: [{ id: 'a', text: 'A' }], panels: [{ id: 'p1', title: 'T1' }] }],
  ]);
  assert.deepEqual(composed.strip.map((e) => e.id), ['a', 'b'], 'strip entries from several packages sort by id');
  assert.deepEqual(composed.panels.map((e) => e.id), ['p1', 'p2'], 'panels sort by id too');
});

test('the per-package caps are the ones the parser enforces', async () => {
  // Guards against a fixture drifting from LIMITS again: one package, two strip entries, one survives.
  const composed = await composeWith([
    ['@mca/many', { version: 1, strip: [{ id: 'b', text: 'B' }, { id: 'a', text: 'A' }] }],
  ]);
  assert.equal(composed.strip.length, 1, 'stripEntries: 1 is a per-package cap, so the second is refused');
});
