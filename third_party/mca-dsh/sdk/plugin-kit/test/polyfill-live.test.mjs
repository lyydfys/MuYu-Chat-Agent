/**
 * Guard: #3 is delivered by the LIVE injected asset, and the archive's index.html does not load the dist copies.
 *
 * This reconciles a contradiction that produced two opposite wrong positions in one session. The assertions read the
 * artefacts, so the conclusion cannot rot:
 *
 *   1. the archive's index.html references neither dist mobile file  -> the dist copies are never loaded
 *   2. the live injected asset contains its own polyfill             -> #3 is live anyway
 *   3. the dist index.html patch changes the viewport, and that change IS present in the archive (load-independent)
 */
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';
import { inflateRawSync } from 'node:zlib';

const here = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(here, '../../../../..');
const PAYLOAD = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'assets', 'dsh', 'payload.zip');
const LIVE_JS = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'assets', 'dsh-seam', 'mca-mobile', 'mobile.js');
const DIST_INDEX_DIFF = join(REPO, 'scripts', 'dsh', 'patches',
  'deepseek-ai_dsh-web-frontend_dist_index.html.diff');

/** Minimal zip read: find the entry, inflate it. */
function readZipEntry(path, suffix) {
  const buf = readFileSync(path);
  let eocd = -1;
  for (let i = buf.length - 22; i >= 0 && i > buf.length - 65558; i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break; }
  }
  assert.ok(eocd >= 0, 'no zip EOCD');
  const count = buf.readUInt16LE(eocd + 10);
  let at = buf.readUInt32LE(eocd + 16);
  for (let i = 0; i < count; i++) {
    const method = buf.readUInt16LE(at + 10);
    const compSize = buf.readUInt32LE(at + 20);
    const nameLen = buf.readUInt16LE(at + 28);
    const extraLen = buf.readUInt16LE(at + 30);
    const commentLen = buf.readUInt16LE(at + 32);
    const localOff = buf.readUInt32LE(at + 42);
    const name = buf.toString('utf8', at + 46, at + 46 + nameLen);
    if (name.endsWith(suffix)) {
      const lName = buf.readUInt16LE(localOff + 26);
      const lExtra = buf.readUInt16LE(localOff + 28);
      const start = localOff + 30 + lName + lExtra;
      const raw = buf.subarray(start, start + compSize);
      return { name, text: (method === 0 ? raw : inflateRawSync(raw)).toString('utf8') };
    }
    at += 46 + nameLen + extraLen + commentLen;
  }
  return null;
}

const HAVE_PAYLOAD = existsSync(PAYLOAD);

test("the archive's index.html loads neither dist mobile file", { skip: !HAVE_PAYLOAD }, () => {
  const entry = readZipEntry(PAYLOAD, 'dshroot/lib/node_modules/@deepseek-ai/dsh-web-frontend/dist/index.html');
  assert.ok(entry, 'index.html must exist in the archive');
  assert.equal(entry.text.includes('mobile.js'), false, 'nothing loads dist/mobile.js');
  assert.equal(entry.text.includes('mobile.css'), false, 'nothing loads dist/mobile.css');
});

test('the archive viewport carries the dist index.html patch, which needs no loader', { skip: !HAVE_PAYLOAD }, () => {
  const entry = readZipEntry(PAYLOAD, 'dsh-web-frontend/dist/index.html');
  assert.ok(entry.text.includes('maximum-scale=1.0'), 'the viewport patch must be present in the shipped archive');
  assert.ok(entry.text.includes('user-scalable=no'), 'the zoom lock must be present');
  // and the diff is what introduced it
  const diff = readFileSync(DIST_INDEX_DIFF, 'utf8');
  assert.ok(/maximum-scale=1\.0/.test(diff), 'the diff is the source of that viewport change');
});

test('the LIVE injected asset carries its own Iterator polyfill (item #3)', () => {
  assert.ok(existsSync(LIVE_JS), 'the injected mobile.js must exist');
  const live = readFileSync(LIVE_JS, 'utf8');
  assert.ok(/Iterator/.test(live), 'the live asset must reference Iterator');
  assert.ok(/defineJoin|prototype\.join/.test(live), 'the live asset must implement the join polyfill');
  // The identifying probe proves it walks the real %IteratorPrototype%, not a bespoke object.
  const probe = 'Object.getPrototypeOf(Object.getPrototypeOf([][Symbol.iterator]()))';
  assert.ok(live.replace(/\s+/g, '').includes(probe.replace(/\s+/g, '')),
    'the live asset must locate the real iterator prototype, which is what makes the polyfill correct');
});

test('the live asset is marked as ours, so its provenance is checkable', () => {
  const live = readFileSync(LIVE_JS, 'utf8');
  assert.ok(live.includes('__mcaMobile'), 'the installer shape-checks for __mcaMobile');
  assert.ok(live.includes('visualViewport'), 'the installer shape-checks for visualViewport');
});
