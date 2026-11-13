/**
 * Guard: every shipped example must stay valid, and together they must cover all four contribution kinds.
 *
 * An example that fails the audit teaches authors the wrong lesson, and a set of examples that silently loses a
 * contribution kind leaves one of `actions` / `strip` / `panels` undocumented by working sample. So this asserts
 * both properties rather than only "the CLI exits 0".
 *
 * It reads the example package.json files directly and calls `parseManifest`, so a broken example fails here
 * with a precise reason instead of only showing up as a red CLI line.
 */
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

import { LIMITS, parseManifest } from '../../../packages/mca-dsh-slot/lib/manifest.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const EXAMPLES = resolve(here, '../../../examples');

/** Every example directory that carries a package.json. */
function exampleDirs() {
  return readdirSync(EXAMPLES)
    .filter((name) => {
      try {
        readFileSync(join(EXAMPLES, name, 'package.json'));
        return true;
      } catch {
        return false;
      }
    })
    .map((name) => ({ name, file: join(EXAMPLES, name, 'package.json') }));
}

function parseExample(file) {
  return parseManifest(JSON.parse(readFileSync(file, 'utf8')));
}

/** Which of the four contribution kinds a parsed plugin actually uses. */
function kindsUsed(plugin) {
  const used = new Set();
  if (plugin.actions && Object.keys(plugin.actions).length > 0) used.add('actions');
  if (Array.isArray(plugin.strip) && plugin.strip.length > 0) used.add('strip');
  if (Array.isArray(plugin.panels) && plugin.panels.length > 0) used.add('panels');
  return used;
}

test('at least one example ships, so the set is not empty', () => {
  const dirs = exampleDirs();
  assert.ok(dirs.length >= 3, 'expected at least three examples, found ' + dirs.length);
});

test('every example parses to state ok with zero issues', () => {
  for (const { name, file } of exampleDirs()) {
    const result = parseExample(file);
    assert.equal(result.state, 'ok', name + ' must parse to ok, got ' + result.state);
    assert.equal(
      (result.issues || []).length,
      0,
      name + ' must produce no issues, got ' + JSON.stringify(result.issues),
    );
    assert.ok(result.plugin, name + ' must yield a plugin object');
  }
});

test('the examples together cover actions, strip and panels', () => {
  const covered = new Set();
  for (const { file } of exampleDirs()) {
    const result = parseExample(file);
    if (!result.plugin) continue;
    for (const kind of kindsUsed(result.plugin)) covered.add(kind);
  }
  for (const kind of ['actions', 'strip', 'panels']) {
    assert.ok(covered.has(kind), 'no example demonstrates `' + kind + '`');
  }
});

test('examples stay inside the documented budgets', () => {
  for (const { name, file } of exampleDirs()) {
    const plugin = parseExample(file).plugin;
    if (!plugin) continue;

    const surfaces = Object.keys(plugin.actions || {});
    for (const surface of surfaces) {
      const entries = plugin.actions[surface];
      assert.ok(
        entries.length <= LIMITS.actionsPerSurface,
        name + ': ' + surface + ' has ' + entries.length + ' actions, budget is ' + LIMITS.actionsPerSurface,
      );
    }

    if (plugin.strip) {
      assert.ok(plugin.strip.length <= LIMITS.stripEntries, name + ': strip exceeds ' + LIMITS.stripEntries);
      for (const entry of plugin.strip) {
        assert.ok(
          [...String(entry.text)].length <= LIMITS.stripText,
          name + ': strip text exceeds ' + LIMITS.stripText + ' code points',
        );
      }
    }

    if (plugin.panels) {
      assert.ok(plugin.panels.length <= LIMITS.panels, name + ': panels exceed ' + LIMITS.panels);
      for (const panel of plugin.panels) {
        assert.ok(
          [...String(panel.title)].length <= LIMITS.panelTitle,
          name + ': panel title exceeds ' + LIMITS.panelTitle + ' code points',
        );
      }
    }
  }
});

test('example ids are unique across every example, so copy-paste collisions are visible', () => {
  // Ids are unique per plugin, not globally. Across examples a shared id is still worth flagging, because the
  // most common author mistake is copying an example and forgetting to rename.
  const seen = new Map();
  const collisions = [];
  for (const { name, file } of exampleDirs()) {
    const plugin = parseExample(file).plugin;
    if (!plugin) continue;
    const ids = [
      ...Object.values(plugin.actions || {}).flat().map((a) => a.id),
      ...(plugin.strip || []).map((s) => s.id),
      ...(plugin.panels || []).map((p) => p.id),
    ];
    for (const id of ids) {
      if (seen.has(id)) collisions.push(id + ' (' + name + ' vs ' + seen.get(id) + ')');
      else seen.set(id, name);
    }
  }
  assert.deepEqual(collisions, [], 'example ids collide: ' + collisions.join('; '));
});
