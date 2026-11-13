/**
 * Guard: both @mca client packages satisfy the measured enumeration contract AND import cleanly in Node.
 *
 * The device proved why this matters (§123): the cordis loader imported our package in Node, followed `main` into the
 * browser envelope, and threw `window is not defined` on line 1 - while `clientExportOf` returned undefined because
 * `exports["./client"]` was missing, so the package never joined the browser batch either.
 *
 * Both halves of that failure are asserted here, so neither can come back:
 *   1. `exports["./client"]` exists and points at a real file (membership)
 *   2. `main` does NOT point at the browser envelope (Node import safety)
 *   3. the host half contains no `window` / `document` / `__ModuleLoader__` reference
 *   4. the browser half DOES contain the loader envelope
 *   5. both files exist on disk
 */
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import test from 'node:test';

const here = dirname(fileURLToPath(import.meta.url));
const REPO = resolve(here, '../../../../..');

const PACKAGES = ['mca-dsh-client-composer', 'mca-dsh-client-slot'];

const dirOf = (p) => join(REPO, 'third_party', 'mca-dsh', 'packages', p);
const manifestOf = (p) => JSON.parse(readFileSync(join(dirOf(p), 'package.json'), 'utf8'));

for (const pkg of PACKAGES) {
  test(`${pkg}: exports["./client"] names a real file`, () => {
    const manifest = manifestOf(pkg);
    assert.ok(manifest.exports, 'exports must be declared; clientExportOf reads exports["./client"]');
    const client = manifest.exports['./client'];
    assert.ok(client !== undefined, 'exports["./client"] is what makes the package a browser-batch member');
    const rel = typeof client === 'string' ? client : client.default;
    assert.equal(typeof rel, 'string', 'exports["./client"] must be a string or {default}');
    assert.ok(existsSync(join(dirOf(pkg), rel)), 'the declared client entry must exist: ' + rel);
  });

  test(`${pkg}: main does NOT point at the browser envelope`, () => {
    const manifest = manifestOf(pkg);
    assert.ok(manifest.main, 'main is what the cordis loader imports in Node');
    assert.notEqual(manifest.main, manifest.exports['./client'],
      'main must not be the browser envelope, or Node import throws "window is not defined"');
    assert.ok(!/client\.js$/.test(manifest.main),
      'main must not be client.js (the window envelope): ' + manifest.main);
  });

  test(`${pkg}: the host half is Node-safe`, () => {
    const manifest = manifestOf(pkg);
    const hostPath = join(dirOf(pkg), manifest.main);
    assert.ok(existsSync(hostPath), 'host entry must exist: ' + manifest.main);
    const host = readFileSync(hostPath, 'utf8');
    for (const forbidden of ['window.', 'document.', '__ModuleLoader__']) {
      assert.equal(host.includes(forbidden), false,
        'host half must not reference ' + forbidden + ' - it is imported in Node');
    }
    assert.ok(/export (const|function) apply/.test(host) || /export (const|function) name/.test(host),
      'host half must be a valid ESM module with a name/apply export');
  });

  test(`${pkg}: the browser half is the loader envelope`, () => {
    const manifest = manifestOf(pkg);
    const clientPath = join(dirOf(pkg), manifest.exports['./client']);
    const client = readFileSync(clientPath, 'utf8');
    assert.ok(client.includes('window.__ModuleLoader__.load'),
      'the browser half must register through __ModuleLoader__, as all 85 official bundles do');
  });

  test(`${pkg}: the manifest declares dsh.client.platform web and a coherent inject list`, () => {
    const manifest = manifestOf(pkg);
    assert.ok(manifest.dsh && manifest.dsh.client, 'dsh.client must be declared');
    assert.equal(manifest.dsh.client.platform, 'web', 'resolveMeta rejects any other platform');
    const inject = manifest.dsh.client.inject;
    assert.ok(Array.isArray(inject), 'inject must be a string array');
    // The two packages read different things, so they declare different services (DSH_PARITY §132 / §136):
    //   composer  reads ctx.slots          -> MUST declare "slots", or the cordis proxy throws and the entry never activates
    //   slot      reads window.__MCA_SLOT__ -> needs no cordis service, and it is the one that activated first
    if (pkg === 'mca-dsh-client-composer') {
      assert.ok(inject.includes('slots'),
        'the composer reads ctx.slots, so it must declare that service');
    } else {
      assert.equal(inject.length, 0,
        'the slot package reads window.__MCA_SLOT__ and needs no cordis service');
    }
  });
}
