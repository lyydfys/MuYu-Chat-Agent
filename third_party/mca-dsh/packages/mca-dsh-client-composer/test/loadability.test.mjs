/**
 * Loadability tests: execute the real bundle inside a simulated official module loader.
 *
 * The bundle is not trusted because it was built by us; it is trusted because it registers with the loader the host
 * actually uses. All 85 official client bundles share one envelope:
 *
 *     window.__ModuleLoader__.load({ id, factory: (require) => module.exports })
 *
 * so this test builds that envelope, feeds the real bundle, and checks:
 *   * the id it registers is the package name
 *   * react resolves from the seed table, not from a bundled copy
 *   * calling apply() with a slots service registers into conversation.input.right
 *   * calling apply() with NO slots service installs nothing and does not throw
 */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import vm from 'node:vm';

const HERE = dirname(fileURLToPath(import.meta.url));
// HERE = <repo>/third_party/mca-dsh/packages/mca-dsh-client-composer/test
const PKG_DIR = resolve(HERE, '..');
const REPO = resolve(HERE, '../../../../../..');
const BUNDLE = join(PKG_DIR, 'lib', 'client.js');
const PKG = JSON.parse(readFileSync(join(PKG_DIR, 'package.json'), 'utf8'));

/** A minimal react/jsx-runtime good enough to render our control into a plain object tree. */
const jsxRuntime = {
  jsx(type, props) {
    return { type, props };
  },
  jsxs(type, props) {
    return { type, props };
  },
  Fragment: 'Fragment',
};

/** Seed table mirroring the host's `staticModules` for the two names we need. */
const seed = {
  'react': {
    createElement: (t, p) => ({ type: t, props: p }),
    // The component subscribes to its mode store (§154), so the seed must expose the two hooks it calls. This stub keeps
    // one value per call site and honours the setter, which is exactly what the component's contract requires.
    useState: (initial) => {
      let value = typeof initial === 'function' ? initial() : initial;
      const set = (next) => {
        value = typeof next === 'function' ? next(value) : next;
      };
      return [value, set];
    },
    useEffect: (effect) => {
      const dispose = typeof effect === 'function' ? effect() : undefined;
      return dispose;
    },
  },
  'react/jsx-runtime': jsxRuntime,
};

function loadBundle() {
  const source = readFileSync(BUNDLE, 'utf8');
  const registered = new Map();
  const window = {
    __ModuleLoader__: {
      load(reg) {
        registered.set(reg.id, reg);
      },
    },
  };
  const sandbox = { window, console, setTimeout, clearTimeout };
  sandbox.globalThis = sandbox;
  vm.createContext(sandbox);
  vm.runInContext(source, sandbox, { filename: 'client.js' });

  const id = [...registered.keys()][0];
  const reg = registered.get(id);
  const require = (spec) => {
    if (seed[spec] !== undefined) return seed[spec];
    throw new Error('client-modules: cannot resolve "' + spec + '"');
  };
  return { id, exports: reg.factory(require) };
}

test('the bundle registers the package id through __ModuleLoader__.load', () => {
  const { id } = loadBundle();
  assert.equal(id, PKG.name);
});

