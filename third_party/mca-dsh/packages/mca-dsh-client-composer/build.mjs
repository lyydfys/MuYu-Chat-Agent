/**
 * Build `@mca/dsh-client-composer`.
 *
 * TWO MEASURED CONSTRAINTS DRIVE THIS SCRIPT:
 *
 * 1. OUTPUT SHAPE. The loader requires `window.__ModuleLoader__.load({id, factory: (require) => module.exports})`,
 *    measured from all 85 official bundles.
 *
 * 2. NO `require` AT MODULE SCOPE. Comparing the emitted bundles showed the slot package (which activates) calls
 *    `require("react/jsx-runtime")` inside a component function, while this package bound it at module top level and
 *    failed to activate. A module-scope require runs at materialize time, before `apply()`; deferring it to render time
 *    keeps a renderer problem from becoming an activation problem.
 *
 *    Because the deferred call still needs the factory's `require`, the wrapper below PUBLISHES it on the module scope
 *    as `__mcaRequire` - a name that cannot collide with the CJS `require` esbuild assumes - so the plugin can resolve
 *    react lazily without importing it at module scope.
 *
 * Usage:
 *     node build.mjs            bundle + verify
 *     node build.mjs --check    verify an existing lib/client.js, write nothing
 */
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const PKG = JSON.parse(readFileSync(join(HERE, 'package.json'), 'utf8'));
const LIB = join(HERE, 'lib');
const OUT = join(LIB, 'client.js');
const ENTRY = join(HERE, 'src', 'plugin.mjs');

const EXTERNALS = ['react', 'react/jsx-runtime', 'react-dom', 'react-dom/client'];
const CHECK_ONLY = process.argv.includes('--check');

function esbuildBin() {
  if (process.env.MCA_ESBUILD) return process.env.MCA_ESBUILD;
  const roots = [
    resolve(HERE, '..', '..', '..', '..', 'build', 'esbuild-tool', 'node_modules'),
    resolve(HERE, '..', '..', '..', 'node_modules'),
  ];
  const platformPkg = '@esbuild/' + (process.platform === 'win32' ? 'win32-x64' : 'linux-x64');
  const exeName = process.platform === 'win32' ? 'esbuild.exe' : 'esbuild';
  for (const root of roots) {
    const direct = join(root, platformPkg, exeName);
    if (existsSync(direct)) return direct;
    const shim = join(root, '.bin', process.platform === 'win32' ? 'esbuild.cmd' : 'esbuild');
    if (existsSync(shim) && process.platform !== 'win32') return shim;
  }
  return join(roots[0], platformPkg, exeName);
}

function checkBundle(text, expectId) {
  const problems = [];
  if (!/window\.__ModuleLoader__\.load\(/.test(text)) {
    problems.push('bundle does not call window.__ModuleLoader__.load');
  }
  if (!text.includes('"' + expectId + '"') && !text.includes("'" + expectId + "'")) {
    problems.push('bundle does not register id "' + expectId + '"');
  }
  if (!/factory\s*[:=]\s*(function|\(|=>)/.test(text)) {
    problems.push('bundle has no factory');
  }
  for (const m of text.matchAll(/require\(\s*["']([^"']+)["']\s*\)/g)) {
    const spec = m[1];
    if (!EXTERNALS.includes(spec) && !spec.startsWith('.')) {
      problems.push('unresolvable require("' + spec + '")');
    }
  }
  return problems;
}

if (CHECK_ONLY) {
  if (!existsSync(OUT)) {
    console.error('FAIL: lib/client.js does not exist; run without --check first');
    process.exit(1);
  }
  const text = readFileSync(OUT, 'utf8');
  const problems = checkBundle(text, PKG.name);
  if (problems.length > 0) {
    console.error('FAIL: lib/client.js');
    for (const p of problems) console.error('  - ' + p);
    process.exit(1);
  }
  console.log('CHECK OK: ' + PKG.name + '  ' + text.length + ' B  sha256 '
    + createHash('sha256').update(text).digest('hex').slice(0, 16));
  process.exit(0);
}

const bin = esbuildBin();
if (!existsSync(bin)) {
  console.error('FAIL: esbuild not found at ' + bin);
  console.error('  set MCA_ESBUILD to the esbuild binary');
  process.exit(1);
}

mkdirSync(LIB, { recursive: true });

const args = [
  ENTRY, '--bundle', '--format=cjs', '--platform=browser', '--target=es2020',
  '--outfile=' + OUT, '--log-level=warning',
];
for (const ext of EXTERNALS) args.push('--external:' + ext);
execFileSync(bin, args, { stdio: 'inherit' });

const cjs = readFileSync(OUT, 'utf8');
const wrapped = [
  'window.__ModuleLoader__.load({',
  '  id: ' + JSON.stringify(PKG.name) + ',',
  '  factory: function (require) {',
  '    var module = { exports: {} };',
  '    var exports = module.exports;',
  // Publish the factory's require for lazy resolution. Not named `require` so the CJS body's own identifier is
  // untouched; not read at module scope, only when a component actually renders.
  '    var __mcaRequire = require;',
  '    ' + cjs.replace(/\n/g, '\n    '),
  '    return module.exports;',
  '  },',
  '});',
  '',
].join('\n');

writeFileSync(OUT, wrapped, 'utf8');

const problems = checkBundle(wrapped, PKG.name);
if (problems.length > 0) {
  console.error('FAIL: generated bundle');
  for (const p of problems) console.error('  - ' + p);
  process.exit(1);
}
console.log('BUILD OK: ' + PKG.name + '  ' + wrapped.length + ' B  sha256 '
  + createHash('sha256').update(wrapped).digest('hex'));
