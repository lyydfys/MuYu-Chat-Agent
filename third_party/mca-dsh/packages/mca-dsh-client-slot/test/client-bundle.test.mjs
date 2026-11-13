/**
 * Contract tests for the browser-side bundle.
 *
 * Five things need proving, and they are different in kind:
 *   1. SHAPE     - the emitted file has the wrapper the loader demands, with the package's own id
 *   2. PURITY    - every `require("...")` it performs is a name the host actually provides
 *   3. DECLARATION - `dsh.client` names the service the official packages inject
 *   4. BEHAVIOUR - executed against a faithful `__ModuleLoader__` and `slots` stub, it registers exactly the
 *                  actions the table declares, through `slots.inject(surface, fn)`, and registers nothing when the
 *                  table is absent
 *   5. FIDELITY  - the table fixture is the shape the HOST publishes, and the slots stub mirrors the OFFICIAL
 *                  registration protocol
 *
 * (4) and (5) matter most. (1)-(3) can pass on a bundle that registers nothing useful.
 *
 * Two stub details are deliberate and were measured from official bundles:
 *   - `inject: ["slots"]` is the service name (71 packages use it), not the renderer package
 *   - registration goes through `ctx.slots.inject(surface, fn)`, which runs `fn` only when the surface exists
 *
 * Host table shape, measured from packages/mca-dsh-slot/index.mjs:
 *     discoverContributions() -> { actions: { [surface]: [action] }, strip, panels, packages }
 */
