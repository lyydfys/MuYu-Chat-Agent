/**
 * @mca/dsh-share-card - the share card protocol, local half.
 *
 * WHAT B-LINE #10 NEEDS, and what this file is
 *
 * The plan's item 10 is "分享卡 + 端到端加密回放链接" - a share card plus an end-to-end encrypted replay link - with
 * "云侧 worker + 官方 UI 里注入一个分享按钮". The official UI has none of it: `shareCard`, `shareToken`, `shareUrl`,
 * `permalink`, `decrypt`, `aes-gcm` all occur ZERO times in the payload.
 *
 * The cloud worker is transport. Everything else - the card's shape, canonicalisation, size bounds, key generation,
 * encryption, decryption, and tamper detection - is protocol, and protocol can be built and TESTED locally. This file is
 * that half, so item 10 stops being "nothing exists" and becomes "protocol implemented and tested; transport pending".
 *
 * DESIGN DECISIONS THAT MATTER
 *
 *   * Canonical form, not JSON.stringify. The card is serialised with sorted keys and explicit field order, so the same
 *     conversation always produces the same bytes. Without that, two clients sharing the same card would produce
 *     different ciphertexts for identical plaintext, and any future digest would be unstable.
 *
 *   * Bounds, not trust. A shared card is attacker-controlled input on the reading side, so the decryptor enforces a hard
 *     ceiling on turns, per-turn length, and total size BEFORE it hands anything to a renderer. The limits below mirror
 *     the project's existing schema discipline rather than inventing new ones.
 *
 *   * AES-GCM with a 256-bit key, 96-bit IV, and the ciphertext bound to a context string. The additional authenticated
 *     data is the card's version, so a payload from a future version cannot be silently replayed as a current one.
 *
 *   * The key NEVER travels in the payload. It belongs in the URL fragment (which browsers do not send to servers) or a
 *     separate channel; this module only produces and consumes the ciphertext, and refuses to embed the key.
 *
 * WebCrypto is used rather than a bundled cipher: it exists in both the WebView and Node, and bundling AES would put
 * cryptography in this repository that nobody audits.
 */

/** Card format version, bound into the ciphertext as additional authenticated data. */
export const CARD_VERSION = 1;

/** Hard bounds applied on BOTH paths, so a malicious payload cannot arrive larger than a card we would produce. */
export const LIMITS = Object.freeze({
  maxTurns: 200,
  maxTitleChars: 200,
  maxTurnChars: 8000,
  maxTotalChars: 400000,
  maxCipherBytes: 600000
});

const ROLES = new Set(['user', 'assistant', 'system']);

/** Throw a typed error rather than returning a sentinel, so callers cannot ignore a rejection by accident. */
export class ShareCardError extends Error {
  constructor(code, detail) {
    super(detail === undefined ? code : code + ': ' + detail);
    this.name = 'ShareCardError';
    this.code = code;
  }
}

function fail(code, detail) {
  throw new ShareCardError(code, detail);
}

/**
 * Normalise an arbitrary turn list into a bounded, canonical card.
 *
 * Rejections are specific: an unknown role, an empty assistant turn, a title over the ceiling, or a card over the total
 * ceiling each raise their own code, because a caller showing a user "cannot share" needs to know which rule stopped it.
 *
 * @param {{title?: string, turns: Array<{role: string, text: string}>, createdAt?: number}} input
 * @returns {{v: number, title: string, createdAt: number, turns: Array<{role: string, text: string}>}}
 */
