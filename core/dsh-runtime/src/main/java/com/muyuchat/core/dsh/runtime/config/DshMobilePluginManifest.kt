package com.muyuchat.core.dsh.runtime.config

/**
 * The literal text of the mobile seam package that gets written into the DSH home.
 *
 * Why generation instead of assets: the installer writes real Node packages below
 * `profiles/web/node_modules/@mca/dsh-mobile/`, and the payload tree is hash-verified and replaced
 * on upgrade. Keeping the bytes here (rather than in `assets/`) means the installer, the diagnostics
 * projection and the JVM tests all read the same source, with no device and no Android type.
 *
 * Why the two sources stay injectable: the adaptation script and stylesheet are authored as plain
 * assets; this file only embeds them. Passing their text in keeps this generator small enough to
 * stay a pure function file (MCA_PROJECT_HARD_LOCK section 8) and keeps the asset author free to change it.
 */
object DshMobilePluginManifest {

    /** Package name; also the overlay row's `name:`. Must match the installer's constant. */
    const val PACKAGE_NAME = "@mca/dsh-mobile"

    /**
     * Minimal manifest for the installed package.
     *
     * Why no `dsh` / `dsh.bundle.patch` field: the loader only honours `dsh.bundle` for a package
     * named in `dsh.profile.bundles`. This package is reached through an overlay `- insert:` row,
     * where the loader needs nothing beyond `name` plus a module exporting `name` (and `apply`).
     * Declaring a bundle patch here would risk the loader applying it a second time; the proven
     * production shape is the terminal seam's constant, mirrored exactly.
     */
    fun packageJson(): String =
        """{"name":"@mca/dsh-mobile","version":"0.0.0","private":true,""" +
            """"type":"module","main":"index.mjs","exports":"./index.mjs"}"""

    /**
     * The same insert row as a standalone patch document.
     *
     * Kept as its own function, and deliberately not referenced by [packageJson]: it is what a
     * bundle-style install would have shipped, so tests and diagnostics can compare the overlay row
     * against the supported document form without either path silently becoming the live one.
     */
    fun patchYml(): String = buildString {
        appendLine("# MCA-owned mobile adaptation patch. The row id must stay 'mca-mobile'.")
        appendLine("- insert:")
        appendLine("    - id: mca-mobile")
        appendLine("      name: '$PACKAGE_NAME'")
    }

    /**
     * The plugin module for the two injected sources.
     *
     * The caller passes the same text the installer stores next to `index.mjs`, so the generated
     * module inlines exactly the versioned assets this build carries.
     */
    fun indexMjs(source: DshMobileIndexSource): String = INCLUDED_MODULE
        .replace(CSS_TOKEN, jsLiteral(source.mobileCss))
        .replace(JS_TOKEN, jsLiteral(source.mobileJs))

    /**
     * Two-string form kept for the existing installer call site.
     *
     * Why an overload rather than a second generator: [DshMobileSeamInstaller] in this module
     * already calls `indexMjs(mobileJs, mobileCss)` and must not be edited from this task; delegating
     * guarantees the installer and the typed API can never produce different bytes.
     */
    fun indexMjs(mobileJs: String, mobileCss: String): String =
        indexMjs(DshMobileIndexSource(mobileJs = mobileJs, mobileCss = mobileCss))

    /** Escapes one source into a double-quoted JavaScript string literal. */
    private fun jsLiteral(text: String): String = buildString(text.length + 16) {
        append('"')
        for (char in text) {
            when {
                char == '"' -> append("\\\"")
                char == '\\' -> append("\\\\")
                char == '\n' -> append("\\n")
                char == '\r' -> append("\\r")
                char == '\t' -> append("\\t")
                char.code == 0x2028 || char.code == 0x2029 -> appendUnicodeEscape(char.code)
                char.code < 0x20 || char.code == 0x7F -> appendUnicodeEscape(char.code)
                else -> append(char)
            }
        }
        append('"')
    }

    private fun StringBuilder.appendUnicodeEscape(code: Int) {
        append("\\u")
        append(Integer.toHexString(code).padStart(4, '0'))
    }

    private const val CSS_TOKEN = "@@MCA_CSS@@"
    private const val JS_TOKEN = "@@MCA_JS@@"

