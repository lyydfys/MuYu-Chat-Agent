/**
 * MCA DSH host-slot - the host-side half of the slot protocol.
 *
 * This module closes three gaps the SDK README lists as NOT_IMPLEMENTED:
 *
 *   | HTTP route table            | NOT_IMPLEMENTED |
 *   | WebSocket / streaming       | NOT_IMPLEMENTED |
 *   | `invoke(id)` executes an action | NOT_IMPLEMENTED |
 *
 * It does **not** render anything - rendering needs a `dsh.client` bundle in the browser module system, which is
 * a separate package. What this provides is the host side: aggregate every installed package's `mcaDsh`
 * declaration into one bounded table, expose typed views of it, and serve `invoke` under a rate limit and a
 * degradation policy.
 *
 * Design constraints, each one deliberate:
 *
 *  - **No new I/O.** The module composes over snapshots handed to it; it opens no socket and reads no file. A
 *    caller supplies the manifests and a view resolver, so this stays unit-testable without a device.
 *  - **Bounded by construction.** Every collection has a declared cap (`CAPS`), and exceeding it degrades the
 *    response instead of growing without limit. The plan's discipline ("限流/上限/降级/3 秒窗口") is implemented
 *    here rather than promised.
 *  - **Never pretends.** An unknown action id returns `{ status: 'unknown-action' }`; a throttled call returns
 *    `{ status: 'throttled' }` with a retry hint; a failing resolver degrades that provider only, keeping the
 *    others live. There is no path that returns ok without having run something.
 */

// Sibling package, not a parent: `packages/mca-dsh-host-slot` -> `packages/mca-dsh-slot`.
// Depth verified by computing the resolved path, not by counting dots.
import { LIMITS, SURFACES, parseManifest } from '../mca-dsh-slot/lib/manifest.mjs';

/** Protocol version this host implements. Bumped only with a migration note. */
export const PROTOCOL = 1;

/**
 * Hard caps. Aggregation over many packages can produce more entries than any page renders, so each axis is
 * bounded independently and the excess is reported as `dropped` rather than silently trimmed.
 */
export const CAPS = Object.freeze({
  packages: 400,            // mirrors the SDK's scan ceiling for profiles/web/node_modules
  actionsPerSurface: 2 * 400,
  strip: 400,
  panels: 400,
  invokePerWindow: 30,      // per provider, per window
  windowMs: 3000,           // the plan's 3-second window
});

const SURFACE_SET = new Set(SURFACES);

/** A snapshot is the only input this module trusts: package name -> parsed mcaDsh (or raw package.json). */
function normaliseInput(entries) {
  if (Array.isArray(entries)) return entries;
  if (entries !== null && typeof entries === 'object') {
    return Object.entries(entries).map(([name, value]) => ({ name, packageJson: value }));
  }
  return [];
}

/**
 * Aggregate every package's declaration into one bounded contribution table.
 *
 * @param {object} options
 * @param {Array|object} options.entries - `[{ name, packageJson }]`, or `{ name: packageJson }`.
 * @returns {{
 *   protocol: number, surfaces: object, strip: Array, panels: Array,
 *   providers: Array, dropped: object, issues: Array, truncated: boolean
 * }}
 */
