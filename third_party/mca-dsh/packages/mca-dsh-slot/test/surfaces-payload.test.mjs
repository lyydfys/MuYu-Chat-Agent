/**
 * Guard: SURFACES must cover every slot name the payload actually registers.
 *
 * Why this test exists: `SURFACES` was measured at 81 keys and silently missed 11 that the payload really
 * registers (among them `conversation.composer.bar` and `conversation.composer.dock`, the mount points
 * item #9 needs). A missing key makes a legitimate declaration get `unknown-surface` and be dropped with no
 * signal, so drift here is invisible in production and only shows up as "my plugin did nothing".
 *
 * This test re-derives the vocabulary from the packaged archive on every run, so the list cannot silently
 * fall behind a payload update. It skips (rather than fails) when the archive is absent, because the SDK is
 * publishable without the payload and a missing input is not a code defect.
 */
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join, resolve } from 'node:path';
import test from 'node:test';
import { SURFACES } from '../lib/manifest.mjs';

const here = dirname(fileURLToPath(import.meta.url));
// test -> mca-dsh-slot -> packages -> mca-dsh -> third_party -> repo root: five levels up.
const REPO = resolve(here, '../../../../..');
const PAYLOAD = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'assets', 'dsh', 'payload.zip');

/** Minimal central-directory reader: enough to list entry names without a zip dependency. */
function listZipEntries(path) {
  const buf = readFileSync(path);
  let eocd = -1;
  for (let i = buf.length - 22; i >= 0 && i > buf.length - 65558; i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) {
      eocd = i;
      break;
    }
  }
  if (eocd < 0) throw new Error('not a zip: end-of-central-directory not found');
  const count = buf.readUInt16LE(eocd + 10);
  let at = buf.readUInt32LE(eocd + 16);
  const names = [];
  for (let i = 0; i < count; i++) {
    if (buf.readUInt32LE(at) !== 0x02014b50) throw new Error('bad central directory record');
    const nameLen = buf.readUInt16LE(at + 28);
    const extraLen = buf.readUInt16LE(at + 30);
    const commentLen = buf.readUInt16LE(at + 32);
    names.push(buf.toString('utf8', at + 46, at + 46 + nameLen));
    at += 46 + nameLen + extraLen + commentLen;
  }
  return names;
}

/** Read one entry's bytes by locating it through the local header chain (deflate or stored). */
function readZipEntry(path, wanted) {
  const buf = readFileSync(path);
  let eocd = -1;
  for (let i = buf.length - 22; i >= 0 && i > buf.length - 65558; i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break; }
  }
  if (eocd < 0) return null;
  const count = buf.readUInt16LE(eocd + 10);
  let at = buf.readUInt32LE(eocd + 16);
  for (let i = 0; i < count; i++) {
    if (buf.readUInt32LE(at) !== 0x02014b50) return null;
    const method = buf.readUInt16LE(at + 10);
    const compSize = buf.readUInt32LE(at + 20);
    const nameLen = buf.readUInt16LE(at + 28);
    const extraLen = buf.readUInt16LE(at + 30);
    const commentLen = buf.readUInt16LE(at + 32);
    const localOff = buf.readUInt32LE(at + 42);
    const name = buf.toString('utf8', at + 46, at + 46 + nameLen);
    if (name === wanted) {
      // local header: 30 + nameLen + extraLen bytes before the payload
      const lNameLen = buf.readUInt16LE(localOff + 26);
      const lExtraLen = buf.readUInt16LE(localOff + 28);
      const start = localOff + 30 + lNameLen + lExtraLen;
      const raw = buf.subarray(start, start + compSize);
      if (method === 0) return raw;
      if (method === 8) return inflateRaw(raw);
      return null;
    }
    at += 46 + nameLen + extraLen + commentLen;
  }
  return null;
}

function inflateRaw(bytes) {
  // Node exposes zlib; use it lazily so the test stays dependency-light.
  const zlib = process.getBuiltinModule
    ? process.getBuiltinModule('node:zlib')
    : null;
  if (!zlib) throw new Error('zlib unavailable');
  return zlib.inflateRawSync(bytes);
}

/** Every `slots.register({ name: "..." })` name in the official client artifacts. */
function registeredNames(payloadPath) {
  const names = listZipEntries(payloadPath);
  const targets = names.filter(
    (n) => n.startsWith('dshroot/lib/node_modules/@deepseek-ai/dsh-client-ui-') && n.endsWith('/lib/client.js'),
  );
  const out = new Set();
  for (const entry of targets) {
    const bytes = readZipEntry(payloadPath, entry);
    if (!bytes) continue;
    const text = bytes.toString('utf8');
    const re = /slots\.register\(\s*\{[^}]{0,400}?name:\s*["'`]([^"'`]+)["'`]/g;
    let m;
    while ((m = re.exec(text)) !== null) out.add(m[1]);
  }
  return out;
}

test('SURFACES covers every slot the packaged payload registers', { skip: !existsSync(PAYLOAD) }, () => {
  const actual = registeredNames(PAYLOAD);
  assert.ok(actual.size > 0, 'the payload scan must find at least one registered slot');

  const declared = new Set(SURFACES);
  const missing = [...actual].filter((n) => !declared.has(n)).sort();
  assert.deepEqual(
    missing,
    [],
    'SURFACES omits slots the payload registers (they would be dropped as unknown-surface): ' + missing.join(', '),
  );
});