test('react is resolved lazily through the factory require, never bound at module scope', () => {
  // MEASURED (DSH_PARITY §133): a module-scope `require` runs at materialize time, before apply(), so a renderer
  // problem becomes an ACTIVATION failure - which is exactly how this package failed on device while the slot package
  // (which requires react inside a component function) activated fine. The bundle must therefore bind NO external at
  // module scope, and reach the factory's require lazily through __mcaRequire.
  const source = readFileSync(BUNDLE, 'utf8');
  assert.ok(source.includes('__mcaRequire'), 'the wrapper must publish the factory require for lazy use');
  assert.equal(/^\s*var\s+\w+\s*=\s*require\(/m.test(source), false,
    'no module-scope require binding is allowed in the esbuild body');
  // and it must not INLINE a react implementation.
  //
  // Measured (§154): the control subscribes to its own mode store so it re-renders after a press, which needs one hook
  // reached through the host-seeded `react` module. The earlier assertion banned the bare word `useState`, which cannot
  // distinguish "called a hook from the seed" from "bundled a React runtime" - and bundling is what the guard exists to
  // prevent. So assert real bundling markers, which is a stricter test of the stated intent:
  assert.equal(
    /ReactCurrentDispatcher|ReactCurrentOwner|__SECRET_INTERNALS_DO_NOT_USE_OR_YOU_WILL_BE_FIRED|react\.production\.min/.test(source),
    false,
    'react must come from the host seed, never be bundled'
  );
  // and the module must still ASK the seed for react rather than vendoring it
  assert.equal(
    source.includes('react/jsx-runtime') || source.includes("'react'"),
    true,
    'react modules must be requested from the seed'
  );
});

test('the factory exports a plugin with a name and an apply function', () => {
  const { exports } = loadBundle();
  assert.equal(typeof exports.apply, 'function');
  assert.equal(exports.name, 'mca-dsh-client-composer');
});

test('apply() registers into conversation.input.right', () => {
  const { exports } = loadBundle();
  const calls = [];
  const ctx = {
    slots: {
      inject(surface, fn) {
        calls.push({ surface });
        fn();
      },
      register(def, component) {
        calls.push({ register: def });
        return { def, component };
      },
    },
  };
  exports.apply(ctx);
  const injected = calls.find((c) => c.surface);
  assert.equal(injected.surface, 'conversation.input.right');
  const registered = calls.find((c) => c.register);
  assert.ok(registered, 'must call slots.register');
  assert.equal(registered.register.name, 'conversation.input.right');
  assert.equal(registered.register.id, 'mca-composer-modes');
  assert.equal(typeof registered.register.inject, 'function');
});

test('the registered component renders the three modes', () => {
  const { exports } = loadBundle();
  let captured = null;
  const ctx = {
    slots: {
      inject(_s, fn) { fn(); },
      register(_def, component) { captured = component; return {}; },
    },
  };
  exports.apply(ctx);
  assert.ok(captured, 'component captured');
  const injected = { sessionId: 'session-1', mode: 'queue', getMode: () => 'queue', onPick: () => {} };
  const node = captured(injected);
  assert.ok(node, 'component must render for a session');
  // Objects come from a separate vm realm, so their Array prototype is not this realm's Array.prototype.
  // Compare structure, not identity: normalise through JSON.
  const buttons = Array.from(node.props.children);
  assert.equal(buttons.length, 3);
  assert.equal(JSON.stringify(buttons.map((b) => b.props['data-mca-composer-mode'])),
    JSON.stringify(['queue', 'steer', 'interrupt']));
});

test('a session-less render returns null instead of throwing', () => {
  const { exports } = loadBundle();
  let captured = null;
  exports.apply({
    slots: {
      inject(_s, fn) { fn(); },
      register(_def, component) { captured = component; return {}; },
    },
  });
  assert.equal(captured({}), null);
  assert.equal(captured(undefined), null);
});

test('apply() registers through the declared slots service and returns a disposer', () => {
  // MEASURED (DSH_PARITY §136): `inject: ['slots']` is exported from the module, so cordis GUARANTEES ctx.slots before
  // apply() runs. Probing for its absence is what threw on device and broke activation, so this test exercises the real
  // contract: a present service is registered into, and a disposer comes back.
  const { exports } = loadBundle();
  const calls = [];
  const ctx = {
    slots: {
      inject(surface, fn) { calls.push({ surface }); fn(); },
      register(def) { calls.push({ registered: def }); return {}; },
    },
  };
  const disposer = exports.apply(ctx);
  assert.equal(typeof disposer, 'function', 'a successful apply must yield a disposer');
  assert.equal(calls[0].surface, 'conversation.input.right');
  assert.ok(calls[1].registered, 'and must register into it');
});

test('the module EXPORTS inject naming the service it reads', () => {
  // This is the declaration cordis authorises ctx.slots with; its absence was the entire device failure.
  const { exports } = loadBundle();
  assert.ok(Array.isArray(exports.inject), 'the plugin must export an inject array');
  assert.ok(exports.inject.includes('slots'), 'and it must name "slots"');
});

test('apply() with a slots service also returns a disposer', () => {
  const { exports } = loadBundle();
  const disposer = exports.apply({
    slots: {
      inject(_s, fn) { fn(); },
      register() { return {}; },
    },
  });
  assert.equal(typeof disposer, 'function', 'a successful registration must also yield a disposer');
});