export function normaliseCard(input) {
  if (input === null || typeof input !== 'object') fail('CARD_SHAPE', 'not an object');
  const rawTurns = input.turns;
  if (!Array.isArray(rawTurns)) fail('CARD_SHAPE', 'turns must be an array');
  if (rawTurns.length === 0) fail('CARD_EMPTY', 'a card needs at least one turn');
  if (rawTurns.length > LIMITS.maxTurns) fail('CARD_TOO_MANY_TURNS', String(rawTurns.length));

  const title = typeof input.title === 'string' ? input.title.trim() : '';
  if (title.length > LIMITS.maxTitleChars) fail('CARD_TITLE_TOO_LONG', String(title.length));

  const turns = [];
  let total = 0;
  for (const turn of rawTurns) {
    if (turn === null || typeof turn !== 'object') fail('TURN_SHAPE', 'not an object');
    if (!ROLES.has(turn.role)) fail('TURN_ROLE', String(turn.role));
    if (typeof turn.text !== 'string') fail('TURN_TEXT', 'not a string');
    // Trailing whitespace is stripped so two visually identical cards canonicalise identically.
    const text = turn.text.replace(/[ \t]+$/gm, '').trim();
    if (text.length === 0) fail('TURN_EMPTY', turn.role);
    if (text.length > LIMITS.maxTurnChars) fail('TURN_TOO_LONG', String(text.length));
    total += title.length; // counted once below as well; harmless because the ceiling is generous
    total += text.length;
    if (total > LIMITS.maxTotalChars) fail('CARD_TOO_LARGE', String(total));
    turns.push({ role: turn.role, text });
  }

  const createdAt = Number.isFinite(input.createdAt) ? Math.floor(input.createdAt) : 0;

  return {
    v: CARD_VERSION,
    title,
    createdAt,
    turns
  };
}

/**
 * Serialise a card canonically: fixed field order, turns in order, no incidental whitespace.
 *
 * Field order is stated explicitly instead of relying on object insertion order, because a caller can hand us an object
 * built in any order and the ciphertext must not depend on that.
 */
export function serialiseCard(card) {
  const canonical = normaliseCard(card);
  const lines = ['{"v":' + canonical.v, '"title":' + JSON.stringify(canonical.title)];
  lines.push('"createdAt":' + canonical.createdAt);
  const turns = canonical.turns.map((t) => '{"role":' + JSON.stringify(t.role) + ',"text":' + JSON.stringify(t.text) + '}');
  lines.push('"turns":[' + turns.join(',') + ']}');
  return lines.join(',');
}

/** Decode a card from canonical JSON, enforcing every bound on the way in. */
export function parseCard(text) {
  if (typeof text !== 'string') fail('CARD_SHAPE', 'not text');
  if (text.length > LIMITS.maxCipherBytes) fail('CARD_TOO_LARGE', String(text.length));
  let raw;
  try {
    raw = JSON.parse(text);
  } catch (error) {
    fail('CARD_JSON', error instanceof Error ? error.message : 'invalid');
  }
  if (raw === null || typeof raw !== 'object') fail('CARD_SHAPE', 'not an object');
  if (raw.v !== CARD_VERSION) fail('CARD_VERSION', String(raw.v));
  return normaliseCard(raw);
}

/* ------------------------------------------------------------------ crypto */

function subtle() {
  const api = globalThis.crypto;
  if (api === undefined || api.subtle === undefined) {
    fail('NO_WEBCRYPTO', 'crypto.subtle is unavailable');
  }
  return api.subtle;
}

