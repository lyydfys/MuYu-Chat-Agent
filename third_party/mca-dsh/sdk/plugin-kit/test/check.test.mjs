/**
 * Tests for the plugin-kit `check` CLI.
 *
 * The CLI adds only discovery, reporting and exit codes on top of `parseManifest`, so what needs proving is
 * exactly those three things - not the parser (which `packages/mca-dsh-slot/test/manifest.test.mjs` already
 * covers).
 *
 * Exit codes under test:
 *     0  ok                 - a well-formed manifest, and the `--all` skip path for a non-contributing package
 *     1  errors             - an explicit target with no `mcaDsh`
 *     2  degraded           - warnings only
 *     3  usage              - a path that does not exist
 *
 * Fixtures are written to a temp dir so the tests never depend on the real package tree staying a particular
 * shape, and they are cleaned up afterwards.
 */
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, rmSync, writeFileSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const here = dirname(fileURLToPath(import.meta.url));
const CLI = resolve(here, '../check.mjs');
const SDK_README = resolve(here, '../README.md');

/** Run the CLI, returning { code, out }. A non-zero exit is data, not a thrown failure. */
function run(...args) {
  try {
    const out = execFileSync(process.execPath, [CLI, ...args], { encoding: 'utf8' });
    return { code: 0, out };
  } catch (error) {
    return { code: error.status ?? -1, out: (error.stdout || '') + (error.stderr || '') };
  }
}

function makePackage(root, name, manifest) {
  const dir = join(root, name);
  mkdirSync(dir, { recursive: true });
  const pkg = { name, private: true };
  if (manifest !== undefined) pkg.mcaDsh = manifest;
  writeFileSync(join(dir, 'package.json'), JSON.stringify(pkg, null, 2));
  return dir;
}

/** A minimal v1 manifest that the parser should accept cleanly. */
const GOOD = {
  version: 1,
  actions: {
    'conversation.composer.bar': [{ id: 'usage', label: '用量' }],
  },
};

let work;

test.before(() => {
  work = mkdtempSync(join(tmpdir(), 'plugin-kit-check-'));
});

test.after(() => {
  if (work) rmSync(work, { recursive: true, force: true });
});

test('a well-formed manifest exits 0 and reports ok', () => {
  const dir = makePackage(work, 'good', GOOD);
  const r = run(dir);
  assert.equal(r.code, 0, 'expected exit 0, got ' + r.code + ': ' + r.out);
  assert.match(r.out, /: ok/);
  assert.match(r.out, /91 surfaces in the v1 vocabulary/);
});

test('an explicit target with no mcaDsh exits 1 and names the field', () => {
  const dir = makePackage(work, 'host-like', undefined);
  const r = run(dir);
  assert.equal(r.code, 1, 'expected exit 1, got ' + r.code + ': ' + r.out);
  assert.match(r.out, /invalid-manifest/);
  assert.match(r.out, /mcaDsh/);
});

test('--all skips a non-contributing package instead of failing it', () => {
  // Discovery mode must not report the host package as broken: it contributes no slot by design.
  const r = run('--all');
  assert.equal(r.code, 0, '--all over the real plugin area should exit 0, got ' + r.code + ': ' + r.out);
  assert.ok(
    /SKIP - no "mcaDsh" field/.test(r.out) || /result: ok/.test(r.out),
    'expected a SKIP line or an ok result, got: ' + r.out,
  );
});

test('warnings without errors exit 2 (degraded), not 0', () => {
  // `unknown-field` is documented as a warning (SDK README section 4): the field is ignored and the entry is
  // kept, so the manifest is usable but not clean. That is exactly the "exit 2, not 0" case.
  //
  // Note: `too-long` is documented as an **error** in the code table even though the README's illustrative
  // issue object shows `severity: "warning"`; the code table is authoritative here. Using `too-long` as a
  // warning fixture was my mistake, caught by this test failing.
  const dir = makePackage(work, 'warn', {
    version: 1,
    actions: {
      'conversation.composer.bar': [{ id: 'usage', label: '用量', notAV1Field: true }],
    },
  });
  const r = run(dir);
  assert.equal(r.code, 2, 'expected exit 2 for warnings only, got ' + r.code + ': ' + r.out);
  assert.match(r.out, /warning/);
});

test('an unsupported version exits 1', () => {
  const dir = makePackage(work, 'v2', { version: 2 });
  const r = run(dir);
  assert.equal(r.code, 1, 'expected exit 1, got ' + r.code + ': ' + r.out);
  assert.match(r.out, /unsupported-version/);
});

test('a missing path exits 3 as a usage problem, not a manifest failure', () => {
  const r = run(join(work, 'does-not-exist'));
  assert.equal(r.code, 3, 'expected exit 3, got ' + r.code + ': ' + r.out);
  assert.match(r.out, /no such file or directory/);
});

test('no arguments exits 3 with usage text', () => {
  const r = run();
  assert.equal(r.code, 3, 'expected exit 3, got ' + r.code + ': ' + r.out);
  assert.match(r.out, /usage:/);
});

test('the README documents the surface count the CLI reports', () => {
  // The CLI prints the vocabulary size, so the README must not drift from it - that is the same class of
  // staleness that made SURFACES omit 11 real slots.
  const readme = readFileSync(SDK_README, 'utf8');
  const declared = /以下 (\d+) 个键/.exec(readme);
  assert.ok(declared, 'README must state the surface count');
  const r = run('--all');
  const reported = /checked \d+ manifest\(s\); (\d+) surfaces/.exec(r.out);
  assert.ok(reported, 'CLI must report the surface count');
  assert.equal(declared[1], reported[1], 'README count and CLI count must agree');
});
