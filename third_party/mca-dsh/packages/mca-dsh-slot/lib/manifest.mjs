/**
 * MCA slot protocol v1 - manifest parser (host side, zero dependencies, pure).
 *
 * A package that wants to contribute to the DSH Web client declares its contributions in its
 * `package.json` under the `mcaDsh` key. This module turns that declaration into a bounded,
 * normalized contribution model plus an issue ledger. `../index.mjs` is the only caller today: it
 * serializes the result into the client script it injects into the served page.
 *
 * Why per-item validation instead of all-or-nothing: one malformed action must not cost the author
 * every other action. A bad entry is dropped with its own issue and the surviving entries are kept.
 * Whole-manifest rejection is reserved for `invalid-manifest` (nothing can be interpreted: no
 * `mcaDsh` field, not an object, unserializable, over the byte cap, or no readable `version`) and
 * `unsupported-version` (a version this host does not implement).
 *
 * Why no `node:` import and no dependency: the parser has to stay a plain `import` target for unit
 * tests and must not drag a runtime into the host bundle.
 */

/** Issue codes. The README table and this list must stay identical. */
export const ISSUE_CODES = Object.freeze([
  'invalid-manifest',
  'unsupported-version',
  'missing-field',
  'invalid-field',
  'duplicate-id',
  'unknown-surface',
  'unknown-field',
  'too-many',
  'too-long'
])

/** Parse outcomes. `degraded` means "parsed, but at least one declared item was dropped". */
export const MANIFEST_STATES = Object.freeze({
  OK: 'ok',
  DEGRADED: 'degraded',
  UNSUPPORTED_VERSION: 'unsupported-version',
  INVALID_MANIFEST: 'invalid-manifest'
})

/**
 * Hard v1 limits. Counts are code points, not UTF-16 units, so an astral character is one.
 *
 * `manifestBytes` is the UTF-8 length of `JSON.stringify(mcaDsh)`: the manifest is a declaration,
 * not a payload, so it stays far below what a served page script can reasonably carry.
 */
export const LIMITS = Object.freeze({
  manifestBytes: 16 * 1024,
  actionsPerSurface: 2,
  stripEntries: 1,
  panels: 4,
  label: 10,
  labelLong: 12,
  stripText: 24,
  panelTitle: 16,
  id: 40
})

/**
 * Surfaces a v1 manifest may target.
 *
 * Measured, not invented: these are the 91 `name` keys passed to `ctx.slots.register({ name })` by
 * the official client bundles in payload 0.2.2-rc.3 - one `lib/client.js` under each
 * `dshroot/lib/node_modules/@deepseek-ai/dsh-client-ui-*` package. A key outside this list cannot
 * be rendered by the official renderer, so the bucket is dropped with `unknown-surface`.
 *
 * Re-measure this list whenever the payload kernel version changes; a payload upgrade may add,
 * rename or remove a key, and a stale list would silently drop valid declarations.
 * `test/surfaces-payload.test.mjs` re-derives the full set from the packaged archive on every run and
 * fails if this list omits anything, so the drift can no longer pass unnoticed.
 */
