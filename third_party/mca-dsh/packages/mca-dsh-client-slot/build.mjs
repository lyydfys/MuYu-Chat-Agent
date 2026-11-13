/**
 * Build the `@mca/dsh-client-slot` client bundle.
 *
 * TWO PATHS, one output contract:
 *
 *   --esbuild   real bundler. Use it whenever the source is TSX, ESM, or multi-file - which is the intended
 *               direction once components get real. External names are pulled from the measured host table, so
 *               `react` resolves from `staticModules` instead of being duplicated into the bundle.
 *   (default)   the built-in emitter. Reads the CJS source and wraps it. Suitable because the source is already
 *               CJS with `require` calls and the target IS that shape inside the loader envelope.
 *
 * Both paths end in `checkBundle`, so a bundle that violates the wrapper or performs an unresolvable `require`
 * fails the build instead of failing in a browser.
 *
 * The output shape is fixed by the loader, measured from all 85 official bundles:
 *
 *     window.__ModuleLoader__.load({
 *         id: "<package name>",
 *         factory: (require) => { var module = ...; ...; return module.exports; }
 *     });
 *
 * Anything else is rejected at run time with
 *     "client-modules: bundle {url} loaded without registering \"{id}\" via __ModuleLoader__.load"
 *
 * Usage:
 *     node build.mjs                 # built-in emitter, then verify
 *     node build.mjs --esbuild       # bundle with esbuild, then verify
 *     node build.mjs --check         # verify an existing lib/client.js, write nothing
 *
 * `--esbuild` needs the binary on PATH or at $MCA_ESBUILD (default: ../../../../build/esbuild-tool/node_modules/
 * esbuild). When it cannot be found the flag fails loudly rather than silently falling back: a build that quietly
 * used a different toolchain than requested is worse than a build that refused.
 */
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const SOURCE = join(HERE, 'src', 'plugin.cjs');
const OUTPUT = join(HERE, 'lib', 'client.js');
const MANIFEST = join(HERE, 'package.json');

/**
 * Names the host's `staticModules` table provides. Measured from the frontend bundle:
 *
 *     function YZ(){ return { react: fk, "react/jsx-runtime": gk, "react-dom": xk, "react-dom/client": Ck,
 *         "@deepseek-ai/cordis": Rb, zod: JS, "@tanstack/react-virtual": rI,
 *         "@deepseek-ai/dsh-client-store": SI, "@deepseek-ai/dsh-client-ui-slots": MI,
 *         "@deepseek-ai/dsh-client-ui-primitives": FU, "@deepseek-ai/dsh-client-ui-dockkit": WZ } }
 *
 * A `require` outside this list resolves to nothing and throws, so it is treated as a build failure rather than
 * discovered in a browser.
 */
export const STATIC_MODULES = Object.freeze([
  'react',
  'react/jsx-runtime',
  'react-dom',
  'react-dom/client',
  '@deepseek-ai/cordis',
  'zod',
  '@tanstack/react-virtual',
  '@deepseek-ai/dsh-client-store',
  '@deepseek-ai/dsh-client-ui-slots',
  '@deepseek-ai/dsh-client-ui-primitives',
  '@deepseek-ai/dsh-client-ui-dockkit',
]);

const STATIC_SET = new Set(STATIC_MODULES);

/** Every `require("literal")` specifier in a body of code. */
export function requiredSpecifiers(code) {
  const out = new Set();
  const re = /require\(\s*["']([^"']+)["']\s*\)/g;
  let m;
  while ((m = re.exec(code)) !== null) out.add(m[1]);
  return out;
}

/** Specifiers that are not provided by the host table. Empty means the bundle is safe to load. */
export function unknownSpecifiers(code) {
  return [...requiredSpecifiers(code)].filter((spec) => !STATIC_SET.has(spec)).sort();
}

function packageMeta() {
  const manifest = JSON.parse(readFileSync(MANIFEST, 'utf8'));
  return { name: manifest.name, version: manifest.version, client: manifest.dsh?.client };
}

/** Wrap a CJS body in the loader's factory envelope. */
export function wrap(name, body) {
  const indented = body
    .split('\n')
    .map((line) => (line.length > 0 ? '\t\t' + line : line))
    .join('\n');
  return [
    'window.__ModuleLoader__.load({',
    '\tid: ' + JSON.stringify(name) + ',',
    '\tfactory: (require) => {',
    '\t\tvar module = { exports: {} };',
    '\t\tvar exports = module.exports;',
    '\t\tObject.defineProperty(exports, Symbol.toStringTag, { value: "Module" });',
    indented,
    '\t\treturn module.exports;',
    '\t}',
    '});',
    '',
  ].join('\n');
}

/**
 * Locate the esbuild binary.
 *
 * On Windows the npm `bin/esbuild` file is a JS launcher with no extension, and `execFileSync` cannot spawn it
 * (ENOENT, because Windows resolves executables by extension). The real program is the platform-specific
 * `@esbuild/<platform>-<arch>/esbuild.exe`. So the probe order is:
 *
 *   1. $MCA_ESBUILD                     explicit override
 *   2. the platform binary inside the scratch install   <- this is the one that actually runs on Windows
 *   3. the npm .cmd shim inside the scratch install
 *   4. `esbuild` on PATH
 *
 * Returning null lets the caller refuse rather than silently falling back to the other toolchain.
 */
