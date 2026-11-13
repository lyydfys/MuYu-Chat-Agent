/**
 * Prove the composed contribution table SURVIVES the serialisation a publisher would have to perform.
 *
 * WHY: #9 and #10 are both blocked on the same thing - nothing publishes `globalThis.__MCA_SLOT__`. Before that injection
 * channel exists, the cheapest thing that can be settled is what the publisher would hand it: a JSON string that survives
 * a round trip and still satisfies the client renderer's expectations.
 *
 * A MEASURED DETAIL THIS TEST WOKE UP
 *
 * `composeContributions` builds `surfaces` with `Object.create(null)` - a prototype-less map, chosen so that a surface
 * named `constructor` or `__proto__` cannot collide with object internals. After `JSON.parse(JSON.stringify(...))` that
 * map becomes an ORDINARY object, so a strict deep-equal between before and after fails even though no data changed.
 *
 * That is expected and safe (the page only reads keys), but the assertion must say so instead of either failing or
 * loosening itself into meaninglessness. So: compare VALUES, and assert the prototype difference separately and
 * explicitly.
 */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

import { composeContributions } from '../../mca-dsh-host-slot/index.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const ROOT = join(HERE, '..', '..');

function loadEntries() {
  const pj = JSON.parse(readFileSync(join(ROOT, 'mca-dsh-share-button', 'package.json'), 'utf8'));
  return [{ name: pj.name, packageJson: pj }];
}

test('honest round trip: values identical, surface prototype flattened', () => {
  const composed = composeContributions({ entries: loadEntries() });
  const back = JSON.parse(JSON.stringify(composed));

  // Values must be identical for every field, compared as serialised text so prototypes cannot confuse the result.
  for (const key of Object.keys(composed)) {
    assert.equal(
      JSON.stringify(back[key]),
      JSON.stringify(composed[key]),
      'field ' + key + ' must survive a JSON round trip unchanged'
    );
  }

  // The one deliberate difference: the composed map has no prototype, the parsed one does.
  assert.equal(Object.getPrototypeOf(composed.surfaces), null,
    'the composer must keep a prototype-less map so surface names cannot collide with Object internals');
  assert.equal(Object.getPrototypeOf(back.surfaces), Object.prototype,
    'JSON.parse cannot preserve a null prototype - this is expected, not a loss');
});

test('the fields a publisher must hand to the page are all JSON-safe', () => {
  const composed = composeContributions({ entries: loadEntries() });
  const back = JSON.parse(JSON.stringify(composed));

  assert.equal(typeof back.protocol, 'number');
  assert.ok(back.surfaces !== null && typeof back.surfaces === 'object' && !Array.isArray(back.surfaces));
  assert.ok(Array.isArray(back.strip));
  assert.ok(Array.isArray(back.panels));
  assert.ok(Array.isArray(back.providers));

  for (const [surface, actions] of Object.entries(back.surfaces)) {
    assert.equal(typeof surface, 'string');
    assert.ok(Array.isArray(actions), 'surface ' + surface + ' must map to an array');
    for (const action of actions) {
      assert.equal(typeof action.id, 'string');
      assert.equal(typeof action.label, 'string');
      assert.equal(typeof action.labelLong, 'string');
      assert.equal(typeof action.provider, 'string');
    }
  }
});

test('the serialised table carries the share action a publisher would emit', () => {
  const composed = composeContributions({ entries: loadEntries() });
  const back = JSON.parse(JSON.stringify(composed));
  const surface = back.surfaces['conversation.input.dock'];
  assert.ok(Array.isArray(surface) && surface.length === 1);
  assert.equal(surface[0].id, 'mca-share-card');
  assert.equal(surface[0].label, '分享');
});

test('an empty input composes to an empty but well-formed table', () => {
  const composed = composeContributions({ entries: [] });
  const back = JSON.parse(JSON.stringify(composed));
  assert.equal(back.truncated, false);
  assert.deepEqual(back.surfaces, {});
  assert.deepEqual(back.strip, []);
  assert.deepEqual(back.panels, []);
});
