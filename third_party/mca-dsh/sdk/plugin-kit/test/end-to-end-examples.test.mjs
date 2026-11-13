/**
 * Integration: the REAL example packages, composed by the host half, consumed by the client bundle.
 *
 * WHY THIS EXISTS
 *
 * Every other suite uses fixtures. The host suite builds its own `{ name, packageJson }` entries; the client suite
 * builds its own `{ actions: ... }` tables. Both can pass while the seam between them is broken - which is precisely
 * the defect found twice already: an invented `protocol`/`surfaces` shape (section 71) and an invented
 * `@deepseek-ai/dsh-client-ui-renderer` inject (section 86).
 *
 * This test removes the fixtures from the middle. It reads the four real `examples/` package.json files, composes
 * them with the host's `composeContributions`, passes the composed actions through the exact adapter
 * `packages/mca-dsh-slot/index.mjs` performs, puts it on a `window`, and executes the real emitted client bundle
 * against it. If the three independent pieces disagree about shape or service names, this fails.
 */
import assert from 'node:assert/strict';
import { readFileSync, readdirSync, existsSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';
import vm from 'node:vm';

// test -> plugin-kit -> sdk -> mca-dsh (three levels up), then packages/. Depth verified by computing the
// resolved path, not by counting dots: '../../../packages/...' lands on third_party/mca-dsh/packages/..., while
// '../../../../packages/...' lands on third_party/packages/... which does not exist.
import { composeContributions } from '../../../packages/mca-dsh-host-slot/index.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(here, '../../../../..');
const EXAMPLES = join(REPO, 'third_party', 'mca-dsh', 'examples');
const BUNDLE = join(REPO, 'third_party', 'mca-dsh', 'packages', 'mca-dsh-client-slot', 'lib', 'client.js');
const MANIFEST = JSON.parse(
  readFileSync(join(REPO, 'third_party', 'mca-dsh', 'packages', 'mca-dsh-client-slot', 'package.json'), 'utf8'),
);

/** Read every example that declares mcaDsh, as the host's scanner would hand them over. */
function realEntries() {
  const entries = [];
  for (const name of readdirSync(EXAMPLES)) {
    const pkgPath = join(EXAMPLES, name, 'package.json');
    if (!existsSync(pkgPath)) continue;
    const packageJson = JSON.parse(readFileSync(pkgPath, 'utf8'));
    if (packageJson.mcaDsh === undefined) continue;
    entries.push({ name: packageJson.name, packageJson });
  }
  return entries;
}

/**
 * The adapter `packages/mca-dsh-slot/index.mjs` performs:
 *   composed.surfaces -> published `actions`, plus strip/panels/packages.
 * Reproduced here by hand on purpose - if the host's adapter changes, this test should be updated in the same edit.
 */
function publishedTable(composed, entries) {
  const actions = {};
  for (const surface of Object.keys(composed.surfaces)) actions[surface] = composed.surfaces[surface];
  return {
    actions,
    strip: composed.strip,
    panels: composed.panels,
    packages: composed.providers.map((p) => ({ name: p.name, state: p.state, issues: [] })),
  };
}

/** React stand-in: the component only needs a jsx factory. */
function reactStub() {
  const jsx = (type, props) => ({ $$typeof: 'element', type, props });
  return { 'react/jsx-runtime': { jsx, jsxs: jsx, Fragment: 'Fragment' } };
}

/** Execute the real bundle against the real table, recording registrations. */
function runRealBundle(table) {
  const code = readFileSync(BUNDLE, 'utf8');
  const factories = new Map();
  const registered = [];
  const injected = [];
  const warnings = [];

  const slots = {
    inject(surface, fn) {
      injected.push(surface);
      fn();
      return () => {};
    },
    register(options, component) {
      registered.push({ options, component });
      return () => {};
    },
  };

  const sandbox = {
    window: {
      __ModuleLoader__: { load: (row) => factories.set(row.id, row.factory) },
      __MCA_SLOT__: table,
      dispatchEvent: () => true,
      CustomEvent: function () {},
    },
    CustomEvent: function () {},
    console: { log: () => {}, warn: () => {}, error: () => {} },
  };
  vm.createContext(sandbox);
  vm.runInContext(code, sandbox, { filename: 'client.js' });

  const factory = factories.get(MANIFEST.name);
  assert.ok(factory, 'the bundle must register under its package name');
  const mod = factory((spec) => reactStub()[spec]);
  mod.apply({ logger: { warn: (m) => warnings.push(String(m)) }, slots });
  return { registered, injected, warnings };
}

test('the four real examples are readable and declare mcaDsh', () => {
  const entries = realEntries();
  assert.equal(entries.length, 4, 'expected four example packages, found ' + entries.length);
  const names = entries.map((e) => e.name).sort();
  assert.deepEqual(names, [
    '@mca-example/message-actions',
    '@mca-example/session-panel',
    '@mca-example/status-strip',
    '@mca-example/usage-capsule',
  ]);
});

test('real examples compose with zero issues and no truncation', () => {
  const composed = composeContributions({ entries: realEntries() });
  assert.equal(composed.protocol, 1);
  assert.equal(composed.truncated, false, 'four examples must not hit any cap');
  assert.deepEqual(composed.issues, [], 'the shipped examples must be issue-free: '
    + JSON.stringify(composed.issues));
  assert.ok(composed.providers.every((p) => p.accepted), 'every example must be accepted');
});

test('the composed surfaces are exactly the ones the examples declare', () => {
  const composed = composeContributions({ entries: realEntries() });
  // Each example targets one surface; collect what was declared and compare to what came out.
  const declared = new Set();
  for (const entry of realEntries()) {
    for (const surface of Object.keys(entry.packageJson.mcaDsh.actions || {})) declared.add(surface);
  }
  assert.deepEqual([...Object.keys(composed.surfaces)].sort(), [...declared].sort());
});

test('the published table adapter yields `actions`, which the real bundle consumes', () => {
  const entries = realEntries();
  const composed = composeContributions({ entries });
  const table = publishedTable(composed, entries);

  // Shape assertions that would have caught the section 71 mismatch.
  assert.deepEqual(Object.keys(table).sort(), ['actions', 'packages', 'panels', 'strip'],
    'the published shape must be actions/packages/panels/strip');
  assert.equal('surfaces' in table, false, 'the client reads `actions`; `surfaces` was my invention');
  assert.equal('protocol' in table, false, 'the host publishes no protocol field');

  const { registered, injected } = runRealBundle(table);
  const declaredActionCount = Object.values(composed.surfaces)
    .reduce((total, actions) => total + actions.length, 0);
  assert.equal(registered.length, declaredActionCount,
    'every declared action must reach the registry; registered ' + registered.length
    + ' of ' + declaredActionCount);

  // One `slots.inject` per ACTION, not per surface: official entries do exactly that - each entry object declares
  // one surface and one registration. motion-actions declares two actions on one surface, so that surface appears
  // twice here. Comparing sorted SETS would hide the per-action granularity, so compare against the per-action
  // expectation directly.
  const expectedInjections = [];
  for (const surface of Object.keys(composed.surfaces)) {
    for (const _ of composed.surfaces[surface]) expectedInjections.push(surface);
  }
  assert.deepEqual([...injected].sort(), expectedInjections.sort(),
    'each action must gate through slots.inject on its declared surface');
});

test('every registered id is namespaced and every registration carries the full options contract', () => {
  const entries = realEntries();
  const table = publishedTable(composeContributions({ entries }), entries);
  const { registered } = runRealBundle(table);

  for (const r of registered) {
    assert.ok(r.options.id.startsWith('mca:'), 'ids must be namespaced, got ' + r.options.id);
    assert.equal(typeof r.options.name, 'string');
    assert.equal(typeof r.options.order, 'number');
    assert.equal(r.options.locale, 'mcaSlot');
    assert.equal(typeof r.options.inject, 'function');
    assert.equal(typeof r.component, 'function', 'a component function must be passed');
  }
  // ids unique within a surface: the registry keys on (name, id)
  const keys = registered.map((r) => r.options.name + '#' + r.options.id);
  assert.equal(new Set(keys).size, keys.length, 'no duplicate (surface, id) pair: ' + keys.join(', '));
});

test('the real table produces no warnings from the bundle', () => {
  const entries = realEntries();
  const table = publishedTable(composeContributions({ entries }), entries);
  const { warnings } = runRealBundle(table);
  assert.deepEqual(warnings, [], 'a valid real table must register silently, got: ' + JSON.stringify(warnings));
});

test('an empty example set registers nothing and warns, end to end', () => {
  const table = publishedTable(composeContributions({ entries: [] }), []);
  const { registered, warnings } = runRealBundle(table);
  assert.equal(registered.length, 0);
  assert.ok(warnings.some((w) => w.includes('no usable action')),
    'end-to-end emptiness must be reported, not silent: ' + JSON.stringify(warnings));
});