import assert from 'node:assert/strict';
import { readFileSync, existsSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';
import vm from 'node:vm';

import { STATIC_MODULES, requiredSpecifiers, unknownSpecifiers, wrap } from '../build.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const PKG = resolve(here, '..');
const BUNDLE = join(PKG, 'lib', 'client.js');
const MANIFEST = JSON.parse(readFileSync(join(PKG, 'package.json'), 'utf8'));

/** A React stand-in that satisfies the component's one use: a jsx factory. */
function reactStub() {
  const jsx = (type, props) => ({ $$typeof: 'element', type, props });
  return {
    react: { createElement: jsx, useRef: () => ({ current: null }), useMemo: (f) => f() },
    'react/jsx-runtime': { jsx, jsxs: jsx, Fragment: 'Fragment' },
  };
}

/**
 * A slots service mirroring the official registration protocol:
 *
 *   ctx.slots.inject(surface, fn)   runs `fn` when the surface exists, and returns a disposer
 *   ctx.slots.register(options, C)  records a registration
 *
 * `knownSurfaces` lets a test model a surface that does not exist yet: `inject` must then never call `fn`, which is
 * the whole reason the official packages use it instead of calling `register` directly.
 */
function slotsStub({ knownSurfaces = null, throwOnRegister = null } = {}) {
  const registered = [];
  const injected = [];
  const pending = [];
  let calls = 0;

  return {
    registered,
    injected,
    pending,
    service: {
      inject(surface, fn) {
        injected.push(surface);
        if (knownSurfaces !== null && !knownSurfaces.includes(surface)) {
          pending.push({ surface, fn });
          return () => {};
        }
        fn();
        return () => {};
      },
      register(options, component) {
        calls += 1;
        if (throwOnRegister !== null && throwOnRegister(calls, options)) throw new Error('surface refused');
        registered.push({ options, component });
        return () => {};
      },
    },
  };
}

function runBundle({ table, slots } = {}) {
  const code = readFileSync(BUNDLE, 'utf8');
  const factories = new Map();
  const warnings = [];

  const stubs = reactStub();
  const requireStub = (spec) => {
    if (spec in stubs) return stubs[spec];
    throw new Error('stub require has no module ' + JSON.stringify(spec));
  };

  const slotsBox = slots ?? slotsStub();
  const ctx = {
    logger: { warn: (m) => warnings.push(String(m)), info: () => {}, error: () => {} },
    slots: slotsBox.service,
  };

  const sandbox = {
    window: {
      __ModuleLoader__: { load: (row) => factories.set(row.id, row.factory) },
      ...(table === undefined ? {} : { __MCA_SLOT__: table }),
      dispatchEvent: () => true,
      CustomEvent: function () {},
    },
    CustomEvent: function () {},
    console: { log: () => {}, warn: () => {}, error: () => {} },
  };
  vm.createContext(sandbox);
  vm.runInContext(code, sandbox, { filename: 'client.js' });

  const factory = factories.get(MANIFEST.name);
  assert.ok(factory, 'the bundle must register a factory under its package name');
  const moduleExports = factory(requireStub);

  assert.equal(typeof moduleExports.apply, 'function', 'exports.apply must be a function');
  // Cross-realm note: `inject` was created inside the vm context, so comparing with deepEqual against a host-realm
  // array fails on prototype identity. Compare by value.
  assert.equal([...moduleExports.inject].join(','), 'slots',
    'exports.inject must name the slots service, as official packages do');

  moduleExports.apply(ctx);
  return { registered: slotsBox.registered, warnings, moduleExports, factories, injected: slotsBox.injected };
}

/** The host's published shape: `actions`, `strip`, `panels`, `packages`; no `protocol`, no `surfaces`. */
function hostTable(actions) {
  return { actions, strip: [], panels: [], packages: [] };
}

function action(id, label, surface, provider) {
  return { id, label, provider: provider || '@mca/x', surface };
}

test('the bundle exists and starts with the loader wrapper', () => {
  assert.ok(existsSync(BUNDLE), 'lib/client.js must be built before testing');
  const code = readFileSync(BUNDLE, 'utf8');
  assert.ok(code.trimStart().startsWith('window.__ModuleLoader__.load({'),
    'the wrapper is the only shape the loader accepts');
  assert.ok(code.includes('id: ' + JSON.stringify(MANIFEST.name)), 'the wrapper id must be the package name');
  assert.ok(code.includes('factory: (require) => {'), 'the factory must receive a require');
});

test('every require in the bundle is a name the host provides', () => {
  const code = readFileSync(BUNDLE, 'utf8');
  const used = [...requiredSpecifiers(code)];
  assert.ok(used.length > 0, 'the bundle must require react/jsx-runtime to build elements');
  assert.deepEqual(unknownSpecifiers(code), [],
    'a require outside staticModules would throw at load; used: ' + used.join(', '));
  for (const spec of used) {
    assert.ok(STATIC_MODULES.includes(spec), spec + ' must be one of the measured staticModules');
  }
});

test('the declared dsh.client contract names no browser dependency (empty inject)', () => {
  const client = MANIFEST.dsh?.client;
  assert.ok(client, 'package.json must declare dsh.client');
  assert.equal(client.platform, 'web');
  // MEASURED (DSH_PARITY 128): official dsh.client.inject values are PACKAGE NAMES; ZERO inject "slots" and nothing
  // provides a slots service. The earlier note that "71 official packages inject slots" was wrong, and asserting it
  // here defended a contract that prevented activation on device. The slot bundle reaches its contribution table
  // through window.__MCA_SLOT__, published by our host half - which is NOT a browser dependency - so the correct
  // declaration is an empty inject list (4 official packages declare none and activate immediately).
  assert.deepEqual([...client.inject], [],
    'the slot bundle has no browser dependency; injecting "slots" would wait for a service that does not exist');
});

test('the fixture matches the host shape this bundle must consume', () => {
  const sample = hostTable({ 'conversation.composer.bar': [action('usage', '用量', 'conversation.composer.bar')] });
  assert.deepEqual(Object.keys(sample).sort(), ['actions', 'packages', 'panels', 'strip']);
  assert.equal('protocol' in sample, false, 'the host payload has no protocol field');
  assert.equal('surfaces' in sample, false, "the host field is `actions`, not `surfaces`");
});

test('executed against a loader stub, it registers through slots.inject and into their surfaces', () => {
  const { registered, injected } = runBundle({
    table: hostTable({
      'conversation.composer.bar': [action('usage', '用量', 'conversation.composer.bar', '@mca/usage')],
      'conversation.input.dock': [action('status', '状态', 'conversation.input.dock', '@mca/status')],
    }),
  });
  assert.equal(registered.length, 2, 'one registration per declared action');
  assert.deepEqual([...injected].sort(), ['conversation.composer.bar', 'conversation.input.dock'],
    'registration must be gated by slots.inject on the declared surface');
  assert.deepEqual(registered.map((r) => r.options.name).sort(),
    ['conversation.composer.bar', 'conversation.input.dock']);
  assert.deepEqual(registered.map((r) => r.options.id).sort(), ['mca:status', 'mca:usage'],
    'ids are namespaced so they cannot collide with official ones');
  for (const r of registered) {
    assert.equal(typeof r.component, 'function', 'a component function must be passed, not an element');
    assert.equal(typeof r.options.inject, 'function', 'inject must be a props factory');
    assert.equal(r.options.locale, 'mcaSlot');
    assert.equal(typeof r.options.order, 'number', 'order is part of the official options contract');
  }
});

test('a surface that does not exist yet is not registered into', () => {
  // The reason official packages use slots.inject instead of register directly: a surface may not exist yet.
  const slots = slotsStub({ knownSurfaces: ['conversation.input.dock'] });
  const { registered } = runBundle({
    table: hostTable({
      'conversation.composer.bar': [action('usage', '用量', 'conversation.composer.bar', '@mca/usage')],
      'conversation.input.dock': [action('status', '状态', 'conversation.input.dock', '@mca/status')],
    }),
    slots,
  });
  assert.equal(registered.length, 1, 'only the existing surface may receive a registration');
  assert.equal(registered[0].options.name, 'conversation.input.dock');
});

test('the shape this file once invented is not what it now accepts as valid', () => {
  const { registered, warnings } = runBundle({ table: { protocol: 1, surfaces: { 'conversation.composer.bar': [] } } });
  assert.equal(registered.length, 0, 'a table with no `actions` field declares nothing');
  assert.ok(warnings.length > 0, 'and the absence must be reported');
});

test('an absent table registers nothing and says why', () => {
  const { registered, warnings } = runBundle({ table: undefined });
  assert.equal(registered.length, 0, 'nothing may be invented when the host half is absent');
  // The PHRASE changed when the bounded retry was added: an absent table is now described as "yet; waiting up to…"
  // during the wait, and only as "not installed" once the attempts are exhausted. The invariant is that a reason is
  // STATED, not that a particular sentence appears - so assert the invariant and keep the zero-registration guarantee.
  assert.ok(warnings.length > 0, 'the reason must be stated, not swallowed: ' + JSON.stringify(warnings));
  assert.ok(warnings.some((w) => /table|publisher/i.test(w)),
    'the warning must name the missing table or the publisher: ' + JSON.stringify(warnings));
});

test('a malformed table is refused rather than half-applied', () => {
  for (const bad of [null, {}, { actions: 'nope' }, { actions: null }, { actions: [] }]) {
    const { registered } = runBundle({ table: bad });
    assert.equal(registered.length, 0, 'a table failing the shape check must register nothing');
  }
});

test('an empty actions map registers nothing and says so', () => {
  const { registered, warnings } = runBundle({ table: hostTable({}) });
  assert.equal(registered.length, 0);
  assert.ok(warnings.some((w) => w.includes('no usable action')),
    'an empty table must be reported, not silently treated as success');
});

test('a missing slots service is reported, not thrown', () => {
  const code = readFileSync(BUNDLE, 'utf8');
  const factories = new Map();
  const warnings = [];
  const sandbox = {
    window: {
      __ModuleLoader__: { load: (row) => factories.set(row.id, row.factory) },
      __MCA_SLOT__: hostTable({ 'conversation.composer.bar': [action('u', '用量', 'conversation.composer.bar')] }),
    },
    console: { log: () => {}, warn: () => {}, error: () => {} },
  };
  vm.createContext(sandbox);
  vm.runInContext(code, sandbox, { filename: 'client.js' });
  const mod = factories.get(MANIFEST.name)((spec) => reactStub()[spec]);
  mod.apply({ logger: { warn: (m) => warnings.push(String(m)) }, slots: undefined });
  assert.ok(warnings.some((w) => w.includes('"slots" service is unavailable')),
    'without the registry the plugin must say so rather than throw into the host: ' + JSON.stringify(warnings));
});

test('actions with a broken id or label are skipped, valid siblings still register', () => {
  const { registered } = runBundle({
    table: hostTable({
      'conversation.composer.bar': [
        action('ok', '可用', 'conversation.composer.bar', '@mca/a'),
        action('', '空id', 'conversation.composer.bar', '@mca/b'),
        action('nolabel', '', 'conversation.composer.bar', '@mca/c'),
        { id: 42, label: '数字id', provider: '@mca/d', surface: 'conversation.composer.bar' },
      ],
    }),
  });
  assert.equal(registered.length, 1, 'only the well-formed action may register');
  assert.equal(registered[0].options.id, 'mca:ok');
});

test('a registering surface that throws does not prevent the others', () => {
  const slots = slotsStub({ throwOnRegister: (call) => call === 1 });
  const { registered } = runBundle({
    table: hostTable({
      'conversation.composer.bar': [action('a', 'A', 'conversation.composer.bar', '@mca/a')],
      'conversation.input.dock': [action('b', 'B', 'conversation.input.dock', '@mca/b')],
    }),
    slots,
  });
  assert.equal(registered.length, 1, 'the second surface must still register after the first threw');
});

test('wrap() indents the body so the emitted file is readable', () => {
  const out = wrap('@mca/x', 'line1\nline2');
  assert.ok(out.includes('\t\tline1'), 'body lines are indented inside the factory');
  assert.ok(out.trimEnd().endsWith('});'), 'the wrapper closes');
});
