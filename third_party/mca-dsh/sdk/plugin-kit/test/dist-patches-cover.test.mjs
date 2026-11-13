/**
 * Guard: the two frontend-DIST patches are NOT removable, and the record must say so.
 *
 * This exists because I claimed the opposite and then measured coverage:
 *
 *   dist mobile.css   +415 lines  ->  305 of 307 non-trivial added lines absent from the live runtime asset
 *   dist mobile.js    +266 lines  ->  176 of 188 non-trivial added lines absent from the live asset
 *
 * The dist mobile.js diff carries item #3 - the `Iterator.prototype.join` polyfill without which an older WebView throws
 * ReferenceError at a plugin's top level and shows a white page. Unreferenced is not the same as irrelevant: the
 * runtime injects a DIFFERENT file, so the dist file's uniqueness is exactly why it exists.
 *
 * The assertions read the artefacts, not the prose, so this cannot rot into a sentence nobody re-checks.
 */
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const here = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(here, '../../../../..');
const PATCHES = join(REPO, 'scripts', 'dsh', 'patches');
const LIVE_CSS = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'assets', 'dsh-seam', 'mca-mobile', 'mobile.css');
const LIVE_JS = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'assets', 'dsh-seam', 'mca-mobile', 'mobile.js');
const DIST_JS = join(PATCHES, 'deepseek-ai_dsh-web-frontend_dist_mobile.js.diff');
const DIST_CSS = join(PATCHES, 'deepseek-ai_dsh-web-frontend_dist_mobile.css.diff');
const HANDOFF = join(REPO, 'docs', 'architecture', 'DSH_HANDOFF_STATUS.md');

const PRESENT = existsSync(DIST_JS) && existsSync(DIST_CSS) && existsSync(LIVE_JS) && existsSync(LIVE_CSS);

/** Non-trivial added lines of a diff, whitespace-normalised. */
function addedNormalised(path) {
  const out = [];
  for (const line of readFileSync(path, 'utf8').split('\n')) {
    if (!line.startsWith('+') || line.startsWith('+++')) continue;
    const norm = line.slice(1).replace(/\s+/g, '');
    if (norm.length >= 20) out.push(norm);
  }
  return out;
}

test('the dist mobile.js diff carries the Iterator.prototype.join polyfill (item #3)', { skip: !PRESENT }, () => {
  const text = readFileSync(DIST_JS, 'utf8');
  assert.ok(/Iterator\.prototype\.join/.test(text),
    'the dist JS diff is the #3 polyfill; if this ever stops being true the classification must be revisited');
});

test('the dist mobile.css diff uses a hash-resistant attribute-selector strategy', { skip: !PRESENT }, () => {
  const text = readFileSync(DIST_CSS, 'utf8');
  assert.ok(/class\*=/i.test(text),
    'the dist CSS diff keys on [class*="_name_"] so it survives Vite hash churn');
});

test('the dist patches are largely NOT covered by the live runtime assets', { skip: !PRESENT }, () => {
  // The core disproof of "nothing references it, therefore remove it".
  const liveJs = readFileSync(LIVE_JS, 'utf8').replace(/\s+/g, '');
  const liveCss = readFileSync(LIVE_CSS, 'utf8').replace(/\s+/g, '');

  const jsAdded = addedNormalised(DIST_JS);
  const jsMissing = jsAdded.filter((l) => !liveJs.includes(l));
  assert.ok(jsMissing.length > jsAdded.length * 0.5,
    'at least half the dist JS additions must be absent from the live asset; missing ' + jsMissing.length
    + ' of ' + jsAdded.length);

  const cssAdded = addedNormalised(DIST_CSS);
  const cssMissing = cssAdded.filter((l) => !liveCss.includes(l));
  assert.ok(cssMissing.length > cssAdded.length * 0.5,
    'at least half the dist CSS additions must be absent from the live asset; missing ' + cssMissing.length
    + ' of ' + cssAdded.length);
});

test('the record states the dist patches are NOT removable', { skip: !existsSync(HANDOFF) }, () => {
  const text = readFileSync(HANDOFF, 'utf8');
  assert.ok(/NOT removable/i.test(text),
    'the handoff must state the withdrawal, not the original claim');
  assert.equal(/demonstrably unnecessary/i.test(text), false,
    'the retracted phrase must not come back');
});
