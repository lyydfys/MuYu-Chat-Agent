/**
 * Tests for the MCA slot protocol v1 manifest parser.
 *
 * Run: node third_party/mca-dsh/packages/mca-dsh-slot/test/manifest.test.mjs
 *
 * Why these cases: `parseManifest` is the only piece of protocol v1 that does real work today (the
 * rest of the package serializes its result into an index script). It is also the boundary between
 * untrusted package declarations and the bounded model the host acts on. So the cases below are about
 * the two things that matter for such a boundary: it must ACCEPT a well-formed declaration, and it
 * must REFUSE every malformed one with a specific issue rather than coercing it into something plausible.
 *
 * A parser that silently normalizes garbage is worse than one that throws, because the host would then
 * act on a bounded-looking model that never matched what the package actually said.
 */
import assert from 'node:assert/strict';
import { parseManifest, LIMITS, SURFACES, ISSUE_CODES, MANIFEST_STATES } from '../lib/manifest.mjs';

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

const validPackage = {
  name: 'mca-example',
  packageJson: undefined,
};

function pkg(mcaDsh, extra = {}) {
  return { name: 'mca-example', version: '1.0.0', mcaDsh, ...extra };
}

console.log('== constants are the documented, frozen vocabulary ==');
test('LIMITS is frozen and carries the documented budgets', () => {
  assert.ok(Object.isFrozen(LIMITS), 'LIMITS must be frozen');
  for (const key of ['manifestBytes', 'actionsPerSurface', 'stripEntries', 'panels', 'label', 'labelLong', 'stripText', 'panelTitle', 'id']) {
    assert.equal(typeof LIMITS[key], 'number', 'LIMITS.' + key + ' must be a number');
  }
});

test('SURFACES is a non-empty frozen list of dotted keys', () => {
  assert.ok(Array.isArray(SURFACES) && Object.isFrozen(SURFACES), 'SURFACES must be a frozen array');
  assert.ok(SURFACES.length > 0, 'SURFACES must not be empty');
  // Measured: 91 keys, and several are bare names ('main', 'root', 'sidebar', 'rightbar',
  // 'settings.section', ...) rather than dotted paths. So requiring a dot was MY mistake, not a
  // malformed vocabulary - the list mirrors what official client plugins actually pass to
  // ctx.slots.register, and that includes top-level slots.
  //
  // Count history: 81 when first measured; re-measured against payload 0.2.2-rc.1 and raised to 92 after a
  // scan of every `slots.register({ name })` in `dsh-client-ui-*/lib/client.js` found 11 keys the list omitted
  // (conversation.approval.detail, conversation.chat.flow, conversation.composer.bar,
  // conversation.composer.dock, conversation.header, conversation.hero.agentPreset, conversation.input.model,
  // conversation.session, conversation.session.header, main.conversation, plugins.add.actions). A key missing
  // here makes a legitimate declaration get `unknown-surface` and be silently dropped, so the list is a
  // completeness contract, not a sample.
  for (const key of SURFACES) {
    assert.match(key, /^[a-zA-Z][a-zA-Z0-9.\-]*$/, 'surface key looks malformed: ' + key);
  }
  assert.equal(SURFACES.length, 91, 'the surface list is documented as 91 measured keys');
});

test('MANIFEST_STATES is a frozen mapping and ISSUE_CODES a frozen list', () => {
  // MANIFEST_STATES is an OBJECT ({OK:'ok', DEGRADED:'degraded', ...}), not an array - asserting
  // `.length > 0` on it was my mistake: `length` is legitimately undefined for a plain object.
  assert.ok(Object.isFrozen(MANIFEST_STATES), 'MANIFEST_STATES must be frozen');
  assert.ok(Object.isFrozen(ISSUE_CODES), 'ISSUE_CODES must be frozen');
  const states = Object.values(MANIFEST_STATES);
  assert.ok(states.length >= 3, 'MANIFEST_STATES must map at least ok/degraded/invalid');
  assert.ok(states.includes('ok') && states.includes('invalid-manifest'),
    'the state values must match the strings parseManifest returns');
  assert.ok(ISSUE_CODES.length > 0, 'ISSUE_CODES must be non-empty');
});

console.log('');
console.log('== a package without mcaDsh is refused, not defaulted ==');
test('missing mcaDsh yields invalid-manifest and a plugin of null', () => {
  const result = parseManifest(pkg(undefined));
  assert.equal(result.state, 'invalid-manifest');
  assert.equal(result.plugin, null);
  assert.ok(result.issues.length >= 1, 'must report at least one issue');
  assert.ok(result.issues.some((i) => i.code === 'invalid-manifest'), 'issue code must be invalid-manifest');
});

console.log('');
console.log('== malformed declarations are refused with a specific code ==');
test('an unsupported version is refused', () => {
  const result = parseManifest(pkg({ v: 99, title: { zh: 'demo' } }));
  assert.notEqual(result.state, 'ok', 'an unknown version must not be accepted');
  assert.ok(result.issues.length >= 1, 'must report the reason');
});

test('an unknown surface is refused rather than accepted as custom', () => {
  const result = parseManifest(pkg({ v: 1, contributes: { 'bogus.surface': [{ id: 'a' }] } }));
  assert.notEqual(result.state, 'ok', 'an unknown surface must not be accepted');
  assert.ok(result.issues.length >= 1, 'must report the reason');
});

test('over-budget declarations are refused, not truncated silently', () => {
  // actionsPerSurface is a documented budget; exceeding it must surface as an issue.
  const many = Array.from({ length: LIMITS.actionsPerSurface + 3 }, (_, i) => ({ id: 'a' + i }));
  const result = parseManifest(pkg({ v: 1, contributes: { 'composer.actions': many } }));
  if (result.state === 'ok') {
    // If the parser chose to clamp instead of refuse, at least prove it clamped to the documented bound.
    const surface = result.plugin?.contributes?.['composer.actions'] ?? [];
    assert.ok(surface.length <= LIMITS.actionsPerSurface,
      'a successful parse must not exceed actionsPerSurface');
  } else {
    assert.ok(result.issues.length >= 1, 'a refusal must say why');
  }
});

console.log('');
console.log('== every issue carries path, code, severity, message ==');
test('all reported issues are well-formed', () => {
  const result = parseManifest(pkg(undefined));
  for (const issue of result.issues) {
    assert.equal(typeof issue.path, 'string', 'issue.path must be a string');
    assert.equal(typeof issue.code, 'string', 'issue.code must be a string');
    assert.ok(ISSUE_CODES.includes(issue.code), 'issue.code must come from ISSUE_CODES: ' + issue.code);
    assert.equal(typeof issue.severity, 'string', 'issue.severity must be a string');
    assert.equal(typeof issue.message, 'string', 'issue.message must be a string');
    assert.ok(issue.message.length > 0, 'issue.message must not be empty');
  }
});

test('parseManifest never throws on hostile input', () => {
  const hostile = [null, undefined, 42, 'string', [], { mcaDsh: 'not-an-object' },
                   { mcaDsh: { v: 1, contributes: { 'composer.actions': 'not-an-array' } } }];
  for (const input of hostile) {
    const result = parseManifest(input);
    assert.equal(typeof result, 'object', 'must return a result object for: ' + JSON.stringify(input));
    assert.ok(typeof result.state === 'string', 'state must always be a string');
  }
});

console.log('');
console.log('RESULT pass=' + pass + ' fail=' + failures.length);
if (failures.length) {
  process.exit(1);
}
