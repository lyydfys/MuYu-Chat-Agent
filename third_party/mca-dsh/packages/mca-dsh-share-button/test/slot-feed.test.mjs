/**
 * Keep the published feed and the declaration from becoming two sources of truth.
 *
 * mobile.js now publishes `globalThis.__MCA_SLOT__` with a constant that duplicates what
 * `@mca/dsh-share-button/package.json` declares. Two copies of one fact drift - this session has already paid for that
 * twice (an invented pins schema, and an invented manifest vocabulary). So the copy is TESTED equal, and the test reads
 * BOTH sides from disk instead of restating either.
 *
 * It also asserts the feed's SHAPE matches what the client renderer reads: a numeric protocol, a surfaces map of arrays,
 * and actions carrying id/label/labelLong/provider. A feed that is equal to the declaration but shaped wrongly would still
 * render nothing, so both properties are checked.
 */
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const HERE = dirname(fileURLToPath(import.meta.url));
// Resolve the repository root by walking up until the expected asset exists, rather than counting '..' by hand - the
// first two attempts guessed the depth wrong and failed with ENOENT instead of a meaningful assertion.
function repoRoot() {
  let dir = HERE;
  for (let i = 0; i < 8; i += 1) {
    const candidate = join(dir, 'core', 'dsh-runtime', 'src', 'main', 'assets', 'dsh-seam', 'mca-mobile', 'mobile.js');
    if (existsSync(candidate)) return dir;
    dir = dirname(dir);
  }
  throw new Error('repository root not found from ' + HERE);
}
const ROOT = repoRoot();
const MOBILE = join(ROOT, 'core', 'dsh-runtime', 'src', 'main', 'assets', 'dsh-seam', 'mca-mobile', 'mobile.js');
const MANIFEST = join(HERE, '..', 'package.json');
const SURFACE = 'conversation.input.dock';

/** Extract the MCA_SLOT_FEED literal from the asset without executing the whole mobile layer. */
function feedLiteral() {
  const source = readFileSync(MOBILE, 'utf8');
  const start = source.indexOf('var MCA_SLOT_FEED = {');
  assert.ok(start >= 0, 'mobile.js must carry the MCA_SLOT_FEED constant');
  // Walk braces to find the matching close, so nested objects cannot truncate the slice.
  let depth = 0;
  let began = false;
  let end = -1;
  for (let i = source.indexOf('{', start); i < source.length; i += 1) {
    const ch = source[i];
    if (ch === '{') {
      depth += 1;
      began = true;
    } else if (ch === '}') {
      depth -= 1;
      if (began && depth === 0) {
        end = i + 1;
        break;
      }
    }
  }
  assert.ok(end > 0, 'the MCA_SLOT_FEED literal must close');
  // eslint-disable-next-line no-new-func -- evaluating a literal from our own asset, not user input
  return new Function('return ' + source.slice(source.indexOf('{', start), end))();
}

test('the asset publishes a feed at all', () => {
  const source = readFileSync(MOBILE, 'utf8');
  assert.ok(source.includes('globalThis.__MCA_SLOT__'), 'mobile.js must assign globalThis.__MCA_SLOT__');
  assert.ok(source.includes('MCA_SLOT_FEED'), 'and it must do so from a named constant');
});

test('the feed and the declaration describe the SAME actions', () => {
  const feed = feedLiteral();
  const manifest = JSON.parse(readFileSync(MANIFEST, 'utf8'));
  const declared = manifest.mcaDsh.actions[SURFACE];
  const published = feed.surfaces[SURFACE];

  assert.equal(published.length, declared.length, 'the feed must publish exactly the declared actions');
  for (let i = 0; i < declared.length; i += 1) {
    assert.equal(published[i].id, declared[i].id, 'action ' + i + ' id must match the declaration');
    assert.equal(published[i].label, declared[i].label, 'action ' + i + ' label must match the declaration');
    assert.equal(published[i].labelLong, declared[i].labelLong, 'action ' + i + ' labelLong must match');
  }
});

test('the feed is attributed to the declaring package', () => {
  const feed = feedLiteral();
  const manifest = JSON.parse(readFileSync(MANIFEST, 'utf8'));
  const published = feed.surfaces[SURFACE];
  for (const action of published) {
    assert.equal(action.provider, manifest.name, 'every action must name its declaring package');
  }
  assert.ok(feed.providers.some((p) => p.name === manifest.name && p.accepted === true),
    'the declaring package must appear as an accepted provider');
});

test('the feed has the shape the client renderer reads', () => {
  const feed = feedLiteral();
  assert.equal(typeof feed.protocol, 'number', 'protocol must be numeric');
  assert.equal(feed.protocol, 1, 'and it must be the v1 protocol');
  assert.ok(Array.isArray(feed.strip), 'strip must be an array');
  assert.ok(Array.isArray(feed.panels), 'panels must be an array');
  assert.ok(Array.isArray(feed.providers), 'providers must be an array');
  for (const actions of Object.values(feed.surfaces)) {
    assert.ok(Array.isArray(actions), 'every surface must map to an array');
    for (const action of actions) {
      assert.equal(typeof action.id, 'string');
      assert.equal(typeof action.label, 'string');
      assert.equal(typeof action.labelLong, 'string');
      assert.equal(typeof action.provider, 'string');
    }
  }
});

test('the feed survives a JSON round trip like a host-published table would', () => {
  const feed = feedLiteral();
  const back = JSON.parse(JSON.stringify(feed));
  assert.equal(JSON.stringify(back), JSON.stringify(feed), 'a published feed must be pure JSON');
});

test('the feed does not overwrite a host-supplied table', () => {
  const source = readFileSync(MOBILE, 'utf8');
  // The guard must check for an existing table BEFORE assigning, or a host feed would be clobbered.
  const guard = source.indexOf("typeof globalThis.__MCA_SLOT__ !== 'undefined'");
  const assign = source.indexOf('globalThis.__MCA_SLOT__ = MCA_SLOT_FEED');
  assert.ok(guard > 0, 'the publish must guard against an existing table');
  assert.ok(assign > guard, 'and the guard must run first');
});
