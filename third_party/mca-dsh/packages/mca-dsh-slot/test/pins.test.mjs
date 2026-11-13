/**
 * Guard: every plugin package's `pins.json` must match its current bytes.
 *
 * The lock exists so a rebuild cannot silently pick up an edited source file. That only works if something
 * actually checks it - otherwise the lock is documentation that drifts quietly.
 *
 * This test runs the same comparison `pins.py` performs, inside the normal test suite, so a source edit that
 * forgets to re-lock fails here rather than at packaging time.
 *
 * It also verifies the recorded package name matches `package.json`, because the lock previously claimed
 * `@mca/dsh-client-slot` while the package is `@mca/dsh-slot` - a divergence no consumer would notice until it
 * keyed off the wrong name.
 */
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const here = dirname(fileURLToPath(import.meta.url));
// test -> mca-dsh-slot, test -> mca-dsh-slot -> packages, test -> ... -> mca-dsh (which holds packages/).
// Verified by computing, not guessed: three levels up is `third_party/mca-dsh`.
const PACKAGES = resolve(here, '../../../packages');

/** Every package directory that ships a pins.json. */
function pinnedPackages() {
  const found = [];
  for (const name of readdirSync(PACKAGES)) {
    const dir = join(PACKAGES, name);
    try {
      if (!readFileSync(join(dir, 'pins.json')) && false) continue;
    } catch {
      continue;
    }
    let lock;
    try {
      lock = JSON.parse(readFileSync(join(dir, 'pins.json'), 'utf8'));
    } catch {
      continue;
    }
    found.push({ name, dir, lock });
  }
  return found;
}

const sha256 = (bytes) => createHash('sha256').update(bytes).digest('hex');

test('at least one package ships a hash lock', () => {
  const pinned = pinnedPackages();
  assert.ok(pinned.length >= 1, 'expected at least one pinned package, found ' + pinned.length);
});

test('the lock schema is the documented one', () => {
  for (const { name, lock } of pinnedPackages()) {
    assert.equal(lock.schema, 'mca-dsh-package-pins/1', name + ': unexpected schema ' + lock.schema);
  }
});

test('the recorded package name matches package.json', () => {
  // This is the divergence this test was added to catch: the lock said `@mca/dsh-client-slot` while the
  // package is `@mca/dsh-slot`.
  for (const { name, dir, lock } of pinnedPackages()) {
    const manifest = JSON.parse(readFileSync(join(dir, 'package.json'), 'utf8'));
    assert.equal(
      lock.package,
      manifest.name,
      name + ': pins.json records "' + lock.package + '" but package.json declares "' + manifest.name + '"',
    );
  }
});

test('every pinned file exists and its bytes match the recorded hash and size', () => {
  for (const { name, dir, lock } of pinnedPackages()) {
    assert.ok(Array.isArray(lock.coreFiles) && lock.coreFiles.length > 0, name + ': coreFiles must be non-empty');
    for (const entry of lock.coreFiles) {
      const path = join(dir, entry.path);
      assert.ok(existsSync(path), name + ': pinned file is missing: ' + entry.path);

      const bytes = readFileSync(path);
      assert.equal(bytes.length, entry.size, name + ': ' + entry.path + ' size is ' + bytes.length +
        ', lock says ' + entry.size);
      assert.equal(sha256(bytes), entry.sha256, name + ': ' + entry.path + ' bytes changed since it was pinned - ' +
        're-run pins.py after an intentional edit');
    }
  }
});

test('the lock does not pin its own output, which would be circular', () => {
  for (const { name, lock } of pinnedPackages()) {
    const pinnedPaths = lock.coreFiles.map((entry) => entry.path);
    assert.ok(!pinnedPaths.includes('pins.json'), name + ': pins.json cannot pin itself');
  }
});

test('a package that pins external assets resolves them from the repo root', () => {
  // `mca-dsh-client-mobile` describes two assets that live under core/dsh-runtime, not inside the package.
  // Their `path` is repo-relative to `core/dsh-runtime/src/main/assets`, so they must be resolved from there
  // rather than from the package directory - otherwise the lock silently covers nothing.
  const REPO = resolve(here, '../../../../..');
  const ASSETS = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'assets');

  for (const { name, lock } of pinnedPackages()) {
    if (!lock.assets) continue;
    assert.ok(Array.isArray(lock.assets) && lock.assets.length > 0, name + ': assets must be non-empty when present');

    for (const entry of lock.assets) {
      const path = join(ASSETS, entry.path);
      assert.ok(existsSync(path), name + ': pinned asset is missing: ' + entry.path);
      const bytes = readFileSync(path);
      assert.equal(bytes.length, entry.size, name + ': asset ' + entry.path + ' size is ' + bytes.length +
        ', lock says ' + entry.size);
      assert.equal(sha256(bytes), entry.sha256, name + ': asset ' + entry.path + ' bytes changed since it was ' +
        'pinned - re-run that package\'s pins.py after an intentional edit');
    }
  }
});
