/**
 * Tests for the share card protocol. Every assertion here corresponds to a failure mode a real share link can hit:
 * a round trip, a tampered ciphertext, a wrong key, an oversized card, and a key that leaks into the wrong part of the
 * URL. If this file passes, the protocol's local half is trustworthy; if it fails, nothing about item 10 may be claimed.
 */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

import {
  CARD_VERSION,
  LIMITS,
  ShareCardError,
  decryptCard,
  encryptCard,
  exportKey,
  generateKey,
  importKey,
  normaliseCard,
  parseCard,
  readShareLink,
  serialiseCard,
  shareLink
} from '../src/card.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));

/** A representative conversation: two roles, a quote, and a newline - the shapes that break naive serialisers. */
const SAMPLE = {
  title: '测试会话',
  createdAt: 1763000000,
  turns: [
    { role: 'user', text: '第一条消息，带"引号"和\n换行。' },
    { role: 'assistant', text: '  trailing spaces are stripped  ' }
  ]
};

test('a normal card is accepted and keeps its turns in order', () => {
  const card = normaliseCard(SAMPLE);
  assert.equal(card.v, CARD_VERSION);
  assert.equal(card.turns.length, 2);
  assert.equal(card.turns[0].role, 'user');
  assert.equal(card.turns[1].text, 'trailing spaces are stripped');
});

test('an unknown role is refused with a specific code', () => {
  assert.throws(
    () => normaliseCard({ turns: [{ role: 'tool', text: 'x' }] }),
    (error) => error instanceof ShareCardError && error.code === 'TURN_ROLE'
  );
});

test('an empty card is refused rather than encrypted as a blank', () => {
  assert.throws(
    () => normaliseCard({ turns: [] }),
    (error) => error instanceof ShareCardError && error.code === 'CARD_EMPTY'
  );
});

test('a card over the turn ceiling is refused', () => {
  const turns = Array.from({ length: LIMITS.maxTurns + 1 }, () => ({ role: 'user', text: 'x' }));
  assert.throws(
    () => normaliseCard({ turns }),
    (error) => error instanceof ShareCardError && error.code === 'CARD_TOO_MANY_TURNS'
  );
});

test('a single turn over the per-turn ceiling is refused', () => {
  const text = 'y'.repeat(LIMITS.maxTurnChars + 1);
  assert.throws(
    () => normaliseCard({ turns: [{ role: 'user', text }] }),
    (error) => error instanceof ShareCardError && error.code === 'TURN_TOO_LONG'
  );
});

test('canonical serialisation is stable and independent of input key order', () => {
  const a = serialiseCard({ turns: SAMPLE.turns, title: SAMPLE.title, createdAt: SAMPLE.createdAt });
  const b = serialiseCard({ createdAt: SAMPLE.createdAt, title: SAMPLE.title, turns: SAMPLE.turns });
  assert.equal(a, b, 'the same card must always serialise to the same bytes');
  // Field order is explicit, so the string starts with the version and ends at the turns array.
  assert.ok(a.startsWith('{"v":1,"title":'));
  assert.ok(a.endsWith(']}'));
});

test('serialise then parse returns the same card', () => {
  const card = normaliseCard(SAMPLE);
  const round = parseCard(serialiseCard(card));
  assert.deepEqual(round, card);
});

test('a future card version is refused on parse', () => {
  const card = normaliseCard(SAMPLE);
  const text = serialiseCard(card).replace('{"v":1', '{"v":2');
  assert.throws(
    () => parseCard(text),
    (error) => error instanceof ShareCardError && error.code === 'CARD_VERSION'
  );
});

test('encrypt then decrypt returns the original card', async () => {
  const key = await generateKey();
  const payload = await encryptCard(SAMPLE, key);
  assert.equal(payload.v, CARD_VERSION);
  assert.equal(typeof payload.iv, 'string');
  assert.equal(typeof payload.data, 'string');

  const back = await decryptCard(payload, key);
  assert.deepEqual(back, normaliseCard(SAMPLE));
});

test('the payload never contains the key', async () => {
  const key = await generateKey();
  const keyText = await exportKey(key);
  const payload = await encryptCard(SAMPLE, key);
  const joined = payload.iv + payload.data;
  assert.equal(joined.includes(keyText), false, 'the key must not be embedded in the ciphertext');
});

test('a tampered ciphertext fails authentication instead of yielding a partial card', async () => {
  const key = await generateKey();
  const payload = await encryptCard(SAMPLE, key);
  // Flip one base64url character in the middle of the data.
  const index = Math.floor(payload.data.length / 2);
  const flipped = payload.data[index] === 'A' ? 'B' : 'A';
  const dirty = { ...payload, data: payload.data.slice(0, index) + flipped + payload.data.slice(index + 1) };
  await assert.rejects(
    () => decryptCard(dirty, key),
    (error) => error instanceof ShareCardError && error.code === 'DECRYPT_FAILED'
  );
});

test('a wrong key fails authentication', async () => {
  const key = await generateKey();
  const other = await generateKey();
  const payload = await encryptCard(SAMPLE, key);
  await assert.rejects(
    () => decryptCard(payload, other),
    (error) => error instanceof ShareCardError && error.code === 'DECRYPT_FAILED'
  );
});

test('a key that is not 32 bytes is refused', async () => {
  await assert.rejects(
    () => importKey('AAAA'),
    (error) => error instanceof ShareCardError && error.code === 'KEY_SHAPE'
  );
});

test('an exported key re-imports and still decrypts', async () => {
  const key = await generateKey();
  const text = await exportKey(key);
  const reimported = await importKey(text);
  const payload = await encryptCard(SAMPLE, key);
  const back = await decryptCard(payload, reimported);
  assert.equal(back.turns.length, 2);
});

test('a share link keeps the key in the FRAGMENT, which servers never receive', async () => {
  const key = await generateKey();
  const keyText = await exportKey(key);
  const payload = await encryptCard(SAMPLE, key);
  const url = shareLink('https://example.test/replay', payload, keyText);

  const beforeHash = url.slice(0, url.indexOf('#'));
  assert.equal(beforeHash.includes(keyText), false, 'the key must not appear before the fragment');
  assert.ok(url.includes('#mca-key=' + keyText));

  const read = readShareLink(url);
  assert.deepEqual(read.payload, payload);
  assert.equal(read.key, keyText);
  const back = await decryptCard(read.payload, await importKey(read.key));
  assert.deepEqual(back, normaliseCard(SAMPLE));
});

test('a link without a fragment carries no key and is refused', () => {
  assert.throws(
    () => readShareLink('https://example.test/replay?mca-card=abc'),
    (error) => error instanceof ShareCardError && error.code === 'LINK_KEY'
  );
});

test('the module is our own source, not a copy of another project', () => {
  // The plan's constraint: dsh-go's protocol may be matched semantically but its text may not be copied. Assert the
  // header states that, so a future edit cannot silently paste foreign code in without confronting the licence line.
  const source = readFileSync(join(HERE, '..', 'src', 'card.mjs'), 'utf8');
  assert.ok(source.includes('@mca/dsh-share-card'), 'the module must carry its own header');
  assert.equal(/AGPL/.test(source), false, 'no AGPL-era text may appear in our source');
});
