/**
 * Guard: the record's load-bearing numbers must still match reality.
 *
 * `DSH_PARITY.md` is ~247 KB across many rounds, and every figure in it was true when written. The risk is drift:
 * later work changes the thing, the number stays. That is the exact class of defect this session kept finding
 * elsewhere - a stale SURFACES count, a stale pins package name, a stale README severity - so the record gets the
 * same treatment.
 *
 * Each assertion re-derives one figure from its source of truth. Anything not cheaply re-derivable is left out
 * deliberately rather than asserted from memory.
 */
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';
import { inflateRawSync } from 'node:zlib';

import { SURFACES } from '../../../packages/mca-dsh-slot/lib/manifest.mjs';

const here = dirname(fileURLToPath(import.meta.url));
// test -> plugin-kit, ... -> sdk, ... -> mca-dsh, ... -> third_party, ... -> repo root.
const REPO = resolve(here, '../../../../..');
const PAYLOAD = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'assets', 'dsh', 'payload.zip');
const ASSETS = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'assets', 'dsh-seam', 'mca-mobile');
const PATCHES = join(REPO, 'scripts', 'dsh', 'patches');
const LOCK = join(REPO, 'scripts', 'dsh', 'payload-lock.json');
const DOC = join(REPO, 'docs', 'architecture', 'DSH_PARITY.md');
const PRESENT = existsSync(PAYLOAD) && existsSync(DOC);

/** Read a zip's central directory without a dependency. */
function zipIndex(path) {
  const buf = readFileSync(path);
  let eocd = -1;
  for (let i = buf.length - 22; i >= 0 && i > buf.length - 65558; i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break; }
  }
  if (eocd < 0) throw new Error('not a zip');
  // The classic end-of-central-directory record stores the entry count in 16 bits, so anything above 65,535 wraps to a
  // meaningless number. That was latent while the archive held 42,228 entries and became wrong at 70,317 after A2 rebuilt
  // it from the official closure. When the field is saturated, the real count comes from the ZIP64 record.
  let count = buf.readUInt16LE(eocd + 10);
  let cdOffset = buf.readUInt32LE(eocd + 16);
  if (count === 0xffff || cdOffset === 0xffffffff) {
    let locator = -1;
    for (let i = eocd - 20; i >= 0 && i > eocd - 20 - 65558; i--) {
      if (buf.readUInt32LE(i) === 0x07064b50) { locator = i; break; }
    }
    if (locator < 0) throw new Error('zip64 locator missing although the classic count is saturated');
    const zip64Eocd = Number(buf.readBigUInt64LE(locator + 8));
    if (buf.readUInt32LE(zip64Eocd) !== 0x06064b50) throw new Error('bad zip64 end of central directory');
    count = Number(buf.readBigUInt64LE(zip64Eocd + 32));
    cdOffset = Number(buf.readBigUInt64LE(zip64Eocd + 48));
  }
  let at = cdOffset;
  const entries = [];
  for (let i = 0; i < count; i++) {
    if (buf.readUInt32LE(at) !== 0x02014b50) throw new Error('bad central record');
    const method = buf.readUInt16LE(at + 10);
    const compSize = buf.readUInt32LE(at + 20);
    const nameLen = buf.readUInt16LE(at + 28);
    const extraLen = buf.readUInt16LE(at + 30);
    const commentLen = buf.readUInt16LE(at + 32);
    const localOff = buf.readUInt32LE(at + 42);
    const name = buf.toString('utf8', at + 46, at + 46 + nameLen);
    entries.push({ name, method, compSize, localOff });
    at += 46 + nameLen + extraLen + commentLen;
  }
  return { buf, entries };
}

function readEntry(zip, entry) {
  const lNameLen = zip.buf.readUInt16LE(entry.localOff + 26);
  const lExtraLen = zip.buf.readUInt16LE(entry.localOff + 28);
  const start = entry.localOff + 30 + lNameLen + lExtraLen;
  const raw = zip.buf.subarray(start, start + entry.compSize);
  if (entry.method === 0) return raw;
  if (entry.method === 8) return inflateRawSync(raw);
  return null;
}

test('SURFACES is 92 unique keys', () => {
  assert.equal(SURFACES.length, 92, 'SURFACES count drifted from the recorded 92');
  assert.equal(new Set(SURFACES).size, 92, 'SURFACES has duplicates');
});