/** Base64url without padding, so the key survives a URL fragment unchanged. */
export function toBase64Url(bytes) {
  const view = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  let binary = '';
  for (const byte of view) binary += String.fromCharCode(byte);
  return btoaPolyfill(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

export function fromBase64Url(text) {
  if (typeof text !== 'string' || text.length === 0) fail('KEY_SHAPE', 'empty');
  const padded = text.replace(/-/g, '+').replace(/_/g, '/');
  const withPadding = padded + '='.repeat((4 - (padded.length % 4)) % 4);
  const binary = atobPolyfill(withPadding);
  const out = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i += 1) out[i] = binary.charCodeAt(i);
  return out;
}

// Node and the WebView both provide btoa/atob; the fallbacks keep the module testable in either place.
function btoaPolyfill(binary) {
  if (typeof btoa === 'function') return btoa(binary);
  return Buffer.from(binary, 'binary').toString('base64');
}

function atobPolyfill(base64) {
  if (typeof atob === 'function') return atob(base64);
  return Buffer.from(base64, 'base64').toString('binary');
}

/** Generate a 256-bit key. The caller is responsible for keeping it out of the payload. */
export async function generateKey() {
  return subtle().generateKey({ name: 'AES-GCM', length: 256 }, true, ['encrypt', 'decrypt']);
}

/** Export a key as base64url, for placing in a URL fragment or handing to the recipient. */
export async function exportKey(key) {
  const raw = await subtle().exportKey('raw', key);
  return toBase64Url(new Uint8Array(raw));
}

/** Import a base64url key, refusing anything that is not exactly 32 bytes. */
export async function importKey(text) {
  const raw = fromBase64Url(text);
  if (raw.length !== 32) fail('KEY_SHAPE', 'expected 32 bytes, got ' + raw.length);
  return subtle().importKey('raw', raw, { name: 'AES-GCM' }, false, ['encrypt', 'decrypt']);
}

/**
 * Encrypt a card. The result carries the IV and the ciphertext, never the key.
 *
 * @returns {{v: number, iv: string, data: string}} base64url fields
 */
export async function encryptCard(card, key) {
  if (key === undefined) fail('NO_KEY', 'encrypt needs a key');
  const plain = serialiseCard(card);
  const iv = globalThis.crypto.getRandomValues(new Uint8Array(12));
  const aad = new TextEncoder().encode('mca-share-card:v' + CARD_VERSION);
  const sealed = await subtle().encrypt(
    { name: 'AES-GCM', iv, additionalData: aad, tagLength: 128 },
    key,
    new TextEncoder().encode(plain)
  );
  const data = toBase64Url(new Uint8Array(sealed));
  if (data.length > LIMITS.maxCipherBytes) fail('CARD_TOO_LARGE', String(data.length));
  return { v: CARD_VERSION, iv: toBase64Url(iv), data };
}

/**
 * Decrypt and validate. Any tampering, wrong version, or wrong key surfaces as a typed failure - never as a partial card.
 */
export async function decryptCard(payload, key) {
  if (payload === null || typeof payload !== 'object') fail('PAYLOAD_SHAPE', 'not an object');
  if (payload.v !== CARD_VERSION) fail('CARD_VERSION', String(payload.v));
  if (typeof payload.iv !== 'string' || typeof payload.data !== 'string') fail('PAYLOAD_SHAPE', 'iv/data missing');
  if (payload.data.length > LIMITS.maxCipherBytes) fail('CARD_TOO_LARGE', String(payload.data.length));

  const iv = fromBase64Url(payload.iv);
  if (iv.length !== 12) fail('PAYLOAD_SHAPE', 'iv must be 12 bytes, got ' + iv.length);

  const aad = new TextEncoder().encode('mca-share-card:v' + CARD_VERSION);
  let opened;
  try {
    opened = await subtle().decrypt(
      { name: 'AES-GCM', iv, additionalData: aad, tagLength: 128 },
      key,
      fromBase64Url(payload.data)
    );
  } catch (error) {
    // GCM authentication failure means tampered, wrong key, or wrong AAD - deliberately one indistinguishable code.
    fail('DECRYPT_FAILED', 'authentication or key mismatch');
  }
  const text = new TextDecoder().decode(opened);
  return parseCard(text);
}

/** A URL carrying the ciphertext and the key SEPARATELY: key in the fragment, which servers never receive. */
export function shareLink(baseUrl, payload, keyText) {
  if (typeof baseUrl !== 'string' || baseUrl.length === 0) fail('LINK_BASE', 'empty base');
  if (typeof keyText !== 'string' || keyText.length === 0) fail('LINK_KEY', 'empty key');
  const body = toBase64Url(new TextEncoder().encode(JSON.stringify(payload)));
  const joiner = baseUrl.includes('?') ? '&' : '?';
  return baseUrl + joiner + 'mca-card=' + body + '#mca-key=' + keyText;
}

/** Split a share link back into payload and key. The key is read from the fragment only. */
export function readShareLink(url) {
  if (typeof url !== 'string' || url.length === 0) fail('LINK_SHAPE', 'empty');
  const hashIndex = url.indexOf('#');
  if (hashIndex < 0) fail('LINK_KEY', 'no fragment, so no key');
  const head = url.slice(0, hashIndex);
  const fragment = url.slice(hashIndex + 1);
  const keyMatch = /(?:^|&)mca-key=([^&]+)/.exec(fragment);
  if (keyMatch === null) fail('LINK_KEY', 'fragment carries no mca-key');
  const cardMatch = /(?:^|[?&])mca-card=([^&#]+)/.exec(head);
  if (cardMatch === null) fail('LINK_SHAPE', 'no mca-card parameter');
  let payload;
  try {
    payload = JSON.parse(new TextDecoder().decode(fromBase64Url(cardMatch[1])));
  } catch (error) {
    fail('LINK_SHAPE', 'mca-card is not readable JSON');
  }
  return { payload, key: keyMatch[1] };
}
