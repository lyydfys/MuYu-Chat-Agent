/**
 * MCA slot protocol v1 - host-side Cordis plugin.
 *
 * The DSH Web client is a Cordis client-plugin tree rendered by
 * `@deepseek-ai/dsh-client-ui-renderer`. Its `renderSlot` / `renderSlotChain` /
 * `standardHookPropName` code is NOT importable from a host plugin: `@deepseek-ai/dsh-client-ui-slots`
 * is not installed as its own package, and its code is bundled into
 * `dsh-client-ui-renderer/lib/client.js`. Reaching those functions requires being an official client
 * plugin (a `dsh.client` bundle executed by the client module system), which is not what this
 * package is.
 *
 * So this package does the two things it can do honestly from the host side:
 *  1. it parses the `mcaDsh` declaration of every installed sibling package (`lib/manifest.mjs`)
 *     and turns it into a bounded, normalized contribution model with an issue ledger, and
 *  2. it injects one classic client script into the served index page through the official index
 *     hooks, so a page can inspect `window.__mcaSlot` and the parsed contributions.
 *
 * What is NOT wired in v1, stated here so no caller assumes otherwise: the contributions are not
 * mounted into the official slot registry. That needs a `dsh.client` bundle executing inside the
 * client module system, where `ctx.slots.register` lives; this package ships no such bundle, so
 * there is no HTTP route table, no WebSocket stream, no effect whitelist, and `invoke()` reports
 * `not-implemented` instead of pretending to have run an action.
 *
 * Registration shape (mirrors the proven home-level seams `mca-terminal-bridge` and `mca-mobile`):
 * a bare package name in a `- insert:` row of `cordis.patch.yml`, imported from the profile's
 * `node_modules`. That row needs `name` plus a module exporting `name` and `apply`; it does not need
 * a `dsh.bundle` field, which the loader honours only for `dsh.profile.bundles` members.
 *
 * Honesty contract (never violated here):
 *  - a failed scan, an absent `webServer` service or a failed index tap is logged as NOT_RUN; it is
 *    never reported as an installed slot surface;
 *  - `tapIndex` is preferred and the `webserver/index-inject` structured row is the fallback; the
 *    same markup is produced by both paths;
 *  - every entry point is wrapped in try/catch, because a throwing plugin takes the served page down
 *    with it.
 */

