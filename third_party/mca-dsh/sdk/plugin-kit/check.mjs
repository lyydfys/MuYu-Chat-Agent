#!/usr/bin/env node
/**
 * MCA DSH plugin-kit - `check` CLI.
 *
 * README section 7 tells authors to run the parser and confirm `state` is `ok` before shipping. Doing that by
 * hand per package is error-prone, so this wraps it:
 *
 *     node third_party/mca-dsh/sdk/plugin-kit/check.mjs <path-to-package-dir-or-package.json> ...
 *     node ... check.mjs --all          # every package under third_party/mca-dsh/packages/
 *
 * Exit codes, chosen so a script can gate on them:
 *     0  every checked manifest is `ok`
 *     1  at least one manifest has an `error`-severity issue
 *     2  at least one manifest is `degraded` but has no errors (warnings only)
 *     3  usage problem or a file that could not be read / parsed as JSON
 *
 * It does **not** re-implement any rule. `parseManifest` in `packages/mca-dsh-slot/lib/manifest.mjs` is the
 * single source of truth, and it is deliberately dependency-free, so this CLI adds only file discovery,
 * reporting and exit codes.
 */

import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join, resolve, dirname, basename } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  MANIFEST_STATES,
  SURFACES,
  parseManifest,
} from '../../packages/mca-dsh-slot/lib/manifest.mjs';

const here = dirname(fileURLToPath(import.meta.url));

/**
 * Directories that hold package.json files worth auditing under `--all`.
 *
 * `packages/` is the shipped plugin area; `examples/` holds runnable declarations that must stay valid - an
 * example that fails the audit teaches authors the wrong lesson, so it belongs under the same gate.
 */
const AUDITED_DIRS = [
  resolve(here, '../../packages'),
  resolve(here, '../../examples'),
];
const ROOT = 'mcaDsh';

const EXIT = { OK: 0, ERRORS: 1, DEGRADED: 2, USAGE: 3 };

function fail(message) {
  process.stderr.write('plugin-kit check: ' + message + '\n');
  process.exit(EXIT.USAGE);
}

/**
 * Resolve a CLI argument to a `package.json` path.
 * Accepts either the directory or the file itself; anything else is a usage error rather than a silent skip.
 */
function packageJsonFor(argument) {
  const path = resolve(argument);
  let stat;
  try {
    stat = statSync(path);
  } catch {
    fail('no such file or directory: ' + argument);
  }
  if (stat.isDirectory()) return join(path, 'package.json');
  if (basename(path) !== 'package.json') fail('expected a package.json or a directory containing one: ' + argument);
  return path;
}

/**
 * Every package.json under the audited directories, one level below each root.
 *
 * A missing directory is skipped rather than fatal, because `examples/` is optional while `packages/` is not -
 * and refusing to run because an optional tree is absent would make the gate unusable in a trimmed checkout.
 */
function discoverPackages() {
  const found = [];
  for (const root of AUDITED_DIRS) {
    let entries;
    try {
      entries = readdirSync(root);
    } catch {
      continue;
    }
    for (const name of entries) {
      const candidate = join(root, name, 'package.json');
      try {
        if (statSync(candidate).isFile()) found.push(candidate);
      } catch {
        /* a directory without package.json is not a package */
      }
    }
  }
  if (found.length === 0) fail('no packages found under ' + AUDITED_DIRS.join(' or '));
  return found;
}

/** Read and parse one package.json; returns { raw } or a problem record. */
function loadManifest(file) {
  let text;
  try {
    text = readFileSync(file, 'utf8');
  } catch (error) {
    return { problem: 'cannot read: ' + error.message };
  }
  try {
    return { raw: JSON.parse(text) };
  } catch (error) {
    return { problem: 'not valid JSON: ' + error.message };
  }
}

/** One-line human summary of an issue, keeping the JSON Pointer path visible. */
function formatIssue(issue) {
  return '  ' + String(issue.severity).padEnd(7) + String(issue.code).padEnd(20) + issue.path + ' - ' + issue.message;
}

function main(argv) {
  const args = argv.slice(2);
  if (args.length === 0) {
    fail('usage: check.mjs <package dir | package.json | --all> ...');
  }

  let files;
  const discoverMode = args.includes('--all');
  if (discoverMode) {
    if (args.length > 1) fail('--all cannot be combined with explicit paths');
    files = discoverPackages();
  } else {
    files = args.map(packageJsonFor);
  }

  let worst = EXIT.OK;
  let checked = 0;

  for (const file of files) {
    const label = basename(dirname(file)) + '/' + basename(file);
    const loaded = loadManifest(file);

    if (loaded.problem) {
      process.stdout.write(label + ': UNREADABLE - ' + loaded.problem + '\n');
      worst = Math.max(worst, EXIT.USAGE);
      continue;
    }

    let result;
    try {
      result = parseManifest(loaded.raw);
    } catch (error) {
      // parseManifest is documented never to throw; if it does, that is a bug worth surfacing loudly.
      process.stdout.write(label + ': PARSER THREW - ' + error.message + '\n');
      worst = Math.max(worst, EXIT.ERRORS);
      continue;
    }

    // A package without `mcaDsh` is not necessarily a broken contribution - it may simply not contribute.
    // `@mca/dsh-slot` itself is host-side (it scans other packages' manifests, per SDK README section 5).
    //
    // The distinction that matters is intent:
    //   * `--all`  : discovery mode, so a package with no declaration is SKIPped - reporting it as an error
    //                would flag the SDK's own host package as failing.
    //   * explicit : the author pointed at this file and asked "is it valid?", so an absent declaration is a
    //                real error, not a skip.
    const declares = loaded.raw !== null && typeof loaded.raw === 'object' && ROOT in loaded.raw;
    if (!declares && discoverMode) {
      process.stdout.write(label + ': SKIP - no "' + ROOT + '" field, so this package contributes no slot\n');
      continue;
    }
    // In explicit mode a missing declaration falls through to the parser, which already words this condition
    // precisely; adding a second message here would print the same fact twice.

    checked += 1;
    const state = result.state;
    const issues = result.issues || [];
    const errors = issues.filter((i) => i.severity === 'error').length;
    const warnings = issues.length - errors;

    process.stdout.write(
      label + ': ' + state +
      (issues.length ? ' (' + errors + ' error, ' + warnings + ' warning)' : '') +
      '\n',
    );

    if (issues.length > 0) {
      for (const issue of issues) process.stdout.write(formatIssue(issue) + '\n');
    }

    if (result.plugin === null && state === MANIFEST_STATES.OK) {
      // Defensive: an `ok` state with a null plugin would be a contradiction in the parser itself.
      process.stdout.write('  CONTRADICTION  state is ok but plugin is null\n');
      worst = Math.max(worst, EXIT.ERRORS);
      continue;
    }

    if (state === MANIFEST_STATES.INVALID_MANIFEST || state === MANIFEST_STATES.UNSUPPORTED_VERSION || errors > 0) {
      worst = Math.max(worst, EXIT.ERRORS);
    } else if (state === MANIFEST_STATES.DEGRADED || warnings > 0) {
      worst = Math.max(worst, EXIT.DEGRADED);
    }
  }

  // A summary that states the vocabulary size, so a reader can see which payload generation this was checked
  // against without opening the SDK.
  process.stdout.write(
    '\nchecked ' + checked + ' manifest(s); ' + SURFACES.length + ' surfaces in the v1 vocabulary; ' +
    (worst === EXIT.OK ? 'result: ok' : 'result: ' + (worst === EXIT.ERRORS ? 'errors' : 'degraded')) + '\n',
  );

  process.exit(worst);
}

main(process.argv);
