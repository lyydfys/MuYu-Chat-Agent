/**
 * Tests for the slot host plugin's `apply` - the index-injection path.
 *
 * Run: node third_party/mca-dsh/packages/mca-dsh-slot/test/index.test.mjs
 *
 * Why fakes instead of a real Cordis context: the plugin's job is to translate a parsed
 * contribution model into index-injection rows, and the interesting behaviour is entirely in how it
 * reacts to the host's optional capabilities. A fake context lets those be present, absent, or
 * throwing - which is exactly the set of cases that matter and cannot be produced on a real host at
 * will. Using a real context would test cordis, not this package.
 *
 * The failure mode being guarded: if `tapIndex` is missing and the fallback is also missing, the plugin
 * must say so and contribute nothing, rather than pretending it injected something. A silent no-op here
 * means a page that loads with no `window.__mcaSlot`, which looks identical to "no packages declared".
 */
import assert from 'node:assert/strict';
import { apply } from '../index.mjs';

function fakeCtx({ tap = 'function', on = 'function', injectFn = true } = {}) {
  const notes = [];
  const errors = [];
  const rows = [];
  const effects = [];
  const ctx = {
    notes,
    errors,
    rows,
    effects,
    logger: {
      info: (m) => notes.push(['info', m]),
      warn: (m) => notes.push(['warn', m]),
      error: (m) => errors.push(m),
    },
    // The plugin routes diagnostics through a module-level `warn(ctx, ...)` helper that reads
    // ctx.logger.warn - so warnings DO land in notes. Kept explicit so a future edit of the helper
    // cannot silently move diagnostics somewhere this fake does not observe.
    _diagnosticsSeen: { notes, errors },
    effect: (fn, label) => effects.push([label, fn]),
  };
  if (injectFn) {
    ctx.inject = (deps, cb) => {
      const webCtx = {
        webServer: tap === 'function'
          ? { tapIndex: (transform) => { ctx.capturedTransform = transform; return () => { ctx.disposed = true; }; } }
          : {},
        on: on === 'function' ? (event, handler) => { ctx.capturedEvent = event; ctx.capturedHandler = handler; } : undefined,
      };
      if (tap === 'throws') {
        webCtx.webServer = { tapIndex: () => { throw new Error('host exploded'); } };
      }
      cb(webCtx);
    };
  }
  return ctx;
}

let pass = 0;
const failures = [];
function test(name, fn) {
  try {
    fn();
    pass += 1;
    console.log('  PASS ' + name);
  } catch (error) {
    failures.push({ name, message: error.message });
    console.log('  FAIL ' + name + ' :: ' + error.message);
  }
}

console.log('== the happy path injects a transform through tapIndex ==');
test('apply registers an index transform and a disposer', () => {
  const ctx = fakeCtx();
  apply(ctx, undefined);
  assert.equal(typeof ctx.capturedTransform, 'function', 'must capture a transform function');
  const html = '<head></head><body></body>';
  const out = ctx.capturedTransform(html);
  assert.equal(typeof out, 'string', 'the transform must return html');
  assert.ok(out.length > html.length, 'the transform must add something to the page');
  // The disposer must be registered as an effect so it is released with the plugin.
  assert.ok(ctx.effects.length >= 1, 'the disposer must be registered through ctx.effect');
  assert.equal(ctx.effects[0][0], 'mca-dsh-slot: index tap', 'effect label must identify this seam');
});

console.log('');
console.log('== the emitted row is announced, and says what it is ==');
test('the injected html mentions the slot protocol state', () => {
  const ctx = fakeCtx();
  apply(ctx, undefined);
  const out = ctx.capturedTransform('<head></head><body></body>');
  assert.ok(out.includes('__mcaSlot') || out.includes('mcaSlot') || out.includes('slot'),
    'the injected payload must be identifiable as the slot protocol: ' + out.slice(0, 200));
});

console.log('');
console.log('== missing tapIndex falls back, and says so ==');
test('without tapIndex it uses the index-inject event and reports the fallback', () => {
  const ctx = fakeCtx({ tap: 'absent' });
  apply(ctx, undefined);
  const saidFallback = ctx.notes.some(([, m]) => String(m).includes('tapIndex is unavailable'));
  assert.ok(saidFallback, 'must announce the fallback rather than silently switching');
  assert.equal(ctx.capturedEvent, 'webserver/index-inject',
    'the fallback must use the documented event name');
  assert.equal(typeof ctx.capturedHandler, 'function', 'the fallback must register a handler');
});

console.log('');
console.log('== no tapIndex AND no event means nothing is injected, loudly ==');
test('a host with neither capability produces a warning, not a false claim', () => {
  const ctx = fakeCtx({ tap: 'absent', on: 'absent' });
  apply(ctx, undefined);
  const warned = ctx.notes.some(([, m]) => String(m).includes('no index row was contributed'));
  assert.ok(warned, 'must warn that nothing can be contributed');
  assert.equal(ctx.capturedTransform, undefined, 'must not pretend a transform was installed');
  assert.equal(ctx.capturedEvent, undefined, 'must not pretend a handler was registered');
});

console.log('');
console.log('== a throwing host is reported, not swallowed into silence ==');
test('a throw inside tapIndex is described, not swallowed into silence', () => {
  const ctx = fakeCtx({ tap: 'throws' });
  apply(ctx, undefined);
  // Measured: describeError() routes through the same warn() helper as everything else, so the
  // record lands in notes as ['warn', '... failed: ...'], NOT in a separate error channel. My first
  // assertion looked in the wrong place - the plugin is fine, the fake was incomplete.
  const described = ctx.notes.some(([, m]) =>
    String(m).includes('webServer.tapIndex failed') || String(m).includes('host exploded'));
  assert.ok(described, 'a host failure must be described: ' + JSON.stringify(ctx.notes));
});

console.log('');
console.log('== config is refused rather than half-applied ==');
test('a config object produces a note that v1 accepts no keys', () => {
  const ctx = fakeCtx();
  apply(ctx, { fontScale: 1.5, theme: 'dark' });
  const noted = ctx.notes.some(([, m]) => String(m).includes('v1 accepts no configuration keys'));
  assert.ok(noted, 'v1 must state that config is ignored rather than applying part of it');
});

console.log('');
console.log('RESULT pass=' + pass + ' fail=' + failures.length);
if (failures.length) process.exit(1);
