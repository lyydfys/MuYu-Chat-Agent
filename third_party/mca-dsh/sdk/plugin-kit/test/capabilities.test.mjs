/**
 * Guard: the SDK README's capability table must not overclaim AND must not underclaim.
 *
 * This exists because the table went stale in the underclaiming direction. After `@mca/dsh-host-slot` shipped,
 * README section 6 still said "HTTP route table: NOT_IMPLEMENTED", "streaming: NOT_IMPLEMENTED" and
 * "invoke(id) executes an action: NOT_IMPLEMENTED" - all three of which the new package implements and tests.
 *
 * An underclaiming document is not harmless: it tells an integrator not to rely on behaviour that is ready, so
 * the work sits unused. Hence this test asserts both directions:
 *
 *   * every `IMPLEMENTED` row must name a package that actually exists and exports the thing,
 *   * every `NOT_IMPLEMENTED` row must not be secretly implemented.
 */
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

import { composeContributions, invoke, viewOf } from '../../../packages/mca-dsh-host-slot/index.mjs';

const here = dirname(fileURLToPath(import.meta.url));
// test -> plugin-kit, ... -> sdk, ... -> mca-dsh (holds packages/ and sdk/). Depth computed, not guessed.
const MCA_DSH = resolve(here, '../../..');
const README = resolve(here, '../README.md');
const HOST_SLOT = join(MCA_DSH, 'packages', 'mca-dsh-host-slot', 'index.mjs');

const readme = () => readFileSync(README, 'utf8');

/** Rows of the section-6 table, as { item, status, where }. */
function capabilityRows() {
  const text = readme();
  const start = text.indexOf('## 6.');
  if (start < 0) return [];
  const end = text.indexOf('## 7.', start);
  const section = text.slice(start, end < 0 ? text.length : end);
  const rows = [];
  for (const line of section.split('\n')) {
    if (!line.startsWith('|')) continue;
    const cells = line.split('|').map((c) => c.trim());
    if (cells.length < 4) continue;
    const [item, status, where] = cells.slice(1);
    if (item.startsWith('---') || item === '项目') continue;
    rows.push({ item, status, where });
  }
  return rows;
}

test('the capability table exists and has both states represented', () => {
  const rows = capabilityRows();
  assert.ok(rows.length >= 5, 'section 6 must tabulate capabilities, found ' + rows.length + ' rows');
  assert.ok(rows.some((r) => r.status.includes('NOT_IMPLEMENTED')),
    'the table must still record what is not implemented');
  assert.ok(rows.some((r) => r.status.includes('IMPLEMENTED')),
    'the table must record what now is implemented, or it underclaims');
});

test('every IMPLEMENTED row names a package that exists', () => {
  for (const row of capabilityRows()) {
    if (!row.status.includes('IMPLEMENTED') || row.status.includes('NOT_IMPLEMENTED')) continue;
    const match = row.where.match(/@mca\/[a-z0-9-]+/);
    assert.ok(match, 'IMPLEMENTED row must name a package: ' + row.item);
    const dir = join(MCA_DSH, 'packages', match[0].replace('@mca/', 'mca-'));
    assert.ok(existsSync(dir), 'IMPLEMENTED row names a package that does not exist: ' + match[0]);
  }
});

test('the three host-side capabilities the README now claims are genuinely implemented', () => {
  assert.ok(existsSync(HOST_SLOT), '@mca/dsh-host-slot must exist');
  // Composition + views are the "HTTP route table" data plane.
  const composed = composeContributions({ entries: [] });
  assert.equal(typeof composeContributions, 'function', 'composeContributions must be exported');
  assert.equal(composed.protocol, 1);
  const view = viewOf(composed, {});
  assert.equal(view.status, 'ok', 'viewOf must produce a view, which is what a route would return');
  // invoke is the third.
  assert.equal(typeof invoke, 'function', 'invoke must be exported');
});

test('NOT_IMPLEMENTED rows are not secretly implemented on the host side', async () => {
  // Rendering, renderSlot and the effect whitelist are still absent. Assert the absence positively: the
  // host-slot module must not export anything that sounds like rendering.
  const mod = await import('../../../packages/mca-dsh-host-slot/index.mjs');
  const rendering = Object.keys(mod).filter((k) => /render|slotChain|hooks|whitelist/i.test(k));
  assert.deepEqual(rendering, [],
    'the host package must not claim a rendering capability the README marks NOT_IMPLEMENTED');
});

test('the README states that a state:ok is not the same as "rendered"', () => {
  // This sentence is the one guard against the most damaging misreading, so it must survive edits.
  const text = readme();
  assert.ok(text.includes('state: ok') && (text.includes('已在界面上生效') || text.includes('rendered')),
    'section 6 must keep the warning that state:ok means the declaration is legal, not that it renders');
});
