/**
 * Proves the slot bundle's share encryption interoperates with @mca/dsh-share-card.
 *
 * The browser half cannot import the Node package, so it re-implements AES-GCM sealing against WebCrypto. Two copies of a
 * protocol drift unless something compares them, and a share link that the reader cannot open is worse than no link: this
 * encrypts with the bundle's own functions, decrypts with the package's `decryptCard`, and reads the key back through
 * `readShareLink`.
 *
 * The functions are lifted from the shipped bundle by source, exactly as they run in the page - no reimplementation here.
 */
import { readFileSync } from "node:fs";
import { test } from "node:test";
import assert from "node:assert/strict";
import { webcrypto } from "node:crypto";

import {
  decryptCard,
  importKey,
  readShareLink,
  serialiseCard
} from "../../mca-dsh-share-card/src/card.mjs";

const BUNDLE = "E:/MAC/core/dsh-runtime/src/main/assets/dsh-seam/mca-client-slot/client.js";

// The page environment the bundle expects.
// Node exposes webcrypto as a getter-only global; the bundle only needs subtle.getRandomValues/encrypt.
if (!globalThis.crypto || !globalThis.crypto.subtle) Object.defineProperty(globalThis, 'crypto', { value: webcrypto, configurable: true });
globalThis.btoa = (value) => Buffer.from(value, "binary").toString("base64");
globalThis.location = { origin: "https://harness.invalid" };

function lifted() {
  const source = readFileSync(BUNDLE, "utf8");
  const names = ["toBase64Url", "encryptShareCard", "buildShareLink", "serialiseShareCard"];
  const parts = [];
  for (const name of names) {
    const plain = source.indexOf("function " + name + "(");
    assert.ok(plain >= 0, name + " not found in the bundle");
    // Keep the `async` keyword when the declaration has one: dropping it leaves `await` inside a non-async function.
    const isAsync = source.slice(Math.max(0, plain - 6), plain) === "async ";
    const start = isAsync ? plain - 6 : plain;
    // Walk braces so the lifted text is exactly the function.
    let depth = 0;
    let index = source.indexOf("{", start);
    const bodyStart = index;
    for (; index < source.length; index += 1) {
      if (source[index] === "{") depth += 1;
      else if (source[index] === "}") {
        depth -= 1;
        if (depth === 0) break;
      }
    }
    parts.push(source.slice(start, index + 1));
  }
  // One scope: the helpers call each other, so separate evals would leave the references undefined.
  return eval(parts.join("\n") + "\n[" + names.join(",") + "]");
}

test("the bundle seals a card that the package can decrypt", async () => {
  const [toBase64Url, encryptShareCard, buildShareLink, serialiseShareCard] = lifted();

  const card = serialiseShareCard({
    v: 1,
    title: "互操作测试",
    createdAt: 1794609000000,
    turns: [{ role: "user", text: "hello 分享" }]
  });

  const { link, payload } = await buildShareLink(card);

  assert.match(link, /\?mca-card=/, "the payload must ride in the query");
  assert.match(link, /#mca-key=/, "the key must ride in the fragment");
  assert.equal(payload.v, 1);
  assert.ok(payload.iv.length > 0 && payload.data.length > 0);

  // Round-trip through the package's own reader and decryptor.
  const parsed = readShareLink(link);
  const key = await importKey(parsed.key);
  const plain = await decryptCard(parsed.payload, key);
  // decryptCard returns the parsed card, so compare through the package serializer.
  assert.equal(serialiseCard(plain), card, "re-serialising the decrypted card must reproduce it byte for byte");
});

test("the sealed payload does not contain the plaintext", async () => {
  const [toBase64Url, encryptShareCard, buildShareLink, serialiseShareCard] = lifted();
  const secret = "SECRET-MARKER-42";
  const card = serialiseShareCard({
    v: 1,
    title: "t",
    createdAt: 1,
    turns: [{ role: "user", text: secret }]
  });

  const { link } = await buildShareLink(card);
  assert.equal(link.includes(secret), false, "the plaintext must not survive into the link");
});
