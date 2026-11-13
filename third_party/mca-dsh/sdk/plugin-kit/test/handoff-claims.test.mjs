/**
 * Guard: the handoff document must not claim a setting is live when no code writes it.
 *
 * This exists because one specific sentence was wrong for several rounds:
 *
 *     "| 5 | insert / queue / interrupt | configured - `busyEnter: steer` in the profile overlay |"
 *
 * `busyEnter` has no live write path in this repository. `settingsEntry()` is called only from
 * `DshComposerSendModeTest.kt`, no `settings.yaml` or overlay row carries the value, and the officially-live
 * mechanism (`ComposerSubmissionPolicy.setBusyEnter` through the composition form) is never invoked. So the App
 * runs the official default, `queue`.
 *
 * The document is the only thing a later reader trusts. A confident "configured" there is worse than silence,
 * because it ends the search.
 */
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const here = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(here, '../../../../..');
const HANDOFF = join(REPO, 'docs', 'architecture', 'DSH_HANDOFF_STATUS.md');
const SENDMODE = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'java', 'com', 'muyuchat', 'core', 'dsh',
  'runtime', 'config', 'DshComposerSendMode.kt');

test('the handoff document exists and is a single readable screen', () => {
  assert.ok(existsSync(HANDOFF), 'the handoff must exist - it is the only document a successor reads');
  const size = statSync(HANDOFF).size;
  assert.ok(size > 2_000, 'the handoff looks truncated: ' + size + ' bytes');
  assert.ok(size < 20_000, 'the handoff has grown past one screen: ' + size + ' bytes');
});

test('the handoff does not claim busyEnter is missing (it IS seeded via the payload template)', () => {
  // An earlier version of this guard asserted the opposite, on the strength of a search that never looked inside
  // payload.zip. The truth: dshhome/settings.yaml carries `busyEnter: steer` and the seeder copies it on a fresh
  // home. The assertion is inverted so a future edit cannot reinstate the wrong claim.
  const text = readFileSync(HANDOFF, 'utf8');
  assert.equal(/NOT configured - runs the official default/i.test(text), false,
    'that claim was wrong: steer is the seeded default from the payload template');
});

test('the source really has no separate writer, so the template is the single truth', () => {
  assert.ok(existsSync(SENDMODE), 'the send-mode source must exist');
  const source = readFileSync(SENDMODE, 'utf8');
  // The class is a projection: pure functions only. If a write appears, this test should be revisited.
  assert.ok(source.includes('fun project('), 'project() should exist');
  assert.ok(source.includes('fun settingsEntry('), 'settingsEntry() should exist');
  assert.ok(/not a live write path/.test(source),
    'settingsEntry stays a fixture renderer; the live path is the template copy + the official Settings row');
});

test('no settings document under core/ carries a busyEnter value', () => {
  // A shipped settings.yaml with busyEnter would be a live write path via importLegacyDocument(), which would make
  // the "not configured" statement wrong in the other direction.
  const root = join(REPO, 'core');
  const offenders = [];
  function walk(dir) {
    let entries;
    try {
      entries = readdirSync(dir, { withFileTypes: true });
    } catch {
      return;
    }
    for (const entry of entries) {
      const full = join(dir, entry.name);
      if (entry.isDirectory()) {
        if (entry.name === 'build' || entry.name === 'node_modules') continue;
        walk(full);
        continue;
      }
      if (!entry.name.startsWith('settings.yaml')) continue;
      try {
        if (readFileSync(full, 'utf8').includes('busyEnter')) offenders.push(full);
      } catch {
        /* unreadable is not an offender */
      }
    }
  }
  walk(root);
  assert.deepEqual(offenders, [],
    'a shipped settings document now carries busyEnter, which would be a real write path: ' + offenders.join(', '));
});

test('the handoff states that #9 is not loaded, not merely not started', () => {
  // The distinction matters: "not started" invites someone to implement it; "built but not installed" tells them
  // exactly what is missing.
  const text = readFileSync(HANDOFF, 'utf8');
  assert.ok(/not installed into the profile|never loaded/.test(text),
    'the handoff must say the slot package is built but never loaded');
});

test('the handoff keeps a decision register with the three real choices', () => {
  const text = readFileSync(HANDOFF, 'utf8');
  assert.ok(/Decision register/i.test(text),
    'the decision register is the one section a successor needs to act on');
  // Each of the three genuine choices must still be identifiable, or the register has silently lost one.
  for (const marker of ['needs your call', 'busyEnter', 'ui-layout', 'gate']) {
    assert.ok(text.includes(marker), 'the register no longer mentions: ' + marker);
  }
});

test('the handoff records the refuted premises, not just the surviving ones', () => {
  // The value of this document is that it stops a successor repeating a premise that measurement already killed.
  const text = readFileSync(HANDOFF, 'utf8');
  assert.ok(/React is unreachable/.test(text),
    'the React-reachability refutation must stay: building on it would ship a private React');
  assert.ok(/ui-layout.*cannot migrate|migrate to CSS variables/i.test(text) || /cannot.*CSS variables/.test(text),
    'the "ui-layout cannot migrate to CSS" refutation must stay');
});