export const SURFACES = Object.freeze([
  'contextMenu.content', 'contextMenu.icon', 'conversation.approval.detail',
  'conversation.chat.assistant-actions', 'conversation.chat.commandview', 'conversation.chat.flow',
  'conversation.chat.markdown.fence', 'conversation.chat.message.images', 'conversation.chat.node',
  'conversation.chat.reasoning.body', 'conversation.chat.turnTail', 'conversation.chat.user.images',
  'conversation.composer', 'conversation.composer.bar', 'conversation.composer.dock',
  'conversation.header', 'conversation.hero.agentPreset', 'conversation.hero.frame',
  'conversation.hero.workspace', 'conversation.hero.workspace.directoryFlow', 'conversation.input.attachments',
  'conversation.input.dock', 'conversation.input.model', 'conversation.input.model.options',
  'conversation.input.overlay', 'conversation.input.permission', 'conversation.input.plan',
  'conversation.plan-review.actions', 'conversation.session', 'conversation.session.header',
  'conversation.session.header.actions', 'conversation.session.header.actions.subagent.footer', 'conversation.session.header.corner',
  'conversation.session.header.lineage', 'conversation.session.header.utilities', 'conversation.session.header.views.actions',
  'conversation.trajectory.images', 'conversation.user.text.node', 'conversation.view',
  'deliverables.file.actions', 'deliverables.review.file.actions', 'main',
  'main.conversation', 'plugins.add.actions', 'plugins.item',
  'plugins.tab', 'rightbar', 'rightbar.session',
  'root', 'settings.action', 'settings.close',
  'settings.general.item', 'settings.header', 'settings.launcher',
  'settings.launcher.notifications', 'settings.models.sign-in', 'settings.onboarding',
  'settings.plugins.tab', 'settings.section', 'settings.trigger',
  'shell.leading', 'shell.overlay', 'shell.quota-notice',
  'sidebar', 'sidebar.brand.mark', 'sidebar.brand.name',
  'sidebar.chat.conversation', 'sidebar.footer.action', 'sidebar.panellist',
  'sidebar.panellist.actions', 'sidebar.right.pane.tab', 'sidebar.right.pane.tab.title',
  'sidebar.right.tab.document', 'sidebar.right.tab.document.action', 'sidebar.right.tab.document.actions',
  'sidebar.right.tab.document.office.pdf', 'sidebar.right.tab.document.unpreviewable', 'sidebar.right.tab.files.actions',
  'sidebar.right.tab.guide.actions', 'sidebar.right.tab.guide.entry', 'sidebar.session.row.hover',
  'sidebar.session.row.leading', 'sidebar.settings', 'sidebar.toggle.badge',
  'sidebar.workspaces', 'sidebar.workspaces.directoryFlow', 'sidebar.workspaces.session.row.action',
  'tool.call.images', 'tool.call.toolview', 'workspace.picker.directoryFlow',
  'workspace.toast'
])

const SURFACE_SET = new Set(SURFACES)

/** `^[A-Za-z0-9][A-Za-z0-9_.-]{0,39}$`: one to forty printable ASCII characters, aliased-safe. */
const ID_PATTERN = /^[A-Za-z0-9][A-Za-z0-9_.-]{0,39}$/

/** C0 controls plus DEL: a label lands in page markup, so a newline or a NUL is a defect. */
const CONTROL_PATTERN = /[\u0000-\u001f\u007f]/

const TOP_LEVEL_FIELDS = new Set(['version', 'actions', 'strip', 'panels'])
const ACTION_FIELDS = new Set(['id', 'label', 'labelLong'])
const STRIP_FIELDS = new Set(['id', 'text'])
const PANEL_FIELDS = new Set(['id', 'title'])

function hasField(value, field) {
  return Object.prototype.hasOwnProperty.call(value, field)
}

