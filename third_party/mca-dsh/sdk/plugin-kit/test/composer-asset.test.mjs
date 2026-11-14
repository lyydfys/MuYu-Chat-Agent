/**
 * Guard: the shipped composer asset must stay byte-identical to the package bundle.
 *
 * The installer reads `dsh-seam/mca-composer/client.js` from the APK assets, so a rebuild of the package without copying
 * the new bundle into assets would ship the OLD code while every package-level test still passes. That is a silent
 * divergence between what is tested and what is deployed - exactly the class of mistake this session has hit before.
 *
 * Also asserts the install path constants line up with the overlay insert row, because the loader resolves the row's
 * `name:` from `profiles/web/node_modules/<name>`.
 */
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const here = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(here, '../../../../..');
const PKG = join(REPO, 'third_party', 'mca-dsh', 'packages', 'mca-dsh-client-composer');
const ASSETS = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'assets', 'dsh-seam', 'mca-composer');
const INSTALLER = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'java', 'com', 'muyuchat', 'core', 'dsh',
  'runtime', 'process', 'DshClientComposerInstaller.kt');
const COMPOSER = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'java', 'com', 'muyuchat', 'core', 'dsh',
  'runtime', 'config', 'DshOverlayComposer.kt');
const ASSEMBLY = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'java', 'com', 'muyuchat', 'core', 'dsh',
  'runtime', 'service', 'DshAndroidRuntimeAssembly.kt');

const sha = (p) => createHash('sha256').update(readFileSync(p)).digest('hex');
const HAVE = existsSync(join(PKG, 'lib', 'client.js')) && existsSync(join(ASSETS, 'client.js'));

test('the shipped bundle asset equals the package bundle', { skip: !HAVE }, () => {
  assert.equal(sha(join(ASSETS, 'client.js')), sha(join(PKG, 'lib', 'client.js')),
    'assets/dsh-seam/mca-composer/client.js drifted from the package bundle - rebuild and recopy');
});

test('the shipped manifest asset equals the package manifest', { skip: !HAVE }, () => {
  assert.equal(sha(join(ASSETS, 'package.json')), sha(join(PKG, 'package.json')),
    'assets/dsh-seam/mca-composer/package.json drifted from the package manifest');
});

test('the installer path matches the module specifier the overlay row names', { skip: !HAVE }, () => {
  const kt = readFileSync(INSTALLER, 'utf8');
  // The loader resolves the overlay row's name from profiles/web/node_modules/<name>.
  assert.ok(kt.includes('profiles/web/node_modules/@mca/dsh-client-composer'),
    'the install directory must be the resolvable package path');
  assert.ok(kt.includes('const val MODULE_SPECIFIER = "@mca/dsh-client-composer"'),
    'the module specifier must be the bare package name');
  assert.ok(kt.includes('const val BLOCK_ID = "mca-composer"'),
    'the overlay row id must be present');
});

test('the overlay does NOT mount the composer row', { skip: !HAVE }, () => {
  const kt = readFileSync(COMPOSER, 'utf8');
  // The official composer already offers busy-send behaviour as a setting, so mounting our own control would put a second, non-official
  // row into the composer. The installer and its constants stay; only the mount is gone.
  assert.ok(!kt.includes('DshClientComposerInstaller.BLOCK_ID'),
    'no row may name the composer block id');
  assert.ok(!kt.includes('DshClientComposerInstaller.MODULE_SPECIFIER'),
    'no row may name the composer package');
  assert.ok(kt.includes('No row is emitted for @mca/dsh-client-composer'),
    'the overlay must record why nothing mounts it');
});

test('the asset names declared by the assembly are the files that exist', { skip: !HAVE }, () => {
  // The ASSET paths are declared in DshAndroidRuntimeAssembly; the installer declares the lib FILENAMES. Checking the
  // wrong file was the bug in the first version of this assertion.
  const kt = readFileSync(ASSEMBLY, 'utf8');
  for (const rel of ['dsh-seam/mca-composer/client.js', 'dsh-seam/mca-composer/host.mjs',
                     'dsh-seam/mca-composer/package.json']) {
    assert.ok(kt.includes(rel), 'assembly must declare asset ' + rel);
    const abs = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'assets', rel);
    assert.ok(existsSync(abs), 'declared asset must exist on disk: ' + rel);
  }
});

test('the installer writes all three files the manifest needs', { skip: !HAVE }, () => {
  // main -> lib/host.mjs, exports["./client"] -> lib/client.js, plus package.json. Missing host.mjs means a Node import
  // of the package cannot resolve at all.
  const kt = readFileSync(INSTALLER, 'utf8');
  assert.ok(kt.includes('const val HOST_NAME'), 'installer must name the host half');
  assert.ok(/writeAtomically\(File\(libDir, HOST_NAME\)/.test(kt),
    'installer must WRITE the host half, not merely name it');
  const hostAsset = join(REPO, 'core', 'dsh-runtime', 'src', 'main', 'assets',
    'dsh-seam', 'mca-composer', 'host.mjs');
  assert.ok(existsSync(hostAsset), 'the host asset must exist');
});

test('the manifest declares the client entry the loader needs', { skip: !HAVE }, () => {
  const manifest = JSON.parse(readFileSync(join(ASSETS, 'package.json'), 'utf8'));
  assert.equal(manifest.name, '@mca/dsh-client-composer');
  assert.ok(manifest.dsh && manifest.dsh.client, 'the manifest must declare dsh.client');
  assert.equal(manifest.dsh.client.platform, 'web');
  // MEASURED (DSH_PARITY 128): official dsh.client.inject values are PACKAGE NAMES. ZERO packages inject "slots" and
  // nothing provides a slots service, so injecting it makes the entry wait forever and never activate.
  assert.ok(Array.isArray(manifest.dsh.client.inject));
  assert.ok(manifest.dsh.client.inject.includes('slots'),
    'measured: "slots" IS a cordis service; official bundles declare inject: ["slots"] (DSH_PARITY 136)');
  // The batch ordering list names a SERVICE ("slots"), not a package. The earlier assertion demanding a package name
  // encoded the §128 misreading; the service authorisation itself is the module's `inject` export (§136).
  assert.ok(manifest.dsh.client.inject.includes('slots'),
    'the composer declares the slots service it reads');
});