test('the payload archive matches its recorded identity', { skip: !PRESENT }, () => {
  const sha = createHash('sha256').update(readFileSync(PAYLOAD)).digest('hex');
  // Re-pinned for A2: the payload is now assembled from the official npm closure, with MCA's own tool packages and the
  // verified runtime/ tree inside it, instead of being extracted from the reference APK. Size and entry count move with it.
  assert.equal(sha.slice(0, 8), '49fed1da', 'payload sha256 must match the pinned A2 archive');
  const lock = JSON.parse(readFileSync(LOCK, 'utf8'));
  assert.equal(lock.payloadSha256, sha, 'the lock must name the archive that is actually packaged');
  assert.equal(lock.payloadSize, statSync(PAYLOAD).size, 'the lock must agree with the archive size');
  const zip = zipIndex(PAYLOAD);
  assert.equal(zip.entries.length, 70317, 'payload entry count drifted from the recorded 70,317');
});

test('the payload still carries 60 client-ui packages', { skip: !PRESENT }, () => {
  const zip = zipIndex(PAYLOAD);
  const pkgs = new Set();
  for (const e of zip.entries) {
    if (e.name.includes('node_modules/@deepseek-ai/dsh-client-ui-')) {
      pkgs.add(e.name.split('node_modules/@deepseek-ai/')[1].split('/')[0]);
    }
  }
  assert.equal(pkgs.size, 60, 'client-ui package count drifted from the recorded 60');
});

test('index.html is still 1,046 bytes and carries no truncated fragment and no import map', { skip: !PRESENT }, () => {
  const zip = zipIndex(PAYLOAD);
  const entry = zip.entries.find((e) => e.name.endsWith('dsh-web-frontend/dist/index.html'));
  assert.ok(entry, 'index.html entry must exist');
  const body = readEntry(zip, entry).toString('utf8');
  assert.equal(body.length, 1046, 'index.html size drifted from the recorded 1,046');
  assert.ok(!body.includes('</bile.js>'), 'the truncated fragment reported as absent has reappeared');
  assert.ok(!body.includes('importmap'), 'an import map appeared; section 60 said there is none');
});

test('the mobile assets are still the recorded sizes', () => {
  for (const [name, want] of [['mobile.js', 40363], ['mobile.css', 6545]]) {
    const p = join(ASSETS, name);
    assert.ok(existsSync(p), name + ' is missing');
    assert.equal(statSync(p).size, want, name + ' size drifted from the recorded ' + want);
  }
});

test('the patch set is still 19 bodies with 16 modify and 3 added', () => {
  // Count the .diff bodies directly rather than shelling out: a test that depends on PowerShell is a test that
  // fails for the wrong reason on another machine.
  const diffs = readdirSync(PATCHES).filter((name) => name.endsWith('.diff'));
  assert.equal(diffs.length, 19, 'patch body count drifted from the recorded 19');

  const pins = JSON.parse(readFileSync(join(PATCHES, 'pins.json'), 'utf8'));
  const entries = pins.entries || pins.patches || [];
  assert.equal(entries.length, 19, 'pins entry count drifted from the recorded 19');
  const kinds = {};
  for (const e of entries) kinds[e.kind || '?'] = (kinds[e.kind || '?'] || 0) + 1;
  assert.equal(kinds.modify, 16, 'modify count drifted from the recorded 16');
  assert.equal(kinds.added, 3, 'added count drifted from the recorded 3');
});

test('payload-lock still records an npm source and no APK', () => {
  const data = JSON.parse(readFileSync(LOCK, 'utf8'));
  assert.equal(data.apkSize, 0, 'apkSize drifted from the recorded 0');
  assert.equal(data.apkSha256, null, 'apkSha256 drifted from the recorded null');
  assert.ok(String(data.apkUrl).startsWith('npm:'), 'apkUrl no longer starts with npm:');
  assert.equal((data.criticalFiles || []).length, 6, 'criticalFiles count drifted from the recorded 6');
});

test('the record itself still states the headline figures', { skip: !PRESENT }, () => {
  const text = readFileSync(DOC, 'utf8');
  for (const claim of ['92 surface', '42,228', '2a74a8e3', '1,046']) {
    assert.ok(text.includes(claim), 'the record no longer states: ' + claim);
  }
  assert.ok(text.length > 200_000, 'the record shrank unexpectedly: ' + text.length + ' bytes');
});