function isPlainObject(value) {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

/** Short, ASCII, never a full user value: issue messages go to a log line and to the page. */
function describe(value) {
  if (value === null) return 'null'
  if (Array.isArray(value)) return 'an array'
  if (typeof value === 'string') return 'a string'
  if (typeof value === 'number' || typeof value === 'boolean') return `a ${typeof value} (${String(value)})`
  return `a ${typeof value}`
}

function messageOf(error) {
  if (error instanceof Error && typeof error.message === 'string') return error.message
  try {
    return String(error)
  } catch {
    return 'an unknown error'
  }
}

/** RFC 6901 JSON Pointer relative to `package.json`, e.g. `/mcaDsh/actions/main/0/id`. */
function pointerOf(segments) {
  let out = ''
  for (const segment of segments) {
    out += '/' + String(segment).replace(/~/g, '~0').replace(/\//g, '~1')
  }
  return out
}

function pushIssue(issues, segments, code, severity, message) {
  issues.push({ path: pointerOf(segments), code, severity, message })
}

const encoder = typeof TextEncoder === 'function' ? new TextEncoder() : undefined

function utf8Length(text) {
  if (encoder !== undefined) return encoder.encode(text).length
  let bytes = 0
  for (const character of text) {
    const code = character.codePointAt(0)
    bytes += code < 0x80 ? 1 : code < 0x800 ? 2 : code < 0x10000 ? 3 : 4
  }
  return bytes
}

/** Code-point truncation. A truncation is reported as `too-long`; it is never silent. */
function clampText(text, max) {
  const points = Array.from(text)
  if (points.length <= max) return { text, dropped: 0 }
  return { text: points.slice(0, max).join(''), dropped: points.length - max }
}

function ignoreUnknownFields(item, allowed, segments, issues) {
  for (const key of Object.keys(item)) {
    if (allowed.has(key)) continue
    pushIssue(issues, segments.concat(key), 'unknown-field', 'warning', `"${key}" is not a v1 field; it was ignored`)
  }
}

/** Reads one required-or-optional string field, trimming nothing and reporting every repair. */
function readText(item, segments, field, max, required, issues) {
  const fieldSegments = segments.concat(field)
  if (!hasField(item, field)) {
    if (required) pushIssue(issues, fieldSegments, 'missing-field', 'error', `an entry requires "${field}"`)
    return undefined
  }
  const value = item[field]
  if (typeof value !== 'string') {
    pushIssue(issues, fieldSegments, 'invalid-field', required ? 'error' : 'warning',
      `"${field}" must be a string; received ${describe(value)} and the value was dropped`)
    return undefined
  }
  if (value.trim().length === 0) {
    pushIssue(issues, fieldSegments, 'invalid-field', required ? 'error' : 'warning',
      `"${field}" must not be empty; the value was dropped`)
    return undefined
  }
  if (CONTROL_PATTERN.test(value)) {
    pushIssue(issues, fieldSegments, 'invalid-field', required ? 'error' : 'warning',
      `"${field}" must not contain control characters; the value was dropped`)
    return undefined
  }
  const clamped = clampText(value, max)
  if (clamped.dropped > 0) {
    // A truncation changes a user-visible string, so it is an error, not advice: the author must
    // shorten it. The surviving text is still returned so the rest of the entry stays usable.
    pushIssue(issues, fieldSegments, 'too-long', 'error',
      `"${field}" is ${clamped.dropped + max} characters; the v1 limit is ${max} and it was truncated`)
  }
  return clamped.text
}

/** Shared id read: required, pattern-checked, and unique across the whole plugin. */
function readId(item, segments, seen, issues) {
  const idSegments = segments.concat('id')
  if (!hasField(item, 'id')) {
    pushIssue(issues, idSegments, 'missing-field', 'error', 'an entry requires "id"')
    return undefined
  }
  const id = item.id
  if (typeof id !== 'string' || !ID_PATTERN.test(id)) {
    pushIssue(issues, idSegments, 'invalid-field', 'error',
      `"id" must match ${String(ID_PATTERN)}; received ${describe(id)} and the entry was dropped`)
    return undefined
  }
  if (seen.has(id)) {
    pushIssue(issues, idSegments, 'duplicate-id', 'error',
      `"${id}" is already declared at ${seen.get(id)}; the later entry was dropped`)
    return undefined
  }
  seen.set(id, pointerOf(idSegments))
  return id
}

function readAction(item, segments, seen, issues) {
  if (!isPlainObject(item)) {
    pushIssue(issues, segments, 'invalid-field', 'error',
      `an action must be an object; received ${describe(item)} and it was dropped`)
    return undefined
  }
  ignoreUnknownFields(item, ACTION_FIELDS, segments, issues)
  const id = readId(item, segments, seen, issues)
  if (id === undefined) return undefined
  const label = readText(item, segments, 'label', LIMITS.label, true, issues)
  if (label === undefined) return undefined
  // An over-long label is truncated and still kept (`too-long` is an error in the ledger, so the
  // state is `degraded` and the author must fix it); dropping the whole action would additionally
  // remove a usable declaration.
  const labelLong = readText(item, segments, 'labelLong', LIMITS.labelLong, false, issues)
  const action = labelLong === undefined ? { id, label } : { id, label, labelLong }
  return action
}

function readStripEntry(item, segments, seen, issues) {
  if (!isPlainObject(item)) {
    pushIssue(issues, segments, 'invalid-field', 'error',
      `a strip entry must be an object; received ${describe(item)} and it was dropped`)
    return undefined
  }
  ignoreUnknownFields(item, STRIP_FIELDS, segments, issues)
  const id = readId(item, segments, seen, issues)
  if (id === undefined) return undefined
  const text = readText(item, segments, 'text', LIMITS.stripText, true, issues)
  if (text === undefined) return undefined
  return { id, text }
}

function readPanelEntry(item, segments, seen, issues) {
  if (!isPlainObject(item)) {
    pushIssue(issues, segments, 'invalid-field', 'error',
      `a panel must be an object; received ${describe(item)} and it was dropped`)
    return undefined
  }
  ignoreUnknownFields(item, PANEL_FIELDS, segments, issues)
  const id = readId(item, segments, seen, issues)
  if (id === undefined) return undefined
  const title = readText(item, segments, 'title', LIMITS.panelTitle, true, issues)
  if (title === undefined) return undefined
  return { id, title }
}

/** One surface -> entries object. An unknown surface key drops its bucket, never the manifest. */
function readActions(manifest, seen, issues) {
  const out = {}
  if (!hasField(manifest, 'actions')) return out
  const raw = manifest.actions
  const base = ['mcaDsh', 'actions']
  if (!isPlainObject(raw)) {
    pushIssue(issues, base, 'invalid-field', 'error',
      `"actions" must be an object of surface -> entries; received ${describe(raw)} and it was dropped`)
    return out
  }
  for (const surface of Object.keys(raw)) {
    const bucketSegments = base.concat(surface)
    if (!SURFACE_SET.has(surface)) {
      pushIssue(issues, bucketSegments, 'unknown-surface', 'error',
        `"${surface}" is not one of the ${SURFACES.length} official slot keys measured for this payload; ` +
          'the bucket was dropped')
      continue
    }
    const bucket = raw[surface]
    if (!Array.isArray(bucket)) {
      pushIssue(issues, bucketSegments, 'invalid-field', 'error',
        `a surface bucket must be an array; received ${describe(bucket)} and it was dropped`)
      continue
    }
    if (bucket.length > LIMITS.actionsPerSurface) {
      pushIssue(issues, bucketSegments, 'too-many', 'error',
        `"${surface}" declares ${bucket.length} actions; the v1 limit is ` +
          `${LIMITS.actionsPerSurface} and the extras were dropped`)
    }
    const limit = Math.min(bucket.length, LIMITS.actionsPerSurface)
    const kept = []
    for (let index = 0; index < limit; index += 1) {
      const action = readAction(bucket[index], bucketSegments.concat(index), seen, issues)
      if (action !== undefined) kept.push(action)
    }
    if (kept.length > 0) out[surface] = kept
  }
  return out
}

/** `strip` and `panels` are plain arrays in v1, so they share one bounded scan. */
function readArraySection(manifest, field, max, seen, issues, readEntry) {
  const out = []
  if (!hasField(manifest, field)) return out
  const raw = manifest[field]
  const base = ['mcaDsh', field]
  if (!Array.isArray(raw)) {
    pushIssue(issues, base, 'invalid-field', 'error',
      `"${field}" must be an array; received ${describe(raw)} and it was dropped`)
    return out
  }
  if (raw.length > max) {
    pushIssue(issues, base, 'too-many', 'error',
      `"${field}" declares ${raw.length} entries; the v1 limit is ${max} and the extras were dropped`)
  }
  const limit = Math.min(raw.length, max)
  for (let index = 0; index < limit; index += 1) {
    const entry = readEntry(raw[index], base.concat(index), seen, issues)
    if (entry !== undefined) out.push(entry)
  }
  return out
}

/**
 * Parses and validates one `package.json` object.
 *
 * @param packageJson - the whole parsed `package.json`; the declaration lives under `mcaDsh`.
 * @returns `{ state, plugin, issues }`. `plugin` is `null` for the two rejection states, otherwise
 *   `{ version, actions, strip, panels }` with every dropped item already removed.
 */
export function parseManifest(packageJson) {
  const issues = []
  const manifestPath = ['mcaDsh']
  const rejectInvalid = (segments, message) => ({
    state: MANIFEST_STATES.INVALID_MANIFEST,
    plugin: null,
    issues: issues.concat([{ path: pointerOf(segments), code: 'invalid-manifest', severity: 'error', message }])
  })

  if (!isPlainObject(packageJson)) {
    return rejectInvalid([], `package.json must be a JSON object; received ${describe(packageJson)}`)
  }
  if (!hasField(packageJson, 'mcaDsh')) {
    return rejectInvalid(manifestPath, 'package.json has no "mcaDsh" field, so this package declares no slot')
  }
  const manifest = packageJson.mcaDsh
  if (!isPlainObject(manifest)) {
    return rejectInvalid(manifestPath, `"mcaDsh" must be an object; received ${describe(manifest)}`)
  }
  let serialized
  try {
    serialized = JSON.stringify(manifest)
  } catch (error) {
    return rejectInvalid(manifestPath, `"mcaDsh" cannot be serialized: ${messageOf(error)}`)
  }
  const bytes = utf8Length(serialized)
  if (bytes > LIMITS.manifestBytes) {
    return rejectInvalid(manifestPath,
      `"mcaDsh" serializes to ${bytes} bytes; the v1 limit is ${LIMITS.manifestBytes} and the manifest was rejected`)
  }
  if (!hasField(manifest, 'version')) {
    pushIssue(issues, manifestPath.concat('version'), 'missing-field', 'error',
      'v1 requires an explicit numeric "version"; an absent version cannot be interpreted')
    return { state: MANIFEST_STATES.INVALID_MANIFEST, plugin: null, issues }
  }
  const version = manifest.version
  if (typeof version !== 'number' || !Number.isInteger(version)) {
    pushIssue(issues, manifestPath.concat('version'), 'invalid-field', 'error',
      `"version" must be an integer; received ${describe(version)} and the manifest was rejected`)
    return { state: MANIFEST_STATES.INVALID_MANIFEST, plugin: null, issues }
  }
  if (version !== 1) {
    pushIssue(issues, manifestPath.concat('version'), 'unsupported-version', 'error',
      `mcaDsh version ${version} is not supported; this host implements version 1 only and its schema is unknown`)
    return { state: MANIFEST_STATES.UNSUPPORTED_VERSION, plugin: null, issues }
  }
  ignoreUnknownFields(manifest, TOP_LEVEL_FIELDS, manifestPath, issues)
  const seen = new Map()
  const actions = readActions(manifest, seen, issues)
  const strip = readArraySection(manifest, 'strip', LIMITS.stripEntries, seen, issues, readStripEntry)
  const panels = readArraySection(manifest, 'panels', LIMITS.panels, seen, issues, readPanelEntry)
  const plugin = { version: 1, actions, strip, panels }
  const failed = issues.some((entry) => entry.severity === 'error')
  return { state: failed ? MANIFEST_STATES.DEGRADED : MANIFEST_STATES.OK, plugin, issues }
}