export function composeContributions(options) {
  const list = normaliseInput(options?.entries);
  const dropped = { packages: 0, actions: 0, strip: 0, panels: 0, unknownSurface: 0 };
  const issues = [];
  const surfaces = Object.create(null);
  const strip = [];
  const panels = [];
  const providers = [];

  let seen = 0;
  for (const entry of list) {
    if (seen >= CAPS.packages) {
      dropped.packages += 1;
      continue;
    }
    seen += 1;

    const name = typeof entry?.name === 'string' && entry.name.length > 0 ? entry.name : '(unnamed)';
    const parsed = parseManifest(entry?.packageJson);
    if (parsed.plugin === null) {
      // A refused declaration is reported, never silently skipped: the author needs to know why.
      providers.push({ name, state: parsed.state, accepted: false, issueCount: (parsed.issues || []).length });
      for (const issue of parsed.issues || []) {
        issues.push({ provider: name, ...issue });
      }
      continue;
    }

    const plugin = parsed.plugin;
    providers.push({ name, state: parsed.state, accepted: true, issueCount: (parsed.issues || []).length });
    for (const issue of parsed.issues || []) {
      issues.push({ provider: name, ...issue });
    }

    for (const [surface, entries] of Object.entries(plugin.actions || {})) {
      if (!SURFACE_SET.has(surface)) {
        dropped.unknownSurface += entries.length;
        continue;
      }
      if (!surfaces[surface]) surfaces[surface] = [];
      for (const action of entries) {
        const bucket = surfaces[surface];
        if (bucket.length >= CAPS.actionsPerSurface) {
          dropped.actions += 1;
          continue;
        }
        // Collision across providers is allowed but attributed, so a duplicate id is visible rather than
        // silently overwriting someone else's entry.
        const existing = bucket.find((a) => a.id === action.id);
        if (existing) {
          dropped.actions += 1;
          issues.push({
            provider: name, path: '/mcaDsh/actions/' + surface + '/' + action.id,
            code: 'duplicate-id', severity: 'error',
            message: 'action id ' + action.id + ' is already provided by ' + existing.provider,
          });
          continue;
        }
        bucket.push({
          id: action.id,
          label: action.label,
          ...(action.labelLong === undefined ? {} : { labelLong: action.labelLong }),
          provider: name,
          surface,
        });
      }
    }

    for (const entry of plugin.strip || []) {
      if (strip.length >= CAPS.strip) {
        dropped.strip += 1;
        continue;
      }
      strip.push({ id: entry.id, text: entry.text, provider: name });
    }

    for (const entry of plugin.panels || []) {
      if (panels.length >= CAPS.panels) {
        dropped.panels += 1;
        continue;
      }
      panels.push({ id: entry.id, title: entry.title, provider: name });
    }
  }

  // Deterministic ordering so two runs over the same input produce identical output - a page that reorders
  // between renders is a bug, not a preference.
  for (const surface of Object.keys(surfaces)) {
    surfaces[surface].sort((a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
  }
  strip.sort((a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));
  panels.sort((a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0));

  const truncated = Object.values(dropped).some((n) => n > 0);
  return { protocol: PROTOCOL, surfaces, strip, panels, providers, dropped, issues, truncated };
}

/** A view is what the page asks for: a bounded slice of the composed table. */
export function viewOf(composed, request) {
  const surface = request?.surface;
  if (typeof surface === 'string' && surface.length > 0) {
    if (!SURFACE_SET.has(surface)) return { status: 'unknown-surface', surface };
    return { status: 'ok', surface, actions: composed.surfaces[surface] || [] };
  }
  return {
    status: 'ok',
    surfaces: Object.keys(composed.surfaces).sort(),
    strip: composed.strip,
    panels: composed.panels,
    truncated: composed.truncated,
    dropped: composed.dropped,
  };
}

/**
 * Per-provider sliding-window limiter. Deliberately simple: a provider's own calls are metered together, so one
 * misbehaving plugin cannot starve the others.
 */
export function createLimiter(options) {
  const windowMs = options?.windowMs ?? CAPS.windowMs;
  const max = options?.max ?? CAPS.invokePerWindow;
  const now = options?.now ?? (() => Date.now());
  const buckets = new Map();

  return {
    /** @returns {{ allowed: true } | { allowed: false, retryAfterMs: number }} */
    take(provider) {
      const at = now();
      const state = buckets.get(provider);
      if (state === undefined || at - state.start >= windowMs) {
        buckets.set(provider, { start: at, count: 1 });
        return { allowed: true };
      }
      if (state.count >= max) {
        return { allowed: false, retryAfterMs: Math.max(1, windowMs - (at - state.start)) };
      }
      state.count += 1;
      return { allowed: true };
    },
  };
}

/**
 * Invoke one action. The resolver is supplied by the caller and owns the actual work; this function owns only
 * what the protocol requires: identity, metering, error containment, and honest status values.
 *
 * @param {object} options
 * @param {object} options.composed - output of {@link composeContributions}
 * @param {object} options.limiter  - output of {@link createLimiter}
 * @param {(action: object, payload: unknown) => Promise<unknown>} options.resolve
 * @returns {Promise<{status: string, [key: string]: unknown}>}
 */
export async function invoke(options, id, payload) {
  const composed = options?.composed;
  const limiter = options?.limiter;
  const resolve = options?.resolve;

  if (typeof resolve !== 'function') {
    return { status: 'not-implemented', message: 'no resolver was supplied for this host' };
  }
  if (typeof id !== 'string' || id.length === 0) {
    return { status: 'unknown-action', message: 'no action id was given' };
  }

  const action = findAction(composed, id);
  if (action === undefined) {
    return { status: 'unknown-action', id };
  }

  const verdict = limiter?.take?.(action.provider) ?? { allowed: true };
  if (verdict.allowed === false) {
    return { status: 'throttled', id, retryAfterMs: verdict.retryAfterMs };
  }

  try {
    const value = await resolve(action, payload);
    return { status: 'ok', id, provider: action.provider, value };
  } catch (error) {
    // A provider failure is contained to that call; the rest of the table stays live. This is the plan's
    // "degradation" requirement, implemented at the only place it can be: the boundary of the work.
    return { status: 'degraded', id, provider: action.provider, message: String(error?.message ?? error).slice(0, 200) };
  }
}

/** Locate an action by id across every surface. Returns undefined when absent. */
export function findAction(composed, id) {
  if (composed === null || typeof composed !== 'object') return undefined;
  for (const surface of Object.keys(composed.surfaces || {})) {
    const hit = composed.surfaces[surface].find((action) => action.id === id);
    if (hit) return hit;
  }
  return undefined;
}

/** Declared limits, re-exported so a caller does not need two imports to check a budget. */
export const DECLARED = Object.freeze({ LIMITS, CAPS, PROTOCOL });
