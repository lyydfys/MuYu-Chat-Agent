/**
 * Guard: `busyEnter: steer` reaches the device through the payload template, and the handoff says so.
 *
 * THIS GUARD WAS INITIALLY WRONG
 *
 * An earlier version asserted the opposite - that no live write path exists and that the official default `queue`
 * runs. That conclusion came from searching Kotlin and repo files for `busyEnter` and never looking inside
 * `payload.zip`, where the settings template lives. The guard would have locked the mistake in, which is the
 * general hazard: a test can preserve an error as durably as it preserves a fact.
 *
 * It now asserts the REAL chain, from source rather than from prose:
 *
 *   1. payload.zip carries dshhome/settings.yaml with `ui-conversation: { busyEnter: steer }`
 *   2. DshGatewayConfigSeeder copies the template into a fresh home when settings.yaml is absent
 *   3. the seeder never overwrites an existing settings.yaml (so a user's `queue` survives)
 *   4. the handoff states this
 */
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';
import { inflateRawSync } from 'node:zlib';

const here = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(here, '../../../../..');
const HANDOFF = join(REPO, 'docs', 'architecture', 'DSH_HANDOFF_STATUS.md');
const PAYLOAD = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'assets', 'dsh', 'payload.zip');
const SEEDER = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'java', 'com', 'muyuchat', 'core', 'dsh',
  'runtime', 'config', 'DshGatewayConfigSeeder.kt');

/** Read one zip entry without a dependency: walk the central directory, then inflate. */
function readZipEntry(path, suffix) {
  const buf = readFileSync(path);
  let eocd = -1;
  for (let i = buf.length - 22; i >= 0 && i > buf.length - 65558; i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break; }
  }
  assert.ok(eocd >= 0, 'payload.zip has no end-of-central-directory record');
  const count = buf.readUInt16LE(eocd + 10);
  let at = buf.readUInt32LE(eocd + 16);
  for (let i = 0; i < count; i++) {
    assert.equal(buf.readUInt32LE(at), 0x02014b50, 'bad central directory record');
    const method = buf.readUInt16LE(at + 10);
    const compSize = buf.readUInt32LE(at + 20);
    const nameLen = buf.readUInt16LE(at + 28);
    const extraLen = buf.readUInt16LE(at + 30);
    const commentLen = buf.readUInt16LE(at + 32);
    const localOff = buf.readUInt32LE(at + 42);
    const name = buf.toString('utf8', at + 46, at + 46 + nameLen);
    if (name.endsWith(suffix)) {
      const lNameLen = buf.readUInt16LE(localOff + 26);
      const lExtraLen = buf.readUInt16LE(localOff + 28);
      const start = localOff + 30 + lNameLen + lExtraLen;
      const raw = buf.subarray(start, start + compSize);
      const out = method === 0 ? raw : (method === 8 ? inflateRawSync(raw) : null);
      assert.ok(out, 'unsupported compression method ' + method);
      return { name, text: out.toString('utf8') };
    }
    at += 46 + nameLen + extraLen + commentLen;
  }
  return null;
}

const PRESENT = existsSync(PAYLOAD) && existsSync(SEEDER);

test('the payload template carries busyEnter: steer', { skip: !PRESENT }, () => {
  const entry = readZipEntry(PAYLOAD, 'dshhome/settings.yaml');
  assert.ok(entry, 'the payload must carry dshhome/settings.yaml - it is the seeded settings template');
  assert.ok(entry.text.includes('busyEnter: steer'),
    'the template must seed steer, which is what makes #5 live on a fresh home: ' + entry.text);
  assert.ok(entry.text.includes('ui-conversation'),
    'the field must live under the namespace the official plugin owns: ' + entry.text);
});

test('the seeder copies that template into a fresh home', { skip: !PRESENT }, () => {
  const source = readFileSync(SEEDER, 'utf8');
  // The copy branch: source = template settings.yaml, target = home settings.yaml, guarded by "target absent".
  assert.ok(source.includes('SETTINGS_NAME'), 'the seeder must know the settings file name');
  assert.ok(/settingsSource/.test(source) && /settingsTarget/.test(source),
    'the seeder must resolve both a template source and a home target');
  assert.ok(/copyAtomically/.test(source), 'the copy must be atomic');
  assert.ok(/!\s*settingsTarget\.isFile/.test(source),
    'the copy must only run when the target is ABSENT, so a user choice is never overwritten');
});

test('the seeder does not itself hard-code busyEnter, so the template is the single source', { skip: !PRESENT }, () => {
  const source = readFileSync(SEEDER, 'utf8');
  // If the seeder also wrote busyEnter, there would be two competing sources of that value.
  assert.equal(source.includes('busyEnter'), false,
    'busyEnter must come only from the template; a second writer would be a second truth');
});

test('the handoff states the seeded default rather than claiming nothing is configured', { skip: !existsSync(HANDOFF) }, () => {
  const text = readFileSync(HANDOFF, 'utf8');
  assert.equal(/NOT configured - runs the official default/i.test(text), false,
    'that claim was wrong: the template seeds steer on a fresh home');
  assert.ok(/seeded default|template.*busyEnter|busyEnter: steer/i.test(text),
    'the handoff must state that steer is the seeded default');
  assert.ok(/interrupt/i.test(text), 'and that interrupt-and-send is still absent');
});

test('the handoff does not overclaim either: interrupt-and-send is still owed', { skip: !existsSync(HANDOFF) }, () => {
  const text = readFileSync(HANDOFF, 'utf8');
  // Two-thirds done is not done. If the handoff ever says #5 is complete, this fails.
  assert.equal(/5 \| insert \/ queue \/ interrupt \| \*\*complete\*\*/i.test(text), false,
    '#5 is two-thirds done; the interrupt-and-send gesture still does not exist');
});