export function findEsbuild() {
  const override = process.env.MCA_ESBUILD;
  if (override !== undefined && override.length > 0) {
    return existsSync(override) ? override : null;
  }

  // HERE is third_party/mca-dsh/packages/mca-dsh-client-slot -> repo root is four levels up.
  const scratch = resolve(HERE, '../../../../build/esbuild-tool/node_modules');
  const platformCandidates = [
    join(scratch, '@esbuild', 'win32-x64', 'esbuild.exe'),
    join(scratch, 'esbuild', 'bin', 'esbuild.exe'),
    join(scratch, '.bin', 'esbuild.cmd'),
    join(scratch, '.bin', 'esbuild'),
  ];
  for (const candidate of platformCandidates) {
    if (existsSync(candidate)) return candidate;
  }

  try {
    execFileSync('esbuild', ['--version'], { stdio: 'pipe', shell: true });
    return 'esbuild';
  } catch {
    return null;
  }
}

function checkBundle(path) {
  if (!existsSync(path)) {
    console.error('build: no bundle at ' + path + '; run without --check first');
    return 1;
  }
  const code = readFileSync(path, 'utf8');
  const problems = [];
  const meta = packageMeta();

  if (!code.trimStart().startsWith('window.__ModuleLoader__.load({')) {
    problems.push('bundle does not start with the loader wrapper the official packages use');
  }
  if (!code.includes('id: ' + JSON.stringify(meta.name))) {
    problems.push('wrapper id is not the package name ' + meta.name);
  }
  if (!code.includes('factory: (require) => {')) {
    problems.push('wrapper has no `factory: (require) =>` arm');
  }
  if (!code.trimEnd().endsWith('});')) {
    problems.push('wrapper is not closed with `});`');
  }
  const unknown = unknownSpecifiers(code);
  for (const spec of unknown) {
    problems.push('require("' + spec + '") is not in the host staticModules table, so it would throw at load');
  }

  if (problems.length > 0) {
    console.error('CHECK FAILED for ' + path);
    for (const p of problems) console.error('  - ' + p);
    return 1;
  }
  console.log('CHECK OK: ' + path);
  console.log('  wrapper id      : ' + meta.name);
  console.log('  externals used  : ' + ([...requiredSpecifiers(code)].join(', ') || '(none)'));
  console.log('  sha256          : ' + createHash('sha256').update(code).digest('hex').slice(0, 16));
  return 0;
}

/**
 * Bundle with esbuild.
 *
 * Format is `cjs` because the factory receives `(require)`; platform `browser`; every STATIC_MODULES name is
 * marked external so it stays a `require("react")` call resolved by the host rather than an inlined copy. The
 * emitted file is then wrapped in the loader envelope by `wrap()`.
 */
function buildWithEsbuild(esbuild) {
  const meta = packageMeta();
  const raw = join(HERE, 'lib', 'client.raw.cjs');
  mkdirSync(dirname(raw), { recursive: true });

  const args = [
    SOURCE,
    '--bundle',
    '--format=cjs',
    '--platform=browser',
    '--target=es2020',
    '--charset=utf8',
    '--log-level=warning',
    '--outfile=' + raw,
  ];
  for (const name of STATIC_MODULES) args.push('--external:' + name);

  console.log('esbuild: ' + esbuild);
  const out = execFileSync(esbuild, args, { encoding: 'utf8' });
  if (out.trim().length > 0) console.log(out.trim());

  const bundled = readFileSync(raw, 'utf8').trimEnd();
  const wrapped = wrap(meta.name, bundled);
  writeFileSync(OUTPUT, wrapped, 'utf8');
  console.log('wrote ' + OUTPUT + ' (' + wrapped.length + ' bytes) via esbuild');
  return checkBundle(OUTPUT);
}

function buildWithEmitter() {
  if (!existsSync(SOURCE)) {
    console.error('build: source missing at ' + SOURCE);
    return 1;
  }
  const meta = packageMeta();
  if (meta.client === undefined) {
    console.error('build: package.json has no dsh.client declaration');
    return 1;
  }
  const source = readFileSync(SOURCE, 'utf8');

  const unknown = unknownSpecifiers(source);
  if (unknown.length > 0) {
    console.error('build: source requires names the host does not provide:');
    for (const spec of unknown) console.error('  - ' + spec);
    console.error('  either drop the dependency or add it to STATIC_MODULES after measuring the host table');
    return 1;
  }

  const out = wrap(meta.name, source.trimEnd());
  mkdirSync(dirname(OUTPUT), { recursive: true });
  writeFileSync(OUTPUT, out, 'utf8');
  console.log('wrote ' + OUTPUT + ' (' + out.length + ' bytes) via the built-in emitter');
  return checkBundle(OUTPUT);
}

/**
 * CLI entry, guarded so importing this module has no side effects.
 *
 * Without the guard, a test file that imports `wrap` / `unknownSpecifiers` would trigger a build and call
 * `process.exit()`, killing the test process mid-run. That happened once; the guard is the fix, and the reason
 * is recorded here so it is not removed as "unnecessary".
 */
const invokedDirectly = process.argv[1] !== undefined &&
  resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url));

if (invokedDirectly) {
  const args = process.argv.slice(2);
  if (args.includes('--check')) {
    process.exit(checkBundle(OUTPUT));
  } else if (args.includes('--esbuild')) {
    const esbuild = findEsbuild();
    if (esbuild === null) {
      console.error('build: --esbuild was requested but no esbuild binary was found.');
      console.error('  looked at $MCA_ESBUILD, ../../../../build/esbuild-tool/node_modules/esbuild/bin/esbuild, and PATH.');
      console.error('  install it with:  npm install esbuild --no-save   (inside build/esbuild-tool)');
      console.error('  refusing rather than silently building with the fallback toolchain.');
      process.exit(3);
    }
    process.exit(buildWithEsbuild(esbuild));
  } else {
    process.exit(buildWithEmitter());
  }
}