    /**
     * Module template, ASCII only and at column zero so the generator needs no re-indentation.
     *
     * Behaviour it must keep, in the order it matters: `name` and `inject` first (the loader reads
     * them off the module namespace); `tapIndex` first because it is the documented transform hook
     * and runs after the official structured rows render; and `webserver/index-inject` as the
     * fallback for a host that never shipped `tapIndex`. Both paths inject the same two payloads.
     *
     * `guard()` rewrites every `</` to `<\/` before a payload becomes inlined `<script>`/`<style>`
     * text, so a `</script>` or `</style>` sequence inside the asset can never terminate the
     * element early; without it one stray asset comment would truncate the whole document.
     *
     * Idempotency is a hard requirement, not a nicety: the mark check makes a second transform pass
     * (a plugin reload, or the row path plus a tap on the same document) return the original html
     * instead of a doubled payload.
     */
    private val INCLUDED_MODULE = """export const name = 'mca-mobile'

export const inject = ['webServer']

const MARK = 'data-mca-mobile'
const EVENT = 'webserver/index-inject'
const CSS = @@MCA_CSS@@
const JS = @@MCA_JS@@
const BOOLEAN_KEYS = ['keyboard', 'iterator', 'xterm', 'enterRemap']
const STRING_KEYS = ['appVersion', 'locale']

/** A missing logger must never break the served page. */
function note(ctx, message) {
  try {
    if (typeof ctx?.logger?.warn === 'function') ctx.logger.warn('mca-mobile: ' + message)
  } catch (error) {
    /* logging is advisory */
  }
}

/** Neutralizes a closing tag inside inlined `<script>`/`<style>` text. */
function guard(text) {
  return String(text).replace(/<\//g, '<\\/')
}

/** Projects the App settings the overlay row carries into the asset's documented config object. */
function flagsOf(config) {
  const out = {}
  if (config === null || typeof config !== 'object') return out
  for (const key of BOOLEAN_KEYS) {
    if (typeof config[key] === 'boolean') out[key] = config[key]
  }
  const size = Number(config.fontSizePx)
  if (Number.isFinite(size) && size > 0 && size <= 512) out.fontSizePx = Math.round(size)
  for (const key of STRING_KEYS) {
    const value = config[key]
    if (typeof value === 'string' && value.length > 0 && value.length <= 80) out[key] = value
  }
  return out
}

/** Publishes the flags before the asset runs; the asset treats an absent key as its default. */
function configScript(config) {
  return '(function(){try{window.__mcaMobile=Object.assign({},window.__mcaMobile||{},' +
    guard(JSON.stringify(flagsOf(config))) + ')}catch(error){}})();'
}

/** Splices markup before the last `tag`, or appends when the document has no such tag. */
function spliceBefore(html, tag, markup) {
  const at = html.toLowerCase().lastIndexOf(tag)
  return at < 0 ? html + markup : html.slice(0, at) + markup + html.slice(at)
}

function createTransform(ctx, config) {
  const style = '<style ' + MARK + '="1">' + guard(CSS) + '</style>'
  const script = '<script ' + MARK + '="1">' + guard(configScript(config) + '\n' + JS) + '</script>'
  return function transformIndex(html) {
    try {
      if (typeof html !== 'string' || html.length === 0) return html
      if (html.indexOf(MARK) !== -1) return html
      return spliceBefore(spliceBefore(html, '</head>', style), '</body>', script)
    } catch (error) {
      note(ctx, 'index transform skipped: ' + String(error))
      return html
    }
  }
}

export function apply(ctx, config) {
  const transform = createTransform(ctx, config)
  ctx.inject(['webServer'], (webCtx) => {
    let service
    try {
      service = webCtx.webServer
    } catch (error) {
      service = undefined
    }
    const tap = service === undefined || service === null ? undefined : service.tapIndex
    if (typeof tap === 'function') {
      const dispose = tap.call(service, transform)
      return typeof dispose === 'function' ? dispose : undefined
    }
    note(ctx, 'webServer.tapIndex is unavailable; using structured index rows instead')
    if (typeof webCtx.on !== 'function') {
      note(ctx, 'webCtx.on is unavailable; no index rows can be contributed')
      return undefined
    }
    webCtx.on(EVENT, (rows) => {
      if (!Array.isArray(rows)) return
      rows.push({ kind: 'style', text: guard(CSS) })
      rows.push({ kind: 'script', placement: 'body', text: guard(configScript(config) + '\n' + JS) })
    })
    return undefined
  })
}
"""
}

/**
 * The two asset texts the installed plugin inlines.
 *
 * Why only two fields: keyboard, iterator, xterm and Enter remapping are one classic script plus
 * one stylesheet by asset contract, so a four-source shape would describe files that do not exist.
 */
data class DshMobileIndexSource(
    val mobileJs: String,
    val mobileCss: String
)