import { readdirSync, readFileSync, statSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

import { MANIFEST_STATES, parseManifest } from './lib/manifest.mjs'
// Sibling package, one level up: `packages/mca-dsh-slot` -> `packages/mca-dsh-host-slot`.
// The merge rules live in exactly one place; this module no longer keeps its own copy.
import { composeContributions } from '../mca-dsh-host-slot/index.mjs'

export const name = 'mca-dsh-slot'

/** The slot host can only attach to a host that serves the Web index. */
export const inject = ['webServer']

/** Marks this plugin's index injection so a second pass is a byte-identical no-op. */
const MARK = 'data-mca-slot'

/** Official structured-injection event; the fallback seat when `tapIndex` is missing. */
const EVENT = 'webserver/index-inject'

/** Page-scope global the injected script publishes. Not an official name: MCA-owned. */
const GLOBAL_NAME = '__MCA_SLOT__'

/** One boot scan may read this many package manifests; a larger tree is truncated and reported. */
const MAX_PACKAGES = 400

/** Page-side cap; the injected script refuses past this and records `too-many`. */
const MAX_CONTRIBUTIONS = 16

/** Bounds of the injected JSON so a pathological tree cannot bloat the served page. */
const MAX_PAYLOAD_BYTES = 24 * 1024

/**
 * The classic client script.
 *
 * Why a classic inline script instead of `window.__ModuleLoader__.load({ id, factory })`: the client
 * module system only imports a registration whose id is a row in the boot graph, and this package
 * contributes no graph row. A `load()` registration here would sit in `pendingQueue`/`factories`
 * forever - a dead API with no consumer, which is exactly what the project hard lock forbids. A
 * classic script executes immediately and is honest about what it does.
 *
 * ASCII only, no backtick and no `${` inside, so it survives the template literal below verbatim.
 */
const CLIENT_SCRIPT = `(function () {
  try {
    if (window.__mcaSlot !== undefined && window.__mcaSlot !== null && window.__mcaSlot.installed === true) return
    var state = { contributions: [], packages: [], errors: [], installed: true, protocol: 'mca-dsh-slot/v1' }
    var ID_PATTERN = /^[A-Za-z0-9][A-Za-z0-9_.-]{0,39}$/
    var MAX = ${MAX_CONTRIBUTIONS}
    function fail(code, message) {
      try {
        state.errors.push({ code: code, message: String(message) })
        if (state.errors.length > 8) state.errors.splice(0, state.errors.length - 8)
      } catch (error) {
        /* reporting is advisory */
      }
    }
    function contribute(entry) {
      try {
        if (entry === null || typeof entry !== 'object') {
          fail('invalid-field', 'a contribution must be an object')
          return false
        }
        var id = entry.id
        if (typeof id !== 'string' || !ID_PATTERN.test(id)) {
          fail('invalid-field', 'contribution id must match ' + String(ID_PATTERN))
          return false
        }
        for (var index = 0; index < state.contributions.length; index += 1) {
          if (state.contributions[index].id === id) {
            fail('duplicate-id', 'contribution ' + id + ' is already registered')
            return false
          }
        }
        if (state.contributions.length >= MAX) {
          fail('too-many', 'the v1 page-side limit is ' + MAX + ' contributions')
          return false
        }
        state.contributions.push({
          id: id,
          surface: typeof entry.surface === 'string' ? entry.surface : '',
          label: typeof entry.label === 'string' ? entry.label : ''
        })
        return true
      } catch (error) {
        fail('invalid-manifest', error && error.message ? error.message : error)
        return false
      }
    }
    function invoke(id) {
      try {
        if (typeof id !== 'string') return { status: 'invalid-id', id: String(id) }
        var found = false
        for (var index = 0; index < state.contributions.length; index += 1) {
          if (state.contributions[index].id === id) found = true
        }
        if (!found) return { status: 'unknown-contribution', id: id }
        fail('invalid-manifest', 'invoke(' + id + ') is not implemented in v1: no page-to-host transport exists')
        return { status: 'not-implemented', id: id }
      } catch (error) {
        return { status: 'error', id: String(id) }
      }
    }
    var parsed = window.__MCA_SLOT__ && typeof window.__MCA_SLOT__ === 'object' ? window.__MCA_SLOT__ : null
    if (parsed !== null) {
      state.packages = Array.isArray(parsed.packages) ? parsed.packages : []
      var actions = parsed.actions && typeof parsed.actions === 'object' ? parsed.actions : {}
      Object.keys(actions).forEach(function (surface) {
        var bucket = actions[surface]
        if (!Array.isArray(bucket)) return
        bucket.forEach(function (action) {
          if (action && typeof action === 'object') {
            contribute({ id: action.id, surface: surface, label: action.label })
          }
        })
      })
      ;(Array.isArray(parsed.strip) ? parsed.strip : []).forEach(function (entry) {
        if (entry && typeof entry === 'object') contribute({ id: entry.id, surface: 'strip', label: entry.text })
      })
      ;(Array.isArray(parsed.panels) ? parsed.panels : []).forEach(function (entry) {
        if (entry && typeof entry === 'object') contribute({ id: entry.id, surface: 'panels', label: entry.title })
      })
    }
    state.officialSlots = 'not-wired'
    window.__mcaSlot = state
  } catch (error) {
    try {
      window.__mcaSlot = { installed: false, protocol: 'mca-dsh-slot/v1', contributions: [], packages: [], errors: [] }
    } catch (inner) {
      /* the page is already broken; nothing else can be reported */
    }
  }
})();
`

/** A missing logger must never break the served page. */
function note(ctx, message) {
  try {
    if (typeof ctx?.logger?.info === 'function') ctx.logger.info(`mca-dsh-slot: ${message}`)
    else if (typeof ctx?.logger?.warn === 'function') ctx.logger.warn(`mca-dsh-slot: ${message}`)
  } catch {
    /* logging is advisory */
  }
}

function warn(ctx, message) {
  try {
    if (typeof ctx?.logger?.warn === 'function') ctx.logger.warn(`mca-dsh-slot: ${message}`)
  } catch {
    /* logging is advisory */
  }
}

/** Neutralizes `</` so inlined script text can never terminate its element early. */
function guard(text) {
  return String(text).replace(/<\//g, '<\\/')
}

/** JSON for inlining: `<` is escaped so `</script>` inside a label cannot close the element. */
function inlineJson(value) {
  return JSON.stringify(value).replace(/</g, '\\u003c')
}

function describeError(ctx, stage, error) {
  const text = error instanceof Error ? error.message : String(error)
  warn(ctx, `${stage} failed: ${text}`)
}

/** Directory of the installed profile, derived from this file: `<...>/node_modules/@mca/dsh-slot`. */
function profileNodeModulesDir() {
  try {
    const here = dirname(fileURLToPath(import.meta.url))
    const nodeModules = dirname(dirname(here))
    statSync(nodeModules)
    return nodeModules
  } catch {
    return undefined
  }
}

/** Every `package.json` one level down, plus one level of `@scope` directories. Bounded. */
function packageJsonPaths(nodeModules) {
  const paths = []
  try {
    for (const entry of readdirSync(nodeModules, { withFileTypes: true })) {
      if (entry.name.startsWith('.')) continue
      const full = join(nodeModules, entry.name)
      if (entry.name.startsWith('@')) {
        let scoped
        try {
          scoped = readdirSync(full, { withFileTypes: true })
        } catch {
          continue
        }
        for (const inner of scoped) {
          if (inner.name.startsWith('.')) continue
          paths.push(join(full, inner.name, 'package.json'))
          if (paths.length >= MAX_PACKAGES) return paths
        }
        continue
      }
      paths.push(join(full, 'package.json'))
      if (paths.length >= MAX_PACKAGES) return paths
    }
  } catch (error) {
    return paths
  }
  return paths
}

/**
 * Scans installed sibling packages and parses their `mcaDsh` declarations.
 *
 * Synchronous on purpose: `tapIndex` transforms are synchronous, and an asynchronous scan racing the
 * first index render would serve the first page with an empty contribution set. The scan is bounded
 * and runs once per boot.
 */
/**
 * Scans installed sibling packages and parses their `mcaDsh` declarations.
 *
 * The merge itself is delegated to `@mca/dsh-host-slot`'s `composeContributions`. Before that, this function had
 * its own copy of the merge loop - the same protocol implemented twice, which meant the copy that actually runs on
 * a device lacked everything the other had: no per-axis caps, no duplicate-id detection, no deterministic
 * ordering. Two implementations of one protocol is a defect even when both are individually plausible, because
 * the deployed one is the untested one.
 *
 * The published shape is unchanged: `{ actions, strip, panels, packages }`. `actions` is derived from the
 * composed `surfaces` so existing readers keep working; the extra `issues` and `dropped` echoes are additive
 * reporting, not a shape change.
 */
function discoverContributions(ctx) {
  const nodeModules = profileNodeModulesDir()
  const empty = { actions: {}, strip: [], panels: [], packages: [], issues: [], dropped: {} }
  if (nodeModules === undefined) {
    warn(ctx, 'cannot locate the profile node_modules directory; no manifests were scanned (NOT_RUN)')
    return empty
  }
  const paths = packageJsonPaths(nodeModules)

  // Read the manifests here (this module owns filesystem access); the shared composer owns the merge rules.
  const entries = []
  for (const path of paths) {
    let json
    try {
      json = JSON.parse(readFileSync(path, 'utf8'))
    } catch {
      continue
    }
    if (json === null || typeof json !== 'object') continue
    if (!Object.prototype.hasOwnProperty.call(json, 'mcaDsh')) continue
    entries.push({ name: typeof json.name === 'string' ? json.name : path, packageJson: json })
  }

  const composed = composeContributions({ entries })

  // Adapt the composed table back to the published shape without losing anything callers rely on.
  const actions = {}
  for (const surface of Object.keys(composed.surfaces)) {
    actions[surface] = composed.surfaces[surface]
  }

  const degraded = composed.providers.filter((entry) => entry.accepted && entry.state === 'degraded').length
  const packages = composed.providers.map((entry) => ({
    name: entry.name,
    state: entry.state,
    issues: composed.issues
      .filter((issue) => issue.provider === entry.name)
      .map((issue) => ({
        path: issue.path,
        code: issue.code,
        severity: issue.severity,
        message: issue.message
      }))
  }))

  note(
    ctx,
    `scanned ${paths.length} package manifests: ${packages.length} declare mcaDsh, ` +
      `${degraded} degraded, ${composed.strip.length} strip, ${composed.panels.length} panels` +
      (composed.truncated ? `, truncated (dropped ${JSON.stringify(composed.dropped)})` : '')
  )
  if (composed.truncated) {
    warn(
      ctx,
      'the contribution table hit a declared cap and entries were dropped: ' + JSON.stringify(composed.dropped)
    )
  }

  return {
    actions,
    strip: composed.strip,
    panels: composed.panels,
    packages,
    issues: composed.issues,
    dropped: composed.dropped
  }
}

/**
 * Keep the published payload under the size ceiling WITHOUT the old behaviour of zeroing every declaration.
 *
 * The previous version contradicted itself: its warning said "the issue ledger was trimmed, declarations were NOT
 * dropped silently", while the code it then ran set every surface to `[]` and emptied `strip` and `panels`. In
 * other words it dropped 100% of the declarations and told the reader it had not. On a large profile that meant
 * the page silently lost every contribution while the log claimed otherwise - the exact failure mode this
 * repository treats as a defect class.
 *
 * Now the reduction is staged, and each stage does only what it says:
 *
 *   1. drop the non-error issues (the "issue ledger", which is what the message always claimed to trim),
 *   2. cap the error issues per package,
 *   3. only if declarations alone still exceed the ceiling, drop declarations - and then SAY SO with counts,
 *      never with a reassuring sentence.
 *
 * `issues` and `dropped` are diagnostics: `issues` is left out of the page payload entirely (it is already logged)
 * and `dropped` is included only when non-zero, because it is small and the page benefits from knowing.
 */
function boundedPayload(ctx, discovered) {
  // Stage 0: the full table, but never carrying the verbose diagnostics into the page.
  const declarationsOnly = {
    actions: discovered.actions,
    strip: discovered.strip,
    panels: discovered.panels,
    packages: discovered.packages,
    ...(discovered.dropped !== undefined && Object.values(discovered.dropped).some((n) => n > 0)
      ? { dropped: discovered.dropped }
      : {})
  }
  let json = inlineJson(declarationsOnly)
  if (json.length <= MAX_PAYLOAD_BYTES) return { payload: declarationsOnly, json }

  // Stage 1: trim the issue ledger to errors only - what the original message promised.
  const trimmedIssues = {
    ...declarationsOnly,
    packages: discovered.packages.map((entry) => ({
      name: entry.name,
      state: entry.state,
      issues: entry.issues.filter((issue) => issue.severity === 'error').slice(0, 4)
    }))
  }
  json = inlineJson(trimmedIssues)
  if (json.length <= MAX_PAYLOAD_BYTES) {
    warn(
      ctx,
      `the contribution payload was ${inlineJson(declarationsOnly).length} bytes (limit ${MAX_PAYLOAD_BYTES}); ` +
        'the issue ledger was trimmed to errors only; every declaration was kept'
    )
    return { payload: trimmedIssues, json }
  }

  // Stage 2: declarations alone are too large. Drop them, and describe the loss with real counts.
  const surfaces = Object.keys(discovered.actions)
  let droppedActions = 0
  for (const surface of surfaces) droppedActions += discovered.actions[surface].length
  const droppedDeclarations = {
    actions: Object.fromEntries(surfaces.map((surface) => [surface, []])),
    strip: [],
    panels: [],
    packages: discovered.packages.map((entry) => ({
      name: entry.name,
      state: entry.state,
      issues: entry.issues.filter((issue) => issue.severity === 'error').slice(0, 4)
    })),
    droppedDeclarations: {
      actions: droppedActions,
      strip: discovered.strip.length,
      panels: discovered.panels.length,
      reason: 'declarations alone exceeded the page payload ceiling'
    }
  }
  json = inlineJson(droppedDeclarations)
  warn(
    ctx,
    `the contribution payload exceeded the ${MAX_PAYLOAD_BYTES}-byte ceiling even after trimming the issue ledger: ` +
      `DROPPED ${droppedActions} action(s), ${discovered.strip.length} strip, ${discovered.panels.length} panel(s). ` +
      'the page will render no MCA contributions this session'
  )
  return { payload: droppedDeclarations, json }
}

/** Markup this plugin owns: one global row with the parsed declarations, one classic script. */
function moduleMarkup(json) {
  const globalRow = `<script ${MARK}="global">globalThis[${JSON.stringify(GLOBAL_NAME)}]=${json}</script>`
  const scriptRow = `<script ${MARK}="script">${guard(CLIENT_SCRIPT)}</script>`
  return { globalRow, scriptRow }
}

function spliceBefore(html, tag, markup) {
  const at = html.toLowerCase().lastIndexOf(tag)
  return at < 0 ? html + markup : html.slice(0, at) + markup + html.slice(at)
}

/** Idempotent index transform: a second pass returns the input unchanged. */
function createTransform(ctx, payload) {
  const { globalRow, scriptRow } = moduleMarkup(payload.json)
  return function transformIndex(html) {
    try {
      if (typeof html !== 'string' || html.length === 0) return html
      if (html.indexOf(MARK) !== -1) return html
      const withGlobal = spliceBefore(html, '</head>', globalRow)
      return spliceBefore(withGlobal, '</body>', scriptRow)
    } catch (error) {
      describeError(ctx, 'index transform', error)
      return html
    }
  }
}

/** `tapIndex` first; the structured row is the seat for a host that never shipped it. */
function attachIndex(ctx, webCtx, payload) {
  const transform = createTransform(ctx, payload)
  const service = webCtx?.webServer
  const tap = service === undefined || service === null ? undefined : service.tapIndex
  if (typeof tap === 'function') {
    try {
      const dispose = tap.call(service, transform)
      if (typeof dispose === 'function' && typeof ctx.effect === 'function') {
        ctx.effect(() => dispose, 'mca-dsh-slot: index tap')
      }
      note(ctx, 'index row injected through webServer.tapIndex')
      return
    } catch (error) {
      describeError(ctx, 'webServer.tapIndex', error)
      return
    }
  }
  note(ctx, 'webServer.tapIndex is unavailable; using the webserver/index-inject row instead')
  if (typeof webCtx?.on !== 'function') {
    warn(ctx, 'webCtx.on is unavailable; no index row was contributed (NOT_RUN)')
    return
  }
  try {
    webCtx.on(EVENT, (rows) => {
      try {
        if (!Array.isArray(rows)) return
        rows.push({ kind: 'global', name: GLOBAL_NAME, value: payload.payload })
        rows.push({ kind: 'script', placement: 'body', text: guard(CLIENT_SCRIPT) })
      } catch (error) {
        describeError(ctx, 'index-inject row', error)
      }
    })
    note(ctx, 'index rows contributed through webserver/index-inject')
  } catch (error) {
    describeError(ctx, 'webserver/index-inject subscription', error)
  }
}

/**
 * Cordis plugin entry.
 *
 * `ctx.inject(['webServer'], ...)` is a run-if-present seat, not an optional-dependency declaration:
 * cordis 0.2.2's inject list has no `?` suffix syntax. Writing `['webServer?']` would declare a
 * dependency on a literal service named `webServer?` that never appears, so the body would never run
 * and the failure would be silent. The static `inject` export above already gates this plugin on the
 * same service.
 */
export function apply(ctx, config) {
  try {
    const discovered = discoverContributions(ctx)
    const payload = boundedPayload(ctx, discovered)
    ctx.inject(['webServer'], (webCtx) => {
      try {
        attachIndex(ctx, webCtx, payload)
      } catch (error) {
        describeError(ctx, 'slot index attach', error)
      }
    })
  } catch (error) {
    describeError(ctx, 'slot host start', error)
  }
  if (config !== undefined && config !== null && typeof config === 'object') {
    note(ctx, 'v1 accepts no configuration keys; the overlay row config is ignored')
  }
}

/** Re-exported so a JVM/Node test can assert the parser the runtime actually uses. */
export { MANIFEST_STATES, parseManifest }
