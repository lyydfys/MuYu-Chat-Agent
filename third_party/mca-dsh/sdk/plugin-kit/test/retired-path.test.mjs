/**
 * Contract: the retired reference-APK path must point at its successor, and the successor must be real.
 *
 * C-line asks for "旧路径下线" (retire the old path). The old path is `scripts/dsh/stage.ps1` extracting
 * `assets/payload.zip` from a third-party reference APK. That APK is no longer on disk, so the default branch is the
 * NORMAL case, not an error - and a failure message that only says "file not found" leaves the reader guessing.
 *
 * These tests pin three facts:
 *   1. stage.ps1's failure message names the successor script and a runnable command
 *   2. the successor script exists and advertises the `--check` mode that message invokes
 *   3. the successor refuses to write the packaged asset, so pointing at it cannot damage the shipped payload
 */
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const here = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(here, '../../../../..');
const STAGE = join(REPO, 'scripts', 'dsh', 'stage.ps1');
const BUILD = join(REPO, 'scripts', 'dsh', 'build-payload.py');

test('stage.ps1 exists and still supports -PayloadZip as the escape hatch', () => {
  assert.ok(existsSync(STAGE), 'stage.ps1 must exist - it is the verifier for an existing payload archive');
  const text = readFileSync(STAGE, 'utf8');
  assert.ok(text.includes('$PayloadZip'), 'the -PayloadZip path must survive; it is how a verified archive is staged');
});

test('the missing-APK failure names the successor script and a command', () => {
  const text = readFileSync(STAGE, 'utf8');
  // The message must be actionable, not merely diagnostic.
  assert.ok(/build-payload\.py/.test(text),
    'the failure must name scripts/dsh/build-payload.py as the successor');
  assert.ok(/--npm-root/.test(text),
    'the message must show the argument the successor actually requires');
});

test('the successor script exists and advertises the mode the message invokes', () => {
  assert.ok(existsSync(BUILD), 'build-payload.py must exist, or the guidance is a dead pointer');
  const text = readFileSync(BUILD, 'utf8');
  assert.ok(/--check/.test(text), 'the successor must offer the --check mode the message names');
  assert.ok(/--npm-root/.test(text), 'the successor must accept --npm-root as the message claims');
});

test('the successor refuses to overwrite the packaged payload asset', () => {
  // Pointing users at build-payload.py is only safe because it cannot write the shipped asset.
  const text = readFileSync(BUILD, 'utf8');
  assert.ok(/payload\.zip/.test(text), 'the successor must be aware of the packaged asset path');
  assert.ok(/refuse/.test(text) || /never writes/.test(text),
    'the successor must state that it refuses to write the packaged asset');
});

test('the old path is described as retired rather than merely broken', () => {
  const text = readFileSync(STAGE, 'utf8');
  assert.ok(/retired/.test(text),
    'the message must say the reference-APK path is retired, so a reader knows it is not coming back');
});
