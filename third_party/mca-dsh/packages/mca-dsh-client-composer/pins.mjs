/**
 * Generate/verify the hash lock for @mca/dsh-client-composer.
 *
 * Schema is the CANONICAL one already used by the other MCA packages (`mca-dsh-package-pins/1`), because a repo-wide
 * guard (`mca-dsh-slot/test/pins.test.mjs`) validates every package's pins.json against it. An earlier draft invented its
 * own shape; the guard rejected it, which is exactly what that guard is for.
 *
 * Shape:
 *   { "schema": "mca-dsh-package-pins/1",
 *     "package": "@mca/dsh-client-composer",
 *     "coreFiles": [ { "path", "sha256", "size" }, ... ],
 *     "bundle": [...] }
 *
 * Usage: node pins.mjs [--check]
 */
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const PINS = join(HERE, 'pins.json');
const PKG = JSON.parse(readFileSync(join(HERE, 'package.json'), 'utf8'));

const SCHEMA = 'mca-dsh-package-pins/1';

// Only what actually ships and what defines behaviour. Source files are included so a source edit without a rebuild
// also fails the check.
const CORE = [
  'package.json',
  'build.mjs',
  'src/logic.mjs',
  'src/plugin.mjs',
  'lib/client.js',
];

const CHECK = process.argv.includes('--check');

function entry(rel) {
  const abs = join(HERE, rel);
  const buf = readFileSync(abs);
  return { path: rel, sha256: createHash('sha256').update(buf).digest('hex'), size: buf.length };
}

const missing = CORE.filter((rel) => !existsSync(join(HERE, rel)));
if (missing.length > 0) {
  console.error('FAIL: missing core file(s): ' + missing.join(', '));
  process.exit(1);
}

const coreFiles = CORE.map(entry);

if (CHECK) {
  if (!existsSync(PINS)) {
    console.error('FAIL: pins.json missing; run without --check first');
    process.exit(1);
  }
  const current = JSON.parse(readFileSync(PINS, 'utf8'));
  const problems = [];
  if (current.schema !== SCHEMA) problems.push('schema is ' + current.schema + ', expected ' + SCHEMA);
  if (current.package !== PKG.name) problems.push('package is ' + current.package + ', expected ' + PKG.name);
  const pinned = Array.isArray(current.coreFiles) ? current.coreFiles : [];
  for (const want of coreFiles) {
    const have = pinned.find((p) => p.path === want.path);
    if (!have) problems.push('not pinned: ' + want.path);
    else if (have.sha256 !== want.sha256) problems.push('hash drift: ' + want.path);
    else if (have.size !== want.size) problems.push('size drift: ' + want.path);
  }
  for (const rel of pinned.map((p) => p.path)) {
    if (!CORE.includes(rel)) problems.push('pinned file no longer part of the package: ' + rel);
  }
  if (problems.length > 0) {
    console.error('FAIL: pins for ' + PKG.name);
    for (const p of problems) console.error('  - ' + p);
    process.exit(1);
  }
  console.log('PINS OK: ' + PKG.name + '  ' + coreFiles.length + ' files  lib/client.js '
    + coreFiles.find((f) => f.path === 'lib/client.js').sha256.slice(0, 16));
  process.exit(0);
}

const doc = { schema: SCHEMA, package: PKG.name, coreFiles, bundle: ['lib/client.js'] };
writeFileSync(PINS, JSON.stringify(doc, null, 2) + '\n', 'utf8');
console.log('PINS WRITTEN: ' + PKG.name + '  ' + coreFiles.length + ' files  lib/client.js '
  + coreFiles.find((f) => f.path === 'lib/client.js').sha256.slice(0, 16));
